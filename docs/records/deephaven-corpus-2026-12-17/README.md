# The stress corpus on the Deephaven branch: what moves from `main` (2026-12-17)

The first measurement of phase 1 of `docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md` (ruling 3, and §6a item 4): can
`main`'s corpus stay as it is with the desk's sources beside it. **Not as the branch stands, and the cause is how the
corpus is generated.** The decision is the user's; nothing here moves an answer.

Measured on `claude/deephaven-3-browser` against `origin/main` at `1fa8e0fbf`, by reading the committed files of both
(no generator was run).

## How

- `python3 docs/records/deephaven-corpus-2026-12-17/compare.py origin/main HEAD` reads the seven generated service
  files both sides hold, splits each into its services, and compares a service's query and its tests' expected
  answers, comments dropped.
- `python3 docs/records/deephaven-corpus-2026-12-17/tables.py origin/main HEAD` compares the seeded rows of
  `93-testdata.pure`, a table at a time.

## What the branch changes

| | Count |
|---|---|
| Generated services on `main`, in the seven files | 5,522 |
| Identical on the branch | 3,954 |
| Same query, a different expected answer | 1,123 |
| A different query and a different expected answer | 423 |
| A different query, the same expected answer | 18 |
| Gone | 4 |
| New in those files | 93 |
| New in a file of their own (`99-trader-services.pure`) | 26 |

So **1,546 of `main`'s 5,522 expected answers differ on the branch** (28%). By family: the deep-stack services hold
1,429 of them (`DSTree` 368, `DSDeep` 283, `DSPost` 283, `DSSub` 243, `DSGroup` 152, `DSAgg` 36, `DSLocal` 34,
`DSQual` 30); the dense mappings 67 (`D`, `DMF`, `DMD`); the rest 50.

The mapping tests move too, which `compare.py` does not read (added 2026-12-19, PR #343's audit): 6 of the 60 in
`99-mapping-tests.pure`, all in `stress::MT_AllMapping`. `Q2_PnLBookDeskTrader` keeps its query and changes its
expected answer; `DSDeep_SalesCredit`, `DSDeep_TradeReport`, `DSGroup_Settlement`, `DSTree_Settlement` and
`D_TradeDense` change both. Each mirrors a service counted above. Lite's stress suites run services, not mapping
tests, so only legend-engine checks these six.

The seeded rows: of `main`'s 392 tables, 141 hold different rows on the branch, and three tables are new
(`MARKET_TRADE`, `NEWS_STORY`, `RFQ`).

- **16 by design**, the desk's own: each gains columns (a milestoned table's three, a trader screen's keys and sizes),
  and `MARKET_QUOTE` goes from 6 rows to 19.
- **125 with the same columns**, their values re-dealt: 124 hold the same number of rows, one (`TRADE_EXCEPTION`) a
  copied row more.

## Why

`scripts/corpus/seed.py`, the hand-written rows, is the same file on both sides. What differs is what the generator
makes of them, and it works over the whole model at once:

- the expansion (`scripts/corpus/expand.py`) gives a derived row its foreign key by the row's place among its parent's
  rows, so one parent row more or fewer re-deals every child;
- the spines pass (`scripts/corpus/spines.py`) re-points and copies rows so that each deep chain reaches a value, and
  it chooses over every chain the model has. The branch adds nine joins and their associations to `main`'s classes
  (an order's trader and book, a print's instrument, an option's instrument, a surface's underlying, a story's instrument and
  sector, a request's client and dealer), so the chains differ, and so do the pass's choices: `main`'s copied book
  `BK-CREDIT-SP1` is not made on the branch.

That is why the deep-stack families, which read those chains, hold nine in ten of the answers that move, and why 125
tables the desk never reads change. Every new expected answer is the reference evaluator's (`scripts/corpus/oracle.py`),
as every one on `main` is; none was written by hand.

## What this means for ruling 3

Ruling 3 reads: "The corpus keeps `main`'s generated files. The trader services and the desk's sources are added as
new files, so no existing answer moves." Three ways to land the trader corpus, for the user:

1. **Land it as the branch has it, alone and last.** Every product package of phase 1 lands first, each green against
   `main`'s corpus unchanged. Then one pull request changes only the corpus's sources, its generator and its generated
   files, no product file, and carries two proofs: the branch's generator run over `main`'s sources writes `main`'s
   files byte for byte (the generator's own changes move nothing), and the table above. 1,546 answers are re-derived
   by the reference evaluator in a pull request where the product cannot have changed.
2. **Teach the generator layers.** The existing families are generated from the model without the desk's additions,
   and the desk's services from the model with them, so the existing services' files stay as `main`'s. The seeded rows
   file still changes (the desk's tables gain columns and rows), the hand-written store and mappings are still edited,
   and services that read the desk's 16 tables still answer over more rows. A build of some days in the generator,
   not started and not measured.
3. **Give the desk a model of its own**: its tables, mappings and rows in new files, `main`'s corpus untouched. The
   desk then no longer reads the corpus's own tables, and the corpus loses the milestoned tables' coverage of its
   existing 5,522 services. A rebuild of the desk's model and of the lanes that read it.

Recommended: 1. The rule that an answer's move comes to the user exists so that a product regression cannot hide
behind a changed expectation; landing the corpus alone, after the product, with the generator shown neutral on
`main`'s sources, gives that without rebuilding the generator or the desk.

**Ruled:** the user, 2026-12-17: "5 okay", to 1. The landing plan's ruling 3 is amended to say so.

## The first proof, run: the generator on `main`'s sources (2026-12-17)

The branch's whole `scripts/corpus/` laid over a checkout of `main` at `1fa8e0fbf` (with the `ema` slice, which
touches neither the generator nor the stress files), then `bazel test //core:update_stress_corpus_tests`, which
regenerates `main`'s 22 generated stress files and the layout and compares each with the committed one.

| the branch's generator, over `main`'s sources | of 23 files, the same byte for byte |
|---|---|
| as it is | none: it stops ("tape.py: a MARKET_QUOTE row names ['ASK_SIZE', 'BID_SIZE'] unlike the ring's rows"), the market's hand-written day needing the desk's columns |
| the market's day and the trader services switched off | 21; `93-testdata.pure` and `94-fanout-services.pure` differ |
| and the deep roots' count back at 400 (the branch: 418) | **23** |

The three switches are `neutral-switches.patch` (four lines; never committed to the generator). Each is one of the
desk's own additions: its day (`tape.py`), its services (`features.py`), and the count of roots that get deep
variants, raised 400 to 418 on the branch because the desk's joins gave eighteen roots more reach (`deepstack.py`).

**What it shows:** with the desk's additions taken out, the branch's generator writes `main`'s files exactly. Every
answer that moves on the branch moves because of what the desk adds to the corpus (tables, joins, a day, services, and
the raised count), none because the generator's logic changed. **What it corrects:** way 1 above promised the proof
with no switch; the generator as the branch has it does not run on `main`'s sources, and with the count at 418 two
files differ. The corpus pull request carries this table and the patch.

## The corpus on `main`'s product, measured (2026-12-18)

The port of phase 1 (`main` at `8bc166708`, phase 1's packages, and the resolver's key widened through a join, which
the latest-version filters need) with this corpus laid over it: `bazel test //core:update_stress_corpus_tests` passes,
so the generators write every committed file here too. Then every service's suite, by
`bazel run //compatibility/test-runner:stress_tool` (DuckDB, shared sessions):

| | pass | fail | skipped |
|---|---|---|---|
| `main`'s corpus, on the port before this package | 5,696 | 379 | 12 |
| the branch's corpus, on the port | 5,809 | 381 | 12 |
| the branch's corpus, on the branch (`158fe9dde`) | 5,809 | 381 | 12 |

- **The port's pass and fail lists are the branch's, service for service, each failure with the same message.** Nothing
  the branch's product has and `main`'s lacks changes a corpus answer, the parked resolver code of #214 among it.
- **Against `main`'s corpus:** the 379 failing tests (359 services) still fail, and no other existing service does.
  Of the 119 new services, 117 pass and two fail. Four of `main`'s services are gone, and all four passed there
  (`AA_TraderCounts`, `D_CorporateActionDense`, `SP_defClearedTradeEmpty`, `SP_defDailyPnLEmpty`), so the pass count
  rises by 113. (Corrected 2026-12-19, PR #343's audit: this line said "113 new services pass".)
- **The two:** `TF_TradeScalars` and `TF_PrintScalars`, each a query's `substring(<a column>, 0, n)`. The reference
  evaluator answers Pure's (`'AGE'`); inside a store query of legend-engine's edition the product answers the
  database's SUBSTRING (`'AG'`: `main`'s L3, 2026-12-02). `main`'s own `VP_Substring`, `VF_Substring`,
  `VP_SubstringFrom` and `VF_SubstringFrom` fail the same way today: the two join that bucket, and are fixed with it.
- **Of the 1,546 re-derived answers, `main`'s product meets 1,527.** It checks none of the other 19. (Corrected
  2026-12-19, PR #343's audit: this line said it meets every one.)
  - 16 belong to services that fail before and after, on DuckDB and on H2: `DSDeep_CommodityContract`,
    `DSPost_FundingSource`, `D_BookDense`, `GG_AllocationTree`, `GG_CashSettlementTree`, `GG_ClearedTradeTree`,
    `GG_SalesCreditTree`, `GG_TradeExceptionTree`, `GG_TradeTree`, `MX_DealActivity`, `MX_DealActivityTree`,
    `TM_BookEmpty`, `TM_TradeEmpty`, `UJ_JoinAnsiNotEqual`, `UJ_JoinNotEqual` and `VC_MapSumTrades`.
  - 3 are in `94-gap-services.pure`, which lite's suites leave out (`StressExclusions`): `MX_DeskLoad`,
    `MX_DeskLoadIdle` and `MX_DeskLoadTree`.

  Only legend-engine's verdict checks these 19, with the six mapping tests above. Its partial run (below, "legend-engine's
  verdict") passed five of them: `MX_DealActivity`, `MX_DealActivityTree` and the three `MX_DeskLoad` services.
- **On H2** (CI: the nightly on `main` at `0b38cc9cc3` against this pull request's run at `de1ec7651d`): 5,607 pass and
  468 fail before, 5,721 and 469 after. All 468 still fail. The one new failure is `TF_TapeEma`: lite's `ema` has no
  H2 spelling, by design (`docs/designs/2026-12-11-ema.md`). `TF_TradeScalars` and `TF_PrintScalars` pass on H2. It is
  a question for the user (below).
- `StressServiceSuitesTest.MIN_PASS` (5,614) is not moved by this package.

## legend-engine's verdict (2026-12-19)

The corpus's one check against upstream is `//scripts/corpus:engine_stress` (`scripts/corpus/run.py`): legend-engine
at the pin (4.145.0) parses and compiles the whole corpus as one model, then runs every testable. PR #343's audit found
two things of lite's own that would stop it, so that every testable would die:

- the desk's `###Lakehouse` section, which legend-engine has no parser for;
- `TF_TapeEma`, which calls lite's own `ema` (`docs/register/ema-moving-average.md`).

**The fix.** `run.py` gives the engine a feed of its own (`engine_feed`), and lite's files stay as they are. Each
ingest becomes a `###Relational` database of its own, with one table a dataset: the tables lite's suites read, with
the same columns, keys and NOT NULLs, and a batch milestoned one's three LAKE_ columns. `include Ingest x::Y` becomes
`include x::Y`. `TF_TapeEma` is left out by name (`quarantine.LITE_ONLY`, which names its register row) and reported
NOT RUN, as a hang is. `//scripts/corpus:quarantine_test` checks the committed corpus's feed on every pull request.

**The run, by hand, on the fix round's machine (2026-12-19): not finished.** A JVM given the whole corpus ran out of
a 3 GB heap while parsing it, and at 4 GB the session's memory limit killed it: the limit is 14.3 GB, and other
sessions' Bazel servers and workers held 9.6 to 12.6 GB of it. So the run was split: each JVM was given the whole
model (the linked projects and every stress file but the generated service files), the test data and one part's
services. Even so the limit killed the engine's JVM twelve times in sixteen minutes, at 0.6 to 2.8 GB, and the run was
stopped. It reached 273 of the 6,172 testables:

| part | testables | pass | known-fail | not run | unexpected |
|---|---|---|---|---|---|
| the 26 trader services | 26 | 19 | 0 | 1 (`TF_TapeEma`, lite's own) | 6 |
| the other generated services, the first of two parts | 247 of 513 | 241 | 6 | 0 | 0 |

- **The feed works.** legend-engine parsed and compiled the model, with the desk's ingests as databases, for the
  trader services, for the first part of the others and for a part of the fan-out services.
- **The 247 match `main`'s last recorded verdict:** the six known-fails are the quarantined ones, and every other one
  passes. Nine of them are among the moved answers, and all nine pass: `Q2_PnLBookDeskTrader`, `MXR_DealActivity`,
  `MXR_DeskLoad`, `MXR_DeskLoadIdle`, and five that lite's product does not check (above): `MX_DealActivity`,
  `MX_DealActivityTree`, `MX_DeskLoad`, `MX_DeskLoadIdle` and `MX_DeskLoadTree`.
- **Six new trader services fail on legend-engine.**
  - `TF_TradeBookTotals`, `TF_TradeLastFifteenMinutes`, `TF_TradeMoving` and `TF_TapeRollingFiveMinutes` error. Each
    counts over a window, which legend-engine writes as a grouped COUNT, and DuckDB refuses the statement: F77
    (`docs/UPSTREAM_FINDINGS.md`), which quarantines `VR_WindowCount` today.
  - `TF_TradeRunning` answers wrongly. Its `lag($r, 2)` answers the row before: F80, which quarantines `VR_Lag2`.
  - `TF_InstrumentVwap` errors. Its `minBy` and `maxBy` over a `rowMapper` reach DuckDB as `min_by` with one argument
    ("No function matches the given name and argument types 'min_by(BIGINT)'"). No finding names this yet.

  The stress plan's rule 3 says a new service that fails on legend-engine is quarantined against a finding, or the
  oracle is fixed (`docs/STRESS_CORPUS_PLAN_2026_10_19.md`). That is the pull request's author's to do; the fix round
  leaves `ENGINE_QUARANTINE` as it was.
- **Not reached:** the other 5,899 testables. Among them are the 4,790 fan-out services, which hold the 93 new ones and
  most of the moved answers, and the six mapping tests. `.github/workflows/engine-verdict.yml` runs the whole verdict
  on GitHub's runners, in eight jobs; it is dispatched by hand, and has never run on this repository.
- **`main`'s last recorded verdict:** 5,948 pass, 108 known-fail, 1 not run (F15), 0 unexpected, of 6,057 (2026-11-01,
  at `2f3b002fd`, on Linux; `docs/STRESS_CORPUS_PLAN_2026_10_19.md`), at the same pin.

## Before the user (2026-12-19)

PR #343's audit raised two questions only the user can answer. Each is asked here as in the pull request.

1. **`TF_TapeEma` fails on H2.** It is one of the 26 new trader services. Lite's `ema` has no H2 spelling, by
   design, so on H2 the service fails with lite's own refusal by name; on DuckDB it passes. You approved two new
   failing services, not this third one. May it land failing on H2? Recommended: yes. The refusal is what the ema
   design asks for, and the H2 lane's floor does not move.
2. **A shipped file and the released site change.** This pull request changes `datacube/src/stress-markets.ts`, and,
   through the trading model, the released site's markets project: the desk's Lakehouse section (nine ingests, nine
   include lines), 268 to 277 associations, 16 latest-version filters, and the LAKE_ columns and quote sizes in its
   data. The ruling and the design said this pull request changes no product file. May both changes land here?
   Recommended: yes. The site's change comes from the corpus's own store, so it cannot be held back without holding
   back the corpus; and the markets test holds the DataCube file to that store, so the file cannot wait for the market
   demo without that test failing here.
