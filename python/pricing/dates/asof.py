"""The run's one rule tying an as-of time to its valuation date.

A scenario is valued at an as-of TIME; schedules, accruals and discount factors work in DATES. One rule for the whole
run ties the two: a zone and a cut time (the owner's ruling, 2026-12-03: "date-from-timestamp can be one for whole
run"). A scenario given only a date is valued at that date's cut; a scenario given a time is valued on that time's
local date in the run's zone. A date and a time that disagree under the rule are refused when the row is built.

Timestamps are naive UTC throughout the store (a zoned ``datetime`` is converted on the way in).
"""

from __future__ import annotations

import datetime as dt
from zoneinfo import ZoneInfo

DEFAULT_RUN_ZONE = "America/New_York"
DEFAULT_RUN_CUT = dt.time(17, 0, 0)

_run: tuple[str, dt.time] = (DEFAULT_RUN_ZONE, DEFAULT_RUN_CUT)


def run_cut() -> tuple[str, dt.time]:
    """The run's ``(zone, cut time)``."""
    return _run


def set_run_cut(zone: str = DEFAULT_RUN_ZONE, cut: dt.time = DEFAULT_RUN_CUT) -> None:
    """Set the run's rule, once, before any scenario row is built: an IANA zone and a local cut time."""
    global _run
    if cut.tzinfo is not None:
        raise ValueError("the run's cut is a local time in the run's zone; give it without a tzinfo")
    ZoneInfo(zone)  # an unknown zone is refused here
    _run = (zone, cut)


def _utc_naive(ts: dt.datetime) -> dt.datetime:
    return ts.astimezone(dt.UTC).replace(tzinfo=None) if ts.tzinfo is not None else ts


def as_of_ts(valuation_date: dt.date) -> dt.datetime:
    """The as-of time of a scenario given only a date: that date at the run's cut, as naive UTC."""
    zone, cut = _run
    return dt.datetime.combine(valuation_date, cut, tzinfo=ZoneInfo(zone)).astimezone(dt.UTC).replace(tzinfo=None)


def as_of_date(valuation_ts: dt.datetime) -> dt.date:
    """The valuation date of an as-of time: its local date in the run's zone (a naive time is UTC)."""
    zone, _cut = _run
    return _utc_naive(valuation_ts).replace(tzinfo=dt.UTC).astimezone(ZoneInfo(zone)).date()


def resolve_as_of(valuation_date: dt.date, valuation_ts: dt.datetime | None) -> dt.datetime:
    """The scenario's as-of time as naive UTC: the date's cut when no time is given; else the time, refused when its
    date under the run's rule is not ``valuation_date``."""
    if valuation_ts is None:
        return as_of_ts(valuation_date)
    ts = _utc_naive(valuation_ts)
    implied = as_of_date(ts)
    if implied != valuation_date:
        zone, _cut = _run
        raise ValueError(
            f"AS_OF_MISMATCH: valuation_ts {ts.isoformat()} UTC is {implied} in the run's zone {zone}, "
            f"not valuation_date {valuation_date}"
        )
    return ts
