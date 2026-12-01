# Testing

| Target | Runs |
| --- | --- |
| `//projects:pricing_test` | the Pure project compiles |
| `//python:pricing_test` | the Python layer on DuckDB through `ll.Frames`; SQL compiled for nine dialects |
| `//core:core_tests_integration`, `_h2`, `_sqlite` | `PricingIntegrationTest` on DuckDB, H2 and SQLite |

Filter the integration lanes with `--test_filter=PricingIntegrationTest`. Postgres, Snowflake, BigQuery, Databricks,
ClickHouse and Trino are compiled only: their SQL is never executed.

On H2 the lane runs every pricing test of slices 2a to 2g. Its heap is 2 GB from slice 2f (512 MB before): the reporting-currency test's query plans in 1.6 GB
live on H2, which parses and plans a derived table again for every candidate plan of the level above it.
The swaption test of slice 3a and the SABR test of slice 3b are on H2's floor (`core/src/test/resources/lanes/h2.txt`, not run): the
query nests the cashflow query deeper and exhausts an 8 GB heap in H2's planner, for the same cause (measured
2026-12-04). They pass on DuckDB and SQLite.
Until 2026-12-04 every pricing test from slice 2d was on that floor; measured again that day, the tests of slices 2d
to 2g pass there and their lines went.
The SQL size pin is one per database, H2's the largest.

`python/tests/oracle.py` is test-only; the same syntax-tree check keeps runtime modules from importing it.

`python/tests/options_ref.py` holds the option formulas the tests compare against.

`python/tests/sabr_ref.py` holds the SABR formula the tests compare against.
