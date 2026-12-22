# The pricing SQL on Snowflake, by hand: the joins and the curves (2026-12-22)

The user, 2026-12-22: "Yes do snowflake, then let's do same handwritten way of making things fast for curve bootstrap on
snow too after we fix all the other ones?"

**In short:**

- **Every rates, options, risk and curve statement now runs on Snowflake**, by hand, each as one statement, with
  DuckDB's answers. As lite writes them, eight of the nine had to be cut off after 90 to 200 seconds.
- **The joins:** Snowflake multiplied two calendars together (500 million rows) before it looked at a single trade. A
  join key worked out from two tables has to be made one plain column first. Cluster keys have nothing to act on here.
- **The curves:** Snowflake writes a shared part out again at every read inside a recursion, and the bootstrap came to
  107 million characters. Written as folds instead, it compiles.
- **Nothing is stored in a table along the way.** That was tried, works, and is not needed.
- **None of this is in lite yet.** The last section says what each piece would take. Version 1 of pricing needs the
  joins only: it is given its curves.

## Where each statement stands

Snowflake's Small warehouse, a small book (63 legs), each statement alone. "Today" is lite's SQL with #423 and #429.
Compile times move by up to 60% from run to run.

| Statement | Today | By hand: compile | By hand: run | DuckDB, everything |
|---|---|---|---|---|
| Swap coupons | cut off at 100 s | 6.6 s | 0.8 s | 0.12 s |
| Swap prices | cut off at 100 s | 4.9 s | 1.0 s | 0.12 s |
| Swaptions | cut off at 100 s | 3.6 s | 0.6 s | 0.12 s |
| FX options | cut off at 200 s | 3.8 s | 0.8 s | 0.18 s |
| Caplets | 8.0 s | 3.0 s | 0.5 s | 0.08 s |
| Scenarios | cut off at 100 s | 5.7 s | 2.0 s | 1.34 s |
| Exact deltas | cut off at 100 s | 8.9 s | 1.6 s | 0.26 s |
| Curve bootstrap | cut off at 90 s; the spike gave it 735 s, all of it compiling | 12 to 18 s | 1.2 s | 0.3 s |
| Quote deltas | cut off at 130 s | 14 to 23 s | 1.8 s | 0.3 s |

**Answers:** every row of all nine matches DuckDB. The largest relative difference is 7e-12 on the first seven, 3e-14 on
the bootstrap and 4e-11 on the quote deltas.

**Compiling is now nearly all of it.** Each join costs Snowflake 75 to 125 ms to compile, and swap prices has 56.

## The joins

Every one of these statements looks a payment date up in a calendar, a few business days after another date it has just
looked up:

```sql
FROM legs
JOIN calendar AS b ON b.day_key = legs.end_key
JOIN calendar AS p ON p.day_number = b.day_number + legs.pay_lag
```

The second key is made of two tables. Snowflake answers it by joining the two calendars first, every row with every row
(18,536 by 26,997, 500 million rows), and filtering afterwards. A statement has 7 to 20 joins of this kind. The time
series statements have none, so they never showed it.

**It depends on the size of the book.** Snowflake picks the order from the tables' row counts. With the 11 legs of the
first spike, the same text of swap prices and of coupons picks the good order and finishes: 8 to 12 s of compiling and
1.1 to 1.6 s of running. With 63 legs it does not finish in 100 s, and neither did the 157,146 legs of the big book.
#423 and #429 change nothing here: the text before them behaves the same on both books.

**What fixes it:** make the key one plain column of a level that Snowflake cannot see through, the `UNPIVOT` level of
#429:

```sql
FROM (SELECT ..., b.day_number + legs.pay_lag AS k, 1 AS d
      FROM legs JOIN calendar AS b ON b.day_key = legs.end_key) UNPIVOT (o FOR c IN (d)) AS x
JOIN calendar AS p ON p.day_number = x.k
```

Three ways were tried, with the same answers. Swap prices on 100,002 swaps, where the statement had been a
28-billion-row join cancelled at 10 minutes and DuckDB takes 1.46 s:

| Form | Compile | Run |
|---|---|---|
| `INNER DIRECTED JOIN` (Snowflake's own way to fix a join's order) on the payment-date join alone | 8.5 s | 17.8 s |
| `DIRECTED` on every inner join, the looked-up side first | 8.6 s | 8.0 s |
| The key kept as a column | 6.7 s | 14.1 to 14.6 s |
| **The key kept, and only the columns that are read listed instead of `*`** | **5.0 s** | **10.6 to 10.8 s** |

The last one is the form in the table above. It forces nothing: Snowflake still chooses each join's side itself.

**What does not help:**

- **Cluster keys.** They let Snowflake skip parts of a table on disk. The rows that hurt are made during the query.
- **Telling Snowflake how big the calendars are.** It then multiplies them sooner.
- **Listing the columns, for the time series statements.** 20 of the 215 change, 6.9 s of compiling becomes 6.6 s.

## The curves

### Why neither statement compiled

**Inside a recursion Snowflake does not share a `WITH` part.** Each read writes the part out again, through every level.
A chain of ten small parts, each reading the one before twice:

| Who reads the chain | Compile |
|---|---|
| a plain query | 0.32 s |
| a recursion's first step | 11.6 s |
| a recursion's repeated step | 10.7 s |
| **a fold (`REDUCE`), no recursion** | **1.2 s** |

Writing it differently inside the recursion did not help: one flat list of parts 8.8 s, each part kept by an `UNPIVOT`
10.8 s, the input gathered into an array 14.4 s, the parts moved into the branch that reads them 12.8 to 13.0 s.
Snowflake has no `AS MATERIALIZED` (a syntax error).

**The quote deltas have no recursion.** They invert a triangular matrix by squaring it again and again, seven parts one
on top of another and most reading the ones before twice, over a part that takes 10 s to compile alone. An `UNPIVOT`
does not help: it is the part that is compiled again, not a column.

How large each statement would be with every shared part written out at every read:

| | Characters written out |
|---|---|
| Quote deltas | 357 million |
| Curve bootstrap | 107 million |
| Exact deltas, the next largest | 2 million |
| The largest time series statement | 0.09 million |

### The bootstrap as folds

One row per set of quotes, no recursion:

- **The calendars, schedules and equation terms are gathered into one row,** so the statement reads them once. Read five
  times, the same statement took 27.5 s to compile, not 12.5.
- **An outer fold goes knot by knot.** Its state is the list of rates found so far.
- **An inner fold does the knot's Newton steps.** Its state is one number, the kind of state Snowflake folds fast.
- **A knot's numbers are named once,** by a list of one element handed to a lambda. Written once per Newton step
  instead, the first curve alone took 9.3 s to compile, not 0.9.
- **An `UNPIVOT` level sits between the first curve, the second curve's equations, the second curve and the answer.**

One limit shapes it: a lambda inside another lambda cannot read the outer one's arguments (error 904). It can read its
own and the row's columns.

| Sets of quotes (rates) | One statement, folds | Three statements, recursions, two stored tables | Lite's own SQL, 14 parts stored |
|---|---|---|---|
| 1 (23) | 13.5 to 20 s | 12.6 to 15.5 s | 21.6 s |
| 10,000 (230,000) | 15.4 s | 16.7 to 20.3 s | 26.7 s |
| 100,000 (2.3 million) | 31 to 37 s | 31 to 35 s | 32.4 s |
| 1,000,000 (23 million) | 198 s | 86 s | 152 s |

- All three give the same rates. At 100,000 sets the first two are the same to nine digits in every per-knot sum, and
  the last two match DuckDB's sampled rows to 3e-14.
- **Up to 100,000 sets, the single statement is as good as any.** Beyond that the recursion wins, because a fold reads
  its numbers out of arrays and Snowflake is slow at that: about 0.4 µs a Newton step against 0.15 µs.
- **On one set, DuckDB is over 40 times faster.** Snowflake spends its time compiling. For 100,000 sets DuckDB takes 12
  to 15 s on lite's SQL and 1.7 to 2.6 s by hand (`spikes/README.md`).

### The quote deltas as one fold

The matrix is triangular, so it never needed inverting. Each trade's system is solved from the last instrument to the
first, one fold a trade, reading the matrix once. The statement keeps lite's own first 17 parts and replaces the last
10. All 405 rows match.

**It should help on every database** (only Snowflake was measured): the squaring is likely also why lite itself needs
67 s to plan the statement.

## What was tried and dropped

**Storing the shared parts in temporary tables.** It works, on lite's own SQL and with nothing else changed: the
bootstrap in 21.6 s, the quote deltas in 22.5 s with one part stored. Storing only what a recursion reads is not enough
(over 160 s); every part that two of the resulting statements would write again has to be stored too. It was the plan
until the folds worked. The design for it is #240, which the user parked on 2026-12-11 for the same reason that holds
here: leaner SQL did better.

**Chaining the statements in one request (`->>`).** It rounds a `DOUBLE` to about 10 digits between statements. The rates
came out up to 8 parts in 100 million off, with no error. Not usable for prices. `RESULT_SCAN` of the statement before
is exact.

**Snowflake's threads.** It picks how many to use from how much it reads, not from how heavy the arithmetic is. One fold
over 100,000 rows took 3.7 s on one thread, and 0.6 s when the same rows came out of a larger table. The bootstrap's own
folds do spread.

## What lite would need

| Piece | Who changes | For which statements |
|---|---|---|
| A join key worked out from two or more tables is kept as a column of its level | lite, on Snowflake only, beside #429's rule | the first seven |
| The columns that are read are listed instead of `*` | lite, on Snowflake only | the first seven: 12% less compiling alone, 30% with the keys |
| The quote deltas solved by a fold | the pricing program, and lite's folds (below) | quote deltas, for every database |
| The bootstrap as folds | the pricing program, and lite's folds (below) | the bootstrap, on Snowflake |

**The curves are phase 2 of pricing** (version 1 is given its knots), so nothing has to be built for them now. Phase 2's
design should choose between two ways, with these numbers:

- **Folds, in one statement.** Lite's folds cannot say it yet (`spikes/BUGS.md`, 19 to 21, tried on both databases):
  - a fold that reads its state twice is refused when the state and the elements have different types;
  - on Snowflake, a fold that starts from a written `0.0` is refused;
  - a group's rows cannot be gathered into one list, which is where a fold gets its numbers;
  - a value read many times inside a fold's step is written out at each read (five Newton steps inside a fold came to
    133,781 characters). #423 does not reach inside a lambda.
  - On DuckDB the fold is 3 times slower than the hand-written recursion (7.5 s against 2.3 to 2.6 s for 100,000 sets),
    though faster than what lite writes today (16 to 20 s on one thread).
- **The shared parts stored** (#240, parked). The program stays as it is, on every database, and lite already stores
  them on ClickHouse. It costs a temporary table for each part, and the points #240's reviews left open.

## How it was measured

Each form ran over its own tables in a scratch schema, result caches off, and every row was compared with DuckDB's over
the same rows. `scripts/snowflake-by-hand/` holds three statements as they ran: `swap-prices.sql` (the join fix),
`bootstrap.sql` and `quote-deltas.sql` (the folds).

The other forms, the small tests and the scripts that write and time them are on the branch `claude/pricing-spikes`,
under `docs/records/pricing-2026-12-20/spikes/runs/snowflake-by-hand/`.
