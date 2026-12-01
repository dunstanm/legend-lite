# Testing

| Target | Runs |
| --- | --- |
| `//projects:pricing_test` | the Pure project compiles |
| `//python:pricing_test` | the Python layer on DuckDB through `ll.Frames`; SQL compiled for nine dialects |
| `//core:core_tests_integration`, `_h2`, `_sqlite` | `PricingIntegrationTest` on DuckDB, H2 and SQLite |

Filter the integration lanes with `--test_filter=PricingIntegrationTest`. Postgres, Snowflake, BigQuery, Databricks,
ClickHouse and Trino are compiled only: their SQL is never executed.

On H2 the lane runs every pricing test of slices 2a to 2g.
Until 2026-12-04 every pricing test from slice 2d was on that floor; measured again that day, the tests of slices 2d
to 2g pass there and their lines went.
The SQL size pin is one per database, H2's the largest.

`python/tests/oracle.py` is test-only; the same syntax-tree check keeps runtime modules from importing it.
