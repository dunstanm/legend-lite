"""A LOAD, A REFRESH AND A DEPLOY, from Python (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md): each planned by
the native library, the plan the server's `load`, `refresh` and `deploy` commands run, then run on a session of its own in
the deployment's database, all of it or nothing. The plan holds all the SQL: this opens the session and hands it the
files. DuckDB, and Postgres and Snowflake by a connection the caller opens with psycopg or Snowflake's connector; any other
database is refused by name.

    import legend_lite as ll

    ll.load(model, "trades::OnDuckDb", "trades::Trades", {"TRADES": "trades.csv"}, request="eod-2026-12-22")
    ll.refresh(model, "trades::OnDuckDb", "trades::Views")
    ll.deploy(model, "trades::OnDuckDb")
    ll.deploy(model, "trades::OnPostgres", opens=lambda: psycopg.connect("host=lake.example dbname=lake"))
"""

from __future__ import annotations

import contextlib
import hashlib
import os
from collections.abc import Callable, Iterable, Mapping
from pathlib import Path
from typing import Any

from . import _host, compiler
from ._extra import require_duckdb
from ._planned import Database, Postgres, Snowflake, connect
from ._runs import LoadRefused, command_connection, run_command

Rows = list[dict[str, Any]]


def load(
    model: str,
    deployment: str,
    ingest: str,
    files: Mapping[str, str | os.PathLike[str]] | None = None,
    *,
    addresses: Mapping[str, str] | None = None,
    request: str | None = None,
    may_be_empty: Iterable[str] = (),
    opens: Callable[[], Any] | None = None,
) -> Rows:
    """A delivery of ``ingest`` landed as its next batch: ``files``, each of its datasets' file by its path, or in its place
    ``addresses``, by the address Snowflake reads one at itself, such as ``@LANDING/2026-12-22/fills.csv``. A row for each
    dataset: the batch it is, whether it had landed already, how many rows came and how many were added, changed or ended.

    ``request`` is the delivery's id: one that has landed lands nothing again, and is refused with other files. It is made
    of the files' SHA-256 unless said, and must be said where one is named by its address. ``may_be_empty``: the datasets
    whose snapshot may have no rows. ``opens`` opens the session, a connection of its own to the deployment's database as
    whoever loads, closed when the load ends: DuckDB's, without which the file the model names is opened, psycopg's, or that
    of Snowflake's connector."""
    held = {dataset: Path(path) for dataset, path in (files or {}).items()}
    said = [{"dataset": dataset, "name": path.name, **_measured(path)} for dataset, path in held.items()]
    there = [{"dataset": dataset, "address": address} for dataset, address in (addresses or {}).items()]
    asked: dict[str, Any] = {"ingest": ingest, "files": [*said, *there], "mayBeEmpty": list(may_be_empty)}
    if request is not None:
        asked["request"] = request
    by_digest = {file["digest"]: held[file["dataset"]] for file in said}
    return _run(model, deployment, {"load": asked}, by_digest, opens)


def refresh(
    model: str,
    deployment: str,
    ingest: str,
    *,
    may_be_empty: Iterable[str] = (),
    opens: Callable[[], Any] | None = None,
) -> Rows:
    """``ingest``'s materialized views worked out from what has landed, their new rows its next batch: a row for each view,
    as a load answers one for each dataset. Nothing lands where nothing they read has changed."""
    asked = {"ingest": ingest, "mayBeEmpty": list(may_be_empty)}
    return _run(model, deployment, {"refresh": asked}, {}, opens)


def deploy(model: str, deployment: str, *, opens: Callable[[], Any] | None = None) -> Rows:
    """``deployment``'s access points made views of its database, or functions where they take parameters, for any tool
    that speaks SQL: a row for each."""
    return _run(model, deployment, {"deploy": {}}, {}, opens)


def _run(
    model: str,
    deployment: str,
    command: dict[str, Any],
    files: Mapping[str, Path],
    opens: Callable[[], Any] | None,
) -> Rows:
    plan = compiler.command_plan(model, deployment, command)
    connection = command_connection(plan)
    database_type = connection["databaseType"]
    session = _SESSIONS.get(database_type)
    if session is None:
        raise LoadRefused(
            f"a deployment on a {database_type} database is not run from Python yet: the server's"
            " load, refresh and deploy commands run it"
        )
    with contextlib.closing(session(connection["specification"], opens)) as database:
        return run_command(plan, database, files, compiler.file_lines(database_type))


def _on_duckdb(at: dict[str, Any], opens: Callable[[], Any] | None) -> Database:
    """The command's own session: the model's DuckDB file opened, or the connection ``opens`` answers, refused unless its
    database holds the setting every one lite opens has (DuckDB 2's projection_pullup off: it loses rows)."""
    if opens is None:
        require_duckdb()
        return connect(at["path"])
    database = Database(opens())
    if _host.count(database, {"op": "databaseSetupHeld"}) == 0:
        database.close()
        raise ValueError(
            "this DuckDB connection's database lacks a setting lite needs: DuckDB 2's projection_pullup optimizer loses"
            f" rows of queries lite writes. Run `{'; '.join(_host.statements({'op': 'databaseSetup'}))}` on it first"
        )
    return database


def _on_postgres(at: dict[str, Any], opens: Callable[[], Any] | None) -> Database:
    """The command's own session: the psycopg connection ``opens`` answers. Lite holds no password, so it opens none."""
    if opens is None:
        raise ValueError(
            "a deployment on Postgres runs on a connection its caller opens, as whoever runs the command:"
            f" opens=lambda: psycopg.connect(host={at['host']!r}, port={at['port']}, dbname={at['database']!r})"
        )
    import psycopg

    opened = opens()
    if not isinstance(opened, psycopg.Connection):
        raise TypeError(
            f"a deployment on Postgres runs on a psycopg.Connection (psycopg 3), and opens answered a {type(opened).__name__}"
        )
    if opened.info.transaction_status != psycopg.pq.TransactionStatus.IDLE:
        opened.close()
        raise ValueError(
            "this Postgres connection is in a transaction already, and a command is one of its own: hand in a new"
            " connection, or one whose work is committed"
        )
    if opened.info.encoding != "utf-8":
        opened.close()
        raise ValueError(
            f"this Postgres connection's text is {opened.info.encoding}, and a load's file is sent as it is, in UTF-8:"
            " open it with client_encoding='utf8'"
        )
    return Postgres(opened)


def _on_snowflake(at: dict[str, Any], opens: Callable[[], Any] | None) -> Database:
    """The command's own session: the connection of Snowflake's connector that ``opens`` answers. Lite holds no key, so it
    opens none."""
    if opens is None:
        raise ValueError(
            "a deployment on Snowflake runs on a connection its caller opens, as whoever runs the command:"
            f" opens=lambda: snowflake.connector.connect(database={at['databaseName']!r},"
            f" warehouse={at['warehouseName']!r}, account=..., user=...)"
        )
    from snowflake.connector import SnowflakeConnection

    opened = opens()
    if not isinstance(opened, SnowflakeConnection):
        raise TypeError(
            "a deployment on Snowflake runs on a snowflake.connector.SnowflakeConnection, and opens answered a"
            f" {type(opened).__name__}"
        )
    return Snowflake(opened, compiler.file_parts())


# what opens a command's session, by its database: the place the model names, and the caller's own function
_SESSIONS: dict[str, Callable[[dict[str, Any], Callable[[], Any] | None], Database]] = {
    "DuckDB": _on_duckdb,
    "Postgres": _on_postgres,
    "Snowflake": _on_snowflake,
}


def _measured(path: Path) -> dict[str, Any]:
    """A file's size and SHA-256, which its plan names it by."""
    with path.open("rb") as given:
        digest = hashlib.file_digest(given, "sha256").hexdigest()
        return {"size": given.tell(), "digest": digest}
