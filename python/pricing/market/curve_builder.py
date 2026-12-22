"""Curve calibration from par quotes, through the one calibration engine.

A quote (deposit, vanilla swap, overnight-index swap) is expanded into ordinary ``PR_CASHFLOW`` rows. The curve's
knot zero rates are a :class:`~pricing.market.param_maps.UniformCurveParamMap`; the residuals are the quotes' PVs
priced by ``pricing::cashflowPvs()``; :class:`~pricing.market.calibration.MarketFitter` solves them with one query
per iteration. This module holds no solve loop and no curve arithmetic of its own.

It imports the pricing engine, so ``pricing.market`` does not import it: use ``pricing.market.curve_builder``.
"""

from __future__ import annotations

import dataclasses
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from datetime import date
from pathlib import Path
from typing import Any

from pricing.dates.calendars import BDConvention, Calendar, resolve_calendar
from pricing.dates.schedule import tenor_to_months, year_fraction
from pricing.engines.pure_runner import run_pure_cashflow_pvs, run_pure_trade_pvs_in_ccy
from pricing.instruments.rates import (
    OisSwapSpec,
    SwapSpec,
    XccySwapSpec,
    expand_ois_swap_to_cashflows,
    expand_swap_to_cashflows,
    expand_xccy_swap_to_cashflows,
)
from pricing.instruments.rows import CashflowRow, OisObsRow
from pricing.market.calibration import MarketFitter, SquareNewtonSolver
from pricing.market.data import (
    CurveKnot,
    DiscountBinding,
    IndexBinding,
    MarketData,
    QuoteRow,
    fx_spot_quote,
    ScenarioRow,
    LAYER_INTERP_METHODS,
)
from pricing.market.fx import FxSpotQuote
from pricing.market.names import market_name, tenor_label
from pricing.market.param_maps import UniformCurveParamMap
from pricing.market.symbols import (
    BUMP_LAYER_ID,
    get_index_convention,
    DEFAULT_MODEL_ID,
    DEFAULT_PAYMENT_CALENDAR_BY_CCY,
    default_ois_index,
    default_term_index,
    normalize_ccy,
    normalize_csa,
    normalize_rate_index,
    require_finite,
    resolve_swap_freqs,
)


DEFAULT_DEPOSIT_DAY_COUNT_BY_CCY: dict[str, str] = {
    "USD": "ACT/360",
    "EUR": "ACT/360",
    "CHF": "ACT/360",
    "GBP": "ACT/365F",
    "JPY": "ACT/365F",
    "AUD": "ACT/365F",
    "CAD": "ACT/365F",
}


def _swap_class(q: Any, generic: str) -> str:
    """A swap quote's class: ``<RATE>-SWAP`` from the rate index the quote states (``USD-SOFR`` reads ``SOFR-SWAP``,
    ``USD-TERM-3M`` reads ``TERM-3M-SWAP``), since a currency has several rates; the currency prefix is dropped because
    the asset slot holds it. A quote that states no index takes the builder's default index, which the quote does not
    know, so its class is the generic one (``OIS-SWAP``, ``SWAP``): the name never guesses a rate."""
    if q.rate_index is None:
        return generic
    prefix = f"{q.ccy}-"
    rate = q.rate_index[len(prefix):] if q.rate_index.startswith(prefix) else q.rate_index
    return f"{rate}-SWAP"


def _quote_tenor(q: Any, valuation_date: date | None) -> str:
    """A quote's tenor, from its effective date to its maturity; from the valuation date when it states no effective date."""
    start = q.effective_date or valuation_date
    if start is None:
        raise ValueError(
            f"quote {q.quote_id!r} states no effective date: its tenor, and so its name, needs the valuation date (name_at)"
        )
    return tenor_label(start, q.maturity_date)


@dataclass(frozen=True, slots=True)
class DepositQuote:
    """Money-market cash/deposit par rate quote."""

    quote_id: str
    maturity_date: date
    rate: float
    ccy: str
    csa: str | None = None
    day_count: str | None = None
    notional: float = 1_000_000.0
    effective_date: date | None = None
    rate_index: str | None = None

    def name_at(self, valuation_date: date | None = None) -> str:
        """The quote's market-data name, ``MD~IR~<CCY>~DEPO~<tenor>``: the tenor from its effective date to its maturity,
        or from the valuation date when it states no effective date."""
        return market_name("IR", self.ccy, "DEPO", _quote_tenor(self, valuation_date))

    @property
    def name(self) -> str:
        """:meth:`name_at` for a quote that states its effective date."""
        return self.name_at()

    def shifted(self, quote_id: str, shift: float) -> DepositQuote:
        """The same quote under another id with its rate moved by ``shift``."""
        return dataclasses.replace(self, quote_id=quote_id, rate=self.rate + shift)

    def __post_init__(self) -> None:
        if not self.quote_id.strip():
            raise ValueError("quote_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if self.day_count is None:
            if ccy not in DEFAULT_DEPOSIT_DAY_COUNT_BY_CCY:
                raise KeyError(
                    f"No default deposit day_count registered for currency {ccy!r}; pass day_count explicitly"
                )
            object.__setattr__(self, "day_count", DEFAULT_DEPOSIT_DAY_COUNT_BY_CCY[ccy])
        require_finite("rate", self.rate)
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError("notional must be > 0")
        if self.rate_index is not None:
            object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))


@dataclass(frozen=True, slots=True)
class SwapQuote:
    """Vanilla fixed-vs-floating IRS par rate quote."""

    quote_id: str
    maturity_date: date
    fixed_rate: float
    ccy: str
    csa: str | None = None
    fixed_freq: str | None = None  # None: as SwapSpec resolves it (symbols.resolve_swap_freqs)
    float_freq: str | None = None
    fixed_dc: str | None = None
    float_dc: str | None = None
    rate_index: str | None = None
    float_spread: float = 0.0
    notional: float = 1_000_000.0
    effective_date: date | None = None

    def name_at(self, valuation_date: date | None = None) -> str:
        """The quote's market-data name, ``MD~IR~<CCY>~<RATE>-SWAP~<tenor>`` (``SWAP`` when it states no index): the tenor from its effective date to its maturity,
        or from the valuation date when it states no effective date."""
        return market_name("IR", self.ccy, _swap_class(self, "SWAP"), _quote_tenor(self, valuation_date))

    @property
    def name(self) -> str:
        """:meth:`name_at` for a quote that states its effective date."""
        return self.name_at()

    def shifted(self, quote_id: str, shift: float) -> SwapQuote:
        """The same quote under another id with its rate moved by ``shift``."""
        return dataclasses.replace(self, quote_id=quote_id, fixed_rate=self.fixed_rate + shift)

    def __post_init__(self) -> None:
        if not self.quote_id.strip():
            raise ValueError("quote_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        require_finite("fixed_rate", self.fixed_rate)
        require_finite("float_spread", self.float_spread)
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError("notional must be > 0")
        if self.rate_index is not None:
            object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))
        fixed_freq, float_freq = resolve_swap_freqs(ccy, self.fixed_freq, self.float_freq, self.rate_index)
        object.__setattr__(self, "fixed_freq", fixed_freq)
        object.__setattr__(self, "float_freq", float_freq)


@dataclass(frozen=True, slots=True)
class OisQuote:
    """Compounded OIS par rate quote."""

    quote_id: str
    maturity_date: date
    fixed_rate: float
    ccy: str
    csa: str | None = None
    fixed_freq: str = "1Y"
    float_freq: str = "1Y"
    fixed_dc: str | None = None
    float_dc: str | None = None
    rate_index: str | None = None
    float_spread: float = 0.0
    notional: float = 1_000_000.0
    effective_date: date | None = None
    payment_lag_days: int | None = None

    def name_at(self, valuation_date: date | None = None) -> str:
        """The quote's market-data name, ``MD~IR~<CCY>~<RATE>-SWAP~<tenor>`` (``OIS-SWAP`` when it states no index): the tenor from its effective date to its maturity,
        or from the valuation date when it states no effective date."""
        return market_name("IR", self.ccy, _swap_class(self, "OIS-SWAP"), _quote_tenor(self, valuation_date))

    @property
    def name(self) -> str:
        """:meth:`name_at` for a quote that states its effective date."""
        return self.name_at()

    def shifted(self, quote_id: str, shift: float) -> OisQuote:
        """The same quote under another id with its rate moved by ``shift``."""
        return dataclasses.replace(self, quote_id=quote_id, fixed_rate=self.fixed_rate + shift)

    def __post_init__(self) -> None:
        if not self.quote_id.strip():
            raise ValueError("quote_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        require_finite("fixed_rate", self.fixed_rate)
        require_finite("float_spread", self.float_spread)
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError("notional must be > 0")
        if self.rate_index is not None:
            object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))


CalibrationQuote = DepositQuote | SwapQuote | OisQuote


@dataclass(frozen=True, slots=True)
class CalibrationResult:
    """Output of :func:`calibrate_curve`."""

    curve_id: str
    model_id: str
    scenario_id: str
    valuation_date: date
    knots: tuple[CurveKnot, ...]
    market_data: MarketData
    max_rel_residual: float
    iterations: int
    elapsed_seconds: float
    # pricing queries the solve made, one per iteration; quote_jacobian below takes one more
    pricing_runs: int = 0
    # d(parameter) / d(quote), by name: quote_jacobian[MM~...][MD~...]. It carries risk to the curve's knots back to
    # the quotes the curve was fitted to (pricing.risk.sensitivities.chain_to_inputs).
    quote_jacobian: Mapping[str, Mapping[str, float]] = dataclasses.field(default_factory=dict)


def own_quote_derivatives(base: Sequence[float], moved: Sequence[float], shift: float) -> list[list[float]]:
    """d(residual i) / d(quote j) where each quote moves its own residual alone: ``moved[j]`` is quote ``j``'s
    residual with its rate moved by ``shift``."""
    n = len(base)
    if len(moved) != n:
        raise ValueError(f"expected {n} moved residuals, got {len(moved)}")
    return [[(moved[j] - base[j]) / shift if i == j else 0.0 for j in range(n)] for i in range(n)]


class QuotePvResiduals:
    """Each quote's PV over its notional, for every scenario asked, from ONE pricing run (``cashflowPvs`` or,
    with a reporting currency, ``tradePvsInCcy``)."""

    def __init__(
        self,
        cashflows: Sequence[CashflowRow],
        ois_obs: Sequence[OisObsRow],
        quotes: Sequence[tuple[str, str, str, float]],
        *,
        model_id: str,
        pricing_dir: Path | None = None,
        reporting_ccy: str | None = None,
        evaluator: Callable[..., Mapping[Any, float]] | None = None,
    ) -> None:
        self.reporting_ccy = reporting_ccy
        self.evaluator = evaluator  # tests inject the oracle here; None prices through the database
        self.cashflows = tuple(cashflows)
        self.ois_obs = tuple(ois_obs)
        self.quotes = tuple(quotes)  # (quote_id, ccy, csa, notional)
        self.model_id = model_id
        self.pricing_dir = pricing_dir

    def __call__(self, market: MarketData, scenario_ids: Sequence[str]) -> dict[str, list[float]]:
        if self.evaluator is not None:
            got = self.evaluator(
                self.cashflows, market, ois_obs=self.ois_obs, pricing_dir=self.pricing_dir, reporting_ccy=self.reporting_ccy
            )
            if self.reporting_ccy is not None:
                return {
                    sid: [got[(self.model_id, sid, qid, csa)] / scale for qid, _ccy, csa, scale in self.quotes]
                    for sid in scenario_ids
                }
            return {
                sid: [got[(self.model_id, sid, qid, ccy, csa)] / scale for qid, ccy, csa, scale in self.quotes]
                for sid in scenario_ids
            }
        if self.reporting_ccy is not None:
            # quotes are (quote_id, _, csa, scale): PVs converted to the reporting currency by pricing::tradePvsInCcy
            in_ccy = run_pure_trade_pvs_in_ccy(
                self.cashflows, market, self.reporting_ccy, ois_obs=self.ois_obs, pricing_dir=self.pricing_dir
            )
            return {
                sid: [in_ccy[(self.model_id, sid, qid, csa)] / scale for qid, _ccy, csa, scale in self.quotes]
                for sid in scenario_ids
            }
        pvs = run_pure_cashflow_pvs(self.cashflows, market, ois_obs=self.ois_obs, pricing_dir=self.pricing_dir)
        return {
            sid: [pvs[(self.model_id, sid, qid, ccy, csa)] / notional for qid, ccy, csa, notional in self.quotes]
            for sid in scenario_ids
        }


def _expand_quote(
    q: CalibrationQuote,
    *,
    valuation_date: date,
    calendars: Mapping[str, Calendar],
    default_ois_idx: str,
    spot_lag_days: int,
) -> tuple[date, list[CashflowRow], list[OisObsRow], str | None]:
    pay_cal = resolve_calendar(DEFAULT_PAYMENT_CALENDAR_BY_CCY[q.ccy], calendars)
    default_eff = (
        pay_cal.advance_business_days(valuation_date, spot_lag_days, BDConvention.FOLLOWING)
        if spot_lag_days
        else valuation_date
    )

    if isinstance(q, DepositQuote):
        eff = q.effective_date if q.effective_date is not None else default_eff
        mat = pay_cal.adjust(q.maturity_date, BDConvention.MOD_FOLLOWING)
        if mat <= eff:
            raise ValueError(f"DepositQuote {q.quote_id!r} maturity {mat} must be > effective {eff}")
        tau = year_fraction(eff, mat, q.day_count)
        idx_name = q.rate_index if q.rate_index is not None else default_ois_idx
        cfs = [
            CashflowRow(
                trade_id=q.quote_id,
                leg_id="FIXED",
                cf_idx=0,
                ccy=q.ccy,
                csa=q.csa or q.ccy,
                coupon_type="FIXED",
                rate_index=None,
                accrual_start_date=eff,
                accrual_end_date=mat,
                fixing_date=None,
                obs_start_date=None,
                obs_end_date=None,
                pay_date=mat,
                dcf=tau,
                obs_dcf=None,
                notional=q.notional,
                fixed_rate=q.rate,
                spread=0.0,
                pay_receive=-1.0,
            ),
            CashflowRow(
                trade_id=q.quote_id,
                leg_id="FLOAT",
                cf_idx=0,
                ccy=q.ccy,
                csa=q.csa or q.ccy,
                coupon_type="OIS_COMPOUNDED",
                rate_index=idx_name,
                accrual_start_date=eff,
                accrual_end_date=mat,
                fixing_date=None,
                obs_start_date=eff,
                obs_end_date=mat,
                pay_date=mat,
                dcf=tau,
                obs_dcf=tau,
                notional=q.notional,
                fixed_rate=0.0,
                spread=0.0,
                pay_receive=1.0,
            ),
        ]
        return mat, cfs, [], idx_name

    if isinstance(q, SwapQuote):
        eff = q.effective_date if q.effective_date is not None else default_eff
        spec = SwapSpec(
            trade_id=q.quote_id,
            ccy=q.ccy,
            effective_date=eff,
            termination_date=q.maturity_date,
            notional=q.notional,
            fixed_rate=q.fixed_rate,
            direction=1.0,
            csa=q.csa,
            fixed_freq=q.fixed_freq,
            float_freq=q.float_freq,
            fixed_dc=q.fixed_dc,
            float_dc=q.float_dc,
            rate_index=q.rate_index,
            float_spread=q.float_spread,
        )
        rows = expand_swap_to_cashflows(spec, calendars=calendars, valuation_date=valuation_date)
        idx_name = spec.rate_index or default_term_index(q.ccy, tenor_to_months(spec.float_freq))
        knot_date = max(r.pay_date for r in rows)
        return knot_date, list(rows), [], idx_name

    if isinstance(q, OisQuote):
        eff = q.effective_date if q.effective_date is not None else default_eff
        spec_ois = OisSwapSpec(
            trade_id=q.quote_id,
            ccy=q.ccy,
            effective_date=eff,
            termination_date=q.maturity_date,
            notional=q.notional,
            fixed_rate=q.fixed_rate,
            direction=1.0,
            csa=q.csa,
            fixed_freq=q.fixed_freq,
            float_freq=q.float_freq,
            fixed_dc=q.fixed_dc,
            float_dc=q.float_dc,
            rate_index=q.rate_index,
            float_spread=q.float_spread,
            fixed_payment_lag_days=q.payment_lag_days,
            float_payment_lag_days=q.payment_lag_days,
        )
        # a calibration instrument lives for one solve and starts after the valuation date: it telescopes on the
        # projection curve and rolls no observation schedule (an explicit choice, not the rolling default)
        rows, obs = expand_ois_swap_to_cashflows(spec_ois, calendars=calendars, valuation_date=valuation_date, emit_all_obs=False)
        idx_name = spec_ois.rate_index or default_ois_idx
        knot_date = max(r.pay_date for r in rows)
        return knot_date, list(rows), list(obs), idx_name

    raise TypeError(f"Unsupported quote type: {type(q).__name__}")


def calibrate_curve(
    quotes: Sequence[CalibrationQuote],
    *,
    valuation_date: date,
    curve_id: str,
    ccy: str,
    calendars: Mapping[str, Calendar],
    csa: str | None = None,
    interp_method: str = "LOG_LINEAR_DF",
    model_id: str = DEFAULT_MODEL_ID,
    scenario_id: str = "BASE",
    base_market: MarketData | None = None,
    discount_bindings: Sequence[DiscountBinding] = (),
    index_bindings: Sequence[IndexBinding] = (),
    spot_lag_days: int = 0,
    initial_guess: float = 0.04,
    bump_bp: float = 0.1,
    tol: float = 1e-10,
    max_iter: int = 20,
    pricing_dir: Path | None = None,
) -> CalibrationResult:
    """Calibrate ``curve_id`` zero rates so every par quote reprices to 0 in Pure ``cashflowPvs()``."""
    t0 = time.perf_counter()
    if not quotes:
        raise ValueError("quotes must be non-empty")
    norm_ccy = normalize_ccy(ccy)
    norm_csa = norm_ccy if csa is None else normalize_csa(csa)
    if interp_method not in LAYER_INTERP_METHODS:
        raise ValueError(f"Unknown interp_method {interp_method!r}")
    b_rate = require_finite("bump_bp", bump_bp) * 1e-4
    if b_rate <= 0.0:
        raise ValueError("bump_bp must be > 0")

    ois_idx = default_ois_index(norm_ccy)
    expanded: list[tuple[date, CalibrationQuote, list[CashflowRow], list[OisObsRow], str | None]] = []
    used_indices: set[str] = set()
    all_cashflows: list[CashflowRow] = []
    all_obs: list[OisObsRow] = []

    for q in quotes:
        k_date, cfs, obs, idx_used = _expand_quote(
            q,
            valuation_date=valuation_date,
            calendars=calendars,
            default_ois_idx=ois_idx,
            spot_lag_days=spot_lag_days,
        )
        expanded.append((k_date, q, cfs, obs, idx_used))
        all_cashflows.extend(cfs)
        all_obs.extend(obs)
        if idx_used is not None:
            used_indices.add(idx_used)

    expanded.sort(key=lambda item: item[0])
    knot_dates = [item[0] for item in expanded]
    if len(set(knot_dates)) != len(knot_dates):
        raise ValueError(f"Calibration quotes produced duplicate pillar dates: {knot_dates}")

    # Preserve background curves/bindings for (model_id, scenario_id) excluding curve_id being solved,
    # while keeping other models' bindings isolated during Newton solves.
    if base_market is not None:
        for s in base_market.scenarios:
            if s.scenario_id == scenario_id and s.valuation_date != valuation_date:
                raise ValueError(
                    f"Scenario {scenario_id!r} in base_market has valuation_date={s.valuation_date}, "
                    f"expected {valuation_date}; pass a distinct scenario_id"
                )

    bg_knots: list[CurveKnot] = []
    active_disc: dict[tuple[str, str, str], DiscountBinding] = {}
    other_disc: dict[tuple[str, str, str], DiscountBinding] = {}
    active_idx: dict[tuple[str, str], IndexBinding] = {}
    other_idx: dict[tuple[str, str], IndexBinding] = {}
    bg_fixings = base_market.fixings if base_market is not None else ()

    if base_market is not None:
        for k in base_market.curve_knots:
            # the curve's other layers (jumps, spreads) stay in the solve and in the result; only its BASE layer is
            # replaced by the solved pillars (review B2, 2026-12-01)
            if k.model_id == model_id and k.scenario_id == scenario_id and not (k.curve_id == curve_id and k.layer_id == BUMP_LAYER_ID):
                bg_knots.append(k)
        for db in base_market.discount_bindings:
            target = active_disc if db.model_id == model_id else other_disc
            target[(db.model_id, db.ccy, db.csa)] = db
        for ib in base_market.index_bindings:
            target = active_idx if ib.model_id == model_id else other_idx
            target[(ib.model_id, ib.rate_index)] = ib

    for db in discount_bindings:
        target = active_disc if db.model_id == model_id else other_disc
        target[(db.model_id, db.ccy, db.csa)] = db
    for ib in index_bindings:
        target = active_idx if ib.model_id == model_id else other_idx
        target[(ib.model_id, ib.rate_index)] = ib

    if (model_id, norm_ccy, norm_csa) not in active_disc:
        active_disc[(model_id, norm_ccy, norm_csa)] = DiscountBinding(norm_ccy, curve_id, norm_csa, model_id)
    for idx_name in sorted(used_indices):
        if (model_id, idx_name) not in active_idx:
            # an OIS index of the curve's currency projects on the curve being solved; a term index never does by
            # default -- its binding is the caller's to give (review N4, 2026-12-01)
            if get_index_convention(idx_name).kind != "OIS":
                raise ValueError(
                    f"quote uses term index {idx_name!r} with no MM_INDEX_BINDING for model {model_id!r}; "
                    "pass index_bindings=(IndexBinding(...),) naming its projection curve"
                )
            active_idx[(model_id, idx_name)] = IndexBinding(idx_name, curve_id, model_id)

    n = len(expanded)
    param_map = UniformCurveParamMap(
        curve_id, valuation_date, knot_dates, interp_method=interp_method, initial_rates=[float(initial_guess)] * n
    )
    # the solve prices this model in this scenario alone: other models' bindings stay out and are merged back below
    solve_market = MarketData(
        scenarios=(ScenarioRow(scenario_id, valuation_date),),
        curve_knots=tuple(bg_knots),
        discount_bindings=tuple(active_disc.values()),
        index_bindings=tuple(active_idx.values()),
        fixings=bg_fixings,
    )
    residuals = QuotePvResiduals(
        all_cashflows,
        all_obs,
        [(q.quote_id, q.ccy, q.csa or q.ccy, q.notional) for _kd, q, _cfs, _obs, _idx in expanded],
        model_id=model_id,
        pricing_dir=pricing_dir,
    )
    fit = MarketFitter(param_map, solver=SquareNewtonSolver(tol=tol, max_iter=max_iter), bump=b_rate).fit(
        solve_market, residuals, model_id=model_id, scenario_id=scenario_id
    )
    z = list(fit.params)
    final_rel = fit.max_abs_residual
    iters_done = fit.iterations

    # The second level of risk, d(knot) / d(quote). A quote's residual moves with its own rate alone, so one more
    # pricing run, of every quote with its rate moved, gives d(residual) / d(quote); the fit turns that into
    # d(knot) / d(quote) (FitResult.input_jacobian), as it does for every fitter.
    quote_shift = 1e-6
    ordered = [q for _kd, q, _cfs, _obs, _idx in expanded]
    names = [q.name_at(valuation_date) for q in ordered]
    if len(set(names)) != len(names):
        raise ValueError(f"calibration quotes must have distinct names, got {names}")
    moved_cfs: list[CashflowRow] = []
    moved_obs: list[OisObsRow] = []
    for q in ordered:
        _d, cfs_q, obs_q, _i = _expand_quote(
            q.shifted(q.quote_id + "__Q", quote_shift),
            valuation_date=valuation_date,
            calendars=calendars,
            default_ois_idx=ois_idx,
            spot_lag_days=spot_lag_days,
        )
        moved_cfs.extend(cfs_q)
        moved_obs.extend(obs_q)
    moved = QuotePvResiduals(
        moved_cfs,
        moved_obs,
        [(q.quote_id + "__Q", q.ccy, q.csa or q.ccy, q.notional) for q in ordered],
        model_id=model_id,
        pricing_dir=pricing_dir,
    )(fit.patch.apply_to(solve_market), [scenario_id])[scenario_id]
    quote_jacobian = fit.input_jacobian(names, own_quote_derivatives(fit.residuals, moved, quote_shift))

    calibrated_knots = tuple(
        CurveKnot(curve_id, i, kd, z[i], interp_method, scenario_id, model_id) for i, kd in enumerate(knot_dates)
    )
    existing_other = (
        tuple(
            k
            for k in base_market.curve_knots
            if not (k.model_id == model_id and k.scenario_id == scenario_id and k.curve_id == curve_id and k.layer_id == BUMP_LAYER_ID)
        )
        if base_market is not None
        else ()
    )
    merged_scenarios = (
        tuple(base_market.scenarios)
        if base_market is not None and any(s.scenario_id == scenario_id for s in base_market.scenarios)
        else ((base_market.scenarios if base_market is not None else ()) + (ScenarioRow(scenario_id, valuation_date),))
    )
    # every other table of the caller's market returns as it came: the builder names only what it writes
    out_market = dataclasses.replace(
        base_market if base_market is not None else MarketData(scenarios=(), curve_knots=(), discount_bindings=()),
        scenarios=merged_scenarios,
        curve_knots=existing_other + calibrated_knots,
        discount_bindings=tuple(other_disc.values()) + tuple(active_disc.values()),
        index_bindings=tuple(other_idx.values()) + tuple(active_idx.values()),
    )
    return CalibrationResult(
        curve_id=curve_id,
        model_id=model_id,
        scenario_id=scenario_id,
        valuation_date=valuation_date,
        knots=calibrated_knots,
        market_data=out_market,
        max_rel_residual=final_rel,
        iterations=iters_done,
        elapsed_seconds=time.perf_counter() - t0,
        pricing_runs=fit.pricing_runs,
        quote_jacobian=quote_jacobian,
    )


@dataclass(frozen=True, slots=True)
class XccyBasisQuote:
    """Cross-currency OIS/term basis swap par quote for solving cross-CSA discounting."""

    quote_id: str
    maturity_date: date
    basis_spread: float
    non_csa_ccy: str
    csa_ccy: str
    non_csa_notional: float = 1_000_000.0
    effective_date: date | None = None
    freq: str = "1Y"
    non_csa_index: str | None = None
    csa_index: str | None = None
    spread_on_non_csa_leg: bool = True

    def name_at(self, valuation_date: date | None = None) -> str:
        """The quote's market-data name, ``MD~IR~<NONCSA><CSA>~XCCY~<tenor>``: the tenor from its effective date to its maturity,
        or from the valuation date when it states no effective date."""
        return market_name("IR", f"{self.non_csa_ccy}{self.csa_ccy}", "XCCY", _quote_tenor(self, valuation_date))

    @property
    def name(self) -> str:
        """:meth:`name_at` for a quote that states its effective date."""
        return self.name_at()

    def shifted(self, quote_id: str, shift: float) -> XccyBasisQuote:
        """The same quote under another id with its basis spread moved by ``shift``."""
        return dataclasses.replace(self, quote_id=quote_id, basis_spread=self.basis_spread + shift)

    def __post_init__(self) -> None:
        if not self.quote_id.strip():
            raise ValueError("quote_id must not be empty")
        object.__setattr__(self, "non_csa_ccy", normalize_ccy(self.non_csa_ccy))
        object.__setattr__(self, "csa_ccy", normalize_ccy(self.csa_ccy))
        if self.non_csa_ccy == self.csa_ccy:
            raise ValueError("XccyBasisQuote requires two distinct currencies")
        require_finite("basis_spread", self.basis_spread)
        if require_finite("non_csa_notional", self.non_csa_notional) <= 0.0:
            raise ValueError("non_csa_notional must be > 0")


def expand_xccy_quote(
    q: XccyBasisQuote, *, fx_spot: float, valuation_date: date, calendars: Mapping[str, Calendar]
) -> tuple[date, list[CashflowRow], list[OisObsRow]]:
    """A basis quote as the par swap it describes: its pillar date, cashflows and OIS observations."""
    spec = XccySwapSpec(
        trade_id=q.quote_id,
        pay_ccy=q.non_csa_ccy,
        receive_ccy=q.csa_ccy,
        effective_date=q.effective_date or valuation_date,
        termination_date=q.maturity_date,
        pay_notional=q.non_csa_notional,
        receive_notional=q.non_csa_notional * fx_spot,
        csa=q.csa_ccy,
        pay_spread=q.basis_spread if q.spread_on_non_csa_leg else 0.0,
        receive_spread=0.0 if q.spread_on_non_csa_leg else q.basis_spread,
        pay_freq=q.freq,
        receive_freq=q.freq,
        pay_index=q.non_csa_index,
        receive_index=q.csa_index,
    )
    # a calibration instrument: see calibrate_curve
    cfs, obs = expand_xccy_swap_to_cashflows(spec, calendars=calendars, valuation_date=valuation_date, emit_all_obs=False)
    return max(r.pay_date for r in cfs), list(cfs), list(obs)


def calibrate_xccy_basis_curve(
    quotes: Sequence[XccyBasisQuote],
    *,
    valuation_date: date,
    curve_id: str,
    calendars: Mapping[str, Calendar],
    base_market: MarketData,
    interp_method: str = "LOG_LINEAR_DF",
    model_id: str = DEFAULT_MODEL_ID,
    scenario_id: str = "BASE",
    initial_guess: float = 0.03,
    bump_bp: float = 0.1,
    tol: float = 1e-10,
    max_iter: int = 20,
    pricing_dir: Path | None = None,
) -> CalibrationResult:
    """Calibrate cross-CSA discount curve ``curve_id`` via Pure ``tradePvsInCcy(csa_ccy)``."""
    t0 = time.perf_counter()
    if not quotes:
        raise ValueError("quotes must be non-empty")
    csa_ccy = quotes[0].csa_ccy
    non_csa_ccy = quotes[0].non_csa_ccy
    b_rate = require_finite("bump_bp", bump_bp) * 1e-4
    if b_rate <= 0.0:
        raise ValueError("bump_bp must be > 0")

    for s in base_market.scenarios:
        if s.scenario_id == scenario_id and s.valuation_date != valuation_date:
            raise ValueError(
                f"Scenario {scenario_id!r} in base_market has valuation_date={s.valuation_date}, "
                f"expected {valuation_date}; pass a distinct scenario_id"
            )

    # the notionals are set at the market's spot quote (MD_QUOTE, MD~FX~<PAIR>~SPOT), a fixing, not a model value;
    # the legs are then converted at the model's rate today (MM_FX_TODAY) by the database
    fx_spot = fx_spot_quote(base_market, non_csa_ccy, csa_ccy, market_id=scenario_id)

    expanded: list[tuple[date, XccyBasisQuote, list[CashflowRow], list[OisObsRow]]] = []
    all_cashflows: list[CashflowRow] = []
    all_obs: list[OisObsRow] = []
    for q in quotes:
        if q.csa_ccy != csa_ccy or q.non_csa_ccy != non_csa_ccy:
            raise ValueError("All XccyBasisQuotes must share (non_csa_ccy, csa_ccy)")
        k_date, cfs, obs = expand_xccy_quote(q, fx_spot=fx_spot, valuation_date=valuation_date, calendars=calendars)
        expanded.append((k_date, q, list(cfs), list(obs)))
        all_cashflows.extend(cfs)
        all_obs.extend(obs)

    expanded.sort(key=lambda item: item[0])
    knot_dates = [item[0] for item in expanded]
    if len(set(knot_dates)) != len(knot_dates):
        raise ValueError(f"XCCY basis quotes produced duplicate pillar dates: {knot_dates}")

    # every knot of the scenario stays in the solve except the BASE layer of the curve being solved: the curve's
    # other layers (jumps, spreads) are part of it and price alongside the solved pillars (review B2)
    bg_knots = [
        k
        for k in base_market.curve_knots
        if k.model_id == model_id and k.scenario_id == scenario_id
        and not (k.curve_id == curve_id and k.layer_id == BUMP_LAYER_ID)
    ]
    active_disc: dict[tuple[str, str, str], DiscountBinding] = {}
    other_disc: dict[tuple[str, str, str], DiscountBinding] = {}
    for db in base_market.discount_bindings:
        target = active_disc if db.model_id == model_id else other_disc
        target[(db.model_id, db.ccy, db.csa)] = db
    existing = active_disc.get((model_id, non_csa_ccy, csa_ccy))
    if existing is not None and existing.discount_curve_id != curve_id:
        # the same rule as calibrate_curve: a binding already in the market is kept, never overwritten in silence (N5)
        raise ValueError(
            f"MM_DISCOUNT_BINDING ({model_id!r}, {non_csa_ccy!r}, {csa_ccy!r}) already names "
            f"{existing.discount_curve_id!r}; pass curve_id={existing.discount_curve_id!r} or drop that binding"
        )
    active_disc[(model_id, non_csa_ccy, csa_ccy)] = DiscountBinding(non_csa_ccy, curve_id, csa_ccy, model_id)
    active_idx: dict[tuple[str, str], IndexBinding] = {}
    other_idx: dict[tuple[str, str], IndexBinding] = {}
    for ib in base_market.index_bindings:
        target = active_idx if ib.model_id == model_id else other_idx
        target[(ib.model_id, ib.rate_index)] = ib
    n = len(expanded)
    param_map = UniformCurveParamMap(
        curve_id, valuation_date, knot_dates, interp_method=interp_method, initial_rates=[float(initial_guess)] * n
    )
    solve_market = dataclasses.replace(
        base_market,
        scenarios=tuple(sc for sc in base_market.scenarios if sc.scenario_id == scenario_id),
        curve_knots=tuple(bg_knots),
        discount_bindings=tuple(active_disc.values()),
        index_bindings=tuple(active_idx.values()),
    )
    residuals = QuotePvResiduals(
        all_cashflows,
        all_obs,
        [(q.quote_id, non_csa_ccy, csa_ccy, q.non_csa_notional * fx_spot) for _kd, q, _cfs, _obs in expanded],
        model_id=model_id,
        pricing_dir=pricing_dir,
        reporting_ccy=csa_ccy,
    )
    fit = MarketFitter(param_map, solver=SquareNewtonSolver(tol=tol, max_iter=max_iter), bump=b_rate).fit(
        solve_market, residuals, model_id=model_id, scenario_id=scenario_id
    )
    z = list(fit.params)
    final_rel = fit.max_abs_residual
    iters_done = fit.iterations
    calibrated_knots = tuple(CurveKnot(curve_id, i, kd, z[i], interp_method, scenario_id, model_id) for i, kd in enumerate(knot_dates))
    # d(knot) / d(basis quote), as calibrate_curve reports it: one more pricing run of the quotes with their
    # spreads moved, and the fit's own sensitivity (FitResult.input_jacobian)
    quote_shift = 1e-6
    ordered = [q for _kd, q, _cfs, _obs in expanded]
    names = [q.name_at(valuation_date) for q in ordered]
    if len(set(names)) != len(names):
        raise ValueError(f"calibration quotes must have distinct names, got {names}")
    moved_cfs: list[CashflowRow] = []
    moved_obs: list[OisObsRow] = []
    for q in ordered:
        _d, cfs_q, obs_q = expand_xccy_quote(
            q.shifted(q.quote_id + "__Q", quote_shift), fx_spot=fx_spot, valuation_date=valuation_date, calendars=calendars
        )
        moved_cfs.extend(cfs_q)
        moved_obs.extend(obs_q)
    moved = QuotePvResiduals(
        moved_cfs,
        moved_obs,
        [(q.quote_id + "__Q", non_csa_ccy, csa_ccy, q.non_csa_notional * fx_spot) for q in ordered],
        model_id=model_id,
        pricing_dir=pricing_dir,
        reporting_ccy=csa_ccy,
    )(fit.patch.apply_to(solve_market), [scenario_id])[scenario_id]
    quote_jacobian = fit.input_jacobian(names, own_quote_derivatives(fit.residuals, moved, quote_shift))

    # the solved pillars replace the curve's own rows; every other table of the caller's market returns as it came
    out_market = dataclasses.replace(
        fit.patch.apply_to(base_market),
        discount_bindings=tuple(other_disc.values()) + tuple(active_disc.values()),
        index_bindings=tuple(other_idx.values()) + tuple(active_idx.values()),
    )
    return CalibrationResult(
        curve_id=curve_id,
        model_id=model_id,
        scenario_id=scenario_id,
        valuation_date=valuation_date,
        knots=calibrated_knots,
        market_data=out_market,
        max_rel_residual=final_rel,
        iterations=iters_done,
        elapsed_seconds=time.perf_counter() - t0,
        pricing_runs=fit.pricing_runs,
        quote_jacobian=quote_jacobian,
    )


# -- the quote table: quotes snapped, shocked and read back by name (MD_QUOTE) ------------------------------------------
_QUOTE_VALUE_FIELD = {
    DepositQuote: "rate", SwapQuote: "fixed_rate", OisQuote: "fixed_rate", XccyBasisQuote: "basis_spread", FxSpotQuote: "rate",
}


def _value_field(q: Any) -> str:
    field = _QUOTE_VALUE_FIELD.get(type(q))
    if field is None:
        raise TypeError(f"{type(q).__name__} is not a quote the quote table holds")
    return field


def quote_rows(quotes: Sequence[Any], market_id: str, valuation_date: date | None = None) -> tuple[QuoteRow, ...]:
    """The quotes as rows of ``MD_QUOTE`` for one market: each quote's market-data name and its quoted value.

    The quotes keep the instrument (dates, frequencies, index); the table keeps the number. Two quotes that read as
    one name are refused: a name holds one quote.
    """
    rows = tuple(QuoteRow(market_id, q.name_at(valuation_date), getattr(q, _value_field(q))) for q in quotes)
    names = [r.name for r in rows]
    twice = sorted({n for n in names if names.count(n) > 1})
    if twice:
        raise ValueError(f"quotes of market {market_id!r} share a name: {twice}; a name holds one quote")
    return rows


def quotes_from_rows(
    quotes: Sequence[Any], rows: Sequence[QuoteRow], market_id: str, valuation_date: date | None = None
) -> tuple[Any, ...]:
    """The same quotes with the values ``MD_QUOTE`` holds for ``market_id``, joined by name: what a fit of that market reads.

    A quote the market has no row for is refused, never left at its own value; so is a name the market holds twice.
    """
    held: dict[str, float] = {}
    for r in rows:
        if r.market_id != market_id:
            continue
        if r.name in held:
            raise ValueError(f"DUPLICATE_KEY: MD_QUOTE {r.name} in market {market_id}")
        held[r.name] = r.value
    out = []
    for q in quotes:
        name = q.name_at(valuation_date)
        if name not in held:
            raise KeyError(f"MD_QUOTE holds no {name} in market {market_id!r}")
        out.append(dataclasses.replace(q, **{_value_field(q): held[name]}))
    return tuple(out)


def shocked_quote_rows(
    rows: Sequence[QuoteRow], from_market_id: str, to_market_id: str, shifts: Mapping[str, float]
) -> tuple[QuoteRow, ...]:
    """A new market's rows: every quote of ``from_market_id`` under ``to_market_id``, those ``shifts`` names moved by its shift.

    A shift names a quote by its market-data name; one the market does not hold is refused.
    """
    base = [r for r in rows if r.market_id == from_market_id]
    unknown = sorted(set(shifts) - {r.name for r in base})
    if unknown:
        raise KeyError(f"shift names quotes market {from_market_id!r} does not hold: {unknown}")
    return tuple(QuoteRow(to_market_id, r.name, r.value + shifts.get(r.name, 0.0)) for r in base)
