"""Thin execution runner dispatching Pure pricing plans over ``legend_lite.Frames``.

Zero pricing math, curve evaluation, or raw SQL execution lives here: all schemas come
directly from ``projects/pricing/store.pure`` via ``ll.model_elements``, and all plans are
compiled from static Pure queries against ``pricing::DuckDbRuntime``.
"""

from __future__ import annotations

import os
import re
from collections.abc import Iterable, Mapping, Sequence
from datetime import date
from pathlib import Path
from typing import Any

import legend_lite as ll
import pyarrow as pa

from pricing.instruments.rows import CashflowRow, OisObsRow, SwaptionLegRow, SwaptionRow
from pricing.market.data import DfTarget, MarketData
from pricing.market.fixing_times import fixing_time_rows
from pricing.market.symbols import normalize_ccy

_CASHFLOW_PVS_QUERY = """
    |pricing::cashflowPvs()->from(pricing::Mapping, pricing::DuckDbRuntime)
"""

_TRADE_PVS_IN_CCY_QUERY = """
    {reportingCcy:String[1]|pricing::tradePvsInCcy($reportingCcy)->from(pricing::Mapping, pricing::DuckDbRuntime)}
"""

_SWAPTION_PVS_QUERY = """
    |pricing::swaptionPvs()->from(pricing::Mapping, pricing::DuckDbRuntime)
"""

_SWAPTION_PVS_IN_CCY_QUERY = """
    {reportingCcy:String[1]|pricing::swaptionPvsInCcy($reportingCcy)->from(pricing::Mapping, pricing::DuckDbRuntime)}
"""

_SABR_QUOTE_VOLS_QUERY = """
    |pricing::sabrQuoteVols()->from(pricing::Mapping, pricing::DuckDbRuntime)
"""

_SABR_QUOTE_VOL_GRADS_QUERY = """
    |pricing::sabrQuoteVolGrads()->from(pricing::Mapping, pricing::DuckDbRuntime)
"""

_PORTFOLIO_NPVS_QUERY = """
    |pricing::portfolioNpvs()->from(pricing::Mapping, pricing::DuckDbRuntime)
"""

_PORTFOLIO_NPVS_IN_CCY_QUERY = """
    {reportingCcy:String[1]|pricing::portfolioNpvsInCcy($reportingCcy)->from(pricing::Mapping, pricing::DuckDbRuntime)}
"""

_TARGET_DFS_QUERY = """
    |pricing::targetCurveDiscountFactors()->from(pricing::Mapping, pricing::DuckDbRuntime)
"""



class PricingRefusal(ValueError):
    """A refusal the pricing model raised by name, as an exception whose message is the model's own text.

    ``str(e)`` is what the model wrote (``MISSING_FIXING: SEASONED/FLOAT/0``), ``e.code`` the name before the colon
    (``MISSING_FIXING``), and ``e.__cause__`` the database's error as it arrived. Only a code the model itself
    declares is recognised; any other database error is raised as it is.
    """

    def __init__(self, text: str) -> None:
        super().__init__(text)
        self.code = text.split(":", 1)[0]


_REFUSAL_CODES: dict[str, frozenset[str]] = {}


def _refusal_codes(pricing_dir: Path | None = None) -> frozenset[str]:
    """The names the model's Pure text can open a refusal with: a literal that is a code (``'INVALID_SWAPTION'``, joined
    to its text where it is raised) or that starts with one (``'MISSING_FIXING: '``)."""
    pdir = resolve_pricing_dir(pricing_dir).resolve()
    key = str(pdir)
    if key not in _REFUSAL_CODES:
        text = (pdir / "model.pure").read_text(encoding="utf-8")
        _REFUSAL_CODES[key] = frozenset(re.findall(r"'([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+)(?:: |')", text))
    return _REFUSAL_CODES[key]


_REFUSAL_LINE = re.compile(r"^(?:[A-Za-z ]+ Error: )?(([A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+): .*)$", re.MULTILINE)


def _run(frames: ll.Frames, plan: ll.Plan, params: dict[str, Any] | None = None, *, pricing_dir: Path | None = None) -> list[dict[str, Any]]:
    """Run a pricing plan; the one place a pricing query is sent, so a refusal the model raises is a ``PricingRefusal``.

    A refusal is a database error with a line that is ``CODE: text`` (after the database's own ``... Error: `` prefix,
    if it writes one) whose code the model declares. A code inside another message is not one.
    """
    try:
        return (frames.run(plan) if params is None else frames.run(plan, params)).to_pylist()
    except Exception as raw:
        found = next((m for m in _REFUSAL_LINE.finditer(str(raw)) if m.group(2) in _refusal_codes(pricing_dir)), None)
        if found is None:
            raise
        raise PricingRefusal(found.group(1).rstrip()) from raw


_PRICING_HELD: dict[str, ll.HeldModel] = {}
_PRICING_PLANS: dict[tuple[str, str], ll.Plan] = {}
_PRICING_SCHEMAS: dict[str, dict[str, pa.Schema]] = {}

_PA_TYPES = {
    "varchar": pa.string(),
    "char": pa.string(),
    "date": pa.date32(),
    "timestamp": pa.timestamp("us"),
    "smallint": pa.int16(),
    "integer": pa.int32(),
    "int": pa.int32(),
    "bigint": pa.int64(),
    "float": pa.float64(),
    "double": pa.float64(),
    "real": pa.float64(),
    "bit": pa.bool_(),
    "boolean": pa.bool_(),
}


def resolve_pricing_dir(pricing_dir: Path | None = None) -> Path:
    """Resolve ``projects/pricing`` strictly via argument or Bazel runfiles."""
    if pricing_dir is not None:
        return pricing_dir
    env_files = os.environ.get("PRICING_PROJECT_FILES")
    if env_files:
        from python.runfiles import runfiles

        rf = runfiles.Create()
        if rf is None:
            raise RuntimeError("PRICING_PROJECT_FILES is set, but Bazel runfiles could not be initialized")
        for rel in env_files.split():
            if rel.endswith("/store.pure"):
                resolved = rf.Rlocation(rel, source_repo="")
                if resolved and Path(resolved).is_file():
                    return Path(resolved).parent
    raise FileNotFoundError(
        "Cannot resolve projects/pricing Pure files; pass pricing_dir or set PRICING_PROJECT_FILES via Bazel runfiles"
    )


def _store_schemas(store_text: str) -> dict[str, pa.Schema]:
    """Derive PyArrow table schemas from ``pricing::Store`` via ``ll.model_elements``."""
    schemas: dict[str, pa.Schema] = {}
    for elem in ll.model_elements(store_text):
        if elem.get("_type") != "relational":
            continue
        for schema in elem.get("schemas", []):
            for tbl in schema.get("tables", []):
                name = str(tbl["name"]).upper()
                fields: list[pa.Field] = []
                for col in tbl.get("columns", []):
                    tinfo = col.get("type") or {}
                    tkind = str(tinfo.get("_type", "")).lower()
                    pa_type = _PA_TYPES.get(tkind)
                    if pa_type is None:
                        raise ValueError(f"Unsupported column type {tinfo!r} on {name}.{col.get('name')}")
                    fields.append(pa.field(str(col["name"]), pa_type, nullable=bool(col.get("nullable", False))))
                schemas[name] = pa.schema(fields)
    if not schemas:
        raise RuntimeError("No relational tables discovered in pricing store model")
    return schemas


def _pricing_runtime_model(pdir: Path, dialect: str = "DuckDB") -> tuple[str, str]:
    store_text = (pdir / "store.pure").read_text(encoding="utf-8")
    model_parts = "\n\n".join(
        (pdir / fname).read_text(encoding="utf-8") for fname in ("store.pure", "model.pure", "mapping.pure")
    )
    if dialect == "DuckDB":
        spec_block = "DuckDB { }"
        conn_name = "pricing::DuckDbConn"
        runtime_name = "pricing::DuckDbRuntime"
    else:
        raise ValueError(f"Runtime connection block helper expects dialect DuckDB; got {dialect!r}")
    full_model = (
        model_parts
        + f"""

###Connection
RelationalDatabaseConnection {conn_name}
{{
   type: {dialect};
   specification: {spec_block};
   auth: Test;
}}

###Runtime
Runtime {runtime_name}
{{
   mappings: [ pricing::Mapping ];
   connections: [ pricing::Store: [ environment: {conn_name} ] ];
}}
"""
    )
    return store_text, full_model


def _ensure_cached(pricing_dir: Path | None = None) -> tuple[ll.HeldModel, dict[str, pa.Schema]]:
    pdir = resolve_pricing_dir(pricing_dir).resolve()
    key = str(pdir)
    if key not in _PRICING_HELD:
        store_text, model_text = _pricing_runtime_model(pdir)
        _PRICING_SCHEMAS[key] = _store_schemas(store_text)
        _PRICING_HELD[key] = ll.HeldModel(model_text)
    return _PRICING_HELD[key], _PRICING_SCHEMAS[key]


def _get_plan(query_key: str, query_text: str, pricing_dir: Path | None = None) -> tuple[ll.Plan, dict[str, pa.Schema]]:
    pdir = resolve_pricing_dir(pricing_dir).resolve()
    held, schemas = _ensure_cached(pdir)
    cache_key = (str(pdir), query_key)
    if cache_key not in _PRICING_PLANS:
        _PRICING_PLANS[cache_key] = held.plan(ll.parse(query_text), "pricing::DuckDbRuntime")
    return _PRICING_PLANS[cache_key], schemas


def _rows_to_table(records: Iterable[dict[str, Any]], schema: pa.Schema) -> pa.Table:
    rows = list(records)
    if not rows:
        return pa.Table.from_pylist([], schema=schema)
    return pa.Table.from_pylist(rows, schema=schema)


def _coerce_date(val: Any) -> date:
    if isinstance(val, date):
        return val
    return date.fromisoformat(str(val)[:10])


def _require_unique(rows: Iterable[Any], key_fn: Any, table_name: str) -> None:
    seen: set[Any] = set()
    for row in rows:
        k = key_fn(row)
        if k in seen:
            raise ValueError(f"DUPLICATE_KEY: duplicate primary key {k!r} in {table_name}")
        seen.add(k)


def run_pure_discount_factors(
    market: MarketData,
    targets: Sequence[DfTarget],
    *,
    pricing_dir: Path | None = None,
) -> dict[tuple[str, str, str, date], float]:
    """Evaluate ``pricing::targetCurveDiscountFactors()`` via ``ll.Frames``."""
    _require_unique(market.scenarios, lambda s: s.scenario_id, "PR_SCENARIO")
    _require_unique(
        market.curve_knots,
        lambda k: (k.model_id, k.scenario_id, k.curve_id, k.layer_id, k.knot_idx),
        "MM_CURVE_KNOT",
    )
    _require_unique(
        targets,
        lambda t: (t.model_id, t.scenario_id, t.curve_id, t.target_date),
        "PR_DF_TARGET",
    )
    plan, schemas = _get_plan("target_dfs", _TARGET_DFS_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        frames.register("PR_SCENARIO", _rows_to_table((s.to_record() for s in market.scenarios), schemas["PR_SCENARIO"]))
        frames.register(
            "MM_CURVE_KNOT", _rows_to_table((k.to_record() for k in market.curve_knots), schemas["MM_CURVE_KNOT"])
        )
        frames.register("PR_DF_TARGET", _rows_to_table((t.to_record() for t in targets), schemas["PR_DF_TARGET"]))
        with frames.serving():
            result = _run(frames, plan, pricing_dir=pricing_dir)
    finally:
        frames.close()
    return {
        (str(r["modelId"]), str(r["scenarioId"]), str(r["curveId"]), _coerce_date(r["d"])): float(r["df"])
        for r in result
    }


def _require_consistent_layers(market: MarketData) -> None:
    """Every scenario of a model prices a curve with the same layers.

    A scenario missing a layer the others have (a bump built without cloning the jump layer, a replay without
    its spread) would price the curve without it and raise nothing; it is refused here by name
    (review B4, 2026-12-01).
    """
    by_curve: dict[tuple[str, str], dict[str, set[str]]] = {}
    for k in market.curve_knots:
        by_curve.setdefault((k.model_id, k.curve_id), {}).setdefault(k.scenario_id, set()).add(k.layer_id)
    for (model_id, curve_id), by_scenario in by_curve.items():
        first_sid, first_layers = next(iter(sorted(by_scenario.items())))
        for sid, layers in sorted(by_scenario.items()):
            if layers != first_layers:
                raise ValueError(
                    f"MISSING_CURVE_LAYER: curve {curve_id!r} of model {model_id!r} has layers "
                    f"{sorted(first_layers)} in scenario {first_sid!r} but {sorted(layers)} in {sid!r}"
                )


def _validate_market_and_trade_keys(
    cashflows: Sequence[CashflowRow],
    market: MarketData,
    ois_obs: Sequence[OisObsRow],
) -> None:
    """Enforce store primary-key uniqueness across unconstrained Python inputs."""
    _require_unique(market.scenarios, lambda s: s.scenario_id, "PR_SCENARIO")
    _require_consistent_layers(market)
    _require_unique(
        market.curve_knots,
        lambda k: (k.model_id, k.scenario_id, k.curve_id, k.layer_id, k.knot_idx),
        "MM_CURVE_KNOT",
    )
    _require_unique(
        market.discount_bindings,
        lambda b: (b.model_id, b.ccy, b.csa),
        "MM_DISCOUNT_BINDING",
    )
    _require_unique(
        market.index_bindings,
        lambda b: (b.model_id, b.rate_index),
        "MM_INDEX_BINDING",
    )
    _require_unique(
        cashflows,
        lambda c: (c.trade_id, c.leg_id, c.cf_idx),
        "PR_CASHFLOW",
    )
    _require_unique(
        market.fixings,
        lambda f: (f.rate_index, f.fixing_date),
        "MD_FIXING",
    )
    _require_unique(
        ois_obs,
        lambda o: (o.trade_id, o.leg_id, o.cf_idx, o.obs_idx),
        "PR_OIS_OBS",
    )
    _require_unique(
        market.fx_todays,
        lambda f: (f.model_id, f.scenario_id, f.ccy),
        "MM_FX_TODAY",
    )
    _require_unique(
        market.convexity_adjustments,
        lambda c: (c.model_id, c.scenario_id, c.rate_index, c.start_date, c.end_date),
        "MM_CONVEXITY_ADJ",
    )


def _register_common_tables(
    frames: Any,
    schemas: Mapping[str, pa.Schema],
    cashflows: Sequence[CashflowRow],
    market: MarketData,
    ois_obs: Sequence[OisObsRow],
) -> None:
    frames.register("PR_SCENARIO", _rows_to_table((s.to_record() for s in market.scenarios), schemas["PR_SCENARIO"]))
    frames.register(
        "MM_CURVE_KNOT", _rows_to_table((k.to_record() for k in market.curve_knots), schemas["MM_CURVE_KNOT"])
    )
    frames.register(
        "MM_DISCOUNT_BINDING",
        _rows_to_table((b.to_record() for b in market.discount_bindings), schemas["MM_DISCOUNT_BINDING"]),
    )
    frames.register(
        "MM_INDEX_BINDING",
        _rows_to_table((b.to_record() for b in market.index_bindings), schemas["MM_INDEX_BINDING"]),
    )
    frames.register("PR_CASHFLOW", _rows_to_table((c.to_record() for c in cashflows), schemas["PR_CASHFLOW"]))
    frames.register("MD_FIXING", _rows_to_table((f.to_record() for f in market.fixings), schemas["MD_FIXING"]))
    frames.register("PR_OIS_OBS", _rows_to_table((o.to_record() for o in ois_obs), schemas["PR_OIS_OBS"]))
    # when each fixing these rows can ask for is published: the caller's rows, and each index's convention for the rest
    times = fixing_time_rows(cashflows, ois_obs, market.fixing_times)
    frames.register("MD_FIXING_TIME", _rows_to_table((t.to_record() for t in times), schemas["MD_FIXING_TIME"]))
    frames.register(
        "MM_CONVEXITY_ADJ",
        _rows_to_table((c.to_record() for c in market.convexity_adjustments), schemas["MM_CONVEXITY_ADJ"]),
    )


def run_pure_cashflow_pvs(
    cashflows: Sequence[CashflowRow],
    market: MarketData,
    *,
    ois_obs: Sequence[OisObsRow] = (),
    pricing_dir: Path | None = None,
) -> dict[tuple[str, str, str, str, str], float]:
    """Evaluate ``pricing::cashflowPvs()`` over ``ll.Frames``.

    Returns ``{(model_id, scenario_id, trade_id, ccy, csa): npv}``.
    """
    _validate_market_and_trade_keys(cashflows, market, ois_obs)
    plan, schemas = _get_plan("cashflow_pvs", _CASHFLOW_PVS_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        _register_common_tables(frames, schemas, cashflows, market, ois_obs)
        with frames.serving():
            result = _run(frames, plan, pricing_dir=pricing_dir)
    finally:
        frames.close()
    return {
        (str(r["modelId"]), str(r["scenarioId"]), str(r["tradeId"]), str(r["ccy"]), str(r["csa"])): float(r["npv"])
        for r in result
    }


def run_pure_trade_pvs_in_ccy(
    cashflows: Sequence[CashflowRow],
    market: MarketData,
    reporting_ccy: str,
    *,
    ois_obs: Sequence[OisObsRow] = (),
    pricing_dir: Path | None = None,
) -> dict[tuple[str, str, str, str], float]:
    """Evaluate ``pricing::tradePvsInCcy(reportingCcy)`` via ``ll.Frames``.

    Returns ``{(model_id, scenario_id, trade_id, csa): npv_in_reporting_ccy}``.
    """
    _validate_market_and_trade_keys(cashflows, market, ois_obs)
    norm_rep = normalize_ccy(reporting_ccy)
    plan, schemas = _get_plan("trade_pvs_in_ccy", _TRADE_PVS_IN_CCY_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        _register_common_tables(frames, schemas, cashflows, market, ois_obs)
        frames.register("MM_FX_TODAY", _rows_to_table((f.to_record() for f in market.fx_todays), schemas["MM_FX_TODAY"]))
        with frames.serving():
            result = _run(frames, plan, {"reportingCcy": norm_rep}, pricing_dir=pricing_dir)
    finally:
        frames.close()
    return {
        (str(r["modelId"]), str(r["scenarioId"]), str(r["tradeId"]), str(r["csa"])): float(r["npv"])
        for r in result
    }


def _validate_swaption_keys(
    swaptions: Sequence[SwaptionRow],
    swaption_legs: Sequence[SwaptionLegRow],
    market: MarketData,
) -> None:
    """Enforce store primary-key uniqueness for swaption tables and vol surfaces."""
    _require_unique(market.scenarios, lambda s: s.scenario_id, "PR_SCENARIO")
    _require_consistent_layers(market)
    _require_unique(
        market.curve_knots,
        lambda k: (k.model_id, k.scenario_id, k.curve_id, k.layer_id, k.knot_idx),
        "MM_CURVE_KNOT",
    )
    _require_unique(
        market.discount_bindings,
        lambda b: (b.model_id, b.ccy, b.csa),
        "MM_DISCOUNT_BINDING",
    )
    _require_unique(
        market.index_bindings,
        lambda b: (b.model_id, b.rate_index),
        "MM_INDEX_BINDING",
    )
    _require_unique(
        market.fx_todays,
        lambda f: (f.model_id, f.scenario_id, f.ccy),
        "MM_FX_TODAY",
    )
    _require_unique(swaptions, lambda s: (s.trade_id,), "PR_SWAPTION")
    _require_unique(swaption_legs, lambda l: (l.trade_id, l.leg_id, l.cf_idx), "PR_SWAPTION_LEG")
    _require_unique(market.vol_bindings, lambda b: (b.model_id, b.ccy, b.rate_index), "MM_VOL_BINDING")
    _require_unique(
        market.vol_points,
        lambda p: (p.model_id, p.scenario_id, p.vol_surface_id, p.point_idx),
        "MM_VOL_POINT",
    )
    _require_unique(
        market.vol_clock_knots,
        lambda k: (k.model_id, k.scenario_id, k.vol_surface_id, k.layer_id, k.knot_idx),
        "MM_VOL_CLOCK_KNOT",
    )
    _require_unique(
        market.sabr_points,
        lambda p: (p.model_id, p.scenario_id, p.vol_surface_id, p.point_idx),
        "MM_SABR_POINT",
    )


def _register_swaption_tables(
    frames: Any,
    schemas: Mapping[str, pa.Schema],
    swaptions: Sequence[SwaptionRow],
    swaption_legs: Sequence[SwaptionLegRow],
    market: MarketData,
) -> None:
    frames.register("PR_SCENARIO", _rows_to_table((s.to_record() for s in market.scenarios), schemas["PR_SCENARIO"]))
    frames.register(
        "MM_CURVE_KNOT", _rows_to_table((k.to_record() for k in market.curve_knots), schemas["MM_CURVE_KNOT"])
    )
    frames.register(
        "MM_DISCOUNT_BINDING",
        _rows_to_table((b.to_record() for b in market.discount_bindings), schemas["MM_DISCOUNT_BINDING"]),
    )
    frames.register(
        "MM_INDEX_BINDING",
        _rows_to_table((b.to_record() for b in market.index_bindings), schemas["MM_INDEX_BINDING"]),
    )
    frames.register("PR_SWAPTION", _rows_to_table((s.to_record() for s in swaptions), schemas["PR_SWAPTION"]))
    events = [e for e in (s.to_event_record() for s in swaptions) if e is not None]
    frames.register("PR_EXERCISE_EVENT", _rows_to_table(events, schemas["PR_EXERCISE_EVENT"]))
    frames.register(
        "PR_SWAPTION_LEG", _rows_to_table((l.to_record() for l in swaption_legs), schemas["PR_SWAPTION_LEG"])
    )
    frames.register(
        "MM_VOL_BINDING", _rows_to_table((b.to_record() for b in market.vol_bindings), schemas["MM_VOL_BINDING"])
    )
    frames.register("MM_VOL_POINT", _rows_to_table((p.to_record() for p in market.vol_points), schemas["MM_VOL_POINT"]))
    frames.register(
        "MM_VOL_CLOCK_KNOT",
        _rows_to_table((k.to_record() for k in market.vol_clock_knots), schemas["MM_VOL_CLOCK_KNOT"]),
    )
    frames.register(
        "MM_SABR_POINT", _rows_to_table((p.to_record() for p in market.sabr_points), schemas["MM_SABR_POINT"])
    )


def run_pure_swaption_pvs(
    swaptions: Sequence[SwaptionRow],
    swaption_legs: Sequence[SwaptionLegRow],
    market: MarketData,
    *,
    pricing_dir: Path | None = None,
) -> dict[tuple[str, str, str, str, str], float]:
    """Evaluate ``pricing::swaptionPvs()`` over ``ll.Frames``.

    Returns ``{(model_id, scenario_id, trade_id, ccy, csa): npv}``.
    """
    _validate_swaption_keys(swaptions, swaption_legs, market)
    plan, schemas = _get_plan("swaption_pvs", _SWAPTION_PVS_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        _register_swaption_tables(frames, schemas, swaptions, swaption_legs, market)
        with frames.serving():
            result = _run(frames, plan, pricing_dir=pricing_dir)
    finally:
        frames.close()
    return {
        (str(r["modelId"]), str(r["scenarioId"]), str(r["tradeId"]), str(r["ccy"]), str(r["csa"])): float(r["npv"])
        for r in result
    }


def run_pure_swaption_pvs_in_ccy(
    swaptions: Sequence[SwaptionRow],
    swaption_legs: Sequence[SwaptionLegRow],
    market: MarketData,
    reporting_ccy: str,
    *,
    pricing_dir: Path | None = None,
) -> dict[tuple[str, str, str, str], float]:
    """Evaluate ``pricing::swaptionPvsInCcy(reportingCcy)`` via ``ll.Frames``.

    Returns ``{(model_id, scenario_id, trade_id, csa): npv_in_reporting_ccy}``.
    """
    _validate_swaption_keys(swaptions, swaption_legs, market)
    norm_rep = normalize_ccy(reporting_ccy)
    plan, schemas = _get_plan("swaption_pvs_in_ccy", _SWAPTION_PVS_IN_CCY_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        _register_swaption_tables(frames, schemas, swaptions, swaption_legs, market)
        frames.register("MM_FX_TODAY", _rows_to_table((f.to_record() for f in market.fx_todays), schemas["MM_FX_TODAY"]))
        with frames.serving():
            result = _run(frames, plan, {"reportingCcy": norm_rep}, pricing_dir=pricing_dir)
    finally:
        frames.close()
    return {
        (str(r["modelId"]), str(r["scenarioId"]), str(r["tradeId"]), str(r["csa"])): float(r["npv"])
        for r in result
    }


def compile_pricing_sql(query_body: str, dialect: str, *, pricing_dir: Path | None = None) -> str:
    """Compile a ``pricing`` Pure query expression for any supported SQL dialect."""
    pdir = resolve_pricing_dir(pricing_dir).resolve()
    model_parts = "\n\n".join(
        (pdir / fname).read_text(encoding="utf-8") for fname in ("store.pure", "model.pure", "mapping.pure")
    )
    spec_by_dialect = {
        "DuckDB": ("DuckDB { }", "Test"),
        "H2": ("LocalH2 { }", "DefaultH2"),
        "SQLite": ("SQLite { }", "Test"),
        "Postgres": ("DuckDB { }", "Test"),
        "Snowflake": ("DuckDB { }", "Test"),
        "BigQuery": ("DuckDB { }", "Test"),
        "Databricks": ("DuckDB { }", "Test"),
        "ClickHouse": ("DuckDB { }", "Test"),
        "Trino": ("DuckDB { }", "Test"),
    }
    if dialect not in spec_by_dialect:
        raise ValueError(f"Unsupported dialect {dialect!r}; expected one of {sorted(spec_by_dialect)}")
    spec_block, auth_block = spec_by_dialect[dialect]
    full_model = (
        model_parts
        + f"""

###Connection
RelationalDatabaseConnection pricing::TestConn
{{
   type: {dialect};
   specification: {spec_block};
   auth: {auth_block};
}}

###Runtime
Runtime pricing::TestRuntime
{{
   mappings: [ pricing::Mapping ];
   connections: [ pricing::Store: [ environment: pricing::TestConn ] ];
}}
"""
    )
    query = query_body.strip().rstrip(";")
    full_query = f"|({query})->from(pricing::Mapping, pricing::TestRuntime)"
    with ll.HeldModel(full_model) as held:
        return held.plan(ll.parse(full_query), "pricing::TestRuntime").sql


def run_pure_sabr_quote_vols(market: MarketData, *, pricing_dir: Path | None = None) -> dict[tuple[str, str], float]:
    """Evaluate ``pricing::sabrQuoteVols()`` over ``ll.Frames``: ``{(scenario_id, quote_id): normal vol}``."""
    _require_unique(market.sabr_quotes, lambda q: (q.scenario_id, q.quote_id), "PR_SABR_QUOTE")
    plan, schemas = _get_plan("sabr_quote_vols", _SABR_QUOTE_VOLS_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        frames.register(
            "PR_SABR_QUOTE", _rows_to_table((q.to_record() for q in market.sabr_quotes), schemas["PR_SABR_QUOTE"])
        )
        with frames.serving():
            result = _run(frames, plan, pricing_dir=pricing_dir)
    finally:
        frames.close()
    return {(str(r["scenarioId"]), str(r["quoteId"])): float(r["vol"]) for r in result}


def run_pure_sabr_quote_vol_grads(
    market: MarketData, *, pricing_dir: Path | None = None
) -> dict[tuple[str, str], tuple[float, dict[str, float]]]:
    """Evaluate ``pricing::sabrQuoteVolGrads()``: ``{(scenario_id, quote_id): (vol, {"alpha", "rho", "nu": d vol})}``.

    The derivatives are the compiler's (``meta::legend::lite::vjp`` over the kernel that prices), from the one query.
    """
    _require_unique(market.sabr_quotes, lambda q: (q.scenario_id, q.quote_id), "PR_SABR_QUOTE")
    plan, schemas = _get_plan("sabr_quote_vol_grads", _SABR_QUOTE_VOL_GRADS_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        frames.register(
            "PR_SABR_QUOTE", _rows_to_table((q.to_record() for q in market.sabr_quotes), schemas["PR_SABR_QUOTE"])
        )
        with frames.serving():
            result = _run(frames, plan, pricing_dir=pricing_dir)
    finally:
        frames.close()
    return {
        (str(r["scenarioId"]), str(r["quoteId"])): (
            float(r["vol"]),
            {"alpha": float(r["dAlpha"]), "rho": float(r["dRho"]), "nu": float(r["dNu"])},
        )
        for r in result
    }


def run_pure_portfolio_npvs(
    cashflows: Sequence[CashflowRow],
    ois_obs: Sequence[OisObsRow],
    swaptions: Sequence[SwaptionRow],
    swaption_legs: Sequence[SwaptionLegRow],
    market: MarketData,
    *,
    reporting_ccy: str | None = None,
    pricing_dir: Path | None = None,
) -> dict[tuple[str, ...], float]:
    """Evaluate ``pricing::portfolioNpvs()`` (or ``portfolioNpvsInCcy``) over ``ll.Frames``: the database sums the book.

    Returns ``{(model_id, scenario_id, ccy, csa): npv}``, or ``{(model_id, scenario_id, reporting_ccy): npv}`` when a
    reporting currency is given. Python adds nothing up (tenet 2 of the six; review A4, 2026-12-01).
    """
    _validate_market_and_trade_keys(cashflows, market, ois_obs)
    _validate_swaption_keys(swaptions, swaption_legs, market)
    if reporting_ccy is None:
        plan, schemas = _get_plan("portfolio_npvs", _PORTFOLIO_NPVS_QUERY, pricing_dir=pricing_dir)
    else:
        plan, schemas = _get_plan("portfolio_npvs_in_ccy", _PORTFOLIO_NPVS_IN_CCY_QUERY, pricing_dir=pricing_dir)
    frames = ll.Frames()
    try:
        _register_common_tables(frames, schemas, cashflows, market, ois_obs)
        frames.register("PR_SWAPTION", _rows_to_table((s.to_record() for s in swaptions), schemas["PR_SWAPTION"]))
        events = [e for e in (s.to_event_record() for s in swaptions) if e is not None]
        frames.register("PR_EXERCISE_EVENT", _rows_to_table(events, schemas["PR_EXERCISE_EVENT"]))
        frames.register(
            "PR_SWAPTION_LEG", _rows_to_table((l.to_record() for l in swaption_legs), schemas["PR_SWAPTION_LEG"])
        )
        frames.register(
            "MM_VOL_BINDING", _rows_to_table((b.to_record() for b in market.vol_bindings), schemas["MM_VOL_BINDING"])
        )
        frames.register("MM_VOL_POINT", _rows_to_table((v.to_record() for v in market.vol_points), schemas["MM_VOL_POINT"]))
        frames.register(
            "MM_VOL_CLOCK_KNOT",
            _rows_to_table((k.to_record() for k in market.vol_clock_knots), schemas["MM_VOL_CLOCK_KNOT"]),
        )
        frames.register(
            "MM_SABR_POINT", _rows_to_table((v.to_record() for v in market.sabr_points), schemas["MM_SABR_POINT"])
        )
        frames.register("MM_FX_TODAY", _rows_to_table((f.to_record() for f in market.fx_todays), schemas["MM_FX_TODAY"]))
        with frames.serving():
            if reporting_ccy is None:
                result = _run(frames, plan, pricing_dir=pricing_dir)
            else:
                result = _run(frames, plan, {"reportingCcy": normalize_ccy(reporting_ccy)}, pricing_dir=pricing_dir)
    finally:
        frames.close()
    if reporting_ccy is None:
        return {(str(r["modelId"]), str(r["scenarioId"]), str(r["ccy"]), str(r["csa"])): float(r["npv"]) for r in result}
    return {(str(r["modelId"]), str(r["scenarioId"]), str(r["reportingCcy"])): float(r["npv"]) for r in result}
