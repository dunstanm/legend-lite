"""A LOAD, A REFRESH AND A DEPLOY, from Python (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md): each planned by
the native library, the plan the server's `load`, `refresh` and `deploy` commands run, then run on a session of its own in
the deployment's database, all of it or nothing. The plan holds all the SQL: this opens the session and hands it the
files. DuckDB for now; any other database is refused by name.

    import legend_lite as ll

    ll.load(model, "trades::OnDuckDb", "trades::Trades", {"TRADES": "trades.csv"}, request="eod-2026-12-22")
    ll.refresh(model, "trades::OnDuckDb", "trades::Views")
    ll.deploy(model, "trades::OnDuckDb")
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
from ._planned import Database, connect
from ._runs import LoadRefused, command_connection, run_command

Rows = list[dict[str, Any]]


def load(
    model: str,
    deployment: str,
    ingest: str,
    files: Mapping[str, str | os.PathLike[str]],
    *,
    request: str | None = None,
    may_be_empty: Iterable[str] = (),
    opens: Callable[[], Any] | None = None,
) -> Rows:
    """A delivery of ``ingest`` landed as its next batch: ``files``, each of its datasets' file by its path. A row for each
    dataset: the batch it is, whether it had landed already, how many rows came and how many were added, changed or ended.

    ``request`` is the delivery's id: one that has landed lands nothing again, and is refused with other files. It is made
    of the files' SHA-256 unless said. ``may_be_empty``: the datasets whose snapshot may have no rows. ``opens`` opens the
    session, a DuckDB connection of its own, closed when the load ends; without it, the file the model names is opened."""
    held = {dataset: Path(path) for dataset, path in files.items()}
    said = [{"dataset": dataset, "name": path.name, **_measured(path)} for dataset, path in held.items()]
    asked: dict[str, Any] = {"ingest": ingest, "files": said, "mayBeEmpty": list(may_be_empty)}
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
    if connection["databaseType"] != "DuckDB":
        raise LoadRefused(
            f"a deployment on a {connection['databaseType']} database is not run from Python yet: the server's"
            " load, refresh and deploy commands run it"
        )
    with contextlib.closing(_session(connection["specification"]["path"], opens)) as database:
        return run_command(plan, database, files, compiler.file_lines(connection["databaseType"]))


def _session(path: str, opens: Callable[[], Any] | None) -> Database:
    """The command's own session: the model's DuckDB file opened, or the connection ``opens`` answers, refused unless its
    database holds the setting every one lite opens has (DuckDB 2's projection_pullup off: it loses rows)."""
    if opens is None:
        require_duckdb()
        return connect(path)
    database = Database(opens())
    if _host.count(database, {"op": "databaseSetupHeld"}) == 0:
        database.close()
        raise ValueError(
            "this DuckDB connection's database lacks a setting lite needs: DuckDB 2's projection_pullup optimizer loses"
            f" rows of queries lite writes. Run `{'; '.join(_host.statements({'op': 'databaseSetup'}))}` on it first"
        )
    return database


def _measured(path: Path) -> dict[str, Any]:
    """A file's size and SHA-256, which its plan names it by."""
    with path.open("rb") as given:
        digest = hashlib.file_digest(given, "sha256").hexdigest()
        return {"size": given.tell(), "digest": digest}
