# Lite bugs and gaps the pricing spikes found (2026-12-21)

The user, 2026-12-21: "We should definitely fix all of these bugs … Let's write down list of bugs so we don't lose
them". None is fixed yet. Each is to be fixed in lite as a product change, with its own tests; the spike's workaround
is named only to say how the spike got past it. Evidence is in this folder's README and scripts.

## Wrong answers

1. **A Float literal is written as a DECIMAL, and Snowflake rounds a recursion with it, with no error.**
   - *What happens:* spike 5's curve knots came out 2.8e-2 off on Snowflake.
   - *Why:* lite writes a Float literal as the exact DECIMAL of its digits on Snowflake, ClickHouse and BigQuery
     (`floatLiteralKind()` in `sql/dialect/Snowflake.java`, `ClickHouse.java` and `BigQuery.java`; register S20, whose
     DOUBLE literal "waits on this lane's measurement"). Snowflake takes a recursive CTE's column types from its seed,
     so a seed of `0.0` typed the column `NUMBER(1,1)`, and every round was rounded to one decimal place.
   - *Measured alone:* a seed of `CAST(0.0 AS NUMBER(1,1))` adding 0.0277 a round gives 0, 0, 0, 0; a DOUBLE seed
     gives 0, 0.0277, 0.0554, 0.0831.
   - *On ClickHouse 26:* the same literal unioned or `if`-ed with a Float column makes a `Variant(Decimal(2, 1),
     Float64)` column, which `sum` refuses.
   - *Not measured:* BigQuery.
   - *Fix:* finish S20 on those lanes, writing a Float literal as a DOUBLE. It may change some tests' printed
     answers, which go to the user first.
   - *Spike's workaround:* the seeds compute their Floats from a column (`$x.g - $x.g`).

## Correct programs refused

2. **ClickHouse refuses correct dates under an unnest.** "A date outside the years 1900 to 2299" on every row,
   though every date is inside.
   - *Why:* lite guards each date step as `CASE WHEN <outside> THEN <raise> ELSE <step> END`, because ClickHouse clamps
     such dates in silence. Under an `ARRAY JOIN` clause (lite's `flatten`), ClickHouse 26.3 computes, before the join
     and for every row, any part of an expression that reads no array-joined column, whatever the CASE's condition
     (`EXPLAIN` shows it). The date raise reads no column, so it fires. The `arrayJoin()` function form does not do
     this.
   - *Minimal repro:* `SELECT sum(CASE WHEN kk > 100000 THEN toInt64(concat('x', substring(toString(rand(2)), 1, 0)))
     ELSE toInt64(kk) END) FROM (SELECT 1 AS a) ARRAY JOIN range(10) AS kk` raises.
   - *Where in lite:* `ClickHouse.java`'s `ADD_INTERVAL` raise, and `guardedError`, which guards a raise only inside a
     lambda. PR #130 made a raise read its computed operands for this reason, but the date raise has only constants.
   - *Fix:* make the raise read a value computed once a row, the date itself.
   - *The spike's patch and why it is not the fix:* the patch made the raise read its own range check
     (`scripts/clickhouse-date-raise-spike.diff`). It answers right but repeats the date's whole expression: the
     schedule's statement grew from 48 KB to 232 KB and took 23.5 s to plan, against 1.7 s.
   - *Upstream:* worth reporting to ClickHouse as well.
3. **Snowflake refuses a filter on a recursion's own rows.** Lite writes `$r->filter(...)` in a recursive step as a
   derived table over the recursive reference, which Snowflake refuses: "'__WALK0' is an invalid Recursive CTE".
   - *Fix:* write the filter as the recursive step's own `WHERE`.
   - *Spike's workaround:* the round cap goes in the join's condition.
4. **Databricks refuses a recursion past 100 rounds or a million rows.** These are its defaults, and both are
   refused by name.
   - *Fix:* lite writes `MAX RECURSION LEVEL <n>` on the recursive name and `LIMIT ALL` on its read
     (`scripts/databricks-recursion-spike.diff` writes 1000).
   - *Open:* Pure has no limit, so which `<n>` to write is the user's call. The recommendation is one no recursion
     reaches.
5. **On DuckDB an Integer window sum is a HUGEINT, which `range` refuses.**
   - *Fix:* write the bounds `range` is handed as BIGINT; whether to do it at the sum or at `range` is part of the fix.
   - *Spike's workaround:* the bounds go through a Float, exact below 2^53.
6. **`erf` of a computed value is refused on H2, Snowflake, Databricks, MariaDB, MySQL and MongoDB.** This is #107's
   own open item, "a column shared within a step", and every option formula computes its argument.
   - *Fix:* belongs to the design "compute a value once per row" below.
   - *Spike's workaround:* `distinct()` before the calls.
7. **H2 dialect gaps:** lite's H2 dialect writes no placement for an unnest and no column list on a recursive CTE.
   H2 itself has both (common mistake 12).
8. **Postgres dialect gap:** lite writes no cast to align a recursion's column types, which Postgres requires to
   match.
9. **Deephaven:** lite refuses every spike at planning:
   - the tree on its column `k`, a name Deephaven's formulas reserve (lite could rename it inside the query);
   - "a recursive WITH reached Deephaven: no shape yet";
   - "function UNNEST reached Deephaven: no shape yet";
   - with the calendars from a table, "a join with no equality between its sides … (DH20)".

## Slow

10. **Snowflake's flatten of one list is quadratic.** Lite flattens the list's positions and reads each element with
    `GET(list, INDEX)`, which builds the list again for each element; an overnight coupon's 250 days cost 250 x 250.
    - *Fix:* flatten the list itself and read `VALUE` (`scripts/snowflake-flatten-spike.diff`).
    - *Measured:* the staged book went from over 5 minutes to 18 to 25 s.
11. **A let over a recursion's result, read twice, is written out at each read, and the recursion runs twice.**
    - *Spike's workaround:* spike 5 reads each recursion by name.
12. **A row-level let, or a function's body, is written out at every read.**
    - The inverse normal as a Pure function made 52k characters of SQL and ran 2 to 6 times slower than the same
      steps as columns.
    - `erf` costs about 5,500 characters a call, which Snowflake pays for in compiling.
    - Spike 5's fastest SQL needs it first: the function and its derivative both read each Newton step's
      exponentials (README, "How fast DuckDB can go").
    - *Fix:* the design "compute a value once per row" below.
13. **A once-used let inside a recursive step is recomputed every round.** The Hull-White tree's first form took 38 s.
14. **DuckDB misjudges sizes lite leaves it to guess.** These are not DuckDB bugs, but lite's SQL meets them.
    - It estimates `UNNEST(range(...))` at one row. Lookups that shared a calendar-name key were joined to each other
      first, filling 26 GB of temporary space. One integer key per lookup fixed it.
    - It cannot size a common table expression. Spike 5 joined 8 million discount factors to 2.3 million quotes on
      the quote set alone, making 184 million rows twice. Storing the lets as tables fixed it.

## To check

15. **The latest of a StrictDate column, by `max` in an aggregate, came back as a `Date`** in spike 5, so the spike
    picks it with a `rowNumber` window. Lite declares `max(StrictDate[*])`, so this needs a look before calling it a
    bug.

## Designs they point to

- **Stored lets:** whether lite stores a let as a table, and when, per engine.
  - Spike 5 ran twice as fast on DuckDB that way, and the warehouses could not compile its one statement otherwise.
  - Lite already does it on ClickHouse.
  - The linear-rates book ran 4.5 times slower that way on DuckDB, so it cannot always be on.
- **Compute a value once per row:** `erf`'s argument, ClickHouse's date check, and row-level lets.
- **Exact deltas derived by lite:** the spikes wrote the chain rule by hand for each product.

## Database limits, not lite bugs

- SQLite allows no subquery over the recursion's rows in a recursive step. Lite writes a filter on a window that way
  on SQLite (it has no QUALIFY), so SQLite refused the corrected tree ("circular reference"). It ran a window in a
  recursive step when nothing filtered on it (the tree's first form).
- Postgres allows no aggregate in a recursive step.
- SQLite's ranges, through JSON lists, are slow.
- Deephaven's SQL (experimental, Flight SQL) has no recursion, unnest, windows or outer joins.
- Deephaven's server refuses formulas outside its allow-list by default.
