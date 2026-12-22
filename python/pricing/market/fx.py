"""FX: the market's spot quote, its spot date, and the model's value of a currency today.

Every rate here is labelled OVER/UNDER, and a pair is written UNDER then OVER: ``USDJPY`` is JPY/USD, yen per
dollar; ``EURUSD`` is USD/EUR, dollars per euro. A rate OVER/UNDER is an amount of OVER for one unit of UNDER, so
units check like dimensions: it turns an amount of UNDER into an amount of OVER.

The market quotes spot FX (``MD~FX~<UNDER><OVER>~SPOT``), which settles on the spot date T, two business days on
for most pairs. A pricing model wants the rate for exchange TODAY, FX(0). The two are tied by the two discount
curves under one collateral::

    FX(T) = FX(0) * DF_UNDER(0, T) / DF_OVER(0, T)

Read it by units: one UNDER at T is worth DF_UNDER of UNDER today, FX(0) turns that into OVER today, and dividing by
DF_OVER carries the OVER amount up to T. So the fit is ``FX(0) = FX(T) * DF_OVER(0, T) / DF_UNDER(0, T)``.

The model holds FX(0) one way only, USD/CCY, the amount of USD for one unit of each currency
(``MM~FX~<CCY>USD~TODAY``, a row of ``MM_FX_TODAY``: the name carries the pair, UNDER then OVER, so nobody has to
remember which way up it is stored; ``MM~FX~JPYUSD~TODAY`` is USD/JPY). A rate between two currencies is the ratio of
their rows, so no pair is held in two directions, and FX risk is taken to those points
(:func:`pricing.market.param_maps.fx_today_map`), where it reads as the equivalent cash held today.

It imports the pricing engine, so ``pricing.market`` does not import it: use ``pricing.market.fx``.
"""

from __future__ import annotations

import dataclasses
import datetime as dt
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path

from pricing.dates.calendars import Calendar, resolve_calendar
from pricing.engines.pure_runner import run_pure_discount_factors
from pricing.market.data import DfTarget, FxTodayRow, MarketData
from pricing.market.names import market_name
from pricing.market.symbols import DEFAULT_MODEL_ID, DEFAULT_PAYMENT_CALENDAR_BY_CCY, NUMERAIRE_CCY, normalize_ccy, normalize_csa, require_finite

_US_CALENDAR = "USNY"
# business days from the trade date to the spot date; a pair not listed here settles in two
FX_SPOT_LAG_DAYS: dict[frozenset[str], int] = {frozenset(("USD", "CAD")): 1}


@dataclass(frozen=True, slots=True)
class FxSpotQuote:
    """The market's spot rate OVER/UNDER of the pair UNDER-OVER, in the market's direction: ``rate`` of ``over_ccy`` for one
    ``under_ccy``, settling on the spot date. ``FxSpotQuote("S", "USD", "JPY", 150.0)`` is USDJPY, JPY/USD, 150 yen per dollar."""

    quote_id: str
    under_ccy: str
    over_ccy: str
    rate: float

    def __post_init__(self) -> None:
        if not self.quote_id.strip():
            raise ValueError("quote_id must not be empty")
        object.__setattr__(self, "under_ccy", normalize_ccy(self.under_ccy))
        object.__setattr__(self, "over_ccy", normalize_ccy(self.over_ccy))
        if self.under_ccy == self.over_ccy:
            raise ValueError(f"FxSpotQuote {self.quote_id!r} is of one currency, {self.under_ccy}")
        if require_finite("rate", self.rate) <= 0.0:
            raise ValueError(f"rate must be > 0, got {self.rate}")

    def name_at(self, valuation_date: dt.date | None = None) -> str:
        """The quote's market-data name, ``MD~FX~<UNDER><OVER>~SPOT``; it has no tenor, so the date is not read."""
        return market_name("FX", f"{self.under_ccy}{self.over_ccy}", "SPOT")

    @property
    def name(self) -> str:
        return self.name_at()

    def shifted(self, quote_id: str, shift: float) -> FxSpotQuote:
        """The same quote under another id with its rate moved by ``shift``."""
        return dataclasses.replace(self, quote_id=quote_id, rate=self.rate + shift)


def _calendar_of(ccy: str, calendars: Mapping[str, Calendar]) -> Calendar:
    code = DEFAULT_PAYMENT_CALENDAR_BY_CCY.get(ccy)
    if code is None:
        raise KeyError(f"no payment calendar is registered for {ccy}; add it to DEFAULT_PAYMENT_CALENDAR_BY_CCY")
    return resolve_calendar(code, calendars)


def fx_spot_date(trade_date: dt.date, under_ccy: str, over_ccy: str, calendars: Mapping[str, Calendar]) -> dt.date:
    """The date a spot trade of the pair done on ``trade_date`` settles.

    The lag (two business days, one for the pairs in :data:`FX_SPOT_LAG_DAYS`) is counted for each currency on its
    own calendar, except USD: a US holiday on a day in between does not delay spot. The spot date itself must be a
    business day in both currencies, and for a pair with USD in New York too; the first such day on or after the
    latest count is the spot date.

    For a pair without USD the market is not of one mind on whether a New York holiday blocks the spot date (rule
    not yet confirmed against a primary source, 2026-12-22), so a spot date that lands on one is refused here, never
    silently taken or rolled.
    """
    a, b = normalize_ccy(under_ccy), normalize_ccy(over_ccy)
    if a == b:
        raise ValueError(f"a spot date needs two currencies, got {a} twice")
    lag = FX_SPOT_LAG_DAYS.get(frozenset((a, b)), 2)
    cals = {c: _calendar_of(c, calendars) for c in (a, b)}
    us = resolve_calendar(_US_CALENDAR, calendars)
    counted = [cals[c].advance_business_days(trade_date, lag) for c in (a, b) if c != "USD"]
    d = max(counted)
    has_usd = "USD" in (a, b)
    while not (all(cal.is_business_day(d) for cal in cals.values()) and (not has_usd or us.is_business_day(d))):
        d += dt.timedelta(days=1)
    if not has_usd and not us.is_business_day(d):
        raise ValueError(
            f"the {a}{b} spot date from {trade_date} would be {d}, a New York holiday: whether that blocks a pair "
            "without USD is not settled, so it is refused; quote the two currencies against USD"
        )
    return d


def fx_today_rows(
    spots: Sequence[FxSpotQuote],
    market: MarketData,
    *,
    valuation_date: dt.date,
    calendars: Mapping[str, Calendar],
    csa: str = NUMERAIRE_CCY,
    model_id: str = DEFAULT_MODEL_ID,
    scenario_id: str = "BASE",
    pricing_dir: Path | None = None,
) -> tuple[FxTodayRow, ...]:
    """The rows of ``MM_FX_TODAY`` the spot quotes give in one model and scenario: each currency's rate today USD/CCY, the amount of USD
    for one unit of it, ``FX(0) = FX(T) * DF_OVER(0, T) / DF_UNDER(0, T)`` with OVER = USD and UNDER = the currency.

    Each quote must have USD on one side (a cross is the ratio of two rows, never a quote of its own here). Both
    currencies are discounted from the spot date on the curves the model binds for them under the one collateral
    ``csa``, read from the database (``pricing::targetCurveDiscountFactors``). The numeraire's own row, of value 1, is
    included, so every currency joins the same way. A currency quoted twice, or with no binding, is refused.
    """
    collateral = normalize_csa(csa)
    curve_of = {b.ccy: b.discount_curve_id for b in market.discount_bindings if b.model_id == model_id and b.csa == collateral}
    if NUMERAIRE_CCY not in curve_of:
        raise KeyError(f"model {model_id!r} binds no {NUMERAIRE_CCY} discount curve under CSA {collateral}")
    legs: list[tuple[str, float, dt.date]] = []  # the currency (UNDER), its spot rate USD/CCY, the spot date
    for q in spots:
        if NUMERAIRE_CCY not in (q.under_ccy, q.over_ccy):
            raise ValueError(f"{q.name} is a cross: quote each currency against {NUMERAIRE_CCY}")
        ccy, in_numeraire = (q.under_ccy, q.rate) if q.over_ccy == NUMERAIRE_CCY else (q.over_ccy, 1.0 / q.rate)
        if any(ccy == seen for seen, _v, _d in legs):
            raise ValueError(f"{ccy} is quoted against {NUMERAIRE_CCY} twice; a currency has one value today")
        if ccy not in curve_of:
            raise KeyError(f"model {model_id!r} binds no {ccy} discount curve under CSA {collateral}")
        legs.append((ccy, in_numeraire, fx_spot_date(valuation_date, q.under_ccy, q.over_ccy, calendars)))
    targets = {
        DfTarget(curve_of[c], d, scenario_id, model_id)
        for ccy, _v, d in legs
        for c in (ccy, NUMERAIRE_CCY)
    }
    dfs = run_pure_discount_factors(market, sorted(targets, key=lambda t: (t.curve_id, t.target_date)), pricing_dir=pricing_dir) if targets else {}

    def df(ccy: str, d: dt.date) -> float:
        return dfs[(model_id, scenario_id, curve_of[ccy], d)]

    rows = [FxTodayRow(NUMERAIRE_CCY, 1.0, scenario_id, model_id)]
    rows += [FxTodayRow(ccy, v * df(NUMERAIRE_CCY, d) / df(ccy, d), scenario_id, model_id) for ccy, v, d in legs]
    return tuple(rows)
