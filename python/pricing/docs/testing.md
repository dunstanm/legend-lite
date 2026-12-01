# Testing

| Target | Runs |
| --- | --- |
| `//projects:pricing_test` | the Pure project compiles |
| `//python:pricing_test` | the Python layer on DuckDB through `ll.Frames`; SQL compiled for nine dialects |
| `//core:core_tests_integration`, `_h2`, `_sqlite` | `PricingIntegrationTest` on DuckDB, H2 and SQLite |

Filter the integration lanes with `--test_filter=PricingIntegrationTest`. Postgres, Snowflake, BigQuery, Databricks,
ClickHouse and Trino are compiled only: their SQL is never executed.
