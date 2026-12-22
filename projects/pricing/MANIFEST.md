# `pricing` — Linear Rates Core

Pure relational linear-rates pricing core; it needs no compiler change. Depends on no other project (`PROJECT_DEPS["pricing"] = []`).

## Exports

| element | kind | note |
| --- | --- | --- |
| `pricing::Store` | store | tables `PR_SCENARIO`, `MM_CURVE_KNOT`, `MM_DISCOUNT_BINDING`, `MM_INDEX_BINDING`, `PR_CASHFLOW`, `PR_DF_TARGET`, `MD_FIXING`, `PR_OIS_OBS`, `MD_QUOTE`, `MM_FX_TODAY`, `MM_CONVEXITY_ADJ`, `PR_SWAPTION`, `PR_SWAPTION_LEG`, `MM_VOL_BINDING`, `MM_VOL_POINT`, `MM_VOL_CLOCK_KNOT`, `MM_SABR_POINT`, `PR_SABR_QUOTE` |
| `pricing::Mapping` | mapping | maps linear, swaption, and volatility classes + `PrInterpMethodCode`, `PrCouponTypeCode`, `PrSettlementTypeCode`, `PrVolModelCode`, `PrExerciseDecisionCode` |
| `pricing::PrInterpMethod` | enum | `LOG_LINEAR_DF`, `LINEAR_ZERO`, `LINEAR_DF`, `QUAD_LOCAL` (the knot before and the segment's two; never a knot to the right) |
| `pricing::PrCouponType` | enum | `FIXED`, `TERM_INDEX`, `OIS_COMPOUNDED`, `FRA`, `NOTIONAL_EXCHANGE`, `OIS_FUTURE` |
| `pricing::PrSettlementType` | enum | `PHYSICAL`, `CASH` |
| `pricing::PrVolModel` | enum | `NORMAL`, `SHIFTED_BLACK`, `SABR` |
| `pricing::PrExerciseDecision` | enum | `EXERCISED`, `EXPIRED` |
| `pricing::PrScenario` | class | `scenarioId`, `valuationDate` (`StrictDate`), optional `valuationTs` (`DateTime`) |
| `pricing::PrCurveKnot` | class | additive curve-layer knots keyed by `(modelId, scenarioId, curveId, layerId, knotIdx)` |
| `pricing::PrDiscountBinding` | class | `(modelId, currency, csa) -> discountCurveId` |
| `pricing::PrIndexBinding` | class | `(modelId, rateIndex) -> projCurveId` |
| `pricing::PrCashflow` | class | immutable contractual cashflow rows keyed by `(tradeId, legId, cfIdx)` |
| `pricing::PrDfTarget` | class | staged discount-factor query targets keyed by `(modelId, scenarioId, curveId, targetDate)` |
| `pricing::PrFixing` | class | historical rate fixings keyed by `(rateIndex, fixingDate)` |
| `pricing::PrFixingTime` | class | when an index's fixing for a date is published, and from when its absence is refused, keyed by `(rateIndex, fixingDate)` |
| `pricing::PrOisObs` | class | historical/daily OIS compounding observations keyed by `(tradeId, legId, cfIdx, obsIdx)` |
| `pricing::MdQuote` | class | a market quote a fit reads, snapped or shocked, keyed by `(marketId, quoteName)`; the name is `MD~<TYPE>~<ASSET>~<CLASS>~<INDEX>...` |
| `pricing::MmFxToday` | class | what one unit of a currency is worth for exchange today in the model's numeraire (USD), keyed by `(modelId, scenarioId, ccy)`; a model value fitted from the spot quote and the two discount curves |
| `pricing::PrConvexityAdj` | class | model-scoped futures convexity adjustments keyed by `(modelId, scenarioId, rateIndex, startDate, endDate)` (`MISSING_CONVEXITY_ADJ` if absent for `OIS_FUTURE`) |
| `pricing::PrSwaption` | class | immutable European swaption contract headers keyed by `tradeId` |
| `pricing::PrSwaptionLeg` | class | underlying swap legs keyed by `(tradeId, legId, cfIdx)` |
| `pricing::PrExerciseEvent` | class | what was decided at an option's expiry, and when, keyed by `tradeId`: read as of the valuation time; `settlementRate` for a cash settlement |
| `pricing::PrVolBinding` | class | `(modelId, currency, rateIndex) -> (volModel, volSurfaceId)` |
| `pricing::PrVolPoint` | class | ATM/grid volatility points keyed by `(modelId, scenarioId, volSurfaceId, pointIdx)`, over expiry and the underlying's tenor (`tenorMonths`) |
| `pricing::PrVolClockKnot` | class | additive subordinate vol-clock knots keyed by `(modelId, scenarioId, volSurfaceId, layerId, knotIdx)` |
| `pricing::PrSabrPoint` | class | Hagan Normal SABR parameter cube knots `(alpha, beta, rho, nu)` keyed by `(modelId, scenarioId, volSurfaceId, pointIdx)` |
| `pricing::discountFactorFacts` | function | the one discount-factor lookup: for distinct keys `(modelId, scenarioId, curveId, d)`, each key's `df` or its named `refusal` as data; it never fails, the caller raises. Curves are read by `MARKET_ID`, in integrated-rate space `I(t) = -ln P(0, t)` |
| `pricing::requiredDiscountFactors` | function | the lookup with each refusal raised as worded, for a caller with nothing of its own to name |
| `pricing::curveDiscountFactors` | function | the same for any targets, duplicates allowed |
| `pricing::targetCurveDiscountFactors` | function | evaluates `curveDiscountFactors` over `PR_DF_TARGET` |
| `pricing::flowRef` | function | a cashflow's key as text (`trade/leg/index`), named in refusals |
| `pricing::cashflowPvs` | function | trade NPVs at grain `(modelId, scenarioId, tradeId, ccy, csa)`; every discount factor its flows need is one lookup row, each distinct date interpolated once; a duplicate cashflow key is counted and refused before any lookup, the distinct keys are asked of `discountFactorFacts` once, and a key's refusal is raised naming the cashflow |
| `pricing::tradePvsInCcy` | function | converts `cashflowPvs()` into `reportingCcy` at `MM_FX_TODAY` at grain `(modelId, scenarioId, tradeId, reportingCcy, csa)` |
| `pricing::PrSabrQuote` | class | a forward, a strike, a variance time and SABR parameters keyed by `(scenarioId, quoteId)`: the rows a SABR fit prices |
| `pricing::sabrQuoteVols` | function | the SABR normal vol of every `PR_SABR_QUOTE` row, per scenario |
| `pricing::rateOptionPvs` | function | European options on a rate, Bachelier, Displaced Black-76 & Hagan Normal SABR, from one row per option (forward, strike, scale, vol lookup, lifecycle), plus the (currency, index, expiry, tenor) points its vols are asked at, at grain `(modelId, scenarioId, tradeId, ccy, csa)`; each product supplies both |
| `pricing::swaptionPvs` | function | swaption NPVs: `swaptionForwards()` (par rate, annuities) as rate options |
| `pricing::swaptionPvsInCcy` | function | converts `swaptionPvs()` into `reportingCcy` at `MM_FX_TODAY` |

## Design Motivation: `MODEL_ID`, `CSA`, and `PR_SCENARIO`

1. **Contract rows, rolled at the start of the day (`PR_CASHFLOW` / `PR_OIS_OBS`)**: `PR_CASHFLOW` rows store adjusted `StrictDate`s, ISDA year fractions (`DCF`, `OBS_DCF`), `CCY`, `CSA`, and `RATE_INDEX`, with **zero** valuation dates, float times, or curve IDs. Future OIS periods telescope cleanly on the projection curve without `PR_OIS_OBS`, while seasoned/straddling OIS periods (or all OIS periods when rolled with `emit_all_obs=True`) carry their immutable daily compounding observation schedule in `PR_OIS_OBS`.
2. **Collateral discounting (`CSA` + `MM_DISCOUNT_BINDING`)**: Collateral agreement ID is part of the cashflow and discount-binding key from day one, keeping `(modelId, scenarioId, tradeId, ccy, csa)` as the invariant valuation grain so dual-CSA and cross-currency discounting attach without breaking curve-naming or trade-table schemas.
3. **Model comparison over shared shocks (`MODEL_ID`)**: Every market table (`MM_CURVE_KNOT`, `MM_DISCOUNT_BINDING`, `MM_INDEX_BINDING`) carries `MODEL_ID` while `PR_SCENARIO` owns `SCENARIO_ID -> VALUATION_DATE`, allowing multiple curve models (e.g. `LOG_LINEAR_DF` vs `LINEAR_ZERO` vs challenger curves) to be evaluated side-by-side over shared market scenarios (risk bumps, stress shocks, historical replay dates) in a single query.

## Conventions

- **Currencies & CSAs**: ISO 4217 uppercase 3-letter codes (`USD`, `EUR`, `GBP`, `JPY`); single-CSA discounting uses `CSA = CCY` (e.g. `USD/USD`); cross-CSA uses the collateral currency/agreement code (e.g. `USD/EUR`).
- **Rate indices**: Canonical names `<CCY>-<BENCHMARK>` (e.g. `USD-SOFR`, `USD-TERM-3M`, `EUR-ESTR`, `EUR-EURIBOR-3M`).
- **Curve IDs**: `<CCY>_OIS` for own-currency CSA discounting (`USD_OIS`), `<CCY>_DISC_<CSA>` for cross-CSA collateral discounting (`USD_DISC_EUR`), `<CCY>_<TENOR>` for projection (`USD_3M`).
- **Calendars & Dates**: All dates in `PR_CASHFLOW` are business-day-adjusted `StrictDate`s; `DCF` / `OBS_DCF` are pre-computed ISDA year fractions; curve times use `ACT/365F` (`dateDiff(valuationDate, d, DAYS) / 365.0`). Calendar IDs follow `core-calendar`'s `CC_CALENDAR` (`USNY`, `US_GOVT`, `TARGET`, `GBLO`, `JPTO`, `CATO`, `AUSY`, `CHZU`).

## Behaviour notes (the review of 2026-12-01)

What the product does and why, where a reader could expect otherwise. Each is a ruling of the stack's review; a
change to one is a change to the product.

- **Every model prices in every scenario.** `cashflowPvs()` and `swaptionPvs()` pair each `MODEL_ID` with each
  `PR_SCENARIO`; a model without knots in a scenario fails with `MISSING_CURVE_KNOTS`. A backtest therefore carries a
  complete model-by-date grid (N2).
- **Duplicate keys.** A `PR_CASHFLOW` row with a key another row has is `DUPLICATE_KEY` whatever its `CCY` or `CSA`
  (N1); over an `ll.Frames` table without a primary key the check is Pure's own.
- **OIS observation rows are contract facts.** Rolling emits the whole daily schedule of every OIS period. A coupon with
  any `PR_OIS_OBS` rows has them all, contiguous from `OBS_START_DATE` to `OBS_END_DATE`, the realised ones (fixing
  date before the valuation date) a prefix; a row missing anywhere is `MISSING_FIXING`, whether its fixing is known
  yet or not (S3, S4). A coupon with no rows that has started is `MISSING_FIXING`; one that has not started telescopes
  on the projection curve.
- **One cut-off per fixing kind.** A term fixing dated on the valuation date is seasoned (`FIXING_DATE <=
  valuationDate`); an OIS observation fixing on the valuation date is not yet realised (`FIXING_DATE <
  valuationDate`): the term rate is published by the morning, the overnight rate the next day (N9).
- **FX.** `MM_FX_TODAY (MODEL_ID, MARKET_ID, CCY, TODAY_VALUE)` is each currency's value today in USD; a PV is converted at
  the ratio of its currency's value to the reporting currency's (no forward points: a PV is already a value today). The
  market's spot quote is a row of `MD_QUOTE` (`MD~FX~<PAIR>~SPOT`) and settles on the spot date. FRAs are advance-settled (`PAY_DATE = ACCRUAL_START_DATE`). `US_SOFR` is a calendar id, the
  SOFR publication calendar (N8).
- **Curve layers.** A curve is the sum of its layers' integrated rates. Every scenario of a model prices a curve
  with the same layers: the Python runner refuses a market whose scenarios disagree (`MISSING_CURVE_LAYER`, B4); a
  declaration table in Pure is a follow-up. Interpolation is left-only: a discount factor never
  depends on a knot to the right of its segment's end, and `QUAD_LOCAL` is written from the knots alone. Risk bumps
  move the `BASE` layer's zero rates and nothing else; a jump or spread layer is not a pillar.
- **OIS futures** return the undiscounted margin P&L `N * (K - (F + adj)) * dcf` in the `npv` column beside discounted
  PVs, and need no discount factor (B7).
- **Swaption lifecycle.** A live swaption is valued with its model; past expiry its decision is data, an event read as
  of the valuation time (`PR_EXERCISE_EVENT`: `MISSING_EXERCISE_DECISION` when none is seen, whatever the settle date;
  `PREMATURE_EXERCISE_DECISION` when dated before the expiry). An exercised `PHYSICAL` swaption is the
  underlying swap on today's forward until `SETTLE_DATE`, after which it leaves `swaptionPvs()` and must be rolled as
  `PR_CASHFLOW`. An exercised `CASH` swaption pays the cash annuity at the swap rate fixed at expiry, recorded
  with the decision; with none recorded it is refused by name, `MISSING_SETTLEMENT_RATE` (C5). Every scenario has an as-of time (`VALUATION_TS`,
  required): given only a date, it is that date at the run's cut, never midnight (C2).
- **Variance time** is the sum of a surface's clock layers. The clock is absolute: a layer starts at or before the
  valuation time (`VOL_SURFACE_INVALID` otherwise, C4), and variance time is its cumulative time at the target less that at
  the valuation; a surface with no clock rows is `MISSING_VOL_CLOCK` (C3): calendar
  time is one explicit row of slope 1.0. The vol grid extrapolates flat in expiry and tenor; beyond a clock's horizon
  the slope is 1.0 (C8). SABR parameters interpolate linearly in calendar expiry while the normal-vol grid interpolates
  in total variance over clock time (D5).

