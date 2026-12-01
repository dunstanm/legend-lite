"""Instrument specs and pure-data cashflow expansion for linear interest-rate products."""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass
from datetime import date

from pricing.dates.calendars import BDConvention, Calendar, CalendarSpec
from pricing.dates.schedule import build_leg_schedule, default_day_counts_for_ccy
from pricing.instruments.rows import CashflowRow
from pricing.market.symbols import (
    DEFAULT_PAYMENT_CALENDAR_BY_CCY,
    default_term_index,
    get_index_convention,
    normalize_ccy,
    normalize_csa,
    normalize_rate_index,
    require_finite,
    resolve_swap_freqs,
)


@dataclass(frozen=True, slots=True)
class SwapSpec:
    """Vanilla fixed-vs-floating interest rate swap contract specification.

    ``direction`` is ``+1.0`` for a payer swap (pay fixed, receive float) and
    ``-1.0`` for a receiver swap (receive fixed, pay float).
    """

    trade_id: str
    ccy: str
    effective_date: date
    termination_date: date
    notional: float
    fixed_rate: float
    direction: float = 1.0
    csa: str | None = None
    fixed_freq: str | None = None  # None: the currency's default (symbols.DEFAULT_SWAP_FREQS_BY_CCY)
    float_freq: str | None = None  # None: the named term index's tenor, else the currency's default
    fixed_dc: str | None = None
    float_dc: str | None = None
    rate_index: str | None = None
    float_spread: float = 0.0
    roll_convention: str | BDConvention = BDConvention.MOD_FOLLOWING
    date_gen_rule: str = "BACKWARD"
    end_of_month: bool = False
    fixed_payment_lag_days: int = 0
    float_payment_lag_days: int = 0
    fixing_lag_days: int | None = None
    fixed_first_stub_date: date | None = None
    fixed_last_stub_date: date | None = None
    float_first_stub_date: date | None = None
    float_last_stub_date: date | None = None

    def __post_init__(self) -> None:
        if not self.trade_id.strip():
            raise ValueError("trade_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        fixed_freq, float_freq = resolve_swap_freqs(ccy, self.fixed_freq, self.float_freq, self.rate_index)
        object.__setattr__(self, "fixed_freq", fixed_freq)
        object.__setattr__(self, "float_freq", float_freq)
        if self.termination_date <= self.effective_date:
            raise ValueError("termination_date must be > effective_date")
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError(f"notional must be > 0, got {self.notional}")
        require_finite("fixed_rate", self.fixed_rate)
        require_finite("float_spread", self.float_spread)
        if self.direction not in (-1.0, 1.0):
            raise ValueError(f"direction must be +1.0 (payer) or -1.0 (receiver), got {self.direction}")
        if self.fixing_lag_days is not None and self.fixing_lag_days > 0:
            raise ValueError(
                f"fixing_lag_days must be <= 0 (in-advance fixing), got {self.fixing_lag_days}"
            )
        if self.rate_index is not None:
            object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))


def expand_swap_to_cashflows(
    spec: SwapSpec,
    *,
    calendars: Mapping[str, Calendar],
    valuation_date: date | None = None,
    payment_calendar: CalendarSpec | None = None,
    fixing_calendar: CalendarSpec | None = None,
) -> tuple[CashflowRow, ...]:
    """Expand a :class:`SwapSpec` into canonical ``PR_CASHFLOW`` rows.

    Fixed-leg coupons have ``pay_receive = -spec.direction``; float-leg coupons have
    ``pay_receive = +spec.direction``. If ``valuation_date`` is given, periods with
    ``pay_date <= valuation_date`` are excluded at expansion time (Pure also filters
    ``payDate > valuationDate`` per scenario).
    """
    from pricing.dates.schedule import tenor_to_months

    # a SwapSpec is a term-index swap, so its fixed leg takes the IRS convention (USD 30/360, EUR 30E/360,
    # GBP/JPY/AUD/CAD ACT/365F); the OIS table is for OisSwapSpec (review S1, 2026-12-01)
    default_fixed_dc, default_float_dc = default_day_counts_for_ccy(spec.ccy, "IRS")
    fixed_dc = spec.fixed_dc or default_fixed_dc

    if spec.rate_index is not None:
        idx_conv = get_index_convention(spec.rate_index)
        if idx_conv.ccy != spec.ccy:
            raise ValueError(
                f"rate_index {idx_conv.rate_index} is {idx_conv.ccy}, expected swap ccy {spec.ccy}"
            )
    else:
        idx_name = default_term_index(spec.ccy, tenor_to_months(spec.float_freq))
        idx_conv = get_index_convention(idx_name)

    if idx_conv.kind != "TERM":
        raise ValueError(
            f"SwapSpec requires a TERM rate index for PR_CASHFLOW.COUPON_TYPE='TERM_INDEX', "
            f"got {idx_conv.rate_index} ({idx_conv.kind})"
        )
    if tenor_to_months(idx_conv.tenor) != tenor_to_months(spec.float_freq):
        raise ValueError(
            f"SwapSpec rate_index {idx_conv.rate_index} tenor ({idx_conv.tenor}) contradicts "
            f"float_freq ({spec.float_freq})"
        )

    float_dc = spec.float_dc or idx_conv.day_count or default_float_dc
    pay_cal: CalendarSpec = (
        payment_calendar
        if payment_calendar is not None
        else DEFAULT_PAYMENT_CALENDAR_BY_CCY.get(spec.ccy, idx_conv.payment_calendar)
    )
    fix_cal: CalendarSpec = fixing_calendar if fixing_calendar is not None else idx_conv.fixing_calendar
    fix_lag = idx_conv.fixing_lag_days if spec.fixing_lag_days is None else spec.fixing_lag_days
    if fix_lag > 0:
        raise ValueError(f"fixing_lag_days must be <= 0 (in-advance fixing), got {fix_lag}")

    fixed_periods = build_leg_schedule(
        spec.effective_date,
        spec.termination_date,
        calendars=calendars,
        freq=spec.fixed_freq,
        day_count=fixed_dc,
        payment_calendar=pay_cal,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=spec.fixed_payment_lag_days,
        first_stub_date=spec.fixed_first_stub_date,
        last_stub_date=spec.fixed_last_stub_date,
        coupon_type="FIXED",
    )

    float_periods = build_leg_schedule(
        spec.effective_date,
        spec.termination_date,
        calendars=calendars,
        freq=spec.float_freq,
        day_count=float_dc,
        payment_calendar=pay_cal,
        fixing_calendar=fix_cal,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=spec.float_payment_lag_days,
        fixing_lag_days=fix_lag,
        first_stub_date=spec.float_first_stub_date,
        last_stub_date=spec.float_last_stub_date,
        coupon_type="TERM_INDEX",
    )

    rows: list[CashflowRow] = []
    fixed_sign = -spec.direction
    float_sign = spec.direction

    for p in fixed_periods:
        rows.append(
            CashflowRow(
                trade_id=spec.trade_id,
                leg_id="FIXED",
                cf_idx=p.period_idx,
                ccy=spec.ccy,
                csa=spec.csa,
                coupon_type="FIXED",
                rate_index=None,
                accrual_start_date=p.accrual_start_date,
                accrual_end_date=p.accrual_end_date,
                fixing_date=None,
                obs_start_date=None,
                obs_end_date=None,
                pay_date=p.pay_date,
                dcf=p.dcf,
                obs_dcf=None,
                notional=spec.notional,
                fixed_rate=spec.fixed_rate,
                spread=0.0,
                pay_receive=fixed_sign,
            )
        )

    for p in float_periods:
        rows.append(
            CashflowRow(
                trade_id=spec.trade_id,
                leg_id="FLOAT",
                cf_idx=p.period_idx,
                ccy=spec.ccy,
                csa=spec.csa,
                coupon_type="TERM_INDEX",
                rate_index=idx_conv.rate_index,
                accrual_start_date=p.accrual_start_date,
                accrual_end_date=p.accrual_end_date,
                fixing_date=p.fixing_date,
                obs_start_date=p.obs_start_date,
                obs_end_date=p.obs_end_date,
                pay_date=p.pay_date,
                dcf=p.dcf,
                obs_dcf=p.obs_dcf,
                notional=spec.notional,
                fixed_rate=0.0,
                spread=spec.float_spread,
                pay_receive=float_sign,
            )
        )

    return tuple(rows)
