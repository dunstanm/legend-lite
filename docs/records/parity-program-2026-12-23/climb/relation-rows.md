# Test data as a relation's rows (EMIT: 89 tests)

**What the rows named.** 89 of EMIT's tests, "test data given as a relation's rows": `Relation #{ schema.table: ... }#`
where a store's data goes.

**What was missing.** The runner filled a store's tables from `Relational` data alone.

**What changed.** Each relation's rows are the CSV table they stand for: its path the schema and the table, its columns
the header, as legend-engine's `RelationalConnectionFactory` reads them. A service's, a mapping's and a function's tests
all take it, and through a reference to a data element too.

**What a relation's text may hold,** as legend-engine loads it: blank lines after the last row, or its `;` on a line of its
own, are nothing; a cell past the columns, and a path's part past the table, are not read. The parser keeps a blank line as
the row of one empty cell it is in legend-engine's grammar, where it left the line out.

**Refused by name.** A path that names no schema, a row of fewer cells than the relation has columns, and a blank line
before a row; legend-engine fails all three.

**What is left.** A relation's columns on the line of its path (`default.T: ID,NAME`), which legend-engine reads and lite's
parser refuses.

**Tests.** `ServiceTestRelationRowsTest`, its verdicts legend-engine's.
