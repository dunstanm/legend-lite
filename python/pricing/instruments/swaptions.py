"""European swaption contractual spec and SOD ``PR_SWAPTION`` / ``PR_SWAPTION_LEG`` expander."""

from __future__ import annotations

import datetime as dt
from collections.abc import Mapping
from dataclasses import dataclass

from pricing.dates.calendars import BDConvention, Calendar, CalendarSpec, normalize_convention, resolve_calendar
from pricing.dates.schedule import add_months, add_tenor, tenor_to_months
from pricing.dates.vol_clock import default_cut_for_ccy, to_utc_datetime
from pricing.instruments.rates import OisSwapSpec, SwapSpec, expand_ois_swap_to_cashflows, expand_swap_to_cashflows
from pricing.instruments.rows import SwaptionLegRow, SwaptionRow
from pricing.market.symbols import (
    DEFAULT_PAYMENT_CALENDAR_BY_CCY,
    default_ois_index,
    get_index_convention,
    normalize_ccy,
    normalize_csa,
    normalize_rate_index,
    require_finite,
)


@dataclass(frozen=True, slots=True)
class SwaptionSpec:
    """High-level contractual specification for a European swaption (physical or cash-settled)."""

    trade_id: str
    ccy: str
    expiry: dt.date | dt.datetime | str | int
    swap_tenor: str | int
    strike: float
    notional: float
    is_payer: bool = True
    settlement_type: str = "PHYSICAL"
    rate_index: str | None = None
    csa: str | None = None
    expiry_cut: dt.time | str | None = None
    settle_date: dt.date | None = None
    spot_lag_days: int = 2
    fixed_freq: str | int | None = None
    float_freq: str | int | None = None
    fixed_day_count: str | None = None
    float_day_count: str | None = None
    roll_convention: BDConvention | str = BDConvention.MOD_FOLLOWING
    spread: float = 0.0
    pay_receive: float = 1.0
    exercise_decision: str | None = None
    exercise_ts: dt.datetime | None = None
    settlement_rate: float | None = None


def expand_swaption_to_rows(
    spec: SwaptionSpec,
    *,
    calendars: Mapping[str, Calendar],
    valuation_date: dt.date | None = None,
    payment_calendar: CalendarSpec | None = None,
    fixing_calendar: CalendarSpec | None = None,
) -> tuple[SwaptionRow, tuple[SwaptionLegRow, ...]]:
    """Expand a :class:`SwaptionSpec` into ``(SwaptionRow, tuple[SwaptionLegRow, ...])``."""
    ccy = normalize_ccy(spec.ccy)
    csa = normalize_csa(spec.csa) if spec.csa is not None else ccy
    require_finite("SwaptionSpec.strike", spec.strike)
    require_finite("SwaptionSpec.notional", spec.notional)
    require_finite("SwaptionSpec.spread", spec.spread)
    if spec.notional <= 0.0:
        raise ValueError(f"Swaption notional must be > 0, got {spec.notional}")
    if spec.pay_receive not in (-1.0, 1.0):
        raise ValueError(f"Swaption pay_receive must be -1.0 or +1.0, got {spec.pay_receive}")

    idx_code = normalize_rate_index(spec.rate_index) if spec.rate_index else default_ois_index(ccy)
    idx_conv = get_index_convention(idx_code)
    if idx_conv.ccy != ccy:
        raise ValueError(f"rate_index {idx_conv.rate_index} is {idx_conv.ccy}, expected swaption ccy {ccy}")
    is_ois = idx_conv.kind == "OIS"
    cut = spec.expiry_cut if spec.expiry_cut is not None else default_cut_for_ccy(ccy)

    pay_cal_spec: CalendarSpec = (
        payment_calendar
        if payment_calendar is not None
        else DEFAULT_PAYMENT_CALENDAR_BY_CCY.get(ccy, idx_conv.payment_calendar)
    )
    fix_cal_spec: CalendarSpec = fixing_calendar if fixing_calendar is not None else idx_conv.fixing_calendar
    fix_cal = resolve_calendar(fix_cal_spec, calendars)
    pay_cal = resolve_calendar(pay_cal_spec, calendars)
    conv = normalize_convention(spec.roll_convention)

    if isinstance(spec.expiry, dt.datetime):
        expiry_date = spec.expiry.date()
        expiry_ts = to_utc_datetime(spec.expiry)
    elif isinstance(spec.expiry, dt.date):
        expiry_date = spec.expiry
        expiry_ts = to_utc_datetime(expiry_date, cut)
    else:
        if valuation_date is None:
            raise ValueError("valuation_date is required when SwaptionSpec.expiry is a relative tenor")
        expiry_date = fix_cal.adjust(add_tenor(valuation_date, spec.expiry), conv)
        expiry_ts = to_utc_datetime(expiry_date, cut)

    if spec.settle_date is not None:
        settle_date = spec.settle_date
    else:
        settle_date = pay_cal.advance_business_days(expiry_date, spec.spot_lag_days, convention=conv)

    tenor_months = tenor_to_months(spec.swap_tenor)
    fix_freq_m = (
        tenor_to_months(spec.fixed_freq)
        if spec.fixed_freq is not None
        else (12 if is_ois else (6 if ccy in ("USD", "GBP", "JPY", "AUD", "CAD") else 12))
    )
    if fix_freq_m < 1 or 12 % fix_freq_m != 0:
        raise ValueError(f"Fixed coupon period {fix_freq_m}M must divide 12 evenly for integer cash_freq")
    cash_freq = 12 // fix_freq_m
    fix_freq_str = f"{fix_freq_m}M"
    termination_date = add_months(settle_date, tenor_months)
    direction = 1.0 if spec.is_payer else -1.0

    if is_ois:
        flt_freq_str = (
            f"{tenor_to_months(spec.float_freq)}M" if spec.float_freq is not None else "1Y"
        )
        und_ois = OisSwapSpec(
            trade_id=spec.trade_id,
            ccy=ccy,
            effective_date=settle_date,
            termination_date=termination_date,
            notional=spec.notional,
            fixed_rate=spec.strike,
            direction=direction,
            csa=csa,
            fixed_freq=fix_freq_str,
            float_freq=flt_freq_str,
            fixed_dc=spec.fixed_day_count,
            float_dc=spec.float_day_count,
            rate_index=idx_code,
            float_spread=spec.spread,
            roll_convention=conv,
        )
        raw_cfs, _ = expand_ois_swap_to_cashflows(
            und_ois,
            calendars=calendars,
            valuation_date=None,
            payment_calendar=pay_cal_spec,
            fixing_calendar=fix_cal_spec,
        )
    else:
        flt_freq_str = (
            f"{tenor_to_months(spec.float_freq)}M" if spec.float_freq is not None else idx_conv.tenor
        )
        und_swap = SwapSpec(
            trade_id=spec.trade_id,
            ccy=ccy,
            effective_date=settle_date,
            termination_date=termination_date,
            notional=spec.notional,
            fixed_rate=spec.strike,
            direction=direction,
            csa=csa,
            fixed_freq=fix_freq_str,
            float_freq=flt_freq_str,
            fixed_dc=spec.fixed_day_count,
            float_dc=spec.float_day_count,
            rate_index=idx_code,
            float_spread=spec.spread,
            roll_convention=conv,
        )
        raw_cfs = expand_swap_to_cashflows(
            und_swap,
            calendars=calendars,
            valuation_date=None,
            payment_calendar=pay_cal_spec,
            fixing_calendar=fix_cal_spec,
        )

    fixed_cnt = sum(1 for c in raw_cfs if c.coupon_type == "FIXED")
    if fixed_cnt < 1:
        raise ValueError(f"Underlying swap must span at least 1 fixed period, got fixed_cnt={fixed_cnt}")
    st_norm = spec.settlement_type.strip().upper()
    if st_norm == "CASH" and tenor_months * cash_freq != fixed_cnt * 12:
        raise ValueError(
            f"CASH swaption {spec.trade_id!r} requires swap_tenor_months * cash_freq == fixed_cnt * 12 "
            f"(got {tenor_months} * {cash_freq} vs {fixed_cnt} * 12)"
        )
    und_legs = tuple(
        SwaptionLegRow(
            trade_id=c.trade_id,
            leg_id=c.leg_id,
            cf_idx=c.cf_idx,
            ccy=c.ccy,
            csa=c.csa,
            coupon_type=c.coupon_type,
            rate_index=c.rate_index,
            accrual_start_date=c.accrual_start_date,
            accrual_end_date=c.accrual_end_date,
            fixing_date=c.fixing_date,
            obs_start_date=c.obs_start_date,
            obs_end_date=c.obs_end_date,
            pay_date=c.pay_date,
            dcf=c.dcf,
            obs_dcf=c.obs_dcf,
            notional=c.notional,
            fixed_rate=c.fixed_rate,
            spread=c.spread,
        )
        for c in raw_cfs
    )
    swp_row = SwaptionRow(
        trade_id=spec.trade_id,
        ccy=ccy,
        csa=csa,
        rate_index=idx_code,
        expiry_ts=expiry_ts,
        settle_date=settle_date,
        swap_tenor_months=tenor_months,
        cash_freq=cash_freq,
        n_periods=fixed_cnt,
        settlement_type=spec.settlement_type,
        strike=spec.strike,
        notional=spec.notional,
        is_payer=bool(spec.is_payer),
        pay_receive=spec.pay_receive,
        exercise_decision=spec.exercise_decision,
        exercise_ts=spec.exercise_ts,
        settlement_rate=spec.settlement_rate,
    )
    return swp_row, und_legs
