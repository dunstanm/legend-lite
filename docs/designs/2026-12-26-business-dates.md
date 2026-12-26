# Business dates: an ingest whose rows say the dates they hold for (2026-12-26)

**Signed off:** Not yet

## The problem

A `BatchMilestoned` dataset keeps which batch brought a row in and which one closed it: what we knew, and when. It does
not keep which dates a row is true for. Legend has a write mode for that, `BatchMilestonedBusinessTemporal`. Lite reads
and writes the word, and refuses it when the dataset's table is made.

One position, sent as changes:

```
Ingest desk::Positions Delta<CSV(parseHeader=true)> businessTemporalField=AS_OF writeMode=BatchMilestonedBusinessTemporal
[ POSITION( ID: Varchar(12)[1], AS_OF: StrictDate[1], QTY: Int ) pk=[ ID ]; ]
```

| Batch | The file says | What we then know |
|---|---|---|
| 1 | 100 from 1 Nov | 100 from 1 Nov on |
| 2 | 150 from 1 Dec | 100 from 1 Nov to 1 Dec, then 150 |
| 3 | 120 from 15 Nov, a correction | 100 to 15 Nov, 120 to 1 Dec, then 150 |

Its table after batch 3 (`LAKE_DIGEST` left out here, and times written as days):

| ID | AS_OF | QTY | LAKE_IN_ID | LAKE_OUT_ID | LAKE_FROM | LAKE_THRU | |
|---|---|---|---|---|---|---|---|
| P1 | 1 Nov | 100 | 1 | 1 | 1 Nov | 9999-12-31 | closed by batch 2 |
| P1 | 1 Nov | 100 | 2 | 2 | 1 Nov | 1 Dec | closed by batch 3 |
| P1 | 1 Dec | 150 | 2 | 999999999 | 1 Dec | 9999-12-31 | |
| P1 | 1 Nov | 100 | 3 | 999999999 | 1 Nov | 15 Nov | |
| P1 | 15 Nov | 120 | 3 | 999999999 | 15 Nov | 1 Dec | |

"What was it on 30 November?" is 120 as we know it now, and 100 as we knew it at batch 2.

## The rulings it rests on

- The user, 2026-12-23: "Add business dates also as a mode to implement too please". It amends one line of
  `2026-12-22-lakehouse-end-to-end.md`, "Business time: ... stay refused by name"; the first pull request makes that edit.
- That page, for all this one does not say: one batch, one transaction, the ingest's lock, request ids, the record.
- Upstream is the spec of the answer, never the design. The fields and columns are legend-studio's (`d0dd7ee`). What the
  Lakehouse does with them is not public, so "Legend's loader" below is legend-engine's open one, at the pin.

## The table

- **After the dataset's own columns,** in legend-studio's order: `LAKE_DIGEST`, `LAKE_IN_ID`, `LAKE_OUT_ID`, `LAKE_FROM`,
  `LAKE_THRU`. The last two are timestamps, never empty.
- **A row holds from `LAKE_FROM` up to, and not on, `LAKE_THRU`.** No end is `9999-12-31 23:59:59`, as in Legend's loader.
- **A version** is told by the dataset's key, `LAKE_IN_ID` and `LAKE_FROM`: that is the table's key. A `pk` that names the
  date column is read without it, as in Legend's loader.
- **No two current rows of a key hold on one date.** Where a file gives one date this follows from how ends are worked
  out. Where it gives both it is checked.
- **Rows change in one way only:** a version whose dates or values are no longer right is closed (`LAKE_OUT_ID` is the
  batch before) and the right one is added. One that is right already is left alone; Legend's loader closes it and adds
  it again. The digest leaves out the date columns, which are compared by themselves.

## What each kind of file means

**Changes, `Delta`.** A row says what its key is from its date until the next date the table knows for that key. The
example above is this. Two corrections of a key in one file each hold until the next; the same key and date twice is
refused, as a key twice is today. A row marked deleted (the ingest's `deleteIndicator`) says the key is nothing from its
date until the next date known: with 150 from 1 Dec known, a delete dated 15 Nov leaves the key gone from 15 Nov to
1 Dec (choice 2). A delete where the key is nothing already does nothing.

**A full file for its days, `TemporalSnapshot`.** For each date in it, the file is everything true that day. A key missing
from it ends that day. What it says holds until the next day a full file has been landed for.

| Landed, in this order | Then the table says |
|---|---|
| 2 Nov: A 100, B 50 | A 100 and B 50 from 2 Nov |
| 3 Nov: A 100 | A 100 from 2 Nov, untouched; B 50 from 2 to 3 Nov |
| 2 Nov again: A 120, B 50 | A 120 from 2 to 3 Nov, 100 from 3 Nov; B as it was |

- The third file is why the days landed are kept. The table alone shows no sign that 3 November's file said A was
  100, so the correction would have run on over it. They go in a small table of lite's own, `batch_dates`: a table, a
  partition and a date. `batch_metadata` has a row a batch, which cannot be asked this once a dataset has partitions.
- So full files may land late or out of order and leave the same current rows.
- **With partitions** it is all there is within each partition and date it has a row of. Another desk's rows, and the days
  landed for it, are untouched.
- **A file with no rows is refused,** `--may-be-empty` or not: it cannot say which day it is empty for.

**A full file of every date, `Snapshot`.** All there is, on every date, within its partitions where it has any. A row
holds until its key's next one in the file; whatever the file lacks is closed, for every date (choice 4).

**Both dates in the file, `temporalPassThrough`.** `lakeFrom` and `lakeThru` name two of its columns, kept as written. An
empty end, or one that equals `infinityDate`, is no end. In a `Delta` a row replaces the current one with its key and
start, and touches no other; in a `Snapshot` the file is all there is. The load is refused if two current rows of a key
it brings overlap, unless the model says `disableBusinessTimelineValidation=true`; a read on one date can then give a
key twice.

**Where the date comes from:** a column of the file, named by `businessTemporalField`, the dataset's own before the
ingest's. Not the batch's document (`--attributes`): that says what a delivery is, and a field that names its member
would be an idea of lite's own. A file with no date column is refused.

**An old file sent again** does nothing where its rows are as it left them, and is refused where it would change
something: only its sender knows whether it comes late.

## Reading it

Run today on DuckDB, over tables of this shape (a probe, not committed):

| The question | Today |
|---|---|
| On 30 Nov, as known now: `#I{…POSITION}#->latest()->filter(r\|($r.LAKE_FROM <= %2026-11-30T00:00:00) && ($r.LAKE_THRU > %2026-11-30T00:00:00))` | works: 120 |
| The same, as known at batch 2: `->forVectorJSON('{"desk__Positions": {"batchId": 2}}')` for `->latest()` | works: 100 |
| `Position.all(%2026-11-30)`, on a table that declares its business dates and a mapping with a filter for current rows | works: 120; `%latest` gives the rows with no end |
| The same on an ingest's own table, which declares none, or on a relation | **answers all three current versions, whatever the date, and says nothing** |
| A class at a date and an earlier batch | not there: `all` takes a date for what was known, where `LAKE_IN_ID` is a number, and `forVectorJSON` refuses a class |

**So the ingest's table declares its business dates itself,** as a table of a `Database` does
(`business(BUS_FROM=LAKE_FROM, BUS_THRU=LAKE_THRU, …)`). `Position.all(%2026-11-30)` then works for a class with
`<<temporal.businesstemporal>>` mapped to it, its current rows by the mapping's filter, as for every milestoned dataset
now. A class as known at an earlier batch stays a question for `#I{}`. A class with
that marking mapped to a relation over such a dataset is refused by name: the relation is not told the date.

## Where the rest of the Lakehouse meets it

- **A materialized view over such a dataset** needs nothing: it reads the five columns as any others. Its `|incoming` rows
  are the versions a batch added, among them one added again because its end moved. A key that only ended has none.
- **A view that keeps business dates itself** names its function's column in `businessTemporalField`, or both. One that
  reads `|incoming` gives changes; any other gives all there is, on every date, as step 2 of the views' page has it.
- **The trigger, a barrier and access points** do not change. A barrier may ask for a batch's `businessDate`: what its
  sender says of the delivery, never a row's date.
- **The minimum-rows tag** should count a full file's rows on each day it gives, since the count over all dates hardly
  ever falls. That is settled with the tag's own page.
- **Live tables** (a Deephaven server, or its stand-in in a browser) keep one row a key and no history. Such a dataset is
  refused there by name. The browser's own DuckDB is a history target and does all of this page.

## How a batch lands

The lock, the transaction and the order are the present loads'. Between the private table and the record there are three
statements, or two on Snowflake, whatever the number of dates or versions:

1. **The new timeline of the keys touched, into a second private table.** One `INSERT … SELECT`: the file's rows; the
   current versions of those keys that end on or after the file's first date; those versions' ends; and for a full file
   what its days end and what goes on after them. Window functions keep one row a key and date, find each one's end
   (the next date) and drop what is as it was.
2. **Close,** an `UPDATE` of the versions that table names.
3. **Add,** an `INSERT` of its others. On Snowflake 2 and 3 are one `MERGE`.

Where the file is all there is on every date, or gives both dates, the file is the timeline: steps 2 and 3 alone.

**Tried by hand.** The example, two corrections of a key in one file, the same file twice, a delete, on DuckDB, Postgres
and Snowflake. Then random batches, held after each to the answer worked out day by day in a few lines of Python: the
current rows, every earlier batch's rows read again, and the same batch again changing nothing. Changes and
files of days: 7,539 batches on DuckDB, 1,514 on Postgres, 59 on Snowflake. Whole sets and files with both dates, on
DuckDB alone: 1,198 landed and 802 refused for an overlap, each rightly.
It found the third file's case above and one more: a day landed late must also end at the next landed day a key it has
and that day has not.

**Timed.** 99 million rows (a million keys, 50 dates, half the rows closed), ten partitions, files of a million rows:

| A file of a million rows | Snowflake, Small | DuckDB, 4 cores |
|---|---|---|
| Changes: a new day, every key | 22 s | 2.0 s |
| Changes: corrections in the last five days | 26 s | 3.5 s |
| Changes: corrections on any of the 50 days | 57 s | |
| A full file: a new day, 1% changed | 10 s | |
| A full file: a day ten days back, again, 1% changed | 22 s | |

On Postgres, a tenth of that (9.9 million rows, a file of 100,000): 5.5 s a new day, 6.5 s corrections. Reading every key
on one date took 0.3 to 0.5 s on Snowflake. These are the statements above alone: the file's own copy, the lock and the
record come on top, as in every load. On Snowflake the table is kept sorted by its partitions, `LAKE_OUT_ID` and then
`LAKE_THRU`; without the last, a new day took 34 s and a full file 13 s. It is billed as today's sorting is.

## What is refused, by name

- `… has no date column (businessTemporalField, or temporalPassThrough): its rows cannot say the dates they hold for`
- `… reads its dates from 'X', which is not one of its columns`; `… which may be empty (write the column [1])`; `… which is no
  date or time`
- `… is a TemporalSnapshot whose date column is a Timestamp: a full file is for a day (StrictDate)`
- `… is a TemporalSnapshot that gives both dates: a file of periods is a Snapshot or a Delta`
- `… is a TemporalSnapshot, which only a dataset that keeps business dates takes`
- `… is partitioned by its date column: a TemporalSnapshot is all there is for each of its dates already`
- `… declares the column 'LAKE_FROM', which its batch milestoning adds`
- `the file of POSITION gives a key two periods that overlap, among its own rows or with those kept`; `… a period that does
  not end after it starts`
- `the file of POSITION has no rows, so it does not say which day it is for`
- `lakeThruInfinityCutoff`, `temporalDateGenerator` and `OverwriteOnSnapshot` with this mode, and `coalesceTimelineMode` with
  both dates: `… which lite does not do yet`
- On a live target: `… keeps business dates, which a table that keeps no history does not have`

## The choices

1. **A key missing from a full file for a day ends that day.** Recommended. Downside: an incomplete file ends keys by
   mistake, as snapshots do today. The right file for that day, sent after, puts them back.
2. **A row marked deleted ends its key from its date until the next date known.** Recommended. Legend's loader removes only
   the version that started on that exact date, and lets the one before it run on. Downside: we differ from it, and a
   feed that means "take that version back" gets a gap.
3. **Days where nothing changed.** *Full files: joined into one period. Changes: each row sent keeps its own.* Recommended;
   `coalesceTimelineMode` says otherwise for either. This differs from what was put on 2026-12-23, which joined both.
   For changes this is what Legend's loader does; it has no file of days. Joining changes loses something: with 100 sent for 1 Nov and again for
   2 Nov, then 120 for 1 Nov, a joined table says 120 on 2 Nov too. Full files lose nothing, since the days landed are
   kept. Downsides: a feed that sends unchanged rows as changes gets a version for each; a joined row shows its first
   day in the file's own date column.
4. **A file declared `Snapshot` is all there is on every date;** a daily file is a `TemporalSnapshot`. Recommended: Legend's
   loader too closes whatever a `Snapshot` lacks. Downside: daily files declared `Snapshot` by mistake take the earlier days out of what is known now
   (they can still be read as of an earlier batch). *Or* such a file with one date is refused, and a full reload of a
   history must give both dates.

## What it will not do

BigQuery, at all. Databricks gets what the shared planner gives, in lite's tests only. A class at an earlier batch; live
tables; a date from the batch's document; time-based retention and `asOf`. Nothing is built for a wrong key.

## The proof

- Every case above on DuckDB, Postgres and Snowflake, and in the browser's own DuckDB; Legend's own worked examples
  (`source_specifies_from`, `source_specifies_from_and_through`) with each difference named in the register.
- The random batches against the day-by-day answer, as a test, on DuckDB and Postgres.
- Speed, in the pull request that brings Snowflake: the first and fourth rows of the table within half as much again.

## Tier and landing

This page lands on the user's word. Then, on `main` with the barriers' pull requests in, each `Design:` this page:

1. **The model:** `TemporalSnapshot` and the mode's fields checked, the two columns made, the business dates declared, the
   refusals. A class and `#I{}` read it. A target that cannot land it yet refuses it by name.
2. **Changes,** with deletes, on DuckDB (a browser's too) and Postgres.
3. **Full files and both dates,** with `batch_dates`, on the same.
4. **Snowflake,** with `run-cloud`.
5. **Views** that keep business dates.

One test's answer moves in the first: `LakehouseIngestTest` says the mode is refused. **Register rows,** each ruled by the
user: `ingest-business-dates` (what each kind of file means, and the rows left alone), `ingest-business-deletes` (choice 2)
and `ingest-timeline-joining` (choice 3); amended: `batch-milestoned-columns`, `ingest-read-modes`, `history-target`.
