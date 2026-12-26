# Handover: the mapping compile (2026-12-26)

For a session that takes this work over with none of its conversation. The plan is `PLAN.md` beside this page and it
governs: this page adds only what the plan, the designs and the pull requests do not say. Delete it when part 1 has
landed and nothing here is news any more.

## Read, in this order

1. `AGENTS.md`, whole.
2. `PLAN.md`: its rules, part 1's table, item 1.15's steps.
3. `docs/designs/2026-12-25-a-mapping-is-resolved-once-at-load.md` (signed off): part 1's end state, and what it will
   not do. Then `docs/designs/2026-12-23-mapping-compile.md` (signed off, steps 1 and 2): part 2's.
4. The descriptions of pull requests 601, 628, 633 and 662.
5. The code, in `core/src/main/java/com/legend/normalizer`: `MappingPrePass` (the load step), `MappingValidation`
   (its rules and the record), `MappingReferences`, `ResolvedMapping` (the record), `SetFrame`, `ResolvedSet`,
   `SetWalk` (the one walk, deciding or building).

## What is wanted

Faster model edits in the browser's tab, at both doors, legend-engine's (`compilation/compile`) first; and a mapping
compile an expert would write: one pass, typed nodes, no written Pure, one piece of code a rule. The user asks for
every item of the plan, for the architecture as well as the speed. Settled, so not to be proposed again:

- No cache, memo, index or lookup table in place of the one walk. No second type-checker.
- "Edit less" (a delta compile) is not the answer to a compile that is slow.
- No side projects. An item is not swapped for an easier one.
- Before a step is built or merged, say whether a better design is known.
- Nothing is pushed to `main`; a pull request merges only when the merge flow's conditions hold.

## Where it stands

Counts: `PLAN.md`, its first section.

Pull request 601 is on `main` (`76640d2e`, 2026-12-26). The rest is a stack of three draft pull requests, each on the
one above it.

| Pull request | Branch | Holds |
|---|---|---|
| 628 | `claude/single-walk-1798220000` | items 1.1 to 1.8: the check and the build are one walk |
| 633 | `claude/resolved-at-load-1798230000` | items 1.9 to 1.14, item 1.15's steps 1 to 3, the Pure half of step 4 |
| 662 | `claude/resolved-at-load-rest-1798247679` | step 4's Relation half, step 6, step 5 in part (`db102d1c`); the rest of part 1 goes here |

What it is worth so far, `main` against 633's head at item 1.13, Chromium, lite's door: the trading model 836 to 695
ms, the projects model 719 to 632 ms. At legend-engine's door: no difference, on either host.

**Nothing blocks landing but the merge flow's own conditions.** The user's word on the one-seam scoreboard
(2026-12-26, "Yes on scoreboard count") covered the count 601 raised and its three totals, nothing else on a strict
ledger.

**The order of landing:**

1. Merge `main` into 628, point the pull request at `main`, have its whole diff reviewed (`tools/ci/AUDIT_BRIEF.md`, the
   report posted on the pull request), land it on a green CI. Push only when its CI is idle.
2. Then 633 the same way, its timing against `main` measured first (rule 4 of the plan).
3. 662 when part 1 is finished. Watch `main` after each.

Where `native-claims.tsv` or `ratchets.tsv` conflicts in a merge, regenerate it: `bazel run //core:update_generated`,
`bazel run //parser-equivalence:update_ratchets`.

**What 601's five reviews taught.** A row that an expression a person wrote reads by another name has a name of its
own (`SetNode.Row.own`), which nothing the expression binds can take. A new place that gives such a row a name uses
it: a name fresh against what has been seen so far misses what is written into the expression later.

The user was told that the recommendation is to land the first three without waiting for the rest of part 1, and has
not objected.

## The next work: the rest of item 1.15, on 662

`PLAN.md` has the steps. How each is to be built, as worked out from the code; delete a paragraph when its code is in.

**Kept true throughout.** A set of an included mapping is resolved in the including mapping's record, never read from
its own mapping's (store substitutions change it, and a failing included mapping is walled without walling the one that
includes it). An inferred main table is never written into the set: code asks whether a main table is *written*
(`UnionSynthesis.tableKey`, `ownSharedKeys`, `recordKeyThreads`, `StoreSubstitutionRewrite`, `MappingPrePass`,
`MappingReferences`, `SetWalk.mainTableOf`). `ImplicitInheritance.apply` compares tables before store substitution.
A failure met at load that only the writing raised is kept as data (`Found`) and raised where it is read.

**Step 5, the rest: an association mapping's lines are resolved once a mapping.** One list on the record, made at the
start of `MappingValidation.record`, before the view: every line of every Relational association mapping of the closure
in its order, with its association, the classes it goes from and to, the id of the set it is written from, and whether
it goes between the two classes' roots; an own line with its chain, resolved from its source set's table, its refusal
kept. Read by the view (`injectMultiHopAssociationPMs`), `associationLines`, `keysFrom`, `predicateLine`, `ends`, the
withheld reason, `predicate`'s check that every join is there, and legend-pure's rule
(`associationChainsFromTheirTables`), each of which goes over the closure's lines itself today. A line of an
association the model lacks is left out of an including mapping's list: today the tolerant build of such a model
crashes ("F7.8: empty answer at AssociationSynthesis#1"). The rule is asked of refused associations too, so the chain
lives on the line, not on `ResolvedAssociation`. `anchorTableOf` gives a set of an included mapping no parent's lines
before the view and its parent's table after it: keep both answers.

**Step 7: the implied sets are read off what the classes declare.** `Declared`, what a class declares of each of a
set's lines, is made for every relational set before the implied step instead of inside the name rules after it; making
it raises nothing. While it is made it keeps the lines that go to a named set, with the class each is under. The
implied step goes over those alone; `MappingValidation.run` holds its rules to the declarations already made, its
errors in today's order. `collectRoutedJoins`, `recordOwner` and `embeddedOwner` go. The implied step's own errors stay
where they are raised (`MISSING association`; an Inline line that returns to itself; a property routed under two
owners), so it still follows Inline lines into the mapping's sets. This replaces an earlier idea, splitting the
resolution of a set in two around the implied sets, which was larger and gained nothing over it. What it can save: most
of the implied step's 2.0 ms on the trading model and 2.6 ms on the projects model, of about 115, at legend-engine's
door on the JVM.

**Then** 1.16 (a set over a view: the view and the set rewritten through its frame found at load, a gap kept), 1.17
(the guard at zero; also the typing programs, which still look their lines up themselves: `M2mTypings`), the timing on
both hosts. Then part 2, whose ceiling is 22% to 25% of a lite-door check by the JVM profile; how much of it goes is
not known until item 2.2 is measured. Part 2 does nothing at legend-engine's door, which writes no mapping's functions.

## How a change is checked

`scripts/compare.sh [<commit>]` holds the working tree to a commit (`HEAD` unless one is given): both large models'
generated functions typed, every failure at every edition, and three probes of good and refused sets, one line each,
IDENTICAL or DIFFERS. It builds what it needs from the repository, the two models too: the projects' text
(`docs/records/pmcd-json-speed-2026-12-15/scripts/make-model.sh`) and `//scripts/corpus:trading_model`. About 100
seconds on four cores once Bazel has built the libraries. `compare.sh --time [<commit>]` times both, on the JVM. Any
difference is a defect or the user's decision. Neither large model has a set whose main table is inferred, an unread
line, a property routed under two owners or a splice that returns to itself: a change to such a rule needs its cases
added to the probes, refused ones included.

**What the stack is known to answer differently from `main`** (`compare.sh f546d6ed` on 662, 2026-12-26; anything
else is new):

- Trading model, typed: 22 generated functions. In 20 a Relation set's row is named `src` where it was `rf_row`; two
  are refused in fewer words. The same two are its two differing failures. Pull request 601 says so.
- Two broken shapes crash `main`'s check and are answered from pull request 628 on. A Relation set whose Inline line
  returns to itself overflowed the stack; it is a gap of lite's now, raised where the set's function is written. An
  enumeration mapping that does not exist, on a line read through a Binding, was an internal error; it is a model
  error now.
- The projects model and the probe of relational sets: nothing.
- From 628 on, a table's direct filter that reads a view's column reads it through the joins the view takes, and only
  where the column is one row's own value. A view with a filter of its own, a column that aggregates at any depth, and
  a column of a grouped view that is none of its keys are refused by name at the query; `main` answers them from single
  rows. legend-engine's SQL for such a filter names a view nothing joins, so it has no answer to follow.

Then, before a push (`--jobs=3 --local_test_jobs=2` on four cores):

```
bazel test //core:core_tests_normalizer //core:core_tests_compiler //core:core_tests_architecture \
  //core:core_tests_model //core:core_tests_resolver //core:core_tests_root //core:core_tests_parser \
  //core:core_tests_integration //core:guardrails //core:guardrails_edge //compatibility/test-runner:guardrails
```

`//parser-equivalence:update_ratchets_test` as well where a test file was added or changed, and
`//core:update_generated_{0..5}_test` where a native or a generated file was.

Chromium: build `//wasm:planner_dir` (lite's door) and `//wasm:engine_planner_dir` (legend-engine's) at each commit,
keep the folders, and run `scripts/pair.sh` on the two: it says each difference with its error, about 1 in 100 at four
launches. A compile of a large model fills the browser's young heap about five times, so a launch in which the collector
always falls at the same points of a compile reads some hundredths too fast or too slow; the script moves them about.
The JVM: `scripts/OneCheck.java`, one build a process, six rounds and more. Two builds in one JVM disturb each other:
the one loaded first read 10 to 30 in 100 slower in half the runs, whichever it was.
Legend-engine's door is timed on the model as JSON (`scripts/EngineJson.java` writes it), lite's on its text. Nothing
else may run during a timing; `bazel shutdown` first.

**Guards this work has met,** each of which moves only with a dated note naming the task:
`ArchitectureTest.theExpansionRaisesNoModelError` (its list of methods that make a model error),
`ErrorShapeGuardrailTest.catchThatReturnsValueOnlyShrinks` (33 on `main` and 601, 34 on 628, 35 on 633, 36 on 662),
`FallbackLedgerTest.theEmptyAnswerFunnelIsPinned`, `CodeShapeGuardrailTest.mutableInstanceStateIsExplicit`,
`SystemArchitectureTest.theNormalizerBuildsNoPure` (zero, and stays zero).

## Tried, and not to be tried again

- **The spikes, pull requests 547 and 554.** Fast because they left things out, on the plainest sets. Read for ideas,
  never merged.
- **A resolved object for every line.** 2 ms slower in every pair. A line that carries no join and holds no line gets
  none, and a set that shares its parent's lines shares its parent's resolved ones.
- **Reading an included set from its own mapping's record.** Wrong, above.
- **A fallback lookup where a resolution is missing.** The design forbids it. A missing resolution is a bug, raised as
  one.

## Faults of `main`'s, found and left

- A set over a view reads a column that works over an aggregate as a row's: under a `~groupBy`, `plus(max(T.X), 1)` is
  `ANY_VALUE(T.X + 1)` and `joinStrings(T.X, ',')` one row's text; without one, `max(T.X)` gives a row for each row of
  the table. Item 1.16 rebuilds that read and should answer them, or refuse them by name
  (`GroupBySynthesis.aggregates` says which columns).
- Refused or wrong at the query, each with a rare shape: a model's ordinary function called in a relational line;
  `paginated(T.A, 1, 2)`; a condition's lambda parameter named as a table's alias in the SQL (`t0`); a user function
  in a condition over a set with an expression line, or taking a lambda; a filter over a view's column read through a
  join to that view, where the column joins further.

## Not this work's

Pull requests 612, 614 and 615 (the front half of a compile, another session's) need the user's approving review. 497
is held: the user declined to sign it. 540, 547 and 554 are closed at the end (item 4.6).
