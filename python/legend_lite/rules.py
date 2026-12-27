"""A DATA QUALITY RULE CHECKED, from Python (docs/designs/2026-12-24-data-quality-rules.md): how many rows break each of its
validations, and as many of those rows as are asked for. A rule is a query as any other, which ``run_query`` runs: on
DuckDB, on Postgres and Snowflake by a connection the caller opens, or by lite's server.

    import legend_lite as ll

    for each in ll.check_rule(model, "trades::TradeRules", "trades::OnDuckDb", rows=10):
        print(each["rule"], each["breaks"], each["rows"])
    ll.check_rule(model, "trades::TradeRules", "trades::OnPostgres",
                  opens=lambda: psycopg.connect("host=lake.example dbname=lake"))
    ll.check_rule(model, "trades::TradeRules", "trades::OnPostgres", server=lite)
"""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from . import compiler
from .queries import run_query
from .server import LiteServer


def check_rule(
    model: str,
    rule: str,
    deployment: str | None = None,
    *,
    rows: int = 0,
    opens: Callable[[], Any] | None = None,
    server: LiteServer | None = None,
) -> list[dict[str, Any]]:
    """What breaks ``rule``, a data quality rule of ``model``: for each of its validations, as they are written, its name
    (``rule``), how many rows break it (``breaks``), and up to ``rows`` of them (``rows``). A row is what the validation shows,
    by its columns' names, the validation's name (``DQ_RULE_NAME``), and an id that is the same whenever the rule is checked
    (``DQ_LOGICAL_DEFECT_ID``).

    ``deployment`` is the one that holds what the rule's query reads. A rule whose query says where it runs
    (``->from(...)``) is given none. ``opens`` and ``server`` are ``run_query``'s."""
    asked: dict[str, Any] = {"model": model, "rule": rule, "rows": rows}
    if deployment is not None:
        asked["deployment"] = deployment
    said = compiler.operation("rule/query", asked) if server is None else server.rule_query(asked)
    found: dict[str, dict[str, Any]] = {name: {"rule": name, "breaks": 0, "rows": []} for name in said["rules"]}
    for row in run_query(model, said["query"], said["runtime"], opens=opens, server=server):
        its = found[row["DQ_RULE_NAME"]]
        its["breaks"] = row.pop("DEFECT_COUNT")
        if rows:
            its["rows"].append(row)
    return list(found.values())
