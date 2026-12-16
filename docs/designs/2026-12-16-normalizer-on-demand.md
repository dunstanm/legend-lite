# The normalizer: a mapping's knowledge at once, its functions on demand (2026-12-16)

Not yet signed off.

## The problem

On every request that brings a model, phase E writes a Pure function for every class mapping, association mapping
and aggregate view of every mapping, resolves the names in each (E.6), and phase F indexes them all. In the benchmark
model that is 1,348 functions from 55 mappings (893 class, 455 association). The two type routes measured read none
of them, and the compile route type-checks every one.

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

- **Phase E costs 67-76 ms a request on the JVM and 263-275 ms in wasm.** Writing the mapping functions is most of
  it. A scratch build that skips writing them (the two type routes' answers unchanged) takes E to 19 ms (JVM) and 57
  ms (wasm). It takes the model's build after the JSON read from 105-111 ms to 56 ms (JVM) and from 414 ms to 192 ms
  (wasm). In wasm, lambdaReturnType then runs 1.32 times faster (794 to 603 ms) and lambdaRelationType 1.44 times
  faster (823 to 584 ms), in 11 of 12 interleaved pairs each. On the JVM their fastest runs fall from 187-200 ms to
  131-132 ms.
- **The compile route's body checks are about 800 ms of a compile in wasm** (typed in lite's edition, in a scratch
  module). The 893 class functions take 600 ms of that, the 1,211 derived properties 100, the association functions
  64, constraints 19, views 17 and the user's 44 functions 2. On the JVM, a class function of plain columns costs
  0.04 ms to type, one navigating joins 0.17 ms, and one with `~filter` or `~groupBy` 0.48 ms. The store's code
  (1,114 joins, 225 filters) is written again and typed again at each use. A scratch build that skips typing the class
  and association functions compiles 1.84 times faster in wasm (1,615 to 907 ms) and 1.4 times faster on the JVM (350
  to 250 ms).

What those checks find, probed against legend-engine 4.145.0 through the engine runner:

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
  error. This design applies S1 to a mapping's functions, which needs your word.
- The normalizer clean sheet of 2026-09-13 (`docs/NORMALIZER_CLEAN_SHEET_HOMEWORK_2026_09_13.md`): one validated
  record per mapping before translation, and translation with "no policy, no fact-finding inside".
- Your words for this program: no second normalizer, no fallback; caching only after parser, normalizer and typer.

## The approach

**Step 1: a mapping's knowledge at once, its functions on demand.**

1. **E keeps, on every request**, the store substitutions, the pre-pass, the lifted views and the other lifted bodies
   (derived properties, constraints, defaults, conditions, service queries). It also runs the **reference check**,
   before anything is written: every name a mapping uses resolves to an element of the right kind. Today's eager
   checks cover class, property, set id, include and store. Added: table or view, join, filter, enumeration mapping
   and association, which today are raised from inside the writing; and column, which today only the compile route
   finds.
2. **A mapping's functions are written when the mapping is first used**, by today's code, unchanged in what it writes.
   The index realizes a mapping on the first `findMapping`, on the first lookup of a function name the mapping
   lifts, or on any listing of every mapping or function. It then resolves their names (E.6) and indexes them. A
   query realizes only the mappings it reads, and a mapping is realized once per model. A model's use is already
   single-threaded (HeldModels' lock, the typer's plain caches).
3. **The whole-model check** (the compile route, `buildModule`) realizes every mapping in element order before it types
   any body, so a realization error is still the model's error there. Layers built once per process (boot, library)
   are realized when built.
4. **E.6 runs only on code the normalizer writes.** The other lifted bodies are parsed text, resolved with the model.

**Step 2: the compile route types code once, where it was written.** It types the functions, class bodies and service
queries as today. Inside mappings it types the M2M transforms and filters and the relational expressions. Each join and
filter of a store is lifted and typed once, as views already are. The mapping functions are typed when a query uses
them. Step 2's details and its own questions come back to you when step 1 has landed.

**What we need from the typer:**
- **Errors that name what the user wrote**: the mapping, set, property or join. Today an error names the written
  function and prints Java records: `in function 'p::M$class$p::Person': property 'name' of 'p::Person': expected
  String, got Integer (value: AppliedFunction[function=meta::legend::lite::trustOne, ...`.
- **A lower cost per node.** After step 2, the compile route's bodies are the user's own: derived properties, joins
  and filters.

## What moves

| | Today | After step 1 |
|---|---|---|
| Pre-pass; references to class, property, set id, include, store | E and F, every request | the same |
| References to table or view, join, filter, enumeration mapping, association | E, inside the writing | E, before any writing |
| References to columns | the compile route only | E, every route, as legend-engine checks them |
| The 1,348 mapping functions written, resolved (E.6), indexed (F) | every request | when their mapping is first used; the compile route realizes all |
| Errors only the writing finds (a shape lite cannot write, an ambiguous column, a route) | every route | on use, and on the compile route |

So three kinds of answer can move, on broken models only:
- a mapping error only the writing finds is no longer an error on a route that does not use the mapping;
- an unknown column becomes an error on every route;
- where a model has several errors, which one the compile route reports first can change.

Each test that moves comes to you, with its register row.

## What it will not do

- Hold compiled models (caching), rewrite the JSON reader (PR #322), or rebuild the typer.
- Keep a second normalizer or a fallback: one writing path, today's, with only its timing changed.
- Realize one set at a time: a mapping at a time, until a profile says a query's realization matters.

## The proof

- **Answers:** every lane on the draft PR (core, the corpus on DuckDB and H2, PCT, compatibility), and the five routes'
  answers byte for byte, `main` against the branch, on the JVM and in wasm.
- **A guard:** `lambdaReturnType` realizes no mapping, and a query realizes only the mappings it reads (the index
  counts realizations; a core test asserts the counts).
- **Timings:** the five routes on the JVM (one process each, alternating, with `-Xlog:gc`) and in wasm (paired in one
  Node process), recorded with their scripts in `docs/records/`.

## Tier and landing

Core, so the audit's tier is xhigh. Step 1 is one PR, with the register row S1 amendment you rule on. Step 2 is a
second PR, after its questions come back to you.
