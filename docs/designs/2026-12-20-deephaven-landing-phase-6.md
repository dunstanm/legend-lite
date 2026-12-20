# Deephaven's landing, phase 6: `#I{}`, `#P{}` and materialized views, end to end (2026-12-20)

**Signed off:** not yet. The user said "Yes", on 2026-12-20, to the seven answers this page records ("Decided by the
user", below). The decisions it adds beyond them ("Put to the user", below) wait for the user's word. The page lands on
the user's word to the page as written.

What it rests on:
- **The landing plan** (`docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md`). Its phase 6 is "a dataset shared by everyone and
  lasting, which the model's author declares and deploys to the server". The user, 2026-12-20, defined it: "#i, #p,
  matview, all the lakehouse bits we have not implemented".
- **The data product design** (`docs/designs/2026-12-18-querying-data-products.md`, signed 2026-12-19). This phase
  builds it as written, in its two pull requests (units 1 and 2 below). This page adds only what it does not cover:
  `#P{}` proven on Deephaven, and an access point and a view reading each other.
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
  - Lite reads a landed dataset only by `#>{}`: through the ingest's own database (`#>{ingest.DATASET}#`, as
    upstream's end-to-end tests write it) or through a store that includes the ingest.
- **`#P{product.accessPoint}#` is not read.** That is the data product design's first pull request (#397).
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
    in the register). Whether a plain read of a milestoned dataset returns closed versions too, the sources read do
    not say.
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
- **Refresh.** The deploy artifact names a refresh type (`FULL`, `INCREMENTAL`), a trigger, and SQL for the view; the
  sources read say nothing of what they do. The open-source engine reads neither `#I` nor `#P`.
- **A saved query over a dataset** has a context of its own, `ingestExecutionContext`, with `ingestDefinitionPath` and
  `dataSet` (legend-engine 4.145.0's `IngestExecutionContext.java`; legend-studio's `V1_Query.ts`).

## What phase 6 builds

`#I{}`, `#P{}` and views, each end to end. "End to end" means four places:
- on the tab's DuckDB;
- on a Deephaven server;
- in DataCube;
- in Query (with the query store).

The same model runs on both engines from one data space, switched by Run on. The rest of the Lakehouse is phase 7
(below), and until then each piece of it is refused by name.

1. **`#I{ingest.dataset}#`, read and written as upstream does.**
   - **Parsing.** `SpecParser`'s island switch reads kind `I` beside `>` and `P`: an ingest's name, a `.`, a dataset's
     name, then an optional `|qualifier`.
   - **JSON and text.** It is written to JSON and read back as legend-studio does, and written to text as it was read.
   - **No clash with the legacy graph fetch.** legend-pure's legacy graph fetch of a class named `I` holds a tree of
     properties, never a name with a `.` in it, so at the platform door it parses as today. At the lite and engine
     doors, a `#I{...}#` that does not read a dataset is refused by name.
   - **A plain read** compiles to the dataset's table, the same table and SQL as `#>{ingest.DATASET}#` reads today.
     On both live targets that table keeps each key's current row (item 6 put to the user).
   - **The qualifiers** are parsed and written back now. Each is refused by name when compiled, until phase 7.
2. **`#P{product.accessPoint}#`**, as the data product design says.
   - **On Deephaven** an access point plans like any query (phase 2). This phase proves it on a real server (unit 8).
   - **An access point may read a view** by `#I{}`, the way upstream's do.
   - **A view may read an access point** of a product, never one that reads the view.
   - **A loop of views and access points** is refused by name, naming the loop.
3. **A view: a dataset whose function reads landed datasets** (by `#I{}`, or by `#>{}` through the ingest or a store
   that includes it) **and access points** (by `#P{}`).
   - **Typing.** Its name is known when the model is built. Its columns are its function's, typed when something first
     reads the view, never while the model is built (invariant 6), the way the normalizer writes a mapping's expansion
     when a lookup first needs it.
   - **What it may read.** It may read views and call the model's functions (step G½).
   - **Refused by name** (item 4 put to the user):
     - a view with parameters, until phase 7;
     - a view whose ingest's write mode keeps history, until phase 7 (with snapshot history);
     - a view reading another database's table: a pull, phase 7's scheduled pulls;
     - a view reading a topic's raw rows: the deployment design's rule (§4, "declare a derived dataset over landed
       datasets"), as today, in its own words.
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
     1. opens its own session to its own server, signed in and trusted as item 3 put to the user says;
     2. sends the statement's bytes as they are;
     3. checks the table made against the plan's columns, as it checks a landed table today;
     4. binds the result to the view's name;
     5. releases the export and closes the session.

     The server keeps the view current as its inputs tick, and a restart makes it again.
   - **A view that fails** is caught and logged, and the server stays up (the user's fourth answer). How lite's check
     on connect learns the reason, and how long it waits for views still being made, are items 1 and 2 put to the
     user. The spike measured views appearing 1.4 to 2.4 s after the "Server started" line, for two small views; the
     time grows with the number of views, made one by one.
   - **The licence warnings** stay where phase 4 put them. Their words name views (item 5 put to the user).
7. **On the tab, a view is a real table, recomputed after each batch that touches what it reads** (the user's fifth
   answer).
   - `IngestPlanner` plans two loads for a view:
     - **make:** its table, with its function's columns;
     - **refresh:** its rows replaced by its function's, in one statement and one transaction.
   - The tab's live DuckDB runs a view's refresh after a batch lands in a table the view reads. It runs refreshes
     before the readers that follow the view run again, and views over views after the views they read.
   - The refresh is measured at the demo's scale before it lands.
8. **DataCube and Query.**
   - **`#P{}`:** as the data product design's second pull request says, unchanged (unit 2).
   - **`#I{}` and views:** their pickers list a project's datasets and views beside its data products; a dataset or a
     view opens as a grid's source by `#I{}`, on the runtimes item 6 put to the user names, and Run on switches between
     the tab and Deephaven.
   - **Saved queries:** a saved query over a dataset or a view carries upstream's `ingestExecutionContext`
     (`ingestDefinitionPath`, `dataSet`), read and written as upstream does, and opens again as written.
9. **The market demo shows all of it.** The desk's model gains a view (the traded volume by desk and instrument) and an
   access point reading it, beside the access points the data product design adds. Each is opened as a grid, ticking,
   on the tab and on a Deephaven server.

## Phase 7: the rest of the Lakehouse

Each item below is refused by name until it is built:

- snapshot history (type 2): every open row closed, the new set inserted as open (§5a of the landing plan; a view whose
  ingest keeps history goes with it);
- incremental views, and `|incoming` and `|incomingMilestoned`;
- batch metadata: `|metadata`;
- the SQL forms `i()` and `p()`;
- business-temporal data and time-based retention;
- scheduled pulls (they need a scheduler), which views reading another database's table wait for;
- regular databases as Lakehouse targets (Postgres, Snowflake, a DuckDB server);
- a product's extras: tests, sample values, secure views, native model access, diagrams and featured elements; and a
  view's tests;
- `|milestoned` and views with parameters, once upstream's meaning is pinned down from legend-studio's sources, the only
  ones that read `#I{}`.

Outside both phases:
- The live push research page stays its own follow-up (§5 of the landing plan).
- Entitlements, access requests, contracts and the marketplace are the Lakehouse's services, not lite's.

## In eight units

Each unit is one pull request, audited and merged by the merge flow:

1. **`#P{}` in core**: the data product design's first pull request (#397).
2. **`#P{}` in Query, DataCube, the query store and the demo's access points**: the data product design's second pull
   request, as written. It can land right after unit 1.
3. **`#I{}` in core.**
   - The parser, the JSON reader and writer, and the text writer.
   - The compiler's plain read, and the qualifiers refused by name.
   - The register rows: `#I{}` itself (lite reads it at every door, the pinned engine at none), the qualifiers refused
     until phase 7, and the plain read of a milestoned dataset (item 6).
   - **Proof:**
     - `#I{}` parsed at every door, and written and read as legend-studio's own test does;
     - the legacy graph fetch of a class named `I` unchanged;
     - on DuckDB, `#I{}` answering what `#>{ingest.DATASET}#` answers;
     - each qualifier refused by name.
4. **Views in core.**
   - The typing on demand; the reads, loops and refusals.
   - `DataProducts`, `IngestTopics` and `DeploymentPlanner` landing views on both targets.
   - The register rows: `ingest-function-dataset` amended, a view kept current, views with parameters or a history
     write mode refused.
   - **The one test whose expected words move:** `LakehouseIngestTest`'s view over a raw topic
     (`D( |#>{t::Topics.T}#->filter(...) )`), refused today as "a materialized view, which is not typed yet". It stays
     refused, by the deployment design's rule, in new words; the new words go to the user before the unit lands.
   - **Proof:**
     - a view's columns are its function's;
     - a view over a view;
     - a view and an access point reading each other;
     - each refusal named;
     - a model with views built without typing any of them;
     - the deployment plans for both targets.
5. **Views on Deephaven.**
   - Plan version 2, the loader's views stage, the check on connect, and the licence words.
   - **Proof, on a real server:**
     - a view of the market's trades made at start and read by `#I{}` from a second session;
     - after each tick, the view equal to its function run as a query;
     - the view made again by a restart;
     - a failing view logged, with the server up, and the check naming the view and the reason;
     - the loader signed in over TLS with a certificate issued for a host name, not only for 127.0.0.1.
6. **Views on the tab.**
   - Make and refresh, and the live DuckDB's order.
   - **Proof:**
     - after each batch, the view equal to its function run as a query;
     - its refresh measured at the market's scale (100,000 positions), within a budget its pull request names;
     - the gesture budgets holding.
7. **`#I{}` and views in DataCube and Query**, with `ingestExecutionContext` in the query store.
   - **Proof:** a dataset and a view each opened as a grid and as a saved query, on the tab and on Deephaven.
8. **The demo.**
   - The market's view and the access point over it, with their lanes on both engines, `#P{}` on a real Deephaven
     server among them.

Units 3 and 4 follow unit 1, whose parser and typing they share. Units 5 and 6 follow unit 4, and can be built side by
side. Unit 7 follows units 2, 5 and 6; unit 8 comes last.

Apart from the test named in unit 4, no test's answer moves, because every view, dataset read and access point is new.
Any other test whose answer would move, such as a count of a deployment's tables, goes to the user first.

## Register rows

- **`ingest-function-dataset`** is amended (unit 4): a view is typed by its function, which reads landed datasets and
  access points.
- **New rows:**
  - `#I{}` read at every door, which the pinned engine reads at none (unit 3);
  - the qualifiers, refused until phase 7 (unit 3);
  - a plain read of a milestoned dataset returning each key's current row (unit 3, item 6);
  - a view kept current (unit 4). On Deephaven it ticks with its inputs. On the tab it is recomputed after each batch.
    Upstream's refresh settings are not read;
  - views with parameters, or with a history write mode, refused until phase 7 (unit 4).
- **`data-product-shape`** is amended as the data product design says (#397).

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

## Put to the user (each with the recommendation)

1. **How the check on connect learns why a view failed.** Recommended: the loader also makes one small table of its
   own, named in the plan: each view's name, whether it is being made, made or failed, and the reason. Its columns are
   lite's, not the model's. The check on connect reads it. Downside: one more table on the user's server, and a fixed
   contract between the loader and the check.
2. **How long the check waits for views still being made.** Recommended: while that table says a view is being made,
   up to 60 s, then it names the view as not made in time. Downside: a page opened right after a restart can wait.
3. **How the loader signs in to its own server.** Recommended: with the server's own pre-shared key (its
   `-Dauthentication.psk` setting, as the spike did), calling the host name of the deployment's connection, so a TLS
   certificate issued for that name holds; a server with another kind of sign-in gets no views, and the check names
   why. Downside: views need pre-shared-key sign-in for now.
4. **What a view may read with `#>{}`.** Recommended: a landed dataset (through the ingest or a store that includes
   it), read as `#I{}` reads it; another database's table refused until phase 7's scheduled pulls; a topic's raw rows
   refused by the deployment design's rule, as today. Downside: none beyond the refusals.
5. **The licence warnings' words.** Recommended: views are tables whose schemas the model defines, under the same
   warning, which names them; the loader's own status table (item 1) has lite's fixed columns and is named as such.
   Downside: none; the warning's places stay as signed.
6. **What a plain read of a milestoned dataset returns.** Recommended: what lite's live targets keep, each key's current
   row, with its milestoning columns; recorded as a register row, since upstream's sources do not say whether closed
   versions come too. History comes with phase 7. Downside: a query that expects closed versions sees only current
   rows.
7. **Which runtimes a dataset or a view opens on.** Recommended: the runtimes of the deployments that land it, the
   project's own first, and Run on between them; one nobody deploys is refused by name. Downside: a dataset is not
   queryable until a deployment lands it.

## Tier and landing

This page is a design, landed by its own pull request on the user's word. The units are tier 2: `core/`'s parser,
compiler and planner, and the register; with the loader's Groovy and the tab's and DataCube's TypeScript.
