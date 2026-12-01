"""Parameter maps: which market rows a set of named parameters is written in (see :mod:`pricing.market.params`)."""

from __future__ import annotations

import dataclasses
import datetime as dt
from collections.abc import Callable, Mapping, Sequence
from typing import Any

from pricing.market.data import CurveKnot, MarketData
from pricing.market.names import market_name, param_name, pillar_labels, tenor_label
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


class RowFieldMap:
    """One numeric field of rows already in a market, one named parameter per row.

    The general risk map: a kind of parameter that is a number on a row needs only the table, the field and a name
    for each row. ``where`` chooses which rows are parameters (the others are written back unchanged, so a row group
    is always whole). With ``relative`` a shift ``s`` multiplies the value by ``1 + s``. A shift that takes a value
    out of ``[lower, upper]`` is refused by name: it is never clamped, which would report a shortened move as a
    full one.
    """

    def __init__(
        self,
        market: MarketData,
        *,
        table: str,
        field: str,
        name_of: Callable[[Any], str],
        scenario_id: str = "BASE",
        where: Callable[[Any], bool] | None = None,
        relative: bool = False,
        lower: float | None = None,
        upper: float | None = None,
    ) -> None:
        self.table, self.field, self.relative, self.lower, self.upper = table, field, relative, lower, upper
        self._scenario_id = scenario_id
        self._rows = tuple(r for r in getattr(market, table) if r.scenario_id == scenario_id)
        self._names = {id(r): name_of(r) for r in self._rows if where is None or where(r)}
        if not self._names:
            raise ValueError(f"no {table} rows to shift in scenario {scenario_id!r}")
        self._param_ids = tuple(sorted(set(self._names.values())))

    @property
    def scenario_id(self) -> str:
        return self._scenario_id

    @property
    def param_ids(self) -> tuple[str, ...]:
        return self._param_ids

    def shift_patch(self, *, scenario_id: str, shifts: Mapping[str, float]) -> MarketPatch:
        out = []
        for r in self._rows:
            name = self._names.get(id(r))
            shift = shifts.get(name, 0.0) if name is not None else 0.0
            old = getattr(r, self.field)
            new = old * (1.0 + shift) if self.relative else old + shift
            if shift != 0.0 and (
                (self.lower is not None and new < self.lower) or (self.upper is not None and new > self.upper)
            ):
                raise ValueError(f"a shift of {shift:+g} takes {name} from {old:g} to {new:g}, outside its domain")
            out.append(dataclasses.replace(r, **{"scenario_id": scenario_id, self.field: new}))
        return MarketPatch(**{self.table: tuple(out)})


def _grid_namer(market: MarketData, scenario_id: str, measure: str) -> Callable[[Any], str]:
    """Names of a grid's points, ``MP_<SURFACE>_<MEASURE>.<expiry tenor>.<underlying tenor>``. The expiry is named by
    its tenor from the scenario's valuation date; two expiries of one surface that read as one tenor are refused."""
    start = next((s.valuation_date for s in market.scenarios if s.scenario_id == scenario_id), None)
    if start is None:
        raise KeyError(f"scenario {scenario_id!r} not found in MarketData.scenarios")
    seen: dict[str, Any] = {}

    def name_of(row: Any) -> str:
        name = param_name(row.vol_surface_id, measure, tenor_label(start, row.expiry_ts.date()), f"{row.tenor_months}M")
        if seen.setdefault(name, row.expiry_ts) != row.expiry_ts:
            raise ValueError(
                f"{name}: expiries {seen[name]} and {row.expiry_ts} both read as one tenor from {start}; "
                "a name holds one point, so shift these through a map with their own names"
            )
        return name

    return name_of


def vol_point_map(market: MarketData, *, scenario_id: str = "BASE", vol_surface_ids: Sequence[str] | None = None) -> RowFieldMap:
    """The grid vols of the market's surfaces: ``MP_<SURFACE>_VOL.<expiry tenor>.<tenor>``; a vol stays non-negative."""
    wanted = None if vol_surface_ids is None else set(vol_surface_ids)
    return RowFieldMap(
        market, table="vol_points", field="vol", scenario_id=scenario_id, lower=0.0,
        name_of=_grid_namer(market, scenario_id, "VOL"),
        where=None if wanted is None else (lambda r: r.vol_surface_id in wanted),
    )


def sabr_param_map(market: MarketData, measure: str = "ALPHA", *, scenario_id: str = "BASE") -> RowFieldMap:
    """One SABR parameter over the market's SABR grids: ``MP_<SURFACE>_<ALPHA|RHO|NU>.<expiry tenor>.<tenor>``."""
    bounds = {"ALPHA": (1e-12, None), "RHO": (-0.9999, 0.9999), "NU": (0.0, None)}
    key = measure.strip().upper()
    if key not in bounds:
        raise ValueError(f"SABR measure must be one of {sorted(bounds)}, got {measure!r}")
    return RowFieldMap(
        market, table="sabr_points", field=key.lower(), scenario_id=scenario_id, lower=bounds[key][0], upper=bounds[key][1],
        name_of=_grid_namer(market, scenario_id, key),
    )


def fx_spot_map(market: MarketData, *, scenario_id: str = "BASE") -> RowFieldMap:
    """The market's FX spots, shifted relatively: ``MD_<FROM><TO>_SPOT`` (market data, not a model parameter)."""
    return RowFieldMap(
        market, table="fx_spots", field="fx_rate", scenario_id=scenario_id, relative=True, lower=1e-300,
        name_of=lambda r: market_name(f"{r.from_ccy}{r.to_ccy}", "SPOT"),
    )
