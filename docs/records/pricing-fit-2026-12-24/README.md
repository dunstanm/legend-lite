# Curves fitted to quotes: the guidance the series is held to (2026-12-24)

This record goes with the design `docs/designs/2026-12-23-curves-fitted-to-quotes.md`. It is proposed by dunstanm and
not ruled. It holds what a reviewer can check each pull request of the series against, and what was measured to choose
it. Nothing here changes code.

| Page | What it holds |
|---|---|
| `TENETS.md` | Two-part pricing tenets, each with a reviewer's question: `L1`–`L11` quantitative library architecture cited to public literature (including `L7` runtime risk models, `L8` smoothness & numerical stability, and the `MD~`/`MP~`/`MV~...@` naming triad), and `E1`–`E7` legend-lite / SQL execution tenets (mapping earlier `P1`–`P14`) |
| `JOIN_KEYS.md` | A name string, integers or several columns as a join key: measured on DuckDB, Postgres and SQLite, and the guidance drawn from it. The script is `scripts/join_keys.py` |
| `WISH_LIST.md` | One list of the core and library changes that would let pricing run on more databases, each with what is done meanwhile. Two standalone core PRs are now open from it: **#688** (`Lowerer.writtenRows`) and **#692** (`FunctionType` protocol wire shape) |
| `MARKET_MODEL_SPLIT.md` | Trade-offs of splitting `projects/market-model` now (#559) vs. staying on the 8 ruled folders inside `projects/pricing` to start (design Question 6) |

## The series

Each pull request is small, stands on the one below, and lands on `main`. The whole was built first as one prototype
(#479), so the path is known to work end to end before any part is asked to land.

| Step | What | Tier | Its proof |
|---|---|---|---|
| 0 | The design and this record | 2 (a design) | none: no code |
| 1 | A `market-model` project: version 1's interpolation and weights moved into it unchanged (#559; keeping it inside `pricing` on the 8 ruled folders to start is offered as an alternative in `MARKET_MODEL_SPLIT.md`, design Question 6) | 1 | no answer moves; the size pins hold |
| 2 | `MD_QUOTE`, `MD_CURVE_NODE` (market-data); a quote's terms stated once (`PR_QUOTE_RATE_PAYOUT`), its contract worked at the market's day, and `pricing::fit` (pricing); the solver and its working tables (market-model). **Built**, with each point placed by its node's recipe and QuantLib's fit of the same quotes frozen beside the code (`pricing/quantlib-fit.py`); tenor basis swaps, EURUSD forward points (`PR_QUOTE_FX_SWAP`) and cross-currency basis swaps (a curve for euros under dollar collateral) among the quotes, twenty-one points solved together | 1 | `PricingFitTest`: each quoted contract at its quote, each zero rate and the Jacobian against QuantLib's, the Jacobian against a refit, and the refusals by name, on DuckDB and Postgres |
| 3 | The Swaps desk's Fit sheet, reading step 2: quotes, nodes and quote terms in, no trade read. **Built** | 1 | the desk's tests |
| 4 | A basis swap as a quote, and the fit's time beside the record's bootstrap | 1 | as step 2 |
| core | `recurse` with a bound, planned as a statement a round where the user rules it may be (the design's PR 0) | 2 | the owner's |

Steps 1 to 4 do not wait for the core step on DuckDB, nor on Postgres: step 2's test is the fit a round a statement,
in Pure, on both.

Where each was run (2026-12-24): steps 1 to 3 on a Linux desk (DuckDB, Postgres; the desk in the tab's DuckDB); the
prototype of step 3 on the author's fork with every platform asked for (`run-platforms`: Linux, Linux arm, macOS,
Windows). The cloud databases were not run: a fork's pull request cannot ask for them.
