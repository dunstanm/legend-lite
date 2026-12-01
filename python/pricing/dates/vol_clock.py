"""DST-aware intraday option cutoffs and additive layered volatility-time clock (``VolTimeClock`` / ``PR_VOL_CLOCK_KNOT``).

Models effective variance time ``W(t_val -> T_exp) = sum_l W_l(T_exp)`` on UTC timestamps:
- DST-aware standard market expiry cuts (``NY_1000`` 10:00 ``America/New_York``, ``NY_1500`` 15:00
  ``America/New_York``, ``LON_1100`` 11:00 ``Europe/London``, ``ECB_1415`` 14:15 ``Europe/Berlin``,
  ``TOK_1500`` 15:00 ``Asia/Tokyo``, ``SYD_1000`` 10:00 ``Australia/Sydney``, ``EOD_UTC`` 16:00 ``UTC``),
  backed by IANA ``zoneinfo`` (via ``tzdata`` / system tzdb).
- Subordinated weekend / holiday variance decay (e.g. ``weekend_weight = 0.25`` on the ``BASE`` clock layer).
- Intraday economic-announcement Dirac variance jumps (``EventWeight``, e.g. FOMC 18:00 UTC = +1.75 days)
  emitted onto an independent ``EVENTS`` clock layer and evaluated directly inside Pure SQL so pre-event vs
  post-event expiries (including off-grid trade timestamps) receive exact variance separation.
"""

from __future__ import annotations

import datetime as dt
import math
from collections.abc import Sequence
from dataclasses import dataclass
from zoneinfo import ZoneInfo

from pricing.dates.calendars import Calendar
from pricing.market.symbols import DEFAULT_MODEL_ID


def _require_finite(name: str, val: float) -> float:
    f = float(val)
    if not math.isfinite(f):
        raise ValueError(f"{name} must be finite, got {val!r}")
    return f


def _norm_ccy(ccy: str) -> str:
    c = ccy.strip().upper()
    if len(c) != 3 or not c.isalpha():
        raise ValueError(f"Expected 3-letter ISO currency code, got {ccy!r}")
    return c


def market_tz(tz_name: str) -> dt.tzinfo:
    """Return exact IANA ``tzinfo`` for ``tz_name`` (failing loudly if tzdata is missing)."""
    if tz_name.upper() == "UTC":
        return dt.UTC
    return ZoneInfo(tz_name)


MARKET_CUTS: dict[str, tuple[dt.time, str]] = {
    "NY_1000": (dt.time(10, 0, 0), "America/New_York"),
    "NY_1500": (dt.time(15, 0, 0), "America/New_York"),
    "LON_1100": (dt.time(11, 0, 0), "Europe/London"),
    "ECB_1415": (dt.time(14, 15, 0), "Europe/Berlin"),
    "TOK_1500": (dt.time(15, 0, 0), "Asia/Tokyo"),
    "SYD_1000": (dt.time(10, 0, 0), "Australia/Sydney"),
    "EOD_UTC": (dt.time(16, 0, 0), "UTC"),
}

DEFAULT_EXPIRY_CUT: str = "NY_1000"

_DEFAULT_CUT_BY_CCY: dict[str, str] = {
    "USD": "NY_1000",
    "CAD": "NY_1000",
    "EUR": "LON_1100",
    "GBP": "LON_1100",
    "CHF": "LON_1100",
    "JPY": "TOK_1500",
    "AUD": "SYD_1000",
}


def default_cut_for_ccy(ccy: str) -> str:
    """Return the standard interbank swaption expiry cut name for ``ccy``; an unlisted currency is refused (C9)."""
    key = _norm_ccy(ccy)
    if key not in _DEFAULT_CUT_BY_CCY:
        raise KeyError(f"No expiry cut registered for {ccy!r}; pass the cut explicitly")
    return _DEFAULT_CUT_BY_CCY[key]


def _cut_timezone(cut: dt.time | str) -> dt.tzinfo:
    if isinstance(cut, str):
        key = cut.strip().upper()
        if key not in MARKET_CUTS:
            raise ValueError(f"Unknown market cut {cut!r}; expected dt.time or one of {sorted(MARKET_CUTS)}")
        return market_tz(MARKET_CUTS[key][1])
    if isinstance(cut, dt.time) and cut.tzinfo is not None:
        return cut.tzinfo
    return dt.UTC


def resolve_cut_time(
    cut: dt.time | str = DEFAULT_EXPIRY_CUT,
    for_date: dt.date | None = None,
) -> dt.time:
    """Resolve ``cut`` to a ``dt.time`` (naive UTC when ``for_date`` is given, else market-tz aware)."""
    if isinstance(cut, dt.time):
        if for_date is not None and cut.tzinfo is not None:
            aware = dt.datetime.combine(for_date, cut.replace(tzinfo=None), tzinfo=cut.tzinfo)
            return aware.astimezone(dt.UTC).timetz().replace(tzinfo=None)
        return cut
    key = cut.strip().upper()
    if key not in MARKET_CUTS:
        raise ValueError(f"Unknown market cut {cut!r}; expected dt.time or one of {sorted(MARKET_CUTS)}")
    local_t, tz_name = MARKET_CUTS[key]
    tz = market_tz(tz_name)
    if for_date is not None:
        aware = dt.datetime.combine(for_date, local_t, tzinfo=tz)
        return aware.astimezone(dt.UTC).timetz().replace(tzinfo=None)
    return local_t.replace(tzinfo=tz)


def to_utc_datetime(
    d_or_dt: dt.date | dt.datetime,
    default_cut: dt.time | str = DEFAULT_EXPIRY_CUT,
) -> dt.datetime:
    """Normalize a ``date`` (with DST-aware ``default_cut``) or ``datetime`` to a naive UTC ``datetime``."""
    if isinstance(d_or_dt, dt.datetime):
        if d_or_dt.tzinfo is not None:
            return d_or_dt.astimezone(dt.UTC).replace(tzinfo=None)
        return d_or_dt
    if isinstance(default_cut, str):
        key = default_cut.strip().upper()
        if key not in MARKET_CUTS:
            raise ValueError(f"Unknown market cut {default_cut!r}; expected dt.time or one of {sorted(MARKET_CUTS)}")
        local_t, tz_name = MARKET_CUTS[key]
        aware = dt.datetime.combine(d_or_dt, local_t, tzinfo=market_tz(tz_name))
        return aware.astimezone(dt.UTC).replace(tzinfo=None)
    if isinstance(default_cut, dt.time):
        if default_cut.tzinfo is not None:
            aware = dt.datetime.combine(d_or_dt, default_cut.replace(tzinfo=None), tzinfo=default_cut.tzinfo)
            return aware.astimezone(dt.UTC).replace(tzinfo=None)
        return dt.datetime.combine(d_or_dt, default_cut)
    raise TypeError(f"Unsupported cut specification: {default_cut!r}")


@dataclass(frozen=True, slots=True)
class EventWeight:
    """Discrete variance-time jump at an intraday macro announcement timestamp (in UTC)."""

    event_ts: dt.datetime
    event_code: str
    weight_days: float
    vol_surface_id: str = "*"

    def __post_init__(self) -> None:
        if not math.isfinite(self.weight_days) or self.weight_days < 0.0:
            raise ValueError(f"EventWeight.weight_days must be finite and non-negative, got {self.weight_days}")
        object.__setattr__(self, "event_ts", to_utc_datetime(self.event_ts))


@dataclass(frozen=True, slots=True)
class VolClockKnotRow:
    """One row of ``PR_VOL_CLOCK_KNOT`` on an additive subordinated variance-clock layer."""

    vol_surface_id: str
    layer_id: str
    knot_idx: int
    knot_ts: dt.datetime
    cum_eff_years: float
    slope_per_year: float
    scenario_id: str = "BASE"
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        if not self.model_id.strip() or not self.scenario_id.strip():
            raise ValueError("VolClockKnotRow model_id and scenario_id must be non-empty")
        if not self.vol_surface_id.strip() or not self.layer_id.strip():
            raise ValueError("VolClockKnotRow vol_surface_id and layer_id must be non-empty")
        if self.knot_idx < 0:
            raise ValueError(f"VolClockKnotRow.knot_idx must be >= 0, got {self.knot_idx}")
        object.__setattr__(self, "knot_ts", to_utc_datetime(self.knot_ts))
        cum = _require_finite("VolClockKnotRow.cum_eff_years", self.cum_eff_years)
        slope = _require_finite("VolClockKnotRow.slope_per_year", self.slope_per_year)
        if cum < 0.0 or slope < 0.0:
            raise ValueError(f"VolClockKnotRow cum_eff_years ({cum}) and slope_per_year ({slope}) must be >= 0")
        object.__setattr__(self, "cum_eff_years", cum)
        object.__setattr__(self, "slope_per_year", slope)

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "MARKET_ID": self.scenario_id,  # the market the row belongs to: its scenario's own unless PR_SCENARIO.MARKET_ID says otherwise
            "VOL_SURFACE_ID": self.vol_surface_id,
            "LAYER_ID": self.layer_id,
            "KNOT_IDX": self.knot_idx,
            "KNOT_TS": self.knot_ts,
            "CUM_EFF_YEARS": self.cum_eff_years,
            "SLOPE_PER_YEAR": self.slope_per_year,
        }


class VolTimeClock:
    """Subordinated volatility-time clock ``W(t_val -> T_exp)`` in annualized ACT/365F effective years."""

    def __init__(
        self,
        valuation_date: dt.date | dt.datetime,
        *,
        valuation_cut: dt.time | str = DEFAULT_EXPIRY_CUT,
        weekend_weight: float = 1.0,
        holiday_weight: float | None = None,
        calendar: Calendar | None = None,
        events: Sequence[EventWeight] = (),
        normalize_week: bool = False,
    ) -> None:
        if not math.isfinite(weekend_weight) or weekend_weight < 0.0:
            raise ValueError(f"weekend_weight must be finite and >= 0, got {weekend_weight}")
        if holiday_weight is not None and (not math.isfinite(holiday_weight) or holiday_weight < 0.0):
            raise ValueError(f"holiday_weight must be finite and >= 0, got {holiday_weight}")
        if normalize_week and weekend_weight > 3.5:
            raise ValueError(f"weekend_weight ({weekend_weight}) must be <= 3.5 when normalize_week=True")
        self.valuation_date: dt.date = (
            valuation_date.date() if isinstance(valuation_date, dt.datetime) else valuation_date
        )
        self.valuation_ts = to_utc_datetime(valuation_date, valuation_cut)
        self.valuation_cut = valuation_cut
        self.weekend_weight = float(weekend_weight)
        self.holiday_weight = float(holiday_weight) if holiday_weight is not None else None
        self.calendar = calendar
        self.events: tuple[EventWeight, ...] = tuple(sorted(events, key=lambda e: e.event_ts))
        self.normalize_week = bool(normalize_week)
        if self.normalize_week:
            self.weekday_weight = (7.0 - 2.0 * self.weekend_weight) / 5.0
        else:
            self.weekday_weight = 1.0

    def _day_rate_weight(self, d: dt.date) -> float:
        is_wknd = self.calendar.is_weekend(d) if self.calendar is not None else (d.weekday() >= 5)
        if is_wknd:
            return self.weekend_weight
        if self.calendar is not None and not self.calendar.is_business_day(d):
            return self.holiday_weight if self.holiday_weight is not None else self.weekend_weight
        return self.weekday_weight

    def calendar_time(self, expiry: dt.date | dt.datetime, cut: dt.time | str = DEFAULT_EXPIRY_CUT) -> float:
        """Unweighted ACT/365F calendar year fraction from ``self.valuation_ts`` to ``expiry``."""
        exp_ts = to_utc_datetime(expiry, cut)
        return (exp_ts - self.valuation_ts).total_seconds() / (365.0 * 86400.0)

    def effective_time(
        self,
        expiry: dt.date | dt.datetime,
        *,
        vol_surface_id: str = "",
        cut: dt.time | str = DEFAULT_EXPIRY_CUT,
    ) -> float:
        """Event- and weekend-weighted effective variance time ``W(valuation_ts -> expiry) > 0`` in years."""
        exp_ts = to_utc_datetime(expiry, cut)
        if exp_ts <= self.valuation_ts:
            raise ValueError(
                f"effective_time requires expiry ({exp_ts.isoformat()}) > valuation_ts ({self.valuation_ts.isoformat()})"
            )

        if (
            self.weekend_weight == 1.0
            and self.weekday_weight == 1.0
            and self.holiday_weight is None
            and not self.events
        ):
            return (exp_ts - self.valuation_ts).total_seconds() / (365.0 * 86400.0)

        tz = _cut_timezone(cut if isinstance(cut, str) or cut.tzinfo is not None else self.valuation_cut)
        val_local_date = self.valuation_ts.replace(tzinfo=dt.UTC).astimezone(tz).date()
        exp_local_date = exp_ts.replace(tzinfo=dt.UTC).astimezone(tz).date()
        one_day = dt.timedelta(days=1)

        eff_days = 0.0
        d = val_local_date
        while d <= exp_local_date:
            start_utc = dt.datetime.combine(d, dt.time(0, 0), tzinfo=tz).astimezone(dt.UTC).replace(tzinfo=None)
            end_utc = dt.datetime.combine(d + one_day, dt.time(0, 0), tzinfo=tz).astimezone(dt.UTC).replace(tzinfo=None)
            seg_s = max(self.valuation_ts, start_utc)
            seg_e = min(exp_ts, end_utc)
            if seg_e > seg_s:
                eff_days += ((seg_e - seg_s).total_seconds() / 86400.0) * self._day_rate_weight(d)
            d += one_day

        for ev in self.events:
            if self.valuation_ts < ev.event_ts <= exp_ts and (
                ev.vol_surface_id == "*" or (vol_surface_id and ev.vol_surface_id == vol_surface_id)
            ):
                eff_days += ev.weight_days

        if eff_days <= 0.0:
            raise ValueError(
                f"Effective variance time must be strictly positive (got eff_days={eff_days}) "
                f"between {self.valuation_ts.isoformat()} and {exp_ts.isoformat()}"
            )
        return eff_days / 365.0

    def to_clock_knots(
        self,
        *,
        model_id: str = DEFAULT_MODEL_ID,
        scenario_id: str = "BASE",
        vol_surface_id: str,
        horizon_ts: dt.datetime,
        cut: dt.time | str | None = None,
    ) -> list[VolClockKnotRow]:
        """Materialize ``BASE`` (weekend/holiday slope) and ``EVENTS`` (Dirac jump) ``PR_VOL_CLOCK_KNOT`` layers."""
        h_ts = to_utc_datetime(horizon_ts)
        if h_ts <= self.valuation_ts:
            raise ValueError(
                f"VolTimeClock.to_clock_knots requires horizon_ts ({h_ts}) > valuation_ts ({self.valuation_ts})"
            )

        out: list[VolClockKnotRow] = []
        has_day_weights = self.weekend_weight != 1.0 or self.weekday_weight != 1.0 or self.holiday_weight is not None
        eff_cut = cut if cut is not None else self.valuation_cut
        tz = _cut_timezone(eff_cut if isinstance(eff_cut, str) or eff_cut.tzinfo is not None else self.valuation_cut)

        if not has_day_weights:
            out.append(
                VolClockKnotRow(
                    model_id=model_id,
                    scenario_id=scenario_id,
                    vol_surface_id=vol_surface_id,
                    layer_id="BASE",
                    knot_idx=0,
                    knot_ts=self.valuation_ts,
                    cum_eff_years=0.0,
                    slope_per_year=1.0,
                )
            )
        else:
            val_local_date = self.valuation_ts.replace(tzinfo=dt.UTC).astimezone(tz).date()
            end_local_date = h_ts.replace(tzinfo=dt.UTC).astimezone(tz).date()
            one_day = dt.timedelta(days=1)
            cum_days = 0.0
            k_idx = 0
            d = val_local_date
            prev_ts = self.valuation_ts
            while d <= end_local_date:
                start_utc = dt.datetime.combine(d, dt.time(0, 0), tzinfo=tz).astimezone(dt.UTC).replace(tzinfo=None)
                seg_start = max(self.valuation_ts, start_utc)
                w_d = self._day_rate_weight(d)
                if k_idx == 0:
                    out.append(
                        VolClockKnotRow(
                            model_id=model_id,
                            scenario_id=scenario_id,
                            vol_surface_id=vol_surface_id,
                            layer_id="BASE",
                            knot_idx=k_idx,
                            knot_ts=seg_start,
                            cum_eff_years=0.0,
                            slope_per_year=w_d,
                        )
                    )
                    k_idx += 1
                    prev_ts = seg_start
                else:
                    prev_local = (prev_ts.replace(tzinfo=dt.UTC).astimezone(tz)).date()
                    cum_days += ((seg_start - prev_ts).total_seconds() / 86400.0) * self._day_rate_weight(prev_local)
                    out.append(
                        VolClockKnotRow(
                            model_id=model_id,
                            scenario_id=scenario_id,
                            vol_surface_id=vol_surface_id,
                            layer_id="BASE",
                            knot_idx=k_idx,
                            knot_ts=seg_start,
                            cum_eff_years=cum_days / 365.0,
                            slope_per_year=w_d,
                        )
                    )
                    k_idx += 1
                    prev_ts = seg_start
                d += one_day
            # Terminal horizon knot for flat calendar-time slope extrapolation beyond horizon_ts
            if h_ts > prev_ts:
                prev_local = (prev_ts.replace(tzinfo=dt.UTC).astimezone(tz)).date()
                cum_days += ((h_ts - prev_ts).total_seconds() / 86400.0) * self._day_rate_weight(prev_local)
                out.append(
                    VolClockKnotRow(
                        model_id=model_id,
                        scenario_id=scenario_id,
                        vol_surface_id=vol_surface_id,
                        layer_id="BASE",
                        knot_idx=k_idx,
                        knot_ts=h_ts,
                        cum_eff_years=cum_days / 365.0,
                        slope_per_year=1.0,
                    )
                )

        ev_by_ts: dict[dt.datetime, float] = {}
        for ev in self.events:
            if self.valuation_ts < ev.event_ts and (ev.vol_surface_id == "*" or ev.vol_surface_id == vol_surface_id):
                ev_by_ts[ev.event_ts] = ev_by_ts.get(ev.event_ts, 0.0) + ev.weight_days
        if ev_by_ts:
            out.append(
                VolClockKnotRow(
                    model_id=model_id,
                    scenario_id=scenario_id,
                    vol_surface_id=vol_surface_id,
                    layer_id="EVENTS",
                    knot_idx=0,
                    knot_ts=self.valuation_ts,
                    cum_eff_years=0.0,
                    slope_per_year=0.0,
                )
            )
            running_days = 0.0
            for idx, (ev_ts, w_days) in enumerate(sorted(ev_by_ts.items()), start=1):
                running_days += w_days
                out.append(
                    VolClockKnotRow(
                        model_id=model_id,
                        scenario_id=scenario_id,
                        vol_surface_id=vol_surface_id,
                        layer_id="EVENTS",
                        knot_idx=idx,
                        knot_ts=ev_ts,
                        cum_eff_years=running_days / 365.0,
                        slope_per_year=0.0,
                    )
                )
        return out
