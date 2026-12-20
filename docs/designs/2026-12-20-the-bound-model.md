# The bound model: every reference in a model bound once, as an id (2026-12-20)

**Signed off:** Not yet signed off.

## The problem

From the JSON to the typer, every reference in a model stays a name: a class's superclasses, a property's type, an
association's ends, a mapping's classes, tables, properties and columns, a function's signature. Each phase answers its
questions by looking names up and walking lists, again for every question, and builds its own copies and lookups to do
it. A class has four shapes a request (the JSON record, the door's, name resolution's copy, phase F's `TypedClass`);
"property p of class C" has two implementations (`KnowledgeLayer.propertyType` for the normalizer,
`PureModelContext.findProperty` for phase F), which search in different orders; `SymbolTable` gives a name an id, and
every caller still looks up by the name.

The cost is spread thin: lookups by name are 20.5% of the JVM's compile and 12.1% of Chromium's, and no site is over
about 2% (`docs/records/compiler-perf-2026-12-19/`). So a fix a site at a time saves under a point, and adds a table
keyed by a name beside records that cannot answer: a cache in all but name (the user, 2026-12-20: "it does sort of feel
like yet another cache if it's not how we store classes?").

Measured the clean way (the same record, "The bound model, measured"): binding every reference of the benchmark
model's declarations and mappings once costs 8.4 ms and 1.8 MB on the JVM and 12.5 ms in Chromium, every answer
today's. Today's span from the door's output through phase F costs 50.9 ms and 45.5 MB, and 128.5 ms in Chromium. That
span does more than bind, so the gain is less than those ratios: three to four times on the JVM by estimate, more in
Chromium.

## The rulings it rests on

- The tenets (`docs/TENETS.md`): binding the declarations is Knowledge, eager and once a model; typing bodies,
  expanding mappings and planning stay Work, on demand.
- The parked compiler rebuild plan (`docs/EXECUTION_PLAN_2026_09_26.md`, approved 2026-09-29): D2 (ruled 2026-09-28:
  every reference bound) and its item W2.3a, "the resolved model"; and `docs/pipeline-invariants.md` 1.3 and 1.4 (no
  string lookup of model elements after the type-check boundary; a reference is a handle). This design is W2.3a re-cut
  for speed: declarations and mappings first, bodies last, and no converter between old and new.
- The user's rules for this program: no second pipeline, no fallback, no cache, nothing held between requests.
- **It changes** AGENTS.md invariant 5 and `core/README.md` invariant 11, which have elements refer to each other by
  name so that a reference never forces another element to load. The new invariant 5, landing with the first slice
  (and `docs/decisions/the-invariants.md` amended to match): "**A reference is a handle.** An element refers to another
  by its id, never by the element itself, so a reference never forces another element or project to load; a name is
  looked up once, where it is bound, and spelled again only for a person (an error, the output)." Invariant 11 is
  struck: the new 5 is its intent.

## The approach

- **One bound model a model.** `KnowledgeLayer`, meant as the one place the normalizer and phase F ask (its own
  words), becomes it. When elements enter the index, one pass gives each a dense id, in the order they enter, so a model
  gets the same ids every time (G10); the one table keyed by a name, FQN to id, is `SymbolTable`'s. A second pass binds
  every name in their declarations once. A name it cannot bind is recorded as unbound; binding raises nothing.
- **Each element carries its answers,** built with it and read-only after:
  - a class: its superclasses; its members by name, each with its type, multiplicity and declaring class (its own
    properties, then its association ends, then each superclass's members in declared order: `propertyType`'s order
    today, `Any` skipped); and its derived properties by name, inherited the same way;
  - an association: its ends; an enumeration: its values;
  - a database: its includes, its tables and views by name, each table's columns by name, its joins and filters;
  - a mapping: its includes and sets, each set with its class and main table, each property mapping with its member
    and the columns it reads;
  - a function: its signature's types; a package: its elements and each function name's overloads.
- **Not a cache:** no table keyed by a name sits beside an element, and nothing is filled when asked. A question is
  answered by the element it is about.
- **Layers and batches.** The boot layer is bound once a process, as part of the boot layer the process already builds
  once (`Compiler.BOOT`); a library when it is built, once a process as today; a model over them. Today the normalizer
  cannot see the boot layer's elements (they enter the index at the E-to-F gate): the first slice checks every corpus
  model for one that reaches them, and brings any it finds to the user. A later batch (the gate's products, the IDE's
  documents) binds its own elements, and again any element whose unbound name it declares.
- **Errors do not move.** The checks that raise today (the normalizer's mapping checks, phase F's integrity check)
  raise the same errors, in the same phase, reading the bound facts.
- **Kept as they are:** the readers, the door, the typer's algorithm, G½, the store resolver, the lowering, SQL and
  exec. Problems that are truly local (work done for nothing, a class-library bug, a quadratic loop) stay local fixes.

## The slices

One PR each, measured against `main` on both hosts, every answer the same. Each moves one kind of question to the bound
model and deletes, in the same PR, the code that answered it before; the program can stop after any slice and keep
what it has.

1. **Classes:** members and the hierarchy (`propertyType`, `propertyDef`, `derivedInline`, the subtype and ancestor
   walks, `findProperty`). Its first check: today's two lookup orders give the same answer on every corpus model; where
   they differ, the difference goes to the user before the slice lands.
2. **Stores:** tables, views, columns and joins (`KnowledgeLayer.table`, `column`, `columnKind`, `canonicalTable`,
   `MappingReferences`' lookups).
3. **Mappings:** the normalizer's pre-pass (`MappingReferences`, `MappingValidation`, `ResolvedMapping`) reads bound
   sets, and the records it rebuilds only to look things up go. The largest share of the gain: the normalizer is half
   of today's span.
4. **Phase F:** typed classes and the integrity check read the bound model; `TypedClass`'s superclass names, the
   package walks (`isPackage`, `splitFqn`) and the spelled signatures go.
5. **Functions:** overloads come from the bound packages, and a function's identity is its id, not its spelled
   signature. Whether its implementation row is decided at binding or, as #398 does, when a call asks, is measured in
   the slice.
6. **Bodies** (measured before it starts): name resolution stops rewriting bodies, and the typer binds a body's names
   as it types it.

## What it will not do

- No change to what a program means, answers or refuses, and no error moved.
- Nothing held between requests beyond what is held today (the boot layer, a library).
- The door is not folded into binding (a later step, if measured), and bodies do not get W2.3a's full resolved tree
  (`ResolvedExpr`).

## The proof

- Each slice: `gates green` (the corpus and the unit tests unchanged); the spike's checks (every member and column
  answer as before the slice) over the benchmark and every corpus model; Studio's five routes measured on both hosts
  against `main`.
- The target after the six slices, estimated from the spike: the door's output through phase F from 51 to about 15 ms
  on the JVM and from 128 to about 35 ms in Chromium; compiling the benchmark about 30% faster in Chromium, and the
  lambda routes more (that span is 46% of lambdaReturnType there).

## Tier and landing

- `core/`: each slice audited at its tier; six PRs, one at a time.
- The slices go through the fidelity session's files (the normalizer, `KnowledgeLayer`, `ModelIntegrity`). Its open
  PRs on them (#386, #388) land first; each slice is announced to it before it starts; its mapping fixes after slice 3
  build on bound sets.
