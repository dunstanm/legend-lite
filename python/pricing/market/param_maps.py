"""Parameter maps: which market rows a set of named parameters is written in (see :mod:`pricing.market.params`)."""

from __future__ import annotations

import datetime as dt
from collections.abc import Mapping, Sequence

from pricing.market.data import CurveKnot, MarketData
from pricing.market.names import param_name, pillar_labels, tenor_label
from pricing.market.params import MarketPatch


class CurveZeroRateMap:
    """The knot zero rates of curves already in a market: ``MP_<CURVE>_ZERO.<knot tenor>``.

    A knot is named by its tenor from the scenario's valuation date (``MP_USD_OIS_ZERO.5Y``), so the name means the
    same on every valuation date; two knots of a curve that read as one tenor are refused.
    One name covers that knot of that curve in every model of the market, so models are shifted together and
    compared over the same move. An unknown curve is refused.
    """

    def __init__(self, market: MarketData, *, scenario_id: str = "BASE", curve_ids: Sequence[str] | None = None) -> None:
        if not any(s.scenario_id == scenario_id for s in market.scenarios):
            raise KeyError(f"Base scenario {scenario_id!r} not found in MarketData.scenarios")
        self._valuation_date = next(sc.valuation_date for sc in market.scenarios if sc.scenario_id == scenario_id)
        self._scenario_id = scenario_id
        knots = [k for k in market.curve_knots if k.scenario_id == scenario_id]
        if not knots:
            raise ValueError(f"No CurveKnot rows found for scenario={scenario_id!r}")
        if curve_ids is not None:
            if len(curve_ids) == 0:
                raise ValueError("curve_ids must be non-empty when specified")
            missing = sorted(set(curve_ids) - {k.curve_id for k in knots})
            if missing:
                raise KeyError(f"curve_ids not in the market's scenario {scenario_id!r}: {missing}")
            knots = [k for k in knots if k.curve_id in set(curve_ids)]
        self._knots: tuple[CurveKnot, ...] = tuple(knots)
        pillars: dict[str, tuple[str, dt.date]] = {}
        for k in self._knots:
            name = self._name(k)
            if pillars.setdefault(name, (k.curve_id, k.knot_date))[1] != k.knot_date:
                raise ValueError(
                    f"{name}: knots {pillars[name][1]} and {k.knot_date} both read as one tenor from "
                    f"{self._valuation_date}; a name holds one knot, so shift these through a map with their own names"
                )
        self._param_ids = tuple(sorted(pillars, key=pillars.__getitem__))  # by curve, then by knot date

    def _name(self, knot: CurveKnot) -> str:
        return param_name(knot.curve_id, "ZERO", tenor_label(self._valuation_date, knot.knot_date))

    @property
    def scenario_id(self) -> str:
        return self._scenario_id

    @property
    def param_ids(self) -> tuple[str, ...]:
        return self._param_ids

    def shift_patch(self, *, scenario_id: str, shifts: Mapping[str, float]) -> MarketPatch:
        return MarketPatch(
            curve_knots=tuple(
                CurveKnot(
                    k.curve_id,
                    k.knot_idx,
                    k.knot_date,
                    k.zero_rate + shifts.get(self._name(k), 0.0),
                    k.interp_method,
                    scenario_id,
                    k.model_id,
                )
                for k in self._knots
            )
        )
