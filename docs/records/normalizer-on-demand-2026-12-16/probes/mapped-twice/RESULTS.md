# A property its set maps twice: legend-pure, legend-engine and lite, run 2026-12-18

The fourth audit of PR #336 found that lite refused a property routed twice to one set in one placement of the two
lines and still answered in the others. So every placement was written as a model and asked of the three, before
anything was built.

- **The models:** `generate.py` writes the 24 beside any directory (`python3 generate.py <dir>`), each the seeded
  model of `../engine-queries/d14_routed_twice_two_joins.pure` with a third firm (id 30, so the join by age finds
  one for Ann) and the person's and the firm's class mappings as its row below writes them. `@A` is
  `PersonFirm(PERSON.FIRM_ID = FIRM.ID)`, `@B` is `PersonFirmByAge(PERSON.AGE = FIRM.ID)`. Ann is 30 and of firm 1
  (Acme), Bob 40 and of firm 2 (Bolt), Cy 50 and of none.
- **legend-pure 5.99.0:** the compile verdict, by lite's record of its rule (`MappingReferences.once`, each shape of
  which was run through legend-pure's own compiler: `../three-compilers/`, the probes `s2` and `d1` to `d15`).
- **legend-engine 4.145.0:** plan generation and the plan run on H2 2.1.214, through the engine runner's classpath
  (a scratch main, not committed). Its answer to every query of `requests.tsv` on every model is kept as data:
  `engine-answers.tsv` (404 cells; the last five queries were asked of the embedded models alone).
- **lite:** each query at legend-engine's door, in legend-engine's edition, on `main` (`882b7d5a`) and on this
  build (a scratch runner, not committed). The build's own tests hold the same placements
  (`MappingCheckedByEditionTest`, `RefusalInvariantTest`).

## What each said of a query that reads the property

Every model compiles on legend-engine, and on lite in legend-engine's edition. On legend-engine and on `main` a
query that does not read the property answers the same rows, in every row below. In this build, "the set
refused" is every query that reads the set that maps the property twice (the person's; in `e1` and `e2` the
person's too, which embeds the firm), in the property's words; a query on another class answers.

| probe | the lines | legend-pure | legend-engine | lite on `main` | lite, this build |
|---|---|---|---|---|---|
| `y1` | `firm: @A, firm: @B` | refuses the mapping | **the last line's join alone:** Ann, Thirty | the first line's: Ann, Acme. **Other rows** | the set refused |
| `y1r` | `firm: @B, firm: @A` | refuses | the last line's: Ann, Acme | the first line's: Ann, Thirty. **Other rows** | the set refused |
| `y1s` | `firm: @A, firm: @A` | refuses | one join: Ann, Acme | the same rows | the set refused |
| `y2` | `firm[w_Firm]: @A, firm[w_Firm]: @B` (the root set by its id) | refuses | the last line's | the first line's. **Other rows** | the set refused |
| `y3` | `firm: @A, firm[w_Firm]: @B` | refuses | the last line's | the first line's. **Other rows** | the set refused |
| `y4` | `firm[f2]: @A, firm[f2]: @B` (a set that is not the root) | refuses | a projection: **either join's rows** (Ann twice: Acme and Thirty). A graph: fails ("... an element at offset 0 where the collection is of size 0") | the projection: the same rows; the graph fails in the database ("Scalar subquery contains more than one row") | the set refused |
| `u1` | `firm[f1]: @A, firm[f1]: @B, firm[f2]: @A` (the firm a union of `f1`, `f2`) | refuses | **no firm for Ann:** Ann, null; Bob, Bolt | Ann, Acme. **Other rows** | the set refused |
| `u2` | `firm[f1]: @A, firm[f1]: @A, firm[f2]: @A` | refuses | Ann, Acme; Bob, Bolt | **Ann twice**; the graph fails in the database | the set refused |
| `u3` | `firm: @A, firm: @B`, the firm a union | refuses | fails ("Found unexpected Operation set implementation for w_Firm on properties firm,firm") | the first line's join: answers | the set refused |
| `x2` | the root set extends a set with `firm: @A, firm: @B`, and has no line for the firm | refuses (the parent's lines) | the last line's | the last line's: the same rows | the set refused |
| `x6` | the root set extends a set with `firm: @A`, and has `firm: @A, firm: @B` itself | refuses | the last line's | the last line's: the same rows | the set refused |
| `x3` | the parent has `firm: @A, firm: @B`, the child `firm: @A` | refuses (the parent's lines) | the child's line: Ann, Acme | the same rows | the same rows: the child's one line replaces the parent's two |
| `x1` | the parent has `firm: @A`, the child `firm[w_Firm]: @B` | **compiles** (it counts a set's own lines) | the child's line: Ann, Thirty | the parent's line: Ann, Acme. **Other rows** | the set refused: louder than both (below) |
| `x1b` | the parent has `firm: @A`, the child `firm: @B` | compiles | the child's line | the same rows | the same rows |
| `x4` | the parent has `name: PERSON.NAME, name: PERSON.BORN_TEXT`, the child no line for it | refuses | refuses the query ("Found 2 property mappings found for: "name" in "c0"") | the last line's value: **a wrong answer** | refused where the name is read, as legend-engine; any other query answers |
| `x5` | the same parent, the child `name: PERSON.NAME` | refuses | the child's line | the same rows | the same rows |
| `e1` | `firm ( legal: ..., addr: @PA, addr: @PB )`, the firm embedded, its address joined twice | refuses | a projection: **both joins' rows** (Ann twice: Oslo and Lima); a graph: **the last join's alone** (Ann, Lima) | the first join's, in both: Ann, Oslo. **Other rows** | the set refused |
| `e2` | `firm ( legal: ..., addr: @PA, addr: @PA )` | refuses | one join | the same rows | the set refused |
| `e3` | `firm ( legal: PERSON.NAME, legal: PERSON.BORN_TEXT, addr: @PA )` | refuses | refuses the query ("Found 2 property mappings found for: "legal" in "w_Person_firm""); the address answers | the last line's value: **a wrong answer** | the same as legend-engine: refused where the legal is read, and the address answers |

The controls (`y0`, `y0b`, `u0`, `x0`, `e0`: one line each) answer the same rows on legend-engine and on lite, but
`e0`'s two filters (below).

## What it comes to

- **legend-engine has no one reading of a class's property mapped twice.** By where the two lines stand it reads
  the last line's join, either join's rows, no firm, both joins' rows in a projection and the last's in a graph of
  the same mapping, or fails. A data type's property it refuses, plainly. legend-pure refuses the mapping, always.
- **lite on `main` had another reading for each:** the first line's join where legend-engine reads the last's,
  each row twice in a union's member, the last line's value of a data type's.
- **This build answers none of them.** A data type's property mapped twice is refused where a query reads it,
  naming it, and any other query answers, as legend-engine refuses it. A class's refuses every query on its set
  ("property 'firm' of 'w::Person' has two mappings, and a property takes one: two mappings of a class's property
  are not supported"): a navigation is read through its join and its routes besides its binding, and lite has no
  refusal those readers raise but the set's own (the record's section 12). Where legend-engine's reading was right
  by accident, a line written twice (`y1s`, `u2`, the probes `d4`, `d5`, `d7`), lite refuses where it answered
  legend-engine's rows: delete the second line.
- **Louder than both upstreams, in one shape** (`x1`): a set whose own line joins the set its parent's line joins,
  one written with the set's id and one without. legend-pure counts a set's own lines and legend-engine reads a
  set's own lines before its parent's; lite merges a child's lines into its parent's by property and set named, so
  both lines stand. `main` read the parent's join there: other rows than legend-engine's. Merging by property is
  fidelity (the plan's step 3).
- **A union's member** that maps a class's property twice refuses every query on the union's class and through a
  route to the member (the fifth audit of PR #336 found the second answering a NULL for the member's rows, on a
  build that left the property out of the member's set).

## Found on the way, on `main` too, and no part of this change

- `e0`, the clean embedded model: a filter that asks whether the embedded firm's address exists
  (`$p.firm.addr->exists(...)`, `->isNotEmpty()`) fails in lite ("resolver bug: undemanded navigation ... STRIPPED
  join slot 'addr'") where legend-engine answers. A projection and a graph through the same join answer.
- `x1`, above: the extends merge by property and set named.
- A class's root set the expansion withholds, for a shape it does not read, is answered from the class's other
  set where it has one (found while a withheld set was tried as this rule's refusal: `x1` and `x6` answered the
  parent's join).
