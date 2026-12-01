# Differentiation

**Not ruled.** `meta::legend::lite::vjp` and `diff` are a language feature the owner has not ruled on (register row
S438). Everything on this page is a prototype until then.

## The language feature (`meta::legend::lite::vjp`, `diff`)

| Call | Gives |
| --- | --- |
| `diff({x \| expr}, point)` | the derivative of a one-argument expression at a point |
| `rel->vjp(~value: r \| expr, ~[columns])` | the relation with `value` and one `d_<column>` per named input column |
| `rel->vjp(~value: r \| expr, ~[columns], ~seed)` | the same, each derivative multiplied by a seed column, so two stages chain |

The compiler rewrites the expression when the query is planned (`ReverseModeAd`): the expression is recorded once as a
tape, shared pieces are staged as columns so each is written once, and the derivative is the reverse sweep over the
tape. The database computes every value; Java rearranges the program and computes nothing (the fold rule).

- A user function is differentiated through its body: no derivative is declared for it.
- A branch keeps its guard on the way forward and on the way back, so an untaken arm is never evaluated.
- The SQL grows by a fixed amount per level of nesting, where the plain value written as an `extend` grows about
  tenfold per level (see the notebook).

What it does not do: differentiate through a join, a window or an aggregate in one call. `vjp` is to the columns of
the row the expression reads; crossing rows is a gather before it and a sum of seeded derivatives after it.

*Checked by:* `ReverseModeAdTest`, `VjpSqlTest`, `VjpIntegrationTest`.

## In the engines

Tenet PT6 allows two sources of a sensitivity. Both now have a place in the same two engines, and the results have
the same shape whichever is used.

| Engine | Bumped scenarios | Derived derivative |
| --- | --- | --- |
| calibration (`MarketFitter.fit`) | `residuals`: the base point and one bumped scenario per parameter, one query | `derivative`: the base scenario alone, residuals with their Jacobian from the one query |
| risk | `run_sensitivities`: two moved scenarios per direction | `sensitivities_from_gradients`: one scenario, deltas as weights over the derived gradient |

The first user is the SABR slice: `pricing::sabrQuoteVolGrads()` is `vjp` over `pricing::sabrNormalVol`, the kernel
that prices, and `fit_sabr_slice_result(jacobian="derived")` fits with it. The default stays `"bumped"`.

What is covered is a parameter that sits on the priced row. Risk to curve knots goes through joins and sums and is
not derived yet; second derivatives are not derived.

Measured (review of 2026-12-03): the derived SABR query is about 100 KB of SQL against 13 KB for the value, and it
grows with the number of parameters differentiated (about 310 KB for all seven inputs). On one small slice bumping
is quicker (a seven-quote fit: 0.25 s bumped, 0.70 s derived); the two break even near 10,000 quotes, and at 100,000
the derived pass is about twice as fast. Its run time does not grow with the number of parameters.

*Checked by:* `test_derived_derivatives_fit_and_risk_match_bumped_scenarios`.
