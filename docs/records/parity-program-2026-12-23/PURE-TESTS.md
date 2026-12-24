# legend-engine's other Pure tests on lite, as rows (from 2026-12-24)

The design: `docs/designs/2026-12-23-parity-program.md`, step 6. The relational corpus (`spec/`) runs legend-engine's
relational tests. These are three families it does not run. They are a floor lite must pass, never the measure.

    bazel run //scripts/corpus:pure_tests                      # the counts and the work list
    bazel run //scripts/corpus:pure_tests -- --cause <words>   # one cause's tests
    bazel run //scripts/corpus:update_pure_tests               # run them and write the rows again

- **The rows** are `scripts/corpus/parity/pure-rows.tsv`: one line a test, with lite's verdict on DuckDB and its cause.
  `//scripts/corpus:parity_test` holds a pull request to them. A test lite does not pass is a row, never a red test.
- **The run** (`PureFamilies`, about 15 seconds) uses the corpus's door, database and judge.
- **What legend-engine does** is upstream's word: its own build runs these tests and they pass, the semi-structured ones
  on DuckDB with none skipped. This lane does not run legend-engine. Tests upstream marks `ToFix` or `ExcludeAlloy` have
  no row.

## The families

- **Semi-structured:** the 156 `<<paramTest.Test>>` functions of `relational/tests/semistructured`. Each hands literals
  to one helper, which compiles a model file by reflection, runs one of its functions over CSV data and compares the CSV
  with its rows sorted. Lite has no reflection, so `SemiStructuredTests` reads the literals and writes the same question
  as a relational test. One spelling is adjusted in the expected text: a whole second is `01:00:00.0` in legend-engine's
  plan CSV and `01:00:00` in a relational test's.
- **Model-to-model:** `core/store/m2m/tests`. Two of the tests' words are written as the relational tests write them:
  the list of legend-engine's extensions, which lite reads nowhere, and `assert(jsonEquivalent(a->parseJSON(),
  b->parseJSON()))`, which is `assertJsonStringsEqual(a, b)`. As written, lite knows neither, and every test would show
  that alone.
- **Graph fetch:** `core/pure/graphFetch/tests`.

## Not in the counts, though their rows are there

- **Tests of legend-engine's own functions** over a graph fetch tree and its router (`calculateSourceTree`,
  `propertyTreeToGraphFetchTree`, `routeFunction`): they run no query, and the program leaves the router's internals out.
  They are all but two of the graph fetch family.
- **XML** (`modelToModel::test::xmlStore`), a later family.

## What to know before taking a cause

- **A cause is what stops a test first.** Another may wait behind it.
- **Two files did not parse** until 2026-12-24, `simpleObject.pure` and `testOnSourceRoot.pure`, and 54 tests waited on
  them. In legend-pure a class mapping ends at the first line with no comma after it, and nothing reads the rest; the
  grammar lite reads upstream's Pure files with now does the same. The product's grammars still refuse both spellings,
  as legend-engine's does.
- **One more relational `paramTest.Test`**, the write test `testNonRelationalToRelational`, has no row yet.
- **No `wrong` row names a register row yet,** and nothing fails a pull request for it, though the design's part 6 asks
  for both. It is so for the stress rows too (`STEP-1.md`).
- **The design's table counts these families otherwise:** 267 and 123, by package and with the marked tests. The rows are
  by folder. Some of the graph fetch package's tests are in the relational tree, where the corpus runs them already.
