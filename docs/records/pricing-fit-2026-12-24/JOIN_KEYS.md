# Join keys: one name string, integers, or several columns (measured 2026-12-24)

The question: `MP~IR~USD_SOFR~ZERO@5Y` as a join key, against the integers version 1 joins on and against split columns.

## What was run

- 10,000 parameters (200 curves by 50 pillars), names 24 to 27 characters long with a shared prefix.
- Q1: 5 million rows look up their parameter and are summed by curve.
- Q2: 5 million rows grouped by the key.
- Q3: 2 million deltas joined to a Jacobian of 200,000 rows (20 quotes a parameter), 40 million joined rows, summed
  by quote. This is the shape of quote risk.
- Same rows and same answers for every key form. Best of 3 (DuckDB) or 2 (SQLite, Postgres). SQLite ran a fifth of
  the rows (1 million and 400,000). One laptop, 14 cores.
- Script: `scripts/join_keys.py` (`python join_keys.py 5e6 2e6 duckdb,duckdb1,sqlite,postgres`; Postgres by `PG_DSN`).

Milliseconds:

| Key | DuckDB 2.0, 14 threads: Q1 / Q2 / Q3 | DuckDB, 1 thread | Postgres 16: Q1 / Q2 / Q3 | SQLite: Q1 / Q2 / Q3 |
|---|---|---|---|---|
| A one name string | 11 / 9 / 165 | 88 / 56 / 1,164 | 193 / 120 / 1,787 | 483 / 248 / 2,287 |
| B one integer | 11 / 7 / 51 | 56 / 29 / 317 | 188 / 115 / 1,191 | 444 / 192 / 1,637 |
| C two strings (curve, pillar) | 13 / 12 / 142 | 119 / 112 / 934 | 219 / 166 / 1,145 | 519 / 350 / 2,180 |
| C4 four strings | 20 / 16 / 158 | 199 / 165 / 1,078 | 307 / 946 / 2,487 | 570 / 530 / 2,375 |
| D two integers | 8 / 7 / 55 | 65 / 36 / 335 | 174 / 114 / 873 | 473 / 271 / 1,673 |
| E name as a DuckDB ENUM | 5 / 5 / 100 | 31 / 28 / 676 | not run | not run |
| F name mapped to an integer by a small table, then joined | 12 / n/a / 70 | 91 / n/a / 399 | not run | not run |

One caveat on Q3: in the string rows the quote it groups by is a string too, in the integer rows an integer. Row E
(integer-like join, string group) and row F (string lookup, integer join and group) separate the two: of the 114 ms
between A and B on DuckDB, about 65 is the join on the name and about 45 the grouping by a quote name.

## What it shows

1. **A lookup into a small table hardly cares.** One name string is within 10% of one integer on every engine (Q1).
2. **A large fan-out join does.** One name string is 3 to 3.7 times an integer on DuckDB, 1.5 times on Postgres, 1.4
   times on SQLite (Q3). The databases hash the string and then still compare it; our names share a long prefix, so
   the compare reads most of the string.
3. **One long string is no worse than two short ones, and better than four.** Splitting a name into more string
   columns makes it slower on every engine. Four string columns under a GROUP BY cost 8 times on Postgres.
4. **Two integers equal one integer.** Packing two numbers into one buys nothing measurable.
5. **A mapping table gets most of the way.** Mapping the name to an integer once, then joining on the integer, is
   1.3 times the pure integer on DuckDB against 3.2 for the string.
6. **A database ENUM is fast on DuckDB**, but it is a DuckDB type and its list must be known when the table is made.

## Design guidance (proposed, not ruled)

1. **The name is for people and files.** `MD~`, `MP~`, `MV~...@` and `name|name` stay as the one spelling in quote
   files, the oracle, reports and screens (`TENETS.md`, `L6` and `E6`). One Pure function writes a name from its parts;
   nothing parses a name inside a query.
2. **Tables hold the parts as columns**, as main's do (`CURVE_ID`, `PILLAR`, `QUOTE_ID`). Not more than two or three
   string columns in a key. The four-way split of a name (role, type, asset, class) is not a join key: role and type
   are fixed per table.
3. **Inside a statement, heavy joins use a number given once.** Number the distinct keys where they are first read
   (`rowNumber` or a dense rank, as version 1's `RUN` and `CURVE` do, and the fit's block and knot numbers), join and
   sum on the numbers,
   and join the names back at the end. This is row F, and it is what the fit's prototype does.
4. **Prefer a numbering to arithmetic packing.** `run*100000+index` has a range that must be stated and checked (main
   states October 2173 for its day number); beyond it two keys collide silently. Two integer columns cost the same
   (finding 4) and cannot collide. Pack only where one column is needed, such as a range join, and refuse outside the
   range by name.
5. **Pure enumerations for the closed parts only:** role, type, interpolation, quote kind. Curve names and pillars are
   data and change without a release, so they cannot be an enumeration. A database ENUM column would be a core change
   and is not asked for.
6. **Safety.** With several key columns the risk is a join that leaves one out and multiplies rows without an error.
   The guards we already have answer it: unique-key checks in Pure (`DUPLICATE_QUOTE`, equations must equal points),
   and a test that a joined total equals the unjoined one. With one name the risk is spelling, answered by the one
   function that writes it.
7. **At today's sizes none of this is seen.** The desk's Jacobian is 3,936 rows and the quote ladder takes about
   0.2 s, nearly all planning and landing. The guidance matters from about a million joined rows.

## Not measured

H2, Snowflake, ClickHouse, BigQuery. Column stores with dictionary encoding (Snowflake, ClickHouse
`LowCardinality`) may narrow the string gap. Strings longer than these, or with less shared prefix.
