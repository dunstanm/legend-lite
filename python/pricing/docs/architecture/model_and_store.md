# Model and store

## Tables

| Table | Key | Holds |
| --- | --- | --- |
| `PR_SCENARIO` | scenario | the as-of time, its valuation date and the market it reads |
| `PR_CURVE_KNOT` | model, market, curve, layer, knot | zero rates on dated knots, with an interpolation method |
| `PR_DISCOUNT_BINDING` | model, currency, CSA | which curve discounts |
| `PR_INDEX_BINDING` | model, rate index | which curve projects |
| `PR_CASHFLOW` | trade, leg, cashflow | the contract: dates, year fractions, amounts, coupon type |
| `PR_DF_TARGET` | model, scenario, curve, date | discount factors a caller asks for |
| `PR_FIXING` | rate index, date | published fixings |
| `PR_FIXING_TIME` | rate index, date | when that fixing is published, and from when its absence is refused |
| `PR_OIS_OBS` | trade, leg, cashflow, observation | a coupon's daily compounding schedule |
| `PR_FX_SPOT` | market, from, to | `1 from = rate to` |

## Why the keys look like this

- `PR_SCENARIO` owns the valuation date, so one query values many dates or shocks.
- Market state has one key, `MARKET_ID`: curves, FX spots, convexity adjustments, vol points, vol clocks and SABR
  parameters are rows of a market, and a scenario names the market it reads (`PR_SCENARIO.MARKET_ID`, its own id
  unless given). So many as-of times can price off one set of market rows, and a shock is a market of its own. The
  mapping joins each market table to the scenario; the model's queries still read a row's `scenarioId`.
- `MODEL_ID` sits on curves and bindings, never on trades (PT3).
- `CSA` is part of the discount key from the start, so one trade can have legs in two currencies under one collateral.
- In Python, a row that names no model belongs to the model `DEFAULT` (`DEFAULT_MODEL_ID`), and a market that names
  no scenario is the scenario `BASE`, so a result key such as `("DEFAULT", "BASE", "T1", "USD", "USD")` reads plainly.

`LAYER_ID` is reserved for later curve layers. Today every row carries `BASE`; any other value refuses the curve
(`CURVE_KNOT_INVALID`), so a layer is never silently ignored.

## Curve interpolation

A curve is evaluated in integrated-rate space, `I(t) = -ln P(0, t)`, with `t = days / 365` from the valuation date.

| Method | Between knots |
| --- | --- |
| `LOG_LINEAR_DF` | `I` linear: piecewise constant forwards |
| `LINEAR_ZERO` | zero rate linear |
| `LINEAR_DF` | discount factor linear |

Before the first knot and after the last the zero rate is flat. The interpolation is written once, in
`pricing::discountFactorFacts`, which answers each distinct key with its discount factor or its named refusal
(see [discount factors](discount_factors.md)); `pricing::curveDiscountFactors` takes any targets and raises the refusals.

## The valuation query

`pricing::cashflowPvs()` prices every cashflow paying after the valuation date, for every model and scenario, and sums
to the grain `(modelId, scenarioId, tradeId, ccy, csa)`. Coupon types: `FIXED`, `TERM_INDEX`.

Every discount factor a cashflow needs is one lookup row: `PAY` on its discount curve, and for a term coupon still to
fix, `START` and `END` on its projection curve. The distinct `(model, scenario, curve, date)` keys are asked of
`pricing::discountFactorFacts` once and the answers return to one row per cashflow; a key's refusal is raised there,
naming the cashflow. On DuckDB the query is about 47 KB of SQL and reads the cashflow table six times, the knot table
four and the scenario table seven; `PricingIntegrationTest` holds each under a ceiling per database.

`OIS_COMPOUNDED` compounds the observed days and projects the rest from the curve. It joins the same lookups: `START`
after its last observed day and `END` at the end of its observation period. The lookups read only that last observed
day; the coupon's value reads its whole history once.

`FRA` (advance settled) and `NOTIONAL_EXCHANGE` are added, and `pricing::tradePvsInCcy(ccy)` converts at the scenario's spot.
