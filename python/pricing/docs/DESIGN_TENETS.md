# Pricing design tenets

Each tenet binds code that exists in this commit, says what checks it, and says where it does not yet hold.
They sit under the repository's own rules (`AGENTS.md`): *Java orchestrates, the database executes*, no fallbacks,
total knowledge and demand-driven work.

## PT1 One valuation road

Every value is computed by one set of Pure functions in `projects/pricing`, compiled by legend-lite to SQL. There is no
second pricer to keep in step with it.

*Checked by:* `PricingIntegrationTest` (DuckDB, H2, SQLite) and `test_no_raw_sql_or_tools_imports_in_runtime_pricing`, which walks the syntax tree of `python/pricing` and refuses database drivers, `.execute()` calls and imports of the offline tools or the tests.

## PT2 The database computes; the host orchestrates

A value that can differ from row to row is computed by the database.

Python does what is not a valuation: it rolls contract terms into rows (dates, year fractions), loads tables, runs
plans and reads results.

A calibration solver runs in Python, but every residual it sees is priced by the database (PT1).

The SABR slice fit is held to it too: its residuals are `pricing::sabrQuoteVols()`, the kernel the swaption query
uses. The Python copy of the formula lives only in the tests (`python/tests/sabr_ref.py`).

## PT3 Contract rows carry no model

A cashflow row holds adjusted dates, year fractions, currency, collateral (`CSA`) and index. It holds no valuation date,
curve name or model. Models are bound by `MODEL_ID` in binding tables, so several models price the same trades over the
same scenarios in one query, and a trade's rows survive a move of the valuation date or a change of curves.

*Checked by:* the multi-model, multi-CSA case in
`testExactCurvesAntiDuplicationParSwapsMultiModelSharedScenariosAndCsa`.

## PT4 Named refusals, never fallbacks

Missing or invalid data raises `fail('CODE: the row')` in the database, the code first. It never becomes a zero, a NULL that a `SUM` drops, a
default curve or a dropped row. See [error handling](architecture/error_handling.md).

*Checked by:* `testNamedRefusalsWithPositiveBaselineAcrossAllLanes`: each refusal is asserted beside a passing baseline.

## PT5 Keys are unique, and the query says so

A duplicated key would double a value silently, so Pure counts key rows and raises `DUPLICATE_KEY`, whether or not the
database declares a primary key. A cashflow is keyed by `(tradeId, legId, cfIdx)` alone: the same key under another
currency or CSA is still a duplicate.

## PT6 Risk from pricing

No second formula computes risk. A sensitivity is either:

- the same pricing query over bumped copies of the market, each a scenario, run as one batched query; or
- an automatically derived analytic derivative of the pricing code, managed generically, so it needs no maintenance.

Bumping costs one scenario per input, so it does not scale to models with many inputs; the derived derivative is the
road for those. The second road exists for parameters on the priced row (see
[differentiation](architecture/differentiation.md)); it is not ruled, and bumping remains the default.

Either way a sensitivity is to a *named parameter*, through one engine (see [risk](architecture/engines_and_risk.md)).

*Checked by:* `test_zero_coupon_closed_form_dv01_gamma_additivity_and_cross_gamma` against closed forms.

## PT7 Observed and scheduled facts are data

Fixings are rows. A coupon's daily observation schedule is a contract fact, rolled whole; a missing row is refused
whether or not its fixing is known yet. A fixing is read from its fixing time and required from the following day.

## PT8 Tests pin values from outside the code

Expected values come from closed forms worked in the test, not from the code under test.

`python/tests/oracle.py` is a second implementation of the same rules. It catches a translation error between the
rules and the SQL; it cannot catch a wrong rule, so it never replaces a hand-computed pin.

## PT9 SQL size is bounded

The compiled SQL of the main valuation query has a byte ceiling per dialect. A ceiling moves only with a dated note
saying what grew it (`test_multi_dialect_sql_compilation_and_sizes`).

## PT10 Pricers ask for observables

A pricer asks for a discount factor at `(model, scenario, curve, date)`. How a curve is built (layers, interpolation, jumps)
is invisible to it.

The same holds for variance time and volatility: a pricer asks for `W` and a vol, never how the clock or surface is built.

## PT11 One calibration engine

A market object is fitted by describing its parameters (a `MarketParamMap`) and its residuals to one engine
(`MarketFitter`). The engine prices the base point and every bumped point of a step in one query, each bump a scenario.
No fitter has a solve loop of its own. See [calibration](architecture/calibration.md).

*Checked by:* `test_one_run_per_iteration_and_other_scenarios_untouched`, and the 30-pillar fit asserting one pricing run
per iteration.

The SABR slice fit is a parameter map and a residual on the same engine (`market/sabr_fit.py`).

## PT12 Everything has a name

Every market-data value and every model parameter is keyed by one string with regular splits
(`MD~IR~USD~SOFR-SWAP~5Y`, `MM~IR~USD-OIS~ZERO~5Y`), so tables, snapshots, risk reports and Jacobians need no schema
per kind. The role prefix says which side of a model a value is on. See [naming](architecture/naming.md).

The calibration engine refuses a parameter whose id is not a model-parameter name.

## PT13 Curve interpolation is left-only

A discount factor between two knots depends on those two knots and on knots to their left, never on a knot to the
right of its segment's end. With benchmarks at 1, 2, 5, 7, 10 and 15 years, the discount factor at 7.5 years has
risk to 5, 7 and 10 and none to 15. Smoothness comes from the left; no global fit is solved; a symmetric spline is
not offered. The database writes the curve from its knots, so an interpolated value's risk is to every knot it is
written from. See [curves](architecture/curves.md).

*Checked by:* `test_interpolation_is_left_only_a_discount_factor_has_no_risk_to_a_knot_right_of_its_segment`.
