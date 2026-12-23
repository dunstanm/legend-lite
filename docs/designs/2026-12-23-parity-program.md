# The parity program: one list of features, a row for every test, and the differences decide the work (2026-12-23)

**Signed off:** Not yet signed off.

**In one line:** take legend-engine's own lists of features as the list, give every test from every source one row
(the features it reaches, legend-engine's answer, lite's verdict and its cause), fail a pull request on the rows, and
let the rows grouped by cause be the work list. The numbers are in `docs/records/parity-program-2026-12-23/README.md`.

## The problem

Nothing answers "which legend-engine features does lite's `engine` edition match, and what is next" from one place.

- **Seven feature lists that do not join:** EMIT's 109, `ENGINE_SURFACE.tsv`'s 263, `executed.py`'s 138, `stacking.py`'s
  41, `ENGINE_FUNCTIONS.tsv`'s 262, the dynafunctions' 232, and the parked grid's 50.
- **The stress corpus gates a count.** 6,202 tests: 5,813 right, 57 wrong, 284 refused, 36 not judged, 12 skipped. The
  floor is 5,614, about 200 below what passes, and no committed file names a failing test or why it fails. Its coverage
  gates (138 of 138 features, 46% of pairs, 15% of triples) count what legend-engine passes and never read lite's
  verdict.
- **Legend-engine built two harnesses for this exact question, and lite runs neither.** EMIT: 114 whole models, each
  tagged by its authors with the features it exercises, 75 with test suites. MFT: 26 mapping features crossed with 22
  query forms, 416 expected results. Lite runs PCT (1,249) and 2,613 of upstream's 5,643 older Pure tests, all of them
  relational.
- **Lite cannot run the tests a legend-engine project carries.** Its runner runs service suites asserting `EqualToJson`.
  Mapping suites and function suites, which most of EMIT's 75 are, have no runner; the 60 mapping suites the stress
  corpus already generates never run.
- **A refusal does not say which feature it refuses:** about 634 `NotImplementedException` sites, words only. So 284
  refusals cannot be grouped, and nobody can say which fix turns the most tests.

## The rulings it rests on

The upstream-fidelity tenet (a difference is a register row the user ruled; here a `wrong` row must name one). Check
what is asked (lite's gaps fail no compile and are refused at the first query that reaches them; part 3 gives that
refusal a name). The reference-checkout tenet (upstream's sources feed the tests, never the judge). The stress plan's
rule 1 (its answers come from its own calculator, checked on legend-engine). The one-edition clean sheet's split
between upstream's programs and upstream's tests (a direction, not a ruling), which orders part 4. Guard pins move
with a dated note. It changes no ruling. It replaces the parked `2026-12-22-parity-grid.md` (`claude/parity-plan`,
never signed off), keeping its grid as one source and its five lanes.

## The approach

1. **The catalog.** One generated file, a row a feature: its id, its family, where upstream defines it, its scope.
   Joined from upstream's lists at the pin, not written by us: EMIT's taxonomy, MFT's features and query forms, the
   grammar surface, the function and dynafunction registries, the test forms (suite kinds, assertion kinds, data
   kinds). We add only what upstream lists nowhere: how many mappings a class has, what a mapping extends, where it is
   written (the grid's finding: 11 wrong answers of 50). Why new: each list today covers one layer under its own ids.
2. **A row for every test.** Per source, one committed line a test: the features it reaches, legend-engine's answer,
   and lite's verdict on DuckDB and on H2, one of *same*, *refused*, *wrong*, *extra*, with its cause. Written by the
   run, never by hand. No count is committed anywhere: counts are computed from the rows (a committed count is what made
   `ratchets.tsv` conflict in 79 commits in a week). It replaces `MIN_PASS` and the name-only rosters, source by source.
3. **A refusal names its feature.** `NotImplementedException` takes a catalog id, the sites the corpora reach first,
   under a count of sites without one that only shrinks. The refused rows then group themselves, in every source.
4. **The sources,** in the order they are worth adding:

   | Source | What it proves | Size | Today | What it needs |
   |---|---|---|---|---|
   | Stress corpus | depth, typed values, parameters; the calculator's answers | 6,202 | a count | rows and causes |
   | EMIT models | each feature works end to end as upstream means it | 114 models | not run | the runner below |
   | The test runner | a project's own tests run: mapping and function suites, every assertion kind | about 130 suites waiting | service suites, `EqualToJson` | a product feature, with its own design |
   | The grid | every pair, then triple, of how a class is mapped | 118, then 948 | parked | legend-engine's recorded answers |
   | MFT | mapping feature against query form, upstream's own crossing | 416 | walled | a lite adapter, as PCT has |
   | Older Pure tests | one family at a time, where no source above reaches a feature | 157, 267, 123 | relational only | semi-structured first (already in the tree, never discovered), then model-to-model, graph fetch |

   Programs come before upstream's Pure tests because they run on the product's own road with no harness code, and
   their features are already tagged. PCT and the compile-parity census join the catalog as they are.
5. **The loop.** A pull request compares lite with the recorded answers and fails when a *same* row is no longer the
   same, a *wrong* or *extra* row names no register row, the *refused* rows grow, or a feature in scope has no row. The
   nightly asks legend-engine again (the shards `engine-verdict.yml` has) and fails if its answer moved. A bump of the
   pin brings upstream's new models, cells and functions as rows with no verdict: upstream's additions arrive as work.
   The work list is the refused and wrong rows grouped by cause, most tests first; a lane is one cause family and one
   session. Every report leads with: features in scope N; same S, refused R, wrong W, no test T; pairs covered P of Q.

**Scope, ruled by the user once per family** (recommended):

| Scope | Families |
|---|---|
| in | the model and its grammar; relational mappings and stores, semi-structured included; relation-function mappings; model-to-model; milestoning; TDS, relation and graph-fetch queries; platform functions; services with parameters; a project's own tests; legend-engine's compile checks; cross-store associations |
| later | JSON binding (model-to-model tests feed on it), then flat data and XML; the service store; lineage; data quality |
| never | legend-engine's SQL text and plan text (lite's are its own); other databases' text tests (lite's PCT lanes cover each database); the router's internals; Java and other code generation; change tokens; GraphQL; persistence; function activators |

## What it will not do

Change the stress corpus's answers or its calculator. Run legend-engine on a pull request. Imitate SQL or plan text.
Score a percentage of 263: the tables are per family, with the missing rows named. Touch legend-pure's edition or speed.

## The proof

Step 0 measures before anything is built, in one session, no product code, and comes back to the user with the scope
table: (a) today's stress verdicts as rows with causes, ranked; (b) EMIT's 114 through lite as it is: how many parse,
compile on the `engine` edition, and pass the service suites lite can run; (c) one MFT collection through a lite
adapter, to size it; (d) the catalog joined, with the features no test reaches. The design is right if (a) turns 341
failing tests into a list a lane can take from, and (b) and (c) show upstream's suites run without harness code in the
core.

## Tier and landing

Tier 2 (guards, CI, `core/`'s exception type). One pull request a step: 1 the catalog and the stress rows, replacing
`MIN_PASS`; 2 the runner's suites and the EMIT lane; 3 refusal ids; 4 the grid and the nightly's recorded answers; 5
the MFT adapter; 6 Pure-test families. The feature lanes start after step 1 and run beside the rest.
