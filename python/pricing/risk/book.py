"""Sensitivities of a book to any named parameters of the market.

The generic engine (:mod:`pricing.risk.sensitivities`) with the book's trade PVs as the values: every move of
the market is a scenario and the whole risk is one pricing of the book over all of them. What is moved is the
caller's parameter map (curve zero rates, grid vols, SABR parameters, FX spots, or any later kind), so this
module knows no market table.
"""

from __future__ import annotations

from collections.abc import Sequence
from pathlib import Path
from typing import Any

from pricing.engines.session import PortfolioBook, PurePricingEngine
from pricing.market.data import MarketData
from pricing.market.params import ParamShifter, ScenarioValues, restrict_to_models
from pricing.risk.sensitivities import Direction, Sensitivities, parallel_direction, run_sensitivities, unit_directions


def book_values(
    book: PortfolioBook, *, reporting_ccy: str | None = None, pricing_dir: Path | None = None
) -> ScenarioValues:
    """The book's trade PVs for every scenario asked, keyed ``(model, trade, ccy, csa)``."""
    engine = PurePricingEngine(pricing_dir=pricing_dir)

    def values(market: MarketData, scenario_ids: Sequence[str]) -> dict[str, dict[Any, float]]:
        out: dict[str, dict[Any, float]] = {sid: {} for sid in scenario_ids}
        for key, pv in engine.price(book, market, reporting_ccy=reporting_ccy, totals=False).trade_pvs().items():
            out[key[1]][(key[0], *key[2:])] = pv
        return out

    return values


def run_book_sensitivities(
    book: PortfolioBook,
    market: MarketData,
    shifter: ParamShifter,
    *,
    directions: Sequence[Direction] | None = None,
    bump: float = 1e-4,
    cross_pairs: Sequence[tuple[str, str]] = (),
    scenario_id: str = "BASE",
    reporting_ccy: str | None = None,
    model_ids: Sequence[str] | None = None,
    pricing_dir: Path | None = None,
) -> Sensitivities:
    """Delta and gamma of every trade of ``book`` along each direction over ``shifter``'s parameters.

    Without ``directions`` the risk is to all the parameters together (``PARALLEL``) and to each one. Results are
    per unit of parameter (per unit of relative move where the map is relative).
    """
    if directions is None:
        directions = [parallel_direction(shifter), *unit_directions(shifter)]
    priced = restrict_to_models(market, model_ids) if model_ids is not None else market
    return run_sensitivities(
        shifter,
        priced,
        book_values(book, reporting_ccy=reporting_ccy, pricing_dir=pricing_dir),
        directions=directions,
        scenario_id=scenario_id,
        bump=bump,
        cross_pairs=cross_pairs,
    )
