"""A load, a refresh and a deploy from Python (legend_lite/deployment.py), held to the runners' shared cases
(engine-client/test/fixtures/deployment-cases.json, docs/designs/2026-12-25-load-and-refresh-from-anywhere.md): what
Java's runner and the page's answer for the same commands (//core:deployment_cases_test,
//engine-client:deployment_cases_test), each case on a DuckDB file of its own."""

import base64
import contextlib
import json
import os
import tempfile
import threading
import unittest
from pathlib import Path

import duckdb

import legend_lite as ll
from legend_lite import _planned, _runs, compiler

FIXTURE = json.loads(Path(os.environ["LEGEND_LITE_DEPLOYMENT_CASES"]).read_text(encoding="utf-8"))
DEPLOYMENT = FIXTURE["deployment"]
TWO = "ID,SYMBOL,QTY,PX,AT\na,AAPL,10,190.25,\nb,MSFT,5,,\n"
# what every database lite opens is opened with
SETTINGS: dict[str, str | bool | int | float | list[str]] = {**_planned.FIXED_SETTINGS}


class OnAFile(unittest.TestCase):
    """A case with a folder of its own: its database, and the files delivered to it."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.deliveries = 0

    def model(self, database="history.duckdb"):
        path = (self.folder / database).as_posix()
        return FIXTURE["model"].replace(
            "{CONNECTION}", f"type: DuckDB; specification: DuckDB {{ path: '{path}'; }}; auth: Test;"
        )

    def held(self, sql):
        """What the database holds, asked on a connection of the test's own."""
        with contextlib.closing(duckdb.connect(self.folder / "history.duckdb", config=SETTINGS)) as c:
            return [list(row) for row in c.execute(sql).fetchall()]

    def delivered(self, name, content):
        self.deliveries += 1
        folder = self.folder / f"delivery{self.deliveries}"
        folder.mkdir()
        path = folder / name
        path.write_bytes(content if isinstance(content, bytes) else content.encode())
        return path


class TheSharedCases(OnAFile):
    def answer(self, command):
        """The command given to Python as a program gives it: its rows, each its cells in order."""
        model = self.model()
        kind, asked = next(iter(command.items()))
        if kind == "deploy":
            rows = ll.deploy(model, DEPLOYMENT)
        elif kind == "refresh":
            ignored = asked.get("barrier") == "ignore"
            rows = ll.refresh(
                model, DEPLOYMENT, asked["ingest"], attributes=asked.get("attributes"), ignore_barrier=ignored
            )
        else:
            files = {
                f["dataset"]: self.delivered(f["name"], f.get("text") or base64.b64decode(f["base64"]))
                for f in asked["files"]
            }
            handed = {f["dataset"]: f["handed"] for f in asked["files"] if "handed" in f}
            more = {"request": asked["request"], "may_be_empty": asked.get("mayBeEmpty", [])}
            more["attributes"] = asked.get("attributes")
            rows = (
                self.handed(model, asked, files, handed)
                if handed
                else ll.load(model, DEPLOYMENT, asked["ingest"], files, **more)
            )
        return [list(row.values()) for row in rows]

    def handed(self, model, asked, files, handed):
        """A run handed another file than its plan names: the door plans what it hands, so its two halves are apart."""
        from legend_lite import deployment

        said = [{"dataset": d, "name": p.name, **deployment._measured(p)} for d, p in files.items()]
        plan, _ = compiler.command_plan(
            model, DEPLOYMENT, {"load": {"ingest": asked["ingest"], "files": said, "request": asked["request"]}}
        )
        others = {f["digest"]: self.delivered(f["name"], handed[f["dataset"]]) for f in said}
        with contextlib.closing(_planned.connect(str(self.folder / "history.duckdb"))) as database:
            return _runs.run_command(plan, database, others)

    def landed(self, step, says):
        """What the step's run has landed, its own rows and then each refresh's; one that ends as failed says so, and why
        each that is not refreshed is not."""
        refused = {each.get("name"): each["refused"] for each in step.get("next", []) if "refused" in each}
        self.assertEqual(step.get("failed", False), bool(refused), says)
        if not refused:
            return self.answer(step["command"])
        with self.assertRaises(ll.NotRefreshed) as raised:
            self.answer(step["command"])
        ended = raised.exception
        self.assertEqual(list(ended.failed), [name for name in refused if name is not None], says)
        for name, words in refused.items():
            self.assertIn(words, str(ended) if name is None else ended.failed[name], says)
        return [list(row.values()) for row in ended.rows]

    def test_python_answers_each_case_as_javas_runner_does(self):
        self.assertGreater(len(FIXTURE["cases"]), 0)
        for case in FIXTURE["cases"]:
            with self.subTest(case["name"]):
                (self.folder / "history.duckdb").unlink(missing_ok=True)
                for step in case["steps"]:
                    says = f"{case['name']} -- {step['says']}"
                    if "refused" in step:
                        with self.assertRaises(Exception) as refused:
                            self.answer(step["command"])
                        self.assertIn(step["refused"], str(refused.exception), says)
                    else:
                        followed = [row for each in step.get("next", []) for row in each.get("answer", [])]
                        self.assertEqual(self.landed(step, says), step["answer"] + followed, says)
                    for table in step["tables"]:
                        self.assertEqual(self.held(table["sql"]), table["rows"], says)


class ALoad(OnAFile):
    def load(self, model=None, **more):
        files = {"TRADE": self.delivered("trades[2026].csv", TWO)}
        return ll.load(model or self.model(), DEPLOYMENT, "feed::Trades", files, **more)

    def test_each_row_is_by_its_columns_names_and_an_id_is_made_where_none_is_said(self):
        landed = {"dataset": "TRADE", "batch": 1, "already_landed": False, "incoming": 2, "inserted": 2}
        self.assertEqual(self.load(), [{**landed, "updated": 0, "terminated": 0}])
        self.assertEqual(self.load(), [{**landed, "already_landed": True, "updated": 0, "terminated": 0}])

    def test_the_session_a_program_opens_is_its_loads_alone_and_closed(self):
        opened = []

        def opens():
            opened.append(duckdb.connect(self.folder / "own.duckdb", config=SETTINGS))
            return opened[-1]

        self.assertEqual(self.load(opens=opens)[0]["inserted"], 2)
        with self.assertRaisesRegex(duckdb.ConnectionException, "closed"):
            opened[0].execute("SELECT 1")
        self.assertFalse((self.folder / "history.duckdb").exists(), "the file the model names is not opened")

    def test_a_session_whose_database_would_lose_rows_is_refused(self):
        with self.assertRaisesRegex(ValueError, "SET disabled_optimizers = 'projection_pullup'"):
            self.load(opens=duckdb.connect)

    def test_what_python_does_not_run_is_refused_by_name_and_nothing_is_written(self):
        csv = "CSV(parseHeader=true, quoteCharacter='\"')"
        self.assertIn(csv, self.model())
        for format_, why in (
            ("CSV(quoteCharacter='\"', escapeCharacter='\\\\', parseHeader=true)", "names an escape character"),
            ("CSV(quoteCharacter='\"', headerRowsToSkipCount=2)", "leaves lines out at its top"),
        ):
            with self.assertRaisesRegex(
                _runs.LoadRefused, rf"trades\[2026\]\.csv': its format {why}.*the load command"
            ):
                self.load(self.model().replace(csv, format_, 1))
        server = FIXTURE["model"].replace("Delta<Parquet>", f"Delta<{csv}>")
        server = server.replace(
            "{CONNECTION}",
            "type: Postgres; specification: Static { name: 'd'; host: 'h'; port: 5432; }; auth: UserNamePassword"
            " { baseVaultReference: 'B_'; userNameVaultReference: 'U'; passwordVaultReference: 'P'; };",
        )
        with self.assertRaisesRegex(
            _runs.LoadRefused, "a deployment on a Postgres database is not run from Python yet"
        ):
            self.load(server)
        self.assertEqual(self.held("SELECT table_name FROM information_schema.tables"), [])

    def test_two_loads_at_once_both_land(self):
        # both add a batch to one ingest: DuckDB refuses the later of the two, and Python runs it again
        self.load()
        shared = duckdb.connect(self.folder / "history.duckdb", config=SETTINGS)
        self.addCleanup(shared.close)
        start, landed, failed = threading.Barrier(4), [], []

        def one(n):
            path = self.delivered(f"more{n}.csv", f"ID,SYMBOL,QTY,PX,AT\nn{n},AAPL,1,,\n")
            start.wait()
            try:
                landed.extend(ll.load(self.model(), DEPLOYMENT, "feed::Trades", {"TRADE": path}, opens=shared.cursor))
            except Exception as e:  # noqa: BLE001 -- shown below
                failed.append(e)

        threads = [threading.Thread(target=one, args=(n,)) for n in range(4)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(failed, [])
        self.assertEqual(sorted(row["batch"] for row in landed), [2, 3, 4, 5])


if __name__ == "__main__":
    unittest.main()
