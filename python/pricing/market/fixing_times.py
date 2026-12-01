"""When an index's fixing is published, and the rows of ``PR_FIXING_TIME``.

A fixing is keyed by its index and fixing date (``PR_FIXING``). When it becomes known is reference data, from the
convention of the index: the local time it is published, and how many weekdays after the fixing date (an overnight
rate is published the next morning; a term rate on its fixing date). A coupon is valued by time (the owner's rule,
2026-12-03): before the fixing time it is projected off the curve; from the fixing time a supplied fixing is used; with
none supplied it is still projected until the following day, and from then the fixing is missing.

The publication times here are conventions to check against each administrator's; a caller with better data supplies
its own ``FixingTimeRow`` rows (``MarketData.fixing_times``), which take precedence.
"""

from __future__ import annotations

import datetime as dt
from collections.abc import Iterable, Sequence
from zoneinfo import ZoneInfo

from pricing.market.data import FixingTimeRow
from pricing.market.symbols import normalize_rate_index

# index -> (local publication time, zone, weekdays after the fixing date)
FIXING_PUBLICATION: dict[str, tuple[dt.time, str, int]] = {
    "USD-SOFR": (dt.time(8, 0), "America/New_York", 1),
    "EUR-ESTR": (dt.time(8, 0), "Europe/Berlin", 1),
    "GBP-SONIA": (dt.time(9, 0), "Europe/London", 1),
    "JPY-TONAR": (dt.time(10, 0), "Asia/Tokyo", 1),
    "CHF-SARON": (dt.time(18, 0), "Europe/Zurich", 0),
    "AUD-AONIA": (dt.time(9, 0), "Australia/Sydney", 1),
    "CAD-CORRA": (dt.time(9, 0), "America/Toronto", 1),
    "USD-TERM-3M": (dt.time(5, 0), "America/Chicago", 0),
    "USD-TERM-6M": (dt.time(5, 0), "America/Chicago", 0),
    "EUR-EURIBOR-1M": (dt.time(11, 0), "Europe/Brussels", 0),
    "EUR-EURIBOR-3M": (dt.time(11, 0), "Europe/Brussels", 0),
    "EUR-EURIBOR-6M": (dt.time(11, 0), "Europe/Brussels", 0),
    "EUR-EURIBOR-12M": (dt.time(11, 0), "Europe/Brussels", 0),
    "JPY-TIBOR-1M": (dt.time(11, 0), "Asia/Tokyo", 0),
    "JPY-TIBOR-3M": (dt.time(11, 0), "Asia/Tokyo", 0),
    "JPY-TIBOR-6M": (dt.time(11, 0), "Asia/Tokyo", 0),
    "AUD-BBSW-3M": (dt.time(10, 30), "Australia/Sydney", 0),
    "AUD-BBSW-6M": (dt.time(10, 30), "Australia/Sydney", 0),
}


def _utc_naive(local: dt.datetime) -> dt.datetime:
    return local.astimezone(dt.UTC).replace(tzinfo=None)


def fixing_time_row(rate_index: str, fixing_date: dt.date) -> FixingTimeRow:
    """The convention's row for one fixing: published at the index's time on the publication day (the fixing date
    plus its weekdays), required from the start of the following day in the index's zone."""
    idx = normalize_rate_index(rate_index)
    if idx not in FIXING_PUBLICATION:
        raise KeyError(f"no fixing publication convention for {idx!r}; supply FixingTimeRow rows for it")
    local_time, zone, lag = FIXING_PUBLICATION[idx]
    day = fixing_date
    for _ in range(lag):
        day += dt.timedelta(days=1)
        while day.weekday() >= 5:
            day += dt.timedelta(days=1)
    tz = ZoneInfo(zone)
    published = dt.datetime.combine(day, local_time, tzinfo=tz)
    required = dt.datetime.combine(day + dt.timedelta(days=1), dt.time(0, 0), tzinfo=tz)
    return FixingTimeRow(idx, fixing_date, _utc_naive(published), _utc_naive(required))


def fixing_time_rows(
    cashflows: Iterable[object], ois_obs: Iterable[object], supplied: Sequence[FixingTimeRow] = ()
) -> tuple[FixingTimeRow, ...]:
    """Every fixing the rows can ask for, as ``PR_FIXING_TIME`` rows: the supplied ones, and the convention's for the
    rest (a coupon's own fixing date; each daily observation's, on its coupon's index)."""
    have = {(t.rate_index, t.fixing_date): t for t in supplied}
    index_of: dict[tuple[str, str, int], str] = {}
    need: set[tuple[str, dt.date]] = set()
    for c in cashflows:
        if c.rate_index is None:
            continue
        idx = normalize_rate_index(c.rate_index)
        index_of[(c.trade_id, c.leg_id, c.cf_idx)] = idx
        if c.fixing_date is not None:
            need.add((idx, c.fixing_date))
    for o in ois_obs:
        idx = index_of.get((o.trade_id, o.leg_id, o.cf_idx))
        if idx is not None:
            need.add((idx, o.fixing_date))
    rows = dict(have)
    for idx, d in sorted(need - set(have)):
        rows[(idx, d)] = fixing_time_row(idx, d)
    return tuple(rows[k] for k in sorted(rows))
