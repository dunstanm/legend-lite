"""Several curves fitted together, through the one calibration engine.

Each curve of a :class:`CurveFitSpec` is a :class:`~pricing.market.param_maps.UniformCurveParamMap` (its
interpolation method, its frozen jumps, its smoothness penalty and constraints); the maps are joined by
:class:`~pricing.market.calibration.CompositeParamMap`; the residuals are the quotes' PVs, one pricing query per
iteration; :class:`~pricing.market.calibration.MarketFitter` picks the solver (square Newton, regularised
Gauss-Newton under penalties, constrained under constraints). There is no solve loop here.

The result serves risk at both levels, as every fit does: ``result.fit.shifter()`` moves the fitted parameters of
all the curves by name, and ``result.quote_jacobian`` carries risk to them back to the quotes.

It imports the pricing engine, so ``pricing.market`` does not import it: use ``pricing.market.multi_curve``.
"""

from __future__ import annotations

import dataclasses
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from datetime import date
from pathlib import Path
from typing import Any

from pricing.dates.calendars import Calendar
from pricing.instruments.rows import CashflowRow, OisObsRow
from pricing.market.calibration import CompositeParamMap, FitResult, MarketFitter, SquareNewtonSolver
from pricing.market.curve_builder import (
    QuotePvResiduals,
    XccyBasisQuote,
    _expand_quote,
    expand_xccy_quote,
    own_quote_derivatives,
)
from pricing.market.curves import RateJump
from pricing.market.data import LAYER_INTERP_METHODS, CurveKnot, DiscountBinding, IndexBinding, MarketData, ScenarioRow
from pricing.market.param_maps import UniformCurveParamMap
from pricing.market.symbols import DEFAULT_MODEL_ID, default_ois_index, normalize_ccy, normalize_csa, require_finite
from pricing.maths.solvers import LinearConstraint, QuadraticPenalty

ALL_FITTER_INTERP_METHODS = LAYER_INTERP_METHODS


@dataclass(frozen=True, slots=True)
class CurveFitSpec:
    """Calibration specification for one curve inside :func:`fit_multi_curve`."""

    curve_id: str
    quotes: tuple[Any, ...]
    ccy: str
    csa: str | None = None
    rate_indices: tuple[str, ...] = ()
    interp_method: str = "LOG_LINEAR_DF"
    layer_id: str = "BASE"
    jumps: tuple[RateJump, ...] = ()
    smoothness_weight: float = 0.0
    linear_constraints: LinearConstraint | None = None
    initial_guess: float = 0.04
    spot_lag_days: int = 0

    def __post_init__(self) -> None:
        if not self.curve_id.strip():
            raise ValueError("curve_id must not be empty")
        if not self.quotes:
            raise ValueError(f"CurveFitSpec {self.curve_id!r} must have non-empty quotes")
        object.__setattr__(self, "ccy", normalize_ccy(self.ccy))
        csa_val = self.ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if self.interp_method not in ALL_FITTER_INTERP_METHODS:
            raise ValueError(
                f"Unsupported interp_method {self.interp_method!r}; expected one of {sorted(ALL_FITTER_INTERP_METHODS)}"
            )
        if require_finite("smoothness_weight", self.smoothness_weight) < 0.0:
            raise ValueError("smoothness_weight must be >= 0")
        require_finite("initial_guess", self.initial_guess)


@dataclass(frozen=True, slots=True)
class MultiCurveFitResult:
    """Result of :func:`fit_multi_curve` including calibrated curves and quote sensitivities."""

    model_id: str
    scenario_id: str
    valuation_date: date
    curve_knots_by_id: dict[str, tuple[CurveKnot, ...]]
    market_data: MarketData
    max_rel_residual: float
    iterations: int
    elapsed_seconds: float
    quote_ids: tuple[str, ...]
    # d(parameter) / d(quote), by name: quote_jacobian[MP_...][MD_...], over every curve's parameters and quotes
    quote_jacobian: Mapping[str, Mapping[str, float]]
    fit: FitResult


def _expand_curve_quotes(
    spec: CurveFitSpec,
    *,
    valuation_date: date,
    calendars: Mapping[str, Calendar],
    fx_lookup: Mapping[tuple[str, str, str], float],
    scenario_id: str,
) -> tuple[list[tuple[date, Any, list[CashflowRow], list[OisObsRow], str]], set[str]]:
    ois_idx = default_ois_index(spec.ccy)
    expanded: list[tuple[date, Any, list[CashflowRow], list[OisObsRow], str]] = []
    used_indices: set[str] = set()
    for q in spec.quotes:
        if isinstance(q, XccyBasisQuote):
            fx_spot = fx_lookup.get((scenario_id, q.non_csa_ccy, q.csa_ccy))
            if fx_spot is None:
                raise KeyError(f"Missing FX spot ({scenario_id}, {q.non_csa_ccy}->{q.csa_ccy}) for {q.quote_id!r}")
            k_date, xcfs, xobs = expand_xccy_quote(q, fx_spot=fx_spot, valuation_date=valuation_date, calendars=calendars)
            q_csa = q.csa_ccy
            expanded.append((k_date, q, list(xcfs), list(xobs), q_csa))
        else:
            k_date, cfs, obs, idx_used = _expand_quote(
                q,
                valuation_date=valuation_date,
                calendars=calendars,
                default_ois_idx=ois_idx,
                spot_lag_days=spec.spot_lag_days,
            )
            if idx_used is not None:
                used_indices.add(idx_used)
            expanded.append((k_date, q, cfs, obs, q.csa or q.ccy))
    expanded.sort(key=lambda item: item[0])
    kd = [item[0] for item in expanded]
    if len(set(kd)) != len(kd):
        raise ValueError(f"Curve {spec.curve_id!r} has duplicate quote pillar dates: {kd}")
    return expanded, used_indices


def fit_multi_curve(
    specs: Sequence[CurveFitSpec],
    *,
    valuation_date: date,
    calendars: Mapping[str, Calendar],
    base_market: MarketData | None = None,
    model_id: str = DEFAULT_MODEL_ID,
    scenario_id: str = "BASE",
    reporting_ccy: str | None = None,
    bump_bp: float = 0.1,
    tol: float = 1e-10,
    max_iter: int = 20,
    pricing_dir: Path | None = None,
    evaluator: Callable[..., Mapping[Any, float]] | None = None,
) -> MultiCurveFitResult:
    """Jointly calibrate several curves so their quotes reprice (to zero, or least under penalties)."""
    t0 = time.perf_counter()
    if not specs:
        raise ValueError("specs must be non-empty")
    b_rate = require_finite("bump_bp", bump_bp) * 1e-4
    if b_rate <= 0.0:
        raise ValueError("bump_bp must be > 0")
    base = base_market if base_market is not None else MarketData(scenarios=(), curve_knots=(), discount_bindings=())
    for s in base.scenarios:
        if s.scenario_id == scenario_id and s.valuation_date != valuation_date:
            raise ValueError(f"Scenario {scenario_id!r} has valuation_date={s.valuation_date}, expected {valuation_date}")
    if not any(s.scenario_id == scenario_id for s in base.scenarios):
        base = dataclasses.replace(base, scenarios=base.scenarios + (ScenarioRow(scenario_id, valuation_date),))
    fx_lookup = {(f.scenario_id, f.from_ccy, f.to_ccy): f.fx_rate for f in base.fx_spots}
    has_xccy = any(isinstance(q, XccyBasisQuote) for sp in specs for q in sp.quotes)
    first_quote = specs[0].quotes[0]
    rep_ccy: str | None = None
    if reporting_ccy is not None:
        rep_ccy = normalize_ccy(reporting_ccy)
    elif has_xccy:
        rep_ccy = first_quote.csa_ccy if isinstance(first_quote, XccyBasisQuote) else specs[0].ccy

    # this model's bindings join the solve; other models' stay out of it and return untouched in the result
    active_disc = {(b.model_id, b.ccy, b.csa): b for b in base.discount_bindings if b.model_id == model_id}
    other_disc = tuple(b for b in base.discount_bindings if b.model_id != model_id)
    active_idx = {(b.model_id, b.rate_index): b for b in base.index_bindings if b.model_id == model_id}
    other_idx = tuple(b for b in base.index_bindings if b.model_id != model_id)

    maps: list[UniformCurveParamMap] = []
    cashflows: list[CashflowRow] = []
    obs: list[OisObsRow] = []
    quotes: list[tuple[str, str, str, float]] = []
    # the same quotes with their rates moved, priced once after the fit for d(residual) / d(quote)
    quote_shift = 1e-6
    quote_names: list[str] = []
    moved_cashflows: list[CashflowRow] = []
    moved_obs: list[OisObsRow] = []
    moved_quotes: list[tuple[str, str, str, float]] = []
    for sp in specs:
        moved_sp = dataclasses.replace(sp, quotes=tuple(q.shifted(q.quote_id + "__Q", quote_shift) for q in sp.quotes))
        moved_expanded, _ = _expand_curve_quotes(
            moved_sp, valuation_date=valuation_date, calendars=calendars, fx_lookup=fx_lookup, scenario_id=scenario_id
        )
        for _kd, q, cfs, q_obs, q_csa in moved_expanded:
            moved_cashflows.extend(cfs)
            moved_obs.extend(q_obs)
            if isinstance(q, XccyBasisQuote):
                moved_quotes.append((q.quote_id, q.non_csa_ccy, q_csa, q.non_csa_notional))
            else:
                moved_quotes.append((q.quote_id, q.ccy, q_csa, q.notional))
        expanded, used_idx = _expand_curve_quotes(
            sp, valuation_date=valuation_date, calendars=calendars, fx_lookup=fx_lookup, scenario_id=scenario_id
        )
        pillar_dates = [item[0] for item in expanded]
        for _kd, q, cfs, q_obs, q_csa in expanded:
            cashflows.extend(cfs)
            obs.extend(q_obs)
            quote_names.append(q.name_at(valuation_date))
            if isinstance(q, XccyBasisQuote):
                quotes.append((q.quote_id, q.non_csa_ccy, q_csa, q.non_csa_notional))
            else:
                quotes.append((q.quote_id, q.ccy, q_csa, q.notional))
        active_disc.setdefault((model_id, sp.ccy, sp.csa), DiscountBinding(sp.ccy, sp.curve_id, sp.csa, model_id))
        for idx_name in sorted(set(sp.rate_indices) | used_idx):
            active_idx.setdefault((model_id, idx_name), IndexBinding(idx_name, sp.curve_id, model_id))
        n = len(pillar_dates)
        penalties: tuple[QuadraticPenalty, ...] = ()
        if sp.smoothness_weight > 0.0 and n >= 3:
            # the second difference is taken over the pillars' times (years from the valuation date), so a zero
            # curve that is linear in time carries no penalty whatever the pillar spacing; by pillar index it bent
            # one by 70 bp at pillars 1, 2, 3, 5, 10Y (review of 2026-12-03)
            penalties = (
                QuadraticPenalty.second_difference_penalty(
                    n,
                    sp.smoothness_weight * 1.0e8,
                    indices=range(n),
                    knot_times=[(d - valuation_date).days / 365.0 for d in pillar_dates],
                    name=f"{sp.curve_id}:smoothness_d2",
                ),
            )
        maps.append(
            UniformCurveParamMap(
                sp.curve_id,
                valuation_date,
                pillar_dates,
                interp_method=sp.interp_method,
                initial_rates=[sp.initial_guess] * n,
                frozen_jumps=sp.jumps,
                layer_id=sp.layer_id,
                jump_layer_id=f"{sp.layer_id}_JUMPS",
                constraints=(sp.linear_constraints,) if sp.linear_constraints is not None else (),
                penalties=penalties,
            )
        )
    param_map = CompositeParamMap(maps)
    solved_ids = {sp.curve_id for sp in specs}
    solve_market = dataclasses.replace(
        base,
        curve_knots=tuple(k for k in base.curve_knots if k.model_id == model_id and k.curve_id not in solved_ids),
        discount_bindings=tuple(active_disc.values()),
        index_bindings=tuple(active_idx.values()),
    )
    residuals = QuotePvResiduals(
        cashflows, obs, quotes, model_id=model_id, pricing_dir=pricing_dir, reporting_ccy=rep_ccy, evaluator=evaluator
    )
    square = len(quotes) == len(param_map.param_ids)
    plain = square and not param_map.default_penalties() and not param_map.default_constraints()
    fit = MarketFitter(
        param_map, solver=SquareNewtonSolver(tol=tol, max_iter=max_iter) if plain else None, bump=b_rate
    ).fit(solve_market, residuals, model_id=model_id, scenario_id=scenario_id)
    if not fit.converged:
        raise ValueError(
            f"FIT_NOT_CONVERGED: the multi-curve fit of {sorted(solved_ids)} stopped after {fit.iterations} "
            f"iterations without converging (largest residual {fit.max_abs_residual:.3e})"
        )

    if len(set(quote_names)) != len(quote_names):
        raise ValueError(f"calibration quotes must have distinct names, got {quote_names}")
    moved = QuotePvResiduals(
        moved_cashflows,
        moved_obs,
        moved_quotes,
        model_id=model_id,
        pricing_dir=pricing_dir,
        reporting_ccy=rep_ccy,
        evaluator=evaluator,
    )(fit.patch.apply_to(solve_market), [scenario_id])[scenario_id]
    quote_jacobian = fit.input_jacobian(quote_names, own_quote_derivatives(fit.residuals, moved, quote_shift))

    knots_by_id: dict[str, tuple[CurveKnot, ...]] = {
        cid: tuple(k for k in fit.patch.curve_knots if k.curve_id == cid) for cid in sorted(solved_ids)
    }
    out_market = dataclasses.replace(
        fit.patch.apply_to(base),
        discount_bindings=other_disc + tuple(active_disc.values()),
        index_bindings=other_idx + tuple(active_idx.values()),
    )
    return MultiCurveFitResult(
        model_id=model_id,
        scenario_id=scenario_id,
        valuation_date=valuation_date,
        curve_knots_by_id=knots_by_id,
        market_data=out_market,
        max_rel_residual=fit.max_abs_residual,
        iterations=fit.iterations,
        elapsed_seconds=time.perf_counter() - t0,
        quote_ids=tuple(q[0] for q in quotes),
        quote_jacobian=quote_jacobian,
        fit=fit,
    )
