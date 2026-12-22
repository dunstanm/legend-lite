"""One calibration engine: parameters -> market rows -> residuals priced by the database.

A fit has three parts, each replaceable:

- a :class:`MarketParamMap` sets named parameters to values, as market rows (a
  :class:`~pricing.market.params.MarketPatch`; the shared parameter layer is :mod:`pricing.market.params`);
- a residual function prices the market and returns one residual vector PER SCENARIO, so the base point and
  every bumped point of a Newton step are priced by ONE query (each bump is a scenario, as in risk);
- a solver (:class:`SquareNewtonSolver`, :class:`RegularizedGaussNewtonSolver`,
  :class:`ConstrainedAlmSsnSolver`) turns residuals and their Jacobian into a step.

This module prices nothing itself and imports no engine: the residual function is the caller's. Every fitter in
the package (the curve builder first) is a parameter map and a residual function handed to :class:`MarketFitter`.

What a fit leaves behind serves risk at both levels: :meth:`FitResult.shifter` moves the fitted parameters by
name (risk to the model's own parameters), and :meth:`FitResult.input_jacobian` is d(parameter) / d(input), which
carries that risk back to the market data the model was fitted to.
"""

from __future__ import annotations

from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from typing import Protocol, runtime_checkable

from pricing.market.data import MarketData
from pricing.market.names import parse_name
from pricing.market.params import MarketPatch, restrict_to_scenario, with_scenario_copies, with_scenarios
from pricing.market.symbols import DEFAULT_MODEL_ID, require_finite
from pricing.maths.solvers import (
    LinearConstraint,
    QuadraticPenalty,
    accumulate_normal_equations,
    kkt_active_set_jacobian,
    lu_factor,
    lu_solve,
    merge_constraints,
    solve_qp_alm_ssn,
    solve_regularized_ls,
)

# residuals(market, scenario_ids) -> {scenario_id: residual vector}: one pricing run for all the scenarios
ScenarioResiduals = Callable[[MarketData, Sequence[str]], Mapping[str, Sequence[float]]]
Evaluate = Callable[[Sequence[float]], tuple[list[float], list[list[float]]]]
# derivative(market, scenario_id) -> (residuals, one {param id: d residual / d param} per residual): the residuals of
# ONE scenario with their derivatives, as the compiler derives them from the pricing code (meta::legend::lite::vjp)
DerivedResiduals = Callable[[MarketData, str], tuple[Sequence[float], Sequence[Mapping[str, float]]]]


def each_scenario(fn: Callable[[MarketData], Sequence[float]], scenario_id: str = "BASE") -> ScenarioResiduals:
    """Adapt a one-scenario residual ``fn(market)`` (reading scenario ``scenario_id``) to :data:`ScenarioResiduals`.

    It calls ``fn`` once per scenario, so it is for tests and small host-side residuals; a database residual
    prices all the scenarios in one query.
    """

    def run(market: MarketData, scenario_ids: Sequence[str]) -> dict[str, Sequence[float]]:
        out: dict[str, Sequence[float]] = {}
        for sid in scenario_ids:
            one = restrict_to_scenario(market, sid)
            if sid != scenario_id:
                one = restrict_to_scenario(with_scenario_copies(one, sid, [scenario_id]), scenario_id)
            out[sid] = fn(one)
        return out

    return run


@runtime_checkable
class MarketParamMap(Protocol):
    """Maps a flat parameter vector ``theta`` to market rows (a :class:`MarketPatch`)."""

    @property
    def param_ids(self) -> tuple[str, ...]: ...

    @property
    def initial_guess(self) -> tuple[float, ...]: ...

    def build_patch(self, *, model_id: str, scenario_id: str, params: Sequence[float]) -> MarketPatch: ...

    def default_constraints(self) -> tuple[LinearConstraint, ...]: ...

    def default_penalties(self) -> tuple[QuadraticPenalty, ...]: ...


def _shift_penalty(pen: QuadraticPenalty, offset: int, total_dim: int) -> QuadraticPenalty:
    prefix = (0.0,) * offset
    suffix = (0.0,) * (total_dim - offset - pen.dim)
    shifted_r = tuple(prefix + row + suffix for row in pen.R)
    return QuadraticPenalty(R=shifted_r, target=pen.target, weight=pen.weight, name=pen.name)


class CompositeParamMap:
    """Concatenates multiple :class:`MarketParamMap` instances with block-shifted constraints & penalties."""

    def __init__(self, parts: Sequence[MarketParamMap]) -> None:
        if not parts:
            raise ValueError("CompositeParamMap requires at least one part")
        self.parts: tuple[MarketParamMap, ...] = tuple(parts)
        pids: list[str] = []
        guess: list[float] = []
        slices: list[tuple[MarketParamMap, int, int]] = []
        offset = 0
        for part in self.parts:
            p_ids = tuple(part.param_ids)
            p_guess = tuple(require_finite(f"initial_guess[{i}]", v) for i, v in enumerate(part.initial_guess))
            if not p_ids or len(p_ids) != len(p_guess):
                raise ValueError(
                    f"Invalid param_map {type(part).__name__}: len(param_ids)={len(p_ids)}, len(guess)={len(p_guess)}"
                )
            pids.extend(p_ids)
            guess.extend(p_guess)
            end = offset + len(p_ids)
            slices.append((part, offset, end))
            offset = end
        if len(set(pids)) != len(pids):
            raise ValueError(f"Duplicate param_ids across CompositeParamMap parts: {pids}")
        self._param_ids: tuple[str, ...] = tuple(pids)
        self._initial_guess: tuple[float, ...] = tuple(guess)
        self._slices: tuple[tuple[MarketParamMap, int, int], ...] = tuple(slices)

    @property
    def param_ids(self) -> tuple[str, ...]:
        """Concatenated parameter identifiers in block order."""
        return self._param_ids

    @property
    def initial_guess(self) -> tuple[float, ...]:
        """Concatenated initial guess vector across all parts."""
        return self._initial_guess

    def build_patch(self, *, model_id: str, scenario_id: str, params: Sequence[float]) -> MarketPatch:
        """Build merged :class:`MarketPatch` by slicing ``params`` into each constituent map."""
        if len(params) != len(self._param_ids):
            raise ValueError(f"Expected {len(self._param_ids)} params, got {len(params)}")
        merged = MarketPatch()
        for part, start, end in self._slices:
            merged = merged.merge(
                part.build_patch(model_id=model_id, scenario_id=scenario_id, params=params[start:end])
            )
        return merged

    def default_constraints(self) -> tuple[LinearConstraint, ...]:
        """Shift every constituent's default constraints into the full block parameter space."""
        total = len(self._param_ids)
        out: list[LinearConstraint] = []
        for part, start, _end in self._slices:
            for con in part.default_constraints():
                if not con.is_empty:
                    out.append(con.shift_columns(start, total))
        return tuple(out)

    def default_penalties(self) -> tuple[QuadraticPenalty, ...]:
        """Shift every constituent's default penalties into the full block parameter space."""
        total = len(self._param_ids)
        out: list[QuadraticPenalty] = []
        for part, start, _end in self._slices:
            for pen in part.default_penalties():
                if pen.R:
                    out.append(_shift_penalty(pen, start, total))
        return tuple(out)


@dataclass(frozen=True, slots=True)
class CalibrationSolverOutput:
    """Output returned by a :class:`CalibrationSolver`."""

    params: tuple[float, ...]
    residuals: tuple[float, ...]
    jacobian: tuple[tuple[float, ...], ...]
    iterations: int
    max_abs_residual: float
    converged: bool
    active_mask: tuple[bool, ...]
    kkt_sensitivity: tuple[tuple[float, ...], ...] | None


@runtime_checkable
class CalibrationSolver(Protocol):
    """An iterative solver over ``evaluate(x) -> (residuals, jacobian)``."""

    def solve(
        self,
        evaluate: Evaluate,
        initial_params: Sequence[float],
        *,
        weights: Sequence[float] | None = None,
        constraints: LinearConstraint | None = None,
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> CalibrationSolverOutput: ...


def _weighted_rhs_cols(
    jac: Sequence[Sequence[float]],
    weights: Sequence[float] | None,
) -> list[list[float]]:
    """Build ``n x m`` matrix ``-J^T W`` for KKT sensitivity ``d(theta*)/d(residual_target)``."""
    m = len(jac)
    n = len(jac[0]) if m else 0
    w_vec = [1.0] * m if weights is None else [float(w) for w in weights]
    return [[-jac[r][p] * w_vec[r] for r in range(m)] for p in range(n)]


def _sum_squares(residuals: Sequence[float], weights: Sequence[float] | None) -> float:
    if weights is None:
        return sum(float(v) * float(v) for v in residuals)
    return sum(float(w) * float(v) * float(v) for v, w in zip(residuals, weights))


def _settled(previous: float | None, current: float, ftol: float) -> bool:
    """A least-squares fit that cannot reach zero stops when its sum of squares stops moving: with residual left
    over, and a Jacobian from bumps, the step never falls to a tight tolerance, so the step alone is no stop rule."""
    return previous is not None and abs(previous - current) <= ftol * max(current, 1e-300)


class SquareNewtonSolver:
    """Exact square Newton-Raphson solver using partial-pivoting LU."""

    def __init__(self, *, tol: float = 1e-10, max_iter: int = 25) -> None:
        self.tol = require_finite("tol", tol)
        self.max_iter = int(max_iter)
        if self.tol <= 0.0 or self.max_iter <= 0:
            raise ValueError("tol and max_iter must be > 0")

    def solve(
        self,
        evaluate: Evaluate,
        initial_params: Sequence[float],
        *,
        weights: Sequence[float] | None = None,
        constraints: LinearConstraint | None = None,
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> CalibrationSolverOutput:
        if constraints is not None and not constraints.is_empty:
            raise ValueError("SquareNewtonSolver does not support constraints; use ConstrainedAlmSsnSolver")
        x = [require_finite(f"x0[{i}]", v) for i, v in enumerate(initial_params)]
        n = len(x)
        r_cur: list[float] = []
        j_cur: list[list[float]] = []
        max_r = float("inf")
        iters = 0
        converged = False
        for it in range(1, self.max_iter + 1):
            iters = it
            r_cur, j_cur = evaluate(x)
            if len(r_cur) != n:
                raise ValueError(f"SquareNewtonSolver requires m == n ({len(r_cur)} != {n})")
            max_r = max((abs(v) for v in r_cur), default=0.0)
            if max_r <= self.tol:
                converged = True
                break
            lu, piv = lu_factor(j_cur, label="square_newton")
            dx = lu_solve(lu, piv, [-v for v in r_cur])
            x = [xi + dxi for xi, dxi in zip(x, dx)]
        else:
            r_cur, j_cur = evaluate(x)
            max_r = max((abs(v) for v in r_cur), default=0.0)
            converged = max_r <= self.tol
        if not converged:
            raise RuntimeError(f"SquareNewtonSolver did not converge within {self.max_iter} iterations (max_r={max_r:.3e})")
        h_mat, _ = accumulate_normal_equations(j_cur, r_cur, weights=weights, penalties=penalties, damping=0.0, params=x)
        sens = kkt_active_set_jacobian(h_mat, [], _weighted_rhs_cols(j_cur, weights))
        return CalibrationSolverOutput(
            params=tuple(x),
            residuals=tuple(r_cur),
            jacobian=tuple(tuple(row) for row in j_cur),
            iterations=iters,
            max_abs_residual=max_r,
            converged=True,
            active_mask=(),
            kkt_sensitivity=tuple(tuple(row) for row in sens),
        )


class RegularizedGaussNewtonSolver:
    """Damped/Tikhonov regularized Gauss-Newton solver for square or over-determined systems."""

    def __init__(self, *, tol: float = 1e-9, max_iter: int = 30, damping: float = 1e-12, ftol: float = 1e-12) -> None:
        self.tol = require_finite("tol", tol)
        self.max_iter = int(max_iter)
        self.damping = require_finite("damping", damping)
        self.ftol = require_finite("ftol", ftol)
        if self.tol <= 0.0 or self.max_iter <= 0 or self.damping < 0.0 or self.ftol < 0.0:
            raise ValueError("Invalid RegularizedGaussNewtonSolver configuration")

    def solve(
        self,
        evaluate: Evaluate,
        initial_params: Sequence[float],
        *,
        weights: Sequence[float] | None = None,
        constraints: LinearConstraint | None = None,
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> CalibrationSolverOutput:
        if constraints is not None and not constraints.is_empty:
            raise ValueError("RegularizedGaussNewtonSolver does not support constraints; use ConstrainedAlmSsnSolver")
        x = [require_finite(f"x0[{i}]", v) for i, v in enumerate(initial_params)]
        r_cur: list[float] = []
        j_cur: list[list[float]] = []
        max_r = float("inf")
        iters = 0
        converged = False
        prev_ss: float | None = None
        for it in range(1, self.max_iter + 1):
            iters = it
            r_cur, j_cur = evaluate(x)
            dx = solve_regularized_ls(
                j_cur, r_cur, weights=weights, penalties=penalties, damping=self.damping, params=x
            )
            max_step = max((abs(v) for v in dx), default=0.0)
            max_r = max((abs(v) for v in r_cur), default=0.0)
            ss = _sum_squares(r_cur, weights)
            if max_step <= self.tol or max_r <= self.tol or _settled(prev_ss, ss, self.ftol):
                converged = True
                break
            prev_ss = ss
            x = [xi + dxi for xi, dxi in zip(x, dx)]
        h_mat, _ = accumulate_normal_equations(
            j_cur, r_cur, weights=weights, penalties=penalties, damping=self.damping, params=x
        )
        sens = kkt_active_set_jacobian(h_mat, [], _weighted_rhs_cols(j_cur, weights))
        return CalibrationSolverOutput(
            params=tuple(x),
            residuals=tuple(r_cur),
            jacobian=tuple(tuple(row) for row in j_cur),
            iterations=iters,
            max_abs_residual=max_r,
            converged=converged,
            active_mask=(),
            kkt_sensitivity=tuple(tuple(row) for row in sens),
        )


class ConstrainedAlmSsnSolver:
    """Sequential quadratic programming driver over :func:`solve_qp_alm_ssn` with KKT sensitivities."""

    def __init__(
        self, *, tol: float = 1e-9, max_iter: int = 30, damping: float = 1e-12, rho: float = 10.0, ftol: float = 1e-12
    ) -> None:
        self.tol = require_finite("tol", tol)
        self.max_iter = int(max_iter)
        self.damping = require_finite("damping", damping)
        self.rho = require_finite("rho", rho)
        self.ftol = require_finite("ftol", ftol)

    def solve(
        self,
        evaluate: Evaluate,
        initial_params: Sequence[float],
        *,
        weights: Sequence[float] | None = None,
        constraints: LinearConstraint | None = None,
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> CalibrationSolverOutput:
        x = [require_finite(f"x0[{i}]", v) for i, v in enumerate(initial_params)]
        n = len(x)
        lc = constraints or LinearConstraint()
        r_cur: list[float] = []
        j_cur: list[list[float]] = []
        active_mask: tuple[bool, ...] = (False,) * len(lc.A_ineq)
        max_r = float("inf")
        iters = 0
        converged = False
        prev_ss: float | None = None
        for it in range(1, self.max_iter + 1):
            iters = it
            r_cur, j_cur = evaluate(x)
            ss = _sum_squares(r_cur, weights)
            if _settled(prev_ss, ss, self.ftol):
                max_r = max((abs(v) for v in r_cur), default=0.0)
                converged = True
                break
            prev_ss = ss
            h_mat, g_vec = accumulate_normal_equations(
                j_cur, r_cur, weights=weights, penalties=penalties, damping=self.damping, params=x
            )
            shifted_u = tuple(
                u_val - sum(row[k] * x[k] for k in range(n))
                for row, u_val in zip(lc.A_ineq, lc.u_ineq)
            )
            shifted_b = tuple(
                b_val - sum(row[k] * x[k] for k in range(n))
                for row, b_val in zip(lc.A_eq, lc.b_eq)
            )
            qp_sol = solve_qp_alm_ssn(
                h_mat,
                g_vec,
                A_ineq=lc.A_ineq,
                u_ineq=shifted_u,
                A_eq=lc.A_eq,
                b_eq=shifted_b,
                rho=self.rho,
            )
            active_mask = qp_sol.active_mask
            max_step = max((abs(v) for v in qp_sol.x), default=0.0)
            x = [xi + dxi for xi, dxi in zip(x, qp_sol.x)]
            max_r = max((abs(v) for v in r_cur), default=0.0)
            if max_step <= self.tol:
                r_cur, j_cur = evaluate(x)
                max_r = max((abs(v) for v in r_cur), default=0.0)
                converged = True
                break
        a_active = [list(lc.A_ineq[idx]) for idx, act in enumerate(active_mask) if act] + [
            list(row) for row in lc.A_eq
        ]
        h_fin, _ = accumulate_normal_equations(
            j_cur, r_cur, weights=weights, penalties=penalties, damping=self.damping, params=x
        )
        sens = kkt_active_set_jacobian(h_fin, a_active, _weighted_rhs_cols(j_cur, weights))
        return CalibrationSolverOutput(
            params=tuple(x),
            residuals=tuple(r_cur),
            jacobian=tuple(tuple(row) for row in j_cur),
            iterations=iters,
            max_abs_residual=max_r,
            converged=converged,
            active_mask=active_mask,
            kkt_sensitivity=tuple(tuple(row) for row in sens),
        )


@dataclass(frozen=True, slots=True)
class FitResult:
    """What :meth:`MarketFitter.fit` returns: the parameters, the fitted market and the solve's diagnostics."""

    model_id: str
    scenario_id: str
    param_ids: tuple[str, ...]
    params: tuple[float, ...]
    patch: MarketPatch
    market_data: MarketData
    residuals: tuple[float, ...]
    max_abs_residual: float
    iterations: int
    pricing_runs: int
    converged: bool
    active_mask: tuple[bool, ...]
    jacobian: tuple[tuple[float, ...], ...]
    kkt_sensitivity: tuple[tuple[float, ...], ...] | None
    param_map: MarketParamMap

    def shifter(self) -> FittedParams:
        """The fitted parameters as a ``ParamShifter``: what the risk engine moves, whatever the map."""
        return FittedParams(self.param_map, self.params, model_id=self.model_id)

    def input_jacobian(
        self, input_names: Sequence[str], d_residual: Sequence[Sequence[float]]
    ) -> dict[str, dict[str, float]]:
        """d(parameter) / d(input), by name: ``result[MM~...][MD~...]``.

        ``d_residual[i][j]`` is d(residual i) / d(input j) at the fitted point, the caller's to price (the fit
        knows parameters, not what its residuals were built from). The solve's own sensitivity of the parameters
        to a move of the residuals does the rest: the implicit function theorem for a square fit, the KKT system
        for a penalised or constrained one, so every solver reports risk to its inputs the same way.
        """
        sens = self.kkt_sensitivity
        if sens is None:
            raise ValueError("this solver reported no sensitivity of its parameters to its residuals")
        names = list(input_names)
        if len(set(names)) != len(names):
            raise ValueError(f"input names must be distinct, got {names}")
        for name in names:
            if parse_name(name).is_market_model:
                raise ValueError(f"input {name!r} is a model parameter; an input is market data, MD~...")
        if len(d_residual) != len(self.residuals) or any(len(row) != len(names) for row in d_residual):
            raise ValueError(f"d_residual must be {len(self.residuals)} x {len(names)}")
        return {
            pid: {
                name: sum(sens[p][i] * float(d_residual[i][j]) for i in range(len(d_residual)))
                for j, name in enumerate(names)
            }
            for p, pid in enumerate(self.param_ids)
        }


class FittedParams:
    """A parameter map with values: its parameters can be SHIFTED from them, so it is a ``ParamShifter``.

    This is how a fitted model's parameters reach the risk engine without the engine or the map knowing the
    other: any ``MarketParamMap`` (a curve, a layered curve, a vol clock) is risk-ready once it has values.
    """

    def __init__(self, param_map: MarketParamMap, params: Sequence[float], *, model_id: str = DEFAULT_MODEL_ID) -> None:
        self.param_map = param_map
        self.params = tuple(float(v) for v in params)
        self.model_id = model_id
        if len(self.params) != len(param_map.param_ids):
            raise ValueError(f"Expected {len(param_map.param_ids)} params, got {len(self.params)}")

    @property
    def param_ids(self) -> tuple[str, ...]:
        return self.param_map.param_ids

    @property
    def scenario_id(self) -> None:
        """No scenario: the map writes its rows from its values, for whichever scenario it is asked."""
        return None

    def shift_patch(self, *, scenario_id: str, shifts: Mapping[str, float]) -> MarketPatch:
        ids = self.param_ids
        unknown = sorted(set(shifts) - set(ids))
        if unknown:
            raise KeyError(f"shift names parameters the map does not hold: {unknown}")
        moved = [v + float(shifts.get(pid, 0.0)) for pid, v in zip(ids, self.params)]
        return self.param_map.build_patch(model_id=self.model_id, scenario_id=scenario_id, params=moved)


class CalibrationError(RuntimeError):
    """A fit that could not go on: a trial point the solver moved to could not be priced.

    A Newton step that leaves the region where the market prices (a curve the pricer refuses, a residual that is
    not a number) is the fit diverging, and the pricer's refusal alone names a market row, not the fit. The error
    names the trial point (``params``, by parameter id) and the pricing run it was reached on (``pricing_run``; the
    first is the starting point); the pricer's own refusal is its ``__cause__``.
    """

    def __init__(self, message: str, *, params: Mapping[str, float], pricing_run: int) -> None:
        super().__init__(message)
        self.params = dict(params)
        self.pricing_run = pricing_run


class MarketFitter:
    """Fits a :class:`MarketParamMap` to residuals priced over scenarios: one pricing run per iteration."""

    def __init__(
        self,
        param_map: MarketParamMap,
        *,
        solver: CalibrationSolver | None = None,
        bump: float = 1e-6,
        extra_constraints: Sequence[LinearConstraint] = (),
        extra_penalties: Sequence[QuadraticPenalty] = (),
    ) -> None:
        self.param_map = param_map
        self.solver = solver
        self.bump = require_finite("bump", bump)
        if self.bump <= 0.0:
            raise ValueError(f"bump must be > 0, got {bump}")
        self.extra_constraints = tuple(extra_constraints)
        self.extra_penalties = tuple(extra_penalties)

    def fit(
        self,
        base_market: MarketData,
        residuals: ScenarioResiduals | None = None,
        *,
        model_id: str = DEFAULT_MODEL_ID,
        scenario_id: str = "BASE",
        weights: Sequence[float] | None = None,
        initial_params: Sequence[float] | None = None,
        derivative: DerivedResiduals | None = None,
    ) -> FitResult:
        """Solve for the parameters whose market makes ``residuals`` vanish (or least, under penalties).

        Each evaluation writes the base point into ``scenario_id`` and one forward-bumped point per parameter into
        its own scenario (a copy of the base scenario's other rows), and prices them all in one ``residuals`` call.
        Only ``scenario_id`` is priced; the market's other scenarios return untouched in the result.

        With ``derivative`` in place of ``residuals`` there are no bumped points: each evaluation prices the base
        scenario alone and takes the Jacobian from the derivative the query itself returns. Either way the solver,
        the constraints and what the fit leaves for risk are the same.
        """
        if (residuals is None) == (derivative is None):
            raise ValueError("give residuals (bumped scenarios) or derivative (a derived Jacobian), not both")
        pm = self.param_map
        x0 = tuple(initial_params) if initial_params is not None else pm.initial_guess
        dim = len(pm.param_ids)
        if len(x0) != dim:
            raise ValueError(f"Expected {dim} initial params, got {len(x0)}")
        for pid in pm.param_ids:
            # a parameter is keyed by its name (pricing.market.names): MM~IR_VOL~<SUBJECT>~<MEASURE>~<INDEX>...
            if not parse_name(pid).is_market_model:
                raise ValueError(f"param id {pid!r} is a market-data name; a fitted parameter is MM~...")
        all_constraints = list(pm.default_constraints()) + list(self.extra_constraints)
        merged_lc = merge_constraints(all_constraints, dim) if all_constraints else LinearConstraint()
        all_penalties = tuple(pm.default_penalties()) + self.extra_penalties

        work = restrict_to_scenario(base_market, scenario_id)
        bump_ids = [f"{scenario_id}__FIT_{j}" for j in range(dim)] if derivative is None else []
        h = self.bump
        runs = 0
        last: tuple[tuple[float, ...], tuple[list[float], list[list[float]]]] | None = None

        def refused(key: Sequence[float], cause: Exception) -> CalibrationError:
            point = dict(zip(pm.param_ids, key))
            where = "the starting point" if runs == 1 else f"the trial point of pricing run {runs}"
            shown = ", ".join(f"{pid}={v:.12g}" for pid, v in point.items())
            # a refused input is a ValueError here, whoever refused it: the pricer in the database (PricingRefusal),
            # Python before a table is loaded, or a market row the map could not write. The cause is kept whole.
            return CalibrationError(
                f"the fit {'could not start' if runs == 1 else 'diverged'}: {where} ({shown}), or a bump of it, "
                f"was refused: {cause}",
                params=point,
                pricing_run=runs,
            )

        def finite_residuals(key: Sequence[float], got: Sequence[float], of: str = "residual") -> list[float]:
            try:
                return [require_finite(f"{of}[{i}]", float(v)) for i, v in enumerate(got)]
            except ValueError as exc:
                raise refused(key, exc) from exc

        def priced(key: Sequence[float]) -> Mapping[str, Sequence[float]]:
            # the base point and one forward-bumped point per parameter, each a scenario, built in one pass; a point
            # the map cannot write or the pricer refuses (a PricingRefusal is a ValueError) is the fit's failure
            try:
                market = pm.build_patch(model_id=model_id, scenario_id=scenario_id, params=key).apply_to(work)
                bumps = {}
                for j, sid in enumerate(bump_ids):
                    bumped = list(key)
                    bumped[j] += h
                    bumps[sid] = pm.build_patch(model_id=model_id, scenario_id=sid, params=bumped)
                return residuals(with_scenarios(market, scenario_id, bumps), [scenario_id, *bump_ids])
            except ValueError as exc:
                raise refused(key, exc) from exc

        def evaluate(x: Sequence[float]) -> tuple[list[float], list[list[float]]]:
            nonlocal runs, last
            key = tuple(float(v) for v in x)
            if last is not None and last[0] == key:
                return last[1]
            runs += 1
            if derivative is not None:
                try:
                    market = pm.build_patch(model_id=model_id, scenario_id=scenario_id, params=key).apply_to(work)
                    got, rows = derivative(market, scenario_id)
                except ValueError as exc:
                    raise refused(key, exc) from exc
                r0 = finite_residuals(key, got)
                if len(rows) != len(r0):
                    raise ValueError(f"derivative returned {len(rows)} Jacobian rows for {len(r0)} residuals")
                # a parameter the derivative does not report is refused (KeyError), never read as zero
                try:
                    jac = [[require_finite(f"jacobian[{i}][{pid}]", float(row[pid])) for pid in pm.param_ids] for i, row in enumerate(rows)]
                except ValueError as exc:
                    raise refused(key, exc) from exc
                last = (key, (r0, jac))
                return r0, jac
            assert residuals is not None
            by_scenario = priced(key)
            r0 = finite_residuals(key, by_scenario[scenario_id])
            jac = [[0.0] * dim for _ in r0]
            for j, sid in enumerate(bump_ids):
                rj = by_scenario[sid]
                if len(rj) != len(r0):
                    raise ValueError(f"scenario {sid!r} returned {len(rj)} residuals, the base {len(r0)}")
                rj = finite_residuals(key, rj, f"residual at the bump of {pm.param_ids[j]}")
                for i in range(len(r0)):
                    jac[i][j] = (rj[i] - r0[i]) / h
            last = (key, (r0, jac))
            return r0, jac

        solver = self.solver
        if solver is None:
            if not merged_lc.is_empty:
                solver = ConstrainedAlmSsnSolver()
            elif all_penalties or len(evaluate(x0)[0]) != dim:
                solver = RegularizedGaussNewtonSolver()
            else:
                solver = SquareNewtonSolver()
        sol = solver.solve(
            evaluate,
            x0,
            weights=weights,
            constraints=merged_lc if not merged_lc.is_empty else None,
            penalties=all_penalties,
        )
        final_patch = pm.build_patch(model_id=model_id, scenario_id=scenario_id, params=sol.params)
        return FitResult(
            model_id=model_id,
            scenario_id=scenario_id,
            param_ids=pm.param_ids,
            params=sol.params,
            patch=final_patch,
            market_data=final_patch.apply_to(base_market),
            residuals=sol.residuals,
            max_abs_residual=sol.max_abs_residual,
            iterations=sol.iterations,
            pricing_runs=runs,
            converged=sol.converged,
            active_mask=sol.active_mask,
            jacobian=sol.jacobian,
            kkt_sensitivity=sol.kkt_sensitivity,
            param_map=pm,
        )
