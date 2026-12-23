# A step that reads a class is written once in the SQL, however often it is read (2026-12-23)

Not yet signed off.

## The problem

A step that a program names and reads twice (a `let` of rows) is written once in the SQL, and its reads name it. If a
class query is anywhere in the step, it is written out again at each read, and steps that read steps multiply:

| Steps over `Person.all()`, each joined to the one before it | The SQL | Reads of the table |
|---|---|---|
| 4 | 2,434 characters | 16 |
| 8 | 54,927 | 256 |
| 12 | 1,147,989 | 4,096 |

This is the first half of bug 28 of the list the pricing spikes made (`docs/records/pricing-2026-12-20/spikes/BUGS.md`),
and dunstanm's #108 asked for it before that. It now shapes the pricing library. The library reads one class,
trade-capture's `TradeVersion`, for a trade's side and status, whose codes only its mapping knows. Read first, where it
belongs, it made the library's SQL 1.8 million characters. So it is read last, in two places, and two flags travel
through the steps before it. The last step of a book's scenarios then cannot start from a step that is kept: with the
library's next product added, DuckDB runs it on one core.

## The rulings it rests on

- **A `let` binds one value** ("lets bind eagerly, as Pure does", 2026-11-12).
- **A relation read twice is written once** (`lowering.SharedRelations`, 2026-11-04). This is that rule for the
  relations it missed.
- **The bug list:** "We should definitely fix all of these bugs" (the user, 2026-12-21).
- `2026-12-22-planning-visits-once.md` left this out: "Fixing that changes SQL, so it is a design of its own."

## The approach

The resolver turns a class query into a query of its table. It did so at each read, so the lowering met a new object
each time and could not see one relation read twice. Now it remembers what each relation became, and gives that back at
the next read (`StoreResolver.resolveNode`, some fifteen lines). The lowering is as it was.

It remembers by the relation *and* by the context it was read in: its mapping and its runtime. One step can be read under
two mappings, and is then two.

## What it gives

- **The twelve steps above** come to 1,810 characters and one read of the table, and plan in 0.01 s in place of 1.9 s.
- **The pricing library is simpler.** The trade's side is read first, with the rest of the trade, and the flags go. With
  cashflows that another system booked, its next product, in it:

| | Without | With |
|---|---|---|
| SQL of a book's values | 81,554 characters | 80,996 |
| SQL of its values and deltas | 102,471 | 101,869 |
| SQL of its values under scenarios | 116,543 | 111,922 |
| A book of 10,000 swaps under 520 scenarios, on DuckDB with four threads | 2.5 to 3.5 s | 1.2 to 1.3 s |

**What changes for other programs:** one that reads a class-based step twice gets it once, as it already does for a
table's. A database that works such a step out whole before its reads (PostgreSQL does) then does so for these too, so a
filter on one read no longer reaches into it.

## What it will not do

- **Change an answer.** A test that shows one is a defect of this change.
- **Fix the other half of bug 28.** A step read inside a filter is still written inside that filter, at each read.
- **Find two queries that are alike.** Only a step the program names is one step.

## The proof

- **`LetSharingTest`**, on DuckDB, H2 and SQLite: forty steps over a class query, each reading the one before it twice
  (joined, grouped, windowed, in a union), written by the query and by a function, read the table once, and three give
  the right rows. With the change taken out, it never plans. One step read under two mappings gives each mapping's
  rows; remembered without the mapping, it gave wrong ages, and the test said so.
- **Every lane a PR runs,** with no answer moved and no SQL pin risen.
- **The pricing library's own answers** against QuantLib, on the change that follows this one.

## Tier and landing

Tier 2 (`core/`). One PR, with its review. The pricing library's part lands after it, with booked cashflows.
