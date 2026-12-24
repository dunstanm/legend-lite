# market-model

Layer 2. Depends on **market-data**. Package root `market_model::`, prefix `MM_`. No mapping: functions over
market-data's knots and quotes, and the working tables of a fit.

How a curve reads between its points, and what each read moves with. It knows no instrument: pricing asks it for
discount factors and their weights (`docs/designs/2026-12-20-pricing-v1-linear-rates.md`), and a fit asks it for the
same (`docs/designs/2026-12-23-curves-fitted-to-quotes.md`). The functions are version 1's, moved from `pricing::markets`
unchanged.

| element | kind | note |
| --- | --- | --- |
| market_model::curves::knots | function | `(curves, model)`: every point of every curve asked, K days after the market's day |
| market_model::curves::points | function | each point as a zero rate (Z), minus the log of a discount factor (L) and the factor (P), T years (ACT/365F) out |
| market_model::curves::stretches | function | each curve cut at its knots: on a stretch, minus the log of the discount factor is A + B t + C t t, or A + B t is the factor itself. `LINEAR_ZERO`, `LOG_LINEAR_DF`, `LINEAR_DF`; flat zero or flat forward after the last knot |
| market_model::curves::factors | function | `(stretches, days)`: each curve on each day asked, as minus the log of its discount factor |
| market_model::curves::weights | function | `(stretches, keys)`: what the factors asked move with: the log rises by WEIGHT as the zero rate at KNOT rises by 1 |
| market_model::days::number | function | a day as a whole number |
| market_model::days::latest | function | the last day a key can hold, in October 2173: a key is a curve's number times 100,000 and the day's |
| market_model::Store | store | the fit's working tables, one curve model's fit at a time: `MM_FIT_PART` (the equations a caller made of its quotes), `MM_FIT_KNOT`, `MM_FIT_TERM`, `MM_FIT_WEIGHT` (the solver's numbering of them), `MM_FIT_INVERSE`, `MM_FIT_RESULT`, `MM_FIT_JACOBIAN` (what it found), `MM_FIT_STATE`, `MM_FIT_ELIM` (a round's state, where the fit is a statement a round); includes market-data's |
| market_model::fit::quotes | function | `(model)`: each market's quote at the point it sets |
| market_model::fit::knots | function | `(model)`: each fitted curve's points in each market, numbered: block B is the curves solved together, K its points |
| market_model::fit::weights, terms | function | `(model)`: the equations' terms by the solver's numbers; an equation is the quote at its own point |
| market_model::fit::refused | function | `(model)`: what the fit could not take, by name: a quote's contract, a point with no quote or with two, a quote that sets two points |
| market_model::solver::fitted, inverse | function | `(markets, model, ...)`: the fit and each block's Jacobian inverted, each inside one recursion (DuckDB) |
| market_model::solver::started, round, fittedByRounds | function | the same fit a round a statement, its state in `MM_FIT_STATE`: for any database |
| market_model::solver::unreduced, pivoted, inverseByPivots | function | the same inverse a pivot a statement, its state in `MM_FIT_ELIM` |
| market_model::solver::fittedKnots | function | `(markets, model)`: what a fit found as rows of `MD_CURVE_KNOT`, of the blocks that converged alone |
| market_model::solver::jacobian | function | `(markets, model)`: how far the zero rate at each point moves as each quote rises by 1 |
