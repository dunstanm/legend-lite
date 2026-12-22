# Price linear rates books and their curve risk in the database: pricing version 1 (2026-12-20)

**Signed off:** the user, 2026-12-21: "Yes but we don't need a crazy audit of the design, if we want we can do a quick
pass here if the design and plan - then I would go straight to the spikes to actually see if this can be built for
real", to "Do you sign off both pricing pages, so I can post a note to Dunstan on #108 that we've started and then build
in the order above?" It signs off this page and the architecture page together.

**Amended 2026-12-22** with those of dunstanm's review points on #404 that reach version 1: a day count reads its
period, and a trade's CSA comes from its two legal entities unless the trade has its own. Signed off by the user,
2026-12-22: "Yes to all", to "Shall I add points 1 to 5 to the design on #404, review it, merge it into main, and
post this reply to dunstanm there?"

This page is version 1 of pricing in lite, and phase 1 of the architecture page,
`2026-12-21-pricing-and-risk-architecture.md`. It was first written on 2026-12-20 and revised on 2026-12-21 to fit that
page. The work starts with the architecture page's spikes. dunstanm's review continues alongside them, and can still
change this page. It starts from dunstanm's #96, #107 and #108, and from the clean-sheet view and measurements in
`docs/records/pricing-2026-12-20/`.

It keeps #108's ideas: curve models by `MODEL_ID`, the discount curve chosen by currency and `CSA`, a scenario that owns
its valuation date and names its market, curve choice as data, and refusals by name. It moves #108's tables to the
projects the architecture page gives them, and changes how the numbers are computed. It adds what #108 leaves to later
slices or to Python: cashflows from trade terms, adjoint curve risk, and scenario sets valued in one query.

## The problem

Lite has no pricing. dunstanm's PRs want rates products, multi-curve discounting, scenarios, calibration, swaptions
and risk in lite:
- **#96** interprets op-code tables inside SQL. That is a second evaluator, against G1.
- **#108** (slice 2a, a draft) is an ordinary Pure project, `projects/pricing`. It prices dated cashflow rows under
  curve knots and gets risk from bumped scenarios. Its ideas are right, but its SQL is not lean:
  - It is 27.5 KB on DuckDB.
  - Its checks live inside the values it computes: a `fail` in each refused value's column, and `isFinite` on each
    interpolation's inputs.
  - Each bump is a market of its own, priced cashflow by cashflow.
  - Schedules, calibration and risk engines go to a Python library in later slices: about 10,400 lines, by its
    appendix.
- **#107** is `erf`, ruled (S308). Options need it; version 1 does not.

The record's probe (`main` of 2026-12-20) shows that lite can do this as it stands. Four of the prototypes' queries,
and a fifth that builds schedules, were written in Pure. Lite planned all five with no compiler change, and every answer
matched the QuantLib-checked hand-written SQL to rounding. On DuckDB 1.5.6, lite's time against the hand-written SQL's:

| Query | Lite | Hand-written |
|---|---|---|
| PV of 10,000 swaps (652,455 cashflows) | 24.6 ms | 22.3 ms |
| The book's curve deltas | 41.9 ms | 39.3 ms |
| A bootstrap of 1,000 curves | 123.6 ms | 109.3 ms |
| The schedules of 10,000 legs (619,600 periods), adjusted on a calendar table | 67.0 ms | 95.8 ms |

## The rulings it rests on

- **The architecture page** (`2026-12-21-pricing-and-risk-architecture.md`): trades as payouts, conventions as data
  from closed lists, `market-data` (`MD_`) split from `market-model` (`MM_`), risk-core's scenarios, `COL_CSA_APPROX`
  in `collateral-core`, and exact risk by the chain rule. The two pages are signed off together.
- **The world-map tenet:** a product is a program in Pure. There are no pricing natives, no interpreter and no Java.
- **Tenet 1 of the six:** the database computes every price and every risk number.
- **G1:** one road. QuantLib stays outside lite, as the reference checkouts do: its answers are test input, frozen in
  the repository, and nothing in lite or its tests runs it.
- **Invariant 4:** no fallbacks. Bad input is refused by name, never priced as zero, dropped or defaulted.
- **G10, determinism:** a fixing carries the time it was published, so a past valuation reruns to the same answer.
- **#TS's lean SQL:** `2026-12-12-ts-lean-sql.md`, and a check once a line, in the line's own filter
  (`2026-12-13-ts-line-check-once.md`). SQL size pins only go down.
- **The project contract** (`projects/CONTRACT.md`): the library is compiled there, and an integration test that loads
  its data runs it, as #108's does.
- It changes no ruling, and it adds no difference from legend-engine.

## The approach

### The products

- Swaps of a fixed rate against a term rate, and of a fixed rate against an overnight rate.
- Basis swaps: two floating payouts.
- FRAs: one term-rate period, settled at its start.
- Deposits: one fixed-rate period, with the principal out and back.
- Booked cashflows (#108's `PR_CASHFLOW`), for a book whose cashflows another system made.

### The data, project by project

**market-data** (prefix `MD_`; it reads core-calendar, and core-fx from phase 2 — raw, model-independent observables):
- **`MD_RATE_INDEX`**: each rate index's conventions. These are its currency; its tenor, or overnight; its period's day
  count and business-day convention; and its fixing calendar and fixing offset (business days before its period
  starts).
- **`MD_FIXING`**: `(RATE_INDEX, FIXING_DATE, PUBLISHED_AT)` → the rate. A correction is a later publication.

**market-model** (prefix `MM_`; it reads market-data — fitted/interpolated market objects and curve-model bindings):
- **`MM_CURVE`**: `(MODEL_ID, CURVE_ID)` → the curve's currency, what its knots hold (zero rates or discount factors),
  its interpolation (#108's three methods) and its rule after the last knot (a flat zero rate or a flat forward rate).
- **`MM_CURVE_KNOT`**: #108's `PR_CURVE_KNOT`, keyed by `(MODEL_ID, MARKET_ID, CURVE_ID, LAYER_ID, PILLAR)` → the
  knot's date and value.
  - The pillar is the knot's stable name (`5Y`), in place of #108's `KNOT_IDX`.
  - The method moves to the curve, so mixed methods cannot be written.
  - `LAYER_ID` is reserved, and only `BASE` is allowed. Phase 2's calibration keys its unknowns by it from the start.
- **`MM_DISCOUNT_BINDING`** and **`MM_INDEX_BINDING`**: #108's bindings as they stand. `(MODEL_ID, CCY, CSA)` picks the
  discount curve (where `CSA` holds simplified collateral regime codes such as `USD-OIS`, `USD-GOV`, `EUR-OIS`), and
  `(MODEL_ID, RATE_INDEX)` the projection curve.

**risk-core** (extended; it reads market-model):
- **Its scenario table** (today `RSK_STRESS_SCENARIO`) takes #108's `PR_SCENARIO` columns: the base market
  (`MARKET_ID`), the valuation date and the valuation time (`VALUATION_TS`).
- **A scenario-set table**: a set's scenarios, and the base scenario its P&L is measured from.
- **`RSK_SCENARIO_SHOCK` gains the pillar it moves,** in its key, so a scenario can move several pillars of one curve.
  Version 1 applies a shock to a rates factor's pillar, on its zero rate: an absolute shift in basis points
  (`ABSOLUTE`, `BP`) or a relative one in percent (`RELATIVE`, `PCT`). Any other shock on a factor version 1 prices is
  refused (`INVALID_SHOCK`).
- **A rates factor's `CURVE_NAME` is the curve's `CURVE_ID`.** Risk-core already treats a rates factor as a whole curve,
  with its points and sensitivities by tenor (`TENOR_CODE`), so a pillar is its tenor code.

**The trade's CSA,** which picks its discount curve in `MM_DISCOUNT_BINDING`, by the architecture page's rule. The
usual route joins `(CB_BOOK.LEGAL_ENTITY_ID, TC_COUNTERPARTY.ENTITY_ID)` to `COL_CSA_APPROX.CSA_APPROX`; only a
non-null `TC_TRADE.SIDE_LETTER_CSA` (from the same simplified code family: `USD-OIS`, `USD-GOV`, `EUR-OIS`, etc.)
overrides it:
- **core-book** (extended): `CB_BOOK` gains `LEGAL_ENTITY_ID`, required. The counterparty's entity is already held
  (`TC_COUNTERPARTY.ENTITY_ID`).
- **collateral-core** (extended): `COL_CSA_APPROX` is keyed by `(PRINCIPAL_ENTITY_ID, COUNTERPARTY_ENTITY_ID)` →
  nullable `AGREEMENT_ID` (FK to `COL_AGREEMENT`, omitted for example trades or uncollateralised pairs, populated when
  the tag is defaulted or checked against full agreement terms) and `CSA_APPROX` (`USD-OIS`, `USD-GOV`, `EUR-OIS`,
  etc.).
- **trade-capture** (extended): `TC_TRADE` gains `SIDE_LETTER_CSA`, nullable: the trade's own simplified CSA code,
  where it overrides `COL_CSA_APPROX.CSA_APPROX`.

**pricing** (#108's project, reshaped, prefix `PR_`; it reads collateral-core, core-calendar, market-data, market-model,
risk-core and trade-capture):
- **`PR_PAYOUT`**: `(TRADE_ID, PAYOUT_ID)` → the payout's kind (rate or amount) and its direction (+1 received, −1
  paid).
- **`PR_RATE_PAYOUT`**, keyed the same, a rate payout's terms:
  - its currency and notional;
  - its schedule: start and end dates (or a tenor), frequency, roll day, stub, calendar, business-day convention,
    end-of-month rule and payment lag;
  - its day count;
  - its rate: a fixed rate, or a rate index and a spread; for an overnight index, the lookback, the observation shift
    and the lockout;
  - when it pays: at each period's end after the lag, or at the period's start, discounted at its own rate (an FRA's).
- **`PR_AMOUNT_PAYOUT`**, keyed the same: a known amount, its currency, and its payment date with its calendar and
  business-day convention.
- **`PR_CASHFLOW`**: #108's booked cashflows, an input beside payouts. Its `CSA` column goes: a trade has one CSA, by
  the rule above.
- **`PR_CALENDAR_DAY`**: one row for each calendar and date. It holds the date's adjustment under each business-day
  convention, and its business-day number, so a date n business days later is an equality join.
  - It is built once, from core-calendar's weekends (`CC_CALENDAR`) and holidays (`CC_HOLIDAY`).
  - A joint calendar is listed with the calendars it joins, and gets rows like any calendar: a business day in each.

### Conventions

- **Every convention is a column, from a closed list:** a Pure enumeration with an enumeration mapping. Nothing
  defaults: a payout states every convention it uses, and a missing or unknown value is refused by name.
- **Version 1's lists are the architecture page's phase 1 lists.** Three details are version 1's:
  - **A term-rate coupon's forward spans the index's own period:** from its fixing's value date, for one index tenor,
    by the index's conventions, as the contract fixes it. QuantLib's default approximates it over the coupon's own
    period (its par coupon); the frozen cases set QuantLib to the index's period (its indexed coupon).
  - **A stub's rate is the index's own.** A rate interpolated between two tenors is not on version 1's list.
  - **An overnight spread is added after compounding** (ISDA's spread exclusive). A compounded spread is not on version
    1's list.
- **Two rules are #108's, the same for every trade:** a cashflow paid on or before the valuation date is excluded
  (QuantLib's default too), and before a curve's first knot its zero rate is flat.

### What is known

- **A fixing is known when it was published at or before the valuation time.** Its latest publication by then is used,
  so a correction counts from its own time, and a past valuation reruns to the same answer.
- **A fixing dated before the valuation date must be known,** or its coupon is refused (`MISSING_FIXING`).
- **The valuation date's own fixing is used if known, and forecast if not.** This is QuantLib's rule.
- **An overnight index published the next business day** (SOFR, €STR, SONIA) therefore needs a valuation time after
  that day's publication.

### Three steps, split by what depends on dates alone

1. **Resolve: payouts to primitive rows.** This depends on dates only.
   - A payout's periods come from a range over its periods, flattened (`lateral` and `flatten`), and rolled by months.
   - Each date is adjusted by an equality join to `PR_CALENDAR_DAY`. A date n business days later is an equality join
     on its business-day number.
   - Accruals are date arithmetic, one formula per day count, over the period: its dates, and whether it ends on the
     termination date.
   - A stub is the first or last period, cut short or made long.
   - Each period becomes a primitive row: a fixed coupon, a term-rate coupon, an overnight compounded coupon or an
     FRA's settlement. Each amount payout becomes a known amount. Booked cashflows enter here, as primitive rows.
   - An overnight coupon with a lookback and no shift, or with a lockout, becomes one row a day, since its compounding
     no longer telescopes.

   The probe planned the periods, the adjustment and two day counts this way.
2. **The static half** depends on dates only. It is computed once for each valuation date and market:
   - the distinct dates the book asks of each curve;
   - each date's segment and weight, from one window pass over the knots and one as-of join (#108's lookup uses a
     range join);
   - each date's year fraction from the valuation date;
   - for a scenario set, the book's primitive rows summed by their date tuples.
3. **The warm half** depends on rates:
   - each scenario's knot values (its market's, plus its shocks);
   - each asked date's discount factor, by an equality join to its segment's two knots;
   - each primitive row's or tuple's value, summed to the result's grain.

### Values

Values are written once, in #108's integrated-rate space, where I(t) = −ln P(t) and t is ACT/365F time from the
valuation date. A knot holding a zero rate z enters as z·t, and one holding a discount factor P as −ln P. N is the
notional and A an amount, each signed by direction; P<sub>d</sub> is the discount curve and P<sub>p</sub> the
projection curve.
- **A known amount** A is A·P<sub>d</sub>(pay).
- **A fixed coupon** is N·K·τ·P<sub>d</sub>(pay).
- **A term-rate coupon** is N·τ·(F + s)·P<sub>d</sub>(pay). Here
  F = (P<sub>p</sub>(s′)/P<sub>p</sub>(e′) − 1)/τ<sub>obs</sub> over the index's period (s′, e′), with
  τ<sub>obs</sub> its year fraction by the index's day count; or the fixing, once known.
- **An overnight compounded coupon** is N·((C − 1)·τ/τ<sub>C</sub> + s·τ)·P<sub>d</sub>(pay). C is the growth over the
  days that weight it: the shifted period's under an observation shift, else the accrual period's. τ<sub>C</sub> is
  that period's year fraction by the index's day count, so (C − 1)/τ<sub>C</sub> is the compounded rate, and τ accrues
  it. The ratio is 1 where the two periods have the same number of days and the coupon's day count is its index's.
  - For a future period, C = P<sub>p</sub>(s′)/P<sub>p</sub>(e′) over that period.
  - For a period under way, C = exp(Σ ln(1 + r<sub>i</sub>δ<sub>i</sub>)) over its known fixings, times
    P<sub>p</sub>(v)/P<sub>p</sub>(e′), where v is the first date not yet fixed.
  - With a lookback and no shift, or with a lockout, C = Π (1 + r<sub>i</sub>δ<sub>i</sub>) over every day, each
    r<sub>i</sub> a known fixing or a daily forward.
- **An FRA** pays N·τ·(F − K)/(1 + τ·F) at its start, so its value is that times P<sub>d</sub>(start). F is a
  term-rate coupon's forward. This is QuantLib's `ForwardRateAgreement`.

### Risk: curve deltas by adjoint, checked by bumps

A value's delta to a knot is the chain
∂V/∂z<sub>k</sub> = Σ<sub>d</sub> ∂V/∂P(d) · ∂P(d)/∂z<sub>k</sub>. It is taken against the knot's
zero rate, per basis point, whatever the knot holds:
- **∂V/∂P(d)** is each primitive's closed-form sensitivity to each discount factor it reads.
  - A known amount and a fixed coupon read one.
  - A term-rate coupon or an FRA still to fix reads three, as does an overnight coupon that telescopes.
  - An overnight coupon compounded by days reads one a day.

  Each is written in Pure beside the primitive's value.
- **∂P(d)/∂z<sub>k</sub>** is a date's weight on its segment's two knots, times its discount factor. For log-linear
  discount factors it is −P(d)·w·t<sub>k</sub>. Each method's weight is written once, beside its interpolation.
  - Before the first knot, the first knot carries it.
  - After the last knot, the last knot carries it under a flat zero rate, and the last two under a flat forward rate.
- **The order is adjoint:** sum the book's (or a trade's) ∂V/∂P by (curve, date) first, join the weights once, then
  sum by knot.

The output is a delta per (model, scenario, curve, pillar) for the book, and the same with the trade's grain added for
each trade, per basis point. Gamma and quote (par) deltas are not in version 1.

### Scenario sets: the book by date tuples

The book's value under a scenario is a sum, over its primitive rows, of a coefficient times a function of discount
factors at the row's dates. Sum the coefficients by date tuple first (the primitive's kind, its curves and its dates):
- The prototype's 6.5 million cashflows of 100,000 swaps became 10,500 tuples.
- 61 revaluations then took 168 ms on DuckDB 2.0.1 instead of 4.4 s, and 192 ms instead of 5.5 s on 1.5.5.

The tuples depend on the book and the valuation date alone, so every scenario of a set shares them. The weights depend
on a market's knot dates, so the scenarios on one market share those too. A scenario's P&L is its value less its set's
base scenario's.

Per-trade values under many scenarios are not factored. They are the deltas' job, or cashflows times scenarios when
asked.

### The speed rules, written in from the first commit

1. **A join key is never optional.** Declare every key `NOT NULL` or `PRIMARY KEY` in the store: such a column is
   `[1]` (`StoreCompiler`). Read a computed or optional key with `->toOne()`.
   - `==` then writes a plain `=`. On `[0..1]` keys it writes `IS NOT DISTINCT FROM`, which is Pure's meaning of `==`
     there.
   - The probe measured the difference on DuckDB: PV 23.7 → 21.5 ms, deltas 36.0 → 33.2 ms.
   - On Postgres, `IS NOT DISTINCT FROM` rules out a hash join (known, not measured).
2. **Dates once.** The warm half reads no date. The static half gives it keys and weights, read by equality joins.
3. **Risk by adjoint, and scenario sets by date tuples.** Bump-and-reprice is the tests' check, never the product's
   path.
4. **Intermediates are extend columns.** Each discount factor, forward rate and coupon is a named column of an extend,
   never a `let` inside a row's lambda.
   - Lite writes a row-level `let` out at every read today.
   - A column's repeated reads are bounded by the fold budget: 100 nodes a pass (`Fold.Budget`).
5. **Each relation once.** An input read more than once is a relation `let`, which lite writes as one CTE.
   - Inputs are read through their stores' table accessors (`#>{pricing::Store.PR_RATE_PAYOUT}#`).
   - A mapped class read twice is not shared yet (point 10 of the #108 review). #108's appendix asks for that, and it
     is a separate item.
6. **Inputs are checked once, where they are first read.** Each check is a filter that is true or raises the named
   refusal, as #TS's `lines::once` is, and duplicates are counted by key.
   - No computed value carries a check.
   - Nothing checks finiteness after the inputs.
7. **Size and time are measured.** SQL size is pinned for each database and only goes down. Each PR records the time of
   a fixed book of 10,000 swaps on DuckDB.

### What the library exports

Names are to settle with dunstanm. Each function takes relations and returns a relation, so a caller can narrow the
book or the scenarios before asking:
- `cashflows`: payouts to primitive rows, booked cashflows among them;
- `values`: each trade's value at #108's grain, `(model, scenario, trade, ccy, csa)`;
- `deltas`: the book's curve deltas, or each trade's;
- `scenarioValues`: the book's value under each scenario of a set, with its base value and its P&L.

Each result has a home in an existing table (risk-core's `RSK_SENSITIVITY` and `RSK_STRESS_RESULT`, product-pricing's
`PPR_PRODUCT_PRICE`), filled by a join and a load, as the architecture page says.

### Refusals

#108's refusals stay: `MISSING_SCENARIO`, `MISSING_CURVE_KNOTS`, `CURVE_KNOT_INVALID`, `MISSING_DISCOUNT_BINDING`,
`MISSING_INDEX_BINDING`, `MISSING_FIXING`, `INVALID_CASHFLOW` and `DUPLICATE_KEY`.

Six are added, and each names the row that asked:
- **`INVALID_PAYOUT`:** a payout whose terms are missing or held twice; that leaves out a convention or names one not on
  its list; or whose dates make no schedule.
- **`MISSING_CSA`:** a trade with no CSA of its own, whose two entities have none either.
- **`INVALID_CURVE`:** a curve with no definition, or one that leaves out a value or names one not on its list.
- **`MISSING_RATE_INDEX`:** a payout or a binding that names an index with no conventions.
- **`MISSING_CALENDAR_DAY`:** a date outside the calendar's table.
- **`INVALID_SHOCK`:** a shock version 1 cannot apply.

## What it will not do

- **Calibration, and quote (par) deltas.** Knots are given. Both come in phase 2, by the recursion the probe ran.
- **Other products:**
  - FX, cross-currency swaps, futures and their convexity, bonds and amortising notionals (phase 2);
  - options (phase 3);
  - early exercise (phase 5);
  - simulation (phase 6).
- **Interpolated stub rates, averaged overnight rates, compounded spreads, and curve layers beyond `BASE`.** Each is
  refused by name.
- **Gamma.**
- **A Python library or a second evaluator.**
- **A change to the compiler.** Shared row-level lets and the redundant casts are separate items, not prerequisites.
- **Keeping the static half between queries** (live pricing). That comes later, on Deephaven's tables made once (its
  phase 5).

## The proof

- **QuantLib's answers, frozen.** QuantLib (a pinned version) prices a book, by a script kept beside the frozen answers.
  The book covers:
  - each primitive (known amounts, fixed, term-rate and overnight coupons, FRAs), and deposits;
  - each day count, each business-day convention with and without the end-of-month rule, and a joint calendar;
  - stubs: short and long, at the front and at the back;
  - each overnight variant: a lookback with and without a shift, a lockout, and a payment lag. One shifted coupon's
    two periods differ in days, and one coupon's day count is not its index's;
  - seasoned coupons with fixings, a corrected fixing, and the valuation date's fixing both published and not;
  - each interpolation, both rules after the last knot, and knots holding zero rates and discount factors;
  - two CSAs and two curve models; a trade priced on its own CSA, and one on its entities'.

  Lite's PVs must agree within 1e-10 of the notional. The prototype agreed within 6e-14 relative.

  QuantLib's curves begin at the valuation date. Where a case's first knot is later, QuantLib gets a node there that
  gives #108's flat zero rate before the first knot. For linear discount factors no node does, so those cases' first
  knot is at the valuation date.
- **Deltas against central bumps.** Every knot's delta must agree within 1e-8 of the largest delta. The prototype
  agreed to about 8e-10, which is the bump's own error.
- **The factored book against the unfactored**, under a scenario set, to rounding.
- **Per-trade deltas sum to the book's.**
- **Closed forms:**
  - a par swap reprices to zero, as do an FRA struck at its forward and a deposit at the curve's own rate;
  - a knot's discount factor is exp(−z·t);
  - a coupon paid on or before the valuation date is excluded.
- **Each refusal** has a case of its own.
- **Where it runs:**
  - on every PR, on the integration test's databases: DuckDB, H2 and SQLite, as #108's;
  - Postgres, in its own lane;
  - Snowflake, once by `run-cloud` before the last PR lands.

  Speed is measured on DuckDB first.

## Tier and landing

Tier 2: the library is under `projects/`, and its test under `core/src/test`. This page lands with the architecture
page, in #404, on the user's word. The architecture page's spikes come first, then its data-model PR. Version 1 then
lands in three PRs, each naming this design and with its own independent audit:
1. **The valuation over booked cashflows and given knots,** on the new tables, with the speed rules. dunstanm's #108
   work is kept with its authorship.
2. **Payouts to primitive rows:** schedules, calendars, day counts, stubs, fixings, overnight compounding, FRAs and
   deposits.
3. **Risk and scenario sets:** adjoint deltas by book and by trade, risk-core's shocks, and the book by date tuples.

## The six questions

This page first asked dunstanm six questions. The architecture page now proposes an answer to each, and version 1 is
written to them; it changes with them if dunstanm's review does.
1. **Products:** the list above, with FRAs and deposits.
2. **Conventions:** the architecture page's phase 1 lists, as data, with the overnight variants from the start.
3. **Interpolation:** #108's three methods; after the last knot, a flat zero rate or a flat forward rate, per curve.
4. **The curve's input:** zero rates or discount factors, per curve; each knot a pillar and a date.
5. **Fixings:** with the time they were published; the valuation time decides what is known.
6. **Scenarios:** both forms, as risk-core's scenarios and shocks.

Proposed follow-up settles the `market-data` (`MD_`) / `market-model` (`MM_`) split and `COL_CSA_APPROX` in
`collateral-core` (pending owner sign-off).
