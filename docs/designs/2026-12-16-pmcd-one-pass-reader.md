# A model's protocol JSON read in one pass, from its text to the protocol records (2026-12-16)

**Signed off:** the user, 2026-12-16: "Yes let's do it, let's not go too crazy on docs and audits of the docs, let's
write a simple doc so we don't lose our goal and then spend most of our time building", to the reader described to
them: the model's JSON read once, straight into the protocol records, with no tree of JSON nodes, no separate walk
for the protocol upgrade, and no second reader left behind. On errors: "We don't need the exact error order if that
makes it simplier and faster - if it's kinda free then we should have great error messages".

## The problem
Reading a Studio model's JSON (a PMCD) is slow, in the browser's module and on the JVM. On the JVM, for a 9.5 MB
model of 1,570 elements (`lambdaReturnType` takes about 210 ms, `compile` about 350 ms), reading the JSON takes
about 96 ms:

| step | median | allocated |
|---|---|---|
| `Json.parse`: a tree of 130 thousand maps | 46.5 ms | 42.5 MB |
| `ProtocolUpgrade`: a walk of the whole tree for three older shapes | 17.9 ms | 3 MB |
| `ModelReader`: the records, by map lookups | about 25 ms | 15.1 MB |
| the records to the compiler's model | 6.6 ms | 6.0 MB |

In Chromium, `Json.parse` and `ModelReader.read` are 25% of `lambdaReturnType`'s 515 ms, and the collector, which
collects mostly these trees, is another 23%. The tree is built only to be read once.

## The approach
1. **One pass over the text, into a flat index** (`com.legend.json.JsonTape`). Each value is a number with four
   slots: its kind and where its subtree ends, its place in the text, its key and its string. There is no object
   for each value and no map for each object. It uses `Json.parse`'s grammar, its parser, its messages and the
   places it names. Measured on the same model: 36.4 ms and 15.3 MB, against 86.8 ms and 42.5 MB for `Json.parse`
   in the same run. Converted back to a tree, it equals `Json.parse`'s.
2. **The readers build the records from the index.** `Wire` finds a field among its object's fields in the index,
   marks it taken with a bit, and at `done` refuses any field not taken, naming it, as it does now. The readers'
   rules do not change; the type of the node they read changes.
3. **The protocol upgrade's three conversions move into the readers that meet those shapes.**
   - A `var` with a `class` is read as having that type.
   - A `var` of type `Result` with no type argument is read as `Result<Any|1..*>`.
   - A `new` of `BasicColumnSpecification`, `TdsOlapRank`, `AggregateValue` or `Pair` is read as its call.

   `ProtocolUpgrade` and its walk are deleted.
4. **The edge indexes the request's text once**, and the model and the lambda are read from that index.
5. **A field kept as JSON** (persistence, connection extensions, a section kept whole) builds a `Json` tree of that
   field alone.
6. **Errors** name the line and the column of the value refused, which the index holds for every value. Within an
   object, a field no rule takes is refused in the text's order; a field a rule needs and lacks is refused when the
   rule asks for it (the exact order is not needed: the user, above).

Why an index, not a reader that streams each record from the text:
- Studio writes each object's keys alphabetically after `_type`. The readers ask for them in the record's order, and
  often decide from one field how to read another (`function` before `parameters`, `rawType` before
  `typeArguments`). A streaming reader must buffer or rescan each field read out of order.
- A switch on a key costs what finding it among the four or so fields of an object costs: a hash and a compare.
- So streaming would save only the index's arrays, about 4 ms over a scan of the bare tokens. It would also rewrite
  the readers' 2,000 field reads.

## What it will not do
- The normalizer and the checks of its synthesized functions: step 2, next.
- Holding a compiled model between requests: it needs the user's word.
- `wasm-opt`.
- The text door.
- `Json.parse` stays as it is for its other callers.

## The proof
- The readers' tests and the round trips are unchanged; `emit(read(json))` still gives the same bytes.
- On the 9.5 MB Studio model, the new reader gives the same records as main's reader, checked once before the old
  reader is deleted.
- The conversions are judged by legend-engine's own read of the same JSON, with its converters (the older-JSON
  parity test, and the read parity test's converted elements), and by hand-written expected answers. No copy of the
  old walk is kept, not even in a test (the user: "if we keep a copy we will always be tempted to use it as a
  fallback").
- Timings on the JVM and in the module, in Chromium and Node.
- A test whose expected answer moves (an error message with its new place) is listed for the user before merging.

## Tier and landing
`core/` and `json/`: an xhigh audit. One PR.

## Amended 2026-12-16: a cursor over the text, not an index

**Signed off:** the user, 2026-12-16, asking "What is the real clean sheet expert design for the reader to be as fast as
possible?", answered with the reader below, and then: "Should we use the current index code for inspiration but build
our expert one now instead of fighting index?"

**Why.** Measured on the 9.5 MB model, each read in a JVM process of its own:

| step | median |
|---|---|
| a bare scan of the text, every string value cut from it | 14.4 ms |
| the index (`JsonTape`) | 26.3 ms |
| the index and the readers on it | 51.1 ms |

The estimate above, that the index costs about 4 ms more than a scan of the bare tokens, was wrong: it costs 12 ms. The
readers on it cost 25 ms more, finding each field among its object's, marking it, and making a node, a list and a
closure for what they read.

**The approach** (it replaces points 1, 2, 4 and 5 above; points 3 and 6 stand):
1. **One cursor reads the text front to back** (`com.legend.json.JsonCursor`), with `Json.parse`'s grammar, messages
   and places. There is no index and no tree.
2. **Each rule reads its object's fields in the order written**, with a switch on the key, into the record's parts,
   and builds the record when the object ends. A key the parser has read before comes back as the same string, so no
   key is copied. A field no rule reads is refused where it is written. A field a rule needs and lacks is refused at
   its object's end.
3. **`_type` is read first.** Studio and legend-engine write it first; when it is not first, the cursor looks ahead
   for it and comes back.
4. **A field whose reading depends on another field** (a `func`'s parameters on its function) is read in the order
   written when the field it depends on comes first. Otherwise its place is kept, and it is read when its object
   ends.
5. **A field kept as JSON is read as a tree of that field alone.** The edge reads a request's top level the same way:
   its model is read as the cursor meets it; each other field's place is kept, and the field is read from there when a
   route asks for it (a lambda by the lambda's reader).
6. **Errors** name the line and the column where the cursor stopped, computed only when one is raised.

**Proof**, besides the tests above:
- The 9.5 MB model reads to the same records as the index's reader gave.
- `JsonTape`, `Wire` and `Node` are deleted with the index.
- Timings are taken as before.

**Guards.** The readers' switches on the wire's field keys are not counted as bare-name arms
(`PlatformNamesGuardrailTest.JSON_READERS`), as the parser's switches on its keywords are not; the pin moves down, 188
to 185.
