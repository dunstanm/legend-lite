# Calibration

## One engine (`market/calibration.py`)

A fit has three replaceable parts:

| Part | What it is |
| --- | --- |
| a parameter map (`MarketParamMap`) | turns a parameter vector into market rows (a `MarketPatch`) |
| a residual function | prices a market and returns one residual vector per scenario |
| a solver | square Newton, regularised Gauss-Newton, or constrained (augmented Lagrangian, semismooth Newton) |

`MarketFitter.fit` writes the base point into the fit's scenario and one forward-bumped point per parameter into its own
scenario, then calls the residual function once: one pricing query per iteration, however many parameters. It picks the
solver from the problem (constraints, penalties, or a square system). Only the fit's scenario is priced; the market's
other scenarios come back untouched. The engine imports no pricing code: the residual function is the caller's.

A trial point the pricer refuses, or whose residual (at the point or at a bump of it) is not a number, stops the fit with a `CalibrationError`: a
Newton step that leaves the region where the market prices is the fit diverging, and the pricer's refusal alone names
a market row, not the fit. The error names the trial point by parameter id (`e.params`), the pricing run it was
reached on (`e.pricing_run`; the first is the starting point, reported as a fit that could not start), and carries the
pricer's refusal as its cause. It is a `RuntimeError`, as a fit that does not converge is. Any `ValueError` from
pricing the point is read as a refusal (the database's, Python's before a table is loaded, or a row the map could
not write), so a mistake in a residual function that raises one is reported the same way, its cause attached.

LU's singularity test is relative: a pivot is zero below `n * eps *` the smaller of the largest entry of its row and
of its column. An absolute floor refused a well-conditioned Jacobian of small entries and accepted a rank-deficient
one of large entries, whose leftover pivot is rounding; one scale for the whole matrix would refuse a regular system
whose rows or columns differ in scale (a constrained fit's KKT matrix under weights of 1/bp^2). `accumulate_normal_equations` (the Gauss-Newton `H` and `g`, with weights, penalties and
damping) is public, for a solver written outside the module.

Parameters are keyed by name (see [naming](naming.md)); a map composes with others through `CompositeParamMap`.
`maths/solvers.py` is standard-library only (LU, regularised least squares, the constrained quadratic solver, active-set
sensitivities).

## Curves from quotes (`market/curve_builder.py`)

Each quote (deposit, interest-rate swap, overnight-index swap) is expanded into ordinary cashflow rows. The curve's knot
zero rates are a `UniformCurveParamMap`; the residuals are the quotes' PVs over notional from `pricing::cashflowPvs()`.
`calibrate_curve` is that map and that residual handed to the engine, plus the binding rules:

- a calibrated curve reprices its quotes through the same query that prices trades (PT1);
- bindings and curves of other models are left out of the solve and merged back afterwards; a base scenario with a
  conflicting valuation date is refused;
- a term index with no binding is refused: it is never bound to the curve being solved.

A quote is market data with a name (`MD~IR~USD~SOFR-SWAP~5Y`). The result carries `quote_jacobian`,
d(knot)/d(quote) by name: a quote's residual moves with its own rate alone, so one more pricing run of the quotes with
their rates moved gives d(residual)/d(quote) (`own_quote_derivatives`), and `FitResult.input_jacobian` gives the rest.
The builder names only the tables it writes; every other table of the caller's market returns as it came.

The quote's number lives in `MD_QUOTE`, keyed by market and name; the quote object keeps the instrument (dates,
frequencies, index). `quote_rows` writes a set of quotes as one market's rows, `shocked_quote_rows` makes a new market
from it with named quotes moved, and `quotes_from_rows` joins a market's values back onto the quotes by name, which is
what a fit of that market reads. A quote the market holds no row for is refused. A swap quote is named by its rate
(`SOFR-SWAP`, `TERM-3M-SWAP`) when it states its index, since a currency has several.

The fitters that price live in `market/` but are not imported by the package's `__init__`, because the pricing engine
itself imports `market`.

`calibrate_xccy_basis_curve` is the same map with residuals in the collateral currency (`tradePvsInCcy`). Its
quotes are named `MD~IR~<NONCSA><CSA>~XCCY~<tenor>` and it returns the same `quote_jacobian`, checked against
moving a basis quote and fitting again.

The builder solves knot zero rates, a `QUAD_LOCAL` curve's like any other method's. It keeps a curve's other layers in the solve.

## SABR slice fit (`market/sabr_fit.py`)

`fit_sabr_slice` fits `(alpha, rho, nu)` at fixed `beta` on normal-volatility quotes. It is a `SabrSliceParamMap` (the
slice's strikes as `PR_SABR_QUOTE` rows carrying the parameters) and a residual, model vol minus quoted vol, from
`pricing::sabrQuoteVols()`: the base point and every bumped point in one query per iteration, like the curve fits.

## Layered maps and several curves (`market/param_maps.py`, `market/multi_curve.py`)

Maps for uniform, sectioned, free-jump and spread-overlay curves and for vol-clock events. `fit_multi_curve` joins one
map per curve, with each curve's smoothness penalty (a second difference over the pillars' times, so a zero curve
linear in time carries none) and constraints, and hands them to the engine; a test evaluator can
be injected, and one test runs the database road. The result carries the engine's `fit` and a `quote_jacobian` by name
over all the curves, built as the single-curve builder builds its own.
