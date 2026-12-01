# `pricing` — Linear Rates Core

Pure relational linear-rates pricing core; it needs no compiler change. Depends on no other project (`PROJECT_DEPS["pricing"] = []`).

## Exports

| element | kind | note |
| --- | --- | --- |
| `pricing::Store` | store | tables `PR_SCENARIO`, `PR_CURVE_KNOT`, `PR_DISCOUNT_BINDING`, `PR_INDEX_BINDING`, `PR_CASHFLOW`, `PR_DF_TARGET`, `PR_FIXING`, `PR_OIS_OBS`, `PR_FX_SPOT`, `PR_CONVEXITY_ADJ`, `PR_SWAPTION`, `PR_SWAPTION_LEG`, `PR_VOL_BINDING`, `PR_VOL_POINT`, `PR_VOL_CLOCK_KNOT` |
| `pricing::Mapping` | mapping | maps linear, swaption, and volatility classes + `PrInterpMethodCode`, `PrCouponTypeCode`, `PrSettlementTypeCode`, `PrVolModelCode`, `PrExerciseDecisionCode` |
| `pricing::PrInterpMethod` | enum | `LOG_LINEAR_DF`, `LINEAR_ZERO`, `LINEAR_DF`, `QUAD_LOCAL` (the knot before and the segment's two; never a knot to the right) |
| `pricing::PrCouponType` | enum | `FIXED`, `TERM_INDEX`, `OIS_COMPOUNDED`, `FRA`, `NOTIONAL_EXCHANGE`, `OIS_FUTURE` |
| `pricing::PrSettlementType` | enum | `PHYSICAL`, `CASH` |
| `pricing::PrVolModel` | enum | `NORMAL`, `SHIFTED_BLACK` |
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
| `pricing::PrFxSpot` | class | scenario FX spot rates keyed by `(scenarioId, fromCcy, toCcy)` |
| `pricing::PrConvexityAdj` | class | model-scoped futures convexity adjustments keyed by `(modelId, scenarioId, rateIndex, startDate, endDate)` (`MISSING_CONVEXITY_ADJ` if absent for `OIS_FUTURE`) |
| `pricing::PrSwaption` | class | immutable European swaption contract headers keyed by `tradeId` |
| `pricing::PrSwaptionLeg` | class | underlying swap legs keyed by `(tradeId, legId, cfIdx)` |
| `pricing::PrExerciseEvent` | class | what was decided at an option's expiry, and when, keyed by `tradeId`: read as of the valuation time; `settlementRate` for a cash settlement |
| `pricing::PrVolBinding` | class | `(modelId, currency, rateIndex) -> (volModel, volSurfaceId)` |
| `pricing::PrVolPoint` | class | ATM/grid volatility points keyed by `(modelId, scenarioId, volSurfaceId, pointIdx)`, over expiry and the underlying's tenor (`tenorMonths`) |
| `pricing::PrVolClockKnot` | class | additive subordinate vol-clock knots keyed by `(modelId, scenarioId, volSurfaceId, layerId, knotIdx)` |
| `pricing::discountFactorFacts` | function | the one discount-factor lookup: for distinct keys `(modelId, scenarioId, curveId, d)`, each key's `df` or its named `refusal` as data; it never fails, the caller raises. Curves are read by `MARKET_ID`, in integrated-rate space `I(t) = -ln P(0, t)` |
| `pricing::requiredDiscountFactors` | function | the lookup with each refusal raised as worded, for a caller with nothing of its own to name |
| `pricing::curveDiscountFactors` | function | the same for any targets, duplicates allowed |
| `pricing::targetCurveDiscountFactors` | function | evaluates `curveDiscountFactors` over `PR_DF_TARGET` |
| `pricing::flowRef` | function | a cashflow's key as text (`trade/leg/index`), named in refusals |
| `pricing::cashflowPvs` | function | trade NPVs at grain `(modelId, scenarioId, tradeId, ccy, csa)`; every discount factor its flows need is one lookup row, each distinct date interpolated once; a duplicate cashflow key is counted and refused before any lookup, the distinct keys are asked of `discountFactorFacts` once, and a key's refusal is raised naming the cashflow |
| `pricing::tradePvsInCcy` | function | converts `cashflowPvs()` into `reportingCcy` via `PR_FX_SPOT` at grain `(modelId, scenarioId, tradeId, reportingCcy, csa)` |
| `pricing::rateOptionPvs` | function | European options on a rate, Bachelier & Displaced Black-76, from one row per option (forward, strike, scale, vol lookup, lifecycle), plus the (currency, index, expiry, tenor) points its vols are asked at, at grain `(modelId, scenarioId, tradeId, ccy, csa)`; each product supplies both |
| `pricing::swaptionPvs` | function | swaption NPVs: `swaptionForwards()` (par rate, annuities) as rate options |
| `pricing::swaptionPvsInCcy` | function | converts `swaptionPvs()` into `reportingCcy` via `PR_FX_SPOT` |

## Design Motivation: `MODEL_ID`, `CSA`, and `PR_SCENARIO`

1. **Contract rows, rolled at the start of the day (`PR_CASHFLOW` / `PR_OIS_OBS`)**: `PR_CASHFLOW` rows store adjusted `StrictDate`s, ISDA year fractions (`DCF`, `OBS_DCF`), `CCY`, `CSA`, and `RATE_INDEX`, with **zero** valuation dates, float times, or curve IDs. Future OIS periods telescope cleanly on the projection curve without `PR_OIS_OBS`, while seasoned/straddling OIS periods (or all OIS periods when rolled with `emit_all_obs=True`) carry their immutable daily compounding observation schedule in `PR_OIS_OBS`.
2. **Collateral discounting (`CSA` + `PR_DISCOUNT_BINDING`)**: Collateral agreement ID is part of the cashflow and discount-binding key from day one, keeping `(modelId, scenarioId, tradeId, ccy, csa)` as the invariant valuation grain so dual-CSA and cross-currency discounting attach without breaking curve-naming or trade-table schemas.
3. **Model comparison over shared shocks (`MODEL_ID`)**: Every market table (`PR_CURVE_KNOT`, `PR_DISCOUNT_BINDING`, `PR_INDEX_BINDING`) carries `MODEL_ID` while `PR_SCENARIO` owns `SCENARIO_ID -> VALUATION_DATE`, allowing multiple curve models (e.g. `LOG_LINEAR_DF` vs `LINEAR_ZERO` vs challenger curves) to be evaluated side-by-side over shared market scenarios (risk bumps, stress shocks, historical replay dates) in a single query.

## Conventions

- **Currencies & CSAs**: ISO 4217 uppercase 3-letter codes (`USD`, `EUR`, `GBP`, `JPY`); single-CSA discounting uses `CSA = CCY` (e.g. `USD/USD`); cross-CSA uses the collateral currency/agreement code (e.g. `USD/EUR`).
- **Rate indices**: Canonical names `<CCY>-<BENCHMARK>` (e.g. `USD-SOFR`, `USD-TERM-3M`, `EUR-ESTR`, `EUR-EURIBOR-3M`).
- **Curve IDs**: `<CCY>_OIS` for own-currency CSA discounting (`USD_OIS`), `<CCY>_DISC_<CSA>` for cross-CSA collateral discounting (`USD_DISC_EUR`), `<CCY>_<TENOR>` for projection (`USD_3M`).
- **Calendars & Dates**: All dates in `PR_CASHFLOW` are business-day-adjusted `StrictDate`s; `DCF` / `OBS_DCF` are pre-computed ISDA year fractions; curve times use `ACT/365F` (`dateDiff(valuationDate, d, DAYS) / 365.0`). Calendar IDs follow `core-calendar`'s `CC_CALENDAR` (`USNY`, `US_GOVT`, `TARGET`, `GBLO`, `JPTO`, `CATO`, `AUSY`, `CHZU`).
