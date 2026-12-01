# The slice stack, what was left out, and what comes next

## The slices

| Slice | Adds |
| --- | --- |
| 1 | `meta::legend::lite::erf` in the compiler |
| 2a | the Pure rates core: scenarios, curves, bindings, cashflows |
| 2b | naming, calendars, schedules, rolling, the Python runner |
| 2c | named parameters, the sensitivity engine, the curve risk report |
| 2d | fixings and compounded overnight coupons |
| 2e | the calibration engine, solvers, the curve builder, the test oracle |
| 2f | FRAs, cross-currency swaps, FX reporting |
| 2g | curve layers, left-only interpolation, futures, basis swaps |
| 3a | European swaptions and variance time |
| 3b | normal SABR |
| 4a | book, session, scenario risk |
| 4b | layered parameter maps and the multi-curve fit |

## Left out on purpose

- **A Python pricing engine.** The plain-float pricer and the reference option and SABR formulas live only in the
  tests.
- **A second pricing project** for scalar building blocks: they live in `projects/pricing`, which depends on no other
  project.
- **Book ids, excluded-item tables and a diagnostic pass.** A query fails by name (see
  [error handling](architecture/error_handling.md)).

## Prototypes (kept outside this repository)

| Prototype | What it tried | Why it waits |
| --- | --- | --- |
| compiler reverse-mode differentiation (`vjp`) | a source-to-source adjoint tape in the compiler, about 2.6k lines; SQL stayed small for SABR plus Bachelier | it changes core, the native catalog and lowering: its own design and ruling |
| analytic risk | a Python expression graph with symbolic derivatives, priced through protocol trees | a second differentiator outside the compiler, and slower than bumping at 500 swaptions |
| unified fitters | parameter maps with several Jacobian backends | its generic core is the engine of slice 2e; the derivative backends depend on the two above |

## Next

1. **Smaller SQL for swaptions:** the swaption query is still about 600 KB of SQL; staging its remaining repeated
   pieces as the SABR kernel was staged.
2. **Differentiation across the Pure stack:** forward mode, with the direction of each derivative carried as rows like a
   scenario, so it passes through joins, windows and sums. Bumped scenarios stay as the check.
3. **Risk over a backtest:** daily refit, one query for the risk of every day, profit-and-loss explain, hedge rules.
4. **Traced Python:** typed Python functions translated to Pure that calls these building blocks, refused by name where
   Pure cannot express them.
