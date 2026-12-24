# market-model

Layer 2. Depends on **market-data**. Package root `market_model::`. No store and no mapping: functions over
market-data's knots.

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
