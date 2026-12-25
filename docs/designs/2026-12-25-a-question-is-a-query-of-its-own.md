# A question about other objects is a query of its own (2026-12-25)

**Amends** `2026-12-23-model-to-model-as-source-queries.md`, and the page the user signed on 2026-12-25 to carry it
through every part (`2026-12-24-model-to-model-whole.md`; it lands with step 2, which is its build). Their rewrite stands:
a query over a class mapped in Pure becomes the same query over the class it is mapped from. What they left out is why
that was not enough.

**Signed off:** the user, 2026-12-25. Told the four steps under "Landing", and which parts were known and which were
guesses: "only focus 100% only on getting m2m done properly ... do the real work to get to the right design and then
execute properly". Told the two answers that change, after the design had been proved: "Yes pure's answers". Told the
third, and what was left to do: "Yes leave it failing, finish and land step 1". Told which tests' SQL and saved plans
grow, and by how much ("Measured"): "Yes to all sql / plan size".

**In one line:** what a query asks about other objects than its own row's is planned as a query over those objects, by
the same planner, and never worked out on a row joined to them.

## The root cause

The planner lays a query out as one joined row and works every expression out in that row. Two kinds of expression do
not belong there, whatever the mapping:

1. **A question about other objects.** "The heaviest of my boss's pets" is asked of all the pets together. In the row
   there is one pet at a time. The planner knew some shapes of question and wrote each its own way (2,895 lines of
   `CorrelatedSubselects`, and `ExistsSub` with four classes that make them); any other shape it refused, or answered
   pet by pet without an error.
2. **A function of an object that is not there.** Ann has no boss. In the row her boss's columns are empty, and
   `name + '!'` of an empty name is `!`: a value made out of nobody.

Model to model asks both all the time (a mapped property is a function of a source object, reached through others), so
it met the two faults first, and thirty special cases grew around the rewrite to dodge them. No mapping is needed to
see them: the queries the rewrite writes were asked of plain classes over tables, 516 of them, and `main` answers 211
right, 176 wrong without an error, and refuses or fails on 129.

## The rulings it rests on

G1, one road: a question is planned by the one planner, not by a writer for each shape of question. Invariant 4, no
fallbacks: what neither side of the rule covers is refused by name, never answered value by value. The upstream-fidelity
tenet, as amended 2026-12-24: where legend-engine's answer is its own bug, every edition gives Pure's. The execution
tenet: the database computes every value. It changes no ruling; the answers it moves were put to the user (below).

## The rule

1. **A question is a query of its own.** A function that takes a list and gives one value, asked of a list the row
   leads to, is resolved as any query is, over the rows the list's first step to many leads to: an object before that
   step (`$x.firm.people`) the row joins once, as it does for its columns. What the question reads of the row around
   stays as values to be filled in (`TypedSubQuery`). Its conditions, sorts, and the questions inside it need nothing
   of their own: it is the same planner, called again. The tables a mapping joins on the way belong to the question,
   never to the row. Three kinds of list are read so and need no planner beside it: objects, values of objects, and
   values a mapping reads through a join (`names: @PF | PERSON.NAME`). Two lists joined together (`concatenate`) are
   asked one by one where the answers can be put together (a size is the sum of the sizes, `exists` holds where either
   does); else the rows of two lists of values are read together, each found by its own keys.
2. **That is the default, and the row's list is closed.** On the row stay: values and functions of an object a to-one
   path leads to; what is asked of one such value, however the path is spelled (`$x.firm.name` and
   `$x.firm->map(f|$f.name)` are one path), but for `count`, `exists` and `forAll`; a list asked for as it is, a row a
   value; and `==`, asked of each value of a list. What is on neither side is refused by name.
3. **A function of an object stands where the object is there**: where a column the join compares holds a value, or
   else the key of its table does. An object with neither is refused by name. A derived property read with a dot is not
   one yet ("Left for later").

One piece of lite's own had to say what it meant. `#Cypher{...}#` asked "is there a node" of a row's whole list of
relationships, and relied on being answered row by row; it now asks it of the row's own node (`CypherToPure`). Its
answers stay as they were but for one kind: the node an `OPTIONAL MATCH` reaches through a table between, by a link that
leads to nobody, is absent (`main` answers a node with no id) (`CypherDanglingEdgeTest`).

## How a question is written

| | SQL | why |
|---|---|---|
| Whether there is one (`isEmpty`, `exists`, `forAll`, `contains`, `in`) | `EXISTS (SELECT 1 FROM ... WHERE p.firm = f.id ...)` | the database stops at the first |
| Any other, its rows found by the row's own keys | one `LEFT JOIN (SELECT p.firm, SUM(p.age), MAX(p.age) FROM ... GROUP BY p.firm)`, shared by every question asked of the same rows | each question as its own subquery reads the list again |
| Any other | a subquery in its place | no key to group by |

One million firms and five million people, DuckDB, in seconds:

| | a subquery for each question | one shared join |
|---|---|---|
| 1 question of each firm | 0.23 | 0.16 |
| 3 questions of one list | 0.63 | 0.21 |
| 10 questions of one list | 2.23 | 0.39 |
| 1 question, the firms of one town in a hundred | 0.02 | 0.08 |

Three passes over the finished SQL do this, and know nothing of classes or mappings: `QuestionJoins` (the table above),
`JoinedTables` (a question's tables are joined to it directly, not each as a query of its own) and `PresenceChecks` (the
check that an object is there is left out where its value is empty without it).

**No table inside a table reads the row around.** H2 has no way to write it, for any function (every version from 2.1
to 2.5 was tried). So a condition on the row around stands above the question's joins, and the values that find the rows
of a `DISTINCT` or of two lists read together are columns of theirs, compared outside. What is left (rows of each row's
own, sorted and cut) H2 refuses by name.

## Answers that change

Asked, and ruled for every edition ("Yes pure's answers"). Six of legend-engine's own tests expect its answers, and
join the corpus's fail rosters on both databases:

- **A question about a list is asked of the whole list** (register `question-of-a-list`): 3 tests.
- **A function of an object that is not there is nothing** (register `function-of-a-missing-object`): 2 tests.
  `map-over-no-value` had left this case open. Not yet a derived property read with a dot ("Left for later").
- **Two lists of objects joined together keep their own rows** (register `lists-joined-together`): 1 test. Ruled on
  its own: "Yes leave it failing".

Kept as legend-engine has it: the row a query's own root keeps for an object that leads to none, its values empty; a
sum, a maximum or a joined text of no values is null; `$f.people.name == 'ann'`, asked of each value.

## Left for later

**A derived property of an object that is not there, read with a dot.** `$p.boss.fullName` of a person with no boss is a
single space here, as on `main` and in legend-engine; `$p.boss->map(b|$b.fullName)` is nothing. By the ruling both are
nothing. The first review of this step found it. The type-checker has to write it as the function of an object it is;
tried here, that took a special case in each of four places that read paths, and four more of legend-engine's tests
expect the space. Model to model writes every mapped property as such a function, so step 2 gives it one form first; then
it gets a page of its own, for the user to sign. Asked whether to leave it out of this step, the user: "Dunno what do you
think? Should we design it now while hot or later"; answered: later.

## What is deleted, and when

A step is done when its old way is gone. Until a step lands, what it moves still asks the old way:

| Step | Moves | Then deleted |
|---|---|---|
| 1, this page | stored classes: columns, filters, sorts, groups, and conditions inside a list | the hook that rewrote casts while filters were lifted (`SyntheticHeads`); classes mapped in Pure still ask every other old way |
| 2 | classes mapped in Pure: only the rewrite is left (`SourceQueries`) | the thirty special cases beside the rewrite; `ClassSources`' composition; the old aggregates (`aggScan`, `foldAssociationJoins`' second half, `foldChainMid`) |
| 3 | graph fetch: a node's computed value is a value of the row or a question | `ExistsSub` and what makes it, `NavReducer`, `GraphAggDecorrelate`, `GraphEmission`'s own evaluators of a derived property |

## Measured

On DuckDB, `main` before this step and after it. "Right" is Pure's answer, worked out from the rows, or null for a sum,
a maximum or a joined text of no values (kept, below "Answers that change").

| Asked | before | after |
|---|---|---|
| The 516 queries the model-to-model rewrite writes, over plain classes | 211 right, 176 wrong, 129 refused or failed | 472 right; the other 44 keep legend-engine's row for an object that leads to none |
| 254 questions inside a condition on a list | 86 right, 26 wrong, 142 refused | 246 right; 8 as before (a list asked for as it is, `==` value by value) |
| 865 functions of a list | 281 right, 180 wrong, 404 refused or failed | 806 right; 42 refused by name; 17 as before (`==` value by value) |
| 1,200 questions about the values of an object that may not be there, in every spelling | 972 right, 6 wrong, 222 refused or failed | 1,200 right |
| 56 `#Cypher{...}#` queries over plain associations with links to nobody | 10 of them count nobody as a node | those 10 right; the others as before |

legend-engine's own tests: the six above fail. Two that `main` refuses pass (`testembeddedMapping::existsRecursiveTDS`,
and EMIT's `headcountAcrossTwoHops`). Three more pass but for an object legend-engine's rows repeat and Pure gives once,
the first ruling again (named in its register row). No other moves. The stress corpus loses none and gains none (what it
stacks is mapped in Pure or fetched as a graph: steps 2 and 3).

**SQL and saved plans** of legend-engine's own tests, against `main`: DuckDB's SQL is 218 characters longer in 3 groups of
tests and 16,828 shorter in 29; its saved plans 7,685 longer in 7 and 263,024 shorter in 28. H2's SQL is 257 longer in 4 and
18,853 shorter in 28; its plans 7,770 longer in 7 and 265,374 shorter in 28. Of lite's own queries two groups are longer, by
46 characters in all.

## Refused by name

- As on `main`: the size of a `limit`, `take`, `drop` or `slice` of a list of values; a value of the first object of a
  list; a map as an answer (`groupBy` of a list); the text or sum of a list joined with a written value; two lists of
  objects joined together, then told apart, sorted or cut.
- An association whose condition reads what further objects of its target hold.
- A function of an object whose table has no key and which no equality joins.

## The proof and its guards

`WorkedAnswersTest`: 509 queries whose answers are worked out from the rows by Pure's rules, apart from any
run, on DuckDB, H2 and SQLite. `StoreEscapees` refuses a question left unplanned. The stress corpus and legend-engine's
own tests judge that nothing is lost.

## Tier and landing

Tier 2. One pull request a step, none started before the one before it has landed:

1. **The two faults in the planner**, no model to model in it (this page's build).
2. **Model to model is only the rewrite.** At least 5,632 of the stress corpus's 5,713 services copied behind a Pure
   mapping are right (`main`: 3,230), none lost that `main` answers.
3. **Nested JSON on the same two rules.**
4. **The rest, one at a time:** checked fetches, merges and explosions, JSON in a table's column, computed properties
   of table mappings.
