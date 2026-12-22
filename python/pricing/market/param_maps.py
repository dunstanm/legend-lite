"""Parameter maps: which market rows a set of named parameters is written in (see :mod:`pricing.market.params`).

- to SHIFT what a market already holds (risk): :class:`CurveZeroRateMap`, and :class:`RowFieldMap` with its three
  uses (:func:`vol_point_map`, :func:`sabr_param_map`, :func:`fx_today_map`);
- to SET a market object from parameters (calibration): uniform, sectioned, free-jump and spread-overlay curves
  and vol-clock events, which compose with :class:`~pricing.market.calibration.CompositeParamMap`.
"""

from __future__ import annotations

import dataclasses
import datetime as dt
from collections.abc import Callable, Mapping, Sequence
from typing import Any

from pricing.dates.vol_clock import DEFAULT_EXPIRY_CUT, EventWeight, VolTimeClock, to_utc_datetime
from pricing.market.curves import (
    BaseCurveLayer,
    RateJump,
    SectionedCurveLayer,
    SpreadOverlayLayer,
    StepJumpLayer,
)
from pricing.market.data import CurveKnot, MarketData
from pricing.market.names import market_name, model_name, pillar_labels, tenor_label
from pricing.market.params import MarketPatch
from pricing.market.symbols import BUMP_LAYER_ID, DEFAULT_MODEL_ID, NUMERAIRE_CCY, require_finite
from pricing.maths.solvers import LinearConstraint, QuadraticPenalty


class CurveZeroRateMap:
    """The knot zero rates of curves already in a market: ``MM~IR~<CURVE>~ZERO~<knot tenor>``.

    A knot is named by its tenor from the scenario's valuation date (``MM~IR~USD-OIS~ZERO~5Y``), so the name means the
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
        return model_name("IR", knot.curve_id, "ZERO", tenor_label(self._valuation_date, knot.knot_date))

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
    """Single-layer zero-rate curve parameterization (with optional frozen ``MPC_JUMPS``)."""

    def __init__(
        self,
        curve_id: str,
        valuation_date: dt.date,
        pillar_dates: Sequence[dt.date],
        *,
        interp_method: str = "LOG_LINEAR_DF",
        initial_rates: Sequence[float] | None = None,
        frozen_jumps: Sequence[RateJump] = (),
        layer_id: str = "BASE",
        jump_layer_id: str = "MPC_JUMPS",
        param_ids: Sequence[str] | None = None,
        constraints: Sequence[LinearConstraint] = (),
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> None:
        self.curve_id = curve_id
        self.valuation_date = valuation_date
        self.pillar_dates = _validate_increasing_dates(pillar_dates, valuation_date, curve_id)
        self.interp_method = interp_method.strip().upper()
        self.frozen_jumps = tuple(frozen_jumps)
        self.layer_id = layer_id
        self.jump_layer_id = jump_layer_id
        n = len(self.pillar_dates)
        self._initial_guess = (
            (0.04,) * n
            if initial_rates is None
            else tuple(require_finite(f"initial_rates[{i}]", r) for i, r in enumerate(initial_rates))
        )
        if len(self._initial_guess) != n:
            raise ValueError(f"len(initial_rates) ({len(self._initial_guess)}) != len(pillar_dates) ({n})")
        self._param_ids = (
            tuple(model_name("IR", curve_id, "ZERO", lab) for lab in pillar_labels(curve_id, self.valuation_date, self.pillar_dates))
            if param_ids is None
            else tuple(param_ids)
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
        knots = BaseCurveLayer(
            pillar_dates=self.pillar_dates,
            zero_rates=tuple(float(p) for p in params),
            interp_method=self.interp_method,
            layer_id=self.layer_id,
        ).to_knots(model_id=model_id, scenario_id=scenario_id, curve_id=self.curve_id, valuation_date=self.valuation_date)
        if self.frozen_jumps:
            knots = knots + StepJumpLayer(self.frozen_jumps, layer_id=self.jump_layer_id).to_knots(
                model_id=model_id, scenario_id=scenario_id, curve_id=self.curve_id, valuation_date=self.valuation_date
            )
        return MarketPatch(curve_knots=knots)


class SectionedCurveParamMap:
    """Sectioned curve parameterization: one method up to the cutoff, another after it."""

    def __init__(
        self,
        curve_id: str,
        valuation_date: dt.date,
        pillar_dates: Sequence[dt.date],
        cutoff_date: dt.date,
        *,
        front_method: str = "LOG_LINEAR_DF",
        back_method: str = "QUAD_LOCAL",
        initial_rates: Sequence[float] | None = None,
        frozen_jumps: Sequence[RateJump] = (),
        layer_id: str = "BASE_SECTIONED",
        jump_layer_id: str = "MPC_JUMPS",
        param_ids: Sequence[str] | None = None,
        constraints: Sequence[LinearConstraint] = (),
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> None:
        self.curve_id = curve_id
        self.valuation_date = valuation_date
        self.pillar_dates = _validate_increasing_dates(pillar_dates, valuation_date, curve_id)
        self.cutoff_date = cutoff_date
        self.front_method = front_method.strip().upper()
        self.back_method = back_method.strip().upper()
        self.frozen_jumps = tuple(frozen_jumps)
        self.layer_id = layer_id
        self.jump_layer_id = jump_layer_id
        n = len(self.pillar_dates)
        self._initial_guess = (
            (0.04,) * n
            if initial_rates is None
            else tuple(require_finite(f"initial_rates[{i}]", r) for i, r in enumerate(initial_rates))
        )
        if len(self._initial_guess) != n:
            raise ValueError(f"len(initial_rates) != len(pillar_dates)")
        self._param_ids = (
            tuple(model_name("IR", curve_id, "ZERO", lab) for lab in pillar_labels(curve_id, self.valuation_date, self.pillar_dates))
            if param_ids is None
            else tuple(param_ids)
        )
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
        knots = SectionedCurveLayer(
            pillar_dates=self.pillar_dates,
            zero_rates=tuple(float(p) for p in params),
            cutoff_date=self.cutoff_date,
            front_method=self.front_method,
            back_method=self.back_method,
            layer_id=self.layer_id,
        ).to_knots(model_id=model_id, scenario_id=scenario_id, curve_id=self.curve_id, valuation_date=self.valuation_date)
        if self.frozen_jumps:
            knots = knots + StepJumpLayer(self.frozen_jumps, layer_id=self.jump_layer_id).to_knots(
                model_id=model_id, scenario_id=scenario_id, curve_id=self.curve_id, valuation_date=self.valuation_date
            )
        return MarketPatch(curve_knots=knots)


class FreeJumpCurveParamMap:
    """Joint curve parameterization over base rates and free central-bank meeting jump spreads."""

    def __init__(
        self,
        curve_id: str,
        valuation_date: dt.date,
        pillar_dates: Sequence[dt.date],
        jump_dates: Sequence[dt.date],
        *,
        jump_names: Sequence[str] | None = None,
        interp_method: str = "QUAD_LOCAL",
        initial_rates: Sequence[float] | None = None,
        initial_jumps: Sequence[float] | None = None,
        base_layer_id: str = "BASE",
        jump_layer_id: str = "MPC_JUMPS",
        param_ids: Sequence[str] | None = None,
        constraints: Sequence[LinearConstraint] = (),
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> None:
        self.curve_id = curve_id
        self.valuation_date = valuation_date
        self.pillar_dates = _validate_increasing_dates(pillar_dates, valuation_date, curve_id)
        if not jump_dates:
            raise ValueError("FreeJumpCurveParamMap requires at least one jump_date")
        for idx, jd in enumerate(jump_dates):
            if jd <= valuation_date:
                raise ValueError(f"jump_dates[{idx}] ({jd}) must be > valuation_date ({valuation_date})")
        self.jump_dates = tuple(jump_dates)
        self.jump_names = (
            tuple(f"JUMP_{jd.isoformat()}" for jd in self.jump_dates)
            if jump_names is None
            else tuple(jump_names)
        )
        if len(self.jump_names) != len(self.jump_dates):
            raise ValueError("len(jump_names) != len(jump_dates)")
        self.interp_method = interp_method.strip().upper()
        self.base_layer_id = base_layer_id
        self.jump_layer_id = jump_layer_id
        nr = len(self.pillar_dates)
        nj = len(self.jump_dates)
        r0 = (0.04,) * nr if initial_rates is None else tuple(float(v) for v in initial_rates)
        j0 = (0.0,) * nj if initial_jumps is None else tuple(float(v) for v in initial_jumps)
        if len(r0) != nr or len(j0) != nj:
            raise ValueError("Initial rates/jumps length mismatch")
        self._n_rates = nr
        self._initial_guess = r0 + j0
        if param_ids is None:
            self._param_ids = tuple(model_name("IR", curve_id, "ZERO", lab) for lab in pillar_labels(curve_id, self.valuation_date, self.pillar_dates)) + tuple(
                model_name("IR", curve_id, "JUMP", nm) for nm in self.jump_names
            )
        else:
            if len(param_ids) != nr + nj:
                raise ValueError("len(param_ids) mismatch")
            self._param_ids = tuple(param_ids)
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
        rates = tuple(float(p) for p in params[: self._n_rates])
        jumps = tuple(
            RateJump(nm, jd, float(sp))
            for nm, jd, sp in zip(self.jump_names, self.jump_dates, params[self._n_rates :])
        )
        base_knots = BaseCurveLayer(
            pillar_dates=self.pillar_dates,
            zero_rates=rates,
            interp_method=self.interp_method,
            layer_id=self.base_layer_id,
        ).to_knots(model_id=model_id, scenario_id=scenario_id, curve_id=self.curve_id, valuation_date=self.valuation_date)
        jump_knots = StepJumpLayer(jumps, layer_id=self.jump_layer_id).to_knots(
            model_id=model_id, scenario_id=scenario_id, curve_id=self.curve_id, valuation_date=self.valuation_date
        )
        return MarketPatch(curve_knots=base_knots + jump_knots)


class SpreadOverlayCurveParamMap:
    """Calibrates an additive ``SpreadOverlayLayer`` on top of frozen copied ``base_knots``."""

    def __init__(
        self,
        curve_id: str,
        valuation_date: dt.date,
        pillar_dates: Sequence[dt.date],
        base_knots: Sequence[CurveKnot],
        *,
        interp_method: str = "LOG_LINEAR_DF",
        initial_spreads: Sequence[float] | None = None,
        layer_id: str = "SPREAD_OVERLAY",
        param_ids: Sequence[str] | None = None,
        constraints: Sequence[LinearConstraint] = (),
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> None:
        if not base_knots:
            raise ValueError("SpreadOverlayCurveParamMap requires non-empty base_knots")
        self.curve_id = curve_id
        self.valuation_date = valuation_date
        self.pillar_dates = _validate_increasing_dates(pillar_dates, valuation_date, curve_id)
        self.base_knots = tuple(base_knots)
        self.interp_method = interp_method.strip().upper()
        self.layer_id = layer_id
        n = len(self.pillar_dates)
        self._initial_guess = (0.0,) * n if initial_spreads is None else tuple(float(v) for v in initial_spreads)
        if len(self._initial_guess) != n:
            raise ValueError("len(initial_spreads) != len(pillar_dates)")
        self._param_ids = (
            tuple(model_name("IR", curve_id, "SPREAD", lab) for lab in pillar_labels(curve_id, self.valuation_date, self.pillar_dates))
            if param_ids is None
            else tuple(param_ids)
        )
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
        frozen = tuple(
            CurveKnot(
                curve_id=self.curve_id,
                knot_idx=k.knot_idx,
                knot_date=k.knot_date,
                zero_rate=k.zero_rate,
                interp_method=k.interp_method,
                scenario_id=scenario_id,
                model_id=model_id,
                layer_id=k.layer_id if k.layer_id != self.layer_id else f"{k.layer_id}_BASE",
            )
            for k in self.base_knots
        )
        spread_knots = SpreadOverlayLayer(
            pillar_dates=self.pillar_dates,
            spread_zero_rates=tuple(float(p) for p in params),
            interp_method=self.interp_method,
            layer_id=self.layer_id,
        ).to_knots(model_id=model_id, scenario_id=scenario_id, curve_id=self.curve_id, valuation_date=self.valuation_date)
        return MarketPatch(curve_knots=frozen + spread_knots)


class VolClockEventParamMap:
    """Calibrates non-negative macro event variance jumps ``weight_days >= 0`` onto ``MM_VOL_CLOCK_KNOT``."""

    def __init__(
        self,
        vol_surface_id: str,
        base_clock: VolTimeClock,
        event_timestamps: Sequence[dt.datetime],
        *,
        horizon_ts: dt.datetime,
        event_codes: Sequence[str] | None = None,
        cut: dt.time | str = DEFAULT_EXPIRY_CUT,
        initial_weight_days: Sequence[float] | None = None,
        lower_bounds: Sequence[float] | float = 0.0,
        upper_bounds: Sequence[float | None] | float | None = None,
        param_ids: Sequence[str] | None = None,
        constraints: Sequence[LinearConstraint] = (),
        penalties: Sequence[QuadraticPenalty] = (),
    ) -> None:
        if not vol_surface_id.strip():
            raise ValueError("vol_surface_id must not be empty")
        if not event_timestamps:
            raise ValueError("VolClockEventParamMap requires at least one event timestamp")
        self.vol_surface_id = vol_surface_id
        self.base_clock = base_clock
        self.event_timestamps = tuple(to_utc_datetime(ts) for ts in event_timestamps)
        for idx, ets in enumerate(self.event_timestamps):
            if ets <= base_clock.valuation_ts:
                raise ValueError(f"event_timestamps[{idx}] ({ets}) must be > valuation_ts ({base_clock.valuation_ts})")
        self.horizon_ts = to_utc_datetime(horizon_ts)
        self.event_codes = (
            tuple(f"EV_{i}" for i in range(len(self.event_timestamps)))
            if event_codes is None
            else tuple(event_codes)
        )
        if len(self.event_codes) != len(self.event_timestamps):
            raise ValueError("len(event_codes) != len(event_timestamps)")
        self.cut = cut
        n = len(self.event_timestamps)
        self._initial_guess = (0.5,) * n if initial_weight_days is None else tuple(float(v) for v in initial_weight_days)
        if len(self._initial_guess) != n:
            raise ValueError("len(initial_weight_days) != len(event_timestamps)")
        lo = (float(lower_bounds),) * n if isinstance(lower_bounds, (int, float)) else tuple(float(v) for v in lower_bounds)
        if upper_bounds is None:
            hi: tuple[float | None, ...] | None = None
        elif isinstance(upper_bounds, (int, float)):
            hi = (float(upper_bounds),) * n
        else:
            hi = tuple(upper_bounds)
        box = LinearConstraint.box_bounds(n, lower=lo, upper=hi, name_prefix="vol_clock_ev")
        self._constraints = (box,) + tuple(constraints)
        self._penalties = tuple(penalties)
        self._param_ids = (
            tuple(model_name("IR_VOL", vol_surface_id, "EVENT", code) for code in self.event_codes)
            if param_ids is None
            else tuple(param_ids)
        )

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
        events = tuple(
            # the lower bound keeps a weight non-negative; a solver iterate may sit a rounding error below it
            EventWeight(ets, code, 0.0 if -1e-9 < float(w) < 0.0 else float(w), vol_surface_id=self.vol_surface_id)
            for ets, code, w in zip(self.event_timestamps, self.event_codes, params)
        )
        clk = VolTimeClock(
            self.base_clock.valuation_ts,
            valuation_cut=self.base_clock.valuation_cut,
            weekend_weight=self.base_clock.weekend_weight,
            holiday_weight=self.base_clock.holiday_weight,
            calendar=self.base_clock.calendar,
            events=events,
            normalize_week=self.base_clock.normalize_week,
        )
        knots = tuple(
            clk.to_clock_knots(
                model_id=model_id,
                scenario_id=scenario_id,
                vol_surface_id=self.vol_surface_id,
                horizon_ts=self.horizon_ts,
                cut=self.cut,
            )
        )
        return MarketPatch(vol_clock_knots=knots)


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
    """Names of a grid's points, ``MM~IR_VOL~<SURFACE>~<MEASURE>~<expiry tenor>~<underlying tenor>``. The expiry is named by
    its tenor from the scenario's valuation date; two expiries of one surface that read as one tenor are refused."""
    start = next((s.valuation_date for s in market.scenarios if s.scenario_id == scenario_id), None)
    if start is None:
        raise KeyError(f"scenario {scenario_id!r} not found in MarketData.scenarios")
    seen: dict[str, Any] = {}

    def name_of(row: Any) -> str:
        name = model_name("IR_VOL", row.vol_surface_id, measure, tenor_label(start, row.expiry_ts.date()), f"{row.tenor_months}M")
        if seen.setdefault(name, row.expiry_ts) != row.expiry_ts:
            raise ValueError(
                f"{name}: expiries {seen[name]} and {row.expiry_ts} both read as one tenor from {start}; "
                "a name holds one point, so shift these through a map with their own names"
            )
        return name

    return name_of


def vol_point_map(market: MarketData, *, scenario_id: str = "BASE", vol_surface_ids: Sequence[str] | None = None) -> RowFieldMap:
    """The grid vols of the market's surfaces: ``MM~IR_VOL~<SURFACE>~VOL~<expiry tenor>~<tenor>``; a vol stays non-negative."""
    wanted = None if vol_surface_ids is None else set(vol_surface_ids)
    return RowFieldMap(
        market, table="vol_points", field="vol", scenario_id=scenario_id, lower=0.0,
        name_of=_grid_namer(market, scenario_id, "VOL"),
        where=None if wanted is None else (lambda r: r.vol_surface_id in wanted),
    )


def sabr_param_map(market: MarketData, measure: str = "ALPHA", *, scenario_id: str = "BASE") -> RowFieldMap:
    """One SABR parameter over the market's SABR grids: ``MM~IR_VOL~<SURFACE>~<ALPHA|RHO|NU>~<expiry tenor>~<tenor>``."""
    bounds = {"ALPHA": (1e-12, None), "RHO": (-0.9999, 0.9999), "NU": (0.0, None)}
    key = measure.strip().upper()
    if key not in bounds:
        raise ValueError(f"SABR measure must be one of {sorted(bounds)}, got {measure!r}")
    return RowFieldMap(
        market, table="sabr_points", field=key.lower(), scenario_id=scenario_id, lower=bounds[key][0], upper=bounds[key][1],
        name_of=_grid_namer(market, scenario_id, key),
    )


def fx_today_map(market: MarketData, *, scenario_id: str = "BASE", model_id: str = DEFAULT_MODEL_ID) -> RowFieldMap:
    """Each currency's value today in one model, shifted relatively: ``MM~FX~<CCY>USD~TODAY``.

    The name carries the pair, UNDER then OVER, so it says which way up the rate is held: ``MM~FX~JPYUSD~TODAY`` is
    USD/JPY, the amount of USD for one yen.

    These are the points FX risk is taken to. A relative shift of one is a move of the whole value, so the
    sensitivity to it is the position's worth in that currency today: the equivalent cash held.
    """
    return RowFieldMap(
        market, table="fx_todays", field="today_value", scenario_id=scenario_id, relative=True, lower=1e-300,
        name_of=lambda r: model_name("FX", f"{r.ccy}{NUMERAIRE_CCY}", "TODAY"),
        where=lambda r: r.model_id == model_id,
    )
