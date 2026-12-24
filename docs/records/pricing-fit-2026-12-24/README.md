# Curves fitted to quotes: the guidance the series is held to (2026-12-24)

This record goes with the design `docs/designs/2026-12-23-curves-fitted-to-quotes.md`. It is proposed by dunstanm and
not ruled. It holds what a reviewer can check each pull request of the series against, and what was measured to choose
it. Nothing here changes code.

| Page | What it holds |
|---|---|
| `TENETS.md` | Fourteen pricing tenets, each with the question a reviewer asks. They restate the signed pricing pages and `AGENTS.md` for pricing work, and add the ones the fit needs |
| `JOIN_KEYS.md` | A name string, integers or several columns as a join key: measured on DuckDB, Postgres and SQLite, and the guidance drawn from it. The script is `scripts/join_keys.py` |
| `WISH_LIST.md` | One list of the core and library changes that would let pricing run on more databases, each with what is done meanwhile |

## The series

Each pull request is small, stands on the one below, and lands on `main`. The whole was built first as one prototype
(#479), so the path is known to work end to end before any part is asked to land.

| Step | What | Tier | Its proof |
|---|---|---|---|
| 0 | The design and this record | 2 (a design) | none: no code |
| 1 | A `market-model` project: version 1's interpolation and weights moved into it unchanged | 1 | no answer moves; the size pins hold |
| 2 | `MD_QUOTE`, `MD_CURVE_NODE` and a quote's terms stated once (`PR_QUOTE_TERMS`), its contract worked at the market's day; the solver in `market-model`; `pricing::fit`; QuantLib's fitted curves frozen beside the code | 1 | each quoted swap reprices to zero; fitted points and quote risk match QuantLib; every refusal has a case; runs by recursion on DuckDB and by a statement a round on Postgres and SQLite |
| 3 | The Swaps desk's Fit sheet, reading step 2. Built as a prototype with step 2's functions still in the demo: quotes, nodes and quote terms in, no trade read | 1 | the desk's tests |
| 4 | A basis swap as a quote, and the fit's time beside the record's bootstrap | 1 | as step 2 |
| core | `recurse` with a bound, planned as a statement a round where the user rules it may be (the design's PR 0) | 2 | the owner's |

Steps 1 to 4 do not wait for the core step on DuckDB.
