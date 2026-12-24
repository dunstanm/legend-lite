# Wish list: core and Pure changes that would let pricing run on more databases

One list, kept here. Each row: what, why, where it was met, what we do meanwhile. Started 2026-12-24 from the
curves-fitted design (#479) and the pricing records. Nothing here is ruled.

| # | Wish | Why | Met in | Meanwhile |
|---|---|---|---|---|
| 1 | A bounded `recurse` planned as a fixed sequence of statements (a statement a round, state in a table), chosen per database (`E2`) | `recurse` with sums and windows runs on DuckDB only of the three run here; SQLite refuses aggregates in a recursive query; Postgres and ClickHouse measured quadratic by main's ts record; BigQuery refuses it in a derived table | fitter (#479), ts averages | the desk drives the rounds itself; equal to recursion within 3e-15 |
| 2 | A declared largest block size for the inverse, so its pivots are a fixed plan (`E2`) | same as 1 | fitter | the caller passes the pivot count |
| 3 | A refusal known when the query is planned (a database that cannot run a function refuses by name) (`E7`) | today it fails inside the database | fitter, main's H2 and SQLite gaps | stated in "where it runs" |
| 4 | A rule for a function-typed parameter in `ProtocolEmitter` (`L3`) | lets the generic solver take the instrument expansion as an argument, so `market-model` need not know `pricing` (solvers vary independently of pricing) | fitter | the solver reads tables the pricing side fills |
| 5 | A live target that lands `Snapshot<JSON>` | a refusal that is cured stays on the screen until reload | desk | validity read from the quote and knot tables |
| 6 | H2: a range flattened per row, and a shared step's rows kept | main's pricing does not run on H2 at all | main's design of 2026-12-20 | none; check the "H2 cannot" claim first (AGENTS.md common mistake 12) |
| 7 | SQLite: prepare time and memory for deltas and scenarios | over two minutes and 4 GB by main's record | main | values of small swaps only |
| 8 | Postgres: an equality that allows a hash join where `IS NOT DISTINCT FROM` is written | "known, not measured" in main's record | main | none |
| 9 | A cloud run a fork can ask for | `run-cloud` never runs on a fork's PR | #479, #441 | the owner pushes the branch and labels it |
| 10 | A `write` or `merge` of a large query uses `SharedRelations` CTE hoisting and `LeanRules`, as a read does | `Lowerer.writtenRows` (`core/src/main/java/com/legend/lowering/Lowerer.java:930-932`, called by both `->write` and `->merge`) calls bare `lower(source)` instead of `sharedLower(source)` + `LeanRules.of(...)` (which `Lowerer.lower` calls for reads at lines 849–862). Every shared `let` in `pricing::fit::equations(...)` inlines exponentially: on DuckDB 2.0.1 (plugged in, 12 contracts), the read plans in 280 ms to 889,921 chars (1 `WITH`, 145 `SELECT`s) and runs in 251–265 ms, whereas `->write` plans in 3,853 ms to 28,939,671 chars (0 `WITH`, 46,802 nested `SELECT`s) and hangs (210 s). Fix: lower `source` through `sharedLower(source)` + `LeanRules.of(...)` in `writtenRows`, teach `Lowerer.namedColumns` (`Lowerer.java:949-961`) to handle `SqlWith` bodies, and verify `INSERT INTO t (cols) WITH ... SELECT ...` and `MERGE ... USING (WITH ... SELECT ...)` on DuckDB, Postgres, and H2 | `PricingFitTest` (step 2) | the rows are read, then written as a `#TDS` |
| 11 | SQLite: a query's rows written to a table (`write`, `merge`) | lite refuses it by name ("no spelling measured"); a fit by statements is a write a round, so it cannot run there at all | `PricingFitTest` | DuckDB and Postgres only; SQLite's shape was run by hand (the design, Measured) |
| 12 | An empty table made where a store declares it | a test's database holds only the tables its seed names, so a working table that starts empty is seeded as a header with no rows | `PricingFitTest` | the seed names each working table |

Pricing library (not core), kept beside it:

- Split `pricing::valued` so the fitter reuses its opening and does not copy it.
- Valuation by contract, so a quoted instrument need not be a trade in `TC_TRADE`.
- A `market-model` project for interpolation and the solver. (Done in the series: steps 1 and 2.)
- The solver's functions over relations, not tables of its own, once a function may take a function (wish 4): today
  its working tables are keyed by the curve model.
- Found building step 2: `merge`, `delete` and `update` make "a round a statement" plain Pure on any database lite
  writes to; no host code holds state. The round's state is merged by its key, so no table is cleared between rounds.
