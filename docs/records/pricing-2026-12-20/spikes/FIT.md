# Recursive multi-curve fit and adjoint quote deltas in lite (2026-12-21)

This spike builds on PR #404 head (`d7614f0b68`, local branch `spike/recursive-joint-fit`) using the curve and swap
conventions from PR #96 (`1285bd72e`) plus standard FX-forward and constant-notional cross-currency basis swap
formulas. No product, compiler, dialect, or guard files were changed, and no private branch code was copied.

Every step runs inside the database through `meta::legend::lite::recurse` and named Pure functions: the analytic
Jacobian, preconditioner inversion, iterative fit, intermediate staging (`INSERT INTO ... SELECT`), and adjoint quote
deltas (`J*^T lambda = g`). There are no Java iteration loops and no Java re-insertion of intermediate matrices.

The spike uses linear-in-time zero rates (`LIN_ZERO`) to stay on #108's public interpolation. The same skinny
weight-table shape extends to wider or less-local interpolation stencils (for example, adding a left neighbor weight
read with `lag`) without changing the solver structure or growing SQL with curve size.

Reference data comes from `scripts/fit_ref.py`, cross-checked against PR #96's `CurveFitter` and `MultiCurveFitter`
(`max|dr| = 0.00e+00` on `coupled_3`, `3.47e-17` on `two_curve_10x10`; `max|d_inv| <= 7.36e-16`), and checked against
central finite-difference Jacobians on `global_coupled` (`max|dJ_fd| = 6.03e-10`) and `xccy_4curve_lin`
(`max|dJ_fd| = 9.19e-10`). Runs use DuckDB (arm64 Linux under WSL, 4-core Bazel cap), H2, and SQLite.

## What was built

Five `LIN_ZERO` datasets under `data/`:

- `fit_coupled_3.txt`: PR #96's 3-pillar coupled OIS curve (1Y, 1.5Y, 3Y), 3 scenarios.
- `fit_two_curve_10x10.txt`: 10 OIS and 10 IRS (1Y to 20Y, annual/annual, 5-coupon gaps), 5 scenarios, lower
  triangular (`nnz(U) = 0`).
- `fit_global_coupled.txt`: 10 OIS and 10 IRS with non-zero upper triangle (`nnz(U) = 18`: broken-date 3.5Y OIS,
  10.5Y IRS, and 7Y/20Y blended swaps; `rho(L0^-1 U0) = 0.0259`, `max|U*| = 0.494`), 3 scenarios.
- `fit_two_curve_100x100.txt`: PR #96's 100 OIS and 100 IRS (200 coupled parameters, 0.25Y to 25Y), 4 scenarios.
- `fit_xccy_4curve_lin.txt`: 4-curve USD/EUR cross-currency system (`N = 40`: `USD_OIS`, `USD_3M` annual/semi-annual,
  `EUR_USDCSA` with a 1Y FX forward and 2Y to 20Y semi-annual basis swaps with notional exchanges, and `EUR_3M`
  discounted on `EUR_USDCSA`; `nnz(U) = 54`, `rho(L0^-1 U0) = 0.0076`, `max|U*| = 1.00`), 5 scenarios.

Named Pure functions in `scripts/PricingSpikeFitTest.java`:

- `e::skinnyJac(rates)`: exact analytic Jacobian by chain rule over `cpn_eval`, scattering `k` and `k + 1` terms.
- `e::invertLowerTriFrom(jmat, n)`: 1-window right-looking forward substitution for `L0^-1` (`i >= j`).
- `e::invertFullGJFrom(jmat, n)`: 2-window dense Gauss-Jordan on `[J0 | I]` for `J0^-1`.
- `e::fitCurvesFrozenWithH(h0, cap, tol)` and `e::fitCurvesWithH(h0, cap, tol)`: simplified Newton with a frozen
  starting inverse (`L0^-1` or `J0^-1`), without and with 1-step Anderson acceleration (step weight `gamma` clamped
  to `[-5, 5]`). Because the Jacobian inverse is held fixed at the starting point rather than refactorised each round,
  stressed scenarios take 5 to 14 rounds instead of full Newton's 3 to 5. Each iteration references the recursive
  state once, using a partitioned `lead` window joined to a non-recursive union of flattened coupons and state rows.
- `e::fitCurves(n, cap, tol)`: single self-contained Pure function calling `e::skinnyJac`, `e::invertLowerTriFrom`,
  and `e::fitCurvesWithH` in one query with no staged scratch tables (`{| e::fitCurves(20, 40, 1e-13) }`).
- `e::adjointBackSubLT(n)`: 1-sweep backward substitution on `L*^T` for triangular systems (`U* = 0`), no `J^-1`.
- `e::adjointDefectLT(n, maxSweeps, tol)`: fused defect-correction recursion (`L*^T lambda = g - U*^T lambda`)
  inside one `recurse`, no `J^-1`, no Java loop. Stops in 1 sweep when `U* = 0`.
- `e::adjointFromInvJ(n)`: solves `J*^T lambda = g` by calling `e::invertFullGJFrom` and summing `H^T g` in SQL.

A wide-row unrolled baseline (`wide3 triGJ` and `wide3 fullGJ`, PR #96 style) is also run on `fit_coupled_3` for
comparison.

## Results (DuckDB, 4-core cap)

Every fit converged (`unsolved = 0`). `J*` and `lambda` are evaluated at the database's fitted rates (`tol = 1e-13`),
not the reference file's exact `tol = 1e-14` rates, which accounts for the `1e-14` to `1e-13` `max|dJ|` and adjoint
relative error on the coupled cases.

| Case | Step | SQL chars | Best ms | Accuracy | Notes |
|---|---|---:|---:|---:|---|
| `coupled_3` (`N=3`, 3 scens) | `wide3 triGJ` / `fullGJ` | 5,963 / 11,357 | 6.4 / 10.5 | `max\|dr\| 4.68e-15` | rounds `[2,3,3]` |
| `coupled_3` | `skinnyJac` / `inv(J0)` | 8,672 / 1,632 | 12.6 / 13.9 | `\|MH-I\| 1.73e-18` | `nnz=6` |
| `coupled_3` | `skinnyFit(J0)` / `J0+AA1` | 7,629 / 7,888 | 48.0 / 35.1 | `1.89e-14` / `4.83e-14` | rounds `[3,7,7]` / `[3,5,6]` |
| `10x10` (`N=20`, 5 scens, `U=0`) | `skinnyJac` | 8,672 | 11.0 | `max\|dJ\| 9.99e-16` | `nnz=164` |
| `10x10` | `inv(J0)` / `inv(L0)` | 1,637 / 1,387 | 74.8 / 35.9 | `2.50e-16` / `2.22e-16` | `nnz=164` |
| `10x10` | `skinnyFit(J0)` / `J0+AA1` | 7,629 / 7,888 | 103.5 / 71.8 | `1.53e-13` / `1.41e-13` | `[3,11,9,15,19]` / `[4,8,8,10,11]` |
| `10x10` | `skinnyFit(L0)` / `L0+AA1` | 7,629 / 7,888 | 113.5 / 78.7 | `1.53e-13` / `1.41e-13` | `[3,11,9,15,19]` / `[4,8,8,10,11]` |
| `10x10` | `adjointBackSubLT` / `adjointDefectLT` | 1,145 / 3,185 | 25.4 / 51.6 | rel `2.52e-15` | 1 sweep each, no `J^-1` |
| `10x10` | single call `e::fitCurves(20, 40, 1e-13)` | 18,380 | 607.0 | `1.41e-13` | unstaged, `[4,8,8,10,11]` |
| `global_coupled` (`N=20`, 3 scens, `nnz(U)=18`) | `skinnyJac` | 8,672 | 10.6 | `max\|dJ\| 1.20e-13` | `nnz=183`, `max\|U*\| 0.494` |
| `global_coupled` | `inv(J0)` / `inv(L0)` | 1,637 / 1,387 | 50.8 / 36.7 | `4.44e-16` | `nnz=202` / `165` |
| `global_coupled` | `skinnyFit(J0)` / `J0+AA1` | 7,629 / 7,888 | 82.6 / 55.6 | `7.17e-14` / `2.30e-14` | `[5,11,14]` / `[5,9,10]` |
| `global_coupled` | `skinnyFit(L0)` / `L0+AA1` | 7,629 / 7,888 | 95.7 / 82.2 | `1.26e-13` / `3.32e-14` | `[9,16,15]` / `[8,14,14]` |
| `global_coupled` | `adjointDefectLT` / `adjointFromInvJ` | 3,185 / 1,839 | 508.7 / 60.8 | rel `9.92e-14` / `9.91e-14` | 10 sweeps in DB / `inv(J*)` |
| `100x100` (`N=200`, 4 scens, `U=0`) | `skinnyJac` / `inv(L0)` | 8,672 / 1,389 | 18.3 / 518.6 | `\|MH-I\| 4.44e-16` | `nnz=3,896` |
| `100x100` | `skinnyFit(L0)` / `L0+AA1` | 7,629 / 7,888 | 163.7 / 132.7 | `1.36e-13` / `1.23e-13` | `[4,13,17,14]` / `[4,10,13,11]` |
| `100x100` | `adjointBackSubLT` | 1,146 | 230.5 | rel `1.18e-14` | 1 sweep, no `J^-1` |
| `xccy_4curve_lin` (`N=40`, 5 scens, `nnz(U)=54`) | `skinnyJac` | 8,672 | 9.6 | `max\|dJ\| 4.52e-14` | `nnz=493`, `max\|U*\| 1.00` |
| `xccy_4curve_lin` | `inv(J0)` / `inv(L0)` | 1,637 / 1,387 | 141.0 / 79.2 | `4.44e-16` | `nnz=602` / `548` |
| `xccy_4curve_lin` | `skinnyFit(J0)` / `J0+AA1` | 7,629 / 7,888 | 93.3 / 74.4 | `1.04e-13` / `7.84e-14` | `[5,9,9,7,12]` / `[5,8,7,6,9]` |
| `xccy_4curve_lin` | `skinnyFit(L0)` / `L0+AA1` | 7,629 / 7,888 | 120.5 / 101.7 | `1.04e-13` / `9.23e-14` | `[7,9,12,8,16]` / `[7,8,11,7,13]` |
| `xccy_4curve_lin` | `adjointDefectLT` / `adjointFromInvJ` | 3,185 / 1,839 | 787.3 / 153.0 | rel `4.30e-14` / `4.31e-14` | 8 sweeps in DB / `inv(J*)` |
| `xccy_4curve_lin` | single call `e::fitCurves(40, 40, 1e-13)` | 18,380 | 1,372.2 | `9.23e-14` | unstaged, `[7,8,11,7,13]` |

Other dialects (Stage A, `fit_coupled_3`):

- H2 runs non-recursive `skinnyJac` (13,298 chars, 88.7 ms, `nnz = 6`). Every `WITH RECURSIVE` query is refused
  because lite emits `WITH RECURSIVE __WALK0 AS (...)` without the column list H2 requires.
- SQLite runs non-recursive `skinnyJac` (9,322 chars, 3.1 ms, `nnz = 6`). Every `WITH RECURSIVE` query is refused
  with `circular reference: __WALK0`.

## What it showed

- SQL size stays constant across curve size and instrument mix. `e::skinnyJac` is 8,672 chars, `e::fitCurvesFrozenWithH`
  is 7,629 chars, and `e::fitCurvesWithH` is 7,888 chars from `N = 3` (1 curve) through `N = 40` (4-curve USD/EUR XCCY
  with mismatched annual/semi-annual frequencies) up to `N = 200` (100 OIS and 100 IRS). By contrast, unrolled
  `wide3 fullGJ` is already 11,357 chars at `N = 3`.
- Staging the preconditioner matters far more than query-level barriers. The single self-contained Pure function
  `e::fitCurves` works end to end without staging, but takes 607 ms on `10x10` versus ~126 ms staged (`11.0 + 35.9 +
  78.7`), and 1,372 ms on `xccy_4curve_lin` versus ~191 ms staged (`9.6 + 79.2 + 101.7`), because DuckDB recomputes
  the unstaged nested `WITH RECURSIVE` preconditioner inside the outer loop.
- Anderson acceleration (`m = 1`, weight clamped to `[-5, 5]`) adds 259 chars and reduces stressed-scenario rounds
  across every tested system (for example, `10x10` `INVERTED` drops 19 to 11, `100x100` `STEEPENER` drops 17 to 13,
  and `xccy_4curve_lin` `GLOBAL_STEEP` drops 12 to 9 with `J0` and 16 to 13 with `L0`).
- On `N = 40` two-way coupled XCCY (`nnz(U) = 54`), `L0^-1` is faster end to end for calibration (`79.2 + 101.7 =
  180.9 ms` against `141.0 + 74.4 = 215.4 ms` for `J0^-1`), because `inv(L0)` avoids pivoting and ignores `U0`.
- All adjoint quote-delta solves run in one Pure query with no Java loop. On triangular systems (`U* = 0`), 1-sweep
  `e::adjointBackSubLT` avoids `J^-1` (25.4 ms at `N = 20`, 230.5 ms at `N = 200`). When `U* != 0`, fused in-DB
  `e::adjointDefectLT` also avoids `J^-1` and reaches `rel <= 9.9e-14`, but at `N = 20` and `N = 40` the `inv(J*)`
  transpose matvec `e::adjointFromInvJ` is 5 to 8 times faster (60.8 ms vs 508.7 ms; 153.0 ms vs 787.3 ms).

## Notes on lite

- H2 refuses `WITH RECURSIVE` queries because lite omits the column list H2 requires after the CTE name.
- SQLite refuses `WITH RECURSIVE` queries with `circular reference: __WALK0`.
- Unstaged nested `WITH RECURSIVE` expressions are recomputed on every outer iteration (5x to 7x slowdown above).
- Relation tuple parameters in Pure functions default to `[0..1]` columns unless marked `[1]`; declaring
  `Relation<(k:Integer[1], ...)>` avoids spurious multiplicity errors in arithmetic expressions.
- Multi-statement Pure function bodies require a trailing `;` on the last statement as well.
- `groupBy` and window `->max()` return `[0..1]`, so downstream arithmetic needs `->toOne()`.
- Join keys on the right-hand table must be renamed (`uk`, `ucurve`, `dk`, `li`, `lj`, `uj`, `ti`) to avoid duplicate
  column errors.
- Multi-column sorting uses `->sort([~i->ascending(), ~j->ascending()])`.

## Running it

Copy `scripts/PricingSpikeFitTest.java` into `core/src/test/java/com/legend/integration/`, `data/fit_*.txt` into
`core/src/test/resources/pricing-spike/`, and add a `pricing_spike_fit_test` `junit_test` target to `core/BUILD.bazel`
following `spikes/README.md` (`memory_mb = 4096`, `size = "enormous"`, `-Dspike.dir=core/src/test/resources/pricing-spike`,
`data = glob(["src/test/resources/pricing-spike/*.txt"])`, `select = ["--select-class=com.legend.integration.PricingSpikeFitTest"]`,
`runtime_deps = [":drivers"]`, `deps = _TS_EWMA_FORMS_DEPS`). Then run:

```bash
bazel test //core:pricing_spike_fit_test --test_output=streamed
```
