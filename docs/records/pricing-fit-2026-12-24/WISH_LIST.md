# Wish list: core and Pure changes that would let pricing run on more databases

One list, kept here. Each row: what, why, where it was met, what we do meanwhile. Started 2026-12-24 from the
curves-fitted design (#479) and the pricing records. Nothing here is ruled.

| # | Wish | Why | Met in | Meanwhile |
|---|---|---|---|---|
| 1 | A bounded `recurse` planned as a fixed sequence of statements (a statement a round, state in a table), chosen per database | `recurse` with sums and windows runs on DuckDB only of the three run here; SQLite refuses aggregates in a recursive query; Postgres and ClickHouse measured quadratic by main's ts record; BigQuery refuses it in a derived table | fitter (#479), ts averages | the desk drives the rounds itself; equal to recursion within 3e-15 |
| 2 | A declared largest block size for the inverse, so its pivots are a fixed plan | same as 1 | fitter | the caller passes the pivot count |
| 3 | A refusal known when the query is planned (a database that cannot run a function refuses by name) | today it fails inside the database | fitter, main's H2 and SQLite gaps | stated in "where it runs" |
| 4 | A rule for a function-typed parameter in `ProtocolEmitter` | lets the generic solver take the instrument expansion as an argument, so `market-model` need not know `pricing` | fitter | the solver reads tables the pricing side fills |
| 5 | A live target that lands `Snapshot<JSON>` | a refusal that is cured stays on the screen until reload | desk | validity read from the quote and knot tables |
| 6 | H2: a range flattened per row, and a shared step's rows kept | main's pricing does not run on H2 at all | main's design of 2026-12-20 | none; check the "H2 cannot" claim first (AGENTS.md common mistake 12) |
| 7 | SQLite: prepare time and memory for deltas and scenarios | over two minutes and 4 GB by main's record | main | values of small swaps only |
| 8 | Postgres: an equality that allows a hash join where `IS NOT DISTINCT FROM` is written | "known, not measured" in main's record | main | none |
| 9 | A cloud run a fork can ask for | `run-cloud` never runs on a fork's PR | #479, #441 | the owner pushes the branch and labels it |

Pricing library (not core), kept beside it:

- Split `pricing::valued` so the fitter reuses its opening and does not copy it.
- Valuation by contract, so a quoted instrument need not be a trade in `TC_TRADE`.
- A `market-model` project for interpolation and the solver.
