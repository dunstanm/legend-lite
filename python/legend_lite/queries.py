"""A QUERY RUN WHERE ITS ROWS ARE, from Python (docs/designs/2026-12-26-query-from-anywhere.md): planned by the native
library, then run on a session of its own in the database its runtime names. DuckDB, and Postgres and Snowflake by a
connection the caller opens with psycopg or Snowflake's connector, whose own grants say what whoever asks may read; any
other database is refused by name.

    import legend_lite as ll

    ll.run_query(model, "|#I{trades::Trades.TRADE}#->latest()", "trades::OnPostgres",
                 opens=lambda: psycopg.connect("host=lake.example dbname=lake"))
    ll.run_query(model, "|#I{trades::Trades.TRADE}#->latest()", "trades::OnPostgres", server=lite)

Given lite's server (server.py), it is planned and run there instead, on any database the server reaches.
"""

from __future__ import annotations

import contextlib
from collections.abc import Callable
from typing import Any

from . import compiler
from ._plans import PlanParamsRefused
from ._runs import LoadRefused, constant_rows, run_rows
from ._sessions import one_road, session
from .server import LiteServer


def run_query(
    model: str,
    query: str | compiler.Tree,
    runtime: str,
    *,
    opens: Callable[[], Any] | None = None,
    server: LiteServer | None = None,
) -> list[dict[str, Any]]:
    """``query`` of ``model``, Pure text or its tree, run on ``runtime``, a deployment or a runtime: its rows, each by its
    columns' names. A whole number is an ``int`` of any size, a decimal a ``Decimal`` with its digits, a date-time a
    ``datetime`` in UTC with no zone, and a document its JSON.

    ``opens`` opens a session, a connection of its own to the runtime's database as whoever asks, closed when the query has
    ended: DuckDB's, without which the file the model names is opened, psycopg's, or that of Snowflake's connector. A query
    that takes parameters is refused, and so is a pivot whose columns only the data names: write their values into it.
    ``server`` in its place is lite's server, which runs the query as whoever asks it."""
    if server is not None:
        one_road(opens)
        return server.rows_of(model, query, runtime)
    tree = compiler.parse(query) if isinstance(query, str) else query
    planned = compiler.operation("query/plan", {"model": model, "query": tree, "runtime": runtime})["plan"]
    if planned["parameters"]:
        names = ", ".join(f"'{p['name']}'" for p in planned["parameters"])
        raise PlanParamsRefused(f"the query takes {names}, and this binds no value: write each into the query")
    if (held := constant_rows(planned)) is not None:
        return held
    plan = compiler.read_plan_data(planned)
    if plan.on is None or plan.on.connection is None or plan.on.loads:
        raise LoadRefused(f"{runtime} names no database that holds its rows already, and a query runs on one")
    with contextlib.closing(session(plan.on.connection, opens, query=True)) as database:
        return run_rows(plan, plan.on.session, database)
