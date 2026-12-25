# Dates read from a JSON source

2026-12-24. A `Date` or `DateTime` property of a `JsonModelConnection`'s class, alone or in a list, read by both kinds of
connection. Asked of legend-engine with 32 texts, each as a `Date`, a `DateTime`, a list and a `StrictDate`.

| the document writes | legend-engine | lite before | lite now |
|---|---|---|---|
| `2020-01-02T03:04:05-0500`, `...+0100`, also after a minute or a fraction | the instant, in UTC | the offset dropped: a wrong time | the instant, in UTC |
| `...+01:00`, `...-05`, an offset after an hour alone, an offset with a space for the `T` | refused | the offset dropped, or refused | refused by name |
| `.123456789`, any digit past the sixth that is not zero | kept | cut to six digits | refused by name (register: `json-source-date-digits`), on Trino and Snowflake kept |
| nine digits that end in zeros, no offset, `Z`, a day alone | answers | answers; on ClickHouse a date that ends in `Z` was null | the same, on ClickHouse too |

Held on DuckDB, H2 and SQLite (`JsonM2MIntegrationTest`) and on MariaDB, MySQL, Trino, ClickHouse and Postgres
(`DataSourceServersTest`); not run on Snowflake, BigQuery and Databricks.

What was wrong: the text was cast to a date-time, and a cast drops an offset and cuts digits. Now `valuesIn`, the reader of
a document's lists, reads a date too, as `SqlFn.JSON_DATE_TIME`, which every dialect writes (`dialect.JsonDateTime`).

**Not covered:** a date inside an object the document holds (`$src.o.when`), read by the cast still: the smallest case is
`{"o":{"when":"2020-01-02T03:04:05-0500"}}`. A `StrictDate` written with a time is its day as written. `2020`,
`2020-01` and `2020-01-02T03` are refused, where legend-engine answers them. The text of a date is lite's, nine digits.

**Found and left:** a `data:` URL is not percent-decoded: `{"s":"a%20b"}` answers `a%20b` (legend-engine `a b`),
`100%25` answers `100%25` (`100%`), `%C3%A9` answers `%C3%A9` (`é`); a bare `+` stays `+`, where legend-engine reads a
space. Its place is `DataSources.content`; `ServiceTestRunner` writes a test's data into such a URL unencoded.
