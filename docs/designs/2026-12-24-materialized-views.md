# Materialized views: a dataset whose load runs SQL in the database, where a file's runs a copy (2026-12-24)

**Signed off:** the user, 2026-12-24: "Matviews should work almost identically to ingest only difference should be that
the source comes from the database so it's "load" is running sql instead of a copy command - that means it needs to be
able to do appends, snapshots, and incrementals, partitions etc etc - matviews should also be able to triggered from
upstream dependencies like when a dependency is ingested to rerun - that is the availability/barrier stuff - we can
build that in phases though - first version can just be manual refresh"

Step 4 of phase 6 (`docs/designs/2026-12-22-lakehouse-end-to-end.md`). The user's words for it, 2026-12-22: "add matview
as a special kind of ingest that builds sql that inserts/updates/closes out rows directly in the database from tables
that already exist - this also uses "milestoning" to keep everything reproducible". Their words of 2026-12-24 answered
a summary of this page's choices; what they settle, and what they did not speak to, is under "Answered by the user".

## What it gives

A materialized view (a "view" below) is a dataset of an ingest whose load runs SQL in the database, where a file-fed
dataset's runs a copy. Everything after that is a load: the same batch, lock and number, the same rules for what its
rows do to the rows kept, the same record, the same history. One command, `refresh`, runs it, and no row leaves the
database.

```
###Lakehouse
Ingest md::Ticks Delta<CSV> writeMode=AppendOnly
[
  QUOTE( SYMBOL: Varchar(12)[1], AT: Timestamp[1], BID: Decimal(18,4) );
]

Ingest md::Views
[
  // a snapshot: all its rows at each refresh, compared with the rows kept
  QUOTES_BY_SYMBOL( |#I{md::Ticks.QUOTE}#->groupBy(~[SYMBOL], ~[QUOTES: x | $x.AT : y | $y->count()]) )
    pk=[ SYMBOL ] writeMode=BatchMilestoned;

  // incremental: it reads only the batches of QUOTE it has not read yet, and keeps the newest row of each symbol
  // (of the rows it reads, the higher bid where two have one time, so that the order leaves nothing open)
  LAST_QUOTE( |#I{md::Ticks.QUOTE|incoming}#
                ->extend(over(~SYMBOL, [~AT->descending(), ~BID->descending()]), ~N:{p,w,r|$p->rowNumber($r)})
                ->filter(r|$r.N == 1)->select(~[SYMBOL, AT, BID]) )
    pk=[ SYMBOL ] writeMode=BatchMilestoned;
]

Deployment md::OnSnowflake
{ deploys: [ md::Ticks, md::Views ]; history: md::Snowflake keep [ appended: all, milestoned: versions ]; }
```

```
java -jar server_deploy.jar load    --model md/ --deployment md::OnSnowflake --ingest md::Ticks --file QUOTE=0932.csv
java -jar server_deploy.jar refresh --model md/ --deployment md::OnSnowflake --ingest md::Views

dataset,batch,already_landed,incoming,inserted,updated,terminated,read
LAST_QUOTE,2,false,2,1,1,0,md::Ticks 3
QUOTES_BY_SYMBOL,2,false,3,1,1,0,md::Ticks 3
```

`md::Ticks` had landed two batches (AAPL and MSFT at 09:30, then AAPL at 09:31), and the views had been refreshed once.
Its third batch brings AAPL at 09:32 and NVDA. The second refresh reads that batch alone, and `LAST_QUOTE` is then:

| SYMBOL | AT | BID | LAKE_IN_ID | LAKE_OUT_ID | |
|---|---|---|---|---|---|
| AAPL | 09:31 | 190.20 | 1 | 1 | closed by this refresh |
| AAPL | 09:32 | 190.40 | 2 | 999999999 | added |
| MSFT | 09:30 | 410.00 | 1 | 999999999 | untouched: the batch held no MSFT |
| NVDA | 09:32 | 131.00 | 2 | 999999999 | added |

Its row of `batch_metadata` says what it was computed from: `{"function": "5f1c…", "read": {"md::Ticks": 3}}`.

## The problem

- **A view is refused today.** On `main` at `6d6421e4` the model above, with a connection for its target, is refused as
  it is built: "the ingest 'md::Views''s dataset 'QUOTES_BY_SYMBOL' is made by a function other than a read of a table
  (|#>{db.table}#): a materialized view, which is not typed yet". `|incoming` and `|incomingMilestoned` are refused by
  name.
- **Its first use is waiting.** A time series is kept append only, and an access point over it shows each key's newest
  row. On Snowflake that read took 98 seconds at one billion rows, against 3 for a table of the current rows (measured
  with the loads, 2026-12-23). A view is where that table of current rows belongs.
- **How the Lakehouse runs a view is not public.** legend-studio (`d0dd7ee`) shows what one is: a dataset whose source
  is a function, with a key, a write mode and partitions of its own, in an ingest beside delivered datasets. It may read
  a dataset's rows, its `|metadata`, and, as an incremental view, its `|incoming` rows ("those it has not read yet") or
  `|incomingMilestoned`; it must not read itself. The deploy artifact names, for each view, a refresh type (`FULL`,
  `INCREMENTAL`), an `autoTrigger`, the datasets it depends on, each with its ingest, and its SQL. When a view is
  recomputed, what a refresh does to the rows kept, and what "not read yet" is after a failure are not written
  anywhere. Each answer below is lite's, and a register row.

## The rulings it rests on

- **The user's words above,** of 2026-12-22 and 2026-12-24, and their answers of 2026-12-20 for the live targets: the
  author picks a view or an access point, and lite never swaps them; Deephaven's loader makes each view at every start;
  the tab recomputes a view after each batch that changes what it reads.
- **The phase's page,** "The later steps": "On a history target a view's rows land as a batch: a snapshot of its
  function, or only what `|incoming` holds (whose `LAKE_BATCH_ID` and `LAKE_APPEND_TIME` are a row's `LAKE_IN_ID` and
  that batch's time)." And its step 2, which is what a load is: what a batch does to the rows kept, one transaction,
  the ingest's lock and number, the record in `batch_metadata`, a command and no web address.
- **Reading the past** (step 2e, being built): a view's read as of a batch is that step's rule, not a second one.
- **Step 6's page** (`docs/designs/2026-12-24-barriers-and-availability.md`, on draft #552, not yet signed and not yet
  on `main`): its first phase has a load go on to `refresh` the views that read it; its last has watermarks, a batch
  for each ingest, published once each has a new one and no rule has a break. Nothing there runs by itself: `load`,
  `refresh`, `check` and `publish` are what a scheduler calls. Choice 8 below is the one question the two pages share.
- **The execution tenet:** the planner writes a refresh, SQL and data only; exec opens the session and sends it.

## How a view is a load

1. **`refresh` is to an ingest's views what `load` is to its file-fed datasets:** one batch of the ingest for all of
   them, in one transaction, under the ingest's lock, with its next number and a row in `batch_metadata` for each,
   whole or not at all. A view is recomputed after the views it reads. The lock comes first: what a refresh will read,
   and each view's place in it (4 to 6), are read under it, so two refreshes at once read no batch twice and none
   steps back.
2. **The function stands where the file stands.** Its rows, as the SQL lite writes for it as a query, are staged in a
   private table where they are compared with the rows kept, and go straight into the view's table where they are not.
3. **The function says what a file's read mode says.** One that reads `|incoming` gives a delta, as a `Delta` file
   does; any other gives a snapshot, all there is. From there every setting means what it means for a file-fed dataset.

| On a history target | A file-fed dataset | A view, in the first version |
|---|---|---|
| Append only | `Delta` into `AppendOnly`: its rows are added, none is ever closed | the same, of a function that reads `\|incoming` |
| A snapshot, compared | `Snapshot` into `BatchMilestoned`: closes what changed or is gone, adds what is new or changed | the same, of any other function |
| A snapshot, overwritten | `OverwriteOnSnapshot`: closes every open row and adds every row | the same |
| Incremental by key | `Delta` into `BatchMilestoned`: matched by key, no other key touched | the same, of a function that reads `\|incoming` |
| Partitions | a snapshot is all there is within the partitions its rows hold; an incremental's key holds its partitions | the same, so a partition its function gives no row of stays as it was (choice 9) |
| A delete mark | the ingest's `deleteIndicator`: a row it marks closes its key and adds none; its field is a column of the table, or the file's last column, read only to mark | the same for the ingest's incremental views, the field always a column of the function's rows and of the table; a view that gives a snapshot has no use for it |
| A snapshot into `AppendOnly` | refused by name (answer 5 of the phase's page) | the same |
| An empty snapshot | refused unless the command says it is meant (`--may-be-empty`) | the same |
| One key twice in a delivery | refused | the same; a view's delivery can hold several batches (5), and its function keeps one row of each key over them (choice 3) |
| The cleaning settings | step 2f's; refused by name until then | the same: they work on the staged rows, whoever staged them |
| Its table | made by its first batch; one whose columns differ from the model's is refused | the same, its columns the function's, in the types lite's plan gives them |
| Reading it | every version it keeps, as of a batch, `\|metadata` | the same |
| Lock, number, record, counts, whole or not at all | step 2's | the same, the lock taken first (1) |
| The databases | DuckDB, Postgres, Snowflake; BigQuery being built | the same three; BigQuery when its loads land |
| **What it reads** | a file, read by the ingest's format and dates | **datasets, each ingest as of a batch** (4 and 5 below); nothing is parsed |
| **The same delivery twice** | lands once, by its request id: the caller's, or its files' SHA-256 | **lands once, by its function and the batches it read** (7); a caller's id has nothing to add |
| **An old delivery sent again** | refused once its rows have changed | **cannot be:** a function over the same batches gives the same rows, where its order leaves nothing open ("What it will not do") |
| **When it runs** | `load`, by hand or from a scheduler | `refresh`, the same; **a later phase runs it when a dependency is loaded** |

The last four rows are the differences. Each is one the source forces, but the last, which is a phase; the rows above
them say where a view's delivery, which can hold several batches and is always a function's rows, bends a file's rule.

4. **A view reads each other ingest as of a batch:** the last one that ingest had landed when the refresh took its lock,
   read once and held for the whole refresh. Its own ingest it reads as it stands, which nothing can change while it
   holds the lock. So a refresh never sees half a batch; a load of its own ingest takes its turn, and one of another
   never waits.
5. **`|incoming` is the rows of the batches the view has not read:** those after the batch its last record names, up to
   the one this refresh reads, and every batch the first time. They have the dataset's columns, its digest where it
   keeps one, then `LAKE_BATCH_ID` and `LAKE_APPEND_TIME`. `|incomingMilestoned` is the same rows, with the columns a
   plain read of the dataset shows.
6. **The record says what the batch was computed from,** in `batch_source_info`, where a load's says its file: the
   function, by the SHA-256 of its SQL, and the batch read of each ingest. Nothing else keeps a view's place in what it
   reads, so its rows and its place land together or not at all.
7. **The same refresh twice lands once.** A view whose function is the one its last record names, and none of whose
   sources has had a batch since, is left as it is, and the answer says which batch that was. So a scheduler may run
   `refresh` as often as it likes. It ends as `load` does: with 0 where its views are current, 1 where it is refused or
   fails, 2 where its command line is wrong.
8. **What each batch of a view landed can be worked out again:** it is the function, as a query, read as of the batches
   its record names (`forVectorJSON`), `|incoming` being the batches after those its record before names. A view that
   gives a snapshot and has no partitions holds, at each of its batches, exactly those rows; one with partitions holds
   them within the partitions they are in, and every other partition as it was. And the view itself is read as of any of
   its batches, as any dataset is.

**What a view may read:** datasets and views that its deployment lands on the same target, `|metadata`, access points
over those (`#P{}`), and the model's functions. Its function is typed when something first reads the view, never as the
model is built.

**The tab and Deephaven** do what the user's answers of 2026-12-20 say, and keep no history. In the tab a view is a real
table of its function's rows, replaced in one transaction (within its partitions, where it has them) after each batch
that changes what it reads, a view over a view after the one it reads. On Deephaven the loader makes each view at every
start from the request the planner wrote, and the server keeps it ticking; a view that fails is logged, the server stays
up, and lite's check on connect names it (`docs/records/deephaven-matview-spike-2026-12-20.md`).

## What it costs, tried by hand (2026-12-24)

`LAST_QUOTE` above, and the same view as a snapshot, each written by hand as lite's loads write a batch, over a series
landed in batches, whose times only went forward and never tied. After every batch the two held the same current rows,
and each past batch of a view was its function over the batches its record named. Lite writes both functions above, read
without `|incoming`, as one query today, on DuckDB and on Postgres.

| | The series, and a batch of it | As a snapshot | Incremental, after one more batch | The newest row of each symbol, read from the series and from the view |
|---|---|---|---|---|
| DuckDB 2.0.1 | 100 million rows, 100,000 symbols; 100,000 rows | 3.0 to 3.5 s | 0.3 to 0.4 s | 1.3 s and 2 ms |
| Postgres 16 | 10 million rows, 100,000 symbols; 100,000 rows | 9.7 to 11.6 s | 1.6 to 2.2 s | 10 s and 35 ms |
| Snowflake, a Small warehouse | 1 billion rows, 1 million symbols; 1 million rows | 61 s the first time, with nothing kept to compare; a later one was not run | 5.7 s (a batch with a tenth of the symbols) to 11.2 s (all of them) | 66 s and 0.3 s |

- **An incremental view stays cheap as its series grows, and a snapshot does not:** it reads everything each time.
  Where the view itself is large, its compare on Snowflake also writes again every file a changed row is in: 8 minutes
  for changes scattered over a table of one billion rows, 71 over ten billion (measured with the loads, 2026-12-23).
- **Its history is not free.** Each change of a key closes a row and adds one: after four refreshes the view on
  Snowflake kept 2.2 million rows, 1 million of them open.
- **Reading as of a batch is what keeps a view exact.** On Postgres a load of 1,000 rows was landed in the middle of a
  refresh. Reading the rows as they were at that moment, the view took them in, though its record named the batch
  before. Reading as of the batch, it did not.
- **That read does not use Postgres's index of open rows:** the current rows of a milestoned table of 4.2 million rows
  took 106 to 137 ms as of a batch, and 23 ms as `latest()` reads them.
- **On Postgres `|incoming` is found by a scan,** 0.2 s of 10 million rows. A block range index of the batches (40 kB)
  made it 12 ms, and made an insert of 100,000 rows take 101 ms where it took 69. Left out until a table needs it.

## Answered by the user

This page put eight choices, each as recommended here, and the lead session put a summary of the main ones to the user
on 2026-12-24. Their words at the top settle the design and the first choice; three follow from "almost identically to
ingest"; four they did not speak to. The page's review then found a ninth, which has not been put to them yet. The
choices keep the numbers they were put with.

**Settled by their words:**

- **Choice 1: when a view is recomputed.** "first version can just be manual refresh": `refresh`, run by hand, by a
  script after `load`, or by a scheduler of the user's own. A view "triggered from upstream dependencies like when a
  dependency is ingested" is "the availability/barrier stuff", built "in phases": a later phase, step 6's first, in
  which the command that lands a batch goes on to `refresh` the views marked `autoTrigger` that read it. Downside of
  the first version: a view is as old as its last refresh, and only `batch_metadata` says so.

**Following from "almost identically to ingest":**

- **Choice 3: what an incremental view has "not read yet" is kept in its own batch records and nowhere else,** as what
  a load has landed is. Downsides: a key leaves such a view only by a delete mark, as it leaves an incremental dataset,
  and a row that a milestoned source closes is not among its `|incoming` rows, so the view does not see it go; a
  changed function applies from the next batch, and the rows before it stay as the old one made them; a row that comes
  late, no newer than the one kept, replaces it, until step 2f's "the highest version wins" is there. And a file is
  one batch, where a refresh reads every batch since the last: a function that passes its incoming rows on gives a key
  twice as soon as two batches bring it between two refreshes. It is then refused, in words that say so, until it
  keeps one row of each key, as `LAST_QUOTE` does, or declares "the highest version wins"; and by choice 4 no view of
  its ingest is refreshed meanwhile. Upstream says of `|incomingMilestoned` only "the batches not read yet, as
  milestoned", and lite's reading of it is the one above.
- **Choice 4: one refresh is one batch of one ingest, for all its views,** as one load is for all its files. Downsides:
  one view that fails undoes the others of that refresh; views chained across ingests are refreshed an ingest at a
  time, in the order the caller runs them.
- **Choice 5: a view that gives a snapshot keeps history only where it is declared `BatchMilestoned`,** as a snapshot
  does: any other is refused by name on a history target, with the word to write. Downside: legend-studio's own guide
  example, two such views in an append-only ingest, needs `writeMode=BatchMilestoned` on each before it lands there;
  the tab and Deephaven take it as it is.

**Not spoken to. Each is built as recommended unless the user says otherwise,** which the lead session has told them;
it has asked again about 6. These are the places where a view cannot be the same as a file's load.

- **Choice 2: a view reads each other ingest as of a named batch, written in its record.** Downside: the slower read
  of a milestoned table's current rows on Postgres, above. *The other ways:* the rows as they are, which is simplest
  and, as tried, lets a view hold rows its record does not name. Or holding each source's lock, which keeps the read as
  it is today, makes every load of a source wait for the refresh, and on Snowflake needs whoever refreshes to be
  allowed to write to the sources' lock tables.
- **Choice 6: a view reads datasets, not any table.** "Tables that already exist" is read as the tables of datasets
  already landed, by the same deployment, on the same history target. A table lite did not load has no batches, so a
  view over it could not be worked out again. Downside: such a view is refused by name until it is asked for. A dataset
  made by a plain read of another store's table, which the user agreed on 2026-11-14 (`ingest-function-dataset`),
  stays what it is: a pull or a stream from its source, and no view.
- **Choice 7: an incremental view is for a history target alone.** The tab and Deephaven keep no batches to read, so
  one is refused by name there. Downside: a model with such a view does not deploy to them.
- **Choice 8: a view reads the last batch each ingest has landed, whether or not a watermark has it.** So a view can be
  recomputed, and judged by a rule, before its watermark is published, and this step does not wait for step 6.
  Downside: a batch that a rule then holds back from readers is already in the view. A view that gives a snapshot
  drops it when the corrected batch lands, but for a partition that only the held batch brought (choice 9); an
  incremental view keeps what it took, but for the keys the corrected batch brings again.
  *The other way:* `refresh` reads at a watermark. A held batch then never reaches a view, and a view is never newer
  than the last watermark: the order becomes load, publish, refresh, and a reader who wants datasets and views in one
  picture needs a second watermark, over the views. It changes one thing in this design, which batch is named for
  each ingest, so it can be added later as an option of `refresh`. Either way, a watermark that names a view's ingest
  beside the ingests it reads is one picture only where the view's batch read the batches that watermark names. The
  view's record says which, for `publish` to check.
**Not yet put to the user.** Found by the page's review after their words, and put to them with the ask to land this
page:

- **Choice 9: a view with partitions is all there is only within the partitions its rows hold,** as a partitioned
  snapshot is. So a view over a billion rows can be written to give its last days alone, and is compared within them.
  Downside: a partition the function stops giving, its source's rows being gone, stays in the view as it was, and the
  view then holds more than its function answers; a view that must follow such a change has no partitions. *The other
  way:* a function that does not read `|incoming` is always all there is, and what it no longer gives is closed. A view
  could then never give its last days alone: every other day would be closed.

## What it will not do

- **Recompute a view by itself,** in the first version. `autoTrigger` comes with the later phase; barriers and
  schedules are step 6's, with upstream's `evaluationUser` and `compute`. Whoever runs `refresh` is the caller and
  signs in as `load` does.
- **Rebuild an incremental view whose function changed, or change a view's table once it is made:** a view whose
  columns have changed is refused by name, as any table is.
- **A function that reads the clock** (`now()`, `today()`): run again it would give other rows, so on a history target
  it is refused by name.
- **Settle a tie.** A function that picks rows by an order which ties leave open, as the newest row where two have one
  time, can give other rows run again, and as a snapshot can close and add rows that did not change. Its author makes
  the order total, as the example does. Lite cannot tell, so it is not refused.
- **A view with parameters, one over classes, one that reads itself** through views or access points (refused when the
  model is compiled, naming the loop), **one that reads a table that is no dataset or a dataset on another target, and a
  function lite cannot write as one query:** each refused by name.
- **Databricks,** which gets its views with its loads. Business time, which no dataset has yet.

## The proof

On DuckDB and Postgres with every pull request, on Snowflake every night and before a landing:

- **every row of the table above that says "the same":** a view lands what a file with its function's rows would land,
  on the same tables, counts and record: append only, a snapshot compared and overwritten, incremental by key,
  partitions with each, a delete mark, and each refusal (a snapshot into `AppendOnly`, an empty snapshot without its
  flag, one key twice);
- after every load and refresh, a view that gives a snapshot and has no partitions holds what its function answers as a
  query, and read as of each of its batches, what the function answers as of the batches that batch's record names; one
  with partitions holds that within the partitions its function gives, and a partition it stops giving as it was;
- `LAST_QUOTE`, incremental, and the same view as a snapshot hold the same current rows after every batch, over a
  series with ties within a batch, each batch's times later than every earlier time of the same symbol; a row that
  comes in a later batch with a time no later than the one kept is kept by the incremental one and not by the
  snapshot, as choice 3 says; an append-only incremental view holds each incoming row once;
- two loads between two refreshes: a function that keeps one row of each key lands, and one that passes its incoming
  rows on is refused in words that say why, with the view's place where it was;
- a load landed in the middle of a refresh, by a second session on Postgres, is not in the view, and is in the next one;
- the same refresh twice lands once; one that breaks at each stage leaves nothing; two at once land no row twice and
  step no view's place back; a refresh and a load of one ingest take turns;
- a view over a view in one batch; a view across two ingests; each refusal by name;
- speed, reported in the pull request: an incremental refresh after one more batch, its start and sign-in aside, within
  1 s at 100 million rows on DuckDB, 3 s at 10 million on Postgres and 15 s at one billion on Snowflake;
- in the tab, after each batch a view holds what its function answers; on a real Deephaven server a view is read from a
  second session, ticks, is made again by a restart, and one that fails is named by the check on connect.

**Tests whose answer moves** are those that say a view or `|incoming` is refused (`LakehouseIngestTest`,
`IngestAccessorTest`). Each goes to the user with its pull request.

## Tier and landing

This page lands on the user's word. **The first version is the manual `refresh`,** in pull requests of tier 2, in
order: (a) a view typed by its function, what it may read, the loops and the refusals, and `load` passing views by;
(b) `refresh` on DuckDB and Postgres, views that give a snapshot, on step 2e's read as of a batch; (c) incremental
views; (d) Snowflake, with `run-cloud`, and BigQuery once its loads have landed; (e) the tab; (f) Deephaven's loader.
**The later phase,** with the availability and barrier work: a refresh run when a dependency is loaded (step 6's page,
its first phase). New register rows: how lite runs a view, and what the two `incoming` qualifiers read. Amended:
`ingest-function-dataset`, `ingest-accessor`, `history-target`, `deployment-element`.
