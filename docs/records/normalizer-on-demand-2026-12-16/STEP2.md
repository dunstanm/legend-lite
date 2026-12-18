# The normalizer on demand: step 2's plan (2026-12-17)

**Approved:** the user, 2026-12-17: "Yes to everything except the relation one", after the research below. The design:
[docs/designs/2026-12-16-normalizer-on-demand.md](../../designs/2026-12-16-normalizer-on-demand.md), amended that day.

## The order

1. **The record refuses three more names** legend-engine refuses when it compiles a mapping, which only typing the
   generated class functions found, on the compile route alone: a `~mainTable`'s database, and its table or view
   (PR #332). The plan the user approved listed a fourth, an M2M set's `~src` class. It is a type in the set's code:
   the typer resolves it once the model is built (`$src`'s type, platform types such as `Any` and `Pair` included),
   and the record runs before, so it could only copy that lookup, which is how the first audit of PR #332 found `Any`
   and `Pair` refused (M1). It is refused where the set's code is typed, by the check in place. (The user,
   2026-12-17, asked "OK for the mapping check to refuse three names, with an unknown source class caught by 2b's
   check?": "Stop asking me questions about ordering - we need to do all of it anyway, just do the work - all of
   it".)
2. **The compile route checks what legend-pure checks** (the user, 2026-12-18: "Let's measure with m2m first please
   in engine and lite before we start but yes let's do it"; the design's amendment of that day). It replaces "the check
   in place (2b)", which had to find every error typing every set's function finds while typing less: PR #334's two
   builds lost errors or kept only 1.2 times of the speed, failed two audits, and was closed unmerged. Measured before
   it was decided ([FOLLOW_PURE.md](FOLLOW_PURE.md)): 32 broken mappings through legend-pure's, legend-engine's and
   lite's compilers, the ladder of what each kind of check costs, the compile route with no relational set typed (2.3
   to 2.5 times faster on the JVM, in Node and in Chromium), and an M2M model in lite and legend-engine. The record
   gains the structure legend-pure checks; the compile route types the user's Pure (M2M and relation-function sets)
   and no function written in the relational language; a relational set is typed when a query first reads it, a
   refusal landing on its property; an M2M passthrough compiles (register: m2m-passthrough-refused-at-build).
3. **Fidelity:** the differences the one-name probes and PR #332's audits found against legend-engine (an enumeration
   mapping of an undeclared enumeration, which legend-engine refuses and lite lets through; a union naming a member set
   no mapping has, which legend-engine refuses with "Can't find class mapping 'p1' in mapping 'w::M'" and lite drops; an
   `Inline` set id no set has, which legend-engine compiles and lite refuses), and two PR #332's audits found (a bare
   `~mainTable` name found only in a schema other than the default: lite looks in every schema, legend-engine only in
   the default one; a column mapped to a property whose type is a user-declared primitive, such as `ExtendedString`,
   which lite refuses and legend-engine compiles: lite converts a column to a platform primitive property's type, and is
   to convert it to the platform primitive a declared one is based on), each settled with upstream's answer read, any
   answer that moves brought to the user. And the twelve structure rules of legend-pure's the three-compiler probes
   found lite looser on, on `main` as after step 2 ([FOLLOW_PURE.md](FOLLOW_PURE.md), section 6): a join chain landing
   on a table other than its target set's, in a class mapping and in an association's; an association's join not
   touching its source set's table; an association mapping naming a set or a property that is not there, mapping a
   property to a column, or mapping one its class mapping maps too; an enumeration mapping's mixed source types; two
   enumeration mappings with one id; a target set of another class than the property's; two sets and no root; a main
   table written on a set that extends another. Two more the second audit of PR #336 found (FOLLOW_PURE.md, section
   8): the join rule on a property routed to a named set, and an embedded mapping's written id in the count of a
   property's mappings. And a Binding's own rules, which legend-engine checks at compile and lite does not
   (FOLLOW_PURE.md, section 7): a Binding on a primitive property, and a class its Binding does not include.
4. **Binding once:** each name resolved once, for the check and the expansion to read, with a refused set's refusal
   landing on the property that uses it, at use. A join written as a property of its class mapping is the case step 2
   leaves: an unknown function in its condition refuses every query on the class, where legend-engine answers one
   that does not navigate it (register relational-mapping-type-at-compile; posted to the user 2026-12-18). A first
   build left the refused join off the row (`3e356afb`, reverted): a union read that as a member with no such join
   and answered with the value missing. The refusal has to stay on the pipeline, for every reader to raise; the
   union's own readers with it, where a member's refusal today refuses every query on the class.

Then the next costs R1 measured: the PMCD reader, phase F's integrity checks, the record itself.

PR #331, which built binding's first half before 2b, refused a broken include by leaving it out: a refusal became an
absence, which changes what lookups and queries resolve to, and its two audits failed on it. Closed unmerged.

## The research (main at `1fa8e0fb`, every parser speed PR in; measured, the scratch harnesses never committed)

- **R1, where the time goes** (the benchmark model: 55 mappings, 892 relational sets). The JVM compile route, median
  396 ms: typing 39% (the class functions 91.8 ms a run, the association functions 9.6 ms), expanding mappings 19%, the
  PMCD reader 20%, the record 6% (its view 1.5%), integrity 5%. `lambdaReturnType`, 112 ms: the reader 44%, the record
  13%. In wasm, compile: typing 47.7%, expanding 12.4%, GC 13.4%. So 2b's payoff is about half the compile route, and
  binding once has no speed role. The ceiling (the compile route expanding and typing no mapping, answers byte for byte
  the same): Node compile JSON 994 to 408 ms, compile text 1,088 to 448 ms; Chromium 158 892 to 370 ms and 873 to
  382 ms.
- **R2, what the compile route's typing catches.** Prototype variants of the compile route on lite's suites (core,
  server, compiler, integration, exec, normalizer, edge, compatibility): nothing lost but the test pinning today's
  mechanism. On 47 probe models against legend-engine 4.145.0: M2M answers as today with M2M sets still typed; lost
  and refused by legend-engine, a non-Boolean store filter and the unknown main table; lost and compiled by
  legend-engine, the six relational shapes below. 25 one-name probes against legend-engine: the record missed the four
  names of step 1 above; the three differences of step 3; every other name, both refuse.
- **R3, binding once, prototyped** (a set by id with its record's verdict): 11 call sites, flagged by the compiler;
  valid models unchanged. A refusal thrown when a set's class function is written refuses every query on the class, so
  it must land on the property that uses the set, at use.
- **R4, tolerant builds in practice:** legend-engine's core_relational world (771 mappings) builds in 4.5 s with no
  crash; 72 mappings carry refusals, all lite's own gaps; the walled include PR #331 handled never occurs.
- **R5:** no test in lite's suites expects a relational type error at compile. In legend-engine's corpus, typing the
  class functions finds 15 failing bodies (typed in the pure edition, as the census types): 8 lite's own synthesis,
  `transpose` (a function lite lacks), 2 in a union lite writes, 1 Integer column (`ID INT`) mapped to a property of
  type `ExtendedString`, a user-declared primitive based on String (`simpleRelationalMapping`'s
  `Interaction_ExtendedPrimitives.id`): lite's edition refuses it too ("expected String, got Integer"), since lite
  converts a column to a platform primitive's type and not yet to a declared one's (step 3 above); 3 M2M. None is one of
  the six.

## The relational question

Six shapes of a relational property mapping that cannot fit its property's type: an Integer, Boolean or mixed-type
formula for a String property (`name: plus(PERSON.AGE, 1)`), an unknown function, a class-typed property mapped to a
column, a primitive property mapped to a join. Run through both (2026-12-17, two rows of data):

- **legend-engine** compiles all six. A query that does not use the property answers. A query that does gets a
  wrong-typed value (`"name": 2` for a String, or `true`), or fails: at run time (a graph fetch: "Error reading in
  property 'name' of type String from SQL column of type 'INTEGER'"), in the database (a filter), or while it is
  planned, in words that do not name the mapping ("meta::pure::router::store::routing::Void not supported!").
- **lite** refuses all six on the compile route, naming the property, and at query time refuses every query on the
  class, including one that does not use the property.

**Ruled** (the user, 2026-12-17: "Agree with six as recommended"): the compile route refuses the five lite knows are
wrong; an unknown function is refused at use, as not supported, since it may be a function lite lacks (`transpose`);
either way the refusal at use lands on the property. Register: relational-mapping-type-at-compile; the probes and both
systems' answers: [probes/relational-type/](probes/relational-type/RESULTS.md).
