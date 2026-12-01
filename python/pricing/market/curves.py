"""Curve layers: knot builders for single-method, sectioned, step-jump and spread layers.

These write knots only. The curve is evaluated in Pure from the knots (``pricing::evalLayerRate``,
``pricing::curveDiscountFactors``), so a moved knot is a rebuilt curve with nothing to recompute here.

The rule every layer holds to is left-only interpolation: a discount factor between two knots depends on those two
and on knots to their left, never on a knot to the right of its segment's end. With knots at 1, 2, 5, 7, 10 and 15
years, the discount factor at 7.5 years has risk to 5, 7 and 10 under ``QUAD_LOCAL`` (7 and 10 under the basic
methods) and none to 15. Smoothness comes from the left: a ``QUAD_LOCAL`` segment starts at the slope of the chord
before it. No global fit is solved and no symmetric spline is offered.
"""

from __future__ import annotations

import datetime as dt
import math
from collections.abc import Sequence
from dataclasses import dataclass
from typing import Protocol

from pricing.market.data import (
    BASIC_INTERP_METHODS,
    LAYER_INTERP_METHODS,
    CurveKnot,
)
from pricing.market.symbols import DEFAULT_MODEL_ID


# how far past the last jump a step-jump layer's closing knot stands. Past a log-linear layer's last knot the zero rate
# is flat, so the knot stands beyond any date a trade reaches (100 years)
_CLOSING_KNOT_DAYS = 36_500


@dataclass(frozen=True, slots=True)
class RateJump:
    """Discrete additive forward-rate step starting on ``effective_date`` (e.g. +25bp MPC hike or Turn-of-Year)."""

    name: str
    effective_date: dt.date
    spread: float

    def __post_init__(self) -> None:
        if not self.name.strip():
            raise ValueError("RateJump.name must not be empty")
        if not math.isfinite(self.spread):
            raise ValueError(f"RateJump.spread must be finite, got {self.spread!r}")


class CurveLayer(Protocol):
    """Protocol implemented by composable curve layers contributing additive integrated-rate knots."""

    @property
    def layer_id(self) -> str: ...

    def to_knots(
        self,
        *,
        model_id: str,
        scenario_id: str,
        curve_id: str,
        valuation_date: dt.date,
    ) -> tuple[CurveKnot, ...]: ...


def _layer_method(name: str, method: str) -> str:
    m = method.strip().upper()
    if m not in LAYER_INTERP_METHODS:
        raise ValueError(
            f"{name} must be one of {sorted(LAYER_INTERP_METHODS)}, got {method!r}: interpolation is left-only (a "
            "discount factor never depends on a knot to the right of its segment), so a symmetric spline is not offered"
        )
    return m


def _checked_tenors(pillar_dates: Sequence[dt.date], zero_rates: Sequence[float], valuation_date: dt.date) -> list[float]:
    if len(pillar_dates) == 0:
        raise ValueError("pillar_dates must be non-empty")
    if len(zero_rates) != len(pillar_dates):
        raise ValueError("pillar_dates and zero_rates length mismatch")
    tenors = [(d - valuation_date).days / 365.0 for d in pillar_dates]
    for i, (t, r) in enumerate(zip(tenors, zero_rates)):
        if not (math.isfinite(t) and math.isfinite(float(r))) or t <= 0.0:
            raise ValueError(f"Invalid knot (T={t!r}, R={r!r}) at index {i}")
        if i > 0 and t <= tenors[i - 1]:
            raise ValueError(f"Non-increasing tenors at index {i}: {tenors[i - 1]} >= {t}")
    return tenors


@dataclass(frozen=True, slots=True)
class BaseCurveLayer:
    """Single-method curve layer emitting ``CurveKnot`` rows on ``pillar_dates``.

    ``QUAD_LOCAL`` (the default): between two knots ``I(t) = -ln P`` is the quadratic that starts at the slope of
    the chord to its left and meets the next knot, so it reads three knots, the two around ``t`` and the one before.
    The first segment starts at its own zero rate; past the last knot the forward is flat at the last chord's slope.
    """

    pillar_dates: tuple[dt.date, ...]
    zero_rates: tuple[float, ...]
    interp_method: str = "QUAD_LOCAL"
    layer_id: str = "BASE"

    def to_knots(
        self,
        *,
        model_id: str,
        scenario_id: str,
        curve_id: str,
        valuation_date: dt.date,
    ) -> tuple[CurveKnot, ...]:
        m = _layer_method("interp_method", self.interp_method)
        _checked_tenors(self.pillar_dates, self.zero_rates, valuation_date)
        return tuple(
            CurveKnot(
                curve_id=curve_id,
                knot_idx=i,
                knot_date=self.pillar_dates[i],
                zero_rate=float(self.zero_rates[i]),
                interp_method=m,
                scenario_id=scenario_id,
                model_id=model_id,
                layer_id=self.layer_id,
            )
            for i in range(len(self.pillar_dates))
        )


@dataclass(frozen=True, slots=True)
class SectionedCurveLayer:
    """One layer in two sections: ``front_method`` up to ``cutoff_date``, ``back_method`` after it.

    A segment takes the method of the knot it starts at, so the layer is its knots and nothing else. With a
    ``QUAD_LOCAL`` back the first back segment starts at the slope of the front's last chord: under a
    ``LOG_LINEAR_DF`` front that is the front's forward rate, so the forward is continuous across the cutoff.
    """

    pillar_dates: tuple[dt.date, ...]
    zero_rates: tuple[float, ...]
    cutoff_date: dt.date
    front_method: str = "LOG_LINEAR_DF"
    back_method: str = "QUAD_LOCAL"
    layer_id: str = "BASE_SECTIONED"

    def to_knots(
        self,
        *,
        model_id: str,
        scenario_id: str,
        curve_id: str,
        valuation_date: dt.date,
    ) -> tuple[CurveKnot, ...]:
        fm = _layer_method("front_method", self.front_method)
        bm = _layer_method("back_method", self.back_method)
        if len(self.pillar_dates) != len(self.zero_rates) or len(self.pillar_dates) < 3:
            raise ValueError("SectionedCurveLayer requires at least 3 equal-length (pillar_dates, zero_rates) points")
        _checked_tenors(self.pillar_dates, self.zero_rates, valuation_date)
        cut_idx = next((i for i, d in enumerate(self.pillar_dates) if d >= self.cutoff_date), -1)
        if cut_idx <= 0 or cut_idx >= len(self.pillar_dates) - 1:
            raise ValueError(
                f"cutoff_date ({self.cutoff_date}) must fall strictly inside pillar_dates range "
                f"({self.pillar_dates[0]} .. {self.pillar_dates[-1]}) leaving >= 1 front and >= 1 back segment"
            )
        return tuple(
            CurveKnot(
                curve_id=curve_id,
                knot_idx=i,
                knot_date=self.pillar_dates[i],
                zero_rate=float(self.zero_rates[i]),
                interp_method=fm if i < cut_idx else bm,
                scenario_id=scenario_id,
                model_id=model_id,
                layer_id=self.layer_id,
            )
            for i in range(len(self.pillar_dates))
        )


@dataclass(frozen=True, slots=True)
class StepJumpLayer:
    """Independent additive MPC/calendar step-jump layer ``I_jump(t) = sum_j s_j * max(0, t - t_j)``.

    Written as ``LOG_LINEAR_DF`` knots: one at each jump date and one closing knot far after the last, so that the
    last segment carries the final step.

    Lives on its own ``LAYER_ID`` grid (default ``'MPC_JUMPS'``) without modifying base curve pillar dates.
    """

    jumps: tuple[RateJump, ...]
    layer_id: str = "MPC_JUMPS"

    def to_knots(
        self,
        *,
        model_id: str,
        scenario_id: str,
        curve_id: str,
        valuation_date: dt.date,
    ) -> tuple[CurveKnot, ...]:
        if not self.jumps:
            return ()
        active: dict[dt.date, float] = {}
        for jmp in self.jumps:
            if jmp.effective_date <= valuation_date:
                raise ValueError(
                    f"RateJump {jmp.name!r} effective_date ({jmp.effective_date}) must be > valuation_date ({valuation_date})"
                )
            active[jmp.effective_date] = active.get(jmp.effective_date, 0.0) + jmp.spread
        sorted_jmps = [(d, sp) for d, sp in sorted(active.items()) if sp != 0.0]
        if not sorted_jmps:
            return ()
        # (date, I(t_date)): the integrated rate is linear between jumps; the closing date gives the last segment the
        # final step's slope
        closing = sorted_jmps[-1][0] + dt.timedelta(days=_CLOSING_KNOT_DAYS)
        points: list[tuple[dt.date, float]] = []
        cum_i = 0.0
        cum_s = 0.0
        prev_t = 0.0
        for jd, sp in [*sorted_jmps, (closing, 0.0)]:
            t_j = (jd - valuation_date).days / 365.0
            cum_i += cum_s * (t_j - prev_t)
            cum_s += sp
            points.append((jd, cum_i / t_j))
            prev_t = t_j
        return tuple(
            CurveKnot(
                curve_id=curve_id,
                knot_idx=idx,
                knot_date=jd,
                zero_rate=z,
                interp_method="LOG_LINEAR_DF",
                scenario_id=scenario_id,
                model_id=model_id,
                layer_id=self.layer_id,
            )
            for idx, (jd, z) in enumerate(points)
        )


@dataclass(frozen=True, slots=True)
class SpreadOverlayLayer:
    """Additive zero-rate spread layer keyed by an independent ``layer_id``."""

    pillar_dates: tuple[dt.date, ...]
    spread_zero_rates: tuple[float, ...]
    interp_method: str = "LOG_LINEAR_DF"
    layer_id: str = "SPREAD_OVERLAY"

    def to_knots(
        self,
        *,
        model_id: str,
        scenario_id: str,
        curve_id: str,
        valuation_date: dt.date,
    ) -> tuple[CurveKnot, ...]:
        return BaseCurveLayer(
            pillar_dates=self.pillar_dates,
            zero_rates=self.spread_zero_rates,
            interp_method=self.interp_method,
            layer_id=self.layer_id,
        ).to_knots(
            model_id=model_id,
            scenario_id=scenario_id,
            curve_id=curve_id,
            valuation_date=valuation_date,
        )


@dataclass(frozen=True, slots=True)
class CompositeCurve:
    """Collection of additive ``CurveLayer`` builders composed relationally under one ``curve_id``."""

    curve_id: str
    layers: tuple[CurveLayer, ...]

    def __post_init__(self) -> None:
        if not self.curve_id.strip():
            raise ValueError("CompositeCurve.curve_id must be non-empty")
        if not self.layers:
            raise ValueError("CompositeCurve.layers must be non-empty")
        seen = [layer.layer_id.strip() for layer in self.layers]
        if any(not lid for lid in seen) or len(set(seen)) != len(seen):
            raise ValueError(f"CompositeCurve requires unique non-empty layer_id values, got {seen!r}")

    def to_knots(
        self,
        *,
        model_id: str = DEFAULT_MODEL_ID,
        scenario_id: str = "BASE",
        valuation_date: dt.date,
    ) -> tuple[CurveKnot, ...]:
        knots: list[CurveKnot] = []
        for layer in self.layers:
            knots.extend(
                layer.to_knots(
                    model_id=model_id,
                    scenario_id=scenario_id,
                    curve_id=self.curve_id,
                    valuation_date=valuation_date,
                )
            )
        return tuple(knots)
