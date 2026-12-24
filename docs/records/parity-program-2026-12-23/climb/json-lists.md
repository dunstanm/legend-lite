# A list inside a runtime's JSON is a list

**What was wrong.** A class whose objects a runtime gives as JSON (`JsonModelConnection`) may declare lists: of values
(`tags: String[*]`) and of objects (`firms: Firm[*]`). Lite read each property of a record as one value. A fetch of the
list answered its text (`"tags":"[\"x\",\"y\"]"`), `size()` was 1, `contains('x')` was false, and a property read through a
list of objects (`$src.firms.name`) was null for every record. Nothing said so.

**Measured.** 68 transforms of a model-to-model mapping over such a class, each asked of legend-engine 4.145.0 and of
lite, over a record that has everything, one with empty lists and one without them:

| | right | wrong, silently | refused |
|---|---|---|---|
| before | 5 | 34 | 29 |
| after | 49 | 0 | 16 |

The other three after: two lists of date-times, which lite writes with its nine digits of a second as it writes any,
and an `average` legend-engine cannot compile.

**What changed.** A property the class declares a list is cast as one (`toMany(@T)`, which lite has for a JSON column).
A property read through a list of objects is read from each: a list's own lists are joined into one, an absent optional
value gives nothing. An absent or null list is the empty list, and a fetch writes `[]`. One value where the class
declares a list (`"tags":"x"`) is the list of it, as legend-engine's reader takes it (its `multiplicities` tests).
`toOne()` of a list is its one element, checked. A record's inherited properties are read; they were refused. On SQLite
a JSON list of Booleans read as nulls.

Two of the refusals were not about JSON, and a change of their own answers them, for any query: an `if` with a list on
one side and one value on the other, and the `name` of an enumeration's value inside a lambda. Both ended in the
database's own error (24 of 32 plain queries asked).

**Refused by name, as before** (16 of the 68):
- a list of objects as a value: `$src.firms->size()`, `->map(f|...)`, `->filter(f|...)`, `->exists(f|...)`, `->first()`,
  and a derived property of a nested object. The lists of the design in pull request 486 are to answer them;
- `filter` and `take` over a list of values;
- an association's end read through a list of objects (`$src.firms.staff.name`), silently null before.

H2 refuses these lists as it refuses lists elsewhere: `lanes/h2.txt` names the tests.

**Tests.** `JsonM2MIntegrationTest`: `aListOfValuesIsAList`, `oneValueOfAListIsAListOfOne`, `aListIsAskedLikeAnyOther`,
`aPropertyIsReadThroughAListOfObjects`, `whetherThereAreObjects`, `aQueryFiltersOnAList`,
`aListOfObjectsAsAValueIsRefused`. `ScalarFunctionIntegrationTest`: `anIfWithAListOnOneSideIsAList`,
`anEnumerationValuesNameInsideALambda`.
