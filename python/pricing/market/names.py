"""Names for market data and for market-model parameters: one string key each.

Everything the library quotes, fits or differentiates has a name, and the name is its key in a table, a snapshot,
a risk report or a Jacobian. A name is one string of slots separated by ``~``::

    <ROLE>~<TYPE>~<ASSET>~<CLASS>~<INDEX>~<INDEX>...

- ``ROLE`` says which side of a model the value is on, and is never left to context:
  ``MD`` is MARKET DATA, a value the market shows, quoted in transactions and on screens (a par rate, a futures
  price, an FX spot, a quoted vol); it means the same to everyone.
  ``MM`` is a MARKET MODEL value, a number a model holds and only that model's code can interpret (a curve knot,
  a jump size, a SABR alpha).
- ``TYPE`` is the kind of market (``IR``, ``FX``, ``IR_VOL``).
- ``ASSET`` is what it belongs to: a currency (``USD``), an FX pair (``EURUSD``), or a curve or surface id
  (``USD-OIS``). An asset is written with dashes, never underscores, as the CSA terms it links to are
  (``USD-OIS``): a curve id ``USD_OIS`` is named ``USD-OIS``.
- ``CLASS`` is the instrument quoted or the quantity held (``SOFR-SWAP``, ``DEPO``, ``SPOT``, ``ZERO``, ``JUMP``,
  ``ALPHA``).
- each ``INDEX`` is one coordinate (a tenor, a date, an event code); a value has as many as its dimension needs.

So ``MD~IR~USD~SOFR-SWAP~5Y`` is a quote, ``MM~IR~USD-OIS~ZERO~5Y`` a fitted knot, and
``MM~IR_VOL~USD-SABR~ALPHA~6M~12M`` a point of a two-dimensional surface. A sensitivity is two names joined by
``|``: ``MM~IR~USD-OIS~ZERO~5Y|MD~IR~USD~SOFR-SWAP~5Y`` is d(knot) / d(quote). Because the slots are positional,
any table keyed by name can be grouped by role, type, asset, class or any index without a schema per kind.

``~`` is the separator because a slot needs richer text than one word (``SOFR-SWAP``, ``USD-OIS``, a ticker such as
``BRK.B``) and ``~`` appears in none of it. A slot holds no ``~``, ``|``, ``@`` or space (``@`` is kept for a
quote-side suffix such as ``@bid``, which this module does not write yet).

A name means the same on every valuation date: a pillar is named by its tenor (:func:`tenor_label`), and its date
is data on the row. So a risk or a fitted value can be joined by name across a run of as-of times.
"""

from __future__ import annotations

import calendar
import datetime as dt
from collections.abc import Callable, Sequence
from dataclasses import dataclass

MARKET_DATA = "MD"
MARKET_MODEL = "MM"
_ROLES = (MARKET_DATA, MARKET_MODEL)
_SEP = "~"
_FORBIDDEN = (_SEP, "|", "@", " ")


def _token(kind: str, value: object) -> str:
    if isinstance(value, float):
        raise ValueError(f"{kind} {value!r}: a float is not a name token; use a tenor, a date or a code")
    text = value.isoformat() if isinstance(value, (dt.date, dt.datetime)) else str(value)
    text = text.strip()
    if not text or any(ch in text for ch in _FORBIDDEN):
        raise ValueError(f"{kind} {value!r} must be non-empty and hold none of {_FORBIDDEN}")
    return text


def _name(role: str, type_: str, asset: str, class_: str, index: tuple[object, ...]) -> str:
    head = [_token(kind, v).upper() for kind, v in (("type", type_), ("asset", asset), ("class", class_))]
    head[1] = head[1].replace("_", "-")  # an asset is written with dashes, as the CSA terms it links to: USD-OIS
    return _SEP.join([role, *head, *(_token("index", i) for i in index)])


def market_name(type_: str, asset: str, class_: str, *index: object) -> str:
    """The name of a market-data value: ``market_name("IR", "USD", "SOFR-SWAP", "5Y") == "MD~IR~USD~SOFR-SWAP~5Y"``."""
    return _name(MARKET_DATA, type_, asset, class_, index)


def model_name(type_: str, asset: str, class_: str, *index: object) -> str:
    """The name of a market-model value: ``model_name("IR", "USD_OIS", "ZERO", "5Y") == "MM~IR~USD-OIS~ZERO~5Y"``."""
    return _name(MARKET_MODEL, type_, asset, class_, index)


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
    asset: str, start: dt.date, dates: Sequence[dt.date], is_business_day: Callable[[dt.date], bool] | None = None
) -> tuple[str, ...]:
    """:func:`tenor_label` of each date; two dates that read as one tenor are refused, since a name holds one pillar."""
    seen: dict[str, dt.date] = {}
    for d in dates:
        lab = tenor_label(start, d, is_business_day)
        if seen.setdefault(lab, d) != d:
            raise ValueError(
                f"{asset}: pillars {seen[lab]} and {d} both read as {lab} from {start}; a name holds one pillar, "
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
    type: str
    asset: str
    class_: str
    index: tuple[str, ...]

    @property
    def is_market_data(self) -> bool:
        return self.role == MARKET_DATA

    @property
    def is_market_model(self) -> bool:
        return self.role == MARKET_MODEL


def parse_name(name: str) -> Name:
    """Split a name into role, type, asset, class and index; anything not shaped like one is refused."""
    if any(ch in name for ch in ("|", "@", " ")):
        raise ValueError(f"{name!r} is not a single name")
    parts = name.split(_SEP)
    if len(parts) < 4 or parts[0] not in _ROLES or not all(parts):
        raise ValueError(f"{name!r} is not <MD|MM>~<TYPE>~<ASSET>~<CLASS>[~<INDEX>...]")
    return Name(parts[0], parts[1], parts[2], parts[3], tuple(parts[4:]))
