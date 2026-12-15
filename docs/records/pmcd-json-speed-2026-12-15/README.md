# Reading a model's JSON (a PMCD) in the browser's module (2026-12-15)

**Question** (the user, 2026-12-15): "People are complaining that reading the json PMCD in wasm is super slow (not the
pure grammar text but the json form used in studio in compatibility mode) Can we profile and see if there are smart
expert fixes for this?", and then: "You are allow to fix anything anywhere that will help including the compiler".

**Answer.** On a model of 1,570 elements, its PMCD 9.5 million characters, the engine module (`//wasm:engine_planner`)
now compiles the PMCD 1.6 times faster (2,144 to 1,328 ms, the warm medians), answers `lambdaReturnType` on it 1.7
times faster (1,168 to 674 ms) and writes it as text (`jsonToGrammar`) 2.1 times faster (836 to 402 ms). The same
model given as text compiles 1.2 times faster (1,424 to 1,227 ms), from the compiler's share of the fixes. What the
PMCD costs over the text fell from about 720 ms a compile to about 100 ms. Every answer is the same, byte for byte, on
fifteen questions, among them the PMCD broken five ways.

Where the time went, before: the JSON parser built every string a character at a time through TeaVM's string builder,
whose one-character append went through its general insert; every object was built twice (a map of the default size,
then a copy); the protocol upgrade rebuilt the whole tree, though nothing in it was old; and the reader built a hash
set, and the text of its place, for every object. In the compile, the qualified names the mapping normalizer asked
about were each looked for in every imported package, about a million probes a compile, and a lambda's arity check
threw and caught an exception for each candidate overload. Garbage collection was 23% of the time.

What remains is the compile itself: in the module, reading the JSON is now about 260 ms of a PMCD's compile, compiling
the elements about 420 ms and type-checking every body about 580 ms; garbage collection is still 17% of the time. The
lever past that is not compiling again: Studio sends the whole PMCD with each request, and the module reads and
compiles it for each one, where a model given as text can be held compiled (`HeldModels`). Holding a PMCD so is a new
mechanism, so it is proposed below and not built.

## Method

- **The model:** every project's Pure text in `projects/` but the timeseries project's (the engine door's
  `grammarToJson` refuses its type parameters), one file after another ([scripts/make-model.sh](scripts/make-model.sh)):
  3,158,582 bytes, SHA-1 `6bcb0b9a93658cac240c848c3e23b8ff5451b42d` at `main` `e8998ac9`, 1,570 elements. The PMCD
  is the module's own `grammar/grammarToJson/model` of that text, without source information
  (`returnSourceInformation=false`): 9,554,024 characters.
- **The module:** `//wasm:engine_planner` (TeaVM 0.15.0, WebAssembly with garbage collection), built at `main`
  `e8998ac9` ("before"; `baseline` in the results) and with this change ("after"; `final2`), run in Node 22.23.5 with
  `--experimental-wasm-exnref`.
- **The routes** ([scripts/routes-bench.mjs](scripts/routes-bench.mjs)): each route five times a round, three rounds,
  the two builds alternating. Warm is the median of runs 2 to 5 of every round (12 runs); the fastest is of all 15.
  The model answers one compile error, before and after (a derived property calls `orElse`, which lite's catalog
  lacks); the compile route type-checks every body either way, and words the first error.
- **The phases** ([scripts/Bench.java](scripts/Bench.java), [scripts/phases-bench.mjs](scripts/phases-bench.mjs)):
  `Json.parse`, `ProtocolUpgrade.upgrade`, `ModelReader.read` (the upgrade included), the two together, and the two
  compiles, timed inside a module of their own, built from the same sources by scratch targets never committed
  (below): five runs a round after a warm-up, three rounds alternating (`bench0` before, `bench5` after), the median
  of the 15. On the JVM ([scripts/BenchJvm.java](scripts/BenchJvm.java)): fifteen runs after a warm-up, on the build's
  own JDK (Zulu 25.0.4).
- **The answers** ([scripts/answers.mjs](scripts/answers.mjs)): fifteen questions to both builds, each answer compared
  whole: the routes above, `grammarToJson` with and without source information, and the PMCD broken five ways (a field
  no reader rule takes, in the first object that can hold it and in the last; a string field holding a number; a
  boolean field holding a string; the document cut in half; a class no element defines, asked of two routes), with an
  escaped string and a repeated key that change nothing.
- **The parser's own differential** ([scripts/DiffJson.java](scripts/DiffJson.java), on the JVM): the parser at
  `e8998ac9` against this change's, on the repository's 118 JSON files and on the PMCD, each with forty truncations,
  forty one-character edits and forty insertions, then 300,000 random small documents and targeted cases (escapes,
  numbers at a long's edges, repeated keys, the depth limit): the same text, or the same refusal with the same
  message, in all 614,712 cases.
- **The profiles:** builds with TeaVM's names kept (`tools/teavm/TeaVmCompile.java`'s `setObfuscated(false)`, never
  committed), four compiles of the PMCD under Node's `--cpu-prof`, read by [scripts/prof.mjs](scripts/prof.mjs) (self
  and inclusive time by function), [scripts/callers.mjs](scripts/callers.mjs),
  [scripts/subtree.mjs](scripts/subtree.mjs) and [scripts/chain.mjs](scripts/chain.mjs).
- **Where:** a 4-core, 15 GB shared cloud container. Runs of one build vary by 20 to 40%; compare the medians and the
  ratios. An earlier run of the routes, three rounds on a build that differed in two small ways (without the builder's
  object appends, with a relation-type change since dropped), read 2,358 to 1,368 ms for the PMCD's compile, 1,446 to
  664 for `lambdaReturnType`, 922 to 442 for `jsonToGrammar` and 1,636 to 1,284 for the text: the before build was
  slower in that run, the after build about the same.

The scratch targets, added to `wasm/BUILD.bazel` with the two Java files copied to `wasm/scratch_pmcdbench/`:

```
load("//tools/java:defs.bzl", "legend_java_binary", "legend_java_library")

legend_java_library(
    name = "scratch_bench",
    nullaway = False,
    srcs = ["scratch_pmcdbench/Bench.java", "scratch_pmcdbench/BenchJvm.java"],
    deps = [":tab", "//core:edge", "//core:plan_side", "//json", "//tools/teavm:api"],
)

legend_java_binary(
    name = "scratch_bench_jvm",
    main_class = "pmcdbench.BenchJvm",
    jvm_flags = ["-Xmx6g"],
    runtime_deps = [":scratch_bench"],
)

teavm_wasm(
    name = "scratch_bench_wasm",
    main_class = "pmcdbench.Bench",
    deps = [":scratch_bench", "@maven_teavm//:org_teavm_teavm_classlib", "@maven_teavm//:org_teavm_teavm_jso"],
)
```

## Results: the routes

| Route (`pure/v1`) | before, warm | after, warm | faster | before, fastest | after, fastest |
|---|---|---|---|---|---|
| `compilation/compile`, the PMCD | 2,144 ms | 1,328 ms | 1.6 times | 1,719 ms | 1,189 ms |
| `compilation/compile`, the same model as text | 1,424 ms | 1,227 ms | 1.2 times | 1,184 ms | 1,140 ms |
| `compilation/lambdaReturnType`, the PMCD | 1,168 ms | 674 ms | 1.7 times | 1,023 ms | 595 ms |
| `grammar/jsonToGrammar/model`, the PMCD | 836 ms | 402 ms | 2.1 times | 694 ms | 350 ms |

## Results: the phases

| Phase | before, module | after, module | faster | after, JVM |
|---|---|---|---|---|
| `Json.parse` | 305 ms | 164 ms | 1.9 times | 33 ms |
| `ProtocolUpgrade.upgrade` | 168 ms | 25 ms | 6.7 times | 15 ms |
| `ModelReader.read`, the upgrade included | 364 ms | 113 ms | 3.2 times | 36 ms |
| parse and read | 700 ms | 259 ms | 2.7 times | 69 ms |
| `Compiler.compileModel` | 608 ms | 416 ms | 1.5 times | 102 ms |
| `Compiler.compileFailures` | 1,310 ms | 998 ms | 1.3 times | 231 ms |

`compileModel` is steps A to F, the elements; `compileFailures` is the whole check in legend-engine's edition, every
body type-checked, as the compile route runs it. On the JVM before the change, an earlier run the same day, through
the scratch target's own launcher, read parse 49 ms, upgrade 52, read 97, parse and read 160, `compileModel` 134 and
`compileFailures` 322.

## The fixes

Each is exact: it changes how a value is reached, never what it is, and every refusal keeps its words. The profile
figures are the inclusive milliseconds in four profiled compiles of the PMCD, before and after
([results/profile-before.txt](results/profile-before.txt), [results/profile-after.txt](results/profile-after.txt):
11,092 ms in all before, 7,117 after).

1. **The JSON parser** (`json/.../Json.java`). A string with no escape is one `substring` of the text (it was built a
   character at a time). A string of up to 64 characters is looked up in a table of the document's strings, so a key
   or a name repeated through the document is one `String`, its hash computed once (this PMCD's 436 thousand keys
   spell 108 names, its 241 thousand string values 17 thousand), and one `Str` node; `true` and `false` are one node
   each, as `null` was. Each object and array is built at its close at its exact size (an object's map was built at
   the default size, then copied whole by `Obj`'s constructor; an array's list was copied by `List.copyOf`). A whole
   number of up to 18 digits is summed as it is read. `Json.parse`: 680 to 305 ms.
2. **The protocol upgrade** (`core/.../protocol/ProtocolUpgrade.java`) returns its input where nothing in it changes,
   and rebuilds only the objects on the way to a change (it copied every object). `ProtocolUpgrade.upgrade`: 564 to
   124 ms.
3. **The reader's cursor** (`core/.../protocol/Wire.java`) keeps the keys an object's reader took in an array with a
   slot for each of the object's fields (it built a hash set for each object; an object of more than 16 fields still
   has a set), and writes a nested object's place (its parent's, a dot and its key) only for a refusal that names it
   (it was written for every object). `ModelReader.read`, the upgrade included: 1,333 to 520 ms.
4. **Qualified names** (`core/.../compiler/NameUniverse.java`). A qualified name in a package of the index is found
   in the index; it was probed against every imported package, which the mapping normalizer's call-tier checks did
   about a million times a compile (`meta::legend::lite::trustOne` alone 774 thousand times). `NameResolver`'s
   `callTierMatches`: 560 to 43 ms. Held by a new test that answers random spellings as the naive probe does.
5. **A lambda's arity** (`core/.../compiler/spec/Overloads.java`). Whether a lambda fits a parameter is asked of the
   parameter's function type when it has one; it was asked by catching the exception its absence raised, and an
   exception in the module captures a JavaScript stack trace. `Overloads.lambdaAritiesFit`: 156 to 8 ms (every
   exception's stack trace, 143 to 45).
6. **TeaVM's string builder** (`third_party/teavm_classlib/.../TAbstractStringBuilder.java`). `append(String)` copies
   the string's characters at once, `append(char)` stores its character, and `append(TObject)` and `append(boolean)`
   append their text so; each went through the general `insert`, a character at a time. The builder's inserts: 282 to
   about 14 ms. Held against the JDK's `StringBuilder` on the JVM (`//third_party/teavm_classlib:tests`).

Garbage collection fell from 2,515 ms (23% of the profiled time) to 1,236 ms (17%).

One more was tried and dropped: a relation type's duplicate-name check without a hash set for a few columns. It moved
the cost into the pairwise comparisons (150 to 136 ms in four compiles), not worth a change to the core.

## What remains

- **The compile:** type-checking every body (`SpecCompiler.checkBody`, 2,399 ms of the 7,117 profiled) and compiling
  the elements (`Compiler.compileModel`, 1,914). Neither has one hot spot left: the profile is flat across the typer,
  the mapping normalizer and the hash maps they fill.
- **Garbage collection:** 17% of the profiled time, most of it the compiler's own allocation.
- **TeaVM's class library:** its `String.equals` compares a character at a time through `charAt` (about 6% of the
  profile, most of it a hash map's matching keys), and its `LinkedHashMap.getOrDefault` divides for each lookup (about
  3%, the readers' lookups by key). A corrected `TString` would be TeaVM's whole class, re-ported at each bump, for a
  few percent.

## A proposal: hold a PMCD compiled, as a text is held

Studio sends the whole PMCD with each `pure/v1` request, and the engine module reads and compiles it for each one
(`ModelInput.Data.with`: "records hold no text to name a held model by: compiled for this use"). A model given as text
is compiled once while a host holds it (`HeldModels.withText`, keyed by the text's hash). Holding a PMCD the same way,
keyed by its JSON's hash, would answer a second request on an unchanged model without reading or compiling it again: a
`lambdaReturnType` would cost the lambda's typing, not 674 ms. It is a new mechanism (who holds a PMCD and when, and
what a held one costs in memory), so it needs a design signed off by the user before it is built.

## The files

- [results/routes.txt](results/routes.txt): the route timings, three rounds alternating.
- [results/phases-wasm.txt](results/phases-wasm.txt), [results/phases-jvm.txt](results/phases-jvm.txt): the phases.
- [results/answers.txt](results/answers.txt): the fifteen answers, before and after, compared.
- [results/parser-differential.txt](results/parser-differential.txt): the parsers compared.
- [results/profile-before.txt](results/profile-before.txt), [results/profile-after.txt](results/profile-after.txt): the
  profiles' self and inclusive time by function (`prof.mjs`, the top 60 of each).
- [scripts/](scripts/): the model, the timings, the answers and the profile readers, each with its command line.
