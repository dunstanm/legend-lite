# Named refusals

A query that meets data it cannot price fails with a code (PT4), then the row it failed on, so a refusal in a large
book can be traced: `MISSING_DISCOUNT_BINDING: model M1, USD under CSA EUR, for T1/FIXED/0` (a cashflow is named
`trade/leg/index`, `pricing::flowRef`). One bad row fails the whole query; there is no partial result and no diagnostic
pass.

The discount-factor lookup itself never fails: it answers a key it cannot price with the refusal as text, and the
query that asked raises it, naming the cashflow (see [discount factors](discount_factors.md)).

| Code | Raised when |
| --- | --- |
| `MISSING_SCENARIO` | a requested scenario has no valuation date |
| `MISSING_DISCOUNT_BINDING` | no discount curve for a model, currency and CSA |
| `MISSING_INDEX_BINDING` | no projection curve for an index |
| `MISSING_CURVE_KNOTS` | a bound curve has no knots |
| `CURVE_KNOT_INVALID` | knots out of order, not after the valuation date, or non-finite |
| `INVALID_CASHFLOW` | the row's terms are impossible, or a started coupon cannot be projected |
| `MISSING_FIXING` | a fixing is still absent the day after its fixing time, an observation row is missing, or a fixing has no fixing time |
| `DUPLICATE_KEY` | a key appears twice, or a scenario, binding, market or fixing row a cashflow reads is loaded twice |
| `MISSING_FX_TODAY` | the cashflow's currency or the reporting currency has no positive value today (`MM_FX_TODAY`) |
| `MISSING_CONVEXITY_ADJ` | a future has no convexity adjustment |
| `INVALID_SWAPTION` | impossible option terms |
| `PREMATURE_EXERCISE_DECISION` | a decision dated before the expiry |
| `MISSING_EXERCISE_DECISION` | an expired option has no decision seen as of the valuation time, whatever its settle date |
| `MISSING_SETTLEMENT_RATE` | an exercised cash-settled swaption with no settlement rate recorded |
| `MISSING_VOL_BINDING`, `MISSING_VOL_SURFACE`, `MISSING_VOL_CLOCK` | no binding, grid or clock |
| `VOL_SURFACE_INVALID`, `VOL_DOMAIN_INVALID` | a malformed grid or clock, or inputs outside the model's domain |

## In Python

A refusal the database raises reaches Python as `pricing.PricingRefusal`. `str(e)` is the model's own text,
`MISSING_FIXING: SEASONED/FLOAT/0`; `e.code` is the name before the colon; `e.__cause__` is the database's error as it
arrived. Every pricing query is sent from one place (`pure_runner._run`), so no query returns a raw database error for
a refusal. A refusal is recognised by its shape and its name: a line of the database's error that opens with a code the
model's Pure text declares. A code inside some other message is not one, and any other database error is raised
unchanged.

`PricingRefusal` is a `ValueError`, like the refusals Python raises before it loads a table, so one `except ValueError`
catches a refused input wherever it was refused.

## Refusals before the query

Python refuses what it can see before loading tables: invalid row values, duplicate keys across the supplied rows, and
rolled terms Pure would reject.

A fit whose trial point the pricer refuses raises `CalibrationError`, naming the point; the refusal is its cause (see
[calibration](calibration.md)).

It also refuses a market whose scenarios give a curve different layers (`MISSING_CURVE_LAYER`): such a curve would price without the missing layer and raise nothing. Declaring layers in the store, so Pure can refuse it, is open work.

A parameter map used on a market other than the one it was built from is refused (`STALE_PARAMETER_MAP`): a map shifts the rows it read, so it would move the old market and price the new one.

A multi-curve fit that stops without converging is refused (`FIT_NOT_CONVERGED`).
