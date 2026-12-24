# A property declared a list is fetched as one

**What was wrong.** A property its class declares a list (`names: String[*]`) may be mapped to one column, or to one
value of a source object. A graph fetch wrote that value alone, `"names":"Ann"`, and `null` where there was none.
legend-engine 4.145.0 writes `"names":["Ann"]` and `"names":[]`, over a relational mapping and a model-to-model one, at
the root and in a child. Nothing said so.

**How found.** Three of legend-engine's own model-to-model tests (`multiplicities`), once lists in a JSON record were
read as lists.

**What changed.** A fetched property's leaf says how many values the class declares, and a leaf declared a list that
the mapping gives one value is written as the list of it, without an empty one. On H2, which has no list filter, a list
written with one element is that list or the empty one.

**Not changed.** A table's cell holds the value, as legend-engine's does. A `String[1..*]` property on one column stays
refused (register `relational-mapping-type-at-compile`).

**Tests.** `ListOfOneValueTest`, on DuckDB, H2 and SQLite.
