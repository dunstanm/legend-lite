# Risk

## Named parameters (`market/params.py`, `market/param_maps.py`)

A market value that can be moved is a named parameter (see [naming](naming.md)). A *parameter map* knows which rows of
the market its parameters are written in; nothing outside the map does. Risk and calibration move parameters by name
and never name a market table, so a new kind of parameter needs a map and nothing else.

A map that shifts what the market already holds is a `ParamShifter`: it lists its `param_ids` and returns the rows for
a scenario with given parameters shifted (a `MarketPatch`). `CurveZeroRateMap` is the first: the knot zero rates of the
market's curves, `MM~IR~<CURVE>~ZERO~<tenor>`, one name covering that knot in every model so models are compared over the
same move.

## One engine (`risk/sensitivities.py`)

What is moved is a *direction*: weights over named parameters. One parameter alone is a key-rate risk; all of them
together a parallel risk; any bucketing is another set of weights. `run_sensitivities` writes each direction's up and
down move (and four moves per cross pair) into its own scenario and prices them all in ONE query, then differences:
delta, gamma and cross gamma per value and direction, per unit of parameter.

The moved scenarios are built in one pass (`with_scenarios`): every table is read once, each new scenario a copy of
the base scenario's rows with the rows its move writes in place of the copied ones. Applying one move after another
to the growing market read all of it again for each scenario.

A map shifts only the scenario it was built on. It keeps the rows it read and names its parameters from that
scenario's valuation date, so `run_sensitivities` refuses a map whose `scenario_id` is another scenario's
(`STALE_PARAMETER_MAP`); shifting it would move the scenario from the other's rates, with nothing raised.

The values are any function that prices a market for the scenarios asked; `cashflow_pv_values(cashflows)` is the one
for cashflow trades, keyed `(model_id, trade_id, ccy, csa)`.

This is the first road of tenet PT6. An automatically derived derivative would plug in at the same call and return
the same shape.

## The curve report (`risk/curve_report.py`)

`run_risk_report` is that engine over `CurveZeroRateMap` for cashflow trades, in desk units (per basis point): PV,
parallel DV01 and gamma, key-rate DV01 keyed by parameter name, cross gamma. An unknown curve or model is refused; it
would otherwise report zero risk.

## Two levels of risk

Risk is reported at two levels:

| Level | Sensitivity to | From |
| --- | --- | --- |
| model parameters | fitted knots (`MM~...`) | the engine above |
| market data | the quotes the model was fitted to (`MD~...`) | `chain_to_inputs(knot_risk, quote_jacobian)` |

A calibration returns `quote_jacobian[MM~...][MD~...]`, d(parameter)/d(quote), from the solve's own Jacobian and one
more pricing run (see [calibration](calibration.md)). `chain_to_inputs` is the chain rule over names.

*Checked by:* `test_quote_risk_is_knot_risk_through_the_calibration_jacobian`, against moving each quote and fitting
again.

Any fit serves both levels. `FitResult.shifter()` gives the fitted parameters as a `ParamShifter`, whatever map
set them, so the engine above moves them by name; `FitResult.input_jacobian(names, d_residual)` turns
d(residual)/d(input) into d(parameter)/d(input) with the solver's own sensitivity (the implicit function theorem for a
square fit, the active-set system under penalties or constraints).

So a layered curve needs no risk code of its own: the multi-curve fit's `result.fit.shifter()` moves a `QUAD_LOCAL`
layer over frozen jumps, and its `quote_jacobian` spans every curve's parameters and quotes
(`test_multi_curve_fit_with_quad_local_and_jumps_converges`).

On layered curves the parameters are the `BASE` layer's knots, and a shift moves the knot's zero rate alone: the
database writes the curve from its knots, so the shifted curve is the curve rebuilt (see [curves](curves.md)).

## Other parameters (`RowFieldMap`)

A parameter that is a number on a row needs only the table, the field and a name per row. Three uses:
`vol_point_map` (`MM~IR_VOL~<SURFACE>~VOL~<expiry tenor>~<tenor>`), `sabr_param_map` (`ALPHA`, `RHO`, `NU`) and `fx_today_map`
(`MM~FX~<CCY>USD~TODAY`, each currency's value today, shifted relatively). A shift that takes a value outside its domain is refused, never clamped.

## Book, engine and session (`engines/session.py`, `risk/book.py`)

`PortfolioBook` holds contract rows from any specs. `PurePricingEngine` prices it. Book totals come from
`pricing::portfolioNpvs*`: Python adds nothing up; a total across currencies needs a reporting currency, and a trade
id shared by a swap and a swaption is refused. `MarketSession.shift(map, shifts)` returns a new session with named
parameters shifted. `run_book_sensitivities(book, market, map)` is the engine with the book's trade PVs as values:
delta and gamma of every trade to any parameter map.
