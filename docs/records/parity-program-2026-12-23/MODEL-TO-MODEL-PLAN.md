# Model to model: the execution plan (2026-12-26)

The plan of record for the rest of model to model. The user, 2026-12-26: "Let's write this down as the formal execution
plan / does it have enough information and resarch to be implementable?" And on 2026-12-27, asked whether to go ahead with
it, the rule for a property with no line (2a) among it: "Didn't we write a plan?  Did something change?  If so let's hash
it out so we can go go go". Nothing had changed.

It builds the signed design, `docs/designs/2026-12-24-model-to-model-whole.md`: a query over a class mapped in Pure is
rewritten into the same query over its source, and the ordinary planner answers it. **Over tables and over a JSON document
that is done; what still falls to the old code is under "The old code goes with the steps".** What is found on the way goes
to `FOLLOW-UPS.md`. A step is ticked here by the pull request that lands it.

## Is there enough to build it?

| Step | What | Enough to build? |
|---|---|---|
| 1 | Merged classes, links between mapped classes | **Landed**, #696 |
| 2 | Objects inside JSON; a property with no line | 2a: **landed**, #716. 2b, a JSON document: **landed**, #727. 2c: **yes**, a prototype exists |
| 3 | Checked fetch with its source record | **Yes.** A prototype exists; 38 of legend-engine's tests lack only that record |
| 4 | Other ways to fill an object | **In part.** Three of its five parts have prototypes; two need a one-page design first |
| 5 | Subtypes | **In part.** The prototype answers 12 of 28 tests; the rest needs design, and one decision |
| 6 | Small gaps | The causes are known; no fix has been tried |
| 7 | The edge-case list | Most have their query and right answer, some are to be asked again first; one fix is built |

## Where it stands

The first four rows are measured; the others are "at least". Steps 4 to 6: from prototypes or from a count of causes, and
set here before the step starts.

| After | Features from tables (of 94) | Features from JSON (of 94) | Nested JSON stress tests (of 242) | Legend-engine's own tests (of 231) |
|---|---|---|---|---|
| Before step 1 | 79 | 42 | 42 | 31 |
| Step 1 | 82 | 43 | 42 | 31 |
| Step 2a | 86 | 45 | 42 | 31 |
| Step 2b | 86 | 86 | 232 | 44 |
| Step 3 | 86 | 86 | 232 | 80 |
| Step 4 | 89 | 91 | 232 | about 91 |
| Step 5 | 89 | 91 | 232 | about 103 |
| Step 6 | 89 | 91 | 234 | about 120 |

- **Features:** 54 features, basic to advanced, each asked from tables and from a JSON document, as columns and as
  nested JSON (188 questions): `core`'s worked answers `mapped-features`, what lite refuses held there as refused.
  `model-to-model/features.py` writes the questions and the right answers, worked out from the rows apart from lite; it
  goes with the last refusal. Legend-engine 4.145.0 was asked the 43 nested JSON ones over JSON: 38 answers are as here.
  The other five: it merges all records into one object, where lite makes one for each (signed); it writes `null-null`
  for a computed property whose inputs the query does not fetch; it fails inside on an object made in a line; and two it
  cannot be asked in this form.
- **Nested JSON stress tests:** the `NJ_` rows of `scripts/corpus/parity/stress-rows.tsv`.
- **Legend-engine's own tests:** family `model-to-model` of `bazel build //spec:model_to_model_verdicts`. 56 of the 231
  are out of this plan ("Out of the plan").

## What Pure says

The user, 2026-12-26: "A useful thing to do when you think engine might have a bug or wrong/illogical answer is to try
same thing in pure - pure sometimes has better m2m support or more correct". So a doubtful answer is asked of both,
before it becomes an expected one. Pure here is legend-pure 5.99.0's interpreter; a mapping is run by legend-engine's
own executor written in Pure, `core/store/m2m/inMemory.pure` (`bazel run //tools/reference:pure_ask -- FILE.pure`, about
15 seconds).

| Asked | Pure | Legend-engine | So |
|---|---|---|---|
| A property with no line, the source having one of the same name | the source's value | the same | lite fills it: step 2 |
| A sum, or a joined text, of nothing | `0`, `''` | the same over JSON; null in its SQL (F82) | over JSON `0` and `''`. Over tables null, as signed, until the user says otherwise |
| A column of an object none of whose lists has a value | one empty row | cannot make a table from JSON | one empty row: the five stress tests thought wrong are right |
| A dated class made from one that keeps no dates | the object, at any date | the same over JSON; nothing over tables | asked of the user ("What the user decides", 6) |
| `extends` between two Pure sets | refused by name | accepted, and nothing taken from the set extended | lite's refusal stays; it left this plan |
| Two lines for one plain value | the last line's | refused | lite's refusal stays |
| Several lines of objects | put together, line by line | the same, but a line to a set the class's root leaves out is dropped with no error | Pure's: step 4 |
| One object for each item of a list | one each; two lists go side by side | one each | step 4 |
| `first`, `take` or a filter over objects made so | applied to them | passed over | applied, as ruled |
| An object made in a line | the object, where its class is mapped | fails inside when it is fetched | step 4 |
| A merge | fails for more than one object | one object, of the first of each | the signed design's: one for each record |
| `match`, `instanceOf`, a cast on a list of subtypes | answers each | in part | Pure's are step 5's expected answers |
| `!=` over a list its filter empties | the object is kept | the same | step 7: lite drops it |
| `Firm.all().people->…` as rows | the people | | step 7 |

## The steps

### Step 1. Merged classes, and links between mapped classes (landed: #696)

**Gives:** one class filled from two sources, and links between two mapped classes, over tables: 33 more stress tests
right. And two things repaired that #665 and #682 had lost: a list its set's own `~filter` empties, under `!` or `!=`,
no longer drops the object, before a graph fetch too; and a list behind an object that its set's `~filter` may leave
out is answered.

**Done when:** its checks pass, one review passes, and nothing `main` answers right is lost.

A filter that the query or a line writes stays as `main` has it: the change to those, built in `3da18ef86d`, breaks two
old tests over plain tables, and is step 7's.

### Step 2. Objects inside JSON, and a property with no line

**Gives:** `{"id": 1, "firm": {"name": "Acme"}, "orders": [{"item": "pen"}]}` can be mapped, filtered and fetched as
tables can.

Three pull requests:

**2a. A property with no line** (landed: #716) takes the stored property of the same name that the source class itself declares,
where the target's type and multiplicity can hold it, as Pure and legend-engine have it. An inherited one, a computed one
and an object do not, and neither does one that the source's own mapping leaves out: the property is then empty, and
refused where it is required. Before it a required one was refused and an optional one `null`.
- The rule is `ResolvedPure.taken`; what a source's objects have is asked of the rows a line leads to (`SourceRows`), where
  #665 asked their class's default set, and lost the value of a line that names another. Where the source is itself mapped
  in Pure that loss stands until 2b (`FOLLOW-UPS.md`, section 2).
- Three answers of #696's own `mapped-unions.txt` changed: `TWO/whole_objects`, `TWO/left_out_decimal`,
  `TWO/left_out_date`.

**2b. A JSON document** (landed: #727), written in the runtime or in a file. The class's records are its rows; an object or a list
of objects inside a record is a step to rows of its own, in the document's order; a list of plain values stays a value of its row.
- One place makes the rows, `JsonSourceFrame`. What a source's record holds is asked of the rows a line leads to
  (`SourceRows`), where the source is itself mapped in Pure too: the loss 2a left is repaired.
- A record that writes a list where the class has one object: a list of one is that object, an empty one is none, and two are an
  error, as in legend-engine. One rule for a value read in place and for an object's row (`ListEncodings.ofOne`).
- **A path, two ways.** What a mapping's line reads by a plain path (`$src.firms.name`) is a list of values: one for each that is
  there. A path that a query writes has a row for each object, an empty one where the object has no value, as over tables.
- **Two lists as two columns.** Lists that share no step give each value of the one beside each of the other, as in Pure; lists that share
  a step go side by side, one row an object, as over tables. `main` refused both over JSON.
- What is not done, or wrong as over tables: "Over a JSON document" in `FOLLOW-UPS.md`.

**2c. A JSON document in a table's column**, for a class mapped in Pure over it. The prototype `400b01c24d` reads it
with the same code (about 90 lines, two conflicts with 2b's trial).

**Done when:** 86 of the 94 features from JSON, the same 86 as from tables (**reached**); the same questions from a JSON column, the
number set when 2c starts; 232 of the 242 stress tests (**reached**); 42 of legend-engine's 231 (**44**); nothing `main` answers
right is lost. The other ten stress tests: eight sort a list first (step 7), two give a runtime two JSON connections, which the
test runner refuses (step 6).

### Step 3. Checked fetch with its source record

**Gives:** `graphFetchChecked` over JSON returns the record each object came from, beside its broken rules.

**Done when:** 80 of legend-engine's 231.

- 38 tests are right in the trial but for the missing `source`. The prototype `9df492a0b3` writes it (8 files, about 210
  lines, 11 conflicts in 5 files with the trial).
- Four more need a rule that reads a required property the mapping leaves out to be reported as a defect.
- Also here: the checked fetches of the object itself that `FOLLOW-UPS.md` lists.
- Over tables no source is written, as today. Legend-engine is asked first.
- Not solved: a record that cannot be read (2 tests), rules switched off by an option (2), a rule on a child through an
  association (1).

### Step 4. Other ways to fill an object

| Part | Enough to build? |
|---|---|
| Two sources merged into one object | Yes: 4 of legend-engine's 4 tests. `9f1747ad56`, 25 conflicts with the trial. A member's property with no line is empty (2a's rule is not for them) |
| Several lines for one list of objects | Yes: 5 of 7. `c11084532e` |
| One object for each item of a list (`name*:`), from JSON | Yes: 14 of 29; 8 more differ by the ruling on `first` and `take`. `8a0fbea238` |
| A merged class one of whose sets is in tables and the other in Pure | **Design first.** The old code still answers it, and goes only with it |
| An object made in a line (`^Firm(…)`), when it is fetched | **Design first.** The right answer is known: Pure's |

Left out unless the design finds them cheap: two lists side by side, a list written out, `name*:` over tables.

### Step 5. Subtypes

`instanceOf`, `match` and casts over JSON: an object is of the class its `@type` names. The prototype `a428058ab2` (4
files, about 350 lines, 20 conflicts) answers 12 of legend-engine's 28. Needs design: `typeName()`, a `match` that gives
a list, the most specific class winning, tables, inheritance over sets mapped in Pure.

### Step 6. Small gaps

29 of legend-engine's tests: `removePropertiesWithNullValues` (7), dated classes over JSON (8), an enumeration's value
read by name (5), `typeName` (3), `isNoShorterThan` (2), primitive types (2), a date from microseconds (1),
`simpleGraphFetchAndSerialize` (1). And two JSON connections in one runtime (2 stress tests).

### Step 7. The edge-case list

`FOLLOW-UPS.md`, sections 1 and 2: first the ten faults after a step, then `!=` over a list its filter empties (built,
in `3da18ef86d`; it changes one old expected answer over plain tables to Pure's and legend-engine's) and the other ways
to ask of such a list, with which a fetch filtered by one is let through; then a sorted `first` as a column, then the
rest; last, `Firm.all().people->…` through a mapping is let through.

**Afterwards, each a project of its own:** JSON columns in a table's mapping; computed properties of an object that is
not there; Pure's richer model to model; typed objects in place of JSON text (`FOLLOW-UPS.md`, sections 3 to 5).

## The old code goes with the steps

`SourceQueries.NotHere` marks what still falls to the old composition: nine places. A step is not done while its places stand.

| Step | Leaves `NotHere` | Then deleted |
|---|---|---|
| 2 | a dated class made of one that keeps no dates (`at`, `linked`): it stands until the user has said what lite answers (below, 6) | the JSON arm of `ClassSources.composeModelToModel` and what only it used: **gone**, #727 |
| 3 | an extent no line leads to in Pure (`extent`), a checked fetch over tables (`SourceTrees`) | |
| 4 | several lines for one property (`read`, `unmapped`), a union not read as one (`given`, `extent`, `targetSet`), an association's set elsewhere (`linked`) | `NotHere`, `composeModelToModel` and all that serves it: about 400 lines |
| 5 | | `CastNav`, `CastReRoot`: about 235 lines |

## What the user decides

1. Step 2: only if SQL grows by more than the 1.6% in one family that the signed design allows.
2. Step 4: its one-page design.
3. Step 5: whether legend-engine's silence about a `@type` that names nothing usable is kept for its own projects (the
   design, item 3).
4. Step 7: the one old answer that changes with `!=`.
5. After the plan: should a sum and a joined text of nothing be `0` and `''` over tables too, as Pure has them?

6. A dated class made from one that keeps no dates, over tables: Pure's answer, the object at any date, or legend-engine's,
   nothing? Asked on 2026-12-27; recommended: Pure's, over tables and JSON alike, and the one test of legend-engine's that holds
   the other answer is left failing.

Settled by asking Pure, and no longer a question: the five stress tests; `extends`.

## Out of the plan

56 of legend-engine's 231 tests: XML (12), units of measure (6), objects held in memory or a list with no stated order
(13), and 25 written in a form lite's runner cannot read (13 of them of an object handed on with no mapping of its
class, which the feature check asks instead).

## How it is run

- Only model to model, one step at a time, from the latest `main`; each pull request merges before the next starts.
- A step's finish line is written here before its code, and only the user changes it. When it is met: one review, one
  round of fixes, merge.
- What turns up on the way goes to `FOLLOW-UPS.md`, unless it breaks what `main` answers right.
- After each step the four numbers above are measured again and reported.
- A step that misses its finish line twice stops, and the user is told.
- What is saved in `model-to-model/` is deleted by the pull request that uses it.
