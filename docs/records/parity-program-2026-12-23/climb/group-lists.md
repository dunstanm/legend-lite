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

**The answers** are Pure's. legend-engine answers `first`, `last`, the plain reducers and conditions over them, and
refuses the rest, so nothing here can differ from it.

**Left, refused by name:** a group's whole rows as a list (`x|$x : y|$y->filter(z|$z.v > 2)`), and a list read inside
`pivot` or the relation's `reduce()`. H2 has no list encoding in lite yet and refuses by name.

**Counts.** Two stress tests refused, now the same. No size pin moves.

**Tests.** `GroupAsAListTest` on DuckDB and SQLite; two shapes of `WindowReadThroughAList` on DuckDB, SQLite and Postgres.
