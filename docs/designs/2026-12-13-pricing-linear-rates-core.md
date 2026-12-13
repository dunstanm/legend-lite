# Price linear rates trades as an ordinary Pure project: `projects/pricing`, slice 2a (2026-12-13)

**Signed off:** Not yet signed off.

This page is the design for slice 2a (PR #108). Parts 1 to 6 are what sign-off would cover. The appendix describes later
layers so that you can judge whether 2a's shapes will hold; approving 2a approves none of them.

## 1. The problem

A quant should be able to write a pricing once, run it inside the database for a whole portfolio under many market
scenarios, and get risk from the same code. Lite has no pricing project. Your #108 review called the first version "the
shape the #96 review suggested: pricing as an ordinary Pure project with no core changes, trades as cashflow rows, and
risk as bump scenarios". This version keeps that shape and changes the schema so that later features need fewer changes
to booked rows.

## 2. The rulings it rests on

- `AGENTS.md`: the database computes every value; no fallbacks or defaults.
- Your #96 and #108 reviews: pricing in Pure, no core changes, trades as cashflow rows, risk as bumped scenarios.
- It changes no ruling and adds no difference from legend-engine. It is based on current `main` and depends on no other PR.

## 3. The approach

```
 trade rows (facts)              market rows (keyed by MARKET_ID)        bindings (keyed by MODEL_ID)
 PR_CASHFLOW                     PR_CURVE_KNOT                           PR_DISCOUNT_BINDING (ccy, csa -> curve)
        |                             |                                  PR_INDEX_BINDING    (index -> curve)
        |          PR_SCENARIO (valuation date, as-of time, market)                |
        +--------------------------------+-----------------------------------------+
                                         v
      cashflowPvs()  ->  distinct (model, scenario, curve, date)  ->  discountFactorFacts()  ->  PV per cashflow
                                         v
                       npv at (modelId, scenarioId, tradeId, ccy, csa)
```

One `Database`, one mapping and one model file. No Java, no new compiler mechanism.

### 3.1 Trade rows hold contract facts only

`PR_CASHFLOW` is keyed by `(TRADE_ID, LEG_ID, CF_IDX)`: currency, CSA, coupon type (`FIXED`, `TERM_INDEX`), rate index,
adjusted accrual, fixing, observation and pay dates, year fractions, notional, rate, spread, direction. It holds no
valuation date, float time, curve id or model. So the same rows are priced on any valuation date and under any curve
model.

### 3.2 A scenario owns the date and names its market

`PR_SCENARIO(SCENARIO_ID, VALUATION_DATE, VALUATION_TS, MARKET_ID)`. A bump, a stress, a historical date and an
intraday step are each a scenario. Market rows are keyed by `MARKET_ID`, so many as-of times can price off one set of
curves, and a shock is a market of its own. 2a prices by `VALUATION_DATE`; `VALUATION_TS` is carried for later time
rules.

### 3.3 The knot table reserves a layer

A real curve is a sum of layers: a base, central-bank jumps, spread overlays, each on its own dates. `LAYER_ID` is part
of `PR_CURVE_KNOT`'s key now, because adding it later would change the table, every loader and all stored curve data.
Loaders write `BASE`. 2a sums no layers, so any other value refuses the curve (`CURVE_KNOT_INVALID`): nothing is
silently ignored, and lite defaults nothing. A knot holds a zero rate and a method and nothing else: slopes,
segments and anything past the ends are computed from the knots, never stored.

### 3.4 Curve choice is data

`(MODEL_ID, CCY, CSA)` picks the discount curve; `(MODEL_ID, RATE_INDEX)` picks the projection curve. CSA is part of the
discount key from the start, so collateral discounting needs no change to trade rows. `MODEL_ID` sits only on market
and binding tables, so several curve models are compared over the same trades and scenarios in one query.

### 3.5 One discount-factor lookup, which answers with data

`discountFactorFacts(keys)` takes distinct `(model, scenario, curve, date)` keys and returns, for each, a discount
factor **or** a named refusal as a value. It never fails; the caller raises, and names the cashflow that asked. Inside
it:

- one window pass (`LAG`/`LEAD`) builds curve segments, and one range join finds each date's segment;
- interpolation is written once, in integrated-rate space `I(t) = -ln P(0, t)`, `t = days / 365`:
  `LOG_LINEAR_DF` (I linear), `LINEAR_ZERO` (zero rate linear), `LINEAR_DF` (discount factor linear);
- the zero rate is flat before the first knot and after the last;
- an invalid curve (unordered knots, mixed methods, a non-finite rate, a knot on or before the valuation date) refuses
  the whole curve.

`requiredDiscountFactors` and `curveDiscountFactors` are thin wrappers for callers with nothing of their own to name.

### 3.6 The valuation query

`cashflowPvs()` prices every cashflow paying after the valuation date, for every model and scenario, then sums to
`(modelId, scenarioId, tradeId, ccy, csa)`. Each cashflow asks for at most three discount factors (`PAY`, and `START`
and `END` for a term coupon still to fix); the distinct keys are looked up once.

- Fixed coupon: `notional × rate × dcf × direction × DF(pay)`.
- Term coupon: `notional × ((DF(start)/DF(end) − 1)/obsDcf + spread) × dcf × direction × DF(pay)`.

A term coupon whose fixing date has passed is refused (`MISSING_FIXING`): 2a stores no fixings.

### 3.7 Bad input fails by name

`MISSING_SCENARIO`, `MISSING_CURVE_KNOTS`, `CURVE_KNOT_INVALID`, `MISSING_DISCOUNT_BINDING`, `MISSING_INDEX_BINDING`,
`MISSING_FIXING`, `INVALID_CASHFLOW`, `DUPLICATE_KEY`. Nothing becomes zero, a `NULL` a `SUM` drops, a default curve or
a dropped row. Keys are counted in Pure, whether or not the database declares a primary key.

### 3.8 How this answers your #108 review

| # | Your point | Now |
|---|---|---|
| 1, 2 | runfiles path; the test ignores the lane | project files are test data; the test runs on the lane's backend |
| 3 | rebase onto `main` | rebased onto current `main`; 2a has no Python library, so no Python test to run |
| 4 | `FLAT_FORWARD` duplicates `LOG_LINEAR_DF` | removed |
| 5 | unknown `interpMethod` priced silently | Pure enum with an enumeration mapping |
| 6 | missing curves drop cashflows | refused by name |
| 7 | past cashflows priced | only `payDate > valuationDate` |
| 8 | stubs dropped | the schedule code is not in this slice |
| 9 | stale `tradeNpv` reference | gone |
| 10, 11 | relations recomputed; four passes | one lookup over distinct keys; one window pass and one range join. The compiler gap you named in 10 is still there (see the appendix) |
| 13 | oracle not independent | closed-form checks: a par swap reprices to zero, a knot discount factor is `exp(−r·t)`, dual curve with spread, a past coupon excluded |

Point 12 (a constant cross join) still applies: models cross scenarios, and cashflows cross the three lookup roles.

## 4. What it will not do

- No schedules, calendars or trade rolling: rows arrive already dated.
- No fixings, overnight compounding, FRAs, FX, convexity, options or risk engine.
- No Python library. It does add short docs and a demo notebook under `python/pricing/`.
- No core compiler changes. Under `core/` it adds only the integration test and its build wiring. One compiler change
  would help later layers a lot; it is a request in the appendix, not part of this sign-off.

## 5. The proof

- `PricingIntegrationTest` on DuckDB, H2 and SQLite, `//projects:pricing_test` and `//projects:every_project_test`:
  green on `main` `60868ea86`.
- Core's architecture, SQL, guardrail and census tests, the spec tests and the compatibility guardrails: green.
- SQL size is pinned per database (DuckDB 27,500 B, SQLite 30,000 B, H2 34,000 B). They rose once on 2026-12-13:
  #268 adds a raise check to each divide and `log` (DuckDB 25,349 B before it, 27,243 B after).
- **Not run:** Postgres, Trino, ClickHouse or the cloud databases; no performance measurement on current `main`.

## 6. Tier and landing

Tier 2 (it touches `core/`, the integration test and `core/BUILD.bazel`, and adds the new test to the CI shard maps).
Lands as PR #108. Needs an independent audit
on the head and your approval.

## Appendix: how later layers add features on top of 2a

These exist on a private branch on an older base. They are not rebased onto current `main`, and several have had no
review since their last changes. Shapes may change.

### The 2a tables do not change

`PR_SCENARIO`, `PR_CURVE_KNOT`, `PR_DISCOUNT_BINDING`, `PR_INDEX_BINDING` and `PR_CASHFLOW` keep their columns and keys
through every layer. A later layer adds tables, classes, enum values and functions, and edits function bodies. So booked
trades, stored curves and loaders written for 2a carry on working.

**2a features referred to below**

| Tag | Feature |
|---|---|
| F1 | `PR_SCENARIO`: valuation date and as-of time (`VALUATION_TS`) |
| F2 | `MARKET_ID` as the one market key |
| F3 | `MODEL_ID` on market and binding tables |
| F4 | `CSA` and the two binding tables |
| F5 | `PR_CASHFLOW` contract rows and the coupon-type enum |
| F6 | `discountFactorFacts` and its wrappers |
| F7 | integrated-rate interpolation |
| F8 | named refusals |
| F9 | result grain `(model, scenario, trade, ccy, csa)` |

### What each layer adds

Lines are lines added (comments and blanks included), without notebooks or docs. 2a is as in #108; the other counts are
from the private stack restacked on this 2a, on its older base. "Python" is the library; its tests are counted apart.
The first layer to need `erf` (#107) is 3a, the options.

| Layer | Adds | Pure | Python | Python tests | Uses | Changes to earlier code |
|---|---|---:|---:|---:|---|---|
| **2a core (#108)** | linear rates valuation | 826 | 0 | 0 | | |
| 2b rolling | calendars, ISDA schedules, swaps rolled into rows; `PR_DF_TARGET` | 45 | 2,579 | 786 | F1, F3, F4, F5, F6 | none |
| 2c parameter risk | named parameters; delta, gamma, cross gamma by bumped scenarios | 0 | 582 | 270 | F1, F2, F3, F9 | none |
| 2d fixings, OIS | `PR_FIXING`, `PR_FIXING_TIME`, `PR_OIS_OBS`; compounded coupons | 494 | 465 | 472 | F1, F5, F6, F8 | `cashflowPvs` |
| 2e calibration | one solver; curves fitted through the pricing query | 0 | 2,232 | 782 | F1, F2, F3, F7 | none |
| 2f FRA, FX, XCCY | FRAs, notional exchanges, `PR_FX_SPOT`, reporting currency | 149 | 856 | 485 | F2, F4, F5, F8, F9 | `cashflowPvs` |
| 2g layers | curve layers summed, a local quadratic method, futures, `PR_CONVEXITY_ADJ` | 192 | 900 | 355 | F2, F6, F7, `LAYER_ID` | `discountFactorFacts`, `cashflowPvs` |
| 3a swaptions | swaptions and legs, exercise events, vol points, variance clock | 1,483 | 1,104 | 730 | F1, F2, F4, F6, F8, `erf` (#107) | reporting-currency functions |
| 3b SABR | `PR_SABR_POINT`, `PR_SABR_QUOTE`, normal SABR | 715 | 293 | 342 | F2, F3, F8 | option pricing |
| 4a book risk | portfolio totals, sessions, one risk map per parameter kind | 48 | 526 | 140 | F3, F4, F9 | none |
| 4b multi-curve | layered parameter maps, joint fit | 0 | 724 | 314 | F3, F4 | none |
| 5a derivatives | `vjp`/`diff` in the compiler (no pricing code) | 0 | 0 | 0 | `erf` (#107) | **core compiler** |
| 5b derived risk | derived SABR gradients in the fit and risk engines | 45 | 116 | 43 | F8, 5a | fit and risk engines |

### Analytic differentiation

5a would add `vjp` and `diff` to the language (about 2,060 lines of Java in `core`, 620 of tests), and 5b uses them for
SABR sensitivities. As your #96 note asked, it will have its own design. Bumped scenarios stay the default for risk.

### The compiler optimisation we'd like

Your #108 review (point 10) noted that lite shares a relation read twice when it reads a table accessor, but not when it
reads a mapped class, and that you would take it on separately. We'd like that: it is what most limits SQL growth in the
later layers. By a count over the SQL text, sharing would take the 3b swaption query from 214 KB to about 137 KB on
DuckDB.
