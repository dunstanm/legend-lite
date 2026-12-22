"""Fitting a SABR smile, through the one calibration engine and the database's own SABR kernel.

A slice's ``(alpha, rho, nu)`` at fixed ``beta`` are three named parameters; the residuals are the model's normal
vols at the quoted strikes less the quotes, evaluated by ``pricing::sabrQuoteVols()``. Every bump of the solve is a
scenario of ``PR_SABR_QUOTE`` rows, so an iteration is one query, and the fit prices through the same kernel that
prices swaptions: there is no second SABR formula in the product.

It imports the pricing engine, so ``pricing.market`` does not import it: use ``pricing.market.sabr_fit``.
"""

from __future__ import annotations

from collections.abc import Sequence
from pathlib import Path

from pricing.engines.pure_runner import run_pure_sabr_quote_vol_grads, run_pure_sabr_quote_vols
from pricing.market.calibration import ConstrainedAlmSsnSolver, FitResult, MarketFitter
from pricing.market.data import MarketData, SabrQuoteRow, ScenarioRow
from pricing.market.names import market_name, model_name
from pricing.market.params import MarketPatch
from pricing.market.symbols import require_finite
from pricing.maths.solvers import LinearConstraint, QuadraticPenalty


class SabrSliceParamMap:
    """``(alpha, rho, nu)`` of one smile at fixed ``beta``: ``MM~IR_VOL~<SUBJECT>~ALPHA~<slice>``, ``_RHO``, ``_NU``."""

    def __init__(
        self,
        asset: str,
        slice_label: str,
        fwd_rate: float,
        eff_expiry_t: float,
        strikes: Sequence[float],
        beta: float,
        *,
        initial: tuple[float, float, float],
    ) -> None:
        self.fwd_rate = require_finite("fwd_rate", fwd_rate)
        self.eff_expiry_t = require_finite("eff_expiry_t", eff_expiry_t)
        self.beta = require_finite("beta", beta)
        self.strikes = tuple(require_finite("strike", k) for k in strikes)
        self.quote_ids = tuple(f"{slice_label}#{i}" for i in range(len(self.strikes)))
        self._param_ids = tuple(model_name("IR_VOL", asset, m, slice_label) for m in ("ALPHA", "RHO", "NU"))
        self._initial = tuple(float(v) for v in initial)

    @property
    def param_ids(self) -> tuple[str, ...]:
        return self._param_ids

    @property
    def initial_guess(self) -> tuple[float, ...]:
        return self._initial

    def default_constraints(self) -> tuple[LinearConstraint, ...]:
        # alpha >= 1e-8, -0.999 <= rho <= 0.999, nu >= 0: the model's domain, kept by the solver, never by a clamp
        return (
            LinearConstraint(
                A_ineq=((-1.0, 0.0, 0.0), (0.0, 1.0, 0.0), (0.0, -1.0, 0.0), (0.0, 0.0, -1.0)),
                u_ineq=(-1e-8, 0.999, 0.999, 0.0),
            ),
        )

    def default_penalties(self) -> tuple[QuadraticPenalty, ...]:
        return ()

    def build_patch(self, *, model_id: str, scenario_id: str, params: Sequence[float]) -> MarketPatch:
        alpha, rho, nu = (float(p) for p in params)
        return MarketPatch(
            sabr_quotes=tuple(
                SabrQuoteRow(qid, self.fwd_rate, k, self.eff_expiry_t, alpha, self.beta, rho, nu, scenario_id)
                for qid, k in zip(self.quote_ids, self.strikes)
            )
        )


def fit_sabr_slice_result(
    fwd_rate: float,
    eff_expiry_t: float,
    strikes: Sequence[float],
    target_vols: Sequence[float],
    beta: float = 0.5,
    *,
    asset: str = "SABR",
    slice_label: str = "SLICE",
    initial: tuple[float, float, float] | None = None,
    pricing_dir: Path | None = None,
    jacobian: str = "bumped",
) -> FitResult:
    """Fit ``(alpha, rho, nu)`` to normal-vol quotes at ``strikes``; the full engine result, parameters by name.

    ``jacobian="bumped"`` prices one bumped scenario per parameter beside the base point; ``"derived"`` prices the
    base point alone and reads the Jacobian the compiler derived from the kernel (``pricing::sabrQuoteVolGrads()``).
    """
    if jacobian not in ("bumped", "derived"):
        raise ValueError(f"jacobian must be 'bumped' or 'derived', got {jacobian!r}")
    if len(strikes) != len(target_vols) or len(strikes) < 3:
        raise ValueError("a SABR slice needs at least three strikes, each with a quoted vol")
    targets = [require_finite("target_vol", v) for v in target_vols]
    if any(v <= 0.0 for v in targets):
        raise ValueError("quoted normal vols must be positive")
    if initial is None:
        # alpha from the quote nearest the forward (sigma_N ~ alpha * F^beta at the money); a flat, mildly convex start
        atm = min(range(len(strikes)), key=lambda i: abs(strikes[i] - fwd_rate))
        backbone = abs(fwd_rate) ** beta if beta > 0.0 else 1.0
        initial = (targets[atm] / max(backbone, 1e-12), 0.0, 0.3)
    pm = SabrSliceParamMap(asset, slice_label, fwd_rate, eff_expiry_t, strikes, beta, initial=initial)
    scale = sum(targets) / len(targets)

    def residuals(market: MarketData, scenario_ids: Sequence[str]) -> dict[str, list[float]]:
        vols = run_pure_sabr_quote_vols(market, pricing_dir=pricing_dir)
        return {sid: [(vols[(sid, qid)] - t) / scale for qid, t in zip(pm.quote_ids, targets)] for sid in scenario_ids}

    def derived(market: MarketData, scenario_id: str) -> tuple[list[float], list[dict[str, float]]]:
        got = run_pure_sabr_quote_vol_grads(market, pricing_dir=pricing_dir)
        a_id, r_id, n_id = pm.param_ids
        res: list[float] = []
        rows: list[dict[str, float]] = []
        for qid, t in zip(pm.quote_ids, targets):
            vol, d = got[(scenario_id, qid)]
            res.append((vol - t) / scale)
            rows.append({a_id: d["alpha"] / scale, r_id: d["rho"] / scale, n_id: d["nu"] / scale})
        return res, rows

    base = MarketData(scenarios=(ScenarioRow("FIT", _ANY_DATE),), curve_knots=(), discount_bindings=())
    fitter = MarketFitter(pm, solver=ConstrainedAlmSsnSolver(tol=1e-11, max_iter=60), bump=1e-7)
    if jacobian == "derived":
        return fitter.fit(base, derivative=derived, scenario_id="FIT")
    return fitter.fit(base, residuals, scenario_id="FIT")


def fit_sabr_slice(
    fwd_rate: float,
    eff_expiry_t: float,
    strikes: Sequence[float],
    target_vols: Sequence[float],
    beta: float = 0.5,
    **kwargs: object,
) -> tuple[float, float, float]:
    """Fit ``(alpha, rho, nu)`` at fixed ``beta``; see :func:`fit_sabr_slice_result` for names and diagnostics."""
    return fit_sabr_slice_result(fwd_rate, eff_expiry_t, strikes, target_vols, beta, **kwargs).params  # type: ignore[arg-type,return-value]


def quote_names(asset: str, slice_label: str, strikes: Sequence[float]) -> tuple[str, ...]:
    """Market-data names of a slice's vol quotes: ``MD~IR_VOL~<SUBJECT>~NVOL~<slice>~<strike in bp>``."""
    return tuple(market_name("IR_VOL", asset, "NVOL", slice_label, f"{round(k * 1e4)}BP") for k in strikes)


import datetime as _dt  # noqa: E402

_ANY_DATE = _dt.date(2000, 1, 1)  # the fit's scenario is a container for quote rows; nothing reads its date
