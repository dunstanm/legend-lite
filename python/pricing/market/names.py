"""Names for market data and for market-model parameters: one string key each.

Everything the library quotes, fits or differentiates has a name, and the name is its key in a table, a snapshot,
a risk report or a Jacobian. A name is one string with natural splits::

    <ROLE>_<SUBJECT>_<MEASURE>.<INDEX>.<INDEX>...

- ``ROLE`` says which side of a model the value is on, and is never left to context:
  ``MD`` is MARKET DATA, a value the market shows (a par rate, a futures price, an FX spot, a quoted vol);
  ``MP`` is a MODEL PARAMETER, a value a market model holds (a curve knot, a jump size, a SABR alpha).
- ``SUBJECT`` is what it belongs to (``USD_OIS``, ``EURUSD``, ``USD_SABR``); it may contain underscores.
- ``MEASURE`` is one word saying what is measured (``QUOTE``, ``SPOT``, ``ZERO``, ``JUMP``, ``ALPHA``).
- each ``INDEX`` is one coordinate (a tenor, a date, an event code); a value has as many as its dimension needs.

So ``MD_USD_OIS_QUOTE.5Y`` is a quote, ``MP_USD_OIS_ZERO.5Y`` a fitted knot, and
``MP_USD_SABR_ALPHA.6M.12M`` a point of a two-dimensional surface. A sensitivity is two names joined by
``|``: ``MP_USD_OIS_ZERO.5Y|MD_USD_OIS_QUOTE.5Y`` is d(knot) / d(quote). Because the splits are regular,
any table keyed by name can be grouped by role, subject, measure or any index without a schema per kind.

A name means the same on every valuation date: a pillar is named by its tenor (:func:`tenor_label`), and its date
is data on the row. So a risk or a fitted value can be joined by name across a run of as-of times.
"""

from __future__ import annotations

import calendar
import datetime as dt
from collections.abc import Callable, Sequence
from dataclasses import dataclass

MARKET_DATA = "MD"
MODEL_PARAM = "MP"
_ROLES = (MARKET_DATA, MODEL_PARAM)
_FORBIDDEN = (".", "|", " ")


def _token(kind: str, value: object) -> str:
    if isinstance(value, float):
        raise ValueError(f"{kind} {value!r}: a float is not a name token; use a tenor, a date or a code")
    text = value.isoformat() if isinstance(value, (dt.date, dt.datetime)) else str(value)
    text = text.strip()
    if not text or any(ch in text for ch in _FORBIDDEN):
        raise ValueError(f"{kind} {value!r} must be non-empty and hold none of {_FORBIDDEN}")
    return text


def _name(role: str, subject: str, measure: str, index: tuple[object, ...]) -> str:
    m = _token("measure", measure).upper()
    if "_" in m:
        raise ValueError(f"measure {measure!r} must be one word: the last word of a name's head is its measure")
    head = f"{role}_{_token('subject', subject).upper()}_{m}"
    return ".".join([head, *(_token("index", i) for i in index)])


def market_name(subject: str, measure: str, *index: object) -> str:
    """The name of a market-data value: ``market_name("USD_OIS", "QUOTE", "5Y") == "MD_USD_OIS_QUOTE.5Y"``."""
    return _name(MARKET_DATA, subject, measure, index)


def param_name(subject: str, measure: str, *index: object) -> str:
    """The name of a model parameter: ``param_name("USD_OIS", "ZERO", "5Y") == "MP_USD_OIS_ZERO.5Y"``."""
    return _name(MODEL_PARAM, subject, measure, index)


def _add_months(d: dt.date, months: int) -> dt.date:
    y, m = divmod(d.year * 12 + d.month - 1 + months, 12)
    return dt.date(y, m + 1, min(d.day, calendar.monthrange(y, m + 1)[1]))


def tenor_label(start: dt.date, end: dt.date, is_business_day: Callable[[dt.date], bool] | None = None) -> str:
    """The tenor ``end`` reads as from ``start``: a pillar's label in a name (``5Y``, ``18M``, ``2W``, ``1B``).

    A name must mean the same on every valuation date, so a curve pillar, a quote or an expiry is named by its
    tenor, never by its date; the date is data on the row. The label is the nearest standard tenor: business days
    below a week, whole weeks below 26 days, otherwise the nearest whole month, written in years when it is a whole
    number of them. A spot lag or a business-day adjustment moves a pillar a few days and leaves its label alone.

    Below a week the count is of business days, so the next business day is ``1B`` on every day: Friday to Monday
    is ``1B``, not three days (``B``, not ``D``, so the name says business days). A business day is a weekday
    unless ``is_business_day`` says otherwise (a calendar's own test, for its holidays).
    A dated pillar (a meeting, a futures expiry) has no tenor: give it its own name.
    """
    if isinstance(start, dt.datetime) or isinstance(end, dt.datetime):
        raise TypeError("tenor_label takes dates, not timestamps")
    days = (end - start).days
    if days < 0:
        raise ValueError(f"{end} is before {start}: it has no tenor from there")
    if days < 7:
        open_ = is_business_day or (lambda d: d.weekday() < 5)
        count = sum(1 for i in range(1, days + 1) if open_(start + dt.timedelta(days=i)))
        return f"{max(count, 1) if days else 0}B"  # a target on a closed day right after the start is still a day on
    if days < 26:
        return f"{days // 7}W"
    months = (end.year - start.year) * 12 + end.month - start.month
    off = (end - _add_months(start, months)).days
    months = max(months + (1 if off > 15 else -1 if off < -15 else 0), 1)
    return f"{months // 12}Y" if months % 12 == 0 else f"{months}M"


def pillar_labels(
    subject: str, start: dt.date, dates: Sequence[dt.date], is_business_day: Callable[[dt.date], bool] | None = None
) -> tuple[str, ...]:
    """:func:`tenor_label` of each date; two dates that read as one tenor are refused, since a name holds one pillar."""
    seen: dict[str, dt.date] = {}
    for d in dates:
        lab = tenor_label(start, d, is_business_day)
        if seen.setdefault(lab, d) != d:
            raise ValueError(
                f"{subject}: pillars {seen[lab]} and {d} both read as {lab} from {start}; a name holds one pillar, "
                "so give these their own names"
            )
    return tuple(seen)


def sensitivity_name(output: str, input_: str) -> str:
    """d(output) / d(input), both names: ``output|input``."""
    parse_name(output)
    parse_name(input_)
    return f"{output}|{input_}"


@dataclass(frozen=True, slots=True)
class Name:
    """A parsed name."""

    role: str
    subject: str
    measure: str
    index: tuple[str, ...]

    @property
    def is_market_data(self) -> bool:
        return self.role == MARKET_DATA

    @property
    def is_model_param(self) -> bool:
        return self.role == MODEL_PARAM


def parse_name(name: str) -> Name:
    """Split a name into role, subject, measure and index; anything not shaped like one is refused."""
    if "|" in name or " " in name:
        raise ValueError(f"{name!r} is not a single name")
    head, *index = name.split(".")
    parts = head.split("_")
    if len(parts) < 3 or parts[0] not in _ROLES or not all(parts) or not all(index):
        raise ValueError(f"{name!r} is not <MD|MP>_<SUBJECT>_<MEASURE>[.<INDEX>...]")
    return Name(parts[0], "_".join(parts[1:-1]), parts[-1], tuple(index))
