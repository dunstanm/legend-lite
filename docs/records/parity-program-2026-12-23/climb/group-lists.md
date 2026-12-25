# A group read as a list

**The rows.** `VG_LastName` and `VGN_LastName`: `groupBy(~[k], ~[r: x|$x.v : y|$y->last()])` was refused with an internal
message ("an instance literal has no row scope for $y").

**What was wrong.** A reduce was lowered as an aggregate of the database's, or as arithmetic and conditions over several.
One that reads its group in any other way had nowhere to read it from: `last`, `at`, `sort()->first()`,
`filter(...)->sum()`, `contains`, `isEmpty`, `exists`, `forAll`, `fold`. Of 42 shapes asked, 16 answered.

**What changed.** The group's select lists the values under the aggregate's own name, and a select over that one computes
the reduce on the list, as any calculation over a list. Two selects because SQLite and Postgres read a list by a query of
their own, where a window written inside would see one row; DuckDB merges a window's two, and computes a list read twice
once. Windows (`extend(over(...))`, with or without an order and a frame), `aggregate` and `extend` over the whole relation
are the same code. The absent values are left out, as Pure's collections hold none.

A reduce the database's own aggregates compute stays theirs: reducers over the group's own values, whether the group
holds a value, and what is computed of those (`aggregate-under-a-scalar.md`). One place says which (`GroupLists.listed`,
by `reduces` and `holdsAValue`), and the lowering of those asks the same two.

`$y->filter(z|$z > 2)->sum()` over a group none of whose values pass is 0, Pure's sum of nothing; `$y->sum()` over a
group with no values is the database's, and gives nothing, as before.

**The answers** are Pure's. legend-engine answers `first`, `last`, the plain reducers and conditions over them, and
refuses the rest. One answer differs from its: `last()` of a group whose last row holds nothing in the column is the
last value there is, where legend-engine answers nothing. `first()` answered so already (register S18): a Pure
collection holds no empty value.

**Measured.** 64 shapes, over groups, windows and whole relations and over an `if` with a list
(`if-with-a-list.md`), on `main`, with the change and on legend-engine 4.145.0: 44 that were refused answer, the 17 that
answered are as they were, 3 are refused as before. legend-engine answers 15 of them, 13 the same as here. The other
two: `last()` above, and `$y->sum() / $y->size()` over a group with no values, which raises "Division by zero" here, as
on `main`, and is nothing there. Of the new answers 40 are also as computed apart from both, by Pure's rules.

40 reduces in seven places (a group, two windows, `aggregate`, `extend`, `pivot`, `reduce()`), beside `main` on DuckDB,
H2 and SQLite: none of what `main` answers is lost or moves, and 62 more answer on DuckDB and on SQLite.

**Left, refused by name:** a group's whole rows as a list (`x|$x : y|$y->filter(z|$z.v > 2)`), and a list read inside
`pivot` or the relation's `reduce()`. H2 has no list encoding in lite yet and refuses by name.

**Counts.** Two stress tests refused, now the same. No size pin moves.

**Tests.** `AggregateUnderAScalarIntegrationTest.whereverAReduceStands` holds `main`'s answers; `GroupAsAListTest` on DuckDB and SQLite; two shapes of `WindowReadThroughAList` on DuckDB, SQLite and Postgres.
