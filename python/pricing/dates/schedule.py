"""ISDA day-count conventions, tenor arithmetic, and 4-stage schedule generation."""

from __future__ import annotations

import calendar as _cal_mod
import datetime as dt
from collections.abc import Mapping
from dataclasses import dataclass

from pricing.dates.calendars import BDConvention, Calendar, CalendarSpec, normalize_convention, resolve_calendar

VALID_DAY_COUNTS = frozenset(
    {
        "ACT/365F",
        "ACT/360",
        "30/360",
        "30/360_BOND",
        "BOND",
        "30/360_US",
        "30U/360",
        "30E/360",
        "30E/360_ISDA",
        "EUROBOND",
        "ACT/ACT_ISDA",
        "ACT/ACT",
    }
)
_G10_DAY_COUNT_CCYS = frozenset({"USD", "EUR", "GBP", "JPY", "CAD", "AUD", "CHF"})


def default_day_counts_for_ccy(ccy: str, instrument_type: str = "OIS") -> tuple[str, str]:
    """Return conventional ``(fixed_day_count, float_day_count)`` for G10 ``(ccy, instrument_type)``."""
    c = ccy.strip().upper()
    kind = instrument_type.strip().upper()
    if kind not in ("OIS", "IRS"):
        raise ValueError(f"Unsupported instrument_type {instrument_type!r}; expected 'OIS' or 'IRS'")
    if c not in _G10_DAY_COUNT_CCYS:
        raise ValueError(f"No built-in day-count convention for {ccy!r}")
    if c in ("GBP", "JPY", "AUD", "CAD"):
        return ("ACT/365F", "ACT/365F")
    if kind == "OIS":
        return ("ACT/360", "ACT/360")
    if c == "USD":
        return ("30/360", "ACT/360")
    return ("30E/360", "ACT/360")


def year_fraction(d1: dt.date, d2: dt.date, basis: str = "ACT/365F", *, is_termination: bool = False) -> float:
    """Compute ISDA 2006 accrual year fraction ``tau(d1, d2)``."""
    b = basis.strip().upper()
    days = (d2 - d1).days
    if b == "ACT/365F":
        return days / 365.0
    if b == "ACT/360":
        return days / 360.0
    if b in ("30/360", "30/360_BOND", "BOND"):
        day1 = 30 if d1.day == 31 else d1.day
        day2 = 30 if (d2.day == 31 and day1 == 30) else d2.day
        return ((d2.year - d1.year) * 360 + (d2.month - d1.month) * 30 + (day2 - day1)) / 360.0
    if b in ("30/360_US", "30U/360"):
        y1, m1, day1 = d1.year, d1.month, d1.day
        y2, m2, day2 = d2.year, d2.month, d2.day
        eom1 = day1 == _cal_mod.monthrange(y1, m1)[1]
        eom2 = day2 == _cal_mod.monthrange(y2, m2)[1]
        if m1 == 2 and eom1 and m2 == 2 and eom2:
            day2 = 30
        if m1 == 2 and eom1:
            day1 = 30
        if day2 == 31 and day1 >= 30:
            day2 = 30
        if day1 == 31:
            day1 = 30
        return ((y2 - y1) * 360 + (m2 - m1) * 30 + (day2 - day1)) / 360.0
    if b in ("30E/360", "EUROBOND"):
        day1 = 30 if d1.day == 31 else d1.day
        day2 = 30 if d2.day == 31 else d2.day
        return ((d2.year - d1.year) * 360 + (d2.month - d1.month) * 30 + (day2 - day1)) / 360.0
    if b == "30E/360_ISDA":
        eom1 = d1.day == _cal_mod.monthrange(d1.year, d1.month)[1]
        eom2 = d2.day == _cal_mod.monthrange(d2.year, d2.month)[1]
        day1 = 30 if eom1 else d1.day
        day2 = 30 if (eom2 and not (d2.month == 2 and is_termination)) else d2.day
        return ((d2.year - d1.year) * 360 + (d2.month - d1.month) * 30 + (day2 - day1)) / 360.0
    if b in ("ACT/ACT_ISDA", "ACT/ACT"):
        if d1 == d2:
            return 0.0
        sign = 1.0
        if d1 > d2:
            d1, d2 = d2, d1
            sign = -1.0
        if d1.year == d2.year:
            denom = 366.0 if _cal_mod.isleap(d1.year) else 365.0
            return sign * ((d2 - d1).days / denom)
        first_denom = 366.0 if _cal_mod.isleap(d1.year) else 365.0
        last_denom = 366.0 if _cal_mod.isleap(d2.year) else 365.0
        frac = (dt.date(d1.year + 1, 1, 1) - d1).days / first_denom
        frac += float(d2.year - d1.year - 1)
        frac += (d2 - dt.date(d2.year, 1, 1)).days / last_denom
        return sign * frac
    raise ValueError(f"Unsupported day count basis {basis!r}")


def parse_tenor(tenor: str | int) -> tuple[int, str]:
    if isinstance(tenor, bool):
        raise TypeError(f"Invalid boolean tenor: {tenor!r}")
    if isinstance(tenor, int):
        if tenor <= 0:
            raise ValueError(f"Tenor months ({tenor}) must be positive")
        return (tenor, "M")
    s = tenor.strip().upper()
    if not s:
        raise ValueError("Tenor string must be non-empty")
    if s.isdigit():
        val = int(s)
        if val <= 0:
            raise ValueError(f"Tenor months ({val}) must be positive")
        return (val, "M")
    unit = s[-1]
    if unit not in ("D", "W", "M", "Y"):
        raise ValueError(f"Invalid tenor unit in {tenor!r}; expected D, W, M, or Y")
    count = int(s[:-1])
    if count <= 0:
        raise ValueError(f"Tenor count must be positive in {tenor!r}")
    return (count * 12, "M") if unit == "Y" else (count, unit)


def tenor_to_months(tenor: str | int) -> int:
    count, unit = parse_tenor(tenor)
    if unit != "M":
        raise ValueError(f"Expected month/year tenor, got {tenor!r}")
    return count


def add_months(d: dt.date, months: int, *, end_of_month: bool = False) -> dt.date:
    is_seed_eom = d.day == _cal_mod.monthrange(d.year, d.month)[1]
    month0 = d.month - 1 + months
    year = d.year + month0 // 12
    month = month0 % 12 + 1
    last_dom = _cal_mod.monthrange(year, month)[1]
    if end_of_month and is_seed_eom:
        return dt.date(year, month, last_dom)
    return dt.date(year, month, min(d.day, last_dom))


def add_tenor(
    d: dt.date,
    tenor: str | int,
    *,
    calendar: Calendar | None = None,
    convention: str | BDConvention = BDConvention.UNADJUSTED,
    end_of_month: bool = False,
) -> dt.date:
    count, unit = parse_tenor(tenor)
    if unit == "D":
        return calendar.advance_business_days(d, count) if calendar is not None else (d + dt.timedelta(days=count))
    raw = (d + dt.timedelta(days=7 * count)) if unit == "W" else add_months(d, count, end_of_month=end_of_month)
    if calendar is not None and normalize_convention(convention) is not BDConvention.UNADJUSTED:
        return calendar.adjust(raw, convention)
    return raw


@dataclass(frozen=True)
class SchedulePeriod:
    """Contractual dates for one coupon period."""

    period_idx: int
    unadj_start_date: dt.date
    unadj_end_date: dt.date
    accrual_start_date: dt.date
    accrual_end_date: dt.date
    fixing_date: dt.date | None
    obs_start_date: dt.date | None
    obs_end_date: dt.date | None
    pay_date: dt.date
    dcf: float
    obs_dcf: float | None


def build_unadjusted_dates(
    effective_date: dt.date,
    termination_date: dt.date,
    freq: str | int,
    *,
    date_gen_rule: str = "BACKWARD",
    end_of_month: bool = False,
    first_stub_date: dt.date | None = None,
    last_stub_date: dt.date | None = None,
) -> list[dt.date]:
    if termination_date <= effective_date:
        raise ValueError(f"termination_date ({termination_date}) must be > effective_date ({effective_date})")
    if first_stub_date is not None and not (effective_date < first_stub_date < termination_date):
        raise ValueError("first_stub_date must lie strictly between effective_date and termination_date")
    if last_stub_date is not None and not (effective_date < last_stub_date < termination_date):
        raise ValueError("last_stub_date must lie strictly between effective_date and termination_date")
    if first_stub_date is not None and last_stub_date is not None and first_stub_date >= last_stub_date:
        raise ValueError("first_stub_date must be < last_stub_date")
    rule = date_gen_rule.strip().upper()
    if rule == "ZERO":
        return [effective_date, termination_date]
    freq_months = tenor_to_months(freq)
    if rule == "BACKWARD":
        raw: list[dt.date] = [termination_date]
        seed = last_stub_date if last_stub_date is not None else termination_date
        if last_stub_date is not None:
            raw.append(last_stub_date)
        stop = first_stub_date if first_stub_date is not None else effective_date
        k = 1
        while True:
            cand = add_months(seed, -k * freq_months, end_of_month=end_of_month)
            if cand <= stop:
                if first_stub_date is not None:
                    raw.append(first_stub_date)
                break
            raw.append(cand)
            k += 1
        if raw[-1] != effective_date:
            raw.append(effective_date)
        raw.reverse()
        return raw
    if rule == "FORWARD":
        raw = [effective_date]
        seed = first_stub_date if first_stub_date is not None else effective_date
        if first_stub_date is not None:
            raw.append(first_stub_date)
        stop = last_stub_date if last_stub_date is not None else termination_date
        k = 1
        while True:
            cand = add_months(seed, k * freq_months, end_of_month=end_of_month)
            if cand >= stop:
                if last_stub_date is not None:
                    raw.append(last_stub_date)
                break
            raw.append(cand)
            k += 1
        if raw[-1] != termination_date:
            raw.append(termination_date)
        return raw
    raise ValueError(f"Unsupported date_gen_rule {date_gen_rule!r}; expected 'BACKWARD', 'FORWARD', or 'ZERO'")


def imm_date(year: int, month: int) -> dt.date:
    """Return the 3rd Wednesday (IMM date) of ``(year, month)``."""
    if not (1 <= month <= 12):
        raise ValueError(f"month must be in 1..12, got {month}")
    first = dt.date(year, month, 1)
    offset = (2 - first.weekday()) % 7
    return first + dt.timedelta(days=offset + 14)


def imm_quarter_end(year: int, month: int) -> dt.date:
    """Return the quarterly IMM delivery date 3 months after ``imm_date(year, month)``."""
    end_m = month + 3
    end_y = year + (end_m - 1) // 12
    end_m = (end_m - 1) % 12 + 1
    return imm_date(end_y, end_m)


def next_imm_dates(valuation_date: dt.date, count: int) -> list[dt.date]:
    """Return the next ``count`` quarterly IMM dates (Mar/Jun/Sep/Dec) strictly after ``valuation_date``."""
    if count <= 0:
        raise ValueError(f"count ({count}) must be positive")
    out: list[dt.date] = []
    y = valuation_date.year
    while len(out) < count:
        for qm in (3, 6, 9, 12):
            if (y, qm) >= (valuation_date.year, valuation_date.month):
                d = imm_date(y, qm)
                if d > valuation_date:
                    out.append(d)
                    if len(out) == count:
                        break
        y += 1
    return out


def build_leg_schedule(
    effective_date: dt.date,
    termination_date: dt.date,
    *,
    calendars: Mapping[str, Calendar],
    freq: str | int,
    day_count: str,
    payment_calendar: CalendarSpec,
    fixing_calendar: CalendarSpec | None = None,
    valuation_date: dt.date | None = None,
    roll_convention: str | BDConvention = BDConvention.MOD_FOLLOWING,
    date_gen_rule: str = "BACKWARD",
    end_of_month: bool = False,
    payment_lag_days: int = 0,
    fixing_lag_days: int = -2,
    first_stub_date: dt.date | None = None,
    last_stub_date: dt.date | None = None,
    coupon_type: str = "FIXED",
) -> list[SchedulePeriod]:
    """Generate 4-stage ISDA leg schedule using loaded ``core-calendar`` tables."""
    pay_cal = resolve_calendar(payment_calendar, calendars)
    fix_cal = resolve_calendar(fixing_calendar, calendars) if fixing_calendar is not None else pay_cal
    conv = normalize_convention(roll_convention)
    unadj = build_unadjusted_dates(
        effective_date,
        termination_date,
        freq,
        date_gen_rule=date_gen_rule,
        end_of_month=end_of_month,
        first_stub_date=first_stub_date,
        last_stub_date=last_stub_date,
    )
    adj = [pay_cal.adjust(d, conv) for d in unadj]
    n_periods = len(adj) - 1
    out: list[SchedulePeriod] = []
    for idx in range(n_periods):
        a_start, a_end = adj[idx], adj[idx + 1]
        if a_end <= a_start:
            raise ValueError(f"Adjusted accrual period [{a_start}, {a_end}] is non-positive")
        p_date = pay_cal.advance_business_days(a_end, payment_lag_days, BDConvention.FOLLOWING) if payment_lag_days else a_end
        if valuation_date is not None and p_date <= valuation_date:
            continue
        is_term = idx == n_periods - 1
        dcf = year_fraction(a_start, a_end, day_count, is_termination=is_term)
        if coupon_type == "TERM_INDEX":
            fix_d = fix_cal.advance_business_days(a_start, fixing_lag_days, BDConvention.PRECEDING)
            obs_s, obs_e = a_start, a_end
            obs_dcf = dcf
        else:
            fix_d, obs_s, obs_e, obs_dcf = None, None, None, None
        out.append(
            SchedulePeriod(
                period_idx=idx,
                unadj_start_date=unadj[idx],
                unadj_end_date=unadj[idx + 1],
                accrual_start_date=a_start,
                accrual_end_date=a_end,
                fixing_date=fix_d,
                obs_start_date=obs_s,
                obs_end_date=obs_e,
                pay_date=p_date,
                dcf=dcf,
                obs_dcf=obs_dcf,
            )
        )
    return out
