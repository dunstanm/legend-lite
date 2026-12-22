# Model and store

## Tables

| Table | Key | Holds |
| --- | --- | --- |
| `PR_SCENARIO` | scenario | the as-of time, its valuation date and the market it reads |
| `MM_CURVE_KNOT` | model, market, curve, layer, knot | zero rates on dated knots, with an interpolation method |
| `MM_DISCOUNT_BINDING` | model, currency, CSA | which curve discounts |
| `MM_INDEX_BINDING` | model, rate index | which curve projects |
| `PR_CASHFLOW` | trade, leg, cashflow | the contract: dates, year fractions, amounts, coupon type |
| `PR_DF_TARGET` | model, scenario, curve, date | discount factors a caller asks for |
| `MD_FIXING` | rate index, date | published fixings |
| `MD_FIXING_TIME` | rate index, date | when that fixing is published, and from when its absence is refused |
| `PR_OIS_OBS` | trade, leg, cashflow, observation | a coupon's daily compounding schedule |
| `MD_QUOTE` | market, name | a market quote a fit reads, snapped or shocked; the name is `MD~<TYPE>~<ASSET>~<CLASS>~<INDEX>...` (`naming.md`) |
| `MM_FX_TODAY` | model, market, currency | what one unit of the currency is worth for exchange today, in USD; a rate between two currencies is the ratio of two rows |
| `MM_CONVEXITY_ADJ` | model, market, index, start, end | futures convexity adjustment |
| `PR_SWAPTION`, `PR_SWAPTION_LEG` | trade (and leg, cashflow) | option terms and the underlying swap |
| `PR_EXERCISE_EVENT` | trade | what was decided at expiry, when, and a cash settlement's rate |
| `MM_VOL_BINDING`, `MM_VOL_POINT`, `MM_VOL_CLOCK_KNOT` | model and surface keys | vol model, grid, variance clock |
| `MM_SABR_POINT` | model, market, surface, point | SABR parameters on a grid |
| `PR_SABR_QUOTE` | scenario, quote | one strike of a slice being fitted: forward, strike, expiry time, parameters |

From 2g the curve-knot key includes a layer id.

The prefix says which side of a model a table is on. `MD_` is market data: values quoted in transactions and on
screens (fixings, quotes, FX spot as a row of `MD_QUOTE`), which mean the same to everyone. `MM_` is market-model state: numbers a model
holds and only its code can interpret (curve knots, bindings, vol and SABR points). `MM_` rows are fitted from `MD_`
rows, never the reverse. `PR_` is pricing's own: scenarios, trades' cashflows and what a caller asks for.

## Why the keys look like this

- `PR_SCENARIO` owns the valuation date, so one query values many dates or shocks.
- Market state has one key, `MARKET_ID`: curves, currencies' values today, convexity adjustments, vol points, vol clocks and SABR
  parameters are rows of a market, and a scenario names the market it reads (`PR_SCENARIO.MARKET_ID`, its own id
  unless given). So many as-of times can price off one set of market rows, and a shock is a market of its own. The
  mapping joins each market table to the scenario; the model's queries still read a row's `scenarioId`.
- `MODEL_ID` sits on curves and bindings, never on trades (PT3).
- `CSA` is part of the discount key from the start, so one trade can have legs in two currencies under one collateral.
- In Python, a row that names no model belongs to the model `DEFAULT` (`DEFAULT_MODEL_ID`), and a market that names
  no scenario is the scenario `BASE`, so a result key such as `("DEFAULT", "BASE", "T1", "USD", "USD")` reads plainly.

A curve is the sum of its layers' integrated rates, keyed by `LAYER_ID` (see [curves](curves.md)). A row with no
layer of its own is `BASE`.

## Curve interpolation

A curve is evaluated in integrated-rate space, `I(t) = -ln P(0, t)`, with `t = days / 365` from the valuation date.

| Method | Between knots |
| --- | --- |
| `LOG_LINEAR_DF` | `I` linear: piecewise constant forwards |
| `LINEAR_ZERO` | zero rate linear |
| `LINEAR_DF` | discount factor linear |
| `QUAD_LOCAL` | `I` quadratic, starting at the slope of the chord before the segment (see [curves](curves.md)) |

Interpolation is left-only: a value between two knots never depends on a knot to the right of its segment.
Before the first knot the zero rate is flat, and after the last `LOG_LINEAR_DF`, `LINEAR_ZERO` and `LINEAR_DF` hold it
flat too. A knot stores a zero rate and a method: everything else is computed from the knots, never stored. The
interpolation is written once, in
`pricing::discountFactorFacts`, which answers each distinct key with its discount factor or its named refusal
(see [discount factors](discount_factors.md)); `pricing::curveDiscountFactors` takes any targets and raises the refusals.

Past the last knot a `QUAD_LOCAL` layer holds the forward flat at the last chord's slope.

## The valuation query

`pricing::cashflowPvs()` prices every cashflow paying after the valuation date, for every model and scenario, and sums
to the grain `(modelId, scenarioId, tradeId, ccy, csa)`. Coupon types: `FIXED`, `TERM_INDEX`.

Every discount factor a cashflow needs is one lookup row: `PAY` on its discount curve, and for a term coupon still to
fix, `START` and `END` on its projection curve. The distinct `(model, scenario, curve, date)` keys are asked of
`pricing::discountFactorFacts` once and the answers return to one row per cashflow; a key's refusal is raised there,
naming the cashflow. On DuckDB the query is about 53 KB of SQL and reads the cashflow table six times, the knot table
four and the scenario table eight; `PricingIntegrationTest` holds each under a ceiling per database.

`OIS_COMPOUNDED` compounds the observed days and projects the rest from the curve. It joins the same lookups: `START`
after its last observed day and `END` at the end of its observation period. The lookups read only that last observed
day; the coupon's value reads its whole history once.

`FRA` (advance settled) and `NOTIONAL_EXCHANGE` are added, and `pricing::tradePvsInCcy(ccy)` converts at the scenario's spot.

`OIS_FUTURE` is the daily-margined future: undiscounted P&L with its convexity adjustment.

`pricing::portfolioNpvs()` and `portfolioNpvsInCcy(ccy)` sum cashflows and swaptions in the database.

## FX: the spot quote and the value today

The market quotes spot FX, which settles on the spot date: two business days on for most pairs, counted on each
currency's own calendar, and a business day in both currencies and in New York (`fx_spot_date`). A pricing model
wants something simpler, what a currency is worth for exchange today. So FX has a small model between quote and price:

| Layer | Value | Where |
| --- | --- | --- |
| market data | the spot rate OVER/UNDER, in the market's direction | `MD~FX~EURUSD~SPOT` (USD/EUR), a row of `MD_QUOTE` |
| market model | each currency's rate today, USD/CCY | `MM~FX~EURUSD~TODAY` (USD/EUR), a row of `MM_FX_TODAY` |

Every rate is labelled OVER/UNDER and a pair is written UNDER then OVER: `USDJPY` is JPY/USD, yen per dollar. A rate
OVER/UNDER is an amount of OVER for one UNDER, so units check like dimensions. Spot, for date T, and the rate today
are tied by `FX(T) = FX(0) * DF_UNDER(0, T) / DF_OVER(0, T)`: one UNDER at T is DF_UNDER of UNDER today, FX(0) turns it
into OVER, and dividing by DF_OVER carries it up to T. `fx_today_rows` fits `FX(0) = FX(T) * DF_OVER / DF_UNDER` with
OVER = USD, both curves under one collateral. Pricing reads only the model rows, one per currency (USD's own is 1), so no pair is held in two
directions and a cross is a ratio. FX risk is taken to the `MM~FX~<CCY>USD~TODAY` points (the name carries the pair, so it says which way up the rate is held) (`fx_today_map`), where a
relative shift reads as the equivalent cash held in that currency today.

Not yet built: the fit's Jacobian back to the spot quote and the curve knots; a spot quote of a pair without USD
(refused: quote each currency against USD); the rule for a New York holiday on a non-USD pair's spot date (refused
until confirmed). A cross-currency swap's notionals are set at the market's spot quote (`fx_spot_quote`, from `MD_QUOTE`), a
fixing; its legs are converted at the model's rate today. So a fit of the basis curve needs both, and the rate today
needs the basis curve: until the joint fit below is built, that is two passes.

Planned, the joint fit. It is not circular, only one square system. FX forward points are additive on spot, and the
discount-factor ratio is multiplicative on it, so a forward quote fixes `DF_UNDER / DF_OVER` between the spot date and
its own date from `points / spot` alone, with no rate today in it: the short end of the curve. A longer swap whose
notional resets at the spot fixing exchanges at par at every reset, so it too reads only ratios; a spread quoted on
the non-USD leg is the one term that carries the rate. The rate today then follows from the spot quote and the stub
from today to the spot date. One fit over [rate today, knots] against [spot, forward points, basis swaps].
