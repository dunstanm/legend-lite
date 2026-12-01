"""Named parameters of a market, and the scenario plumbing that risk and calibration share.

A market value that can be moved is a NAMED PARAMETER (see :mod:`pricing.market.names`). A parameter map knows
which rows of the market its parameters are written in, and nothing outside it does: risk and calibration move
parameters by name and never name a market table.

Two things are done with a parameter:

- it is SHIFTED from where the market has it (risk): :class:`ParamShifter`;
- it is SET to a value (calibration): ``MarketParamMap`` in :mod:`pricing.market.calibration`.

Either way the result is a :class:`MarketPatch`, the rows to write, and every moved copy of the market is one
more SCENARIO, so any number of moves are priced by one query. This module imports no pricing code.
"""

from __future__ import annotations

import dataclasses
from collections.abc import Callable, Mapping, Sequence
from typing import Any, Protocol, runtime_checkable

from pricing.market.data import MarketData

# values(market, scenario_ids) -> {scenario_id: {key: value}}: one pricing run for all the scenarios
ScenarioValues = Callable[[MarketData, Sequence[str]], Mapping[str, Mapping[Any, float]]]

# The rows a patch replaces: those of the market that share these attributes with a patch row. A slice that adds a
# market table a parameter map may write adds its line here; nothing else enumerates the market's tables.
PATCH_GROUP_KEYS: dict[str, tuple[str, ...]] = {
    "curve_knots": ("model_id", "scenario_id", "curve_id", "layer_id"),
    "convexity_adjustments": ("model_id", "scenario_id", "rate_index", "start_date", "end_date"),
    "vol_points": ("model_id", "scenario_id", "vol_surface_id"),
    "vol_clock_knots": ("model_id", "scenario_id", "vol_surface_id", "layer_id"),
    "sabr_points": ("model_id", "scenario_id", "vol_surface_id"),
    "sabr_quotes": ("scenario_id",),
    "fx_spots": ("scenario_id", "from_ccy", "to_ccy"),
}


class MarketPatch:
    """Market rows a parameter map writes, by ``MarketData`` field: ``MarketPatch(curve_knots=(...))``."""

    __slots__ = ("tables",)

    def __init__(self, **tables: Sequence[Any]) -> None:
        unknown = sorted(set(tables) - set(PATCH_GROUP_KEYS))
        if unknown:
            raise ValueError(f"MarketPatch cannot write {unknown}; known tables: {sorted(PATCH_GROUP_KEYS)}")
        self.tables: dict[str, tuple[Any, ...]] = {k: tuple(v) for k, v in tables.items() if v}

    def __getattr__(self, name: str) -> tuple[Any, ...]:
        if name in PATCH_GROUP_KEYS:
            return self.tables.get(name, ())
        raise AttributeError(name)

    def merge(self, other: MarketPatch) -> MarketPatch:
        """Both patches' rows (their groups are expected not to overlap)."""
        names = sorted(set(self.tables) | set(other.tables))
        return MarketPatch(**{n: self.tables.get(n, ()) + other.tables.get(n, ()) for n in names})

    def apply_to(self, market: MarketData) -> MarketData:
        """``market`` with every row group this patch writes replaced by the patch's rows."""
        changes: dict[str, tuple[Any, ...]] = {}
        for name, rows in self.tables.items():
            key_attrs = PATCH_GROUP_KEYS[name]
            written = {tuple(getattr(r, a) for a in key_attrs) for r in rows}
            kept = tuple(r for r in getattr(market, name) if tuple(getattr(r, a) for a in key_attrs) not in written)
            changes[name] = kept + rows
        return dataclasses.replace(market, **changes)


@runtime_checkable
class ParamShifter(Protocol):
    """Named parameters already in a market, each of which can be shifted from its present value."""

    @property
    def param_ids(self) -> tuple[str, ...]: ...

    @property
    def scenario_id(self) -> str | None:
        """The scenario whose rows the map read when it was built (the only one it may shift), or ``None`` for a
        map that reads no scenario's rows."""

    def shift_patch(self, *, scenario_id: str, shifts: Mapping[str, float]) -> MarketPatch:
        """The rows of ``scenario_id`` with each named parameter moved by its shift (absent names by zero)."""
        ...


def require_built_on(shifter: ParamShifter, scenario_id: str) -> None:
    """Refuse a parameter map built on another scenario than the one it is asked to shift.

    A map keeps the rows it read when it was built and names its parameters from that scenario (a knot's tenor is
    counted from its valuation date), so shifting another scenario with it would move that scenario from the wrong
    rows under the wrong names. A map that reads no scenario's rows (``scenario_id`` is ``None``: fitted parameters,
    which write whichever scenario they are asked for) is accepted for any.
    """
    built = shifter.scenario_id
    if built is not None and built != scenario_id:
        raise ValueError(
            f"STALE_PARAMETER_MAP: the map was built on scenario {built!r} and is asked to shift scenario "
            f"{scenario_id!r}; build the map on the scenario it shifts"
        )


def require_map_of(shifter: ParamShifter, market: MarketData, scenario_id: str) -> None:
    """Refuse a parameter map that was built from other rows than ``market`` holds.

    A map keeps the rows it read when it was built and shifts those, so a map built on one market and used on
    another would price the base from the market given and every move from the rows remembered (a wrong
    sensitivity, with nothing raised: review of 2026-12-03). With no shift the rows a map writes for
    ``scenario_id`` must be the market's own, for every row group the market holds; a group the market does not
    hold (a model it was restricted away from) is not compared.
    """
    require_built_on(shifter, scenario_id)
    patch = shifter.shift_patch(scenario_id=scenario_id, shifts={})
    for name, rows in patch.tables.items():
        key_attrs = PATCH_GROUP_KEYS[name]
        held: dict[tuple[Any, ...], set[Any]] = {}
        for r in getattr(market, name):
            held.setdefault(tuple(getattr(r, a) for a in key_attrs), set()).add(r)
        written: dict[tuple[Any, ...], set[Any]] = {}
        for r in rows:
            written.setdefault(tuple(getattr(r, a) for a in key_attrs), set()).add(r)
        for group, mine in written.items():
            if group in held and held[group] != mine:
                raise ValueError(
                    f"STALE_PARAMETER_MAP: the map was built from other {name} rows than this market holds for "
                    f"{dict(zip(key_attrs, group))}; build the map from the market it shifts"
                )


def _tables_with(market: MarketData, attr: str) -> list[str]:
    return [
        f.name for f in dataclasses.fields(market) if any(hasattr(r, attr) for r in getattr(market, f.name)[:1])
    ]


# the MarketData tables keyed by market state: a row's ``scenario_id`` there is the id of the market it belongs to
MARKET_KEYED = ("curve_knots", "fx_spots", "convexity_adjustments", "vol_points", "vol_clock_knots", "sabr_points")


def _market_of(market: MarketData, scenario_id: str) -> str:
    return next((s.market_id for s in market.scenarios if s.scenario_id == scenario_id), scenario_id)


def restrict_to_scenario(market: MarketData, scenario_id: str) -> MarketData:
    """``market`` with the rows of ``scenario_id`` alone: its scenario row, its own rows, and its market's rows."""
    tables = _tables_with(market, "scenario_id")
    mkt = _market_of(market, scenario_id)
    return dataclasses.replace(
        market,
        **{n: tuple(r for r in getattr(market, n) if r.scenario_id == (mkt if n in MARKET_KEYED else scenario_id)) for n in tables},
    )


def restrict_to_models(market: MarketData, model_ids: Sequence[str]) -> MarketData:
    """``market`` with the rows of ``model_ids`` alone in every model-keyed table; an absent model is refused."""
    wanted = set(model_ids)
    if not wanted:
        raise ValueError("model_ids must be non-empty when specified")
    tables = _tables_with(market, "model_id")
    present = {r.model_id for n in tables for r in getattr(market, n)}
    missing = sorted(wanted - present)
    if missing:
        raise KeyError(f"Requested model_ids not present in the market: {missing}")
    return dataclasses.replace(
        market, **{n: tuple(r for r in getattr(market, n) if r.model_id in wanted) for n in tables}
    )


def with_scenarios(market: MarketData, source_id: str, patches: Mapping[str, MarketPatch | None]) -> MarketData:
    """``market`` plus one new scenario per key of ``patches``: a copy of every row of scenario ``source_id``, with
    the row groups its patch writes replaced by the patch's rows (``None``: a plain copy).

    Each new scenario has a market of its own (a copy of the source's), so moving it does not move the source or the
    scenarios sharing its market. Every table the source scenario has rows of is built in one pass, whatever the
    number of scenarios: applying one patch after another to the growing market would read all of it again for each.
    (A table the source has no row of is written by its patches one at a time; there is nothing to copy.) A patch may
    write only rows of its own scenario, and a new scenario's id may not be one the market holds.
    """
    held = {s.scenario_id for s in market.scenarios}
    clash = sorted(held & set(patches))
    if clash:
        raise ValueError(f"with_scenarios makes new scenarios; the market already holds {clash}")
    for sid, patch in patches.items():
        for name, rows in (patch.tables.items() if patch is not None else ()):
            other = sorted({r.scenario_id for r in rows} - {sid})
            if other:
                raise ValueError(f"the patch for scenario {sid!r} writes {name} rows of {other}")
    changes: dict[str, tuple[Any, ...]] = {}
    mkt = _market_of(market, source_id)
    for n in _tables_with(market, "scenario_id"):
        rows = getattr(market, n)
        src = [r for r in rows if r.scenario_id == (mkt if n in MARKET_KEYED else source_id)]
        own = {"market_id": None} if n == "scenarios" else {}
        key_attrs = PATCH_GROUP_KEYS.get(n, ())
        out = list(rows)
        for sid, patch in patches.items():
            written_rows = patch.tables.get(n, ()) if patch is not None else ()
            copies = (dataclasses.replace(r, scenario_id=sid, **own) for r in src)
            if written_rows:
                written = {tuple(getattr(r, a) for a in key_attrs) for r in written_rows}
                out.extend(c for c in copies if tuple(getattr(c, a) for a in key_attrs) not in written)
                out.extend(written_rows)
            else:
                out.extend(copies)
        changes[n] = tuple(out)
    copied = dataclasses.replace(market, **changes)
    # a table the source scenario has no row of is not copied above; a patch that writes it still lands
    for sid, patch in patches.items():
        rest = {n: rows for n, rows in (patch.tables.items() if patch is not None else ()) if n not in changes}
        if rest:
            copied = MarketPatch(**rest).apply_to(copied)
    return copied


def with_scenario_copies(market: MarketData, source_id: str, new_ids: Sequence[str]) -> MarketData:
    """``market`` plus a copy of every row of scenario ``source_id`` under each of ``new_ids``: each copy has a market
    of its own (a copy of the source's), so moving it does not move the source or the scenarios sharing its market."""
    return with_scenarios(market, source_id, dict.fromkeys(new_ids))
