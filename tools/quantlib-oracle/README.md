# tools/quantlib-oracle: QuantLib's answers for curve sets that must be solved together

**Status: a proposal on a local spike branch. Nothing here is wired into Bazel or CI yet.**

Some curves cannot be built one after another, because each needs the other: a sequential bootstrap has no first
curve. This tool holds two such sets, with QuantLib's answers frozen as data, and a fitter that solves each set as one
SQL statement. It follows `tools/gs-quant-oracle`: a person runs the snap, the answers are committed, and a check
judges against the committed answers without the oracle installed.

## The cases

| Case | The cycle | Source |
|---|---|---|
| `multicurve_tenor_basis` | EURIBOR 3M needs EURIBOR 6M (3M-against-6M basis swaps, 2Y to 10Y) and 6M needs 3M (basis swaps at 6M, 12M, 18M). 30 knots. | QuantLib's own unit test: `test-suite/piecewiseyieldcurve.cpp`, `testMultiCurveTwoPiecewiseYieldCurves` |
| `multicurve_xccy_usd_csa` | ESTR swaps collateralised in USD. The EUR discount curve comes from ESTR-against-SOFR basis swaps, whose EUR leg is projected on the ESTR curve; the ESTR curve comes from OIS discounted on that EUR discount curve. USD is given. 17 knots. | Built here from QuantLib's `ConstNotionalCrossCurrencyBasisSwapRateHelper` and `OISRateHelper`. QuantLib has no unit test of this cycle: its cross-currency tests are given the index curves. |

Each case has three quote scenarios. Curves are log-linear in the discount factor, ACT/360, on 23 October 2025, with
indexed coupons (a term coupon's forward runs over the index's own dates).

## What a case is

`snap.py` turns each instrument into one equation in the knots, and writes the equations as data
(`cases/<case>.json`):

```
sum over the instrument's terms of (c0 + c1 * quote) * exp(sum_j w_j * x_j)  +  k0 + k1 * quote  =  0
```

`x_j` is minus the log of the discount factor at knot `j`. A discount factor between two knots is a weighted sum of
them in the exponent, and a forward rate is a ratio of two discount factors, so a coupon is one exponential of at most
four knots here. The schedules, accruals and known discount factors are QuantLib's, read from its instruments; the
database is given coefficients and solves.

The snap refuses a case whose equations are not zero at QuantLib's knots (they are within 1.4e-14 for every scenario),
so the data is checked against QuantLib before it is written.

## Files

| File | What it is |
|---|---|
| `pins.env`, `requirements.txt` | QuantLib 1.44.1 and Python 3.12. The snap refuses any other. |
| `snap.py` | Builds the cases in QuantLib and writes `cases/`, `answers.jsonl.gz` (carrying both `case_sha256` and `snap_sha256`), and `ledger.tsv`. Supports `--write` and `--check`. A person runs it; CI never does. |
| `snap.sh` | Runs `snap.py` on the checkout's `.venv` (or `QUANTLIB_ORACLE_PYTHON`), refusing a system Python and installing `requirements.txt` at `pins.env`'s versions if off-pin. |
| `BUILD.bazel` | Exports the committed oracle files to `//core:__pkg__`, defines manual `native_binary` `:snap`, and adds `:tools_build_test` + `guards_package()`. |
| `cases/*.json` | Each case's equations and quote scenarios. |
| `answers.jsonl.gz` | QuantLib's knots for each case and scenario, with `case_sha256`, `snap_sha256`, and the pins. |
| `ledger.tsv` | One row per case and scenario with the parity verdict (`PASS` at `1e-12`), equation residual, and digest of `x`. |
| `bootstrap_check.py` | Dependency-free check (Tarjan SCC + repeated knot-by-knot bootstrap sweeps) showing why one pass is insufficient and how many sweeps are needed. |
| `fit_sql.py` | Writes the fitter's SQL statement for a case (Spark's dialect), recursive or with a fixed number of rounds. |
| `check_spark.py`, `check_spark.sh` | Runs the fitter on open-source Spark in Docker and judges it against the answers (checking both `case_sha256` and `snap_sha256`). |

To snap or check: `tools/quantlib-oracle/snap.sh --write` / `--check` (or `bazel run //tools/quantlib-oracle:snap -- --check`). To check on Spark: `tools/quantlib-oracle/check_spark.sh` (needs Docker; QuantLib is not needed).

## Why a single-pass bootstrap is not enough

`python3 tools/quantlib-oracle/bootstrap_check.py` checks the strongly connected components of each case's Jacobian sparsity graph and runs a knot-by-knot 1D Newton bootstrap in pillar-time order across sweeps:

```text
multicurve_tenor_basis: 30 knots; entries by (instrument's curve, knot's curve) [[100, 72], [11, 78]]; above diagonal 72; irreducible blocks: largest 3 knots, 1 block(s) over one knot
   knot-by-knot bootstrap, sweep 1: max|knot - QuantLib| 7.5e-03  (zero-rate error at 10Y about 7.45 bp)
   knot-by-knot bootstrap, sweep 2: max|knot - QuantLib| 8.2e-04  (zero-rate error at 10Y about 0.82 bp)
   knot-by-knot bootstrap, sweep 3: max|knot - QuantLib| 1.3e-05  (zero-rate error at 10Y about 0.01 bp)
   knot-by-knot bootstrap, sweep 10: max|knot - QuantLib| 5.8e-13  (zero-rate error at 10Y about 0.00 bp)
multicurve_xccy_usd_csa: 17 knots; entries by (instrument's curve, knot's curve) [[36, 44], [30, 38]]; above diagonal 44; irreducible blocks: largest 3 knots, 8 block(s) over one knot
   knot-by-knot bootstrap, sweep 1: max|knot - QuantLib| 4.5e-02  (zero-rate error at 10Y about 45.30 bp)
   knot-by-knot bootstrap, sweep 2: max|knot - QuantLib| 2.2e-04  (zero-rate error at 10Y about 0.22 bp)
   knot-by-knot bootstrap, sweep 3: max|knot - QuantLib| 1.3e-06  (zero-rate error at 10Y about 0.00 bp)
   knot-by-knot bootstrap, sweep 6: max|knot - QuantLib| 1.7e-13  (zero-rate error at 10Y about 0.00 bp)
```

A single knot-by-knot pass is wrong by about 7.45 bp (`multicurve_tenor_basis`) and 45.30 bp (`multicurve_xccy_usd_csa`) at 10Y. Repeating the bootstrap converges here in 10 and 6 sweeps.

## The fitter

Newton's method on all the knots of all the curves at once, every scenario in one statement. The state is one row a
scenario with the knots in an array. A round is array arithmetic on that row: the equations and their Jacobian from
the array of terms, then a Gauss-Jordan elimination. So a round has no aggregate, no window and no sort over the
recursion's rows, which Spark refuses inside a recursion (measured on Spark 4.3.0:
`INVALID_RECURSIVE_REFERENCE.PLACE`). The solver's text is about 1,460 characters whatever the number of knots; the
rest of the statement is the case's terms written as literals.

Two forms:

- **recursive:** `WITH RECURSIVE`, each scenario stopping when its last step is under 1e-13.
- **static N:** N rounds written one after another, with no recursion.

Measured on Spark 4.3.0 (Docker, 4 local threads), against QuantLib 1.44.1:

| Case | Form | Rounds | Largest knot difference from QuantLib | Time |
|---|---|---|---|---|
| `multicurve_tenor_basis` | recursive | 4 | 2.7e-14 | 1.2 s |
| `multicurve_tenor_basis` | static 5 | 5 | 2.3e-14 | 2.5 s |
| `multicurve_xccy_usd_csa` | recursive | 4 to 5 | 1.0e-15 | 1.0 s |
| `multicurve_xccy_usd_csa` | static 5 | 5 | 1.0e-15 | 0.7 s |

Differences are in minus the log of the discount factor. All twelve scenario checks pass at a tolerance of 1e-12.

## Why not `ql.MultiCurve` for the cross-currency case

The tenor-basis case is answered by `ql.MultiCurve`, as QuantLib's test does. For the cross-currency case
`ql.MultiCurve` returned curves that do not reprice its own instruments: the EUR discount curve came out near 4.9%
where 1.9% is consistent, and the helper's own swap showed a fair basis of 2.9% against a quote of minus 10 basis
points, while the helper reported no error. The same helper gives 1.9% under an ordinary bootstrap, under a global
bootstrap, and inside `ql.MultiCurve` when the ESTR curve is not itself bootstrapped. The cause was not established;
a coupon value held from an earlier trial curve would explain it.

So this case's answer is found by QuantLib's ordinary bootstraps taken by turns, each curve built given the other
with new helpers every turn, until neither moves by 1e-15. The result is then held to the same test as the other
case: every equation, built from QuantLib's own cash flows, is zero at those knots (within 1.2e-15).

## Limits

- **Not through lite.** The statement is written by `fit_sql.py`, not planned from Pure. Whether Pure's list functions
  inside `recurse` plan to this shape on each dialect is untested.
- **Spark only.** Not run on Databricks or Snowflake. Open-source Spark has the recursion rules Databricks reported
  (no aggregate or window in a step, 100 levels unless raised), so Databricks is expected to accept it. Snowflake is
  reported to refuse a derived table over the recursion's rows, which the recursive form uses; the static form has no
  recursion.
- **Static rounds are capped by Spark's analyzer.** Five rounds resolve under its default limit; six need
  `spark.sql.analyzer.maxIterations` raised (measured). Five reach 1e-15 here.
- **No pivoting.** The elimination divides by the diagonal as it stands. Each instrument is placed on the row of its
  own knot, which keeps the diagonal large here (0.73 at the smallest in the tenor-basis case).
- **As many instruments as knots.** No least-squares fit, no constraints.
- **No quote deltas.**
- **Schedules are QuantLib's.** The equations' coefficients come from QuantLib's instruments, not from schedules
  built in Pure.
- **Not yet wired into CI shards.** `BUILD.bazel` exports the files and builds `:snap` (`tools_build_test`), and
  `guards_package()` covers the package, but no Pure parity test consumes these files yet.
