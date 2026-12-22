"""Pure-backed portfolio container, pricing engine facade, and mutable-free market session."""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass, replace
from datetime import date
from pathlib import Path
from typing import Any

from pricing.dates.calendars import Calendar
from pricing.engines.pure_runner import (
    run_pure_cashflow_pvs,
    run_pure_discount_factors,
    run_pure_portfolio_npvs,
    run_pure_swaption_pvs,
    run_pure_swaption_pvs_in_ccy,
    run_pure_trade_pvs_in_ccy,
)
from pricing.instruments.rates import (
    FloatFloatSwapSpec,
    FraSpec,
    OisFutureSpec,
    OisSwapSpec,
    SwapSpec,
    XccySwapSpec,
    expand_float_float_swap_to_cashflows,
    expand_fra_to_cashflows,
    expand_ois_future_to_cashflows,
    expand_ois_swap_to_cashflows,
    expand_swap_to_cashflows,
    expand_xccy_swap_to_cashflows,
)
from pricing.instruments.rows import CashflowRow, OisObsRow, SwaptionLegRow, SwaptionRow
from pricing.instruments.swaptions import SwaptionSpec, expand_swaption_to_rows
from pricing.market.params import ParamShifter, require_map_of
from pricing.market.data import CurveKnot, DfTarget, FxTodayRow, MarketData, SabrPointRow, VolPointRow
from pricing.market.symbols import normalize_ccy


@dataclass(frozen=True, slots=True)
class PortfolioBook:
    """Immutable heterogeneous trade book combining linear cashflows and European swaptions."""

    cashflows: tuple[CashflowRow, ...] = ()
    ois_obs: tuple[OisObsRow, ...] = ()
    swaptions: tuple[SwaptionRow, ...] = ()
    swaption_legs: tuple[SwaptionLegRow, ...] = ()

    @classmethod
    def merge(cls, *books: PortfolioBook) -> PortfolioBook:
        """Combine multiple :class:`PortfolioBook` instances."""
        cfs: list[CashflowRow] = []
        obs: list[OisObsRow] = []
        swps: list[SwaptionRow] = []
        slegs: list[SwaptionLegRow] = []
        for b in books:
            cfs.extend(b.cashflows)
            obs.extend(b.ois_obs)
            swps.extend(b.swaptions)
            slegs.extend(b.swaption_legs)
        return cls(tuple(cfs), tuple(obs), tuple(swps), tuple(slegs))

    @classmethod
    def from_specs(
        cls,
        specs: Sequence[Any],
        *,
        calendars: Mapping[str, Calendar],
        valuation_date: date | None = None,
    ) -> PortfolioBook:
        """Expand high-level rate/swaption instrument specs into one :class:`PortfolioBook`."""
        cfs: list[CashflowRow] = []
        obs: list[OisObsRow] = []
        swps: list[SwaptionRow] = []
        slegs: list[SwaptionLegRow] = []
        for sp in specs:
            if isinstance(sp, CashflowRow):
                cfs.append(sp)
            elif isinstance(sp, SwaptionRow):
                swps.append(sp)
            elif isinstance(sp, SwapSpec):
                cfs.extend(expand_swap_to_cashflows(sp, calendars=calendars, valuation_date=valuation_date))
            elif isinstance(sp, OisSwapSpec):
                c, o = expand_ois_swap_to_cashflows(sp, calendars=calendars, valuation_date=valuation_date)
                cfs.extend(c)
                obs.extend(o)
            elif isinstance(sp, FraSpec):
                cfs.extend(expand_fra_to_cashflows(sp, calendars=calendars, valuation_date=valuation_date))
            elif isinstance(sp, XccySwapSpec):
                c, o = expand_xccy_swap_to_cashflows(sp, calendars=calendars, valuation_date=valuation_date)
                cfs.extend(c)
                obs.extend(o)
            elif isinstance(sp, OisFutureSpec):
                c, o = expand_ois_future_to_cashflows(sp, calendars=calendars, valuation_date=valuation_date)
                cfs.extend(c)
                obs.extend(o)
            elif isinstance(sp, FloatFloatSwapSpec):
                c, o = expand_float_float_swap_to_cashflows(sp, calendars=calendars, valuation_date=valuation_date)
                cfs.extend(c)
                obs.extend(o)
            elif isinstance(sp, SwaptionSpec):
                row, legs = expand_swaption_to_rows(sp, calendars=calendars, valuation_date=valuation_date)
                swps.append(row)
                slegs.extend(legs)
            else:
                raise TypeError(f"Unsupported portfolio spec type: {type(sp).__name__}")
        return cls(tuple(cfs), tuple(obs), tuple(swps), tuple(slegs))


@dataclass(frozen=True, slots=True)
class PortfolioValuation:
    """Native- or reporting-currency valuation map returned by :class:`PurePricingEngine`."""

    cashflow_pvs: dict[tuple[Any, ...], float]
    swaption_pvs: dict[tuple[Any, ...], float]
    totals: dict[tuple[Any, ...], float]
    reporting_ccy: str | None = None

    def trade_pvs(self) -> dict[tuple[Any, ...], float]:
        """Trade PVs of both sub-portfolios in one map; a trade id used by a swap and a swaption is refused (A4)."""
        out: dict[tuple[Any, ...], float] = dict(self.cashflow_pvs)
        for k, v in self.swaption_pvs.items():
            if k in out:
                raise ValueError(f"trade id {k[2]!r} is both a cashflow trade and a swaption; book them under distinct ids")
            out[k] = v
        return out

    def total_npv(self, *, model_id: str, scenario_id: str) -> float:
        """The book's NPV for one model and scenario, summed by the database (``pricing::portfolioNpvs*``).

        Requires a reporting currency: a total across currencies is no value. The native-currency totals per
        ``(ccy, csa)`` are in :attr:`totals`.
        """
        if self.reporting_ccy is None:
            raise ValueError("total_npv needs a reporting currency: price(..., reporting_ccy=...) or read totals per (ccy, csa)")
        return self.totals[(model_id, scenario_id, self.reporting_ccy)]


class PurePricingEngine:
    """Thin Pure-only valuation engine dispatching over ``ll.Frames``."""

    def __init__(self, pricing_dir: Path | None = None) -> None:
        self.pricing_dir = pricing_dir

    def discount_factors(self, market: MarketData, targets: Sequence[DfTarget]) -> dict[tuple[str, str, str, date], float]:
        return run_pure_discount_factors(market, targets, pricing_dir=self.pricing_dir)

    def price(
        self,
        book: PortfolioBook,
        market: MarketData,
        *,
        reporting_ccy: str | None = None,
        totals: bool = True,
    ) -> PortfolioValuation:
        """Price linear cashflows and European swaptions in native or ``reporting_ccy``; ``totals=False`` skips
        the book-total query when only trade PVs are wanted."""
        rep = normalize_ccy(reporting_ccy) if reporting_ccy is not None else None
        cf_pvs: dict[tuple[Any, ...], float] = {}
        swp_pvs: dict[tuple[Any, ...], float] = {}
        if book.cashflows:
            if rep is not None:
                cf_pvs = dict(
                    run_pure_trade_pvs_in_ccy(
                        book.cashflows, market, rep, ois_obs=book.ois_obs, pricing_dir=self.pricing_dir
                    )
                )
            else:
                cf_pvs = dict(
                    run_pure_cashflow_pvs(book.cashflows, market, ois_obs=book.ois_obs, pricing_dir=self.pricing_dir)
                )
        if book.swaptions:
            if rep is not None:
                swp_pvs = dict(
                    run_pure_swaption_pvs_in_ccy(
                        book.swaptions, book.swaption_legs, market, rep, pricing_dir=self.pricing_dir
                    )
                )
            else:
                swp_pvs = dict(
                    run_pure_swaption_pvs(book.swaptions, book.swaption_legs, market, pricing_dir=self.pricing_dir)
                )
        book_totals: dict[tuple[Any, ...], float] = {}
        if totals and (book.cashflows or book.swaptions):
            book_totals = run_pure_portfolio_npvs(
                book.cashflows, book.ois_obs, book.swaptions, book.swaption_legs, market,
                reporting_ccy=rep, pricing_dir=self.pricing_dir,
            )
        return PortfolioValuation(cashflow_pvs=cf_pvs, swaption_pvs=swp_pvs, totals=book_totals, reporting_ccy=rep)


class MarketSession:
    """Immutable session wrapping a :class:`MarketData` snapshot and :class:`PurePricingEngine`."""

    def __init__(
        self,
        market_data: MarketData,
        *,
        engine: PurePricingEngine | None = None,
    ) -> None:
        self.market_data = market_data
        self.engine = engine or PurePricingEngine()

    def with_market(self, market_data: MarketData) -> MarketSession:
        """Return a derived :class:`MarketSession` holding updated :class:`MarketData`."""
        return MarketSession(market_data, engine=self.engine)

    def shift(self, shifter: ParamShifter, shifts: Mapping[str, float], *, scenario_id: str = "BASE") -> MarketSession:
        """A derived session with named parameters shifted: ``shifter`` is any parameter map over this market
        (curve zero rates, grid vols, SABR parameters, FX rates today), so the session knows no market table."""
        require_map_of(shifter, self.market_data, scenario_id)
        return self.with_market(shifter.shift_patch(scenario_id=scenario_id, shifts=shifts).apply_to(self.market_data))

    def price(self, book: PortfolioBook, *, reporting_ccy: str | None = None) -> PortfolioValuation:
        return self.engine.price(book, self.market_data, reporting_ccy=reporting_ccy)
