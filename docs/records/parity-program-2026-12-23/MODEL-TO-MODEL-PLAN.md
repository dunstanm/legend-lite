# Model to model: where it stands, and what is left (2026-12-27)

The plan of record, and the hand-over to the session that takes it up. The user, 2026-12-27: "I want to wrap up step 2 b
and c then we pause and move rest of the steps to a new session with nice write up of what is remaining".

**Model to model** is a class filled from another class by a mapping written in Pure:

    *t::Person: Pure { ~src s::Row   name: $src.first + ' ' + $src.last,   firm: $src.firm }

The signed design, `docs/designs/2026-12-24-model-to-model-whole.md`, in one line: a query over such a class is rewritten
into the same query over its source, and the ordinary planner answers it.

## In short

- **On `main`:** step 1 (merged classes and links) and step 2a (a property with no line). From tables the basics work.
- **Step 2b is built and not merged:** nested JSON, pull request #727, branch `claude/optimistic-clarke-4jpkaz`. Its tests are green. Two
  reviews each found one serious fault; both are fixed; the third review has not been run. These pages are in the same pull request.
- **Step 2c is designed, and no code of it is written:** a JSON column of a table.
- **Step 3 is next after that,** with nothing open: the right answers are recorded, the code is planned, and the user has agreed to the
  answers that change. Then steps 4 to 7. Step 4 has two parts that need a one-page design signed first; step 5 needs one too.
- **One question waits for the user** ("What the user decides"). It blocks nothing.

## Start here

1. Read this page, then `MODEL-TO-MODEL-WORKING.md` (the tools, the measures, the code, what went wrong before). Rare things that are still
   wrong or refused are in `FOLLOW-UPS.md`.
2. **Finish #727.** Merge `main` into its branch if it has moved, wait for green, then one review by a new reviewer (AGENTS.md, "One review per PR": tier 2,
   from `tools/ci/AUDIT_BRIEF.md`). Give it the two earlier reports, which are comments on the pull request, and the commits since the second:
   `214a4fe32c 4525e7ba46 e2bd6677c9 0a46307e17 1823b9af3b 8f58e4598b`. If it passes, merge and tell the user what step 2b below lists. If it
   fails on something serious again, stop and tell the user: a step that misses twice stops.
3. **Step 2c,** then **step 3,** each from the latest `main`.

## What works, and what does not

| | From tables | From JSON (with #727) | From a JSON column |
|---|---|---|---|
| Plain values: renamed, joined, computed, missing ones, dates, enumerations, the mapping's `~filter`, computed properties | yes | yes | yes |
| Objects: one, one behind another, the row's own, one of the same class; an association; a line that names one of two sets | yes | yes | single objects, but one that is not there is fetched as `{"nm":null}`; the rest: step 2c |
| Lists: of objects, of values; count, sum, join, "one of them …", some of them | yes | yes | no: step 2c |
| Queries: filter, sort, take, group, distinct, count; as columns or as nested JSON | yes | yes | on values and single objects; the rest: step 2c |
| Merged classes (a union), a mapping over a mapping, a property with no line | yes | yes | in part: step 2c |
| Links between two mapped classes (XStore) | yes | yes | not asked |
| The first object of a list, as a column (`$src.orders->sortBy(…)->first()`) | no: step 7 | no: step 7 | no: step 7 |
| Dated classes | yes | in part: step 6 | not asked |
| A checked fetch: broken rules | yes | yes | yes; a child's rules: step 2c |
| A checked fetch: the source record | no: step 3 | no: step 3 | no: step 3 |
| An object made in a line, `^Firm(…)`, when it is fetched | no: step 4 | no: step 4 | no: step 4 |
| One list filled by several lines; one object for each item of a list (`name*:`); two sources merged into one object | no: step 4 | no: step 4 | no: step 4 |
| Subtypes: `instanceOf`, `match`, a cast | no: step 5 | no: step 5 | no: step 5 |
| `Firm.all().people->…`, where `people` are mapped objects, as the query's rows | no: step 7 | no: step 7 | no: step 7 |

DuckDB is the database all of this is measured on. H2 answers objects inside JSON, not lists inside JSON; SQLite answers
nearly all.

## The numbers

| After | Features from tables (of 94) | From JSON (of 94) | From a JSON column (of 94) | Nested JSON stress tests (of 242) | Legend-engine's own tests (of 231) |
|---|---|---|---|---|---|
| Before step 1 | 79 | 42 | | 42 | 31 |
| Step 2a: `main` on 2026-12-27 | 86 | 45 | | 42 | 31 |
| **Step 2b: #727, measured on `8f58e4598b`** | **86** | **86** | **44** | **232** | **44** |
| Step 2c | 86 | 86 | 80 | 232 | 44 |
| Step 3 | 86 | 86 | 80 | 232 | 80 |
| Step 4 | 89 | 91 | | 232 | about 91 |
| Step 5 | 89 | 91 | | 232 | about 103 |
| Step 6 | 89 | 91 | | 234 | about 120 |

- **Features:** 54 features, basic to advanced, each asked from tables and from a JSON document, as columns and as nested JSON
  (188 questions). `model-to-model/features.py` writes the questions and the right answers, worked out from the rows
  apart from lite; core's worked answers `mapped-features` hold them, what lite refuses held there as refused.
- **From a JSON column:** the same questions over a table whose column holds the document (`model-to-model/step-2c/`). Of the 94, 8 are refused from tables
  and JSON too, and 6 do not fit a column: so the aim is 80.
- **Nested JSON stress tests:** the `NJ_` rows of `scripts/corpus/parity/stress-rows.tsv`. Of the ten that are left, eight sort a list
  first (step 7) and two give a runtime two JSON connections (step 6).
- **Legend-engine's own tests:** family `model-to-model` of `bazel build //spec:model_to_model_verdicts`. Each one that fails, with its
  step and its cause: `model-to-model/legend-engine-tests.tsv`. 56 of the 231 are out of this plan, so the aim is 175.
- The numbers for steps 4 to 6 come from prototypes or from a count of causes. Each is fixed here before its step starts.

## What is left

### Step 2b. Nested JSON: land #727

**Gives:** an object or a list inside a JSON document or file is rows of its own, so every query that works from tables works from JSON.

**To tell the user when it merges:**

- The numbers above. On the whole stress corpus 6,947 of 7,049 are right, 6,757 before; none is worse.
- Seven more of legend-engine's mapping and fetch tests outside model to model pass.
- Tests that change from a refusal to an answer: `JsonM2MIntegrationTest` (a list of objects in JSON is counted), `LegendLiteGapTest` (an object handed on is fetched),
  `RefusalFeatureTest` (whether the row's own object is there), and refusals held in `mapped-features` and `mapped-unlined`.
- One register row went with its difference: `m2m-passthrough-refused-at-build`.
- One family of queries grew (`XStore::milestoning`), so that a fetched list keeps its order: approved for DuckDB (2026-12-25) and H2 (2026-12-27, "Yes on h2 size limit").
- Refused now, and mostly wrong on `main`: a list read after a cut of a merged class over JSON. Refused again: a written line that reads a property its
  source's set leaves out, where that is required.
- H2 has no lists inside JSON. SQLite refuses one value under eight or more single objects inside a list's elements.

### Step 2c. A JSON column of a table

**Gives:** `$src.doc.orders`, where `doc` is a table's column that holds a document (`doc: Binding s::Json : [t::DB]D.DOC`), as from a document.

**Done when:** 80 of the 94 column questions and all 21 of `col.q` are right, nothing `main` answers right is lost, and no SQL size rises. The design, the questions and
their judges: `model-to-model/step-2c/PLAN.md`. About 100 lines.

### Step 3. A checked fetch says where each object came from

**Gives:** `graphFetchChecked` returns, beside each object and its broken rules, the object it was made from; from JSON also the
record itself.

    today: {"defects":[],"value":{"k":1}}
    then:  {"defects":[],"source":{"defects":[],"source":{"number":1,"record":"{\"id\":1,…}"},"value":{"id":1}},"value":{"k":1}}

**Done when:** 80 of legend-engine's 231. (39 of its tests lack only this record.)

- **The right answers are known.** 26 basic checked fetches were asked of legend-engine; `model-to-model/step-3/` holds the questions,
  the answers, the rule they follow and a plan of the code. Pure has no body for `graphFetchChecked`, so legend-engine's is
  the only answer there is.
- **Tables too.** Legend-engine writes the source over tables as well (without a record). So 15 answers in lite's own tests gain their
  `source`, and two from JSON. The user, 2026-12-27: "Agreed on step 3".
- **Four more tests:** a rule that reads a required property the mapping leaves out is reported as a defect, not refused.
- **Also here:** the checked fetches of the object itself that `FOLLOW-UPS.md` lists ("In a graph fetch", the last but one).
- **Not solved, and left out:** a record that cannot be read (2 tests), a rule on a child through an association (2), rules switched off by an
  option (2).
- **The prototype** `9df492a0b3` (8 files, about 210 lines) shows what is read of a source; the plan in `step-3/` has a simpler shape for the
  rest.

### Step 4. The other ways to fill an object

| Part | Legend-engine's tests | Can it be built? |
|---|---|---|
| Two sources merged into one object (`merge`) | 4 | **Yes.** Prototype `9f1747ad56`: 4 of 4 |
| One list filled by several lines (`kids[a]: $src.x, kids[b]: $src.y`), or by a line to a merged class whose sets cannot be read as one | 4 | **Yes** from JSON and tables: prototypes `9f1747ad56`, `c11084532e`. See the note |
| One object for each item of a list (`name*: $src.emps.name`), from JSON | 11 | **Yes.** Prototype `8a0fbea238`. Eight more of its tests differ by the ruling on `first` and `take` |
| A merged class with one set in tables and the other in Pure, when a property leads to it | | **Design first.** The old code still answers it, and goes only with it |
| An object made in a line, `^Firm(name = 'x')`, when it is fetched | 2 | **Design first.** The right answer is known: Pure gives the object, where its class is mapped; legend-engine fails inside |

- **A note for the design page (my view, not tried):** the second and the fourth part are one thing, a property whose objects come from
  several lists. At a query's root lite has that already (`ListsTogether`: each set answers, the rows are put together). One page should
  settle it for a property: a column has one row a value over all the lists and one empty row where all are empty; a count adds up; "one
  of them" is an `or`; the order is line by line; the lists are joined before they become JSON, or the SQL is written several times over.
- **What is right,** as already ruled or asked: two objects of one source that match give an error; a source the query does not read is not
  checked for a match (ruled 2026-12-25). `first`, `take` and a filter apply to exploded objects (ruled). Two lists exploded in one line go side by side. Several lines are
  put together in the order they are written, a line to a set that the class's root leaves out as well: Pure's; legend-engine drops it with no error.
- **Tests that are written already:** `ModelToModelMergeTest` (19), `ModelToModelSeveralLinesTest` (14), `ModelToModelExplosionTest` (9) on the
  branch `claude/parity-corpus-growth`, each with where its answer comes from.
- **Left out unless the design finds them cheap:** two lists side by side, a list written out in the line, `name*:` over tables.

### Step 5. Subtypes

**Gives:** `$src.vehicle->instanceOf(Car)`, `match` and casts in a mapping over JSON: an object is of the class its `@type` names.

31 of legend-engine's tests: 14 `instanceOf`, 7 `match`, 5 `typeName()`, 3 a list led to the sets of several subtypes, 2 a property of a subtype.

- **The prototype** `a428058ab2` (4 files, about 350 lines) answers 12: `instanceOf` is a read of `@type`, a cast raises where the object is not of the
  class, `match` is a chain of ifs, a record's rows hold the subclasses' properties too. `ModelToModelSubtypesTest` (7) on `claude/parity-corpus-growth`.
- **Design first,** one page: `typeName()`; a `match` that gives a list; the most specific class winning; subtypes over tables; inheritance over sets mapped in
  Pure.
- **For the user:** whether legend-engine's silence about an `@type` that names nothing usable is kept for its own projects (the
  design, item 3).

### Step 6. The small gaps

30 of legend-engine's tests, and two stress tests. The causes are known; no fix has been tried.

| Tests | What lacks |
|---|---|
| 8 | dated classes over JSON: every version of an object, a dated class from one that keeps no dates |
| 7 | the option `removePropertiesWithNullValues` of a fetch |
| 5 | an enumeration's value read by name (`extractEnumValue`, or an enumeration of another file) in a line |
| 2 | `isNoShorterThan` |
| 2 | primitive types with a rule of their own |
| 2 | a DateTime in a fetch, written with nine digits after the second where legend-engine has three |
| 1 each | a date from microseconds; a payload that is one object, not a list; `at()` and `first()` of a list of objects in a line; `defaultIfEmpty` |
| 2 stress | two JSON connections in one runtime, which the test runner refuses |

### Step 7. The edge cases, and mapped objects as rows

`FOLLOW-UPS.md`, sections 1 and 2, in this order: the ten faults after a step; `!=` over a list its filter empties (built, in
`3da18ef86d`) and the other ways to ask of such a list; a sorted `first` as a column; the rest. Last,
`Firm.all().people->…` through a mapping is let through: it is right already, and refused because of those ten faults. The user, 2026-12-27:
"keep moving edge cases to edge case list so that we have the big buckets done instead of getting stuck on edge cases".

### After the plan, each a project of its own

1. **JSON columns in a table's own mapping** (`~mainTable` with a `Binding`), queried with no mapping in Pure over it.
2. **Computed properties of an object that is not there:** `$p.boss.fullName` of somebody with no boss is nothing. Ruled ("Yes pure's answers",
   2026-12-25); needs a design page. `FOLLOW-UPS.md`, section 3.
3. **Pure's richer model to model:** what Pure can do and legend-engine cannot. Section 4.
4. **Typed objects in place of JSON text,** from model to model and graph fetch: possible, measured, a design page first. Section 5.

The user, 2026-12-26: "Let's also not lose pure m2m and typed m2m/graph fetch as later follow-ups too".

## The old code goes with the steps

What the rewrite cannot say yet falls to the old composition: `SourceQueries.NotHere`, nine places. A step is not done while its places stand.

| Step | Its places | Then deleted |
|---|---|---|
| 3 | `extent`, first place that asks `fromPure`; `SourceTrees.serialize` (a checked fetch over tables) | |
| 4 | `read` and `unmapped` (several lines for one property); `given`, `extent`, `targetSet` (a merged class not read as one); `linked` (an association's set of another mapping) | `NotHere`, `ClassSources.composeModelToModel` and all that serves it: about 400 lines |
| 5 | | `CastNav`, `CastReRoot`: about 235 lines |
| open question below | `at`, `linked`: a dated class from one that keeps no dates | |

## What the user decides

**Open:**

1. **A dated class filled from one that keeps no dates, over tables.** `T` keeps dates, its source does not, and a query reads a property at another date than its own.
   Pure gives the object, and so does legend-engine from JSON; legend-engine from tables gives nothing, held by its own test
   `nonMilestonedSourceToMilestonedTargetProperty::testWithHardcodedDate`, which lite passes today. Recommended: Pure's answer
   everywhere, and that one test left failing. Asked 2026-12-27, not answered.
2. Step 4's design page. 3. Step 5's design page, and its question about `@type`.
4. Step 7: the one old answer that changes with `!=` (`ResolveTemporalContextTest.liftedFilterUnderNotEqualExcludesUnmatchedParents`).
5. After the plan: should a sum and a joined text of nothing be `0` and `''` over tables too, as Pure has them?

**Decided, and to be kept to:**

| When | What | Their words |
|---|---|---|
| Dec 24 | Legend-engine's bugs are not copied; otherwise each edition's answers | "we should fix bugs in engine but otherwise stick to each editions answers unless it's a bug that doesn't make sense" |
| Dec 25 | The design and its build order | "Yes to both model to model and dates in json" |
| Dec 25 | Eight answers of lite's stand, among them: `take` and `first` cut the objects made; two matches in a merge are an error; two objects with one id from two tables stay two | "Yes keep lite's answer in all eight cases" |
| Dec 25 | A question about a list is asked of the whole list; a function of nobody is nothing | "Yes pure's answers" |
| Dec 25 | An old test that expects a refusal may change to the right answer, and is named at the merge; none is deleted | "Change the tests" |
| Dec 26 | A doubtful answer is asked of Pure as well | "try same thing in pure - pure sometimes has better m2m support or more correct" |
| Dec 27 | The basics before the edge cases | "keep working on the big buckets and keep moving edge cases to edge case list" |
| Dec 27 | Step 3's 15 answers over tables that gain a source | "Agreed on step 3" |

A test's expected answer that moves otherwise, a SQL size pin that rises and a new difference from legend-engine still go to the user first (`AGENTS.md`).

## What Pure says

Asked where legend-engine's answer looked doubtful (`bazel run //tools/reference:pure_ask -- FILE.pure`, about 15 seconds; legend-pure
5.99.0, which runs a mapping by `core/store/m2m/inMemory.pure`).

| Asked | Pure | Legend-engine | So |
|---|---|---|---|
| A sum, or a joined text, of nothing | `0`, `''` | the same over JSON; null in its SQL (F82) | over JSON `0` and `''`; over tables null, as signed, until the user says otherwise |
| A column of an object none of whose lists has a value | one empty row | cannot make a table from JSON | one empty row |
| `extends` between two Pure sets | refused by name | accepted, and nothing taken from the set extended | lite refuses |
| Two lines for one plain value | the last line's | refused | lite refuses |
| Several lines of objects | put together, line by line | the same, but a line to a set the class's root leaves out is dropped with no error | Pure's: step 4 |
| One object for each item of a list | one each; two lists go side by side | one each | step 4 |
| `first`, `take` or a filter over objects made so | applied to them | passed over | applied, as ruled |
| An object made in a line | the object, where its class is mapped | fails inside when it is fetched | step 4 |
| A merge | fails for more than one object | one object, of the first of each | one for each record, as signed |
| `match`, `instanceOf`, a cast on a list of subtypes | answers each | in part | Pure's are step 5's expected answers |
| `!=` over a list its filter empties | the object is kept | the same | step 7: lite drops it |
| `Firm.all().people->…` as rows | the people | | step 7 |

## Out of the plan

56 of legend-engine's 231 tests: XML (12), units of measure (6), objects held in memory or a list with no stated order (13), and 25 written in
a form lite's runner cannot read (13 of them of an object handed on with no mapping of its class, which the feature check asks instead).

## How it is run

- Only model to model, one step at a time, from the latest `main`; each pull request merges before the next starts.
- A step's finish line is written here before its code, and only the user changes it. When it is met: one review, one round of fixes, merge.
- What turns up on the way goes to `FOLLOW-UPS.md`, unless it breaks what `main` answers right.
- After each step the numbers above are measured again and reported.
- A step that misses its finish line twice stops, and the user is told.
- What is saved in `model-to-model/` is deleted by the pull request that uses it.

## What landed

| | What | Pull request |
|---|---|---|
| Before the plan | questions about other objects as queries of their own; table queries; graph fetches and nested JSON as the answer | #629, #665, #682 |
| Step 1 | merged classes, links between mapped classes | #696 |
| Step 2a | a property with no line takes the source's own of the same name | #716 |
