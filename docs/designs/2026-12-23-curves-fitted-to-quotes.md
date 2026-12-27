# Curves fitted to quoted swaps, and risk to the quotes, by the pricing library's own expansion (2026-12-23)

**Signed off:** Not yet signed off.

Proposed by dunstanm. This page is phase 2's calibration design, which `2026-12-21-pricing-and-risk-architecture.md`
asks for ("phase 2's design picks one from measurements"). It is built, as draft #560, so that what it says is
measured and not promised. It changes no table that page or `2026-12-22-pricing-data-model.md` signed, and adds no
project. What it decides is in one list near the end; three of those decisions touch something already ruled, and are
marked **(asks)**.

## The problem

1. **Knots are given, and nobody quotes a knot.** Version 1 reads `MD_CURVE_KNOT` as an input. A market quotes swap
   rates, basis spreads and forward points. Until something turns the one into the other, every curve lite prices from
   is made outside lite.
2. **Risk is to knots, and nobody hedges a knot.** A desk hedges with the quoted instruments. The architecture page
   puts quote risk in phase 2, through the calibration's Jacobian.
3. **A fit written apart from the pricer drifts from it.** A first prototype described each quoted swap by a short
   formula of its own. It fitted, and its curves priced no real swap at its quote: the library's swap starts at spot,
   pays with a lag and rolls its dates on a calendar. A fit is right only if the curve it finds reprices its quotes
   **by the code that prices the book**.
4. **Curves that read each other cannot be built one at a time.** A EURIBOR swap is discounted on the ESTR curve. The
   architecture page records the measurement: one pass in order misses such quotes by 7 to 45 basis points.

## The rulings it rests on

- **Tenet 1 of the six, and G6:** the database computes. Every round, the inverse and the Jacobian are SQL.
- **G4:** exec runs only the plan's statements. So a fit is a fixed number of statements its caller writes, never a
  loop exec goes round.
- **The architecture page, tier C:** "curves that read each other are solved together ... by a Newton step over all
  their unknowns at once"; quote risk "through the calibration's Jacobian"; and its proof, "a calibrated curve reprices
  its own quotes, and so do curves solved together". As amended 2026-12-22, the solve is keyed by model and layer.
- **The data-model page:** "what is stored is what is priced", and a contract is not a trade. A quoted swap is a
  contract with `PR_RATE_PAYOUT`'s columns, never a second description of a swap and never a position.
- **Invariant 4:** what the fit cannot take is refused by name; a fit that does not converge writes no knot.
- It changes no ruling, adds no difference from legend-engine and **needs no new mechanism in `core/`**. It is faster
  with #688 (a write shares its steps as a read does). A planner that chooses between `recurse` and a statement a
  round is a wish, not a need (`docs/records/pricing-fit-2026-12-24/WISH_LIST.md`, 1).

## The approach

### One form of equation

Each quoted contract is one equation, a sum of terms that must come to nothing:

    sum over terms of (C0 + C1 · quote) · exp( sum over points J of W · zero rate at J )  =  0

- **The terms are the library's own.** A fixed period is one term; a floating period is `pricing::periods::parts`,
  each part moving as D(paid) · D(from) / D(to); the weights on the knots are the curve reader's own. Nothing about a
  swap is written twice.
- **The quote is one named number of the contract** (`QUOTED`: its `FIXED_RATE`, or a leg's `SPREAD` for a basis
  swap). There the quote stands in for the number on file (`C1`); everything else is worth what it is on file (`C0`).
- **It is exact on a curve of zero rates read by `LINEAR_ZERO` or `LOG_LINEAR_DF`,** where the log of a discount
  factor is a sum over the knots. A curve of discount factors, or one read by `LINEAR_DF`, is refused by name.
- **One coefficient reads the curve** (an overnight period split at a closed day). So the equations are made again at
  the fit found and fitted again; on the desk's 96 swaps the second pass moved the check by nothing.
- **Other currencies are the same form.** A cross-currency basis swap is two legs that exchange notionals, quoted on
  a spread. FX forward points are an FX swap's equation, which reads two quotes, the points and the spot rate, and
  only as their ratio. Both are built and in the proof; what they add to the decisions is said under each.

### What it builds

1. **Quotes, as a market's snapshot:** `MD_QUOTE (MARKET_ID, QUOTE_ID, QUOTE_VALUE)`.
2. **A curve model's wiring:** `MD_CURVE_NODE`, keyed by model, curve, layer and pillar: the quote that sets the point,
   the collateral terms, the curves solved with it, and a rule for where the point sits (decided, 4).
3. **What a quote's name means:** `PR_QUOTE_RATE_PAYOUT`, keyed by `QUOTE_ID`: the market's conventions for the
   contract the quote is the rate of, a row a leg, with `PR_RATE_PAYOUT`'s columns but for dates stated from the
   market's day (`SPOT_LAG_DAYS`, `TENOR_MONTHS`), and which number the quote is (`QUOTED`). `PR_QUOTE_FX_SWAP` is
   the same for forward points.
4. **A quote's contract at a market's day is worked, never stored.** `pricing::quotes` dates it by the calendar table
   and answers the columns `pricing::terms::payouts` answers for a contract on file; the library's legs, periods and
   parts then roll it as they roll a trade's. No contract is booked a quote a day, and a holiday announced later
   moves its dates with no row rewritten. It is date work: done once for a market's day, not once a round.
5. **`pricing::fit::equations`:** each quote as terms of the form above, or one row that says why not.
6. **`market_data::solver`,** which knows nothing of trades:
   - a round moves every block not yet done by a kept inverse times what its equations are out by, mixed with the
     step before. A block is a model's curves solved together in one market;
   - **done means two things:** the largest step is within 1e-12 of a rate, and no quote's own rate is more than
     1e-10 from its quote. A small step off a stale inverse is not an answer;
   - the inverse is Gauss–Jordan, a pivot a statement; a pivot of nothing refuses the block;
   - the Jacobian is how far each knot moves as each quote does: minus the inverse times what each equation moves
     with its own quote.
7. **The fit's answer is `MD_CURVE_KNOT`'s rows,** the table version 1 already reads. Nothing in `pricing::valued`
   changes, and a curve may still be given its knots.
8. **Quote risk without repricing:** a book's DV01 to a quote is the sum over the knots of its DV01 at the knot times
   the Jacobian. The DV01s at knots are version 1's.
9. **A round is a statement, written in Pure** (`write`, `merge`, `update`, `delete` over the solver's own working
   tables, `MD_FIT_*`), so it is the same statements on every database. The number of rounds and of pivots is fixed
   before any runs. The Swaps desk also goes round by `recurse` on DuckDB, and gets the same rounds and answers.

### Refusals

One row a quote, with its reason: `UNSUPPORTED_QUOTE`, `UNSUPPORTED_CURVE`, the library's own reason for a leg it
refuses, `UNPLACED_POINT` (a node whose rule is not on the list), `OUTSIDE_BLOCK` (a quote that reads a curve of
another block). A block needs one equation a point: a point with no quote (`UNQUOTED_POINT`) or a quote wired to two
(`SHARED_QUOTE`) is named. A block with any refusal is not fitted, its knots stay as they were, and it is never fitted
round the gap.

### Measured

| | |
|---|---|
| Rounds a fit takes, from knots seeded at the quotes | 5 to 6 |
| On the desk (five curves, 96 swaps, DuckDB in the tab; `2026-12-24` desk run), a fit after the market moves | about 25 ms by `recurse`; about 2 s as 96 statements |
| Its Jacobian (blocks of 20, 20 and 56; `2026-12-24` desk run) | about 230 ms |
| The pricing run it sits beside (`2026-12-24` desk run) | about 280 ms |
| The library's test, all of it: 21 points in one block, equations, three passes, inverse, Jacobian | 54 s on the embedded Postgres 16 |
| The equations written to their table, before and with #688 | 210 s and 0.6 s on DuckDB |

## What it will not do

- **Deposits, futures and FRAs as quotes.** An FRA settled at its start is not of the form.
- **Curves of discount factors, or `LINEAR_DF`.** Refused by name.
- **Exchange rows in the inverse, refresh it within a fit, or search along a step.** The diagonal is the pivot, which
  holds for instruments quoted a maturity at a time. A block where it fails, or a market that has jumped too far to
  converge in its rounds, is refused and not answered badly.
- **Order the blocks.** Curves that read each other are one dense block; a quote that reads another block's curve is
  refused. Solving the dollar curve first and the euro block against it, with the Jacobian carried across, is next.
- **Fit a curve with more quotes than points, or fewer.**
- **FX risk and risk models.** The page gives the full Jacobian of knots to quotes. Risk to an FX rate, and a choice
  of what is held when a quote moves, are a later page; neither changes a table or function here.
- **Volatility.** A surface's fit is not of this form.
- **History on a quote's terms.** Until `PR_QUOTE_RATE_PAYOUT` has the two date pairs, a convention changed tomorrow
  changes yesterday's fit.
- **Run on H2 or SQLite.** The equations use an unnest H2's dialect does not place, and lite writes no query's rows
  on SQLite. Each test is on that lane's floor by name.
- **Change `pricing::valued`'s answers,** or raise its SQL size pins.

## Considered, and not chosen

- **A formula for each quoted instrument in the fitter:** problem 3.
- **A bootstrap, one pillar a round:** it does not solve curves that read each other, and it is this solver's
  simplest case anyway (a triangular Jacobian).
- **Rounds unrolled into one statement:** each round reads the last twice, so its size doubles a round.
- **A loop in exec:** G4.
- **Quote risk by bumping each quote and fitting again:** it agrees (the proof) and costs a fit and a run a quote.
- **Quotes and nodes in one table:** a model's wiring would be written again in every market.
- **A quote's contract booked in `PR_TERMS`:** that table states dates as they stand, so a contract would be booked a
  quote a day, and "no contract in `PR_TERMS` has a date that moves" would stop being true.

## The proof

- **Run with every pull request, on DuckDB and Postgres** (`PricingFitTest`; `//core:pricing_fit_postgres_test`):
  21 points in one block: a dollar overnight curve, a euro overnight curve, 3M and 6M EURIBOR curves that read it and,
  through basis swaps, each other, and a euro curve under dollar collateral set by forward points and cross-currency
  basis swaps. Every quoted contract's rate is within 1e-9 of its quote, at equations made again at the fit.
- **A number from outside:** `pricing/quantlib-fit.py` fits the same quotes with QuantLib's rate helpers and its own
  bootstrap, sharing no code or method with this solver. Each fitted zero rate is QuantLib's within 1e-9, and each of
  the Jacobian's 95 entries is what QuantLib finds by moving the quote and building its curves again, within 1e-7.
  Each point sits on the date QuantLib picks left to itself.
- **Each refusal by a test of its own:** a payout marked with an unknown word, curves that draw a line between
  discount factors (one row a quote, though a quote reads two such), a node with an unknown rule, a quote that reads
  another block. The block is not fitted and its knots are unmoved. On the desk, a point with no quote and a quote
  wired to two points.
- **On the Swaps desk** (`//datacube:swaps_desk_test`): the pricing run, which shares none of the fit's code, values
  each of 96 quoted swaps of a million within 2.6e-8 of nothing at its quote. Quote risk by the Jacobian is risk by a
  bump and a refit within 3 in 12,000 on five quotes across four curves. A quote moves no point before its own.
  `recurse` and a statement a round take the same rounds and agree to 4e-15.
- **SQL size:** the equations, a round, a pivot and the Jacobian are pinned on each database, and only go down.
- **Tests whose answer could move:** none. `pricing::valued` is not touched; version 1's curve reader moves to
  `market-data` unchanged and the size pins hold.
- **Not yet shown:** a deposit or bond among a quote's payouts; an FRA's refusal; a curve whose knots are discount
  factors refused by the fit; a block larger than the pivots written.

## Decided

Each is how the draft is built, and is the user's to rule. 1 to 3 touch something already ruled.

1. **(asks) A curve is read where it is kept: version 1's curve reader moves from `pricing` to `market-data`, and
   the solver sits beside it.** `market-data` has the knots, the curves' definitions and now the nodes a fit is set
   up by, and no function; a caller who wants a discount factor or a forward must take `pricing` for it, and with
   `pricing` its trades, books and risk. Moved, a curve is read by anything that reads `market-data`, and `risk-core`
   already does. The fit stays split by what each half knows: the solver, which knows equations and no instrument,
   in `market-data`; the equations of a quoted contract, which need the pricer's expansion, in `pricing`. Its
   working tables are `market-data`'s (`MD_FIT_*`).
   - **No project is added and no table moves.** `pricing::markets`' curve functions become
     `market_data::curves`, unchanged; no answer moves and the size pins hold.
   - Downsides: `market-data` gains its first functions, and mutable working tables a fit rewrites every round
     (`MD_FIT_*`) sit beside append-only/bitemporal market snapshots (`E3`) that share its store, so permissioning and
     retention policies must separate them by table rather than by project. Nothing but a reader's care keeps the solver
     from growing to know an instrument.
   - **Noted, and not asked:** there are three kinds of thing here. What the market says (quotes, fixings,
     conventions). What a product is (a contract's cashflows, whatever values them). And a model (curves and
     surfaces, their fitters, and the methods that value: sums today; closed forms, trees and simulation by the
     architecture page's tiers). Today the model is in two projects and the product shares one with it. Two splits
     are left for later pages, each when a second reader asks for it: the model out of `market-data`, and `pricing`
     into products and engines, along the architecture page's own line between step 1 and step 3.
     Until then the layers can be kept apart by rule, by name and by a small test, proposed and not built:
     `docs/records/pricing-fit-2026-12-24/LAYERS.md`.
2. **(asks) Three tables, each so that a change is a row and not code.** The architecture page names quotes for
   `market-data` in phase 2.
   - `MD_QUOTE`: a market's numbers. A new day is new rows here and nowhere else.
   - `MD_CURVE_NODE`: which quote sets which point of which curve, beside `MD_CURVE` and the bindings. A curve built
     from other instruments, a point added, two curves solved together: rows.
   - `PR_QUOTE_RATE_PAYOUT` (and `PR_QUOTE_FX_SWAP`): the market's conventions for a quote, in `market-data`'s own
     closed lists (`MdDayCount`, `MdBusinessDayConvention`) as a payout's are. Nothing is defaulted in silence: a
     quote with no conventions is refused. `pricing::quotes` is the one place that turns them into dates and a
     contract. A new kind of benchmark swap: rows.

   Downsides. The conventions are true of the market whoever prices, and are in `pricing` because their columns are
   a payout's; they would follow the product in the split noted above. They are stated a quote at a time, the tenor
   included, since a market's conventions turn on the tenor (a short AUD or NZD swap pays quarterly and a long one
   twice a year; EUR changes at a year): 192 rows for the desk's 96 quotes. And each new shape of instrument is a
   table: forward points brought `PR_QUOTE_FX_SWAP`.
3. **(asks) `pricing::fit::equations` repeats the first 45 lines of `pricing::valued`,** which does not answer its
   periods and parts, and can only be asked by trade. Proposed: `valued` split so both read one function, asked for
   terms given as rows. Until then the two are kept the same by the proof, not by construction. Forward points and
   cross-currency swaps lean on the same split and add nothing to it.
4. **Where a fitted point sits is its node's rule, from a closed list, and reads no instrument:** `DATE` (stated: a
   meeting date, a turn), `TENOR` (spot, the tenor on, moved to an open day, then a lag) and `RATE_END` (where a term
   index's last rate ends, month end to month end where the node says so). On every tested point it is the date
   QuantLib picks. Downside: nothing yet checks a node's point against its quote's contract.
5. **A round is a statement from Pure, on every database.** Downside: a statement a round is a round trip a round on
   a warehouse; `recurse` does it in one statement, on DuckDB alone.
6. **A function passed to the solver is not needed by this page.** A volatility fit would want it; #692 is the wire
   shape that lets it be tried, and stands apart.
7. **The names:** `MD_QUOTE`, `MD_CURVE_NODE`, `MD_FIT_*`, `PR_QUOTE_RATE_PAYOUT`, `PR_QUOTE_FX_SWAP`,
   `market_data::curves`, `market_data::solver`, `pricing::quotes`, `pricing::fit`. A quote is named as
   `MD~IR~USD~SOFR-SWAP@5Y`, the scheme put on #442 and not settled there; a name never says how a quote becomes a
   contract, the tables do.

## Tier and landing

This page lands on the user's word. In order: **#688** (`core/`, tier 2, stands alone); the curve reader moved to
`market-data`, unchanged, a commit of its own in #560 that can land alone (it replaces #559, which made a project
for it); then the rest of **#560**, the tables, the solver, the fit and the desk's Fit sheet, tier 1. #692 is not in
the line. The record, with the wish list
of `core/` changes and the proposed tenets this page does not rest on, is `docs/records/pricing-fit-2026-12-24/`.
