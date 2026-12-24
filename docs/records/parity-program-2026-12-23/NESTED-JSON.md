# Model-to-model over a JSON record with objects inside it (from 2026-12-24)

The design: `docs/designs/2026-12-23-parity-program.md`, part 4. The generator is `scripts/corpus/nested.py`; its services
are `stress::NJ_*` in `99-nested-services.pure`.

- **A shape** is what a mapping reads of the nested objects: an object, a list of them, two levels of them; a property
  computed in the child's set; a filter in the parent's line, in the child's `~filter` or in the root's; sizes, values
  flattened out of the objects, the first of a list; a filter of the query. 28 of them, over five records that among them
  leave the object out, say `null`, hold an empty list and hold a null.
- **Each is a graph fetch by four routes:** the JSON given as the service's test data; the connection's own; over a second
  mapping that copies the objects; beneath one. A chain reads its connection's JSON, and two more give it as test data.
  And each is a projection, one of them to a Relation too: 143 services.
- **The answers** are computed in the same file from the records and each line's own Python. A projection's rows are what
  legend-engine answers of the same projection over a relational source: a row for each value, and one where there is
  none.
- **On legend-engine** 110 of the 114 graph fetches answer the same. The other four filter in the query over a chain
  (F179). It refuses all 29 projections over a JSON connection (F178).

**What lite does with them** (2026-12-24, DuckDB): refuses all 143.

| Tests | Cause |
|---|---|
| 76 | a line that reads a list of nested objects (`m5-m2m-transform-over-a-to-many`) |
| 56 | a line that reads a nested object, or a filter or a map in a line (`m5-m2m-transform`) |
| 4 | a projection two levels into a nested object |
| 2 | a query's filter through a model-to-model object (`m5-m2m-nested-set`) |
| 2 | a model-to-model object used as a whole value, in a query's filter over a chain |
| 2 | the test runner: a JSON document is taken for a runtime of one JSON connection, not for a chain of mappings |
| 1 | the first of a list fetched over a chain (`q-graph-fetch`) |

    before: features in scope 197: right in lite 179; pairs right in lite 1891 of 2004; tests 6581
    after:  features in scope 213: right in lite 179; pairs right in lite 1891 of 2076; tests 6724
