# Risk

## Named parameters (`market/params.py`, `market/param_maps.py`)

A market value that can be moved is a named parameter (see [naming](naming.md)). A *parameter map* knows which rows of
the market its parameters are written in; nothing outside the map does. Risk and calibration move parameters by name
and never name a market table, so a new kind of parameter needs a map and nothing else.

A map that shifts what the market already holds is a `ParamShifter`: it lists its `param_ids` and returns the rows for
a scenario with given parameters shifted (a `MarketPatch`). `CurveZeroRateMap` is the first: the knot zero rates of the
market's curves, `MP_<CURVE>_ZERO.<tenor>`, one name covering that knot in every model so models are compared over the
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
