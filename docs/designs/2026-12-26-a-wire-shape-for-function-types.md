# A function type has a protocol shape, so a library function may take a function (2026-12-26)

**Signed off:** Not yet signed off.

## The problem

Lite's grammar, typer and planner take a function-typed parameter, `f: Function<{Integer[1]->Boolean[1]}>[1]`
(`docs/OWN_CORPUS_DECISIONS.md`, section 11, declared 2026-08-12). The protocol does not: `ProtocolEmitter.genericType`
has no rule for it and throws, and `ProtocolReader` and `PureComposer` have none either. So such a function works in a
query or a test and cannot be a file under `projects/`:

- `RoundTripProofTest` (in the gate) takes every project file from text to protocol JSON and back, and fails;
- the server's routes that list a model's elements or apply a change to it (`LiteV1Planning`, `ModelChanges`) emit the
  whole model, and fail.

Where it was met: the curve fit (`docs/designs/2026-12-23-curves-fitted-to-quotes.md`, question 3). Its solver is in
`market-model` and the equations are `pricing`'s. A solver that took "what the equations are out by" from its caller
would be one function for any fit; with no protocol shape it could not be a library function, so today the pricing side
fills working tables the solver reads, and the solver knows one form of equation.

## The rulings it rests on

- Function types are a declared lite extension (`docs/OWN_CORPUS_DECISIONS.md`, section 11); legend-engine's parser
  refuses them ("The type ... is not supported yet"; asked of the referee on 2026-12-26, three shapes).
- The upstream-fidelity tenet: legend-engine's formats are matched. Here there is none to match, so the shape is
  lite's own and is the user's to rule: this design.
- The emitter's own rule: "add the emit rule, do not drop it".

## The approach

One raw type more, beside `packageableType` and `relationType`, in the three places a generic type is written, read
and printed. Its fields are the names the protocol already gives a function's own signature:

```json
{"multiplicityArguments": [],
 "rawType": {"_type": "functionType",
             "parameters": [{"genericType": {...}, "multiplicity": {"lowerBound": 1, "upperBound": 1}}],
             "returnGenericType": {...},
             "returnMultiplicity": {"lowerBound": 1, "upperBound": 1}},
 "typeArguments": [], "typeVariableValues": []}
```

It stands where the grammar puts it, as the type argument of `Function<...>`. The reader refuses one with a field
missing, a field it does not know, or type, multiplicity or value arguments of its own. The printer writes
`{Integer[1], String[*]->Float[0..1]}`, which lite's parser reads back.

## What it will not do

- Change legend-engine's grammar level: it refuses the text as before, written or printed (tested).
- Claim parity with legend-engine: there is no upstream shape. If upstream gives one, lite takes it.
- Carry source information, or a parameter's name, in the shape: the grammar has neither in a function type.
- Change the solver, the fit or any project. A solver that takes a function is a later design of its own, with the
  second caller that proves the interface; this only stops the protocol being the reason it cannot be tried.

## The proof

- `ProtocolEmitterTest.functionTypeRoundTripsThroughEmitterReaderAndComposer`, four shapes (one parameter, none,
  two, a relation to a relation). Each as records through emit, read and print. Each from text: a function taking
  the type, parsed at lite's grammar to JSON, printed and parsed again, the same JSON and the print stable; and
  legend-engine's grammar refuses the printed text. A payload with a field missing, or with type arguments, is
  refused. The test's text is the composer's own print, so it adds no written snippet of the extension's grammar to
  the own-corpus census, whose pins do not move.
- `//parser-equivalence:all` unchanged: no seed and no ratchet moves, since the referee has no answer for these texts.

## Questions for the user

1. **The field names.** `functionType`, `parameters`, `returnGenericType`, `returnMultiplicity` follow the protocol's
   function element. Another spelling is a rename in three files.
2. **The reader at legend-engine's door.** There is one reader, and legend-engine's routes read a model's JSON with
   it. So a client that sends this shape there is now read, where legend-engine's grammar refuses the same thing as
   text. Is that wanted, or should that door refuse the shape?

## Tier and landing

Tier 2 (`core/`). One PR: the three rules, the two tests, this design and a line in the extension's record.
