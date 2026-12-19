# Querying a data product: its model access group and its access points, from a query, Query and DataCube (2026-12-18)

**Signed off:** the user, 2026-12-19: "2 - A yes", to this page as put, with its one question answered as recommended
(a model access group carries its runtimes as upstream writes them: below). What it rests on: the user, 2026-12-18,
asked whether the consumer side of data products needs fixing too, and given the recommendation (a design now, built
as a unit of its own right after phase 1 of `docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md` lands): "Data product yes".
Phase 1 landed on 2026-12-19 (its last unit, the market demo, #345).

## The problem

On `main` a data product (`###DataProduct`) is declared, checked and deployed: a deployment lands what it reads
(`planner/DataProducts.java`, upstream's `dependencyDatasets`). A consumer reaches it one way only: a data space's
execution context that names `mappingProvider: product.group`, whose mapping the compiler checks
(`ModelIntegrity.requireProvider`) and the query store uses (`query-store/src/context.ts` `providedMapping`). Nothing
else reads a product:

- an access point's function is checked and run by no consumer: no query can read it;
- Query and DataCube cannot open a product, only a data space whose context names one;
- a saved query whose context is a product's is refused ("the query has no execution context legend-lite serves").

The Deephaven line never had more (its data product files are `main`'s), so no phase of the landing plan builds this.
The deployment design ordered it after the Deephaven line ("Data products served", §15.7 item 4, 2026-11-16).

## What upstream does (read, not recalled)

- **legend-engine 4.145.0, the pin**: a saved query's execution context may be a product's
  (`legend-engine-application-query`, `QueryExecutionContext`'s subtypes): `dataProductModelAccessExecutionContext`
  (`dataProductPath`, `accessPointGroupId`), `dataProductLakehouseAccessExecutionContext` (`dataProductPath`,
  `accessGroupId`, `accessPointId`) and `dataProductNativeExecutionContext` (`dataProductPath`, `executionKey`). The
  pinned engine has no data product grammar or compiler: those are legend-studio's and the Lakehouse's.
- **legend-studio**, read for `docs/DEEPHAVEN_TABLES_AND_SOURCES_2026_10_29.md` (Appendix A, at `18a8f8f`) and
  `query/docs/UPSTREAM_QUERY_CENSUS.md` (§4, at `8dc8e4ce`): the Query app opens a product three ways. **Model
  access**: a model access group's mapping with a runtime (the group's compatible runtimes and its default; for a group
  with none, a Lakehouse runtime the app makes). **Lakehouse access**: an access point read as a relation,
  `#P{product.accessPoint}#` (the value specification's accessor kinds `>`, `I`, `P`, `SQL`). **Native**: an execution
  key naming a mapping and a runtime. How an access point is served on its target is not public.
- **Recorded twice, differently**: a model access query is written `->with(product)->from(runtime)` (`18a8f8f`,
  `attachWithFromQuery`) or `->from(dataProduct, runtime)` (`8dc8e4ce`). The build reads legend-studio again, at a
  commit its pull request names, and writes what upstream writes.

## The approach

No new mechanism: one accessor kind beside `#>{db.table}#`, compiled by the machinery that already inlines a function,
and the provider context `main` already resolves.

1. **An access point read as a relation, `#P{product.accessPoint}#`.** The parser reads the accessor kind `P`
   (`SpecParser`'s island switch, beside `>`: before legend-pure's legacy `#Class{...}#` graph fetch, which a class
   named `P` would otherwise take). The compiler finds the product by its full name (`ModelContext.findDataProduct`)
   and the access point in it, type-checks the access point's function when a query first reads it (demand-driven, as
   a function body is), and the read is that function's relation, the rest of the query composed on it, as a call to
   a function returning a relation is inlined (step G½). No new SQL: what the function reads (`#>{db.table}#` over the
   ingest's database) lowers as it does today. It runs on the runtime the consumer chose; an access point with a
   target is served only on a runtime of that engine and refused by name elsewhere (the deployment design's §7).
2. **A model access group opened directly**: a context like a data space's mapping-provider context, the group's
   mapping and a runtime (question 1).
3. **Query, DataCube and the query store.** The query store reads the two contexts by upstream's names and fields and
   resolves them as it resolves a data space's provider context. Query's and DataCube's pickers list a project's data
   products beside its data spaces: a model group opens as a context (classes, then a query), an access point as a
   grid's source (`#P{...}#`).
4. **The market demo shows it**: `desk::Desk` (`datacube/demo/deephaven/market/market.pure`, phase 1) gains access
   points over the desk's tables, opened as grids in the tab.

Each lite choice that upstream does not show is a register row: the data product's row
(`docs/register/data-product-shape.md`) is amended for the accessor and the runtimes.

## What it will not do

- **Native model access** (`nativeModelAccess`) stays refused by name, as today.
- **Entitlements, access requests, contracts, the marketplace**: the Lakehouse's services, not lite's.
- **`#I{ingest.dataset}#`**, an ingest's dataset read directly: the materialized views' step reads it first
  (§15.7 item 3).
- **A product's tests, sample values, secure views, diagrams and featured elements** stay refused by name.
- **Nothing for Deephaven**: an access point on a Deephaven runtime plans like any query once phase 2 lands.

## The proof

- Core tests on DuckDB: `#P{}#` parsed, compiled and run (an access point's rows are its function's, and a query on
  it composes); an access point with a target refused by name on another engine; an unknown product or access point
  refused by name; the legacy `#Class{...}#` graph fetch unchanged for every other class.
- The query store: a saved query with each of the two contexts resolved; the native one refused by name.
- DataCube: a test that opens `desk::Desk`'s model group as a context and one of its access points as a grid.
- No test's answer moves: every program `main` runs today is untouched (no program reads `#P{}#` yet).

## Answered by the user

1. **Where a model group's runtime comes from when it is opened directly** (answered 2026-12-19: "2 - A yes", the
   recommendation). Upstream's group carries
   `compatibleRuntimes` and a `defaultRuntime` (legend-studio); lite refuses both by name today (the data product's
   register row). Recommended: carry them as upstream writes them, the default used when a group is opened and the
   others offered by Run on, as a data space's contexts are (the deployment design's §7 planned the check: "an
   environment's runtime must be one of the product's compatible runtimes"). The alternative, the runtime of a
   deployment that deploys the product, needs a deployment in every project that queries one.

## Tier and landing

Tier 2 (`core/`'s parser and compiler; a register row amended), with the query store's and DataCube's TypeScript. Two
pull requests off `main`, each audited and merged by the merge flow, after phase 1's last unit (the market demo)
lands: first the accessor and the model group's runtimes (core, with its tests and the register row), then Query,
DataCube, the query store and the demo's access points.
