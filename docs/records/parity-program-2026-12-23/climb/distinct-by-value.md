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

**What is left.** Legend-engine refuses a graph fetch of such a set ("Store distinct not allowed in graph fetch flow"); lite
answers it, as before.

**Tests.** `DistinctMappingIntegrationTest`. `MappingNormalizerTest` expects the join's key beside its slot.
