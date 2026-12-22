"""Sensitivities to named parameters: one engine for every kind of parameter.

A sensitivity is the same pricing query over moved copies of the market, each copy a scenario, all priced in
one run (design tenet "risk from pricing"). What is moved is a DIRECTION: weights over named parameters of a
:class:`~pricing.market.params.ParamShifter`. A key-rate risk is the direction of one parameter; a parallel risk
is the direction of all of them; any bucketing is another set of weights. The engine knows no market table and
no parameter kind, so a new kind of parameter (a correlation curve, a spread curve) needs a map, not a new
risk function.

Results are per unit of parameter and keyed by direction name, which for a single parameter is the parameter's
own name (``MM~IR~USD-OIS~ZERO~5Y``). :func:`chain_to_inputs` carries a sensitivity to model parameters
back to the market data the model was fitted to, through the fit's Jacobian.
"""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import Any

from pricing.market.data import MarketData
from pricing.market.params import (
    ParamShifter,
    ScenarioValues,
    require_map_of,
    restrict_to_scenario,
    with_scenarios,
)
from pricing.market.symbols import require_finite


@dataclass(frozen=True, slots=True)
class Direction:
    """A named move of the market: ``weights[param_id]`` units of each parameter per unit of the direction."""

    name: str
    weights: Mapping[str, float]


def unit_directions(shifter: ParamShifter) -> tuple[Direction, ...]:
    """One direction per parameter, named after it."""
    return tuple(Direction(pid, {pid: 1.0}) for pid in shifter.param_ids)


def parallel_direction(shifter: ParamShifter, name: str = "PARALLEL") -> Direction:
    """Every parameter of ``shifter`` moved together."""
    return Direction(name, {pid: 1.0 for pid in shifter.param_ids})


@dataclass(frozen=True, slots=True)
class Sensitivities:
    """Central-difference sensitivities per value key and direction, per unit of parameter."""

    bump: float
    scenario_count: int
    base: dict[Any, float]
    delta: dict[Any, dict[str, float]]
    gamma: dict[Any, dict[str, float]]
    cross_gamma: dict[Any, dict[tuple[str, str], float]]


def run_sensitivities(
    shifter: ParamShifter,
    market: MarketData,
    values: ScenarioValues,
    *,
    directions: Sequence[Direction],
    scenario_id: str = "BASE",
    bump: float = 1e-4,
    cross_pairs: Sequence[tuple[str, str]] = (),
) -> Sensitivities:
    """First and second derivatives of every value along each direction, and mixed second derivatives for
    ``cross_pairs`` (pairs of direction names), from ONE ``values`` run over ``1 + 2 * directions + 4 * pairs``
    scenarios.
    """
    h = require_finite("bump", bump)
    if h <= 0.0:
        raise ValueError(f"bump must be > 0, got {bump}")
    by_name = {d.name: d for d in directions}
    if len(by_name) != len(directions):
        raise ValueError("direction names must be unique")
    known = set(shifter.param_ids)
    for d in directions:
        unknown = sorted(set(d.weights) - known)
        if unknown:
            raise KeyError(f"direction {d.name!r} names parameters the map does not hold: {unknown}")

    moves: dict[str, dict[str, float]] = {}  # scenario id -> shifts
    singles: dict[str, tuple[str, str]] = {}
    for i, d in enumerate(directions):
        up, dn = f"{scenario_id}__R{i}U", f"{scenario_id}__R{i}D"
        singles[d.name] = (up, dn)
        moves[up] = {p: +h * w for p, w in d.weights.items()}
        moves[dn] = {p: -h * w for p, w in d.weights.items()}
    crosses: dict[tuple[str, str], tuple[str, str, str, str]] = {}
    for i, (a, b) in enumerate(cross_pairs):
        if a == b:
            raise ValueError(f"a cross pair names two distinct directions, got {a!r} twice")
        if a not in by_name or b not in by_name:
            raise KeyError(f"cross pair ({a!r}, {b!r}) names a direction that was not given")
        ids = tuple(f"{scenario_id}__X{i}{tag}" for tag in ("PP", "PM", "MP", "MM"))
        crosses[(a, b)] = ids  # type: ignore[assignment]
        for sid, (sa, sb) in zip(ids, ((+1, +1), (+1, -1), (-1, +1), (-1, -1))):
            shift: dict[str, float] = {}
            for p, w in by_name[a].weights.items():
                shift[p] = shift.get(p, 0.0) + sa * h * w
            for p, w in by_name[b].weights.items():
                shift[p] = shift.get(p, 0.0) + sb * h * w
            moves[sid] = shift

    require_map_of(shifter, market, scenario_id)
    batched = with_scenarios(
        restrict_to_scenario(market, scenario_id),
        scenario_id,
        {sid: shifter.shift_patch(scenario_id=sid, shifts=shift) for sid, shift in moves.items()},
    )
    got = values(batched, [scenario_id, *moves])

    base = {k: float(v) for k, v in got[scenario_id].items()}
    delta: dict[Any, dict[str, float]] = {k: {} for k in base}
    gamma: dict[Any, dict[str, float]] = {k: {} for k in base}
    cross: dict[Any, dict[tuple[str, str], float]] = {k: {} for k in base}
    for k, v0 in base.items():
        for name, (up, dn) in singles.items():
            v_up, v_dn = got[up][k], got[dn][k]
            delta[k][name] = (v_up - v_dn) / (2.0 * h)
            gamma[k][name] = (v_up - 2.0 * v0 + v_dn) / (h * h)
        for pair, (pp, pm, mp, mm) in crosses.items():
            cross[k][pair] = (got[pp][k] - got[pm][k] - got[mp][k] + got[mm][k]) / (4.0 * h * h)
    return Sensitivities(h, 1 + len(moves), base, delta, gamma, cross)


def sensitivities_from_gradients(
    base: Mapping[Any, float],
    gradients: Mapping[Any, Mapping[str, float]],
    *,
    directions: Sequence[Direction],
) -> Sensitivities:
    """The first derivatives :func:`run_sensitivities` reports, from derivatives the pricing query derived itself.

    ``gradients[key][param_id]`` is d(value)/d(parameter) from ONE scenario (``meta::legend::lite::vjp`` over the
    pricing code). A direction's delta is its weights over those: no market is moved and no scenario is added,
    however many parameters there are. Second derivatives are not derived yet, so ``gamma`` and ``cross_gamma`` are
    empty; a parameter a direction names and the gradient lacks is refused, never read as zero.
    """
    names = [d.name for d in directions]
    if len(set(names)) != len(names):
        raise ValueError("direction names must be unique")
    delta: dict[Any, dict[str, float]] = {}
    for key in base:
        grad = gradients[key]
        delta[key] = {}
        for d in directions:
            missing = sorted(set(d.weights) - set(grad))
            if missing:
                raise KeyError(f"direction {d.name!r} names parameters with no derived gradient: {missing}")
            delta[key][d.name] = sum(w * grad[p] for p, w in d.weights.items())
    return Sensitivities(0.0, 1, {k: float(v) for k, v in base.items()}, delta, {k: {} for k in base}, {k: {} for k in base})


def chain_to_inputs(
    delta: Mapping[str, float],
    jacobian: Mapping[str, Mapping[str, float]],
) -> dict[str, float]:
    """Carry sensitivities to model parameters back to the model's inputs.

    ``delta[param]`` is d(value)/d(param); ``jacobian[param][input]`` is d(param)/d(input), as a calibration
    reports it. The result is d(value)/d(input) for every input: the chain rule, and the second level of risk.
    A parameter the Jacobian does not cover is refused, never dropped.
    """
    out: dict[str, float] = {}
    for pid, dv in delta.items():
        if pid not in jacobian:
            raise KeyError(f"no calibration Jacobian row for parameter {pid!r}")
        for input_name, dp in jacobian[pid].items():
            out[input_name] = out.get(input_name, 0.0) + dv * dp
    return out
