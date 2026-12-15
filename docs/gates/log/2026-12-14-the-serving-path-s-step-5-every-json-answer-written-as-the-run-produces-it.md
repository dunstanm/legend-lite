# 2026-12-14 — The serving path's step 5: every JSON answer of a query written as the run produces it

**The one-seam goal (the old measure, as `OneSeamLedgerTest` pins it): hooks 22 -> target 4; call sites 93 -> target
4; both unchanged. The equality ledger (`OneEqualityLedgerTest`): 13,857 lines, unchanged.** `OneSeamScoreboardTest`
is unchanged too: the ruled seams 164, raw 318, method level 315; the calls into `LegendHttpServer$Routes` 3 and into
`ResultSink` 42.

**Two behaviour changes, both for JSON, each by a ruling it applies (under "Known" below):** a JSON answer that fails
after its first 64 KiB is cut short with no terminal chunk, where it was answered as its refusal (decision 4); and a
JSON answer from a kept (in-memory) database holds that database while its client reads, as an Arrow answer has since
P0. No test's expected answer moved.

The serving path's design (`docs/designs/2026-12-11-serving-path.md`, signed off by the owner 2026-12-12; its plan
`docs/records/serving-path-2026-12-11/PLAN.md`), step 5, built by the contributor on step 0 as the owner landed it
(#266), from main db3e5b69c7. **PROPOSED, awaiting the owner's ruling.** It reworks #259 (#171's step 1, built on
#171's order of work and today's server, closed as superseded), with the findings of an independent audit and a review
that read the work as the owner would. A first cut of this pull request carried its own step 0 too (an offer of both
steps in one); the owner's step 0 landed first, so that commit is gone and step 5 stands on the owner's contract
(`Exchange`, `Transport`) alone.

## What changed

- **lite's `query/run` in JSON** is written by `result.TypedRowsWriter` as the run makes it: the frame when the columns
  are announced, each batch's rows as the batch arrives, the closing brackets at the end, through the server's streamed
  response (the 64 KiB held, then the stream, step 0's `Exchange#stream`). The Decimal spelling moved from the route
  into the writer. The route's tree of every cell, `LiteV1Planning.Answered`, is gone; its receiver is
  `LiteV1Planning.TypedRows`, beside `ShapedArrow`. A run that returns without telling its end is refused by name, as
  the tree refused it ("the run ended without telling its answer's rows").
- **legend-engine's `execute` in JSON** is written to the response by its writer (`edge.PureV1Writer` through
  `EngineAnswers`), no longer into a string answered once the run ended.
- **A whole answer** (HTTP/1.0, the in-process hosts, the browser's edge, the tests) is the same writer into
  `LiteV1Api.Buffered`, which keeps a text body as its text (`Response.openText`). The server's streamed response
  flushes the text writer it hands out before the body ends.
- **What still holds a value whole, by its nature or out of scope:** on legend-engine's door, a print at the end of a
  query (one text, by the print rule) and a folded constant; the test-data routes' one text (`TestDataRoutes`) and a
  host's answer from rows it hands in (`HostAnswers`). No door serves CSV today, and `CsvWriter` already streams:
  whether a door gains a CSV route is D11, put to the owner below (the plan recommends not now; not ruled).
- **Lite's API spec** (`docs/records/lite-api-v1-2026-11-17.md`, section 4) gains one sentence: over HTTP/1.1 a run
  that fails after its answer's first 64 KiB is cut short, in either format; an HTTP/1.0 client's answer is whole.

## The proof

- **The streamed answer is the whole answer:** `StreamedResponseTest` (the real `query/run` function, its run scripted:
  small with its length, large chunked, a failure while held is the refusal and after is a cut, HTTP/1.0 held whole, an
  unended run refused in process, over HTTP/1.1 and 1.0, and cut past 64 KiB; a text body the route never flushed
  arrives whole); `StreamedJsonTest` (both doors over a DuckDB relation, over HTTP/1.1 and 1.0: lite's byte for byte,
  legend-engine's whole body byte for byte with each run's id masked); `TypedRowsWriterTest` (the writer's text is the
  old tree's for every cell kind, shape and batch size). Step 0's `ServerWireTest` pins lite's JSON answers under
  64 KiB as before: held, they still go with their length.
- **The scorecard's JSON rows** (`//core:arrow_scorecard_test`, every PR; PROPOSED, awaiting the owner's word): lite's
  `query/run` in JSON over the card's 1,000,000 rows, measured as the Arrow rows are, an allocation count's 10%
  tolerance, pinned at the values GitHub's Linux x86_64 runner read (the first cut's CI, run 48988056574):

  | Row | Linux x86_64 (CI) | macOS arm64 (three runs) | Pin | Gate |
  |---|---|---|---|---|
  | `json.alloc_bytes_per_row` | 1,549 | 1,525 each time | 1,549 | <= 1,703 |
  | `json.alloc_x100_per_answer_byte` | 2,213 | 2,179 each time | 2,213 | <= 2,434 |

  The Arrow rows read the same on both (1,397 and 2,570 against their pins 1,398 and 2,573), so the JSON rows' 1.6% is
  the platform's, and the pin follows the runner that judges. The answer built whole before the change measured about
  21% more a byte (the spike's R3). **What the row catches:** a planted eight more copies of the answer reads 2,981 on
  macOS and 3,015 on Linux, past the limit (`theJsonRowBitesAPlantedCopy`). A copy costs about 100 a hundred answer
  bytes, so one or two transient copies pass this row, as they pass Arrow's; a copy held whole is the capped heap's to
  catch.
- **The capped heap** (`//core:arrow_scorecard_heap_test`, every PR, a 256 MB Java heap; PROPOSED, no pin of its own):
  the same 10,000,000 rows through the server over a socket, both doors in JSON beside the Arrow row: lite's JSON,
  730,010,216 bytes, whole; legend-engine's JSON, 870,010,701 bytes, whole; Arrow, 553,656,128 bytes, whole, on Linux
  in CI (71.3 s, three cases) and on macOS (29.1 s). With legend-engine's `execute` planted back to building its answer
  whole, its case fails (the server out of heap, the read timing out after two minutes; run twice on macOS). It
  proves the Java heap alone: a driver's native memory is step 4's (the plan, section 7).
- **legend-engine's heap case is the edge's test** (`EngineJsonHeapTest`, `core/edge_tests.bzl`): it mounts the
  edge's module. So the one heap target now runs the edge's tests library and is tagged `edge_test`, which takes it,
  with lite's two product cases, out of the closure that proves a product test target reaches no edge
  (`//tools/deps:edge_separation_closure_test`); lite's cases still compile in the product's tests library without the
  edge. One target keeps the PR's shard maps as they are; a second target, tagged `edge_test`, keeps the wall whole and
  needs the four shard maps repacked. Put to the owner below.

## The guard files (PROPOSED, awaiting the owner's word, each with its dated note)

- `JavaEvalLedgerTest`: `result/TypedRowsWriter.java` listed.
- `CodeShapeGuardrailTest`'s mutable fields: `TypedRowsWriter.columns`; `LiteV1Api.opened` in for P0's
  `LiteV1Api.contentType` and `LiteV1Api.headers`; `LiteV1Planning.ended` and `LegendHttpServer.text`. And one that
  rides an entry already there: `TypedRows.writer` is keyed `LiteV1Planning.writer`, P0's entry for
  `ShapedArrow.writer`, so it needs no row of its own (the guard keys a field by its file).
- `ArrowScorecardTest.PINS`: the two JSON rows, with their tolerances.
- `core/BUILD.bazel`: the heap target's tag and library (above).
- `OneSeamScoreboardTest`: unchanged. It stays at 42 calls into `ResultSink` because `TypedRows` holds its writer as the
  concrete `TypedRowsWriter`, as `ShapedArrow` holds `ArrowWriter` on main (a first cut of #259 with one receiver for
  both formats read 45). The scoreboard counts `ResultSink` as a layer, so the pattern changes no ruled seam.

## Departures from the design and plan, for the owner

1. **`TypedRowsWriter`, not "the writers that exist" (`JsonRowsWriter`, the plan's step 5 brief).** `JsonRowsWriter`
   writes an array of row objects; lite's API answers `{shape, columns, rows}`, a Decimal as its text and a graph
   fetch's object as a text cell. Writing `query/run` with it would change its answer's bytes, which the design's "byte
   for byte the whole answer" forbids. Once ruled, the plan's brief is amended to match.
2. **No CSV route** (D11, the design's step 5 names CSV among the formats that stream): `CsvWriter` streams already, and
   no door serves CSV; a door's new format is the owner's call.
3. **legend-engine's door has no allocation row of its own**, only its capped-heap case: the design asks the capped
   heap for JSON, each door, and the card's allocation rows are lite's query.
4. **The heap target's tag** (above).

## Known, by the rulings it applies

- **A JSON answer that fails after its first 64 KiB is cut short** with no terminal chunk, as an Arrow answer has been
  since P0 (decision 4, accepted by the owner 2026-12-09: "An explicit end-of-answer status on lite's own API comes
  later (#171). legend-engine's door keeps the cut, to match its format."). Before, the JSON was built whole, so such a
  failure was answered as its refusal. The end-of-answer status is the design's step 7.
- **A kept (in-memory) database is held while a JSON answer's client reads,** as for Arrow since P0. The owner's word
  of 2026-12-11 on #165: the 30 s wait stays dropped, and a connection per read for in-memory databases "isn't planned
  for now". A client that stops reading is cut by `WriteStall` (20 s by default); a reader that is slow but never stops
  holds its database for as long as it reads, unbounded until step 3's deadline (the plan, section 7: "A reader that is
  slow but never stops | unbounded").

## Questions for the owner (each PROPOSED until ruled)

1. Accept step 5 as built: `TypedRowsWriter` (departure 1), no CSV route now (D11), no allocation row for
   legend-engine's door?
2. The heap target: one target tagged `edge_test` (as built), or a second target and the shard maps repacked?
3. The API spec's sentence on the cut: keep it, or leave the spec to step 7?
4. The guard rows and pins above, as listed.

## What ran

- **The first cut's head** (6b56500491, steps 0 and 5 on main df616950b0): CI green (run 48988056574, 53 passed, 7
  skipped: the audit's status on a fork's PR, the platform and heavy jobs); an independent audit at xhigh (fail: two
  must-fix, on carrying step 0 in the same PR and on D11, both answered by this cut) and the owner's-eye review, whose
  findings this cut fixes.
- **This cut** (step 5 alone on main db3e5b69c7), macOS arm64: `//tools/ci/...`, `//tools/guards/...`,
  `//tools/deps/...`, `//core:guardrails`, `//compatibility/test-runner:guardrails`, `//test-runner:guardrails`,
  `//core:census`, `//gates:perf`, `//core:core_tests_server`, `//core:core_tests_exec`, `//core:core_tests_root`,
  `//core:core_edge_tests`, `//compatibility/test-runner:tests`, `//wasm:engine_routes_test`,
  `//engine-client:lite_api_server_test`, `//wasm:planner`, `//wasm:engine_planner`: 49 passed, 2 skipped as
  incompatible with macOS (`//tools/guards:classpath_test`, `//tools/guards:markdown_inputs_test`); the scorecard's
  JSON rows 1,525 and 2,179, its Arrow rows 1,397 and 2,570; `tools/guards/shrink_only.py --worktree` passed (51 pins
  in 24 files).
- **CI on this cut:** green on ae026d2afe (run 49439020844: 53 passed, 7 skipped, the perf shards among the passed,
  so the JSON pins hold on Linux at 1,549 and 2,213) and on 21cb438b79, three lines of text after it (run 49444131787:
  53 passed, 7 skipped).
- **Not measured here:** the database lanes, the other platforms (the nightly's).
