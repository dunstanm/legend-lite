# Test data as a relation's rows (EMIT: 89 tests)

**What the rows named.** 89 of EMIT's tests, "test data given as a relation's rows": `Relation #{ schema.table: ... }#`
where a store's data goes.

**What was missing.** The runner filled a store's tables from `Relational` data alone.

**What changed.** Each relation's rows are the CSV table they stand for: its path the schema and the table, its columns
the header, as legend-engine's `RelationalConnectionFactory` reads them. A service's, a mapping's and a function's tests
all take it, and through a reference to a data element too.

**Refused by name.** A relation whose path is not a schema and a table.

**Tests.** `ServiceTestRelationRowsTest`, its verdicts legend-engine's.
