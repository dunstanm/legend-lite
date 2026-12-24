# A ~distinct set was distinct by the wrong things (a wrong answer)

**What named it.** `CM_Case_Distinct`, of the class-mapping generator: `~distinct` over `case(equal(KIND, 'E'), 'staff',
'other')`. Lite answered 7 rows, legend-engine and the calculator 6. No row of the corpus had it.

**What was wrong.** The set was distinct by the columns its expressions read, so two rows that compute one value stayed two.
And a join no query read was dropped with its key, so rows that differ by the key became one.

**The rule** (legend-engine 4.145.0, asked for each shape in the tests). A `~distinct` set is distinct by its columns, the
values its expressions compute, and the main table's columns its joins start from, whatever the query reads. An
enumeration counts by its code: two codes of one value are two rows.

**What changed.** The values are computed beneath the distinct and read back above it. The joins' keys are in it.

**What is refused more.** A set one of whose lines lite cannot compute is refused at every query of it, not only where the
line is read: without the value, which rows are one is not known.

**The owner's ruling** (2026-12-24, "Yes, both (Recommended)", passed on by the coordinating session): the refusal
above stands, and the SQL size pins of upstream's `distinct` family rise by the keys the rule adds, 6051 to 6159
characters on DuckDB and 7516 to 7630 on H2 (`spec/src/test/resources/rcorpus/lean-sql-baseline.tsv`).

**What is left.** Legend-engine refuses every graph fetch of such a set ("Store distinct not allowed in graph fetch
flow"); lite answers one, as before, but a fetch through an association, which failed with an internal message and is
now refused by name: the fetched rows are the distinct values, and the association's key is none of them.

**Tests.** `DistinctMappingIntegrationTest`. `MappingNormalizerTest` expects the join's key beside its slot.
