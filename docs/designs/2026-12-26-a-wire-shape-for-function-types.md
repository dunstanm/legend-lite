# A function type has a protocol shape, so a model that holds one can be written as JSON (2026-12-26)

**Signed off:** Not yet signed off.

## The problem

Lite's grammar, typer and planner take a function type, `f: Function<{Integer[1]->Boolean[1]}>[1]`
(`docs/OWN_CORPUS_DECISIONS.md`, sections 1 and 11; kept 2026-08-11, declared 2026-08-12). The protocol does not:
`ProtocolEmitter.genericType` has no rule for one and throws ("add the emit rule, do not drop it"), and
`ProtocolReader` and `PureComposer` have none either. So a model that holds one compiles and runs, and cannot be
written as JSON. Every caller of `door.Parse.documentJson` and `door.Parse.elementsJson` fails on it:

- lite's `model/elements` route (`LiteV1Planning`), which lists a model's elements for a client;
- the model-change routes (`ModelChanges`), which read the whole model as JSON before they change one element of it;
- the SDLC server's grammar (`sdlc-server/.../CoreGrammar`), which keeps a project's elements as JSON.

One function with a function-typed parameter anywhere in a project stops all three for the whole project.

Where it was met: the curve fit (`docs/designs/2026-12-23-curves-fitted-to-quotes.md`, question 3). Its solver is in
`market-model` and the equations are `pricing`'s. A solver that took "what the equations are out by" from its caller
would be one function for any fit. It could be written and tested, and its project could not then be served, so today
the pricing side fills working tables the solver reads, and the solver knows one form of equation.

What is NOT the block, so nobody is misled: `RoundTripProofTest` skips a text legend-engine's parser refuses ("engine
refuses: nothing to prove"; two files of `projects/` today), so a project file with a function type is outside that
proof before this change and after it. Tried on main, 2026-12-26: a function with a function-typed parameter added to
`projects/core-fx/model.pure`, then `//projects:tests`, `//parser-equivalence:all`, `//:generated` and
`//wasm:round_trip_test`: all 144 pass, and the proof's count for lite's projects goes from 230 matched and 2 the
engine refuses to 228 and 3 (its floor is 222). Nothing in the gate says the project can no longer be served. See
question 3.

## The rulings it rests on

- Function types are a declared lite extension (`docs/OWN_CORPUS_DECISIONS.md`, section 11). legend-engine's parser
  refuses them, "The type ... is not supported yet" (asked of the referee on 2026-12-26, three shapes).
- The upstream-fidelity tenet: legend-engine's formats are matched. Here there is none to match. Read in the pinned
  sources: legend-engine's protocol metamodel (`core/pure/protocol/vX_X_X/models/core/m3.pure`) has two raw types,
  a packageable type and `RelationType { columns }`, and no function type. legend-pure's M3 has one
  (`FunctionType`: `parameters`, `returnType`, `returnMultiplicity`, and type and multiplicity parameters).
- The precedent for a JSON shape of lite's own (the user, 2026-10-28, `docs/ONE_CONNECTION_DESK_2026_10_28.md` D1;
  `docs/OWN_CORPUS_DECISIONS.md`, section 15): written as legend's extensions write theirs and read back the same, on
  lite's surfaces; legend-engine's routes refuse it.

## The approach

One raw type more, beside `packageableType` and `relationType`, in the three places a generic type is written, read
and printed:

```json
{"multiplicityArguments": [],
 "rawType": {"_type": "functionType",
             "parameters": [{"genericType": {...}, "multiplicity": {"lowerBound": 1, "upperBound": 1}}],
             "returnGenericType": {...},
             "returnMultiplicity": {"lowerBound": 1, "upperBound": 1}},
 "typeArguments": [], "typeVariableValues": []}
```

- **The names** are the ones legend-engine's protocol already gives a function's own signature (`Function` and
  `QualifiedProperty`: `parameters`, `returnGenericType`, `returnMultiplicity`), and a parameter's two fields are the
  ones a relation type's column has (`genericType`, `multiplicity`). The tag follows `relationType`. legend-pure's
  `returnType` was not taken: the protocol says `returnGenericType` everywhere else.
- **Where it stands:** wherever the grammar puts a type. Checked from text through JSON and back: a function's
  parameter and its return type, one function type inside another, a class's property, a cast, a lambda's parameter.
- **The reader** refuses a function type with a field missing, a field it does not know (a parameter's `name`, a
  `typeParameters`), or type, multiplicity or value arguments of its own, each by name.
- **The printer** writes `{Integer[1], String[*]->Float[0..1]}`, which lite's parser reads back to the same JSON.
- **A function's name on the wire** is unchanged: the parameter is a `Function`, so `f_Function_1__Integer_1_`.

## What it will not do

- Change legend-engine's grammar: it refuses the text as before, written or printed (tested, at the parser and at
  the edge's `grammarToJson/model`).
- Claim parity with legend-engine: there is no upstream shape. If upstream gives one, lite takes it.
- Carry source information, or a parameter's name, in the shape: the grammar has neither in a function type.
- Emit a function with type or multiplicity parameters (`<T|m>`): the emitter refuses those by name today, and still
  does. So a generic higher-order function still cannot be served; one over concrete types can. Their shape is a
  design of its own.
- Mangle a bare `{Integer[1]->Boolean[1]}` written as a parameter's type with no `Function<...>` around it: the
  emitter has no name rule for it and refuses by name, as before.
- Teach the TypeScript protocol library (`pure-protocol/src/validate.ts`): it builds and checks queries of the
  Relation API and refuses any raw type but the two it knows, by name. A query that casts to a function type is
  refused there as before. Nothing sends it a model.
- Change the solver, the fit or any project. A solver that takes a function is a later design of its own, with the
  second caller that proves the interface; this only stops the protocol being the reason it cannot be tried.

## Alternatives considered

- **Leave the emitter refusing, and keep higher-order functions out of projects.** No change to the wire. It keeps a
  declared, tested language feature unusable in exactly the place library code lives, and the cost shows as working
  tables and a solver tied to one equation form.
- **Write the function type as text in a `packageableType`'s `fullPath`.** No new tag, and every reader that knows
  two tags keeps working. But it is a type hidden in a string: the reader would parse text inside JSON, and a
  client would take it for a path. Rejected.
- **Refuse on legend-engine's door.** Not an alternative to the shape: question 2.

## The proof

- `ProtocolEmitterTest.functionTypeRoundTripsThroughEmitterReaderAndComposer`: six shapes (one parameter, none, two,
  a relation to a relation, a function that takes and gives functions, a parameter of many functions). Each as
  records through emit, read and print. Each from text, as a function's parameter and as its return type: parsed at
  lite's grammar to JSON, printed and parsed again, the same JSON and the print stable; legend-engine's grammar
  refuses the printed text. Five refusals of the reader, each by its message.
- `CompileFunctionTest.evalOnFunctionTypedParameter` and `...RejectsWrongArgType` (a declared host of the
  extension): the model written as JSON by the two calls the routes make, printed from that JSON and compiled again,
  types the same and still refuses a wrong argument. The meaning survives, not only the text.
- `PureV1ApiTest.aFunctionType_litesModelRouteWritesIt_legendEnginesGrammarRefusesIt`, beside the precedent's test:
  lite's `model/elements` writes the shape; legend-engine's `grammarToJson/model` refuses the text with 400, "is not
  supported yet"; legend-engine's `jsonToGrammar/model` prints lite's JSON (question 2).
- The tests' texts are the composer's own prints or the hosts' existing snippets, so no written snippet of the
  extension's grammar is added and no pin of the own-corpus census moves.
- `//parser-equivalence:all` unchanged: no seed and no ratchet moves, since the referee has no answer for these texts.

## Questions for the user

1. **The field names.** As above. Another spelling is a rename in three files.
2. **legend-engine's door.** There is one reader and one printer. legend-engine's `grammarToJson/model` refuses the
   text, as it must. Its `jsonToGrammar/model`, given this JSON, now reads and prints it, where the precedent (a
   Kafka or Deephaven connection) is refused there because lite has no printer for those at all. Lite needs this
   printer for its own model changes. Is a print on that route acceptable, or should the edge refuse the shape by
   name? `PureV1ApiTest` pins today's answer in one line, to be flipped with the ruling.
3. **The round-trip proof.** A project file legend-engine's parser refuses is skipped by `RoundTripProofTest`, and
   its project is then not tried whole. Should the proof take lite's own projects at lite's grammar, so a file in a
   declared extension is proven too? Not in this change.

## Tier and landing

Tier 2 (`core/`). One PR: the three rules, the three tests, this design and a line in the extension's record.
