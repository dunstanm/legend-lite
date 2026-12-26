"""A query from Python on its runtime's own database (legend_lite/queries.py), held to the values that every runner of one
answers alike (engine-client/test/fixtures/typed-answers.json): on DuckDB here, on a Postgres server
(test_queries_postgres.py) and on a Snowflake account (test_deployment_snowflake_live.py)."""

import datetime
import json
import os
import tempfile
import unittest
from decimal import Decimal
from pathlib import Path

import duckdb

import legend_lite as ll
from legend_lite import _planned, _types

TYPED = json.loads(Path(os.environ["LEGEND_LITE_TYPED_ANSWERS"]).read_text(encoding="utf-8"))
RUNTIME = TYPED["runtime"]
VARIANT = "meta::pure::metamodel::variant::Variant"
TABLE = """###Relational
Database t::DB ( Table T ( ID BIGINT PRIMARY KEY, S VARCHAR(20) ) )
###Connection
RelationalDatabaseConnection t::On { store: t::DB; {CONNECTION} }
###Mapping
Mapping t::M ( )
###Runtime
Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ db: t::On ] ]; }
"""


def value(column_type, text):
    """The Python value that ``text`` says, of a column of ``column_type``."""
    if text is None or _types.is_string(column_type):
        return text
    if column_type == "StrictTime":
        return datetime.time.fromisoformat(text)
    if _types.is_strict_date(column_type):
        return datetime.date.fromisoformat(text)
    if _types.is_date_time(column_type):
        return datetime.datetime.fromisoformat(text)
    if _types.is_boolean(column_type):
        return text == "true"
    return (int if _types.is_integer(column_type) else Decimal if _types.is_decimal(column_type) else float)(text)


class TheValues(unittest.TestCase):
    """What every database answers, for the test case of each."""

    def said(self, connection, opens=None, **road):
        """Each case's rows as they were answered and as they should be, written alike: a type beside each value (a
        decimal's digits and a NaN are in its text), and a document by what it holds."""
        for case in TYPED["cases"]:
            with self.subTest(case["name"]):
                rows = ll.run_query(
                    TYPED["model"].replace("{CONNECTION}", connection), case["query"], RUNTIME, opens=opens, **road
                )
                names, types = zip(*case["columns"], strict=True)
                self.assertEqual([list(row) for row in rows], [list(names)] * len(case["rows"]))
                for row, its in zip(rows, case["rows"], strict=True):
                    for column_type, answered, text in zip(types, row.values(), its, strict=True):
                        if column_type == VARIANT:
                            self.assertEqual(json.loads(answered), json.loads(text))
                        else:
                            self.assertEqual(repr(answered), repr(value(column_type, text)))


class OnDuckDb(TheValues):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name, "lake.duckdb")
        self.connection = f"type: DuckDB; specification: DuckDB {{ path: '{self.path.as_posix()}'; }}; auth: Test;"

    def made(self):
        """The model's file, a row in its table."""
        with duckdb.connect(self.path, config={**_planned.FIXED_SETTINGS}) as c:
            c.execute("CREATE TABLE T (ID BIGINT PRIMARY KEY, S VARCHAR); INSERT INTO T VALUES (1, 'a'), (2, 'b')")

    def test_each_value_is_the_one_every_runner_answers(self):
        self.said("type: DuckDB; specification: DuckDB { }; auth: Test;", None)

    def test_the_models_file_is_opened_to_be_read_alone_or_the_callers_own_connection(self):
        model = TABLE.replace("{CONNECTION}", self.connection)
        query = "|#>{t::DB.T}#->filter(r|$r.ID > 1)"
        with self.assertRaisesRegex(Exception, "database does not exist"):
            ll.run_query(model, query, "t::RT")
        self.assertFalse(self.path.exists(), "a query makes no database")
        self.made()
        self.assertEqual(ll.run_query(model, query, "t::RT"), [{"ID": 2, "S": "b"}])
        self.assertEqual(ll.run_query(model, ll.parse(query), "t::RT"), [{"ID": 2, "S": "b"}])
        opened = []

        def opens():
            opened.append(duckdb.connect(config={**_planned.FIXED_SETTINGS}))
            opened[-1].execute("CREATE TABLE T AS SELECT 7 AS ID, 'mine' AS S")
            return opened[-1]

        self.assertEqual(ll.run_query(model, query, "t::RT", opens=opens), [{"ID": 7, "S": "mine"}])
        with self.assertRaisesRegex(duckdb.Error, "closed"):
            opened[0].execute("SELECT 1")
        with self.assertRaisesRegex(ValueError, "projection_pullup"):
            ll.run_query(model, query, "t::RT", opens=duckdb.connect)

    def test_what_is_not_run_is_refused_by_name(self):
        def refused(query, words, connection=self.connection):
            with self.assertRaisesRegex(ValueError, words):
                ll.run_query(
                    TABLE.replace("{CONNECTION}", connection), query, "t::RT", opens=lambda: self.fail("opened")
                )

        refused("{n: Integer[1], s: String[1]|$n + $s->length()}", "^the query takes 'n', 's', and this binds no value")
        refused("|#>{t::DB.T}#->pivot(~[S], ~[n: x|$x.ID : y|$y->sum()])", "a pivot whose columns only the data names")
        bigquery = (
            "specification: BigQuery { projectId: 'p'; defaultDataset: 'd'; }; auth: GCPApplicationDefaultCredentials;"
        )
        refused("|1 + 1", "a query on a BigQuery database is not run from Python yet", f"type: BigQuery; {bigquery}")


if __name__ == "__main__":
    unittest.main()
