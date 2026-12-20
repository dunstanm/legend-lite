# Price linear rates books and their curve risk in the database: pricing version 1 (2026-12-20)

**Signed off:** Not yet signed off.

This page is a draft for dunstanm's review and the user's sign-off, to be written with dunstanm before either. It is
version 1 of pricing in lite. It starts from dunstanm's #96, #107 and #108, and from the clean-sheet view and
measurements in `docs/records/pricing-2026-12-20/`. It keeps #108's data model (`MODEL_ID`, `CSA`, `PR_SCENARIO`, curve
choice as data, refusals by name) and changes how the numbers are computed. It adds three things #108 leaves to later
slices or to Python: cashflows from trade terms, adjoint curve risk, and scenario sets priced in one query.

## The problem

Lite has no pricing. dunstanm's PRs want rates products, multi-curve discounting, scenarios, calibration, swaptions
and risk in lite:
- **#96** interprets op-code tables inside SQL. That is a second evaluator, against G1.
- **#108** (slice 2a, a draft) is an ordinary Pure project, `projects/pricing`. It prices dated cashflow rows under
  curve knots and gets risk from bumped scenarios. Its data model is right, but its SQL is not lean:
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

- **The world-map tenet:** a product is a program in Pure. There are no pricing natives, no interpreter and no Java.
- **Tenet 1 of the six:** the database computes every price and every risk number.
- **G1:** one road. QuantLib stays outside lite, as the reference checkouts do: its answers are test input, frozen in
  the repository, and nothing in lite or its tests runs it.
- **Invariant 4:** no fallbacks. Bad input is refused by name, never priced as zero, dropped or defaulted.
- **#TS's lean SQL:** `2026-12-12-ts-lean-sql.md`, and a check once a line, in the line's own filter
  (`2026-12-13-ts-line-check-once.md`). SQL size pins only go down.
- **The project contract** (`projects/CONTRACT.md`): the library is compiled there, and an integration test that loads
  its data runs it, as #108's does.
- It changes no ruling, and it adds no difference from legend-engine.

## The approach

### The data: #108's tables, plus terms, calendars, fixings and shocks

Kept from #108 as they stand:
- `PR_SCENARIO`: a scenario owns its valuation date and names its market.
- `PR_CURVE_KNOT`: zero rates at knot dates, keyed by `MODEL_ID`, `MARKET_ID`, `CURVE_ID` and `LAYER_ID`. `LAYER_ID` is
  reserved, and only `BASE` is allowed.
- `PR_DISCOUNT_BINDING`: `(MODEL_ID, CCY, CSA)` picks the discount curve.
- `PR_INDEX_BINDING`: `(MODEL_ID, RATE_INDEX)` picks the projection curve.
- `PR_CASHFLOW`: contract facts, with no valuation date and no curve.
- The result's grain, `(model, scenario, trade, ccy, csa)`, and the named refusals.

Added:
- **`PR_LEG`**, a leg's terms: start and end (or a tenor), frequency, roll day, stub, business-day convention and
  calendar, payment lag, day count, notional, fixed rate or index and spread, direction, `CCY` and `CSA`. Version 1
  builds `PR_CASHFLOW`'s rows from these. Booked rows are still accepted.
- **`PR_CALENDAR_DAY`**: one row for each calendar and date, with its adjusted date under each convention. It is built
  once, from `core-calendar`'s holidays (`CC_HOLIDAY`).
- **`PR_FIXING`**: an index's published rate on each fixing date, for coupons fixed in the past.
- **`PR_SHOCK`**: a scenario's shift to one knot's zero rate, applied to its market. A scenario with no shocks is
  #108's scenario exactly. Scenarios that shock one market share that market's knot dates, so they share the work that
  depends on dates (below). A bump set of 60 knots is then 60 rows, where under #108 each bump is a whole market.

### Three steps, split by what depends on dates alone

1. **Cashflows from terms** depend on dates only.
   - A leg's periods come from a range over its periods, flattened (`lateral` and `flatten`), and rolled by months.
   - Each date is adjusted by an equality join to `PR_CALENDAR_DAY`.
   - Accruals are date arithmetic, one formula per day count.
   - A stub is the first or last period, cut short.

   The probe planned the periods, the adjustment and two day counts this way. Fixed coupons, term-rate coupons and
   overnight compounded coupons are all rows of one shape.
2. **The static half** depends on dates only. It is computed once for each valuation date and market:
   - the distinct dates the book asks of each curve;
   - each date's segment and weight, from one window pass over the knots and one as-of join (#108's lookup uses a
     range join);
   - each date's year fraction;
   - for a scenario set, the book's cashflows summed by their date tuples.
3. **The warm half** depends on rates:
   - each scenario's knot rates (its market's, plus its shocks);
   - each asked date's discount factor, by an equality join to its segment's two knots;
   - each cashflow's or tuple's value, summed to the result's grain.

Values are written once, in #108's integrated-rate space, where I(t) = −ln P(t). N is the notional, signed by
direction:
- **A fixed coupon** is N·K·τ·P<sub>d</sub>(pay).
- **A term-rate coupon** is N·τ·(F + s)·P<sub>d</sub>(pay). Here
  F = (P<sub>p</sub>(start)/P<sub>p</sub>(end) − 1)/τ<sub>obs</sub>, or the fixing itself once its date has passed.
- **An overnight compounded coupon** is N·(C − 1 + s·τ)·P<sub>d</sub>(pay):
  - For a future period, C = P<sub>p</sub>(start)/P<sub>p</sub>(end).
  - For a period under way, C = exp(Σ ln(1 + r<sub>i</sub>δ<sub>i</sub>)) over its published fixings, times
    P<sub>p</sub>(v)/P<sub>p</sub>(end), where v is the first date not yet fixed.

### Risk: curve deltas by adjoint, checked by bumps

A value's delta to a knot's zero rate is the chain ∂V/∂z<sub>k</sub> = Σ<sub>d</sub> ∂V/∂P(d) · ∂P(d)/∂z<sub>k</sub>:
- **∂V/∂P(d)** is each coupon's closed-form sensitivity to each discount factor it reads. A fixed coupon reads one. A
  term-rate coupon still to fix reads three, as does an overnight one. Each is written in Pure beside the coupon's
  value.
- **∂P(d)/∂z<sub>k</sub>** is a date's weight on its segment's two knots, times its discount factor. For log-linear
  discount factors it is −P(d)·w·t<sub>k</sub>. Each method's weight is written once, beside its interpolation.
  Before the first knot and beyond the last, one knot carries it.
- **The order is adjoint:** sum the book's (or a trade's) ∂V/∂P by (curve, date) first, join the weights once, then
  sum by knot.

The output is a delta per (model, scenario, curve, knot) for the book, and the same with the trade's grain added for
each trade, per basis point. Gamma and par-rate (quote) deltas are not in version 1.

### Scenario sets: the book by date tuples

The book's value under a scenario is a sum, over its cashflows, of a coefficient times a function of discount factors
at the cashflow's dates. Sum the coefficients by date tuple first (the coupon kind, its curves and its dates):
- The prototype's 6.5 million cashflows of 100,000 swaps became 10,500 tuples.
- 61 revaluations then took 168 ms on DuckDB 2.0.1 instead of 4.4 s, and 192 ms instead of 5.5 s on 1.5.5.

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
   - Inputs are read through the store's table accessors (`#>{pricing::Store.PR_LEG}#`).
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
- `cashflows`: legs to cashflow rows;
- `values`: each trade's value at the result's grain;
- `deltas`: the book's curve deltas, or each trade's;
- `scenarioValues`: the book's value under each scenario of a set.

### Refusals

#108's refusals stay: `MISSING_SCENARIO`, `MISSING_CURVE_KNOTS`, `CURVE_KNOT_INVALID`, `MISSING_DISCOUNT_BINDING`,
`MISSING_INDEX_BINDING`, `MISSING_FIXING`, `INVALID_CASHFLOW` and `DUPLICATE_KEY`.

Two are added: `INVALID_LEG` (terms that make no schedule) and `MISSING_CALENDAR_DAY` (a date outside the calendar's
table). Each names the row that asked.

## What it will not do

- **Calibration.** Curves arrive as knots, so there is no par-rate risk either. Both come in version 2, by the recursion
  the probe ran.
- **Options, trees and Monte Carlo.** Options need `erf` (#107); trees wait for DuckDB 2.
- **Other products:** FX and cross-currency, FRAs and futures, convexity, and curve layers beyond `BASE`.
- **Gamma.**
- **A Python library or a second evaluator.**
- **A change to the compiler.** Shared row-level lets and the redundant casts are separate items, not prerequisites.
- **Keeping the static half between queries** (live pricing). That comes later, on Deephaven's tables made once (its
  phase 5).

## The proof

- **QuantLib's answers, frozen.** A book covers:
  - each coupon kind, each day count and each business-day convention;
  - a stub, and a seasoned coupon with fixings;
  - two CSAs and two curve models.

  QuantLib (a pinned version) prices it, by a script kept beside the frozen answers. Lite's PVs must agree within 1e-10
  of the notional. The prototype agreed within 6e-14 relative.
- **Deltas against central bumps.** Every knot's delta must agree within 1e-8 of the largest delta. The prototype
  agreed to about 8e-10, which is the bump's own error.
- **The factored book against the unfactored**, under a scenario set, to rounding.
- **Per-trade deltas sum to the book's.**
- **#108's closed forms:**
  - a par swap reprices to zero;
  - a knot's discount factor is exp(−z·t);
  - a coupon paid before the valuation date is excluded.
- **Each refusal** has a case of its own.
- **Where it runs:**
  - on every PR, on the integration test's databases: DuckDB, H2 and SQLite, as #108's;
  - Postgres, in its own lane;
  - Snowflake, once by `run-cloud` before the last PR lands.

  Speed is measured on DuckDB first.

## Tier and landing

Tier 2: the library is under `projects/`, and its test under `core/src/test`. Version 1 lands in three PRs. Each names
this design and has its own independent audit:
1. **The valuation over booked cashflows**, on #108's model with the speed rules. dunstanm's #108 work is kept with its
   authorship.
2. **Cashflows from terms:** legs, calendars, day counts, stubs, fixings and overnight compounding.
3. **Risk and scenario sets:** adjoint deltas by book and by trade, shocks, and the book by date tuples.

This design lands on the user's word.

## Open questions for dunstanm

1. **Products.** Fixed against term-rate and overnight swaps, and basis swaps. Should FRAs come too?
2. **Conventions.**
   - Which day counts, calendars and business-day conventions?
   - Roll and stub rules, and the payment lag.
   - For overnight coupons: lookback, lockout and observation shift. With a lookback and no shift, the telescoping
     above no longer holds.
3. **Interpolation.** #108's three methods. Beyond the last knot, should it be a flat zero rate (as #108 has it) or the
   last segment's forward (QuantLib's log-linear default)?
4. **The curve's input.** Zero rates at dates (as #108 has it), or discount factors; dates or tenors.
5. **Fixings.** The table's form, and whether the valuation date's own fixing is known.
6. **Scenarios.** Shocks over a market (this page), or each shock a market of its own (#108), or both?
