# Curves fitted to quoted swaps, and risk to the quotes, by the pricing library's own expansion (2026-12-23)

**Signed off:** Not yet signed off.

Proposed by dunstanm. This page is phase 2's calibration design, which `2026-12-21-pricing-and-risk-architecture.md`
asks for ("phase 2's design picks one from measurements"). It covers interest-rate curves in one currency, quoted by
swaps. It changes no table that page or `2026-12-22-pricing-data-model.md` signed; it adds the quote tables they name
for phase 2. Revised twice, after sceptical reviews: what changed is marked **(review)**.

## The problem

1. **Knots are given, and nobody quotes a knot.** Version 1 reads `MD_CURVE_KNOT` as an input. A market quotes swap
   rates. Until something turns the one into the other, every curve lite prices from is made outside lite.
2. **Risk is to knots, and nobody hedges a knot.** A desk hedges with the quoted swaps. The architecture page puts
   quote risk in phase 2, through the calibration's Jacobian.
3. **A fit written apart from the pricer drifts from it.** A prototype of this design first described each quoted swap
   by its own short formula: yearly payments, ACT/360, from today, the floating leg as 1 − D(T). It fitted, and its
   curves priced no real swap at its quote, because the library's swap starts at spot, pays with a lag, and rolls its
   dates on a calendar. A fit is right only if the curve it finds reprices its quotes **by the code that prices the
   book**.
4. **Curves that read each other cannot be built one at a time.** A EURIBOR swap is discounted on the ESTR curve. The
   architecture page records the measurement: one pass in order misses such quotes by 7 to 45 basis points.
5. **(review) A recursion with a sum in its step runs on DuckDB alone.** The solver's step sums over an equation's
   terms, uses a window, and reads its state twice. SQLite refuses each of the three ("recursive aggregate queries not
   supported", "cannot use window functions in recursive queries", "multiple references to recursive table"). The
   review reports the same rule on H2, Postgres and Snowflake; that is not yet run. `timeseries::ewmaRecursive`
   passes there because its step is a join of one row.

The evidence below was measured on the Swaps desk (`datacube/demo/swaps/`), in the tab, on DuckDB-WASM, on the
prototype (the series' desk step): five curves, 96 quoted swaps, two markets.

## The rulings it rests on

- **Tenet 1 of the six, and G6:** the database computes. Every step, the inverse and the Jacobian are SQL. No value is
  computed in Java or in the page's TypeScript.
- **G4:** exec runs only the plan's statements. A fit of a statement a round is therefore a plan of that many
  statements, written at planning, never a loop exec decides to go round.
- **The architecture page, tier C:** calibration by `recurse`; "curves that read each other are solved together ... by
  a Newton step over all their unknowns at once"; quote risk "through the calibration's Jacobian ... for curves built
  together, a linear solve". This page picks the step over all unknowns, from the measurements below.
- **The same page's proof:** "a calibrated curve reprices its own quotes, and so do curves solved together".
- **The same page, as amended 2026-12-22:** the curve solve is keyed by model and layer.
- **The data-model page:** "what is stored is what is priced", and a contract is not a trade. A quoted swap is a
  contract in `PR_RATE_PAYOUT`, never a second description of a swap, and never a position.
- **Invariant 4:** no fallbacks. What the fit cannot take is refused by name; a fit that does not converge writes no
  knot.
- **Pricing library tenets (`docs/records/pricing-fit-2026-12-24/TENETS.md`, proposed):** `L1` and `L4` (quoted swaps
  are legal contracts expanded by the book's own pricer), `L2` and `L3` (benchmark `MD~` quotes, solver methodology,
  and `MP~` curve parameterization/interpolation vary independently), `L6`–`L8` (orthogonal quote risk across the
  Fitter Boundary, extensible to runtime risk models, with smoothness and tight solver tolerances for stable
  derivatives), and `E1`–`E7` (execution, history, refusals, names at the edge, dialect pins).
- It changes no ruling and adds no difference from legend-engine. **It asks for one change in `core/`** (the plan of a
  statement a round, below), which is the user's to rule.

## The approach

### Three layers, each reading only the ones before it

| Layer | Holds | Why there |
|---|---|---|
| `market-data` | quotes, curve nodes, knots, curve definitions | as signed |
| `market-model` (new project) | a curve's interpolation and each factor's weights on the knots; the generic solver | pricing reads curves through it |
| `pricing` | the top-level fitter: a quoted contract as the solver's equations | it reads the trade expansion |

A fitter in `market-model` would need pricing's expansion, and pricing needs `market-model`'s curves: a cycle. So the
fitter sits in pricing and the solver below it knows nothing of trades. This preserves the independent axes of `L2`–`L4`
(benchmarks, solvers, and interpolators vary independently, as in Ballabio's *Implementing QuantLib*, Ch. 3).

**Split now (`projects/market-model`, #559), or stay on the 8 ruled folders to start?** A new 9th project gives a
compile-time Bazel wall proving `L2`/`L3` (curves and solver cannot touch trades, payouts, or `risk-core`), matching the
three-layer design above. Staying on the 8 folders ruled in `2026-12-21-pricing-and-risk-architecture.md` keeps
`pricing::markets::*` and `pricing::solver::*` inside `projects/pricing`, leaves the CI shard maps untouched, and
reduces conflicts with v1 edits to `pricing/model.pure` (as seen with #550, #551, and #564), deferring the split until
a second consumer exists. Full trade-off table: `docs/records/pricing-fit-2026-12-24/MARKET_MODEL_SPLIT.md` (Question 6).

### One form of equation, and where it is exact

The solver takes equations of one form. Each is a sum of terms that must come to nothing:

    sum over terms of (C0 + C1 · quote) · exp( sum over points J of W · zero rate at J )  =  0

- A fixed period is one term. A floating period is the library's own parts of it (`pricing::periods::parts`), each
  moving as D(paid) · D(from) / D(to). The weights are the library's own (`pricing::markets::weights`). A part that
  reads no point, such as a notional exchanged today, is a term with no weight.
- **(review) It is exact on a curve of zero rates read by `LINEAR_ZERO` or `LOG_LINEAR_DF`,** where the log of a
  discount factor is a sum over the knots. There the coefficients, worked out once at the curves as they stand, hold
  at any other.
- **(review) It is refused, by name, on a curve of discount factors or one read by `LINEAR_DF`.** There the weights
  are a tangent at the curves as they stand. Such a curve needs the equations made again each round; this page leaves
  it out.
- **(review) One coefficient reads the curve:** an overnight period that starts or ends on a closed day is split by a
  share that reads its rate. Measured on the desk's 96 swaps: making the equations again at the fit found, and fitting
  again, moved the check below by nothing (2.5e-8 on a million both times, which is rounding). **So an exact fit
  makes the equations again at the fit and fits again, until they agree:** core's test does it twice. The desk makes
  them once, at the knots a market's day begins with, and not again as the market moves; its test makes them again
  at the fit and finds the check unmoved, and the pricing run's check of every quoted swap holds the error to the
  2.6e-8 on a million shown below. A caller without such a check makes them again.
- **(review) The quote is the rate of one named payout of the contract** (`QUOTED` in the quote's terms;
  `QUOTED_PAYOUT` in the prototype): its fixed leg's rate, or a
  floating leg's spread for a basis swap. There the quote stands in for the rate on file (`C1`); every other payout is
  worth what it is on file (`C0`), an amount paid (`PR_AMOUNT_PAYOUT`) among them. The prototype's quoted swaps all
  name their fixed leg.

### What it builds

1. **Three tables** **(review: split, keyed as signed, and a quote's terms stated once)**:
   - `MD_QUOTE (MARKET_ID, QUOTE_ID, QUOTE_VALUE)` in `market-data`: a market's snapshot and nothing else. Names
     follow `MD~IR~USD~SOFR-SWAP@5Y`.
   - `MD_CURVE_NODE (MODEL_ID, CURVE_ID, LAYER_ID, PILLAR, QUOTE_ID, CSA, SOLVED_WITH, KNOT_RULE, ...)` in `market-data`:
     the curve model's wiring, which does not change with the day: which quote sets which point, under which
     collateral terms, the curves found together, and the recipe for where the point sits (question 4).
   - `PR_QUOTE_TERMS` and `PR_QUOTE_RATE_PAYOUT` in `pricing`, keyed by `QUOTE_ID` with Legend's two date pairs: what
     contract a quote is the rate of, stated once and not once a day. A payout's row has `PR_RATE_PAYOUT`'s columns,
     with two differences. Its four dates may be stated as they stand (a future, a dated FRA) or from the market's
     day: `SPOT_LAG_DAYS`, `START_TENOR` and `TENOR`, exactly one of the two ways, the other refused by name. And
     `QUOTED` says which of its numbers the quote fills, `FIXED_RATE` or `SPREAD`, on exactly one payout of the quote.
2. **A quote's contract at a market's day is worked, never stored.** `pricing::quotes::dated` works each quote's
   start and end from the market's day by the calendar table, and `pricing::quotes::payouts` answers the
   columns `pricing::terms::payouts` answers for a contract on file. The library's own `pricing::terms::legs`,
   periods and parts then roll them as they roll a trade's. So a quote can be seen and
   priced as of any day; a holiday announced later moves its dates with no row rewritten; and no factory books a
   contract a quote a day. **(built)** The prototype does this with no change to the library: the fit reads no trade. It
   still books the same swaps as trades, for one purpose: the pricing run values them at the fitted curves, as a check
   that does not share the fit's code. What it leaves out is in "What it will not do".
   - **Its cost is version 1's static half, no more.** Version 1 works what depends on dates once for each valuation
     date and market, and only what depends on rates again for each scenario. A quote's dates from the market's day
     are date work: done once for a market's day, shared by every scenario and every round of a fit, and done again
     for the next day, as a trade's schedule is. So a start that moves with the day costs a fit nothing a round.
3. **`pricing::fit::equations`:** each contract asked, as terms of the form above. What it cannot take is one row that
   says `WHY`: a trade or leg the library refuses, with the library's own reason; `UNSUPPORTED_QUOTE` for an FRA
   period settled at its start, or a quote with no payout marked as the quoted one, or two;
   `UNSUPPORTED_CURVE` as above.
   **(review)** A block needs one equation a point. A point with two quotes (`DUPLICATE_QUOTE`) or none
   (`UNQUOTED_POINT`) is named, and its block is refused, never fitted round it.
4. **`market_model::solver`:**
   - `step`: every block not yet done moves by a kept inverse times what its equations are out by, mixed with the
     step before (Anderson's, one back). **(review)** This is a chord step, not Newton's own: the inverse is the fit
     before's. A block is a model's curves solved together in one market.
   - **(review) Done means two things:** the largest step is within 1e-12 of a rate, **and** no quoted contract's own
     rate is more than 1e-10 from its quote: what its equation is out by, over what the equation moves with the quote.
     That is a rate, so it does not change with the notional or the currency. A small step off a stale inverse is not
     an answer. The last step is taken unmixed.
   - `inverse`: each block's Jacobian inverted by Gauss–Jordan, a pivot a round. **(review)** A pivot of nothing ends
     the block: its inverse is answered as noughts, which says it has none, and its fit is refused with no knot
     written. Rows are not exchanged; see what it will not do.
   - `jacobian`: how far each knot moves as each quote does: minus the inverse times what each equation moves with
     its own quote.
5. **The fit's answer is `MD_CURVE_KNOT`'s rows,** the table version 1 already reads. Nothing in `pricing::valued`
   changes, and a curve may still be given its knots.
6. **Quote risk without repricing:** a book's DV01 to a quote is the sum, over the knots, of its DV01 at the knot
   times the Jacobian. The DV01s at knots are version 1's.
7. **(review) Two ways to go round, one answer:**
   - **by `recurse`,** on a database whose recursion takes sums and windows (DuckDB);
   - **a statement a round,** the state in a working table between them, everywhere else. A step answers nothing for
     a block once it is done or at its cap, so `cap` rounds as statements are the recursion's rounds exactly: the same
     steps of the same blocks. The Pure is one `step` and one `pivot`, called both ways.
   - The planner chooses at planning, from what the dialect declares. **This is the new mechanism in `core/`:**
     `recurse` given a bound, and a plan that is a sequence of statements over a working table. The existing
     mechanisms cannot do it: a single statement of chained queries doubles in size a round, since each round reads
     the last twice (SQLite: "too many references" at 40 rounds), and exec may not loop.
   - **(review) Both bounds are written, since exec may not count.** A fit's is its cap, a number in the query. An
     inverse takes a pivot a point of its largest block, which is data: so the node table's model declares the most
     points a block may have, `M`, the plan has `M` pivot statements, and a block of more is refused by name, never
     left part reduced.
   - **(review) Its cost is a statement a round.** In the tab, 40 rounds and 56 pivots are 96 statements and about
     2 s a fit, against 25 ms and 230 ms by `recurse`. On a warehouse each is a round trip. Where that matters, the
     blocks are ordered (the euro's 56 as 20, then 19 and 17) and the cap is set near the 6 rounds a fit takes.

### The record's bootstrap is its simplest case

The probe in `docs/records/pricing-2026-12-20/` fits one OIS curve a pillar a round, with the swap's formula in the
query. In this form it is the same solver with a triangular Jacobian: each quoted swap reads no point after its own,
and it converges as the bootstrap does. Two things the architecture page asks of phase 2 follow from the form and
need no code of their own: curves that read each other are a block with a full Jacobian, and "the number of an
instrument's payments between two pillars has no fixed limit", since a payment is a row.

### Names

A quote, a fitted point, a realised observable value, and a sensitivity each have one name (`TENETS.md`, `L6` and
`E6`), so one file or table holds them together: `MD~IR~USD~SOFR-SWAP@5Y` (a market quote), `MP~IR~USD_SOFR~ZERO@5Y`
(a fitted parameter), `MV~IR~EUR~DF@USD_SOFR@2028-06-21` (a realised model value at `@` coordinates, for observable
testing and as the intermediate step in `∂V/∂(MV~) · ∂(MV~)/∂(MP~) · ∂(MP~)/∂(MD~)`), and
`MP~IR~USD_SOFR~ZERO@5Y|MD~IR~USD~SOFR-SWAP@5Y` (how far the one moves with the other). A name does not say how a quote
becomes an instrument; the node's contract does. The scheme is the one put on #442, and is not settled there.

### Measured

| | |
|---|---|
| Rounds, from knots seeded at the quotes | 5 to 6 a curve |
| A fit after the market moves (five curves) | about 25 ms |
| The Jacobian after it (blocks of 20, 20 and 56) | about 230 ms; about 70 ms with blocks of 20 alone |
| The pricing run it sits beside | about 280 ms |
| The first fit, with its equations made from 192 expansions | about 1.7 s |
| The same by statements, in the tab: 40 rounds and 56 pivots, twice | 4.3 s; zero rates within 4e-15 of the recursion's, the same rounds |
| The shape by statements on SQLite 3.45, written by hand: 20 unknowns, cap 40 | 21 ms; longest statement 542 characters |
| A spike at 100 unknowns in one block, by `recurse` | a fit in 21 to 26 ms; its inverse in 610 ms |
| The library's fit by statements in core's test (`PricingFitTest`: 12 quotes, blocks of 4 and 8, three passes) | 7 s on DuckDB, 9 s on the embedded Postgres 16, all of it |
| Its equations (12 contracts) read | 0.3 to 0.5 s on DuckDB, 0.8 to 1.0 s on Postgres |
| The same equations under a `write` to a table, on DuckDB | 210 s and 29 million characters: a write lowers its rows without the step-sharing a read gets. So they were first read, then written as rows (`WISH_LIST.md`, 10); with **PR #688** they are written straight from their query, which fixes this (`Lowerer.lowerLean(TypedSpec)` shared by `lower(List)` and `writtenRows`; measured on the fit's working tables, row counts 1,307 and 882: DuckDB equations `210 s → 0.6 s` from 28.9 MB before, Postgres 16 equations `0.6 s`, Postgres 16 solver's terms `about 54 s → 3.3 s`, Postgres 16 solver's matrix `about 51 s → 7.0 s`) |

## Currencies (added 2026-12-26; proposed, and built only as far as it says)

The first curve under another currency's collateral: the euro's discount curve where dollars are posted. It is found
from what the FX market quotes, with the dollar curve it is solved with.

**Names.** A pair is written UNDER then OVER and its rate is OVER/UNDER, an amount of OVER for one of UNDER: `EURUSD`
is dollars for one euro. `MD~FX~EURUSD~SPOT` is the market's spot rate, for exchange on the spot day;
`MD~FX~EURUSD~FWD-POINTS@3M` is what is added to it for exchange three months after the spot day. Both are rows of
`MD_QUOTE`, of the market's snapshot like every other quote.

**The model's wiring is rows it already has.** `MD_DISCOUNT_BINDING` binds a currency under collateral terms to a
curve, so "euros under dollar collateral are discounted on `EUR_USD_CSA`" is one row. Each point of that curve is a row
of `MD_CURVE_NODE`: its quote, the collateral terms (`USD_SOFR`), the block it is solved with (the dollar's, since its
equation reads the dollar curve), and where it sits (`TENOR` on the joint calendar: the swap's far day).

**An FX swap's terms, stated once.** `PR_QUOTE_FX_SWAP (QUOTE_ID, UNDER_CCY, OVER_CCY, SPOT_QUOTE_ID, QUOTED,
SPOT_LAG_DAYS, TENOR_MONTHS, CALENDAR_ID, BUSINESS_DAY_CONVENTION)`: one of UNDER bought at the spot day and sold back
so many months on. `QUOTED` is `FORWARD_POINTS`, the only word on its list today. Its days are worked at each market's
day from the calendar table, as a rate quote's are.

**Where the FX rate enters the equation.** With S the spot rate and Q the points, the swap is worth nothing when

    (S + Q) . D_over(far) / D_over(spot)  -  S . D_under(far) / D_under(spot)  =  0

where each currency is discounted on its curve under the quote's collateral terms. That is two terms of the solver's
form, a number times a product of factors, with the quote in the first alone (`C0 = S, C1 = 1`; and `C0 = -S`). The
solver, the inverse and the Jacobian are unchanged. Only ratios of factors from the spot day appear, so the rate today
(for exchange today, which no market quotes) is not needed to fit; it is needed to convert a value, and is then
`S . D_over(spot) / D_under(spot)`.

**Built** (`pricing::fit::fxEquations`, `PricingFitTest`): three points of `EUR_USD_CSA` from the points at 3M, 6M and
1Y, solved in the dollar block (seven points). QuantLib fits the same quotes with its `FxSwapRateHelper` after the
dollar curve; each zero rate agrees within 1e-9 and each entry of the Jacobian within 1e-7, the dollar swaps' effect
on the euro points among them. Each node's date is the one QuantLib picks.

**Past a year: the cross-currency basis swap.** Two floating legs, a euro one at the overnight rate plus the quoted
spread and a dollar one at the overnight rate flat, their notionals exchanged at the start and back at the end. It is
stated as two payouts of `PR_QUOTE_RATE_PAYOUT`, each marked `NOTIONAL_EXCHANGE`, and rolled by the library's own
terms, periods and parts as any quoted swap is (`pricing::fit::equations`). Two things are added there. A payout so
marked gives two parts more, its notional away at its start and back at its end. And a contract whose payouts are in
two currencies has each part taken from its payout's start, over the discount factor there:

    value of the UNDER leg / D_under(spot)  -  value of the OVER leg / D_over(spot)  =  0

The notionals stand at the spot rate on the spot day, one of UNDER and S of OVER, so S divides out and is in no
equation: no FX rate is read, and no currency is summed with another. That holds for notionals that stay as they are;
a swap whose notional is reset to the FX rate each period reads that rate, and is not built.

**Built** (`PricingFitTest`): `EUR_USD_CSA` has five points, three from forward points and two (2Y, 5Y) from
cross-currency basis swaps. Those swaps read the dollar curve, the euro overnight curve and their own, so every curve
is in one block of twenty-one points, solved together. QuantLib fits the two with its
`ConstNotionalCrossCurrencyBasisSwapRateHelper`, after the dollar and euro overnight curves; each zero rate agrees
within 1e-9 and each of the 441 entries of the Jacobian within 1e-7. QuantLib sums the two legs as they are worth
today, without the factors at the spot day. The two agree here because the dollar leg is worth nothing (its rate read
from the curve it is discounted on, paid with no lag); with a payment lag they would differ by the two days' rates.

**One block, and what that costs.** A block is the curves solved together, and an equation reads the points of its own
block alone: a term on a point of another block was left out without a word, and is now refused by name
(`OUTSIDE_BLOCK`). So a curve that reads another's must share its block, and one cross-currency quote joins every
curve of both currencies. The inverse is by pivots with no row exchange and held on these twenty-one. Blocks solved
in order, a later one reading an earlier one's points and carrying its Jacobian, would keep them small: not built.

**What it does not do yet, and what is open.**

- **The equation is written in the fit, not by the library's valuation** (`TENETS.md`, `L4`: a gap). `pricing::values`
  holds one currency a value and converts nothing, so an FX swap cannot yet be stated as two amounts in each currency
  and valued as a trade is. When values convert, the swap becomes amount payouts of a quote's contract and this
  function goes.
- **No risk to the spot rate.** It is a number in the equation, and the Jacobian has no column for it. The equation
  depends on S and Q only through Q/S, so a point's move with S is its move with Q times -Q/S; nothing publishes
  that yet.
- **Where the spot rate is read from.** `core-fx` holds `CFX_RATE` by pair, close-of-business date and rate type; the
  fit reads a market's snapshot (`MD_QUOTE` by `MARKET_ID`), which a close-of-business table is not. Proposed: the
  snapshot holds the quotes a fit reads, FX among them, and `CFX_RATE` is what a snapshot is filled from where the
  market is a close. Is that the split wanted, or should the fit read `CFX_RATE` by the market's date?
- **Next:** the first test of a risk model (`TENETS.md`, `L7`): the move with the spot rate with the forward points
  held, against the move with the fitted curve held, each equal to its bump. Then blocks solved in order.

## What it will not do

- **FX value conversion, spot risk, resetting cross-currency notionals, or ordered blocks.** Forward points and
  constant-notional cross-currency basis swaps for `EUR_USD_CSA` are now fitted in one 21-point block ("Currencies"
  above); converting values across currencies, publishing risk to the FX spot rate, resetting notionals, and solving
  blocks in order are not built yet.
- **Deposits, futures and FRAs as quotes.** An FRA settled at its start is not of the form. A term-rate curve so has
  no point shorter than its rate: 19 points on 3M EURIBOR, 17 on 6M.
- **Curves of discount factors, or `LINEAR_DF`.** Refused by name.
- **Exchange rows in the inverse.** The diagonal is the pivot. It is the largest of its row where each quoted swap
  reads its own point most, which holds for swaps quoted a maturity at a time. A block where it does not hold is
  refused, never answered badly; row exchange comes with the first instrument that needs it.
- **Refresh the inverse within a fit, or search along a step.** A market that has jumped far from the last fit may not
  converge in its cap; it is then not done, and the caller takes a new inverse and fits again.
- **Order the blocks.** The euro's three curves are one dense block of 56. Solving ESTR first and each EURIBOR curve
  against it would cut the Jacobian's time; left until a measurement asks for it.
- **Fit a curve with more quotes than points, or fewer.** One node a point. Anything else has no inverse and is
  refused.
- **Volatility.** A surface's fit is not of this form; see question 3.
- **Runtime risk models (`TENETS.md`, `L7`).** This phase publishes the full `MP~|MD~` inverse Jacobian, which is the base risk model's
  (every `MD~` quote held; not built beyond it). Choosing frozen `MP~` parameter groups at run time via a `RISK_MODEL_ID` data table (such as
  freezing fitted XCCY basis spreads on FX spot shocks, or freezing a CEV/SABR backbone on rate shocks) layers on top
  of the same Fitter Boundary without changing pricers or the solver.
- **Change `pricing::valued`'s answers,** or raise its SQL size pins.
- **The prototype's quote terms are a part of the design's.** Dates from the market's day alone (no future, no dated
  FRA); the fixed rate as the quoted number (no spread); one calendar and one convention for every date of a payout;
  a schedule that turns on its start's day of the month; no history on the terms; and of the library's checks of a
  payout's terms only a missing binding, calendar or convention is named (the rest want question 2's split). So
  today's table is `PR_QUOTE_RATE_PAYOUT` alone: the header `PR_QUOTE_TERMS`, with the two date pairs and the count of
  payouts that catches a lost row, is not built, and until it is a quote's convention changed tomorrow changes
  yesterday's fit. The market's day is taken to be open on the quote's calendar.
- **The desk still books the quoted swaps as trades,** in a book of their own that its pricing and stress screens
  leave out, for the one check that shares none of the fit's code. They go when a contract can be valued without a
  trade (question 2).

## Considered, and not chosen

- **A formula for each quoted instrument in the fitter.** Shorter, and what the prototype did first. It is the fault of
  problem 3.
- **A bootstrap, one pillar a round.** It does not solve curves that read each other, and the Jacobian for quote risk
  is needed whichever way the knots are found.
- **Rounds unrolled into one statement.** Six rounds were 16,000 characters against 3,500; and it does not run far:
  each round reads the last twice, so its size doubles a round.
- **DuckDB alone.** It would leave the proof off H2 and SQLite, where the pricing tests run.
- **A loop in exec, or in the caller.** G4. The prototype's page does loop, to show the two ways agree; the product
  would not.
- **Quote risk by bumping each quote and fitting again.** It agrees (below) and costs a fit and a pricing run a quote.
- **The fitter in `market-model`.** The cycle above.
- **Quotes and nodes in one table,** as the first prototype had. A model's wiring would be written again in every
  market.
- **A quote's contract booked in `PR_TERMS`, under an `INSTRUMENT_ID` of its own like a trade's.** The terms tables
  could hold it: a quote's contract differs from a trade's only in dates that move with the day. Not chosen, for
  three reasons. `PR_TERMS` states dates as they stand, so either a contract is booked a quote a day, or every
  reader of it must learn dates that move. A table keyed by `QUOTE_ID` is a few hundred rows a model, and is kept by
  whoever keeps the curve model, apart from the book's contracts. And the two can then be held to different rules:
  contracts no trade refers to can be archived without asking whether a curve reads them, and "no contract in
  `PR_TERMS` has a date that moves" stays true and can be asserted.

## The proof

- **Already run, in the library** (`PricingFitTest`, in `//core:core_tests_integration` on DuckDB and in
  `//core:pricing_fit_postgres_test`; the series' library step): at first two blocks, a dollar overnight curve
  of four points, and a euro overnight curve with the six-month curve discounted on it, eight; now one block of
  twenty-one, since the cross-currency swaps read both ("Currencies" above). The fit is a round a statement,
  driven in Pure alone (`write`, `merge`, `delete`, `update`), so it is the same statements on both databases. Every
  block converges; each quoted contract's rate is within 1e-9 of its quote at the equations made again at the fit; and
  what the Jacobian says of a basis point on the dollar five-year quote is what a fit of the moved quote finds, at
  every point, to 2e-8. A second test holds the refusals: a payout marked with a word that is not `FIXED_RATE` or
  `SPREAD`, and a curve that draws a line between discount factors, are each named; their blocks are answered as not
  fitted (`DONE` -2) and their knots stay as they were. The rounds are a fixed number, set before any runs. The
  characters of the equations, a round, a pivot and the Jacobian are pinned on DuckDB, Postgres and SQLite
  (`pricing/sizes.tsv`). **Not on SQLite or H2:** lite writes no query's rows on SQLite, and a round is such a write;
  the pricing library's SQL is not H2's. **A number from outside** (`TENETS.md`, `L11`): `pricing/quantlib-fit.py`
  fits the same twenty-one quotes (`pricing/fit.csv`, which the test reads too: overnight swaps in dollars and euros,
  six-month EURIBOR swaps, four tenor basis swaps, the three-month rate and a quoted spread against the
  six-month rate, which set a three-month curve: a euro block of twelve points on three curves found together;
  and three EURUSD forward points and two cross-currency basis swaps, "Currencies" above, which join every curve
  into one block of twenty-one)
  with QuantLib's rate helpers and its
  bootstrap of a curve linear in zero rates, its pillars the nodes' dates worked on QuantLib's own calendar. Each
  fitted zero rate is QuantLib's within 1e-9 (found: 2e-13), and each entry of the Jacobian is what QuantLib finds
  by moving the quote and building the curves again, within 1e-7 (found: 2e-9, before the basis swaps were added).
  On all twenty-one points the node's
  recipe gives the date QuantLib picks left to itself (its helper's last relevant date). A node whose rule is not
  on the list is named (`UNPLACED_POINT`). What it is not yet held to: a
  contract valued by `pricing::results` (the desk's check below does that). Refusals not yet tested there: an FRA as
  a quote, a curve of discount factors, a point with two quotes.
- **Already run, on the desk reading the library** (`//datacube:swaps_desk_test`, `//datacube:verify_swaps_desk_test`):
  - **A fitted curve reprices its quotes, by the pricing run.** `pricing::results` values each of 96 quoted swaps of
    a million, in two markets, struck at the open's quote. Each is within 2.6e-8 of (quote − struck) times its annuity:
    nothing at the open. The fit read the quotes' terms and the pricing run the trades, so the two agree only if the
    library dated each quote's contract as the desk's own calendar did.
  - **Where each point sits:** all 96, worked in Pure from the quote's terms, are on the day the desk's own calendar
    arithmetic gives.
  - **Quote risk against a bump and a fit again,** one basis point:

    | Quote | By the Jacobian | By a refit |
    |---|---|---|
    | USD SOFR 10Y | −11,988.07 | −11,985.27 |
    | EUR ESTR 5Y | −26,313.15 | −26,313.27 |
    | EUR EURIBOR 6M 10Y | −3,116.46 | −3,117.02 |
    | EUR EURIBOR 3M 2Y | 2,317.41 | 2,317.42 |
    | GBP SONIA 30Y | 9,001.35 | 9,002.89 |

  - **The Jacobian's shape:** a quote moves no point before its own, on its own curve or on one solved with it.
  - **The two ways agree:** after two quotes move 5 basis points, a statement a round and `recurse` take the same
    rounds and give zero rates within 4e-15 and inverses within 5e-21.
  - **Nothing is refused** of the desk's 96.
  - **(review) A block that cannot be fitted is refused:** a quote gone from the market leaves its point with none
    (`UNQUOTED_POINT`); a quote wired to two points gives two equations that are one (`SHARED_QUOTE`). Each is
    named, the block's fit says so by `recurse` and by statements alike, its knots stay as they were, and it fits
    again once put back. The node table's key leaves a point no second quote, so `DUPLICATE_QUOTE` cannot arise there.
- **Shown before this prototype, and not through the library's expansion:** an earlier spike of the same form, its
  terms written by hand for each instrument, matched QuantLib to 3e-14 on six cases of curves fitted together and on
  3,567 quote sensitivities (dunstanm's branches, not rerun for this page). It says the form and the solver carry
  curves that read each other; it does not say `pricing::fit::equations` does.
- **Not yet shown, and owed before PR 2 is reviewed:**
  - **curves that each read the other, through the library.** The desk's EURIBOR curves read ESTR, and nothing reads
    them back. A 3M against 6M basis swap, quoted on its spread, is the case the architecture page names;
  - **each remaining refusal,** by a test of its own: an FRA, a `LINEAR_DF` curve, a curve of discount factors, a
    block larger than `M`;
  - **an amount paid among a quoted contract's payouts** (a deposit, a bond): the form takes it, and none is quoted
    yet;
  - **a statement a round through lite on SQLite and H2.** Only DuckDB-WASM through lite, and SQLite by hand.
- **In the PRs:**
  - the identities above as tests of `projects/pricing` on DuckDB, H2 and SQLite;
  - QuantLib as the oracle (#441's lane; `TENETS.md`, `L11`), which shares no code or method with this solver
    (built: the proof above). One file of inputs, the quotes by name; one of answers by name: each fitted point, and
    each point's move with each quote, found there by moving the quote and building the curve again. QuantLib is
    given each node's date as its pillar, and beside it the file keeps the date QuantLib would pick itself
    (`LastRelevantDate`), so a node that differs shows;
  - SQL size pins for a step, a pivot and the Jacobian, which then only go down.

## Tier and landing

- **Tier 2:** a design, and a change in `core/`. It lands on the user's word.
- **PR 0 (`core/`, tier 2):** `recurse` with a bound; a recursion whose step sums or uses a window refused at planning
  on a dialect that cannot run it, and planned as a statement a round where the user rules it may be.
- **PR 1:** the `market-model` project, with version 1's interpolation and weights moved into it unchanged. No answer
  moves; the size pins hold.
- **PR 2:** `MD_QUOTE`, `MD_CURVE_NODE`, a quote's terms, the solver and `pricing::fit`, with the tests above. Tier 1.
  **(built)** The solver's working tables are a store of `market-model`'s own (`MM_FIT_*`), keyed by the curve model
  first, so two models' fits do not meet; its functions take the curve model as an argument and answer that model's
  rows. A fit is of the `BASE` layer, the one market-data has today. `pricing::Store` includes that store, so one
  connection reaches a fit's tables and what it prices.
- **PR 3:** the Swaps desk's Fit sheet, reading PR 2. Tier 1. **(built)** The desk keeps its curve
  model's name, its valuations, the check on booked swaps and its screens; nothing of the fit is its own.
- PRs 1 to 3 do not wait for PR 0 on DuckDB.

## Questions for the user

1. **A plan of a statement a round.** Is a product plan allowed to be a sequence of statements over a working table,
   chosen at planning by dialect, its length written at planning (a fit's cap; an inverse's `M`)? If not, is phase 2's
   calibration DuckDB's alone, and refused by name elsewhere?
2. **The expansion asked by contract, and once.** `pricing::fit::equations` repeats the first 45 lines of
   `pricing::valued`, which does not answer its periods and factors, and it can only ask by trade. Would you split
   `valued` so both read one function, and let it be asked for terms given as rows under a CSA, with no trade and
   no row in `PR_TERMS`? A quote's contract at a market's day is such rows.
3. **A function passed to a function.** A volatility fit's equations are not of the form above, so its solver would
   take "what the equations are out by" from its caller. The planner runs it today; `ProtocolEmitter` had no rule for
   a function-typed parameter, so listing the model's elements failed. **PR #692** is now open (`WISH_LIST.md`, 4) to
   add lite's `functionType` wire shape for concrete-typed function parameters (`ProtocolEmitter`, `ProtocolReader`,
   `PureComposer`). `#692` itself does not build or promise a higher-order solver, and generic (`<T|m>`) higher-order
   functions remain refused by the emitter; it would let a solver taking a concrete-typed residual function be tried in
   a served project. (Draft **#560** tries this with `market_model::solver::{stepWith, fittedWith, roundWith}`,
   including passing a concrete-typed function into `recurse` on DuckDB.)
4. **Where a fitted curve's point sits: its node says, and reads no instrument.** `MD_CURVE_NODE` carries a recipe
   from a closed list, worked in `pricing` at each market's day by the calendar table (`pricing::fit::knotDates`):
   `DATE` (the date stated: a meeting date, a turn), `TENOR` (the day's spot, the tenor on, moved to an open day, then
   so many open days: an overnight swap's last payment) and `RATE_END` (the spot, the tenor less one period on, moved,
   then the index's length on, moved, or to its month's last open day where the node says the index goes month end
   to month end: where a term swap's last rate ends). So a point need not belong to a quoted
   contract at all, which is what a step at a meeting date or a turn-of-year spike needs. Built on the branch after
   the series' desk step; it replaced a rule read from the contract (its last payment, plus five open days on a
   term-rate curve), whose pad was arbitrary. What the pad hid (`TENETS.md`, `L8`): on the desk's dates a term rate
   that starts on its month's last open day ends on a month's last open day (30 September to 31 December 2030), a
   day past a point placed without that rule; the swap then read its curve past its own point, a longer quote moved
   a shorter point, and the desk's test that the Jacobian is a triangle failed. The recipe now has the rule
   (`KNOT_END_OF_MONTH`). Open: nothing in the library yet checks a node's point against its quote's contract; a
   check that names such a node beside the fit's result is the proposal, and not a refusal, since a meeting-date
   curve puts points where no contract ends on purpose. The oracle's file shows it for the test's quotes. Are the
   three rules the right closed list?
5. **The names:** `MD_QUOTE`, `MD_CURVE_NODE`, `PR_QUOTE_TERMS` (not built yet), `PR_QUOTE_RATE_PAYOUT`, `market-model`,
   `pricing::fit`, `pricing::quotes`, `market_model::solver`.
6. **Split `projects/market-model` now, or keep to the 8 ruled folders to start?** Should curve evaluation and the
   solver move into a new 9th project `projects/market-model` now (#559, enforcing `L2`/`L3` via Bazel from the start),
   or stay inside `projects/pricing` (`pricing::markets::*`, `pricing::solver::*`) on the 8 folders ruled in
   `2026-12-21-pricing-and-risk-architecture.md` (no shard-map edits, fewer conflicts with v1 edits to
   `pricing/model.pure`) until a second consumer project reads it? Full comparison:
   `docs/records/pricing-fit-2026-12-24/MARKET_MODEL_SPLIT.md`.
