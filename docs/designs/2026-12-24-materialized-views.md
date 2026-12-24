# Materialized views: a dataset the database computes from tables already there, kept with history (2026-12-24)

**Signed off:** Not yet signed off.

Step 4 of phase 6 (`docs/designs/2026-12-22-lakehouse-end-to-end.md`). The user's words for it, 2026-12-22: "add matview
as a special kind of ingest that builds sql that inserts/updates/closes out rows directly in the database from tables
that already exist - this also uses "milestoning" to keep everything reproducible".

## What it gives

A dataset of an ingest can be a function of other datasets: a materialized view (a "view" below). One command,
`refresh`, has the database compute it and lands its rows as a batch, with the history every other dataset has. No row
leaves the database.

```
###Lakehouse
Ingest md::Ticks Delta<CSV> writeMode=AppendOnly
[
  QUOTE( SYMBOL: Varchar(12)[1], AT: Timestamp[1], BID: Decimal(18,4) );
]

Ingest md::Views
[
  // recomputed whole at each refresh, and compared with the rows kept
  QUOTES_BY_SYMBOL( |#I{md::Ticks.QUOTE}#->groupBy(~[SYMBOL], ~[QUOTES: x | $x.AT : y | $y->count()]) )
    pk=[ SYMBOL ] writeMode=BatchMilestoned;

  // incremental: it reads only the batches of QUOTE it has not read yet, and keeps the newest row of each symbol
  LAST_QUOTE( |#I{md::Ticks.QUOTE|incoming}#
                ->extend(over(~SYMBOL, ~AT->descending()), ~N:{p,w,r|$p->rowNumber($r)})
                ->filter(r|$r.N == 1)->select(~[SYMBOL, AT, BID]) )
    pk=[ SYMBOL ] writeMode=BatchMilestoned;
]

Deployment md::OnSnowflake
{ deploys: [ md::Ticks, md::Views ]; history: md::Snowflake keep [ appended: all, milestoned: versions ]; }
```

```
java -jar server_deploy.jar load    --model md/ --deployment md::OnSnowflake --ingest md::Ticks --file QUOTE=0932.csv
java -jar server_deploy.jar refresh --model md/ --deployment md::OnSnowflake --ingest md::Views

view,batch,already_current,read,incoming,inserted,updated,terminated
LAST_QUOTE,2,false,md::Ticks 3,2,1,1,0
QUOTES_BY_SYMBOL,2,false,md::Ticks 3,3,1,1,0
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

- **The user's words above,** and their answers of 2026-12-20, which the phase's page says stand for this step: the
  author picks a view or an access point, and lite never swaps them; Deephaven's loader makes each view at every start;
  the tab recomputes a view after each batch that changes what it reads.
- **The phase's page,** "The later steps": "On a history target a view's rows land as a batch: a snapshot of its
  function, or only what `|incoming` holds (whose `LAKE_BATCH_ID` and `LAKE_APPEND_TIME` are a row's `LAKE_IN_ID` and
  that batch's time)." A view's batch follows its step 2 in everything: what a batch does to the rows kept, one
  transaction, the ingest's lock and number, the record in `batch_metadata`, a command and no web address, and a
  snapshot's history only in a dataset declared `BatchMilestoned`.
- **Reading the past** (step 2e, being built): a view's read as of a batch is that step's rule, not a second one.
- **Watermarks** (step 6, `docs/designs/2026-12-24-barriers-and-availability.md`, not yet signed): a batch for each
  ingest, published once each has a new one and no rule has a break. Nothing there runs by itself: `load`, `refresh`,
  `check` and `publish` are what a scheduler calls. Choice 8 below is the one question the two pages share.
- **The execution tenet:** the planner writes a refresh, SQL and data only; exec opens the session and sends it.

## How a refresh works

1. **It is a batch of the view's ingest:** one transaction, the ingest's lock, its next number, and a row in
   `batch_metadata` for each view, as a load has one for each file. `refresh` recomputes every view of the ingest, or
   those it names, each after the views it reads, all in that one batch, which lands whole or not at all.
2. **The view's function, as the SQL lite writes for it as a query, stands where a file's rows stand.** Its rows are
   staged in a private table where they are compared with the rows kept, and go straight into the view's table where
   they are not. A function that gives one key twice is refused, as a file is.
3. **What they do to the rows kept is step 2's table, unchanged.** A view recomputed whole is a snapshot: compared, or
   with `OverwriteOnSnapshot` closed and written in full, and only within its partitions where it has them. An
   incremental view declared `BatchMilestoned` is an incremental batch: matched by key, no other key touched. One
   declared `AppendOnly` only adds.
4. **It reads each other ingest as of a batch:** the last one that ingest had landed when the refresh began, read once
   and held for the whole refresh. Its own ingest it reads as it stands, which nothing can change while it holds the
   lock. So a refresh never sees half a batch; a load of its own ingest takes its turn, and one of another never waits.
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
8. **Every batch of a view can be worked out again:** it is the function, as a query, read as of the batches its record
   names (`forVectorJSON`). And the view itself is read as of any of its batches, as any dataset is.

**A view's table** has its function's columns, in the types lite's plan gives them, then those its write mode adds. The
function is typed when something first reads the view, never as the model is built. A view may read datasets and views
that its deployment lands on the same target, `|metadata`, access points over those (`#P{}`), and the model's functions.

**The tab and Deephaven** do what the user's answers of 2026-12-20 say, and keep no history. In the tab a view is a real
table of its function's rows, replaced in one transaction after each batch that changes what it reads, a view over a
view after the one it reads. On Deephaven the loader makes each view at every start from the request the planner wrote,
and the server keeps it ticking; a view that fails is logged, the server stays up, and lite's check on connect names it
(`docs/records/deephaven-matview-spike-2026-12-20.md`).

## What it costs, tried by hand (2026-12-24)

`LAST_QUOTE` above, and the same view recomputed whole, each written by hand as lite's loads write a batch, over a
series landed in batches. After every batch the two held the same current rows, and each past batch of a view was its
function over the batches its record named. Lite writes both functions above, read without `|incoming`, as one query
today, on DuckDB and on Postgres.

| | The series, and a batch of it | Recomputed whole | Incremental, after one more batch | The newest row of each symbol, read from the series and from the view |
|---|---|---|---|---|
| DuckDB 2.0.1 | 100 million rows, 100,000 symbols; 100,000 rows | 3.0 to 3.5 s | 0.3 to 0.4 s | 1.3 s and 2 ms |
| Postgres 16 | 10 million rows, 100,000 symbols; 100,000 rows | 9.7 to 11.6 s | 1.6 to 2.2 s | 10 s and 35 ms |
| Snowflake, a Small warehouse | 1 billion rows, 1 million symbols; 1 million rows | 61 s the first time, with nothing kept to compare; a later one was not run | 5.7 s (a batch with a tenth of the symbols) to 11.2 s (all of them) | 66 s and 0.3 s |

- **An incremental view stays cheap as its series grows, and one recomputed whole does not:** it reads everything each
  time. Where the view itself is large, its compare on Snowflake also writes again every file a changed row is in: 8
  minutes for changes scattered over a table of one billion rows, 71 over ten billion (measured with the loads,
  2026-12-23).
- **Its history is not free.** Each change of a key closes a row and adds one: after four refreshes the view on
  Snowflake kept 2.2 million rows, 1 million of them open.
- **Reading as of a batch is what keeps a view exact.** On Postgres a load of 1,000 rows was landed in the middle of a
  refresh. Reading the rows as they were at that moment, the view took them in, though its record named the batch
  before. Reading as of the batch, it did not.
- **That read does not use Postgres's index of open rows:** the current rows of a milestoned table of 4.2 million rows
  took 106 to 137 ms as of a batch, and 23 ms as `latest()` reads them.
- **On Postgres `|incoming` is found by a scan,** 0.2 s of 10 million rows. A block range index of the batches (40 kB)
  made it 12 ms, and made an insert of 100,000 rows take 101 ms where it took 69. Left out until a table needs it.

## The choices for the user

Each is written above as recommended here.

1. **A view is recomputed only by `refresh`:** a scheduler of the user's own runs it, or a script after `load`. What
   upstream's `autoTrigger` and barriers do is step 6's, which can have a load run it. Downside: a view is as old as its
   last refresh, and only `batch_metadata` says so. *The other way:* each load also recomputes the views that read what
   it landed. Every load is then longer by its views; a view that breaks either undoes a sound delivery or leaves it
   landed beside a stale view; and a view of another ingest still needs the command.
2. **A view reads each other ingest as of a named batch, written in its record.** Downside: the slower read of a
   milestoned table's current rows on Postgres, above. *The other ways:* the rows as they are, which is simplest and, as
   tried, lets a view hold rows its record does not name. Or holding each source's lock, which keeps the read as it is
   today, makes every load of a source wait for the refresh, and on Snowflake needs whoever refreshes to be allowed to
   write to the sources' lock tables.
3. **What an incremental view has "not read yet" is kept in its own batch records and nowhere else.** Downsides: such a
   view only adds and replaces, so a key that leaves its source stays in the view (one that must drop keys is recomputed
   whole); a changed function applies from the next batch, and the rows before it stay as the old one made them; a row
   that comes late, older than the one kept, replaces it, until step 2f's "the highest version wins" can be put on a
   view. Upstream says of `|incomingMilestoned` only "the batches not read yet, as milestoned", and lite's reading of it
   is the one above. *The other way:* a table of lite's own for each view's place, a second record that can disagree
   with the first.
4. **One refresh is one batch of one ingest: its views, in order.** Downsides: one view that fails undoes the others of
   that refresh; views chained across ingests are refreshed an ingest at a time, in the order the caller runs them.
   *The other way:* a batch for each view. Read as of the batch between two views of one ingest, the two then disagree.
5. **A view recomputed whole keeps history only where it is declared `BatchMilestoned`,** as a snapshot does (answer 5
   of the phase's page). On a history target any other is refused by name, with the word to write. Downside:
   legend-studio's own guide example, two views in an append-only ingest, needs `writeMode=BatchMilestoned` on each
   before it lands there; the tab and Deephaven take it as it is. *The other way:* take it as milestoned without the
   word, and its table then has columns its model does not say.
6. **A view reads datasets, not any table.** "Tables that already exist" is read as the tables of datasets already
   landed, by the same deployment, on the same history target. A table lite did not load has no batches, so a view over
   it could not be worked out again. Downside: such a view is refused by name until it is asked for.
7. **An incremental view is for a history target alone.** The tab and Deephaven keep no batches to read, so one is
   refused by name there. Downside: a model with such a view does not deploy to them.
8. **A view reads the last batch each ingest has landed, whether or not a watermark has it.** So a view can be
   recomputed, and judged by a rule, before its watermark is published, and this step does not wait for step 6.
   Downside: a batch that a rule then holds back from readers is already in the view. A view recomputed whole drops it
   when the corrected batch lands; an incremental one keeps what it took, but for the keys that batch brings again.
   *The other way:* `refresh` reads at a watermark. A held batch then never reaches a view, and a view is never newer
   than the last watermark: the order becomes load, publish, refresh, and a reader who wants datasets and views in one
   picture needs a second watermark, over the views. It changes one thing in this design, which batch is named for
   each ingest, so it can be added later as an option of `refresh`. Either way, a watermark that names a view's ingest
   beside the ingests it reads is one picture only where the view's batch read the batches that watermark names. The
   view's record says which, for `publish` to check.

## What it will not do

- **Recompute a view by itself.** `autoTrigger`, barriers and schedules are step 6's, with upstream's `evaluationUser`
  and `compute`. Whoever runs `refresh` is the caller and signs in as `load` does.
- **Remove a key through an incremental view, rebuild one whose function changed, or change a view's table once it is
  made:** a view whose columns have changed is refused by name, as any table is.
- **A function that reads the clock** (`now()`, `today()`): run again it would give other rows, so on a history target
  it is refused by name.
- **A view with parameters, one over classes, one that reads itself** through views or access points (refused when the
  model is compiled, naming the loop), **one that reads a table that is no dataset or a dataset on another target, and a
  function lite cannot write as one query:** each refused by name.
- **BigQuery and Databricks,** which get their views with their loads. Business time. The cleaning settings other than
  `OverwriteOnSnapshot`, until step 2f.

## The proof

On DuckDB and Postgres with every pull request, on Snowflake every night and before a landing:

- after every load and refresh, a view recomputed whole holds what its function answers as a query, and read as of each
  of its batches, what the function answers as of the batches that batch's record names;
- `LAST_QUOTE`, incremental, and the same view recomputed whole hold the same current rows after every batch; an
  append-only incremental view holds each incoming row once;
- a load landed in the middle of a refresh, by a second session on Postgres, is not in the view, and is in the next one;
- the same refresh twice lands once; one that breaks at each stage leaves nothing; two at once never mix; a refresh and
  a load of one ingest take turns;
- a view over a view in one batch; a view across two ingests; partitions and `OverwriteOnSnapshot` as a snapshot's;
- each refusal by name;
- speed, reported in the pull request: an incremental refresh after one more batch, its start and sign-in aside, within
  1 s at 100 million rows on DuckDB, 3 s at 10 million on Postgres and 15 s at one billion on Snowflake;
- in the tab, after each batch a view holds what its function answers; on a real Deephaven server a view is read from a
  second session, ticks, is made again by a restart, and one that fails is named by the check on connect.

**Tests whose answer moves** are those that say a view or `|incoming` is refused (`LakehouseIngestTest`,
`IngestAccessorTest`). Each goes to the user with its pull request.

## Tier and landing

This page lands on the user's word. Its pull requests are tier 2, in order: (a) a view typed by its function, what it
may read, the loops and the refusals, and `load` passing views by; (b) `refresh` on DuckDB and Postgres, views
recomputed whole, once step 2e's read as of a batch is in; (c) incremental views; (d) Snowflake, with `run-cloud`;
(e) the tab; (f) Deephaven's loader. New register rows: how lite runs a view, and what the two `incoming` qualifiers
read. Amended: `ingest-function-dataset`, `ingest-accessor`, `history-target`, `deployment-element`.
