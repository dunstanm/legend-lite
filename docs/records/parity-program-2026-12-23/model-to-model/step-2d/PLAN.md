# Step 2d: a JSON column in a table's own mapping (measured and tried 2026-12-29; not designed in full, not built)

A class one of whose properties is a document that a table's column holds (`firm: Binding s::Json : [db]PERSON.FIRM_DETAILS`), queried as it
is, with no mapping in Pure over it: `Person.all()->project([p|$p.firstName, p|$p.firm.addresses.name], …)`, in a filter, in a fetch. The
measure is legend-engine's own JSON column tests (`bazel build //spec:semi_structured_verdicts`).

## The measure, from a fresh run

On the code of step 2c (`claude/sleepy-cray-7wgmr2`, 2026-12-29): **33 of 156** are right, as on `main`.

## The trial: a query's own read takes the reader that a mapping's line takes

Step 2c's reader (`SourceQueries.asHeld`, its column arm) is asked only of a mapping's lines. `trial.patch` (four edits in `SourceQueries`, 57
lines of patch) asks it of the query's own reads too, where a path goes into a column's document and the read is not already written so:

| | Before | With the trial |
|---|---|---|
| Legend-engine's JSON column tests (of 156) | 33 | **47**, none lost |
| Its mapping-feature tests (of 540) | 348 | 348 |
| Its model to model and graph fetch tests (of 334) | 45 | 45 |
| `Row.all()->project([x|$x.id, x|$x.doc.orders.item], …)`, the worked answer `ways/row_o` | refused | the mapping's own answer |
| The 43 other questions of `ways` and `edges` | | none moves |

So the answer to the question step 2c's page was to get a paragraph on: **yes, the way step 2c reads a column serves a table's own mapping
as it is.** The column's value is a record of the row, the row's key its place, and a read of the query's is a line's read. No second
mechanism.

What the trial leaves for the design:

- **When the rewrite looks at a query.** The trial looks at every query over a mapped class. It must look only where the mapping has a
  `Binding` line, told from the mapping's definition as `mayLeadToPure` tells its own case, with no set's code compiled.
- **Once only.** A query the rewrite has written is resolved again, and must not be written again: the trial leaves a read alone that
  already reads a document's own (`$held:`), and one that comes to the program's own path.
- **A fetch straight over the table's class** (`Row.all()->graphFetch(#{Row{id, doc{first, orders{item}}}}#)`, `ways/row_g`) stays refused:
  the graph builder reads the document as an embedded object. It takes the step that step 2c put on the table's rows.
- **"Is it there" straight over the table's class** (`Deal.all()->filter(d|$d.body.dates->isEmpty())`), refused today.

## What stops the other 109, with the trial on

| Tests | What stops them | Whose |
|---|---|---|
| 12 | a property of an object in a list, in a filter or a count (`firm.addresses->filter(a|$a.name == …)`, `->size()`) | this step |
| 7 | a read of several steps that the old reader still gets first | this step |
| 6 | a filter, a fold or a map over a document's list | this step |
| 5 | one item of a list by its place (`firm.addresses->at(0).name`) | this step |
| 17 | **the test data**, not the query: a quoted cell whose quotes are written `\"` (`"{\"legalName\": \"Firm X\"}"`), which legend-engine's loader reads and lite's refuses by name (`CsvSeed`, register S191). The 15 stress services `SJ_` stop at the same place | a ruling's: below |
| 17 | `explodeSemiStructured` in a mapping (one row for each item of a list) | a step of its own, after this |
| 36 | an object's class read from the document: `match` (14), `typeName` and `@type` (12), a subclass's property (10) | step 5 |
| 9 | one of a kind: two `array_size` over values with a null, `array_first`, `parseJson`, two unions over a column, two enumerations written as their names, one column name that is not found | `FOLLOW-UPS.md`, after this |

**The finish line:** 47 with the trial's four edits made properly; the 30 marked "this step" are its aim, counted again when its design
is written; 77 of 156 if all of them answer.

**For the user, before the 17 of the test data:** lite reads a test's CSV as legend-pure's own format does (a quote inside a quoted cell is
written twice), and refuses anything else by name, by the ruling of 2026-11-10 ("faithful to the real data"). Legend-engine's tests of JSON
columns write the quotes of a JSON cell as `\"`. What legend-engine's loader does with them is to be read from its pinned source first; a
change to the reader is the user's to rule. It would give these 17 tests their data, and the 15 `SJ_` services theirs.
