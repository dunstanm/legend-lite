# The normalizer: mappings checked in place, expanded on demand (2026-12-16)

**Signed off:** the user, 2026-12-16: "Yes approved"

## The problem

On every request that brings a model, phase E expands every mapping into Pure functions, one for each class mapping,
association mapping and aggregate view. It resolves the names in each (E.6), and phase F indexes them all. In the
benchmark model that is 1,348 functions from 55 mappings (893 class, 455 association). The type routes read none of
them, and the compile route type-checks every one.

Measured on `main` at `5947f98e`, without PR #322's reader, in a 4-core cloud container. The model is the PMCD speed
record's: every project but timeseries, 3.2 MB of text, 9.6 MB of PMCD. The method, the scripts and every number are in
`docs/records/normalizer-on-demand-2026-12-16/`.

| Route | JVM, warm median | wasm, warm median |
|---|---|---|
| compile (PMCD) | 331-356 ms | 1,694 ms |
| compile text | 360-381 ms | 1,691 ms |
| jsonToGrammar | 117-126 ms | 568 ms (no compile; untouched here) |
| lambdaReturnType | 213-240 ms | 831 ms |
| lambdaRelationType | 189-205 ms | 813 ms |

- **The expansion is most of phase E.** Phase E costs 67-76 ms a request on the JVM and 263-275 ms in wasm. A scratch
  build that expands no mapping takes it to 19 ms on the JVM and 57 ms in wasm.
  - The type routes answer the same, and in wasm `lambdaReturnType` runs 1.32 times faster and `lambdaRelationType`
    1.44 times faster.
  - The compile route runs 2.26 times faster in wasm (1,528 to 672 ms, 8 of 8 pairs) and about 2 times faster on the
    JVM (329-347 to 160-169 ms). That is a ceiling: this model has no mapping error, and that build checks nothing in
    its mappings.
- **Most of the compile route's typing is code lite wrote, or the same user code again.** The compile route spends
  about 800 ms of a compile in wasm type-checking bodies, and the class functions are 600 ms of it. A class function is
  mostly the expansion's own scaffolding: the table read, the join steps, the object built. The user's code inside it
  (joins, filters, expressions) is copied into every class that uses it and checked again in each. The model has 1,114
  joins and 225 filters. On the JVM, a class function of plain columns costs 0.04 ms to type, one navigating joins 0.17
  ms, and one with `~filter` or `~groupBy` 0.48 ms.
- **What the checks find** (probed against legend-engine 4.145.0 through the engine runner):

| A mapping with | lite's compile route | lite's lambdaReturnType | legend-engine |
|---|---|---|---|
| an unknown join | refused (in E) | refused | refused |
| an unknown column | refused (typing the class function) | **answers** | refused: "Can't find column" |
| an expression of another type than its property | refused (typing the class function) | answers | **accepts** |
| a column of another type than its property | accepts | answers | accepts |

## The rulings it rests on

- `docs/TENETS.md`: eager Knowledge, demand-driven Work. "Normalizing a mapping's semantics" is Work; reference and
  structural safety is Knowledge, checked eagerly and totally.
- Register row S1 (D10, the user, 2026-09-29): a query that touches only valid code runs; compile-all fails on any
  error. This design adds: a shape lite cannot expand is a gap in lite, not an error in the model. It is refused when a
  query needs it, and no compile fails on it, as legend-engine compiles such a model.
- The normalizer clean sheet of 2026-09-13 (`docs/NORMALIZER_CLEAN_SHEET_HOMEWORK_2026_09_13.md`): one validated
  record per mapping before translation, and translation with "no policy, no fact-finding inside".
- legend-engine's own split: its compiler builds and checks the mapping's metamodel, and its planner lowers from that
  metamodel at plan time.
- The user's words for this program: no second normalizer, no fallback; caching only after the parser, normalizer and
  typer.

## The approach

**One record per mapping, read by two consumers.**

1. **The record, on every request.** Each mapping is resolved once:
   - every name is bound to its element: class, property, set, table or view, column, join, filter, enumeration
     mapping, association;
   - `extends` is flattened, includes and store substitutions are applied, and the structure is checked.

   Most of this exists already: the pre-pass and its validation. What joins it are the reference checks the expansion
   raises today, and the column check, which today only the compile route makes.
2. **The check: the user's code, in place, once.** The compile route types:
   - the functions, class bodies, service queries and views, as today;
   - in mappings, each M2M transform and filter against its source class, and each relational expression against its
     table's row, its type against the property's;
   - in stores, each join against its two tables and each filter against its table.

   It uses the same typer and the same translation of store expressions the expansion uses. It writes no mapping
   function.
3. **The expansion: lowering only.** The normalizer runs when a query reads a mapping, and only for the mappings it
   reads. It writes what it writes today, reads only the record, and raises no model error. A shape it cannot expand is
   refused as "lite cannot run this yet" when the query is planned.

**Derived properties, constraints, defaults, conditions and service queries already have this shape.** Each is
lifted as one function that holds the user's own body, with no scaffolding. It is typed once on the compile route, and
elsewhere only when a query uses it. They keep that. Step 1 drops only E.6's second name resolution on them: their names
were resolved with the model, and on the benchmark model it changes none of the 1,211 derived properties or 348
constraints. What their checks cost on the compile route (in wasm, 100 ms for the derived properties and 19 ms for the
constraints) is the typer's cost, the next step's.

**Kept from drifting by:**
- **One record.** The check and the expansion read the same record; neither looks anything up on its own.
- **A guard.** The expansion constructs no model error. If the expansion meets something wrong with the model, the
  record is missing a check: a bug, fixed in the record, never handled in the expansion.
- **A comparison over the corpus, on every push.** Every mapping the check accepts is expanded and typed. It must pass,
  or be refused by name as not supported yet.

**Two steps:**
1. The record, with every reference check, on every route; the expansion on demand. The compile route still expands
   and types every mapping until step 2, so its checks hold in between.
2. The check in place. The compile route then stops expanding.

**What we need from the typer:**
- **Errors that name what the user wrote**: the mapping, set, property or join. Today an error names the written
  function and prints Java records: `in function 'p::M$class$p::Person': property 'name' of 'p::Person': expected
  String, got Integer (value: AppliedFunction[function=meta::legend::lite::trustOne, ...`.
- **A lower cost per node.** The compile route's remaining bodies are then the user's own: derived properties, joins,
  filters, transforms.

## What moves

| | Today | After |
|---|---|---|
| A mapping's record and its reference checks | E and F, partly inside the expansion | E, every route, before anything is expanded |
| Column references | the compile route only | every route, as legend-engine |
| The 1,348 mapping functions written, resolved (E.6), indexed (F) | every request | a query's mappings, when it is planned |
| Typing the user's code in mappings and stores | once per class function that copies it | once, where written (step 2) |
| A shape lite cannot expand yet | a model error on every route | a refusal when a query needs it |
| E.6 on derived properties, constraints, defaults, conditions, service queries | every request (it changes none) | dropped |

Answers move on broken models only:
- a shape lite cannot expand yet no longer fails any compile;
- an unknown column is refused on every route;
- where a model has several errors, which one a route reports first can change.

Each test that moves comes to you, with its register row.

## What it will not do

- Hold compiled models (caching), rewrite the JSON reader (PR #322), or rebuild the typer.
- Keep a second normalizer or a fallback: one expansion, today's, run later.
- Decide whether to keep lite's stricter type checks of mapping code where legend-engine accepts (an Integer expression
  mapped to a String property). Step 2 keeps today's, and the question comes back to you.
- Expand one set at a time: a mapping at a time, until a profile says a query's expansion matters.

## The proof

- **Answers:**
  - every lane on the draft PR: core, the corpus on DuckDB and H2, PCT, compatibility;
  - the five routes' answers byte for byte, `main` against the branch, on the JVM and in wasm;
  - the corpus comparison above.
- **Guards:**
  - the expansion constructs no model error;
  - `lambdaReturnType` expands no mapping;
  - a query expands only the mappings it reads.
- **Timings:** the five routes on the JVM (one process each, alternating, with `-Xlog:gc`) and in wasm (paired in one
  Node process), recorded with their scripts in `docs/records/normalizer-on-demand-2026-12-16/`.

## Tier and landing

Core, so the audit's tier is xhigh. Each step is a PR of its own, with its audit. Step 1 carries the register row S1
amendment.

## Amended

**2026-12-17, the user: "Okay"** (PR #323, after its second audit, on the author's recommendations):
- **Binding once is step 2's first part.** Step 1's record checks every name with the expansion's own lookup, and the
  expansion looks each name up again (a miss is an internal error, never a silent one). Step 2 binds each name once, for
  the check in place and the expansion to read.
- **Step 1's answers that move,** beyond the gaps: a join a database declares with one table and no `{target}`, none, or
  more than two is refused in phase F, used or not, in legend-engine's words (the user: "yeah that is a user error so
  should be compile error right?"); a relational set with no main table to name or infer, where neither legend-engine
  nor legend-pure finds one, is refused by the record in legend-pure's words, as both refuse it; a join landing that
  only lite's view resolution leaves empty is a gap.
- **An error placed at the join it names,** not at its database, is the typer's error frames' work (PR #325).

**2026-12-17, the user: "Yes to everything except the relation one"** (after the research phase, measured:
[STEP2.md](../records/normalizer-on-demand-2026-12-16/STEP2.md)). It replaces "binding once is step 2's first part":
PR #331, which built binding's first half, refused a broken include by leaving it out, a refusal became an absence,
and was closed unmerged. Step 2, in order:
1. **The record refuses three more names** legend-engine refuses when it compiles a mapping, which only typing the
   class functions found: a `~mainTable`'s database, and its table or view (PR #332). The plan the user approved
   listed a fourth, an M2M set's `~src` class. It is a type in the set's code: the typer resolves it once the model is
   built (`$src`'s type, platform types such as `Any` and `Pair` included), and the record runs before, so it could
   only copy that lookup (the first audit of PR #332, M1). It is refused where that code is typed, by the check in
   place. (The user, 2026-12-17, asked "OK for the mapping check to refuse three names, with an unknown source class
   caught by 2b's check?": "Stop asking me questions about ordering - we need to do all of it anyway, just do the work -
   all of it".)
2. **The check in place.** The compile route stops expanding mappings and typing their class functions, and writes
   none; it types the user's code where it is written: an M2M set's code against its `~src` type, a store filter's
   condition (it must be Boolean, as legend-engine refuses one that is not), and the relational shapes below. The
   prototype the research measured typed the M2M sets' class functions (expanding them) as a stand-in; the check in
   place answers its M2M probes as it did.
3. **Fidelity:** the differences the one-name probes and PR #332's audits found against legend-engine (STEP2.md lists
   them), each settled with upstream's answer read, any answer that moves brought to the user.
4. **Binding once,** with a refused set's refusal landing on the property that uses it, at use: thrown when the set's
   class function is written, it refuses every query on the class. (A type refusal at use lands on its property in
   step 2: the ruling below.)

**The stricter relational type checks** ("What it will not do"), the user, 2026-12-17: "Agree with six as recommended".
Of the six shapes the probes found, which legend-engine compiles and then answers a query on with a wrong-typed value
or a failure: the five lite knows are wrong (an Integer, Boolean or mixed-type formula for a String property, a
class-typed property mapped to a column, a primitive property mapped to a join) stay compile errors, checked in place;
a function lite does not know is refused at use, as not supported, since it may be one lite lacks; a refusal at use
lands on its property, so a query not using it answers (register: relational-mapping-type-at-compile).
