# Model to model and graph fetch: where it stands, and what is left (2026-12-29)

The plan of record. Written 2026-12-27 as a hand-over (the user: "I want to wrap up step 2 b and c then we pause and move
rest of the steps to a new session with nice write up of what is remaining"), and put in a new order on 2026-12-29, when
the user gave the program its goals:

> 1/ m2m and graph fetch at least as good as upstream legend-engine
>
> 2/ m2m and graph fetch layering on some of the features that only pure could do that engine could not (like ^Class)
>
> 3/ see if makes sense to change our m2m and graph fetch to return typed values from the database like structs/jsonb
> instead of json strings
>
> In that order
>
> I want you though to make sure we get the big chunky important pieces of work done first that users actually
> want/use/care about - not rabbit hole on weird edge cases - then when we have the big pieces that users actually care
> about we can go for crazy edge cases - but I want to get the big pieces on to main first

**Model to model** is a class filled from another class by a mapping written in Pure:

    *t::Person: Pure { ~src s::Row   name: $src.first + ' ' + $src.last,   firm: $src.firm }

The signed design, `docs/designs/2026-12-24-model-to-model-whole.md`, in one line: a query over such a class is rewritten
into the same query over its source, and the ordinary planner answers it.

## In short

- **On `main`:** step 1 (merged classes and links) and step 2a (a property with no line). From tables the basics work.
- **Step 2b is built and not merged:** nested JSON, pull request #727, branch `claude/optimistic-clarke-4jpkaz`. Its tests are green.
  Three reviews each found one serious fault. The first two are fixed there. The third (2026-12-29) found that DuckDB's time doubled
  with each object on the way to a list; its fix, and those of its two smaller findings, are on the branch
  `claude/sleepy-cray-7wgmr2`, not yet on the pull request and not reviewed: "Start here". These pages are in the same pull request.
- **Step 2c is built and not merged** (a JSON column under a mapping in Pure, the first half of the user's "big big feature ask"): on
  `claude/sleepy-cray-7wgmr2`, on top of #727 and its fixes, so it lands after #727. 80 of its 94 questions are right, as planned. One
  answer moves and waits for the user: "is the column's document there" in a mapping's line, refused before, answers. **Step 2d is next.**
- **Then what only Pure's mappings do, `^Class` first** (step 8): what keeps projects from moving off Pure. The list of those things
  is made, asked of both engines (`model-to-model/step-8/ANSWERS.md`), and the one-page design is drafted for the user to sign
  (`docs/designs/2026-12-29-an-object-made-in-a-mapping.md`, on `claude/sleepy-cray-7wgmr2`).
- **Then the rest of legend-engine's level:** step 3 (nothing open: the answers are recorded, the code is planned, the user has agreed to
  the answers that change), step 5, step 4, step 6; the edge cases last. "The order" below.

## Start here

1. Read this page, then `MODEL-TO-MODEL-WORKING.md` (the tools, the measures, the code, what went wrong before). Rare things that are still
   wrong or refused are in `FOLLOW-UPS.md`.
2. **Finish #727.** Merge `main` into its branch if it has moved, wait for green, then one review by a new reviewer (AGENTS.md, "One review per PR": tier 2,
   from `tools/ci/AUDIT_BRIEF.md`). Give it the two earlier reports, which are comments on the pull request, and the commits since the second:
   `214a4fe32c 4525e7ba46 e2bd6677c9 0a46307e17 1823b9af3b 8f58e4598b` and the merge of `main` of 2026-12-29. If it passes, merge and tell the
   user what step 2b below lists. If it fails on something serious again, stop and tell the user: a step that misses twice stops.

   **That review was run on 2026-12-29 and failed** (its report is a comment on the pull request). One must-fix: on DuckDB a list
   behind single objects of a record took twice the time and memory for each object (14 objects 1.8 s, 16 out of memory), because
   each object's function was written inside the one before it; the SQL's size, which the test measured, grew evenly. Two smaller
   findings: a list of an object fetched behind two or more others failed inside, and SQLite refused a value behind eight objects.
   All three are fixed by their causes on `claude/sleepy-cray-7wgmr2`, one commit on top of the pull request's head: the functions
   are a chain (40 objects in 12 ms; SQLite answers again), and a list of objects reached through a step is found in its class's own
   source (a fault `main` has over tables too: `Firm.all().staff->graphFetch(#{Person{name, nicks}}#)`). **The user was asked whether
   to put it on the pull request for a fourth review.** Do not push it there, review it or merge without their word.

   **What the three reviews have in common, and the choice put to the user (2026-12-29).** A person's `firm`, a single object, that a
   JSON document writes as a list of one (`"firm": [{"name": "Bolt"}]`): legend-engine's reader takes it as the object; a database's
   own read finds nothing. `main` reads it as nothing (`data -> 'firm' ->> 'name'`: null, measured). #727's first version read it in
   a fetch and not in a column; its first review asked for one rule, and the rule chosen was to accept it in every read, which asks
   "an object, or a list of one?" at each object on the way. The second and third reviews' faults were both in how those questions
   are written one after another. **Keep:** legend-engine's answer, more SQL for good (a value behind ten objects: 8,100 characters
   against 440), the chain stays, a fourth review. **Cut:** `main`'s answer and `main`'s SQL, the chain and its tests deleted, one way
   to read a document and a column (step 2c reads a column so, the same in a column, a filter, a line and a fetch), and a register
   row for the difference from legend-engine, which is silent. Recommended to the user: cut, with accepting a list of one as an edge
   case for later. Theirs to rule.

   **The user's questions, and what was found (2026-12-29).** "The problem is that we would probably want to reject it not silently
   ignore? Which is basically almost the same sql? Or do an element retrieval from the database and let database throw if gets
   list instead of single? Does this also kind of relate to our goal three". Read from the pinned sources and measured:
   - Legend-engine's reader of a document reads every property as a list (a list, or one value as a list of one:
     `JsonDataReader.acceptMany`) and then counts (`jsonReader.pure:267`: "Invalid multiplicity for firm: expected [0..1] found
     [2]"). So a list of one is the object, a list of two is an error, and one value where a list is declared is a list of one.
   - Its function for a JSON column on H2 asks Jackson for an object (`LegendH2Extensions.java:71`, `readValue(…, HashMap.class)`).
   - DuckDB 1.3.0: a plain read of `"firm": [{…}]` is null, with no error; `json_transform_strict` and a cast to a STRUCT raise
     "Expected OBJECT, but got ARRAY: [{"name":"Bolt"}]", and "Expected ARRAY, but got OBJECT" the other way round.
   - Lite, of a table's column on the session branch: a list of one and a list of two where one object is declared read as no
     object, with no error; one value where a list is declared reads as a list of one.
   - Asked at each read, accepting and rejecting are the same SQL: the cost is the asking.

   **Recommended to the user in answer:** cut the per-read acceptance from #727, with the gap recorded; reject a document that
   does not fit, by name and once a document, by the database's strict conversion to a typed value, as the first piece of typed
   values on DuckDB; keep one value read as a list of one. **No word yet to cut.**
3. **Then the steps in "The order",** each from the latest `main`.

## The order

The user's, 2026-12-29. The steps keep their numbers, which other pages cite; this is the order they are done in.

| | Step | Why here |
|---|---|---|
| 1 | **2b.** Nested JSON: land #727 | built |
| 2 | **2c, 2d.** JSON columns: under a mapping in Pure, and in a table's own mapping | "people really want to be able to read json columns , this was just not very well supported in legend until recently but it is a big big feature ask" |
| 3 | **8.** What only Pure's mappings do, `^Class` first | "the big chunky important use cases are still in Pure and cannot move to engine bc it doesn't support ^Class and possibly other things but I know new ^Class was a big part of not being able to migrate" |
| 4 | **3.** A checked fetch says where each object came from | agreed and planned: it fills the time a design page waits for its signature |
| 5 | **5.** Subtypes | 31 of legend-engine's model to model tests, and about 39 of its JSON column tests |
| 6 | **4.** The other ways to fill an object: a merge, several lines, one object for each item of a list | |
| 7 | **6.** The small gaps, then **7.** the edge cases | "then when we have the big pieces that users actually care about we can go for crazy edge cases" |
| later | A mapping written in the query | "Map written in query is very cool but it can come later once we have engine and pure functionality actually working for big pieces" |
| last | Typed values in place of JSON text, DuckDB first | "Yes goal 3 can be last starting with duck" |
| not planned | `internalize` and `externalize`; old-style mapping tests | "I'm honestly not sure about internal/external and old style mappings" |

## What works, and what does not

| | From tables | From JSON (with #727) | From a JSON column |
|---|---|---|---|
| Plain values: renamed, joined, computed, missing ones, dates, enumerations, the mapping's `~filter`, computed properties | yes | yes | yes |
| Objects: one, one behind another, the row's own, one of the same class; an association; a line that names one of two sets | yes | yes | yes (with step 2c) |
| Lists: of objects, of values; count, sum, join, "one of them …", some of them | yes | yes | yes (with step 2c) |
| Queries: filter, sort, take, group, distinct, count; as columns or as nested JSON | yes | yes | yes (with step 2c) |
| Merged classes (a union), a mapping over a mapping, a property with no line | yes | yes | yes (with step 2c) |
| Links between two mapped classes (XStore) | yes | yes | not asked |
| The first object of a list, as a column (`$src.orders->sortBy(…)->first()`) | no: step 7 | no: step 7 | no: step 7 |
| Dated classes | yes | in part: step 6 | not asked |
| A checked fetch: broken rules | yes | yes | yes (a child's rules with step 2c) |
| A checked fetch: the source record | no: step 3 | no: step 3 | no: step 3 |
| An object made in a line, `^Firm(…)`, when it is fetched | no: step 8 | no: step 8 | no: step 8 |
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
| **Step 2b: #727, measured again on its merge with `main` of 2026-12-29** | **86** | **86** | **44** | **232** | **44** |
| **Step 2c: built on `claude/sleepy-cray-7wgmr2`, measured 2026-12-29** | **86** | **86** | **80** | 232 | 44 |

What each later step adds, in the order they are done:

| Step | Legend-engine's own model to model tests (of 231) | And |
|---|---|---|
| 2d | | its JSON column tests: 33 of 156 before it, **58 with its first piece built and the tests' data read** (2026-12-29), 91 if all of the step's own answer (`model-to-model/step-2d/PLAN.md`) |
| 8 | 2 | the features' questions about an object made in a line |
| 3 | 36 | |
| 5 | about 12 | about 39 of its JSON column tests wait for it |
| 4 | about 9 | with step 8, 3 features from tables and 5 from JSON |
| 6 | about 17 | 2 nested JSON stress tests |

- **Features:** 54 features, basic to advanced, each asked from tables and from a JSON document, as columns and as nested JSON
  (188 questions). `model-to-model/features.py` writes the questions and the right answers, worked out from the rows
  apart from lite; core's worked answers `mapped-features` hold them, what lite refuses held there as refused.
- **From a JSON column:** the same questions over a table whose column holds the document (`model-to-model/step-2c/`). Of the 94, 8 are refused from tables
  and JSON too, and 6 do not fit a column: so the aim is 80.
- **Nested JSON stress tests:** the `NJ_` rows of `scripts/corpus/parity/stress-rows.tsv`. Of the ten that are left, eight sort a list
  first (step 7) and two give a runtime two JSON connections (step 6).
- **Legend-engine's own tests:** family `model-to-model` of `bazel build //spec:model_to_model_verdicts`. Each one that fails, with its
  step and its cause: `model-to-model/legend-engine-tests.tsv`. 56 of the 231 are out of this plan, so the aim is 175.
- **Beside model to model,** of legend-engine's own tests on DuckDB (`scripts/corpus/parity/pure-rows.tsv`, after the merge of 2026-12-29):
  274 of its 540 mapping-feature tests are right (268 on `main`), and 33 of its 156 JSON column tests. Of its 103 graph fetch tests, 101
  are of its own functions over a fetch tree, out of the program's scope; one is right, and one waits for step 4.
- The numbers for the steps after 2c come from prototypes or from a count of causes. Each is fixed here before its step starts.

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
their judges: `model-to-model/step-2c/PLAN.md`.

**Built on 2026-12-29** on `claude/sleepy-cray-7wgmr2` (about 220 lines in six files of the resolver), with those numbers; what was built, the two
things beyond the design and the tests are at the end of its page. It is not reviewed, and it lands after #727, which it is built on. **For
the user:** a mapping's line that asks whether the column's document, or an object in it, is there (`$src.body->isEmpty()`) was refused and
now answers; the test that held the refusal holds the answers.

### Step 2d. A JSON column in a table's own mapping

**Gives:** a class one of whose properties is a document that a table's column holds (`firm: Binding s::Json : [t::DB]P.FIRM_DOC`),
queried as it is, with no mapping in Pure over it: as columns, in a filter, in a fetch. Moved up from "After the plan" on 2026-12-29.

**The measure:** legend-engine's own JSON column tests (its `semiStructured` families). 33 of its 156 are right today, as on `main`; the trial reached 41. What the others lack, counted
from the recorded rows on 2026-12-29: a read of several steps into a document (35), one row for each item of a list
(`explodeSemiStructured`, 17), an object's class read from the document (`@type`, `typeName`: about 39, which are step 5's), and the
table with no single key, the column reached through a join and `extractFromSemiStructured` that the trial left unsolved
(`FOLLOW-UPS.md`, section 4).

**Before its code:** the finish line, written here from a fresh run; and one paragraph added to step 2c's design, on whether its
way of reading a column (the column's value is a record, the row's key its place) serves a table's own mapping as it is. The trial
says yes: 32 to 41 of the 156 with no second mechanism.

**Both are written, 2026-12-29** (`model-to-model/step-2d/PLAN.md`, with the trial's patches beside it). On step 2c's code a fresh run gives 33
of 156. Asking step 2c's reader of the query's own reads too, four edits in `SourceQueries`, gives **47, with none lost** and no other
family moved: so yes, with no second mechanism. Seventeen more stop at **the test data** (a quoted cell whose quotes are written `\"`, which
legend-engine's loader reads, `CSVFormat.RFC4180.withEscape('\\')`, and lite's reader refused by a ruling: the user's to rule): with it read, **61**. Of the 95 others, 30 are this step's own (a filter, a count or one item of a
document's list; a fetch and "is it there" straight over the table's class are not among legend-engine's tests and are this step's too),
17 want `explodeSemiStructured`, 36 are step 5's, 2 wait for a ruling (below) and 10 are one of a kind. Its design, of the five things
the trial leaves open, is next.

**Its first piece is built, 2026-12-29** (the same page, "What is built"): what the table's own mapping leaves out of the document (a
list, what lies behind a list, an enumeration, whether an object is there) takes step 2c's reader; what it reads stays as the program
wrote it, to the byte. Legend-engine's JSON column tests go 33 to **44, none lost**; six of its emitted tests go from refused to the same
answer; the stress services `SD_Flatten` and `SD_FlattenLegs` pass. Left, in order: one item of a list by its place, a fetch straight over
the table's class, a value behind two joins. Three tests of `BindingMappingIntegrationTest` and one worked answer move from a refusal
to an answer; one of legend-engine's emitted tests shows the difference below.

**Found on the way, 2026-12-29, and fixed on the branch of step 2c:** a line that reads a value of the first of a list of its source's
objects (`$src.orders->filter(o|…)->first().item`, the idiom of one of legend-engine's own tests) answered with every item that matched,
and a fetch gave the source's object twice: over tables on `main`, over a JSON document since #727. It answers the first now, and what
the reader cannot read of the first is refused (`worked-answers/first-of-a-list.txt`). Three reviews of #727 did not ask it; legend-engine's
JSON column tests did, once their data loaded.

**Ruled by the user, 2026-12-29** (the table under "What the user decides"): the tests' data is read (58 of the 156, none
lost); a filtered list with no match keeps its row (register `json-column-list-row-with-no-match`); the answers of steps 2c and 2d
and of the fix that moved from a refusal to an answer are accepted. The 15 `SJ_` stress services do not stop there, as this page said: their data (`semi::SurfaceData`, written by
`scripts/corpus/build.py`) puts a document in a quoted cell with its quotes bare (`"{"ref":"TKT-1001",…}"`), which
legend-engine's reader of a line reads by taking each quote as a switch (register S191, the amendment of 2026-11-11) and
lite's reader refuses by name. `FOLLOW-UPS.md`.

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
| An object made in a line, `^Firm(name = 'x')`, when it is fetched | 2 | **Step 8,** which comes before the rest of this step |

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

### Step 8. What only Pure's mappings do, `^Class` first

The user's second goal, and third in the order: what a project's mappings do in Pure that legend-engine cannot run is what keeps the
project on Pure.

**Gives, first:** a line that makes an object, `firm: ^Firm(name = $src.firmName)`, answered when the object is fetched as it is when
it is read as columns.

- **Today:** read as columns it works; fetched, it is refused by name (`SourceTrees`: "the object that the line of 'firm' builds").
- **The right answer is known,** and legend-engine does not have it. 19 ways to make an object in a line were asked of
  legend-pure, legend-engine and lite (`model-to-model/step-8/ANSWERS.md`, 2026-12-29, with 23 other shapes): Pure answers 17 and
  refuses 2 when the mapping is compiled; legend-engine has 10 right, gives a wrong value with no error for 4 (a value inside the
  object worked out with an operator keeps its first operand: `Ann` for `Ann Lee`), fails inside on 4 (a made object holding a
  source's object, a copy, a set whose line reads a made object, a class no set maps) and answers 1 that Pure refuses; lite
  answers 2 and refuses 17 by name.
- **The design is drafted, not signed:** `docs/designs/2026-12-29-an-object-made-in-a-mapping.md`. A made object is a set written
  in place: it is given to its set as any object a line gives is, and written in a fetch's tree as the row's own object is. A trial
  of 80 lines (`model-to-model/step-8/spike.patch`, on #727's code) answers 18 of the 19 fetched from JSON, 5 of 6 over tables, and
  moves no other answer of the features' 188. Two questions for the user are at its end.
- **It should fit what is there:** a set written in Pure is held as a `^Target(…)` already (`ClassSources.PureSet.ctor`), so an object
  made in a line is the kind of thing a set's own object is. The design page says whether that holds for an object of a class with no
  set, an object inside an object, and a list of them (`$src.items->map(i | ^Item(…))`).
- **Beside `^Class`** legend-engine answers nearly all that Pure does: of 17 small programs in a line it fails on two (a function
  given a function, `match`). Lite refuses six that both answer: a function that calls itself, `fold`, `match`, the first of a
  sorted list, `at()`, and an enumeration's value by its name. They come after `^Class`, by how often mappings use them. The
  questions are `model-to-model/step-8/shapes.q`, for `ask.sh`.
- **What "Pure" answers here:** legend-pure runs a mapping by legend-engine's older executor, written in Pure
  (`core/store/m2m/inMemory.pure`). It never runs a merge or `name*:`, so for those there is no answer of Pure's.

### After the plan, each a project of its own

1. **A mapping written in the query:** `Row.all()->map(r | ^Person(name = $r.first + ' ' + $r.last))`, fetched or read on, with no mapping
   element. It follows from step 8. Later, by the user's word of 2026-12-29.
2. **Computed properties of an object that is not there:** `$p.boss.fullName` of somebody with no boss is nothing. Ruled ("Yes pure's answers",
   2026-12-25); needs a design page. `FOLLOW-UPS.md`, section 3.
3. **Typed objects in place of JSON text,** from model to model and graph fetch: possible, measured, a design page first. Section 5.
   Last, and on DuckDB first, by the user's word of 2026-12-29. What stands in its way, found that day: a query of a class with no
   `serialize` answers JSON text too; the plan's description of a nested value has no Pure type for a field, no way to tell a property
   that is absent from one that is null, and none of a fetch's options; five of the databases have real nested values; and the JSON
   stays where a program uses `serialize(…)` as a String and where the test runner compares answers.

The user, 2026-12-26: "Let's also not lose pure m2m and typed m2m/graph fetch as later follow-ups too".

## The old code goes with the steps

What the rewrite cannot say yet falls to the old composition: `SourceQueries.NotHere`, nine places. A step is not done while its places stand.

| Step | Its places | Then deleted |
|---|---|---|
| 3 | `extent`, first place that asks `fromPure`; `SourceTrees.serialize` (a checked fetch over tables) | |
| 4 | `read` and `unmapped` (several lines for one property); `given`, `extent`, `targetSet` (a merged class not read as one); `linked` (an association's set of another mapping) | `NotHere`, `ClassSources.composeModelToModel` and all that serves it: about 400 lines |
| 5 | | `CastNav`, `CastReRoot`: about 235 lines |
| 6, by the ruling of 2026-12-29 | `at`, `linked`: a dated class from one that keeps no dates | |

## What the user decides

**Open:**

1. #727: cut the list of one, or keep it (asked 2026-12-29, and again the same day with what was found: "Start here"). And step
   8's design page for `^Class`: its signature, and its second question (legend-engine's wrong values). Its first, an object made of
   a class that no set maps, they answered by asking for the rule that is there to be used again ("don't we have a shortcut
   /function /sugar in normalizer that we can reuse for copying whole objects when its just 1-1?"): the object as it was made, by
   the rule for a source's object handed on to a class no set maps.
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
| Dec 29 | The program's goals and the order of its steps | the top of this page, and "The order" |
| Dec 29 | A dated class filled from one that keeps no dates: the object is there at every date, over tables too. Built with step 6; legend-engine's test `nonMilestonedSourceToMilestonedTargetProperty::testWithHardcodedDate`, which lite passes today, then fails, with a register row | "Pure answer is good for date one but remind me what it does and what engine does" |
| Dec 29 | A line of a mapping in Pure that asks whether a column's document is there answers (step 2c) | "yes answering correctly is always good?" |
| Dec 29 | A test's CSV: `\"` in a quoted cell is read as legend-engine's loader reads it (register S191, amended) | "okay" |
| Dec 29 | A filtered list of a JSON column keeps the row with no match, where legend-engine's SQL drops it (register `json-column-list-row-with-no-match`) | "keep" |
| Dec 29 | The answers of step 2d and of the first-of-a-list fix that moved from a refusal to an answer | "moving to correctly answered always good" |

**A note on the date's.** It was given while this page said "Pure gives the object". Asked again that day, legend-pure gives the objects
only at the root and for every version; a property read at a date fails inside it, because the objects it makes carry no date. So the
answer rests on the rule (what keeps no dates is the same at every date), on legend-engine's own answers from JSON and at the root, and
on that test's own comment and its neighbour marked to be fixed. The user was told so the same day.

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
| An object made in a line | the object, where its class is mapped | right in its plainest forms; a wrong value, with no error, where a value inside it is worked out with an operator; fails inside on four forms (`model-to-model/step-8/ANSWERS.md`) | Pure's: step 8 |
| A merge | fails for more than one object | one object, of the first of each | one for each record, as signed |
| `match`, `instanceOf`, a cast on a list of subtypes | answers each | in part | Pure's are step 5's expected answers |
| `!=` over a list its filter empties | the object is kept | the same | step 7: lite drops it |
| `Firm.all().people->…` as rows | the people | | step 7 |
| A dated class from one that keeps no dates (asked 2026-12-29) | at the root at a date, and every version: the objects. A property at a date: fails inside | from JSON the objects, at the owner's date or another (every version fails inside). From tables nothing, in every form, though the objects at the root at a date | the objects: ruled 2026-12-29, step 6 |

## Out of the plan

56 of legend-engine's 231 tests: XML (12), units of measure (6), objects held in memory or a list with no stated order (13), and 25 written in
a form lite's runner cannot read (13 of them of an object handed on with no mapping of its class, which the feature check asks instead).

Not planned until somebody asks (the user, 2026-12-29): `internalize` and `externalize`, which lite declares and refuses when a query
is planned; and a mapping's old-style tests (`MappingTests [...]`), which lite reads and never runs. A mapping's `testSuites` do run.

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
