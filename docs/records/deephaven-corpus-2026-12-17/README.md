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
- **Against `main`'s corpus:** the 379 services that failed still fail and no other existing service does, so every
  one of the 1,546 re-derived answers is met by `main`'s product; 113 new services pass; two new ones fail.
- **The two:** `TF_TradeScalars` and `TF_PrintScalars`, each a query's `substring(<a column>, 0, n)`. The reference
  evaluator answers Pure's (`'AGE'`); inside a store query of legend-engine's edition the product answers the
  database's SUBSTRING (`'AG'`: `main`'s L3, 2026-12-02). `main`'s own `VP_Substring`, `VF_Substring`,
  `VP_SubstringFrom` and `VF_SubstringFrom` fail the same way today: the two join that bucket, and are fixed with it.
- `StressServiceSuitesTest.MIN_PASS` (5,614) is not moved by this package.
