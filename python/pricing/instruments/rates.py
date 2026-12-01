"""Instrument specs and pure-data cashflow expansion for linear interest-rate products."""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass
from datetime import date, timedelta

from pricing.dates.calendars import BDConvention, Calendar, CalendarSpec, resolve_calendar, normalize_convention
from pricing.dates.schedule import (
    build_leg_schedule,
    default_day_counts_for_ccy,
    imm_date,
    imm_quarter_end,
    tenor_to_months,
    year_fraction,
)
from pricing.instruments.rows import CashflowRow, OisObsRow
from pricing.market.data import ConvexityAdjustmentRow
from pricing.market.symbols import (
    DEFAULT_MODEL_ID,
    DEFAULT_PAYMENT_CALENDAR_BY_CCY,
    default_ois_index,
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


def _business_days_in_half_open(cal: Calendar, start: date, end: date) -> list[date]:
    days: list[date] = []
    cur = start
    while cur < end:
        if cal.is_business_day(cur):
            days.append(cur)
        cur += timedelta(days=1)
    return days


@dataclass(frozen=True, slots=True)
class OisSwapSpec:
    """Overnight-indexed compounded swap specification (e.g. SOFR, ESTR, SONIA).

    ``direction`` is ``+1.0`` for payer (pay fixed, receive OIS) and ``-1.0`` for receiver.
    Supports ISDA lookback (with or without observation shift), lockout, and payment lag.
    """

    trade_id: str
    ccy: str
    effective_date: date
    termination_date: date
    notional: float
    fixed_rate: float
    direction: float = 1.0
    csa: str | None = None
    fixed_freq: str = "1Y"
    float_freq: str = "1Y"
    fixed_dc: str | None = None
    float_dc: str | None = None
    rate_index: str | None = None
    float_spread: float = 0.0
    roll_convention: str | BDConvention = BDConvention.MOD_FOLLOWING
    date_gen_rule: str = "BACKWARD"
    end_of_month: bool = False
    fixed_payment_lag_days: int | None = None
    float_payment_lag_days: int | None = None
    lookback_days: int = 0
    observation_shift: bool = True
    lockout_days: int = 0
    first_stub_date: date | None = None
    last_stub_date: date | None = None

    def __post_init__(self) -> None:
        if not self.trade_id.strip():
            raise ValueError("trade_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if self.termination_date <= self.effective_date:
            raise ValueError("termination_date must be > effective_date")
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError(f"notional must be > 0, got {self.notional}")
        require_finite("fixed_rate", self.fixed_rate)
        require_finite("float_spread", self.float_spread)
        if self.direction not in (-1.0, 1.0):
            raise ValueError(f"direction must be +1.0 or -1.0, got {self.direction}")
        if self.lookback_days < 0 or self.lockout_days < 0:
            raise ValueError("lookback_days and lockout_days must be >= 0")
        if self.rate_index is not None:
            object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))


def expand_ois_swap_to_cashflows(
    spec: OisSwapSpec,
    *,
    calendars: Mapping[str, Calendar],
    valuation_date: date | None = None,
    payment_calendar: CalendarSpec | None = None,
    fixing_calendar: CalendarSpec | None = None,
    emit_all_obs: bool = True,
) -> tuple[tuple[CashflowRow, ...], tuple[OisObsRow, ...]]:
    """Expand an :class:`OisSwapSpec` into ``(cashflows, ois_obs)``.

    Every OIS period emits its daily compounding ``OisObsRow`` schedule (``emit_all_obs=True``, the
    default): the rows are contract facts, so a rolled trade prices on every later valuation date
    without being rolled again, and Pure refuses a coupon whose schedule has a row missing
    (``MISSING_FIXING``). With ``emit_all_obs=False`` only periods seasoned on ``valuation_date``
    emit rows and future periods telescope on the projection curve; such a trade must be rolled
    again once a period becomes seasoned.
    """
    default_fixed_dc, default_float_dc = default_day_counts_for_ccy(spec.ccy, "OIS")
    fixed_dc = spec.fixed_dc or default_fixed_dc

    idx_name = spec.rate_index if spec.rate_index is not None else default_ois_index(spec.ccy)
    idx_conv = get_index_convention(idx_name)
    if idx_conv.ccy != spec.ccy:
        raise ValueError(f"rate_index {idx_conv.rate_index} is {idx_conv.ccy}, expected swap ccy {spec.ccy}")
    if idx_conv.kind != "OIS":
        raise ValueError(f"OisSwapSpec requires an OIS rate index, got {idx_conv.rate_index} ({idx_conv.kind})")

    float_dc = spec.float_dc or idx_conv.day_count or default_float_dc
    pay_cal_spec: CalendarSpec = (
        payment_calendar
        if payment_calendar is not None
        else DEFAULT_PAYMENT_CALENDAR_BY_CCY.get(spec.ccy, idx_conv.payment_calendar)
    )
    fix_cal_spec: CalendarSpec = fixing_calendar if fixing_calendar is not None else idx_conv.fixing_calendar
    fix_cal = resolve_calendar(fix_cal_spec, calendars)
    fix_pay_lag = idx_conv.default_payment_lag_days if spec.fixed_payment_lag_days is None else spec.fixed_payment_lag_days
    flt_pay_lag = idx_conv.default_payment_lag_days if spec.float_payment_lag_days is None else spec.float_payment_lag_days

    fixed_periods = build_leg_schedule(
        spec.effective_date,
        spec.termination_date,
        calendars=calendars,
        freq=spec.fixed_freq,
        day_count=fixed_dc,
        payment_calendar=pay_cal_spec,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=fix_pay_lag,
        first_stub_date=spec.first_stub_date,
        last_stub_date=spec.last_stub_date,
        coupon_type="FIXED",
    )
    float_periods = build_leg_schedule(
        spec.effective_date,
        spec.termination_date,
        calendars=calendars,
        freq=spec.float_freq,
        day_count=float_dc,
        payment_calendar=pay_cal_spec,
        fixing_calendar=fix_cal_spec,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=flt_pay_lag,
        first_stub_date=spec.first_stub_date,
        last_stub_date=spec.last_stub_date,
        coupon_type="FIXED",
    )

    cf_rows: list[CashflowRow] = []
    obs_rows: list[OisObsRow] = []
    fixed_sign = -spec.direction
    float_sign = spec.direction

    for p in fixed_periods:
        cf_rows.append(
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
        if spec.lookback_days > 0 and spec.observation_shift:
            obs_s = fix_cal.advance_business_days(p.accrual_start_date, -spec.lookback_days, BDConvention.PRECEDING)
            obs_e = fix_cal.advance_business_days(p.accrual_end_date, -spec.lookback_days, BDConvention.PRECEDING)
            obs_dcf = year_fraction(obs_s, obs_e, float_dc)
        else:
            obs_s = p.accrual_start_date
            obs_e = p.accrual_end_date
            obs_dcf = p.dcf

        cf_rows.append(
            CashflowRow(
                trade_id=spec.trade_id,
                leg_id="FLOAT",
                cf_idx=p.period_idx,
                ccy=spec.ccy,
                csa=spec.csa,
                coupon_type="OIS_COMPOUNDED",
                rate_index=idx_conv.rate_index,
                accrual_start_date=p.accrual_start_date,
                accrual_end_date=p.accrual_end_date,
                fixing_date=None,
                obs_start_date=obs_s,
                obs_end_date=obs_e,
                pay_date=p.pay_date,
                dcf=p.dcf,
                obs_dcf=obs_dcf,
                notional=spec.notional,
                fixed_rate=0.0,
                spread=spec.float_spread,
                pay_receive=float_sign,
            )
        )

        first_fix_base = fix_cal.adjust(obs_s, BDConvention.PRECEDING) if not fix_cal.is_business_day(obs_s) else obs_s
        first_fix_d = (
            fix_cal.advance_business_days(first_fix_base, -spec.lookback_days, BDConvention.PRECEDING)
            if (spec.lookback_days > 0 and not spec.observation_shift)
            else first_fix_base
        )
        needs_obs = valuation_date is not None and (obs_s < valuation_date or first_fix_d < valuation_date)
        if emit_all_obs or needs_obs:
            bdays = _business_days_in_half_open(fix_cal, obs_s, obs_e)
            if not bdays:
                raise ValueError(f"No business days found in OIS observation interval [{obs_s}, {obs_e})")
            lock_idx = len(bdays) - 1 - spec.lockout_days if spec.lockout_days > 0 else len(bdays)
            intervals: list[tuple[date, date, date]] = []
            if bdays[0] > obs_s:
                pre_base = fix_cal.adjust(obs_s, BDConvention.PRECEDING)
                pre_fix = (
                    fix_cal.advance_business_days(pre_base, -spec.lookback_days, BDConvention.PRECEDING)
                    if (spec.lookback_days > 0 and not spec.observation_shift)
                    else pre_base
                )
                intervals.append((obs_s, bdays[0], pre_fix))
            for i, bday in enumerate(bdays):
                next_bd = bdays[i + 1] if i + 1 < len(bdays) else obs_e
                eff_bd = bdays[min(i, max(0, lock_idx))]
                fix_d = (
                    fix_cal.advance_business_days(eff_bd, -spec.lookback_days, BDConvention.PRECEDING)
                    if (spec.lookback_days > 0 and not spec.observation_shift)
                    else eff_bd
                )
                intervals.append((bday, next_bd, fix_d))

            for o_idx, (acc_s, acc_e, fix_d) in enumerate(intervals):
                w_dcf = year_fraction(acc_s, acc_e, float_dc)
                obs_rows.append(
                    OisObsRow(
                        trade_id=spec.trade_id,
                        leg_id="FLOAT",
                        cf_idx=p.period_idx,
                        obs_idx=o_idx,
                        accrual_start_date=acc_s,
                        accrual_end_date=acc_e,
                        fixing_date=fix_d,
                        weight_dcf=w_dcf,
                    )
                )

    return tuple(cf_rows), tuple(obs_rows)


@dataclass(frozen=True, slots=True)
class FraSpec:
    """Single-period Forward Rate Agreement (ISDA advance settlement at start/pay date).

    ``direction`` is ``+1.0`` for payer (receives ``L - fixed_rate``) and ``-1.0`` for receiver.
    """

    trade_id: str
    ccy: str
    effective_date: date
    termination_date: date
    notional: float
    fixed_rate: float
    direction: float = 1.0
    csa: str | None = None
    day_count: str | None = None
    rate_index: str | None = None
    spread: float = 0.0
    fixing_lag_days: int | None = None
    pay_date: date | None = None
    roll_convention: str | BDConvention = BDConvention.MOD_FOLLOWING

    def __post_init__(self) -> None:
        if not self.trade_id.strip():
            raise ValueError("trade_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if self.termination_date <= self.effective_date:
            raise ValueError("termination_date must be > effective_date")
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError(f"notional must be > 0, got {self.notional}")
        require_finite("fixed_rate", self.fixed_rate)
        require_finite("spread", self.spread)
        if self.direction not in (-1.0, 1.0):
            raise ValueError("direction must be +1.0 or -1.0")
        if self.rate_index is not None:
            object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))
        if self.fixing_lag_days is not None and self.fixing_lag_days > 0:
            raise ValueError(f"FRA fixing_lag_days must be <= 0, got {self.fixing_lag_days}")


def expand_fra_to_cashflows(
    spec: FraSpec,
    *,
    calendars: Mapping[str, Calendar],
    valuation_date: date | None = None,
    payment_calendar: CalendarSpec | None = None,
    fixing_calendar: CalendarSpec | None = None,
) -> tuple[CashflowRow, ...]:
    """Expand a :class:`FraSpec` into a single ``COUPON_TYPE='FRA'`` row."""
    _, default_float_dc = default_day_counts_for_ccy(spec.ccy, "IRS")
    if spec.rate_index is not None:
        idx_conv = get_index_convention(spec.rate_index)
        if idx_conv.ccy != spec.ccy:
            raise ValueError(f"rate_index {idx_conv.rate_index} is {idx_conv.ccy}, expected {spec.ccy}")
    else:
        months = max(1, round((spec.termination_date - spec.effective_date).days / 30.4375))
        idx_conv = get_index_convention(default_term_index(spec.ccy, months))

    dc = spec.day_count or idx_conv.day_count or default_float_dc
    pay_cal = resolve_calendar(
        payment_calendar if payment_calendar is not None else DEFAULT_PAYMENT_CALENDAR_BY_CCY.get(spec.ccy, idx_conv.payment_calendar),
        calendars,
    )
    fix_cal = resolve_calendar(
        fixing_calendar if fixing_calendar is not None else idx_conv.fixing_calendar,
        calendars,
    )
    conv = normalize_convention(spec.roll_convention)  # aliases such as "MODIFIED_FOLLOWING" as everywhere else (N7)
    a_start = pay_cal.adjust(spec.effective_date, conv)
    a_end = pay_cal.adjust(spec.termination_date, conv)
    if a_end <= a_start:
        raise ValueError(f"Adjusted FRA period [{a_start}, {a_end}] is non-positive")
    if spec.pay_date is not None and spec.pay_date != a_start:
        raise ValueError(
            f"Advance-settled FRA requires pay_date == adjusted accrual_start_date ({a_start}), got {spec.pay_date}"
        )
    pay_d = a_start
    if valuation_date is not None and pay_d <= valuation_date:
        return ()
    fix_lag = idx_conv.fixing_lag_days if spec.fixing_lag_days is None else spec.fixing_lag_days
    if fix_lag > 0:
        raise ValueError(f"FRA fixing_lag_days must be <= 0, got {fix_lag}")
    fix_d = fix_cal.advance_business_days(a_start, fix_lag, BDConvention.PRECEDING)
    dcf = year_fraction(a_start, a_end, dc)
    return (
        CashflowRow(
            trade_id=spec.trade_id,
            leg_id="FRA",
            cf_idx=0,
            ccy=spec.ccy,
            csa=spec.csa or spec.ccy,
            coupon_type="FRA",
            rate_index=idx_conv.rate_index,
            accrual_start_date=a_start,
            accrual_end_date=a_end,
            fixing_date=fix_d,
            obs_start_date=a_start,
            obs_end_date=a_end,
            pay_date=pay_d,
            dcf=dcf,
            obs_dcf=dcf,
            notional=spec.notional,
            fixed_rate=spec.fixed_rate,
            spread=spec.spread,
            pay_receive=spec.direction,
        ),
    )


@dataclass(frozen=True, slots=True)
class XccySwapSpec:
    """Two-currency cross-currency basis/fixed swap under a shared collateral ``csa``.

    Cashflows follow standard swap arbitrage signs:
    - Pay leg (``pay_ccy``): initial notional ``+1.0``, coupons ``-1.0``, final notional ``-1.0``.
    - Receive leg (``receive_ccy``): initial notional ``-1.0``, coupons ``+1.0``, final notional ``+1.0``.
    """

    trade_id: str
    pay_ccy: str
    receive_ccy: str
    effective_date: date
    termination_date: date
    pay_notional: float
    receive_notional: float
    csa: str
    pay_spread: float = 0.0
    receive_spread: float = 0.0
    pay_fixed_rate: float | None = None
    receive_fixed_rate: float | None = None
    pay_freq: str = "1Y"
    receive_freq: str = "1Y"
    pay_dc: str | None = None
    receive_dc: str | None = None
    pay_index: str | None = None
    receive_index: str | None = None
    exchange_initial_notional: bool = True
    exchange_final_notional: bool = True
    roll_convention: str | BDConvention = BDConvention.MOD_FOLLOWING
    date_gen_rule: str = "BACKWARD"
    end_of_month: bool = False
    payment_lag_days: int = 0

    def __post_init__(self) -> None:
        if not self.trade_id.strip():
            raise ValueError("trade_id must not be empty")
        object.__setattr__(self, "pay_ccy", normalize_ccy(self.pay_ccy))
        object.__setattr__(self, "receive_ccy", normalize_ccy(self.receive_ccy))
        if self.pay_ccy == self.receive_ccy:
            raise ValueError("XccySwapSpec requires two distinct currencies")
        object.__setattr__(self, "csa", normalize_csa(self.csa))
        if self.termination_date <= self.effective_date:
            raise ValueError("termination_date must be > effective_date")
        if require_finite("pay_notional", self.pay_notional) <= 0.0:
            raise ValueError("pay_notional must be > 0")
        if require_finite("receive_notional", self.receive_notional) <= 0.0:
            raise ValueError("receive_notional must be > 0")
        require_finite("pay_spread", self.pay_spread)
        require_finite("receive_spread", self.receive_spread)
        if self.pay_fixed_rate is not None:
            require_finite("pay_fixed_rate", self.pay_fixed_rate)
            if self.pay_spread != 0.0:
                raise ValueError(f"pay_spread must be 0.0 when pay_fixed_rate is set, got {self.pay_spread}")
        if self.receive_fixed_rate is not None:
            require_finite("receive_fixed_rate", self.receive_fixed_rate)
            if self.receive_spread != 0.0:
                raise ValueError(f"receive_spread must be 0.0 when receive_fixed_rate is set, got {self.receive_spread}")


def _expand_xccy_leg(
    *,
    trade_id: str,
    leg_tag: str,
    ccy: str,
    csa: str,
    notional: float,
    sign: float,
    effective_date: date,
    termination_date: date,
    freq: str,
    dc_override: str | None,
    fixed_rate: float | None,
    spread: float,
    index_override: str | None,
    calendars: Mapping[str, Calendar],
    joint_pay_cal: CalendarSpec,
    valuation_date: date | None,
    roll_convention: str | BDConvention,
    date_gen_rule: str,
    end_of_month: bool,
    payment_lag_days: int,
    exchange_initial_notional: bool,
    exchange_final_notional: bool,
    emit_all_obs: bool,
) -> tuple[list[CashflowRow], list[OisObsRow]]:
    from pricing.dates.schedule import tenor_to_months

    cfs: list[CashflowRow] = []
    obs: list[OisObsRow] = []

    if fixed_rate is not None:
        default_fixed_dc, _ = default_day_counts_for_ccy(ccy, "IRS")
        dc = dc_override or default_fixed_dc
        periods = build_leg_schedule(
            effective_date,
            termination_date,
            calendars=calendars,
            freq=freq,
            day_count=dc,
            payment_calendar=joint_pay_cal,
            valuation_date=valuation_date,
            roll_convention=roll_convention,
            date_gen_rule=date_gen_rule,
            end_of_month=end_of_month,
            payment_lag_days=payment_lag_days,
            coupon_type="FIXED",
        )
        for p in periods:
            cfs.append(
                CashflowRow(
                    trade_id=trade_id,
                    leg_id=leg_tag,
                    cf_idx=p.period_idx,
                    ccy=ccy,
                    csa=csa,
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
                    notional=notional,
                    fixed_rate=fixed_rate,
                    spread=0.0,
                    pay_receive=sign,
                )
            )
    else:
        idx_name = index_override if index_override is not None else default_ois_index(ccy)
        idx_conv = get_index_convention(idx_name)
        if idx_conv.kind == "OIS":
            ois_cfs, ois_obs = expand_ois_swap_to_cashflows(
                OisSwapSpec(
                    trade_id=trade_id,
                    ccy=ccy,
                    effective_date=effective_date,
                    termination_date=termination_date,
                    notional=notional,
                    fixed_rate=0.0,
                    direction=sign,
                    csa=csa,
                    fixed_freq=freq,
                    float_freq=freq,
                    fixed_dc=dc_override,
                    float_dc=dc_override or idx_conv.day_count,
                    rate_index=idx_conv.rate_index,
                    float_spread=spread,
                    roll_convention=roll_convention,
                    date_gen_rule=date_gen_rule,
                    end_of_month=end_of_month,
                    fixed_payment_lag_days=payment_lag_days,
                    float_payment_lag_days=payment_lag_days,
                ),
                calendars=calendars,
                valuation_date=valuation_date,
                payment_calendar=joint_pay_cal,
                emit_all_obs=emit_all_obs,
            )
            for row in ois_cfs:
                if row.coupon_type == "OIS_COMPOUNDED":
                    cfs.append(
                        CashflowRow(
                            trade_id=row.trade_id,
                            leg_id=leg_tag,
                            cf_idx=row.cf_idx,
                            ccy=row.ccy,
                            csa=row.csa,
                            coupon_type=row.coupon_type,
                            rate_index=row.rate_index,
                            accrual_start_date=row.accrual_start_date,
                            accrual_end_date=row.accrual_end_date,
                            fixing_date=row.fixing_date,
                            obs_start_date=row.obs_start_date,
                            obs_end_date=row.obs_end_date,
                            pay_date=row.pay_date,
                            dcf=row.dcf,
                            obs_dcf=row.obs_dcf,
                            notional=row.notional,
                            fixed_rate=0.0,
                            spread=row.spread,
                            pay_receive=row.pay_receive,
                        )
                    )
            for o in ois_obs:
                obs.append(
                    OisObsRow(
                        trade_id=o.trade_id,
                        leg_id=leg_tag,
                        cf_idx=o.cf_idx,
                        obs_idx=o.obs_idx,
                        accrual_start_date=o.accrual_start_date,
                        accrual_end_date=o.accrual_end_date,
                        fixing_date=o.fixing_date,
                        weight_dcf=o.weight_dcf,
                    )
                )
        else:
            months = tenor_to_months(freq)
            if idx_conv.tenor and tenor_to_months(idx_conv.tenor) != months:
                raise ValueError(
                    f"Term index {idx_conv.rate_index} tenor ({idx_conv.tenor}) must match leg frequency ({freq})"
                )
            term_cfs = expand_swap_to_cashflows(
                SwapSpec(
                    trade_id=trade_id,
                    ccy=ccy,
                    effective_date=effective_date,
                    termination_date=termination_date,
                    notional=notional,
                    fixed_rate=0.0,
                    direction=sign,
                    csa=csa,
                    fixed_freq=freq,
                    float_freq=f"{months}M",
                    fixed_dc=dc_override,
                    float_dc=dc_override or idx_conv.day_count,
                    rate_index=idx_conv.rate_index,
                    float_spread=spread,
                    roll_convention=roll_convention,
                    date_gen_rule=date_gen_rule,
                    end_of_month=end_of_month,
                    fixed_payment_lag_days=payment_lag_days,
                    float_payment_lag_days=payment_lag_days,
                ),
                calendars=calendars,
                valuation_date=valuation_date,
                payment_calendar=joint_pay_cal,
            )
            for row in term_cfs:
                if row.coupon_type == "TERM_INDEX":
                    cfs.append(
                        CashflowRow(
                            trade_id=row.trade_id,
                            leg_id=leg_tag,
                            cf_idx=row.cf_idx,
                            ccy=row.ccy,
                            csa=row.csa,
                            coupon_type=row.coupon_type,
                            rate_index=row.rate_index,
                            accrual_start_date=row.accrual_start_date,
                            accrual_end_date=row.accrual_end_date,
                            fixing_date=row.fixing_date,
                            obs_start_date=row.obs_start_date,
                            obs_end_date=row.obs_end_date,
                            pay_date=row.pay_date,
                            dcf=row.dcf,
                            obs_dcf=row.obs_dcf,
                            notional=row.notional,
                            fixed_rate=0.0,
                            spread=row.spread,
                            pay_receive=row.pay_receive,
                        )
                    )

    pay_cal = resolve_calendar(joint_pay_cal, calendars)
    conv = normalize_convention(roll_convention)
    adj_eff = pay_cal.adjust(effective_date, conv)
    adj_mat = pay_cal.adjust(termination_date, conv)
    if payment_lag_days:
        mat_pay = pay_cal.advance_business_days(adj_mat, payment_lag_days, BDConvention.FOLLOWING)
    else:
        mat_pay = adj_mat

    if exchange_initial_notional and (valuation_date is None or adj_eff > valuation_date):
        cfs.append(
            CashflowRow(
                trade_id=trade_id,
                leg_id=f"{leg_tag}_NX_INIT",
                cf_idx=0,
                ccy=ccy,
                csa=csa,
                coupon_type="NOTIONAL_EXCHANGE",
                rate_index=None,
                accrual_start_date=adj_eff,
                accrual_end_date=adj_eff,
                fixing_date=None,
                obs_start_date=None,
                obs_end_date=None,
                pay_date=adj_eff,
                dcf=0.0,
                obs_dcf=None,
                notional=notional,
                fixed_rate=0.0,
                spread=0.0,
                pay_receive=-sign,
            )
        )
    if exchange_final_notional and (valuation_date is None or mat_pay > valuation_date):
        cfs.append(
            CashflowRow(
                trade_id=trade_id,
                leg_id=f"{leg_tag}_NX_FINAL",
                cf_idx=0,
                ccy=ccy,
                csa=csa,
                coupon_type="NOTIONAL_EXCHANGE",
                rate_index=None,
                accrual_start_date=adj_mat,
                accrual_end_date=adj_mat,
                fixing_date=None,
                obs_start_date=None,
                obs_end_date=None,
                pay_date=mat_pay,
                dcf=0.0,
                obs_dcf=None,
                notional=notional,
                fixed_rate=0.0,
                spread=0.0,
                pay_receive=sign,
            )
        )
    return cfs, obs


def expand_xccy_swap_to_cashflows(
    spec: XccySwapSpec,
    *,
    calendars: Mapping[str, Calendar],
    valuation_date: date | None = None,
    payment_calendar: CalendarSpec | None = None,
    emit_all_obs: bool = True,
) -> tuple[tuple[CashflowRow, ...], tuple[OisObsRow, ...]]:
    """Expand an :class:`XccySwapSpec` into ``(cashflows, ois_obs)`` sharing ``spec.csa``."""
    joint_pay_cal: CalendarSpec = (
        payment_calendar
        if payment_calendar is not None
        else [
            DEFAULT_PAYMENT_CALENDAR_BY_CCY[spec.pay_ccy],
            DEFAULT_PAYMENT_CALENDAR_BY_CCY[spec.receive_ccy],
        ]
    )
    pay_cfs, pay_obs = _expand_xccy_leg(
        trade_id=spec.trade_id,
        leg_tag=f"{spec.pay_ccy}_PAY",
        ccy=spec.pay_ccy,
        csa=spec.csa,
        notional=spec.pay_notional,
        sign=-1.0,
        effective_date=spec.effective_date,
        termination_date=spec.termination_date,
        freq=spec.pay_freq,
        dc_override=spec.pay_dc,
        fixed_rate=spec.pay_fixed_rate,
        spread=spec.pay_spread,
        index_override=spec.pay_index,
        calendars=calendars,
        joint_pay_cal=joint_pay_cal,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=spec.payment_lag_days,
        exchange_initial_notional=spec.exchange_initial_notional,
        exchange_final_notional=spec.exchange_final_notional,
        emit_all_obs=emit_all_obs,
    )
    rec_cfs, rec_obs = _expand_xccy_leg(
        trade_id=spec.trade_id,
        leg_tag=f"{spec.receive_ccy}_REC",
        ccy=spec.receive_ccy,
        csa=spec.csa,
        notional=spec.receive_notional,
        sign=+1.0,
        effective_date=spec.effective_date,
        termination_date=spec.termination_date,
        freq=spec.receive_freq,
        dc_override=spec.receive_dc,
        fixed_rate=spec.receive_fixed_rate,
        spread=spec.receive_spread,
        index_override=spec.receive_index,
        calendars=calendars,
        joint_pay_cal=joint_pay_cal,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=spec.payment_lag_days,
        exchange_initial_notional=spec.exchange_initial_notional,
        exchange_final_notional=spec.exchange_final_notional,
        emit_all_obs=emit_all_obs,
    )
    return tuple(pay_cfs + rec_cfs), tuple(pay_obs + rec_obs)


@dataclass(frozen=True, slots=True)
class OisFutureSpec:
    """Contractual 3M IMM Overnight Index Future (e.g. CME 3M SOFR, ICE 3M ESTR/SONIA, TFX 3M TONAR).

    Settled undiscounted at daily margin using ``tick_dcf`` (default ``0.25`` = $25/bp per $1M).
    Model-dependent convexity adjustments live separately in ``PR_CONVEXITY_ADJ`` via
    :func:`make_convexity_adjustment`.
    """

    trade_id: str
    ccy: str
    imm_year: int
    imm_month: int
    quoted_price: float
    notional: float = 1_000_000.0
    is_long: bool = True
    rate_index: str | None = None
    csa: str | None = None
    day_count: str | None = None
    tick_dcf: float = 0.25

    def __post_init__(self) -> None:
        if not self.trade_id.strip():
            raise ValueError("trade_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if self.imm_month not in (3, 6, 9, 12):
            raise ValueError(f"IMM future imm_month must be in (3, 6, 9, 12), got {self.imm_month}")
        if not (0.0 < require_finite("quoted_price", self.quoted_price) < 200.0):
            raise ValueError(f"quoted_price must be in (0, 200), got {self.quoted_price}")
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError(f"notional must be > 0, got {self.notional}")
        if require_finite("tick_dcf", self.tick_dcf) <= 0.0:
            raise ValueError(f"tick_dcf must be > 0, got {self.tick_dcf}")
        if self.rate_index is not None:
            object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))


def _resolve_ois_future_dates_and_index(
    spec: OisFutureSpec,
    *,
    calendars: Mapping[str, Calendar],
    payment_calendar: CalendarSpec | None = None,
    fixing_calendar: CalendarSpec | None = None,
) -> tuple[str, str, str, date, date, date, float, Calendar, Calendar]:
    idx_name = spec.rate_index if spec.rate_index is not None else default_ois_index(spec.ccy)
    idx_conv = get_index_convention(idx_name)
    if idx_conv.kind != "OIS":
        raise ValueError(f"OisFutureSpec requires an OIS rate_index, got {idx_conv.rate_index} ({idx_conv.kind})")
    if idx_conv.ccy != spec.ccy:
        raise ValueError(f"rate_index {idx_conv.rate_index} is {idx_conv.ccy}, expected {spec.ccy}")
    dc = spec.day_count or idx_conv.day_count
    fix_cal = resolve_calendar(
        fixing_calendar if fixing_calendar is not None else idx_conv.fixing_calendar,
        calendars,
    )
    pay_cal = resolve_calendar(
        payment_calendar if payment_calendar is not None else DEFAULT_PAYMENT_CALENDAR_BY_CCY.get(spec.ccy, idx_conv.payment_calendar),
        calendars,
    )
    raw_start = imm_date(spec.imm_year, spec.imm_month)
    raw_end = imm_quarter_end(spec.imm_year, spec.imm_month)
    obs_s = fix_cal.adjust(raw_start, BDConvention.FOLLOWING)
    obs_e = fix_cal.adjust(raw_end, BDConvention.FOLLOWING)
    pay_d = pay_cal.adjust(obs_e, BDConvention.FOLLOWING)
    obs_tau = year_fraction(obs_s, obs_e, dc)
    return idx_conv.rate_index, dc, spec.csa or spec.ccy, obs_s, obs_e, pay_d, obs_tau, fix_cal, pay_cal


def make_convexity_adjustment(
    spec: OisFutureSpec,
    *,
    adj: float,
    calendars: Mapping[str, Calendar],
    model_id: str = DEFAULT_MODEL_ID,
    scenario_id: str = "BASE",
    payment_calendar: CalendarSpec | None = None,
    fixing_calendar: CalendarSpec | None = None,
) -> ConvexityAdjustmentRow:
    """Construct a model-scoped :class:`ConvexityAdjustmentRow` matching ``spec``'s IMM observation window."""
    idx_code, _dc, _csa, obs_s, obs_e, _pay_d, _obs_tau, _fc, _pc = _resolve_ois_future_dates_and_index(
        spec,
        calendars=calendars,
        payment_calendar=payment_calendar,
        fixing_calendar=fixing_calendar,
    )
    return ConvexityAdjustmentRow(
        rate_index=idx_code,
        start_date=obs_s,
        end_date=obs_e,
        adj=adj,
        scenario_id=scenario_id,
        model_id=model_id,
    )


def expand_ois_future_to_cashflows(
    spec: OisFutureSpec,
    *,
    calendars: Mapping[str, Calendar],
    valuation_date: date | None = None,
    payment_calendar: CalendarSpec | None = None,
    fixing_calendar: CalendarSpec | None = None,
    emit_all_obs: bool = True,
) -> tuple[tuple[CashflowRow, ...], tuple[OisObsRow, ...]]:
    """Expand a 3M IMM OIS Future into a single ``COUPON_TYPE='OIS_FUTURE'`` row + optional ``PR_OIS_OBS``."""
    idx_code, dc, csa, obs_s, obs_e, pay_d, obs_tau, fix_cal, _pay_cal = _resolve_ois_future_dates_and_index(
        spec,
        calendars=calendars,
        payment_calendar=payment_calendar,
        fixing_calendar=fixing_calendar,
    )
    if valuation_date is not None and pay_d <= valuation_date:
        return (), ()

    implied_rate = (100.0 - spec.quoted_price) / 100.0
    sign = 1.0 if spec.is_long else -1.0
    cf_row = CashflowRow(
        trade_id=spec.trade_id,
        leg_id="OIS_FUT",
        cf_idx=0,
        ccy=spec.ccy,
        csa=csa,
        coupon_type="OIS_FUTURE",
        rate_index=idx_code,
        accrual_start_date=obs_s,
        accrual_end_date=obs_e,
        fixing_date=None,
        obs_start_date=obs_s,
        obs_end_date=obs_e,
        pay_date=pay_d,
        dcf=spec.tick_dcf,
        obs_dcf=obs_tau,
        notional=spec.notional,
        fixed_rate=implied_rate,
        spread=0.0,
        pay_receive=sign,
    )
    obs_rows: list[OisObsRow] = []
    first_fix = fix_cal.adjust(obs_s, BDConvention.PRECEDING) if not fix_cal.is_business_day(obs_s) else obs_s
    needs_obs = valuation_date is not None and (obs_s < valuation_date or first_fix < valuation_date)
    if emit_all_obs or needs_obs:
        bdays = _business_days_in_half_open(fix_cal, obs_s, obs_e)
        if not bdays:
            raise ValueError(f"No business days found in OIS future interval [{obs_s}, {obs_e})")
        intervals: list[tuple[date, date, date]] = []
        if bdays[0] > obs_s:
            intervals.append((obs_s, bdays[0], fix_cal.adjust(obs_s, BDConvention.PRECEDING)))
        for i, bday in enumerate(bdays):
            next_bd = bdays[i + 1] if i + 1 < len(bdays) else obs_e
            intervals.append((bday, next_bd, bday))
        for o_idx, (acc_s, acc_e, fix_d) in enumerate(intervals):
            obs_rows.append(
                OisObsRow(
                    trade_id=spec.trade_id,
                    leg_id="OIS_FUT",
                    cf_idx=0,
                    obs_idx=o_idx,
                    accrual_start_date=acc_s,
                    accrual_end_date=acc_e,
                    fixing_date=fix_d,
                    weight_dcf=year_fraction(acc_s, acc_e, dc),
                )
            )
    return (cf_row,), tuple(obs_rows)


@dataclass(frozen=True, slots=True)
class FloatFloatSwapSpec:
    """Single-currency tenor / rate-index basis swap (e.g. ``USD-SOFR`` vs ``USD-TERM-3M``)."""

    trade_id: str
    ccy: str
    effective_date: date
    termination_date: date
    notional: float
    leg1_index: str
    leg2_index: str
    leg1_spread: float = 0.0
    leg2_spread: float = 0.0
    pay_leg1: bool = True
    csa: str | None = None
    leg1_freq: str | None = None
    leg2_freq: str | None = None
    leg1_dc: str | None = None
    leg2_dc: str | None = None
    roll_convention: str | BDConvention = BDConvention.MOD_FOLLOWING
    date_gen_rule: str = "BACKWARD"
    end_of_month: bool = False
    payment_lag_days: int = 0

    def __post_init__(self) -> None:
        if not self.trade_id.strip():
            raise ValueError("trade_id must not be empty")
        ccy = normalize_ccy(self.ccy)
        object.__setattr__(self, "ccy", ccy)
        csa_val = ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if self.termination_date <= self.effective_date:
            raise ValueError("termination_date must be > effective_date")
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError(f"notional must be > 0, got {self.notional}")
        require_finite("leg1_spread", self.leg1_spread)
        require_finite("leg2_spread", self.leg2_spread)
        idx1 = normalize_rate_index(self.leg1_index)
        idx2 = normalize_rate_index(self.leg2_index)
        c1 = get_index_convention(idx1)
        c2 = get_index_convention(idx2)
        if c1.ccy != ccy or c2.ccy != ccy:
            raise ValueError(f"FloatFloatSwapSpec indices must match {ccy}, got {c1.ccy} and {c2.ccy}")
        object.__setattr__(self, "leg1_index", idx1)
        object.__setattr__(self, "leg2_index", idx2)


def _default_basis_leg_freq(index_name: str, explicit_freq: str | None) -> str:
    if explicit_freq is not None:
        return explicit_freq
    conv = get_index_convention(index_name)
    if conv.kind == "TERM" and conv.tenor:
        return conv.tenor
    return "3M"


def expand_float_float_swap_to_cashflows(
    spec: FloatFloatSwapSpec,
    *,
    calendars: Mapping[str, Calendar],
    valuation_date: date | None = None,
    payment_calendar: CalendarSpec | None = None,
    emit_all_obs: bool = True,
) -> tuple[tuple[CashflowRow, ...], tuple[OisObsRow, ...]]:
    """Expand a :class:`FloatFloatSwapSpec` into ``(cashflows, ois_obs)``."""
    pay_cal: CalendarSpec = (
        payment_calendar if payment_calendar is not None else DEFAULT_PAYMENT_CALENDAR_BY_CCY[spec.ccy]
    )
    sign1 = -1.0 if spec.pay_leg1 else +1.0
    sign2 = -sign1
    csa_val = spec.csa or spec.ccy
    cfs1, obs1 = _expand_xccy_leg(
        trade_id=spec.trade_id,
        leg_tag="LEG1",
        ccy=spec.ccy,
        csa=csa_val,
        notional=spec.notional,
        sign=sign1,
        effective_date=spec.effective_date,
        termination_date=spec.termination_date,
        freq=_default_basis_leg_freq(spec.leg1_index, spec.leg1_freq),
        dc_override=spec.leg1_dc,
        fixed_rate=None,
        spread=spec.leg1_spread,
        index_override=spec.leg1_index,
        calendars=calendars,
        joint_pay_cal=pay_cal,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=spec.payment_lag_days,
        exchange_initial_notional=False,
        exchange_final_notional=False,
        emit_all_obs=emit_all_obs,
    )
    cfs2, obs2 = _expand_xccy_leg(
        trade_id=spec.trade_id,
        leg_tag="LEG2",
        ccy=spec.ccy,
        csa=csa_val,
        notional=spec.notional,
        sign=sign2,
        effective_date=spec.effective_date,
        termination_date=spec.termination_date,
        freq=_default_basis_leg_freq(spec.leg2_index, spec.leg2_freq),
        dc_override=spec.leg2_dc,
        fixed_rate=None,
        spread=spec.leg2_spread,
        index_override=spec.leg2_index,
        calendars=calendars,
        joint_pay_cal=pay_cal,
        valuation_date=valuation_date,
        roll_convention=spec.roll_convention,
        date_gen_rule=spec.date_gen_rule,
        end_of_month=spec.end_of_month,
        payment_lag_days=spec.payment_lag_days,
        exchange_initial_notional=False,
        exchange_final_notional=False,
        emit_all_obs=emit_all_obs,
    )
    return tuple(cfs1 + cfs2), tuple(obs1 + obs2)
