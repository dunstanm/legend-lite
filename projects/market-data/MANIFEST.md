# market-data

Layer 1. Depends on **core-calendar**. Package root `market_data::`, prefixes `MD_` / `Md_` / `md`. Rate indices and
their fixings, and the curves a model builds from a market. The designs are
`docs/designs/2026-12-22-pricing-data-model.md` and `docs/designs/2026-12-21-pricing-and-risk-architecture.md`; the
curve, binding and knot tables are dunstanm's, from #108.

| element | kind | note |
| --- | --- | --- |
| market_data::MdRateIndex | class | an index's conventions; `fixings`, `fixingCalendar` |
| market_data::MdMarket | class | a market and its day, which its curves are measured from; `knots` |
| market_data::MdFixing | class | key (index, fixing date, the time it reached us) |
| market_data::MdCurve | class | a curve in one model: what its knots hold, its interpolation, what follows its last knot; `knots` |
| market_data::MdCurveKnot | class | key (model, market, curve, layer, pillar); `curve`, `market` |
| market_data::MdDiscountBinding | class | (model, currency, CSA) to the discount curve; `discountCurve` |
| market_data::MdIndexBinding | class | (model, CSA, rate index) to the projection curve; `projCurve`, `index` |
| market_data::MdRateIndexKind | enum | TERM, OVERNIGHT |
| MD_QUOTE | table | a market's quotes and nothing else: (market, quote) to its value. A quote's name says what it is (`MD~IR~USD~SOFR-SWAP@5Y`); what contract it is the rate of is pricing's `PR_QUOTE_RATE_PAYOUT`. No class yet |
| MD_CURVE_NODE | table | a curve model's wiring, which does not change with the day: the quote that sets each point of each curve, the collateral terms its contract is under, the curves found together (`SOLVED_WITH`), and the recipe for where the point sits, which reads no instrument: `KNOT_RULE` is `DATE` (`KNOT_DATE` as stated), `TENOR` or `RATE_END` (worked from the market's day by `KNOT_CALENDAR_ID`, `KNOT_SPOT_LAG_DAYS`, `KNOT_TENOR_MONTHS`, `KNOT_PERIOD_MONTHS`, `KNOT_INDEX_MONTHS`, `KNOT_CONVENTION`, `KNOT_END_OF_MONTH`, `KNOT_LAG_DAYS`; `pricing::fit::knotDates` works them). No class yet |
| market_data::MdPeriodUnit | enum | WEEK, MONTH |
| market_data::MdDayCount | enum | ACT_360, ACT_365F, THIRTY_360, THIRTY_E_360, THIRTY_E_360_ISDA, ACT_ACT_ISDA |
| market_data::MdBusinessDayConvention | enum | FOLLOWING, MODIFIED_FOLLOWING, PRECEDING, MODIFIED_PRECEDING, UNADJUSTED |
| market_data::MdKnotValueKind | enum | ZERO_RATE, DISCOUNT_FACTOR |
| market_data::MdInterpMethod | enum | LOG_LINEAR_DF, LINEAR_ZERO, LINEAR_DF |
| market_data::MdExtrapMethod | enum | FLAT_ZERO, FLAT_FORWARD |
| market_data::Store | store | MD_RATE_INDEX, MD_MARKET, MD_FIXING, MD_CURVE, MD_CURVE_KNOT, MD_DISCOUNT_BINDING, MD_INDEX_BINDING; includes core_calendar::Store |
| market_data::Mapping | mapping | sets `mdRateIndex`, `mdMarket`, `mdFixing`, `mdCurve`, `mdCurveKnot`, `mdDiscountBinding`, `mdIndexBinding`; includes core_calendar::Mapping |
| market_data::curves::knots | function | `(curves, model)`: every point of every curve asked, K days after the market's day |
| market_data::curves::points | function | each point as a zero rate (Z), minus the log of a discount factor (L) and the factor (P), T years (ACT/365F) out |
| market_data::curves::stretches | function | each curve cut at its knots: on a stretch, minus the log of the discount factor is A + B t + C t t, or A + B t is the factor itself. `LINEAR_ZERO`, `LOG_LINEAR_DF`, `LINEAR_DF`; flat zero or flat forward after the last knot |
| market_data::curves::factors | function | `(stretches, days)`: each curve on each day asked, as minus the log of its discount factor |
| market_data::curves::weights | function | `(stretches, keys)`: what the factors asked move with: the log rises by WEIGHT as the zero rate at KNOT rises by 1 |
| market_data::days::number | function | a day as a whole number |
| market_data::days::latest | function | the last day a key can hold, in October 2173: a key is a curve's number times 100,000 and the day's |
| `MD_FIT_*` | table | a fit's working tables, one curve model's fit at a time: `MD_FIT_PART` (the equations a caller made of its quotes), `MD_FIT_KNOT`, `MD_FIT_TERM`, `MD_FIT_WEIGHT` (the solver's numbering of them), `MD_FIT_INVERSE`, `MD_FIT_RESULT`, `MD_FIT_JACOBIAN` (what it found), `MD_FIT_STATE`, `MD_FIT_ELIM` (a round's state, where the fit is a statement a round) |
| market_data::fit::quotes | function | `(model)`: each market's quote at the point it sets |
| market_data::fit::knots | function | `(model)`: each fitted curve's points in each market, numbered: block B is the curves solved together, K its points |
| market_data::fit::weights, terms | function | `(model)`: the equations' terms by the solver's numbers; an equation is the quote at its own point |
| market_data::fit::refused | function | `(model)`: what the fit could not take, by name: a quote's contract, a point with no quote or with two, a quote that sets two points |
| market_data::solver::fitted, inverse | function | `(markets, model, ...)`: the fit and each block's Jacobian inverted, each inside one recursion (DuckDB) |
| market_data::solver::started, round, fittedByRounds | function | the same fit a round a statement, its state in `MD_FIT_STATE`: for any database |
| market_data::solver::unreduced, pivoted, inverseByPivots | function | the same inverse a pivot a statement, its state in `MD_FIT_ELIM` |
| market_data::solver::fittedKnots | function | `(markets, model)`: what a fit found as rows of `MD_CURVE_KNOT`, of the blocks that converged alone |
| market_data::solver::jacobian | function | `(markets, model)`: how far the zero rate at each point moves as each quote rises by 1 |

Joins: `Md_FixingIndex`, `Md_KnotMarket`, `Md_KnotCurve`, `Md_DiscountCurve`, `Md_ProjectionCurve`, `Md_BindingIndex`,
`Md_IndexCalendar`.

## Conventions

- **Each enumeration's value is stored as its own name** (`'ACT_360'`).
- **Rate indices** are named `<CCY>-<BENCHMARK>` (`USD-SOFR`, `EUR-EURIBOR-3M`).
- **Curves:** `<CCY>_OIS` discounts under own-currency collateral, `<CCY>_DISC_<CSA>` under another's, and
  `<CCY>_<TENOR>` projects.
- **`CSA`** names a set of collateral terms, not an agreement. Each clearing house has its own.
- **A zero rate** is continuously compounded, on ACT/365F time from the market's day.
- **`PILLAR`** is the knot's stable name (`5Y`); `KNOT_DATE` is where it falls in this market. **`LAYER_ID`** is
  `BASE`: other layers are reserved.
- **An overnight index** has no tenor: both its tenor columns are null.
- **A joint fixing calendar** (pricing's `PR_JOINT_CALENDAR`) has no `fixingCalendar`, since core-calendar holds single
  ones.
