"""THE SESSION A PLAN RUNS ON, opened for one run and closed after it, for the doors of a deployment's commands
(deployment.py) and of a query (queries.py): the database the model names. A DuckDB file is opened by its path, or by the
caller. A connection to Postgres or to Snowflake is the caller's own, opened with psycopg or Snowflake's connector, as
whoever runs it, and so is a DuckDB one signed in to a catalog of Iceberg tables: lite holds no password and no key. Any
other database is refused by name."""

from __future__ import annotations

from collections.abc import Callable
from typing import Any

from . import _host, _runs, compiler
from ._extra import require_duckdb
from ._planned import Database, Postgres, Snowflake, connect
from ._runs import LoadRefused


def one_road(opens: Callable[[], Any] | None) -> None:
    """Refused where a run is given lite's server and a connection of its own too."""
    if opens is not None:
        raise ValueError(
            "a run goes through lite's server (server=) or on a connection its caller opens (opens=): give one"
        )


def session(connection: dict[str, Any], opens: Callable[[], Any] | None, *, query: bool = False) -> Database:
    """A session on ``connection``, as a plan names it, for a deployment's command or for a ``query``."""
    kind, at = connection["databaseType"], connection["specification"]
    catalogs = connection.get("catalogs", [])
    if kind == "DuckDB":
        return _in_catalogs(at, catalogs, opens, query) if catalogs else _on_duckdb(at, opens, query)
    if catalogs:
        raise LoadRefused(f"tables in a catalog are reached from Python on DuckDB, and not on {kind}")
    if kind == "Postgres":
        return _on_postgres(at, opens, "a query" if query else "a command")
    if kind == "Snowflake":
        return _on_snowflake(at, opens, "a query" if query else "a command")
    if query:
        raise LoadRefused(f"a query on a {kind} database is not run from Python yet: lite's server runs it")
    raise LoadRefused(
        f"a deployment on a {kind} database is not run from Python yet: the server's"
        " load, refresh and deploy commands run it"
    )


def _on_duckdb(at: dict[str, Any], opens: Callable[[], Any] | None, query: bool) -> Database:
    """The model's DuckDB file opened, for a query to be read alone, so that many may at once and none is made where there
    is no such file; or the connection ``opens`` answers, refused unless its database holds the setting every one lite opens
    has (DuckDB 2's projection_pullup off: it loses rows)."""
    if opens is None:
        require_duckdb()
        if query:
            return connect(at.get("path"), read_only="path" in at)
        return connect(at["path"])
    database = Database(opens())
    if _host.count(database, {"op": "databaseSetupHeld"}) == 0:
        database.close()
        raise ValueError(
            "this DuckDB connection's database lacks a setting lite needs: DuckDB 2's projection_pullup optimizer loses"
            f" rows of queries lite writes. Run `{'; '.join(_host.statements({'op': 'databaseSetup'}))}` on it first"
        )
    return database


def _in_catalogs(
    at: dict[str, Any], catalogs: list[dict[str, Any]], opens: Callable[[], Any] | None, query: bool
) -> Database:
    """The DuckDB connection ``opens`` answers, refused unless it has each of the ``catalogs`` that a plan's tables are in
    attached, by the name the plan calls it."""
    if opens is None:
        raise ValueError(
            f"{'a query' if query else 'a command'} on tables in a catalog runs on a DuckDB connection its caller opens"
            f" (opens=), to {at.get('path', ':memory:')!r}, signed in as whoever runs it."
            + "".join(map(_how_to_sign_in, catalogs))
        )
    database = _on_duckdb(at, opens, query)
    try:
        there = {name.lower(): what for name, *what in _runs.attached(database)}
        for catalog in catalogs:
            if (held := there.get(catalog["name"].lower())) is None:
                raise ValueError(
                    f"this DuckDB connection has no catalog attached as {catalog['name']}." + _how_to_sign_in(catalog)
                )
            kind, warehouse, uri = held
            if (kind, warehouse, _end(uri or "")) != ("iceberg", catalog["warehouse"], _end(catalog["uri"])):
                raise ValueError(
                    f"this DuckDB connection has something else attached as {catalog['name']} than the model's catalog,"
                    f" {catalog['warehouse']} at {catalog['uri']}"
                )
    except BaseException:
        database.close()
        raise
    return database


def _how_to_sign_in(catalog: dict[str, Any]) -> str:
    """The two statements that sign a DuckDB connection in to ``catalog``, a line each, as Java's binding writes them
    (DuckDatabase.attach): the first binds the id and the secret, told by the names the model gives them."""
    named, at = '"' + catalog["name"].replace('"', '""') + '"', _end(catalog["uri"])
    signs_in = catalog["authentication"]
    base = signs_in.get("baseVaultReference") or ""
    who = f"{base}{signs_in['userNameVaultReference']} and {base}{signs_in['passwordVaultReference']}"
    secret = (
        f"CREATE OR REPLACE TEMPORARY SECRET {named} (TYPE iceberg, CLIENT_ID ?, CLIENT_SECRET ?,"
        f" OAUTH2_SERVER_URI {_text(at + '/v1/oauth/tokens')}, OAUTH2_SCOPE 'PRINCIPAL_ROLE:ALL')"
    )
    attach = f"ATTACH IF NOT EXISTS {_text(catalog['warehouse'])} AS {named} (TYPE iceberg, SECRET {named}, ENDPOINT {_text(at)})"
    return (
        f" Run these two on it, the first with the values of {who} handed over for its two ?:"
        f"\n    {secret}\n    {attach}"
    )


def _end(uri: str) -> str:
    return uri.rstrip("/")


def _text(value: str) -> str:
    return "'" + value.replace("'", "''") + "'"


def _on_postgres(at: dict[str, Any], opens: Callable[[], Any] | None, what: str) -> Database:
    """The psycopg connection ``opens`` answers."""
    if opens is None:
        raise ValueError(
            f"{what} on Postgres runs on a connection its caller opens, as whoever runs it:"
            f" opens=lambda: psycopg.connect(host={at['host']!r}, port={at['port']}, dbname={at['database']!r})"
        )
    import psycopg

    opened = opens()
    if not isinstance(opened, psycopg.Connection):
        raise TypeError(
            f"{what} on Postgres runs on a psycopg.Connection (psycopg 3), and opens answered a {type(opened).__name__}"
        )
    if opened.info.transaction_status != psycopg.pq.TransactionStatus.IDLE:
        opened.close()
        raise ValueError(
            f"this Postgres connection is in a transaction already, and {what} is one of its own: hand in a new"
            " connection, or one whose work is committed"
        )
    if opened.info.encoding != "utf-8":
        opened.close()
        raise ValueError(
            f"this Postgres connection's text is {opened.info.encoding}, and lite's is UTF-8:"
            " open it with client_encoding='utf8'"
        )
    return Postgres(opened)


def _on_snowflake(at: dict[str, Any], opens: Callable[[], Any] | None, what: str) -> Database:
    """The connection of Snowflake's connector that ``opens`` answers."""
    if opens is None:
        raise ValueError(
            f"{what} on Snowflake runs on a connection its caller opens, as whoever runs it:"
            f" opens=lambda: snowflake.connector.connect(database={at['databaseName']!r},"
            f" warehouse={at['warehouseName']!r}, account=..., user=...)"
        )
    from snowflake.connector import SnowflakeConnection

    opened = opens()
    if not isinstance(opened, SnowflakeConnection):
        raise TypeError(
            f"{what} on Snowflake runs on a snowflake.connector.SnowflakeConnection, and opens answered a"
            f" {type(opened).__name__}"
        )
    return Snowflake(opened, compiler.file_parts())
