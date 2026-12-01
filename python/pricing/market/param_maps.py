"""Parameter maps: which market rows a set of named parameters is written in (see :mod:`pricing.market.params`)."""

from __future__ import annotations

import dataclasses
import datetime as dt
from collections.abc import Mapping, Sequence

from pricing.market.data import CurveKnot, MarketData
from pricing.market.names import param_name, pillar_labels, tenor_label
from pricing.market.params import MarketPatch
from pricing.market.symbols import BUMP_LAYER_ID, require_finite
from pricing.maths.solvers import LinearConstraint, QuadraticPenalty


class CurveZeroRateMap:
    """The knot zero rates of curves already in a market: ``MP_<CURVE>_ZERO.<knot tenor>``.

    A knot is named by its tenor from the scenario's valuation date (``MP_USD_OIS_ZERO.5Y``), so the name means the
    same on every valuation date; two knots of a curve that read as one tenor are refused.
    One name covers that knot of that curve in every model of the market, so models are shifted together and
    compared over the same move. An unknown curve is refused.

    The parameters are the knots of the curve's ``BASE`` layer: a jump or spread layer is not a zero-rate pillar
    and is left as it is. A shift moves the knot's zero rate and nothing else. The database writes the curve from
    its knots, so the shifted curve is the curve rebuilt on the moved knot: under ``QUAD_LOCAL`` the two segments
    around the knot and the one after them move, and nothing to the left of the knot before it.
    """

    def __init__(self, market: MarketData, *, scenario_id: str = "BASE", curve_ids: Sequence[str] | None = None) -> None:
        if not any(s.scenario_id == scenario_id for s in market.scenarios):
            raise KeyError(f"Base scenario {scenario_id!r} not found in MarketData.scenarios")
        self._valuation_date = next(sc.valuation_date for sc in market.scenarios if sc.scenario_id == scenario_id)
        self._scenario_id = scenario_id
        knots = [k for k in market.curve_knots if k.scenario_id == scenario_id and k.layer_id == BUMP_LAYER_ID]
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
        groups: dict[tuple[str, str], list[CurveKnot]] = {}
        for k in self._knots:
            groups.setdefault((k.model_id, k.curve_id), []).append(k)
        out: list[CurveKnot] = []
        for knots in groups.values():
            ordered = sorted(knots, key=lambda k: k.knot_idx)
            for pos, k in enumerate(ordered):
                b_i = shifts.get(self._name(k), 0.0)
                out.append(dataclasses.replace(k, scenario_id=scenario_id, zero_rate=k.zero_rate + b_i))
        return MarketPatch(curve_knots=tuple(out))


def _validate_increasing_dates(dates: Sequence[dt.date], valuation_date: dt.date, curve_id: str) -> tuple[dt.date, ...]:
    if not dates:
        raise ValueError(f"Curve {curve_id!r} requires at least one pillar date")
    out = tuple(dates)
    for idx, d in enumerate(out):
        if d <= valuation_date:
            raise ValueError(
                f"Curve {curve_id!r} pillar_dates[{idx}] ({d}) must be > valuation_date ({valuation_date})"
            )
        if idx > 0 and d <= out[idx - 1]:
            raise ValueError(f"Curve {curve_id!r} pillar_dates must be strictly increasing, got {out}")
    return out


class UniformCurveParamMap:
    """One curve, one interpolation method: the parameters are the zero rates at its pillar dates."""

    def __init__(
        self,
        curve_id: str,
        valuation_date: dt.date,
        pillar_dates: Sequence[dt.date],
        *,
        interp_method: str = "LOG_LINEAR_DF",
        initial_rates: Sequence[float] | None = None,
        param_ids: Sequence[str] | None = None,
        constraints: Sequence[LinearConstraint] = (),
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> None:
        self.curve_id = curve_id
        self.valuation_date = valuation_date
        self.pillar_dates = _validate_increasing_dates(pillar_dates, valuation_date, curve_id)
        self.interp_method = interp_method.strip().upper()
        n = len(self.pillar_dates)
        self._initial_guess = (
            (0.04,) * n
            if initial_rates is None
            else tuple(require_finite(f"initial_rates[{i}]", r) for i, r in enumerate(initial_rates))
        )
        if len(self._initial_guess) != n:
            raise ValueError(f"len(initial_rates) ({len(self._initial_guess)}) != len(pillar_dates) ({n})")
        self._param_ids = (
            tuple(param_name(curve_id, "ZERO", lab) for lab in pillar_labels(curve_id, self.valuation_date, self.pillar_dates)) if param_ids is None else tuple(param_ids)
        )
        if len(self._param_ids) != n:
            raise ValueError(f"len(param_ids) ({len(self._param_ids)}) != len(pillar_dates) ({n})")
        self._constraints = tuple(constraints)
        self._penalties = tuple(penalties)

    @property
    def param_ids(self) -> tuple[str, ...]:
        return self._param_ids

    @property
    def initial_guess(self) -> tuple[float, ...]:
        return self._initial_guess

    def default_constraints(self) -> tuple[LinearConstraint, ...]:
        return self._constraints

    def default_penalties(self) -> tuple[QuadraticPenalty, ...]:
        return self._penalties

    def build_patch(self, *, model_id: str, scenario_id: str, params: Sequence[float]) -> MarketPatch:
        if len(params) != len(self._param_ids):
            raise ValueError(f"Expected {len(self._param_ids)} params, got {len(params)}")
        return MarketPatch(
            curve_knots=tuple(
                CurveKnot(self.curve_id, i, d, float(r), self.interp_method, scenario_id, model_id)
                for i, (d, r) in enumerate(zip(self.pillar_dates, params))
            )
        )
