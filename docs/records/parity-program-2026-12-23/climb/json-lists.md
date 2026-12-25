# A property is read through a list of objects in a runtime's JSON

**What was wrong.** A class whose objects a runtime gives as JSON (`JsonModelConnection`) may declare a list of objects
(`firms: Firm[*]`). A property read through one (`$src.firms.name`) was computed over nothing until the runtime's JSON
was read from the runtime (`json-connections.md`), and refused by name since; so was whether such a list is empty.
(A list of plain values, `tags: String[*]`, is read since #535.)

**What changed.** The property is read from each object: a list's own lists are joined into one, and an object without
an optional value gives none. One object where the class declares a list is the list of it, as legend-engine's reader
takes it, and an absent or null list is empty. `isEmpty()` and `isNotEmpty()` of the list count its objects. A plain
list below an object (`$src.main.tags`) is read by the same native as one at the top (`valuesIn`).

What the class says is held, as legend-engine holds it: a required object or value the JSON does not give raises where
it is read through, and so do fewer or more objects than the multiplicity allows. What is required is required of the
object above it: below an optional object that is not there nothing raises, and below one that is, what its class says.
Each object of a path is checked once, on its plain path: until then the statement doubled with every required level.

A date read through a list is read as any date of a JSON source is (`ListEncodings.valuesIn`): by its own offset, and
refused where the database would cut its digits.

A list projected (`project([x|$x.tags], ['t'])`) has a row for each value, and one with an empty cell where it has none,
as any to-many property has. Lite put the list in one cell, for a list of plain values too.
Two lists projected side by side are refused by name, as two to-many values in one projection are: which value of one
stands beside which of the other is not said. Lite put each in its cell.

**Measured.** 50 transforms over such a class, asked of legend-engine 4.145.0 and of lite, over a record that has
everything, one with empty lists, one without them and one with nulls:

| | same rows | both refuse | other rows | lite alone refuses | legend-engine alone refuses |
|---|---|---|---|---|---|
| before | 1 | 5 | 0 | 44 | 0 |
| after | 38 | 4 | 2 | 5 | 1 |

The two: a date-time, written with nine digits of a second as lite writes any, and `average()` of an empty list, which
lite leaves empty and legend-engine's Java makes 0.0. The one: a null among a list's objects, an optional property read
of it, where legend-engine raises for a required property nothing reads.

84 more, of required and optional objects below one another, each there, absent, null or without its own object: 57 the
same rows, 27 refused by both. A null among a list's objects is one that gives nothing: an optional property read of it
is no value, a required one raises.

In the stress corpus 28 refused tests answer the rows they expect, and none turns wrong.

**Refused by name.** A list of objects as a value (`$src.firms->size()`, a fetched child); `map` and `filter` over a list
inside a transform; a computed property of each object; an association's end read through a list. H2 refuses these lists
as it refuses lists elsewhere: its floor file has a line for each test.

**Seen beside it, open.**
- `$src.firms.size->count()` is refused with a raw message (`serialize leaf 'p' references column 'aggregate
  ...count''`); `size()` answers.
- `$src.a.b->isEmpty()`, where the object asked about is itself inside another, is refused with a raw message ("The type
  ... is not supported yet!").
- `average()` of an empty list in a model-to-model transform: legend-engine's Java gives 0.0, lite nothing (S19 is about
  the relational one only).

**Tests.** `JsonM2MIntegrationTest`: `aListOfValuesIsAList`, `oneValueOfAListIsAListOfOne`, `aListIsAskedLikeAnyOther`,
`aPropertyIsReadThroughAListOfObjects`, `aReadThroughAListOfObjectsIsComputedOver`,
`aDateOfAnObjectOfAListIsReadWithItsOffset`, `anObjectOfAListIsWhatItsClassSays`, `whatIsRequiredIsRequiredOfTheObjectAbove`,
`theChecksOfAPathAreWrittenOnce`, `whetherThereAreObjects`, `aQueryFiltersOnAList`,
`aProjectedListHasARowForEachValue`, `aListOfObjectsAsAValueIsRefused`.
