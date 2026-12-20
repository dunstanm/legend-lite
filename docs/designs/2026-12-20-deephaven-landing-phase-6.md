# Deephaven's landing, phase 6: `#I{}`, `#P{}` and materialized views, end to end (2026-12-20)

**Signed off:** the user, 2026-12-20: "Yes", to the seven answers this page records ("Decided by the user", below). The
seventh answer is this page itself, written for the user's sign-off; it lands on their word to the page as written.

What it rests on:
- **The landing plan** (`docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md`). Its phase 6 is "a dataset shared by everyone and
  lasting, which the model's author declares and deploys to the server". The user, 2026-12-20, defined it: "#i, #p,
  matview, all the lakehouse bits we have not implemented".
- **The data product design** (`docs/designs/2026-12-18-querying-data-products.md`, signed 2026-12-19). This phase
  builds it as written. This page adds only what it does not cover: `#P{}` on Deephaven, and an access point and a
  materialized view reading each other.
- **The spike of 2026-12-20** (`docs/records/deephaven-matview-spike-2026-12-20.md`): how the loader makes a view on
  the pinned 43.1 server.

## The problem

On `main` a model cannot say "this table is computed from those", and a query cannot read a lakehouse dataset the way
upstream writes it:

- **A view is refused.** An ingest dataset made by a function other than a plain read is refused as "a materialized
  view, which is not typed yet" (`model/IngestDefinition.java`). This is a model error on every target.
- **`#I{ingest.dataset}#` is not read.**
  - At the lite and engine doors it is an "unknown DSL island type" (`SpecParser.parseDsl`).
  - At the platform door it is read as legend-pure's legacy graph fetch of a class named `I`.
  - Lite reads a dataset only as a table of a store that includes the ingest (`include Ingest`).
- **`#P{product.accessPoint}#` is not read.** That is the data product design's first pull request, being built.
- **A deployment of views is refused** on both live targets: "pulls and views are later steps" (`DeploymentPlanner`).
  `IngestTopics` would read a view in a `Delta<JSON>` ingest as a topic of its own.

Phase 5 shares a grid's base only inside one tab's session. A table that everyone reads, and that lasts, is the model's
to declare: a materialized view (a "view" below).

## Upstream, read (legend-studio `d0dd7ee`, 2026-12-17)

- **The accessor `#I{ingest.dataSet|qualifier}#`.**
  - It is a class instance of kind `I`, `{path: [ingest, dataSet], metadata, accessorQualifier?}`.
  - legend-studio writes a plain read as `{path, metadata: false}` and a qualified read with `accessorQualifier`. It
    reads an old `metadata: true` as the `metadata` qualifier (`V1_IngestAccessorQualifier.test.ts`).
  - A plain read is typed as the dataset's columns, then the columns its write mode adds (`batch-milestoned-columns`
    in the register).
  - The qualifiers are `metadata`, `incoming`, `milestoned` and `incomingMilestoned`. What `milestoned` reads beyond a
    plain read is not settled by the sources, and two legend-studio packages type `incoming` differently.
- **A view** is a dataset whose source is a function, in an ordinary ingest beside delivered datasets. It is typed by
  its function, then by the columns its ingest's write mode adds. Upstream's fixtures hold:
  - a view over a view;
  - a view calling the model's function;
  - views with parameters;
  - a view written in SQL.
- **One function, both forms.**
  - The same function is an access point's in one fixture and a view's in another.
  - A product's access points read the ingest's views by `#I{}`.
  - A view may read an access point of a product built on its own ingest, never one that reads the view.
- **Refresh.** The deploy artifact names a refresh type (`FULL`, `INCREMENTAL`), a trigger, and SQL for the view; what
  they do is not public. The open-source engine reads neither `#I` nor `#P`.

## What phase 6 builds

`#I{}`, `#P{}` and views, each end to end. "End to end" means four places:
- on the tab's DuckDB;
- on a Deephaven server;
- in DataCube;
- in Query (with the query store).

The same model runs on both engines from one data space, switched by Run on. Everything else in the Lakehouse is phase
7 (below), and until then each such thing is refused by name.

1. **`#I{ingest.dataset}#`, read and written as upstream does.**
   - **Parsing.** `SpecParser`'s island switch reads kind `I` beside `>` and `P`: an ingest's name, a `.`, a dataset's
     name, then an optional `|qualifier`.
   - **JSON and text.** It is written to JSON and read back as legend-studio does, and written to text as it was read.
   - **No clash with the legacy graph fetch.** legend-pure's legacy graph fetch of a class named `I` holds a tree of
     properties, never a name with a `.` in it, so at the platform door it parses as today. At the lite and engine
     doors, a `#I{...}#` that does not read a dataset is refused by name.
   - **A plain read** compiles to the dataset's table: typed, lowered and run as a read of that table through
     `include Ingest` is today. It is the same table and the same SQL.
   - **The qualifiers** are parsed and written back now. Each is refused by name when compiled, until phase 7.
2. **`#P{product.accessPoint}#`**, as the data product design says.
   - **On Deephaven** an access point plans like any query (phase 2). This phase proves that on a real server.
   - **An access point may read a view** by `#I{}`, the way upstream's do.
   - **A view may read an access point** of a product, never one that reads the view.
   - **A loop of views and access points** is refused by name, naming the loop.
3. **A view: a dataset whose function reads datasets by `#I{}` and access points by `#P{}`.**
   - **Typing.** Its name is known when the model is built. Its columns are its function's, typed when something first
     reads the view, never while the model is built (invariant 6), the way the normalizer writes a mapping's expansion
     when a lookup first needs it.
   - **What it may read.** It may read views and call the model's functions (step G½).
   - **Refused by name, until phase 7:**
     - a view with parameters;
     - a view whose ingest's write mode keeps history;
     - a view that reads a store's table by `#>{}`, which is a pull.
4. **The author picks the form: a view or an access point** (the user's sixth answer). The same function can be either:

   | | A view | An access point | A grid's base (phase 5) |
   |---|---|---|---|
   | Written | in an ingest: `TRADED_VOLUME( f ) pk=[ ... ];` | in a product: `volume: LH(f)` | by DataCube, a `let` |
   | Read by | `#I{desk::Views.TRADED_VOLUME}#` | `#P{desk::Desk.volume}#` | that grid's queries |
   | Computed | ahead, kept current as its inputs change | when a query reads it, inside it | once a tab, on Deephaven |
   | Lives | a table under its name, while deployed | nowhere: each query computes it | in one session |
   | Shared by | everyone | one query | one tab's grids |

   - Either way, the function, its columns and its rows are the same: at any moment a view holds what its function
     answers over the landed data.
   - An access point is made fast by moving its function into a view and pointing the access point at the view.
   - Lite never swaps one form for the other by itself.
5. **A deployment lands a view with what it reads**, as it lands a product's datasets.
   - A view is never a topic or a delivered file: `IngestTopics` and the landings pass it by, so an ingest may mix views
     with delivered datasets, as upstream's does.
   - `DataProducts` counts `#I{}` reads, so deploying a product lands the views it reads.
   - A view exists only where a deployment made it: on the tab or on a Deephaven server. Anywhere else, reading it
     fails the way reading a table nobody landed fails, naming it. Nothing computes the view in its place.
6. **On Deephaven, the loader makes each view at every start** (the user's fourth answer, as the spike tested):
   - **The plan.** The loader's plan (`DeephavenLoad`, version 2) gains, for each view:
     - its name;
     - its statement, written by the planner as it writes a query's (its bytes and its text);
     - its columns;
     - the tables and views it reads.
   - **How the loader makes it.** The loader starts a background thread and returns. Once the server listens, the
     thread makes the views in order, each after what it reads. For each view it:
     1. opens its own session to its own server, with the server's credential and its TLS trust;
     2. sends the statement's bytes as they are;
     3. binds the result to the view's name;
     4. closes the session.

     The server keeps the view current as its inputs tick, and a restart makes it again.
   - **A view that fails** is caught and logged, and the server stays up. The loader writes each failure and its reason
     to a table of its own. When a runtime connects, lite's check names each view that is missing and the reason. A
     view still being made (the 1.5 to 2.5 s after start that the spike measured) is waited for, up to a limit its unit
     names.
   - **The licence warnings** stay where phase 4 put them. Their words change, because a view is filled by neither a
     topic nor a file.
7. **On the tab, a view is a real table, recomputed after each batch that touches what it reads** (the user's fifth
   answer).
   - `IngestPlanner` plans two loads for a view:
     - **make:** its table, with its function's columns;
     - **refresh:** its rows replaced by its function's, in one statement and one transaction.
   - The tab's live DuckDB runs a view's refresh after a batch lands in a table the view reads. It runs refreshes
     before the readers that follow the view run again, and views over views after the views they read.
   - The refresh is measured at the demo's scale before it lands.
8. **DataCube and Query.**
   - **Pickers.** Their pickers list a project's datasets, views and data products. A dataset or a view opens as a
     grid's source by `#I{}`, and an access point by `#P{}`.
   - **Engines.** Each offers the project's runtimes that can serve it, and Run on switches between the tab and
     Deephaven.
   - **Query and the query store** read the data product design's contexts. A saved query that reads `#I{}` or `#P{}`
     opens again as written.
9. **The market demo shows all of it.** The desk's model gains:
   - a view (the traded volume by desk and instrument);
   - access points over the desk's tables, one of them reading the view.

   Each is opened as a grid, ticking, on the tab and on a Deephaven server.

## Phase 7: the rest of the Lakehouse

Each item below is refused by name until it is built. Phase 7 is a phase of its own, after phase 6, with its own design
(the user's second answer):

- snapshot history (type 2): every open row closed, the new set inserted as open (§5a of the landing plan; a view whose
  ingest keeps history goes with it);
- incremental views, and `|incoming` and `|incomingMilestoned`;
- batch metadata: `|metadata`;
- the SQL forms `i()` and `p()`;
- business-temporal data and time-based retention;
- scheduled pulls (they need a scheduler);
- regular databases as Lakehouse targets (Postgres, Snowflake, a DuckDB server);
- a product's extras: tests, sample values, secure views, native model access;
- `|milestoned` and views with parameters, once upstream's meaning is pinned down from the engine's code.

Outside both phases:
- The live push research page stays its own follow-up (§5 of the landing plan).
- Entitlements, contracts and the marketplace are the Lakehouse's services, not lite's.

## In seven units

Each unit is one pull request, audited and merged by the merge flow, in this order:

1. **`#P{}` in core**: the data product design's first pull request.
2. **`#I{}` in core.**
   - The parser, the JSON reader and writer, and the text writer.
   - The compiler's plain read, and the qualifiers refused by name.
   - The register row for the qualifiers.
   - **Proof:**
     - `#I{}` parsed at every door, and written and read as legend-studio's own test does;
     - the legacy graph fetch of a class named `I` unchanged;
     - on DuckDB, `#I{}` answering what a read of its table answers;
     - each qualifier refused by name.
3. **Views in core.**
   - The typing on demand.
   - The reads, loops and refusals.
   - `DataProducts`, `IngestTopics` and `DeploymentPlanner` landing views on both targets.
   - The register rows.
   - **Proof:**
     - a view's columns are its function's;
     - a view over a view;
     - a view and an access point reading each other;
     - each refusal named;
     - a model with views built without typing any of them;
     - the deployment plans for both targets.
4. **Views on Deephaven.**
   - Plan version 2, the loader's views stage, the check on connect, and the licence words.
   - **Proof, on a real server:**
     - a view of the market's trades made at start and read by `#I{}` from a second session;
     - after each tick, the view equal to its function run as a query;
     - the view made again by a restart;
     - a failing view logged, with the server up, and the check naming the view and the reason.
5. **Views on the tab.**
   - Make and refresh, and the live DuckDB's order.
   - **Proof:**
     - after each batch, the view equal to its function run as a query;
     - its refresh measured at the market's scale (100,000 positions), within a budget its pull request names;
     - the gesture budgets holding.
6. **DataCube and Query**: the data product design's second pull request, with `#I{}` and views beside `#P{}`.
   - **Proof:** each opened as a grid and as a saved query, on the tab and on Deephaven.
7. **The demo.**
   - The market's view and access points, with their lanes on both engines.

No test's answer moves, because every view, dataset read and access point is new. A test whose answer would move, such
as a count of a deployment's tables, goes to the user first.

## Register rows

- **`ingest-function-dataset`** is amended (unit 3): a view is typed by its function, which reads datasets by `#I{}`
  and access points by `#P{}`.
- **New rows:**
  - the qualifiers, refused until phase 7 (unit 2);
  - a view kept current (unit 3). On Deephaven it ticks with its inputs. On the tab it is recomputed after each batch.
    Upstream's refresh settings are not read, since what they do is not public.
  - views with parameters, or with a history write mode, refused until phase 7 (unit 3).
- **`data-product-shape`** is amended as the data product design says.

## Decided by the user (2026-12-20: "Yes")

1. Phase 6 is `#I`, `#P` and MatViews, each end to end (the tab, Deephaven, DataCube, Query).
2. Phase 7 is the rest of the Lakehouse, and until then each item is refused by name. The items are those listed under
   "Phase 7" above.
3. `#I{}` runs the plain read in phase 6. The qualifiers are parsed and written back now, and run in phase 7.
4. A MatView on Deephaven is made by the loader at every start, as tested. A failed MatView is logged, the server stays
   up, and lite's connect check names it and the reason.
5. A MatView on the tab is a real table, recomputed after each batch that touches what it reads, measured first.
6. The author picks MatView or access point; lite never swaps them.
7. This page, with phase 7 listed, for the user's sign-off.

## Tier and landing

This page is a design, landed by its own pull request on the user's word. The units are tier 2: `core/`'s parser,
compiler and planner, and the register; with the loader's Groovy and the tab's and DataCube's TypeScript. Units 2 and
3 follow unit 1, which is being built; units 4 and 5 follow unit 3, and can be built side by side.
