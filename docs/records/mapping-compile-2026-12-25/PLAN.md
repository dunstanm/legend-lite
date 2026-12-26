# The mapping compile: the plan of record, item by item (2026-12-25)

The user, 2026-12-25: "Can we please write this down as a formal plan we can track so we do each one and not
forget/skip/get off track", and "I would like to make sure we do all of these not just for speed but for
architecture - so I don't want to skip any of them".

This page is that plan. The design it executes is `docs/designs/2026-12-23-mapping-compile.md` (signed off, steps 1
and 2). Nothing here is a new design; the two places that need the user's word are marked **your word**.

## How this plan is kept

1. Items are done top to bottom within a part. An item is skipped or moved only on the user's word, written into its
   row.
2. An item is **done** when all four hold: its old mechanism is deleted (named in the row); every generated function
   of the two large models types to the same result as before; the unit tests pass; it is a pushed commit whose hash
   is in the row. It is **landed** when its pull request is merged.
3. No cache, memo or lookup table stands in for an item. No second type-checker.
4. After each item the numbers table at the bottom gets its row. JVM, both doors, both models, every item; one
   Chromium run at the end of each part.
5. Every report to the user leads with this page's counts: done, in progress, not started, waiting on the user.

Status words: **done** (hash), **in progress**, **not started**, **your word** (cannot start without it).

## Part 1. One walk of a mapping: the check at load and the build are the same code

Why, for architecture: the check at load was a hand-kept copy of the build that wrote nothing, and the build re-did the
copy's lookups behind 33 "the check ran first" guards. Two pieces of code had to agree on every rule. After this part
there is one piece of code a kind of set: it always decides, and builds where it is given something to build into.

Finish test for the part: `MappingReferences.missedByRecord` has no caller and is deleted, and `MappingReferences`
holds no walk of a set's or an association's lines.

| # | Item | Old mechanism that goes | Status |
|---|---|---|---|
| 1.1 | A relational set's join chains | the check's `chain`, `landing`; 1 guard | done `9d0a78ee` |
| 1.2 | Its structural pass and its routes | the check's structural walk; a second collection of routes; 3 guards | done `01676f38` |
| 1.3 | One driver for the set | `MappingReferences.RelationalWalk`; the build's `synthTableBackedParts` body | done `9ed50679` |
| 1.4 | Each line's value | the build's `translatePmToField`, `readField`, three embedded materializers, `terminal`; 6 guards | done `9ae2f9e4` |
| 1.5 | Its filter, its main table, a route's joins | second lookups of the filter and the main table; 7 guards | done `af4d5f0c` |
| 1.6 | Built from the set as written | the build's own notion of which properties are routed | done `e153e3c7` |
| 1.7 | Union members; model-to-model bindings; relation-function columns | the check's `union`, `m2m`, `relationColumns`; 6 guards | done `78c11757` |
| 1.8 | Association mappings: the relational predicate, cross-store lines, model joins | the check's `checkAssociation`, `predicate`, `firstLine`; 9 guards | not started |
| 1.9 | Inheritance sets; a set built from its parent's parts | the check's `inheritance`; 1 guard | not started |
| 1.10 | The columns a line reads, checked in the line's value step, errors reported in today's order | `checkColumns` and its helpers, a third pass over every line | not started |
| 1.11 | A line's property is found once a walk | the repeated lookups of one property by `shapes`, `onceEach`, `structureOf`, `declaredValues`, `coerceColumnToDeclared`, the chain steps | not started |
| 1.12 | The whole-set rewrites move inside the walk (a view's frame a line; unread lines skipped in place) | `ViewRelation.throughFrame` and `UnionSynthesis.readLines` as passes ahead of the walk | not started |
| 1.13 | On a full check at lite's door a set is walked once, at load | the second run of the walk for a set that is built | **your word** (below) |
| 1.14 | Delete `missedByRecord` | the guard itself | not started (16 callers left at `e153e3c7`; 10 once 1.7 is in) |

**1.13, what needs your word.** Today the load step always decides and never builds; the build runs when the
type-checker first asks for a mapping's functions. Walking once needs the record of a mapping to come from whichever
walk runs first. Proposed, with no new switch: a mapping's record is made when first asked for; lite's check asks for
the functions first (so the one walk decides and builds), legend-engine's check and a model loaded for queries ask for
the record alone (so the walk only decides, as today). Errors keep their text and order. It changes one sentence of
the normalizer-on-demand design ("each mapping's record checked in E"), so it needs a design page signed by you.
Measured ceiling of the gain on the JVM: about 1% of a lite-door check on the trading model, about 3% on the projects
model (the trading model's 1,848 sets that extend another are already walked once).

## Part 2. Typed nodes from the start (the signed design's step 2, and step 1's second half)

Why, for architecture: the design says the type-checker's operations take typed operands and the normalizer is one
caller of them. Today the normalizer builds a tree of set nodes and two more passes in the type-checker walk that tree.
After this part the walk of part 1 calls the type-checker's operations as it goes and there is no tree in between.

Finish test for the part: `SetNode`, `SetTyper` and `ExtendedSet` are deleted; the test-only Pure writer and its
comparison guard are deleted; the layer table's ModelNormalizer row says "typed set functions".

| # | Item | Old mechanism that goes | Share of a lite-door check today (JVM profile, trading / projects) | Status |
|---|---|---|---|---|
| 2.1 | Set nodes in place of written Pure | the Pure the normalizer wrote, its name resolution, its overload search | (in pull request 601's numbers) | **done** `76640d2e`, pull request 601 |
| 2.2 | A set's rows built typed: table reference, join hop, filter | those cases of `SetTyper.direct` | 9.5% / 11.6% for all of `SetTyper.direct` on class sets | not started |
| 2.3 | The construction and plain columns built typed; a field checked against its property where it is bound | `NewChecker.ofSet` as a separate pass | 5.9% / 4.8% | not started |
| 2.4 | A line's expression built typed | the expression cases of `SetTyper` | within 2.2's share | not started |
| 2.5 | Unions, associations, model-to-model sets built typed | `SetTyper.call` on the other functions | 2.7% / 3.2% | not started |
| 2.6 | A set that extends another is built from its parent's typed set by construction | `ExtendedSet` (comparing two functions as written); the normalizer's `extended` and `declaredAlike` | 4.1% / 2.4%, and 3.2% / 0% in the build | not started |
| 2.7 | Delete `SetNode`, `SetTyper`, the test-only Pure writer and the comparison guard | the tree in between | | not started |
| 2.8 | The layer table's ModelNormalizer row, and this design's text, say what the code is | | | **your word** (rule text) |

What is not known: how much of those shares goes. The design's spike measured typing at about a quarter of the cost
where sets were built directly; that was scratch code on the plainest sets.

## Part 3. The small fixes found on the way

Each is its own small pull request, measured alone, after parts 1 and 2 so it is not written twice.

| # | Item | Where it is | Status |
|---|---|---|---|
| 3.1 | A table is resolved once for a set's column check | branch `claude/bind-once-1798210000`, tested | parked (1.10 may absorb it) |
| 3.2 | One string a name in the tokenizer | same branch, tested | parked |
| 3.3 | Three name guards run only on calls a person wrote | same branch, not tested | parked (2.7 may make it moot) |
| 3.4 | A set's class and main table found once for its lines | branch `claude/set-declared-once-1798160000` | parked (1.11 absorbs it) |
| 3.5 | A condition of column equalities typed from the set's record | branch `claude/set-conditions-1798150000` | parked (2.2 absorbs it) |
| 3.6 | Fewer allocations in relational operations | a stash on `claude/alloc-round-1798200000`, never measured | parked |

Measured for 3.1 to 3.3 together, Chromium, lite's door, 21 pairs each order: the projects model 685 to 646 ms and
658 to 639 ms; the trading model 734 to 716 ms and 765 to 732 ms.

## Part 4. Landing

| # | Item | Status |
|---|---|---|
| 4.1 | The one-seam scoreboard: the count of calls into the edition rows 144 to 146, and one new chain end at the type-checker's table-reference method, for pull request 601 | **done** `3100dacf`, on the user's word (2026-12-26: "Yes on scoreboard count"); 144 to 145 since `f4b893ab`, with no new chain end |
| 4.2 | Pull request 601: CI green, the independent review, a merge of `main`, landed | **done** `76640d2e` |
| 4.3 | Pull request 628 (items 1.1 to 1.7, stacked on 601): CI, the review of its own commits, then after 601 lands a merge of `main` and a review of its whole diff | in progress: 601 landed and `main` merged; the review of its own commits found one fault and two smaller points, and the review of its whole diff one more fault, all fixed |
| 4.4 | Items 1.8 to 1.14: pull request 633, stacked the same way, renumbers them | in progress |
| 4.5 | Part 2: one pull request a family of construct, as the design orders them, each deleting what it replaces | not started |
| 4.6 | Close what this replaces: pull request 540 (a proposed design), the spikes 547 and 554 | at the end |

## Recorded so it is not lost, not part of this plan

- The front half of a compile (the tokenizer and the parser 15% to 18% of a lite-door check and 29% to 32% of an
  engine-door compile; name resolution 4% and 7%; the model's elements 5% and 8% to 10%). Another session's pull
  requests 612, 614 and 615 work there; they need the user's approving review.
- The design's step 3 (the mapping compile reads the protocol records): not signed off; measured again after parts 1
  and 2.
- Pull request 497 (a class's lookup expands only the mappings that map it): held, the user declined to sign.

## The numbers, one table

A model check, median. JVM: 160 runs, the later half, three pairs. Chromium: interleaved pairs in one tab.

| State | Engine door, trading (JVM) | Engine door, projects (JVM) | Lite door, trading (JVM) | Lite door, projects (JVM) | Lite door, trading (Chromium) | Lite door, projects (Chromium) |
|---|---|---|---|---|---|---|
| `main` at pull request 601's merge base | | | | | 871, 885 ms | 681, 750 ms |
| Pull request 601's head | 119 to 121 ms | 115 ms | 227 to 230 ms | 203 to 211 ms | 749, 749 ms | 670, 656 ms |
| Items 1.1 to 1.3 (`9ed50679`) | 115 to 116 ms | 117 ms | 226 to 232 ms | 207 to 212 ms | not run | not run |
