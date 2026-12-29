# Step 2d: a JSON column in a table's own mapping (measured and tried 2026-12-29; not designed in full, not built)

A class one of whose properties is a document that a table's column holds (`firm: Binding s::Json : [db]PERSON.FIRM_DETAILS`), queried as it
is, with no mapping in Pure over it: `Person.all()->project([p|$p.firstName, p|$p.firm.addresses.name], …)`, in a filter, in a fetch. The
measure is legend-engine's own JSON column tests (`bazel build //spec:semi_structured_verdicts`).

## The measure, from a fresh run

On the code of step 2c (`claude/sleepy-cray-7wgmr2`, 2026-12-29): **33 of 156** are right, as on `main`.

## The trial: a query's own read takes the reader that a mapping's line takes

Step 2c's reader (`SourceQueries.asHeld`, its column arm) is asked only of a mapping's lines. `trial.patch` (four edits in `SourceQueries`, 57
lines of patch) asks it of the query's own reads too, where a path goes into a column's document and the read is not already written so:

| | Before | With the trial | With the trial and the tests' data read (below) |
|---|---|---|---|
| Legend-engine's JSON column tests (of 156) | 33 | **47**, none lost | **61**, none lost |
| Its mapping-feature tests (of 540) | 348 | 348 | |
| Its model to model and graph fetch tests (of 334) | 45 | 45 | |
| `Row.all()->project([x|$x.id, x|$x.doc.orders.item], …)`, the worked answer `ways/row_o` | refused | the mapping's own answer | |
| The 43 other questions of `ways` and `edges` | | none moves | |

So the answer to the question step 2c's page was to get a paragraph on: **yes, the way step 2c reads a column serves a table's own mapping
as it is.** The column's value is a record of the row, the row's key its place, and a read of the query's is a line's read. No second
mechanism.

What the trial leaves for the design:

- **When the rewrite looks at a query.** The trial looks at every query over a mapped class. It must look only where the mapping has a
  `Binding` line. A normalized set does not say so today (`MappingDefinition.ClassBinding.Relational` holds no line): the normalizer, which
  has the line (`PropertyMapping.binding()`), is to stamp it as a fact of the set, as it stamps a set's pinned properties, so that no set's
  code is compiled to tell.
- **Once only.** A query the rewrite has written is resolved again, and must not be written again: the trial leaves a read alone that
  already reads a document's own (`$held:`), and one that comes to the program's own path.
- **A fetch straight over the table's class** (`Row.all()->graphFetch(#{Row{id, doc{first, orders{item}}}}#)`, `ways/row_g`) stays refused:
  the graph builder reads the document as an embedded object. It takes the step that step 2c put on the table's rows.
- **"Is it there" straight over the table's class** (`Deal.all()->filter(d|$d.body.dates->isEmpty())`), refused today.
- **One item of a list, by its place.** `firm.addresses->filter(a|…)->first().name` and `->at(0).name` are how a query takes "the primary
  address" out of a list, and seven of legend-engine's tests ask it. A document's list has an order, which rows of a table have not, so the
  first is the first. A value of the first is answered since 2026-12-29 (below); `at(n)`, and what else is read of the first, is refused.

## The tests' data: a quoted cell whose quotes are written `\"`

Seventeen of the tests, and the 15 stress services `SJ_`, stop before any query runs, at their CSV: a JSON cell is written
`"{\"legalName\": \"Firm X\"}"`. Legend-engine's loader of these tests reads it: `setUpDataSQLsV2` (`toDDL.pure:198`) calls `parseCSV`,
which is `CSVFormat.RFC4180.withEscape('\\')` (`CsvParseHelper.java:29`, read from the pinned source). Lite's reader (`CsvSeed.records`,
register S191, the ruling of 2026-11-10: "faithful to the real data") reads a quote inside a quoted cell where it is written twice, and
refuses anything else by name. `csv-trial.patch` (two edits in `CsvSeed`) reads `\"` and `\\` inside a quoted cell: with it and the trial
above, on the code that has the fix below, **61 of the 156** are right, none lost. A change to the reader amends a row the user ruled, so it is theirs to rule.

## What the tests found once their data loaded

- **The first of a list, passed over. Fixed 2026-12-29.** `…->filter(a|…)->first().name` answered with every item that matches, not the
  first. The reader of rows passes over `first()` and `head()` of a list that a row leads to, as legend-engine's SQL over tables does
  (`pureToSQLQuery.pure:10543`, `processNoOp`; lite's `SyntheticHeads.filterBehindToOne`; the "not right yet" of difference 46). In a query
  over tables that is the recorded answer. In a line of a mapping in Pure it is wrong on any source, and it was answered: over tables on
  `main`, over a JSON document since #727, over a column since step 2c (`v: $src.orders->filter(o|…)->first().item` gave both items, and
  a fetch gave the source's object twice). Refusing the shape lost one of legend-engine's own tests, whose line is this very idiom
  (`testConflictVariableInMapping`: `$src.employees->filter(x|…)->first().firstName`) and whose data has one match. So it is answered:
  a value that each object of the list has (a property of `[1]`), read of the first, is the first of the list's values, which the reader
  answers as a question of the whole list, one value for each source object. What else is read of the first where the reader would pass
  over it is refused by name (`SourceQueries.firstOfAList`: a `map` or a `filter` of it, a property an object may lack, an object it
  holds, a `toOne()` of it). A fetch of the object the line gives, and `exists`, `isEmpty` and `size` of it, answer as before, and were
  right. Recorded: `worked-answers/first-of-a-list.txt`, 23 questions over a document, a column and tables; three recorded refusals now
  answer (a column of the first of a sorted list), as the fetch recorded beside each does. **For the user:** those three moved answers.
- **A difference from legend-engine, for the user.** `p|$p.firm.addresses->filter(a|…).name` as a column: legend-engine's JSON column
  tests expect only the people with an address that matches (`testSemiStructuredArrayFilterOnly`, `…FilterMap`); lite answers every person,
  with no value where none matches, as it does for a list over tables. What Pure says, and what legend-engine says over tables, is to be
  read from the pinned sources before the row is written.

## What stops the other 95, with the trial and the data

| Tests | What stops them | Whose |
|---|---|---|
| 12 | a property of an object in a list, in a filter or a count (`firm.addresses->filter(a|$a.name == …)`, `->size()`) | this step |
| 7 | a read of several steps that the old reader still gets first | this step |
| 6 | a filter, a fold or a map over a document's list | this step |
| 5 | one item of a list by its place (`firm.addresses->at(0).name`) | this step |
| 1 | the first of a filtered list, right but for how the value of a person with no match is written (`null` in legend-engine's text, nothing in lite's) | `FOLLOW-UPS.md`, after this |
| 2 | the rows with no match, above | the user's ruling |
| 17 | `explodeSemiStructured` in a mapping (one row for each item of a list) | a step of its own, after this |
| 36 | an object's class read from the document: `match` (14), `typeName` and `@type` (12), a subclass's property (10) | step 5 |
| 9 | one of a kind: two `array_size` over values with a null, `array_first`, `parseJson`, two unions over a column, two enumerations written as their names, one column name that is not found | `FOLLOW-UPS.md`, after this |

**The finish line:** 47 with the trial's edits made properly, 61 once the tests' data is read; the 30 marked "this step" are its aim,
counted again when its design is written; 91 of 156 if all of them answer.
