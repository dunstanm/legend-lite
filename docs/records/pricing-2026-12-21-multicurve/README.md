# Multi-curve QuantLib oracle and Pure fitter experiment (2026-12-21)

Record for Parts A, B1, B2–B4 (side-by-side comparison of Approach 1 flat-1D list full Newton and Approach 2 pure
relational skinny solver), B5 (Databricks and Snowflake SQL planning + Spark 4.3 Docker execution), and B6 (analytic
quote deltas verified against QuantLib 1.44.1 `1e-6` central bumps) on local branch `spike/quantlib-oracle-multicurve`
(rebased onto upstream PR #404 head `d8c26b5938`). No product code under `core/src/main` or `tools/quantlib-oracle/snap.py` was
changed, no guard ceiling or pin was raised, and nothing was pushed or posted.

## 1. Contents (squashed on upstream PR #404 `d8c26b5938`)

- Part A — `tools/quantlib-oracle/`: QuantLib 1.44.1 coupled multi-curve oracle (`snap.py`, `snap.sh`,
  `BUILD.bazel`, `snap_sha256` staleness check in `snap.py` and `check_spark.py`, `ledger.tsv`, `bootstrap_check.py`,
  `fit_sql.py`, `check_spark.sh`, `requirements.txt`, `README.md`).
- Part B1 — `core/src/test/java/com/legend/integration/PricingSpikeListProbeTest.java`: 38 probes across DuckDB,
  Databricks, and Snowflake (`B1_01`–`B1_38`).
- Parts B2–B6 — `core/src/test/java/com/legend/integration/PricingSpikeMultiCurveTest.java`, `core/BUILD.bazel` target
  `pricing_spike_multicurve_test`, `tools/quantlib-oracle/deltas_ref.json`, `bump_deltas.py`: side-by-side comparison
  of Approach 1 (flat-1D list Newton) and Approach 2 (pure relational skinny solver), plus analytic quote deltas
  verified against QuantLib 1.44.1 `1e-6` central bumps.
- Part B5 — `docs/records/pricing-2026-12-21-multicurve/sql/` and `check_lite_spark.py`: Databricks and Snowflake
  planned SQL dumps (including `->plus()` vs `->fold()` and Spark 4 native `VARIANT` checks on Spark 4.3.0 Docker).
- Swept-bootstrap and risk comparison — `sweep_vs_joint_spark.py`, `triangular_deltas_check.py`,
  `global_lsq_check.py`, and this record.

## 2. B1 probe table (38 probes: DuckDB executed, Databricks and Snowflake planned)

All 38 probes run in `bazel test //core:pricing_spike_list_probe_test --test_output=streamed` (2.8 s).

| Probe | DuckDB | Databricks (plan) | Snowflake (plan) | Shape |
|---|---|---|---|---|
| `B1_01_map_col` | PASS (159c) | PLANNED (214c) | REFUSED (`fold` unknown type) | `map` over Float list column |
| `B1_02_filter_col` | PASS (156c) | PLANNED (211c) | REFUSED (`fold` unknown type) | `filter` over Float list column |
| `B1_03_fold_col_scalar` | PASS (122c) | PLANNED (183c) | REFUSED (`fold` unknown type) | `fold` over Float list column (scalar acc) |
| `B1_04_zip_lists` | PASS (317c) | REFUSED (`list_zip`: `arrays_zip names its fields`) | REFUSED (`fold` unknown type) | `zip` of two Float lists |
| `B1_05_range_at_dot` | PASS (490c) | PLANNED (963c) | REFUSED (`fold` unknown type) | `range + at` dot product (`zip` workaround) |
| `B1_06_range_at_sum` | PASS (311c) | PLANNED (666c) | REFUSED (`fold` unknown type) | `range(0, 3) + at(k)` |
| `B1_07_at_index_zero_vs_one` | PASS (22c) | PLANNED (24c) | PLANNED (59c) | literal list `->at(1)` indexing |
| `B1_08_struct_list_class` | PASS (698c) | PLANNED (967c) | REFUSED (`fold` unknown type) | list of Pure class instances mapped and folded |
| `B1_09_struct_list_json_table` | PASS (1,225c) | PLANNED (1,547c) | REFUSED (`fold` unknown type) | list of JSON structs from static table mapped and folded |
| `B1_10_matrix_list_fold_let` | REFUSED (`len(DOUBLE)`) | REFUSED (`fold` unknown type) | REFUSED (`fold` unknown type) | 2x2 Gauss-Jordan `fold` over `[[Float]]` (with `let`s) |
| `B1_11_matrix_list_fold_nolet` | REFUSED (`len(DOUBLE)`) | REFUSED (`fold` unknown type) | REFUSED (`fold` unknown type) | 2x2 Gauss-Jordan `fold` over `[[Float]]` (no `let`s) |
| `B1_12_matrix_lit_fold` | REFUSED (`Collection element must have a multiplicity [1], found [3]`) | same | same | literal `[[Float]]` nested list |
| `B1_13_recurse_map_filter_fold` | REFUSED (`+(DOUBLE[], DOUBLE)`) | REFUSED (`fold` unknown type) | REFUSED (`fold` unknown type) | `recurse` updating Float list |
| `B1_14_recurse_range_at` | REFUSED (`+(DOUBLE, DOUBLE[])`) | REFUSED (`fold` unknown type) | REFUSED (`fold` unknown type) | `recurse` with `range + at + fold` |
| `B1_15_recurse_struct_terms` | REFUSED (`*(DOUBLE, DOUBLE[])`) | PLANNED (1,614c) | REFUSED (`fold` unknown type) | `recurse` evaluating JSON struct terms |
| `B1_16_recurse_matrix_gj` | REFUSED (`fold body is not decomposable and the accumulator is scalar`) | REFUSED (`fold` unknown type) | REFUSED (`fold` unknown type) | `recurse` running 2x2 Gauss-Jordan `fold` |
| `B1_17_static2_map_fold` | REFUSED (`MULTIPLICITY-STAMP INVARIANT VIOLATED`) | same | same | static 2-step list chain without `distinct()` |
| `B1_18_static2_struct_terms` | REFUSED (`MULTIPLICITY-STAMP INVARIANT VIOLATED`) | same | same | static 2-step JSON struct terms without `distinct()` |
| `B1_19_static2_matrix_gj` | REFUSED (`MULTIPLICITY-STAMP INVARIANT VIOLATED`) | same | same | static 2-step 2x2 `[[Float]]` without `distinct()` |
| `B1_20_fold_lit_float` | PASS (91c) | PLANNED (138c) | REFUSED (`fold` unknown type) | `fold` over literal Float list |
| `B1_21_list_plus_col` | PASS (93c) | PLANNED (154c) | PLANNED (269c) | `->plus()` over Float list column |
| `B1_22_max_list_col` | PASS (112c) | PLANNED (128c) | PLANNED (134c) | `->max()` over Float list column |
| `B1_23_range_at_plus_dot` | PASS (461c) | PLANNED (934c) | PLANNED (1,849c) | `range + at` dot product with `->plus()` |
| `B1_24_struct_list_json_plus` | PASS (1,196c) | PLANNED (1,518c) | PLANNED (1,995c) | JSON struct terms mapped and summed with `->plus()` |
| `B1_25_flat_matrix_fold_2x2` | PASS (10,616c) | PLANNED (14,894c) | REFUSED (`fold` unknown type) | 2x2 Gauss-Jordan `fold` over flat 1D Float list |
| `B1_26_flat_matrix_col_fold` | PASS (10,645c) | PLANNED (14,931c) | REFUSED (`fold` unknown type) | same over row projection |
| `B1_27_recurse_flat_list_plus` | REFUSED (`+(DOUBLE[], DOUBLE)`) | PLANNED (554c) | PLANNED (511c) | `recurse` with list column + `->plus()` |
| `B1_28_static2_list_distinct` | REFUSED (`+(DOUBLE[], DOUBLE)`) | PLANNED (549c) | PLANNED (493c) | static 2-step list with `->distinct()` + `->plus()` |
| `B1_29_static2_flat_matrix_gj` | PASS (88,082c) | PLANNED (140,882c) | PLANNED (326,967c) | unrolled 2-pivot flat 1D Gauss-Jordan (no `fold`) |
| `B1_30_flat_matrix_fold_int` | PASS (9,804c) | PLANNED (13,922c) | REFUSED (`fold` unknown type) | 2x2 Gauss-Jordan `fold` over flat 1D list (`if` row index) |
| `B1_31_static2_flat_matrix_int` | PASS (74,278c) | PLANNED (124,358c) | PLANNED (276,507c) | unrolled 2-pivot flat 1D Gauss-Jordan (`if` row index) |
| `B1_32_static2_toVariant` | PASS (344c) | PLANNED (444c) | PLANNED (809c) | static 2-step list carried via `->toVariant()` (no `distinct()`) |
| `B1_33_recurse_toVariant_gj` | PASS (3,154c) | PLANNED (5,069c) | PLANNED (6,200c) | `recurse` carrying flat 1D matrix as `Variant` (1 GJ pivot/step, no `fold`) |
| `B1_34_static5_single_fold` | PASS (11,805c) | PLANNED (17,351c) | REFUSED (`fold` unknown type) | `range(0, 5)->fold` running 2x2 flat-1D GJ inside one project |
| `B1_38_recurse_toVariant_full_gj` | PASS (3,315c) | PLANNED (4,646c) | PLANNED (8,849c) | `recurse` carrying flat 1D matrix as `Variant` (full 2x2 GJ `fold`/step) |
| `B1_35a_stage_barrier_nodist` | PASS (846c) | PLANNED (1,363c) | PLANNED (4,031c) | 2-stage project reading `toVariant` list twice (no `distinct()`) |
| `B1_35b_stage_barrier_dist` | PASS (606c) | PLANNED (1,116c) | PLANNED (2,034c) | 2-stage project reading `toVariant` list twice (with `distinct()`) |
| `B1_36_rel_static_gj_3x3` | PASS (4,409c) | PLANNED (5,531c) | PLANNED (5,402c) | 3x3 relational static Gauss-Jordan (3 chained CTEs, no `recurse`/lists/`fold`) |
| `B1_37_rel_recurse_gj_3x3` | PASS (1,055c) | PLANNED (1,322c) | PLANNED (1,388c) | 3x3 relational `recurse` Gauss-Jordan (no lists/`fold`) |

### Key B1 findings and workarounds

- **`->toVariant()` fixes both list-chaining bugs on DuckDB, Databricks, and Snowflake:** `B1_32`, `B1_33`, and `B1_38`
  bypass both `ONE-STAMP/LIST-SHAPE` (`B1_17`–`B1_19`) and DuckDB's `+(DOUBLE[], DOUBLE)` binder error (`B1_13`–`B1_15`,
  `B1_27`, `B1_28`). Adding `->distinct()` between stages (`B1_35b` vs `B1_35a`) prevents stage fusion and cuts SQL
  size roughly in half on Snowflake (`4,031c` → `2,034c`).
- **`->plus()` vs `->fold()` trade-off across Databricks and Snowflake:**
  - On **Databricks**, `->plus()` lowers to `(SELECT SUM(__e) FROM explode(...))` inside `transform(...)`, which
    Spark 4.3 refuses with `UNSUPPORTED_SUBQUERY_EXPRESSION_CATEGORY.HIGHER_ORDER_FUNCTION`. Replacing `->plus()` with
    `->fold({e, a | $a + $e}, 0.0)` eliminates every `explode(` subquery (`explode=0` on all 6 list SQL files;
    `aggregate=18/2/20`).
  - On **Snowflake**, `->plus()` lowers cleanly to native `REDUCE(...)` (`explode=0, FLATTEN=0, REDUCE=4` in the
    initial `->plus()` SQL pass), while `->fold(...)` inside the larger list queries triggers
    `DialectCapability: a fold of unknown type reached Snowflake` (same as bare `B1_01`–`B1_20`, `B1_25`, `B1_26`,
    `B1_30`, `B1_34`). `UnqualifyPivotArgs.java:75` drops `FoldCall.type()` when reconstructing `FoldCall` (not edited).
- **Spark 4.3 refuses `SELECT DISTINCT` over `VARIANT`:** `list_static5` (with `->fold`) cleared the subquery error on
  Spark 4.3, hit `spark.sql.analyzer.maxIterations=100` under default config, and with `maxIterations=500` failed with
  `UNSUPPORTED_FEATURE.SET_OPERATION_ON_VARIANT_TYPE` on column `x`.
- **Databricks `zip` refusal:** `list_zip reached Databricks: arrays_zip names its fields` (`B1_04`). Workaround:
  `range(0, n)->map(k | xs->at($k) * ys->at($k))` (`B1_05`, `B1_23`).
- **Nested `[[Float]]` refused everywhere:** literal `[[...]]` rejected by Pure (`B1_12`); JSON `[[Float]]` loses
  inner element type (`B1_10`, `B1_11`, `B1_16`). Flat 1D indexing `r * (N + 1) + c` avoids this.
- **Wide-row unrolling blows up SQL:** 2 unrolled flat-1D pivots (`B1_29`, `B1_31`) already emit `74–88 KB` on DuckDB,
  `124–141 KB` on Databricks, and `277–327 KB` on Snowflake.

## 3. Side-by-side DuckDB results (Approaches 1 and 2 + Part B6 quote deltas)

Target: `bazel test //core:pricing_spike_multicurve_test --test_output=streamed` — **PASSED in 35.2 s** (3 passed,
2 `@Disabled` skipped, 0 failed; no edits to `core/src/main`).

### Approach 2 — Pure relational skinny solver (`approach2RelationalParity`)

Zero lists, zero `fold`. Normalized tables (`terms`, `term_w`, `eqs`, `scen_q`, `seed_x`, `gvec`, optional staged
`h0` and `fitted_x`), exact analytic `J0`, relational Gauss-Jordan `H0`, and simplified Newton with 1-step Anderson
acceleration clamped to `[-5, 5]`.

| Case | Driver | Scenario | Rounds | Done | max\|x - QuantLib\| | Run (ms) | Compile (ms) | SQL (chars) |
|---|---|---|---:|---:|---:|---:|---:|---:|
| `multicurve_tenor_basis` (N=30, 459 terms) | `STAGE_H0` (`invertFullGJ(evalJac0(), 30)`) | — | — | — | — | 405.4 | — | 3,001 |
| `multicurve_tenor_basis` | `rel_recursive_staged` | `QUANTLIB_TEST` | 5 | 1 | `1.216e-14` | 50.3 | 66.0 | 3,491 |
| `multicurve_tenor_basis` | `rel_recursive_staged` | `STEEP_WIDE_BASIS` | 6 | 1 | `1.843e-14` | 50.3 | 66.0 | 3,491 |
| `multicurve_tenor_basis` | `rel_recursive_staged` | `INVERTED_TIGHT_BASIS` | 6 | 1 | `1.044e-14` | 50.3 | 66.0 | 3,491 |
| `multicurve_tenor_basis` | `rel_recursive_single` (no staging) | `QUANTLIB_TEST` | 5 | 1 | `1.216e-14` | 337.2 | 78.3 | 7,018 |
| `multicurve_tenor_basis` | `rel_recursive_single` | `STEEP_WIDE_BASIS` | 6 | 1 | `1.843e-14` | 337.2 | 78.3 | 7,018 |
| `multicurve_tenor_basis` | `rel_recursive_single` | `INVERTED_TIGHT_BASIS` | 6 | 1 | `1.044e-14` | 337.2 | 78.3 | 7,018 |
| `multicurve_tenor_basis` | `rel_static12_staged` | `QUANTLIB_TEST` | 5 | 1 | `3.136e-14` | 117.7 | 4,747.8 | 32,434 |
| `multicurve_tenor_basis` | `rel_static12_staged` | `STEEP_WIDE_BASIS` | 6 | 1 | `7.022e-15` | 117.7 | 4,747.8 | 32,434 |
| `multicurve_tenor_basis` | `rel_static12_staged` | `INVERTED_TIGHT_BASIS` | 6 | 1 | `1.293e-14` | 117.7 | 4,747.8 | 32,434 |
| `multicurve_xccy_usd_csa` (N=17, 378 terms) | `STAGE_H0` (`invertFullGJ(evalJac0(), 17)`) | — | — | — | — | 59.7 | — | 3,001 |
| `multicurve_xccy_usd_csa` | `rel_recursive_staged` | `BASE` | 10 | 1 | `3.247e-15` | 21.1 | 20.2 | 3,491 |
| `multicurve_xccy_usd_csa` | `rel_recursive_staged` | `WIDE_BASIS_STEEP` | 10 | 1 | `1.638e-15` | 21.1 | 20.2 | 3,491 |
| `multicurve_xccy_usd_csa` | `rel_recursive_staged` | `POSITIVE_BASIS_INVERTED` | 8 | 1 | `1.776e-15` | 21.1 | 20.2 | 3,491 |
| `multicurve_xccy_usd_csa` | `rel_recursive_single` | `BASE` | 10 | 1 | `3.164e-15` | 248.4 | 39.4 | 7,018 |
| `multicurve_xccy_usd_csa` | `rel_recursive_single` | `WIDE_BASIS_STEEP` | 10 | 1 | `1.429e-15` | 248.4 | 39.4 | 7,018 |
| `multicurve_xccy_usd_csa` | `rel_recursive_single` | `POSITIVE_BASIS_INVERTED` | 8 | 1 | `2.720e-15` | 248.4 | 39.4 | 7,018 |
| `multicurve_xccy_usd_csa` | `rel_static12_staged` | `BASE` | 10 | 1 | `2.026e-15` | 97.8 | 4,312.7 | 32,434 |
| `multicurve_xccy_usd_csa` | `rel_static12_staged` | `WIDE_BASIS_STEEP` | 10 | 1 | `8.882e-16` | 97.8 | 4,312.7 | 32,434 |
| `multicurve_xccy_usd_csa` | `rel_static12_staged` | `POSITIVE_BASIS_INVERTED` | 8 | 1 | `6.106e-16` | 97.8 | 4,312.7 | 32,434 |

Non-convergence check (500% quote on `multicurve_xccy_usd_csa`):
- `rel_recursive_staged`: `rounds=40 done=0` (PASS — did not report converged)
- `rel_static12_staged`: `rounds=12 done=0` (PASS — did not report converged)

### Part B6 — Analytic quote deltas `dx/dQ = -J^-1 * df/dQ` (`approach2QuoteDeltasParity`)

Reference: `tools/quantlib-oracle/deltas_ref.json` generated by `bump_deltas.py` through unmodified `snap.py` builders
(QuantLib 1.44.1, central finite difference `h = 1e-6`, except `h = 2e-6` recorded in `h_overrides` on
`multicurve_xccy_usd_csa` `WIDE_BASIS_STEEP` quote `0` where `snap.xccy_usd_csa` oscillated past 100 turns at `1e-6`).
Max forward-vs-central difference across all 6 scenarios was `4.19e-05` to `4.71e-05`.

| Case | Scenario | N | Entries | Worst rel (`\|ref\| > 1e-3`) | Worst rel (`\|ref\| > 1e-6`) | Worst abs | Run (ms) | SQL (chars) |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| `multicurve_tenor_basis` | `QUANTLIB_TEST` | 30 | 900 | `2.405e-07` | `2.405e-07` | `5.251e-10` | 51.9 | 3,658 |
| `multicurve_tenor_basis` | `STEEP_WIDE_BASIS` | 30 | 900 | `7.056e-08` | `5.873e-07` | `5.450e-10` | 61.2 | 3,658 |
| `multicurve_tenor_basis` | `INVERTED_TIGHT_BASIS` | 30 | 900 | `1.703e-07` | `1.703e-07` | `6.573e-10` | 71.9 | 3,658 |
| `multicurve_xccy_usd_csa` | `BASE` | 17 | 289 | `2.940e-07` | `1.027e-04` | `6.328e-10` | 36.3 | 3,658 |
| `multicurve_xccy_usd_csa` | `WIDE_BASIS_STEEP` | 17 | 289 | `5.696e-08` | `4.394e-05` | `6.500e-10` | 35.1 | 3,658 |
| `multicurve_xccy_usd_csa` | `POSITIVE_BASIS_INVERTED` | 17 | 289 | `1.511e-07` | `4.173e-07` | `7.682e-10` | 33.6 | 3,658 |

Why `worst_rel(|ref| > 1e-6)` is `1.03e-04` on `xccy BASE` and `4.39e-05` on `WIDE_BASIS_STEEP`: those two worst
entries have `|ref| = 1.396e-6` (`k=17, q=0`) and `1.304e-6` (`k=14, q=9`), where `snap.py`'s `1e-15` alternating
bootstrap tolerance divided by `2 * 1e-6` contributes `~5e-10` absolute noise (matching the observed `worst_abs` of
`5.25e-10` to `7.68e-10` across all 3,567 entries). On all entries with `|ref| > 1e-3`, worst relative error is
`5.70e-08` to `2.94e-07`.

### Approach 1 — Row-wise flat-1D list full Newton (`@Disabled` in unfiltered test)

| Case | Driver | Result on DuckDB | SQL (chars) | Compile (ms) |
|---|---|---|---:|---:|
| `multicurve_tenor_basis` (N=30) | `list_recursive_pivot` (1st version, `ev` inline in `m0`) | OOM at 28.1 GiB after 43.7 s | 41,283 | 337.4 |
| `multicurve_tenor_basis` (N=30) | `list_recursive_pivot` (`ev` split into `phase == 0`) | Timed out / killed at >60 s | 29,822 | 332.6 |
| `multicurve_tenor_basis` / `xccy` | `list_static5` | **Not executed on DuckDB** (planned only) | — | — |

## 4. Design comparison and recommendation

| Criterion | Approach 1 (flat-1D list Newton via lite) | Approach 2 (pure relational skinny via lite) | Wide-row unrolled (`B1_29`/`B1_31`) | Hand-written Spark SQL (`fit_sql.py`) |
|---|---|---|---|---|
| DuckDB runtime (N=30 + N=17) | OOM / >60 s | **21–50 ms staged**, 248–337 ms single, **34–72 ms quote deltas** | Not built (2 pivots already 74–88 KB) | N/A (Spark dialect) |
| DuckDB accuracy (`max\|x-QL\|`) | Did not finish on DuckDB | **`6.1e-16` to `3.1e-14`** (all 6 scenarios PASS) | — | — |
| Quote deltas vs QuantLib `1e-6` bumps | Not built | **All 3,567 entries `<= 7.7e-10` abs, `<= 2.9e-7` rel (`\|ref\| > 1e-3`)** | — | Not built |
| SQL length (independent of N) | 41 KB pivot / 206 KB static5 / 343 KB fold | **3.0–3.5 KB staged**, **7.0 KB single**, **3.7 KB quote deltas**, 32–43 KB static12 | O(N³+) blow-up | ~3.5 KB recursive / ~12 KB static 5 |
| Databricks / Snowflake planning | DBX: all 3 planned; SF: planned with `->plus()`, refused with `->fold()` | **All 5 planned on both DBX and SF (3.9–43.5 KB)** | Blows up (`B1_31` = 277 KB for 2 pivots) | Native Spark |
| Spark 4.3 Docker execution | `explode=0` with `->fold()`, then `maxIterations=100` / `SET_OPERATION_ON_VARIANT_TYPE` | Refused (`WITH RECURSIVE` forbids agg/window; `static12` >60 s Catalyst hang) | Not tested | **12/12 PASS <= `2.7e-14` (0.7–2.5 s)** |

For **DuckDB and Snowflake-shaped engines**, Approach 2 (`rel_recursive_staged` / `rel_recursive_single` +
`rel_quote_deltas`) is the clear choice: small SQL (3.5–7.0 KB), fast solve (21–50 ms staged), machine-precision knots,
and exact analytic quote deltas in 34–72 ms. For **Spark/Databricks**, row-wise arrays remain required because
`WITH RECURSIVE` forbids aggregates and windows (`SQLSTATE 42836`), and running lite-generated Databricks SQL on Spark
needs: (a) lowering `->plus()` to `aggregate(...)` instead of `(SELECT SUM(__e) FROM explode(...))`, (b) avoiding
`SELECT DISTINCT` over `VARIANT` columns, and (c) keeping SQL compact enough for Spark's ANTLR parser and Catalyst
`maxIterations=100`.

## 5. Warehouse SQL results (Part B5)

Saved under `docs/records/pricing-2026-12-21-multicurve/sql/` (`{databricks,snowflake}__{case}__{driver}.sql`).

### Planned SQL sizes (after `->plus()` → `->fold()` change on Approach 1 and adding `rel_quote_deltas`)

| Driver | Databricks (chars) | Snowflake (chars) | Notes |
|---|---:|---:|---|
| `rel_h0_stage` | 3,908 | 4,019 | Identical across N=17 and N=30 |
| `rel_recursive_staged` | 4,525 | 4,568 | Identical across N=17 and N=30 |
| `rel_recursive_single` | 9,137 | 9,119 | Identical across N=17 and N=30 |
| `rel_static12_staged` | 42,492 | 43,489 | Identical across N=17 and N=30 |
| `rel_quote_deltas` | 4,872 | 4,834 | Identical across N=17 and N=30 |
| `list_recursive_pivot` (`->fold`) | 41,269 (`explode=0, aggregate=2`) | REFUSED (`fold` unknown type) | Previous `->plus()` version planned on SF at 57,075c (`REDUCE=4, explode=0`) |
| `list_recursive_fold` (`->fold`) | 343,222 (`explode=0, aggregate=18`) | REFUSED (`fold` unknown type) | — |
| `list_static5` (`->fold`) | 205,549 (`explode=0, aggregate=20`) | REFUSED (`fold` unknown type) | Previous `->plus()` version planned on SF at 538,071c (`REDUCE=70, explode=0`) |

### Spark 4.3.0 Docker execution (`check_lite_spark.py` on Databricks-dialect SQL)

| Driver | Pass | Spark 4.3.0 result |
|---|---|---|
| `rel_h0_stage`, `rel_recursive_staged`, `rel_recursive_single` | `->plus()` pass (default heap), verbatim & `PATCHED(MAX_REC_LVL=45)` | REFUSED: `[INVALID_RECURSIVE_REFERENCE.PLACE]` (`SQLSTATE 42836`) |
| `rel_static12_staged` | default heap | REFUSED: `java.lang.OutOfMemoryError: Java heap space` in Catalyst (`TreeNode.<init>`) |
| `rel_static12_staged` | `--driver-memory 2g` | Hung >60 s in Catalyst (killed) |
| `list_recursive_pivot` (`->plus`) | verbatim / `PATCHED(MAX_REC_LVL=45)` | ANTLR `OutOfMemoryError` verbatim; `UNSUPPORTED_SUBQUERY_EXPRESSION_CATEGORY.HIGHER_ORDER_FUNCTION` (`SQLSTATE 0A000`) when patched |
| `list_static5` (`->plus`) | verbatim | `UNSUPPORTED_SUBQUERY_EXPRESSION_CATEGORY.HIGHER_ORDER_FUNCTION` (`SQLSTATE 0A000`) |
| `list_recursive_fold` (`->fold`, native `VARIANT`) | `--driver-memory 2g` | Hung >120 s in Spark ANTLR parser (killed) |
| `list_recursive_pivot` (`->fold`, native `VARIANT`) | `--driver-memory 2g` | Hung >90 s in Spark ANTLR parser (killed) |
| `list_static5` (`->fold`, native `VARIANT`) | `--driver-memory 2g`, default `maxIterations` | REFUSED: `Max iterations (100) reached for batch Resolution, please set 'spark.sql.analyzer.maxIterations' to a larger value.` |
| `list_static5` (`->fold`, native `VARIANT`) | `--driver-memory 2g`, `maxIterations=500` | REFUSED: `[UNSUPPORTED_FEATURE.SET_OPERATION_ON_VARIANT_TYPE] Cannot have VARIANT type columns in a set operation (INTERSECT, EXCEPT, etc.), but the type of column \`x\` is "VARIANT".` (`SQLSTATE 0A000`) |

Snowflake SQL was planned and saved; it was **not** executed against a live Snowflake warehouse.

## 6. Commands run

```bash
# Part A
tools/quantlib-oracle/snap.sh --check
tools/quantlib-oracle/check_spark.sh
python3 tools/quantlib-oracle/bootstrap_check.py

# Part B1 & B2-B4 & B6 (unfiltered parity tests)
bazel test //core:pricing_spike_list_probe_test --test_output=streamed
bazel test //core:pricing_spike_multicurve_test --test_output=streamed

# Part B6 reference deltas (unmodified snap.py)
.venv/bin/python docs/records/pricing-2026-12-21-multicurve/bump_deltas.py

# Swept bootstrap vs joint Newton (Spark 4.3 Docker), triangular deltas, and GlobalBootstrap 11->5
docker run --rm \
  -v "$PWD/tools/quantlib-oracle":/oracle:ro \
  -v "$PWD/docs/records/pricing-2026-12-21-multicurve":/rec:ro \
  apache/spark:latest /opt/spark/bin/spark-submit /rec/sweep_vs_joint_spark.py
python3 docs/records/pricing-2026-12-21-multicurve/triangular_deltas_check.py
.venv/bin/python docs/records/pricing-2026-12-21-multicurve/global_lsq_check.py

# Part B5 (plan + dump SQL, then Spark 4.3 Docker checks)
bazel test //core:pricing_spike_multicurve_test --test_filter=planWarehouseDialects \
  --jvmopt=-Ddump.sql.dir="$PWD/docs/records/pricing-2026-12-21-multicurve/sql" \
  --strategy=TestRunner=local --test_timeout=60 --test_output=errors
docker run --rm -e ONLY_DRIVERS=list_static5 \
  -v "$PWD/tools/quantlib-oracle":/oracle:ro \
  -v "$PWD/docs/records/pricing-2026-12-21-multicurve":/rec:ro \
  apache/spark:latest /opt/spark/bin/spark-submit --driver-memory 2g /rec/check_lite_spark.py
docker run --rm -e ONLY_DRIVERS=list_static5 \
  -v "$PWD/tools/quantlib-oracle":/oracle:ro \
  -v "$PWD/docs/records/pricing-2026-12-21-multicurve":/rec:ro \
  apache/spark:latest /opt/spark/bin/spark-submit --driver-memory 2g --conf spark.sql.analyzer.maxIterations=500 /rec/check_lite_spark.py
docker run --rm -e ONLY_DRIVERS=rel_static12_staged \
  -v "$PWD/tools/quantlib-oracle":/oracle:ro \
  -v "$PWD/docs/records/pricing-2026-12-21-multicurve":/rec:ro \
  apache/spark:latest /opt/spark/bin/spark-submit --driver-memory 2g /rec/check_lite_spark.py

# Guards
bazel test //tools/guards/... --test_output=errors
```

## 7. Not done / unmeasured

- **Snowflake live execution:** planned only; no Snowflake warehouse credentials in this environment.
- **DuckDB execution of `list_static5`:** planned only (`@Disabled` in `PricingSpikeMultiCurveTest`).
- **Quote deltas on Spark 4.3:** `rel_quote_deltas` uses `e::invertFullGJ` (relational `WITH RECURSIVE` with windows),
  so it shares the `SQLSTATE 42836` refusal measured on `rel_h0_stage` (planned on Databricks at 4,872c, not executed).
- **QuantLib `GlobalBootstrap` internal stopping/scaling:** `global_lsq_check.py` observed `ssq = 99.41 bp^2` from
  QuantLib 1.44.1 vs `51.82 bp^2` from Gauss-Newton on the same `MakeOIS` residuals; the C++ internals were not
  inspected here.
- **No product code under `core/src/main` or `tools/quantlib-oracle/snap.py` was modified.**

## 8. Swept bootstrap vs joint Newton, triangular deltas, and GlobalBootstrap 11→5

### Spark 4.3.0: swept 1D bootstrap vs joint Newton (`sweep_vs_joint_spark.py`)

| Case | Solver | Status | Levels | Best of 2 (ms) | SQL (chars) | Worst `max\|x - QuantLib\|` (bp at 10Y) |
|---|---|---|---:|---:|---:|---|
| `multicurve_tenor_basis` (N=30) | `joint_recursive` | PASS | 4 | 1,214 | 46,379 | `1.42e-14`–`2.72e-14` (`0.00 bp`) |
| `multicurve_tenor_basis` | `s1_1knot_cap100` | REFUSED | 100 cap | — | 46,480 | `RECURSION_LEVEL_LIMIT_EXCEEDED` (`SQLSTATE 42836`) |
| `multicurve_tenor_basis` | `s1_1knot_cap1000` | PASS | 330–360 | 47,776 | 46,482 | `1.62e-14`–`2.87e-14` (`0.00 bp`) |
| `multicurve_tenor_basis` | `s2_1sweep_rec` | PASS | 12 | 1,539 | 46,262 | `1.63e-14`–`2.13e-14` (`0.00 bp`) |
| `multicurve_tenor_basis` | `s2_static1` (1 sweep) | DIFF | 1 | 172 | 46,117 | `7.45e-03`–`4.23e-02` (`7.45`–`42.32 bp`) |
| `multicurve_tenor_basis` | `s2_static2` (2 sweeps) | DIFF | 2 | 209 | 47,056 | `8.18e-04`–`5.09e-03` (`0.82`–`5.09 bp`) |
| `multicurve_xccy_usd_csa` (N=17) | `joint_recursive` | PASS | 4–5 | 813 | 36,617 | `5.00e-16`–`1.04e-15` (`0.00 bp`) |
| `multicurve_xccy_usd_csa` | `s1_1knot_cap100` | REFUSED | 100 cap | — | 36,666 | `RECURSION_LEVEL_LIMIT_EXCEEDED` (`SQLSTATE 42836`) |
| `multicurve_xccy_usd_csa` | `s1_1knot_cap1000` | PASS | 102–119 | 13,753 | 36,668 | `8.99e-15`–`5.70e-14` (`0.00 bp`) |
| `multicurve_xccy_usd_csa` | `s2_1sweep_rec` | PASS | 8 | 927 | 36,448 | `8.05e-16`–`1.86e-15` (`0.00 bp`) |
| `multicurve_xccy_usd_csa` | `s2_static1` (1 sweep) | DIFF | 1 | 130 | 36,303 | `2.81e-02`–`4.53e-02` (`28.10`–`45.30 bp`) |
| `multicurve_xccy_usd_csa` | `s2_static2` (2 sweeps) | DIFF | 2 | 149 | 37,242 | `1.33e-04`–`3.88e-04` (`0.13`–`0.39 bp`) |

Takeaway: sweeping **does** fit both log-linear cases accurately in SQL if a full sweep runs inside each recursion
level (`s2_1sweep_rec`: 8–12 levels, `927–1,539 ms`, no `N×N` matrix). One knot per recursion level (`s1_1knot`) hits
the 100-level cap on both cases and is 17×–39× slower at `cap=1000`. One or two sweeps remain wrong by basis points.

### Triangular-Jacobian quote-delta error across all 4 knot orderings (`triangular_deltas_check.py`)

Analytic `dx/dQ = -J^-1 * (df/dQ)` cross-checked against `deltas_ref.json` (`< 1e-8` abs across all 6 scenarios).
`ZEROED_BIG` counts entries with `|dx_true/dQ| > 1e-2` that the triangular inverse sets to `0.0`. `PAR_ERR` is the
relative error in the 1 bp parallel shift (sum across all quotes) at the 10Y knot of curve 0 and curve 1.

| Case | Scenario | Ordering | Max abs err | `ZEROED_BIG` | 10Y par err c0 | 10Y par err c1 | Worst `(k, q, tri, true)` |
|---|---|---|---:|---:|---:|---:|---|
| `multicurve_tenor_basis` | `QUANTLIB_TEST` | `pillar_time_c0_first` | `1.082e+01` | 20 | `3894.54%` | `0.00%` | `(18, 29, 0.0, 10.8213)` |
| `multicurve_tenor_basis` | `QUANTLIB_TEST` | `pillar_time_c1_first` | `1.010e+00` | 13 | `0.00%` | `0.07%` | `(21, 9, -0.0, -1.0104)` |
| `multicurve_tenor_basis` | `QUANTLIB_TEST` | `curve0_then_curve1` | `1.082e+01` | 46 | `4289.54%` | `0.10%` | `(18, 29, 0.0, 10.8213)` |
| `multicurve_tenor_basis` | `QUANTLIB_TEST` | `curve1_then_curve0` | `1.010e+00` | 21 | `0.00%` | `0.12%` | `(21, 9, -0.0, -1.0104)` |
| `multicurve_tenor_basis` | `STEEP_WIDE_BASIS` | `pillar_time_c0_first` | `1.078e+01` | 20 | `3942.49%` | `0.00%` | `(18, 29, 0.0, 10.7817)` |
| `multicurve_tenor_basis` | `STEEP_WIDE_BASIS` | `pillar_time_c1_first` | `1.011e+00` | 13 | `0.00%` | `0.04%` | `(21, 9, -0.0, -1.0108)` |
| `multicurve_tenor_basis` | `STEEP_WIDE_BASIS` | `curve0_then_curve1` | `1.078e+01` | 46 | `4317.40%` | `0.10%` | `(18, 29, 0.0, 10.7817)` |
| `multicurve_tenor_basis` | `STEEP_WIDE_BASIS` | `curve1_then_curve0` | `1.011e+00` | 21 | `0.00%` | `0.09%` | `(21, 9, -0.0, -1.0108)` |
| `multicurve_tenor_basis` | `INVERTED_TIGHT_BASIS` | `pillar_time_c0_first` | `1.083e+01` | 20 | `3880.72%` | `0.00%` | `(18, 29, 0.0, 10.83)` |
| `multicurve_tenor_basis` | `INVERTED_TIGHT_BASIS` | `pillar_time_c1_first` | `1.008e+00` | 13 | `0.00%` | `0.07%` | `(21, 9, -0.0, -1.0075)` |
| `multicurve_tenor_basis` | `INVERTED_TIGHT_BASIS` | `curve0_then_curve1` | `1.083e+01` | 46 | `4287.26%` | `0.10%` | `(18, 29, 0.0, 10.83)` |
| `multicurve_tenor_basis` | `INVERTED_TIGHT_BASIS` | `curve1_then_curve0` | `1.008e+00` | 21 | `0.00%` | `0.13%` | `(21, 9, -0.0, -1.0075)` |
| `multicurve_xccy_usd_csa` | `BASE` | `pillar_time_c0_first` | `1.082e+01` | 8 | `45.58%` | `0.51%` | `(8, 16, 0.0, 10.8244)` |
| `multicurve_xccy_usd_csa` | `BASE` | `pillar_time_c1_first` | `3.995e-02` | 3 | `0.34%` | `0.69%` | `(17, 7, -0.0, 0.04)` |
| `multicurve_xccy_usd_csa` | `BASE` | `curve0_then_curve1` | `1.082e+01` | 29 | `49.81%` | `0.56%` | `(8, 16, 0.0, 10.8244)` |
| `multicurve_xccy_usd_csa` | `BASE` | `curve1_then_curve0` | `3.995e-02` | 5 | `0.56%` | `1.12%` | `(17, 7, -0.0, 0.04)` |
| `multicurve_xccy_usd_csa` | `WIDE_BASIS_STEEP` | `pillar_time_c0_first` | `1.084e+01` | 8 | `45.89%` | `1.16%` | `(8, 16, 0.0, 10.8355)` |
| `multicurve_xccy_usd_csa` | `WIDE_BASIS_STEEP` | `pillar_time_c1_first` | `9.137e-02` | 5 | `0.78%` | `1.55%` | `(8, 7, 10.9935, 11.0849)` |
| `multicurve_xccy_usd_csa` | `WIDE_BASIS_STEEP` | `curve0_then_curve1` | `1.084e+01` | 36 | `50.11%` | `1.27%` | `(8, 16, 0.0, 10.8355)` |
| `multicurve_xccy_usd_csa` | `WIDE_BASIS_STEEP` | `curve1_then_curve0` | `9.137e-02` | 13 | `1.27%` | `2.53%` | `(8, 7, 10.9935, 11.0849)` |
| `multicurve_xccy_usd_csa` | `POSITIVE_BASIS_INVERTED` | `pillar_time_c0_first` | `1.080e+01` | 8 | `44.61%` | `0.73%` | `(8, 16, 0.0, 10.8016)` |
| `multicurve_xccy_usd_csa` | `POSITIVE_BASIS_INVERTED` | `pillar_time_c1_first` | `5.734e-02` | 4 | `0.49%` | `0.99%` | `(17, 7, -0.0, -0.0573)` |
| `multicurve_xccy_usd_csa` | `POSITIVE_BASIS_INVERTED` | `curve0_then_curve1` | `1.080e+01` | 29 | `49.11%` | `0.81%` | `(8, 16, 0.0, 10.8016)` |
| `multicurve_xccy_usd_csa` | `POSITIVE_BASIS_INVERTED` | `curve1_then_curve0` | `5.734e-02` | 7 | `0.81%` | `1.64%` | `(17, 7, -0.0, -0.0573)` |

### Overdetermined curve fit (`global_lsq_check.py`, QuantLib 1.44.1 `GlobalBootstrap` 11→5)

11 ESTR OIS instruments (`3M..10Y`) fit to 5 log-linear discount knots (`6M, 1Y, 2Y, 5Y, 10Y`). There is no 1-to-1
swept bootstrap. QuantLib's `GlobalPiecewiseLogLinearDiscount` returned residuals
`[8.75, -0.71, 2.62, 2.17, 1.92, -0.54, 1.92, 1.15, -1.15, 0.64, 0.23]` bp (`sum sq = 99.41 bp^2`). Gauss-Newton
`(J^T J)^-1 J^T r` on the exact same QuantLib `MakeOIS` residuals reached
`[4.78, -4.69, -0.21, -0.09, 0.71, -1.22, 1.41, 0.73, -1.52, 0.27, -0.15]` bp (`sum sq = 51.82 bp^2`,
`max|x_GN - x_QL| = 3.741e-04`).

## 9. Follow-up verification (DuckDB 2.0.1 at 100,000 quote sets & spike 5 `qdeltaQuery()` check)

### Spike 5 `qdeltaQuery()` correction

Section 8's triangular-Jacobian table measures a strictly lower-triangular inverse. Spike 5's actual `qdeltaQuery()`
on `d8c26b5938` (`PricingSpikeCurveTest.java:372`) filters `r != c` (keeping all off-diagonal entries) and computes
the 32-term Euler product `(I + M)(I + M^2)(I + M^4)(I + M^8)(I + M^16)` with `M = -D^-1 (J - D)`. Evaluated on all
six scenarios of both coupled oracle cases, that formula already matches QuantLib's coupled quote deltas:

- `multicurve_tenor_basis`: `||M^32||_inf <= 1.9e-21`, max `|dx/dQ|` error `1.8e-15`.
- `multicurve_xccy_usd_csa`: `||M^32||_inf <= 3.8e-30`, max `|dx/dQ|` error `1.8e-15` to `3.6e-15`.

### DuckDB `v2.0.1` at 100,000 quote sets (`bench_duckdb_100k.py`, bracketed AC-power run with `lean6n`)

Command (offline with cached DuckDB 2.0.1, `SET disabled_optimizers = 'projection_pullup'`, run back-to-back on AC power):

```bash
uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-20/spikes/scripts/curve_speed/bench.py lean6n 100000 1 3
uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-20/spikes/scripts/curve_speed/bench.py lean6n 100000 4 3
uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-21-multicurve/bench_duckdb_100k.py
uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-20/spikes/scripts/curve_speed/bench.py lean6n 100000 1 1
uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-20/spikes/scripts/curve_speed/bench.py lean6n 100000 4 1
```

No problem data is written into the SQL in `bench_duckdb_100k.py`: every equation coefficient, weight, and the base
Jacobian inverse (computed once inside DuckDB in `36–39 ms` USD-CSA, `107–108 ms` 3M/6M) are read from DuckDB tables.
Measured on the same machine, mains power, with `lean6n` rerun before and after (`1.15 s` / `0.72 s` start,
`1.26 s` / `0.80 s` end, ~10% drift).
Same-machine `lean6n` start (23 uncoupled knots, 23 rounds / 81 Newton steps, best of 3): `1.15 s` (1T, cpu `1.15 s`) /
`0.72 s` (4T, cpu `1.94 s`) total; recursions only (`__let15` + `__let18`): `0.86 s` (1T, `~10.6 ms`/step) /
`0.49 s` (4T, `~6.0 ms`/step).

| Case | Dist | Solver (100,000 quote sets) | 1T | 4T | QL err (`sid 0..2`) | Max res | Bad / 100k | Rounds / iters |
|---|---|---|---:|---:|---:|---:|---:|---|
| `multicurve_tenor_basis` | `neema_8bp` | `wide_joint_h0_db` (dyn, hand-written) | `2.41 s` | `1.03 s` | `1.10e-14` | `1.19e-14` | 0 | `5` |
| `multicurve_tenor_basis` | `neema_8bp` | `wide_joint_h0_db` (fix=7, hand-written) | `2.99 s` | `1.28 s` | `1.09e-14` | `9.10e-15` | 0 | `7` |
| `multicurve_tenor_basis` | `neema_8bp` | `swept_lean6n` (`W=12`, array-indexed) | `54.36 s` | `22.75 s` | `1.26e-14` | `7.33e-15` | 0 | `360` (420 steps) |
| `multicurve_tenor_basis` | `neema_8bp` | `rel_skinny` (committed Pure) | — | `17.46 s` | `1.28e-14` | `1.78e-14` | 0 | `5` |
| `multicurve_tenor_basis` | `stress_250bp` | `wide_joint_h0_db` (dyn, hand-written) | `3.02 s` | `1.32 s` | `1.24e-14` | `3.18e-14` | 0 | `5/6.3/8` |
| `multicurve_tenor_basis` | `stress_250bp` | `swept_lean6n` (`W=12`, array-indexed) | `53.79 s` | `23.51 s` | `2.13e-14` | `3.62e-12` | 0 | `360` (420 steps) |
| `multicurve_tenor_basis` | `stress_250bp` | `rel_skinny` (committed Pure) | — | `22.07 s` | `1.03e-14` | `2.84e-14` | 0 | `5/6.3/8` |
| `multicurve_xccy_usd_csa` | `neema_8bp` | `wide_joint_h0_db` (dyn, hand-written) | `2.72 s` | `1.33 s` | `2.39e-15` | `3.18e-14` | 0 | `8/8.9/9` |
| `multicurve_xccy_usd_csa` | `neema_8bp` | `wide_joint_h0_db` (fix=10, hand-written) | `2.91 s` | `1.36 s` | `1.80e-15` | `1.67e-15` | 0 | `10` |
| `multicurve_xccy_usd_csa` | `neema_8bp` | `swept_lean6n` (`W=8`, array-indexed) | `29.62 s` | `12.15 s` | `1.97e-15` | `1.78e-15` | 0 | `136` (170 steps) |
| `multicurve_xccy_usd_csa` | `neema_8bp` | `rel_skinny` (committed Pure) | — | `23.40 s` | `3.83e-15` | `3.24e-14` | 0 | `8/8.9/9` |
| `multicurve_xccy_usd_csa` | `stress_250bp` | `wide_joint_h0_db` (dyn, hand-written) | `4.04 s` | `1.83 s` | `7.24e-15` | `6.71e-13` | 0 | `6/12.1/27` |
| `multicurve_xccy_usd_csa` | `stress_250bp` | `swept_lean6n` (`W=8`, array-indexed) | `31.13 s` | `12.14 s` | `1.97e-15` | `1.16e-10` | 10 | `136` (170 steps) |
| `multicurve_xccy_usd_csa` | `stress_250bp` | `swept_lean6n` (`W=9`, array-indexed) | `32.11 s` | `12.88 s` | `1.29e-15` | `4.48e-12` | 0 | `153` (187 steps) |
| `multicurve_xccy_usd_csa` | `stress_250bp` | `rel_skinny` (committed Pure) | — | `28.69 s` | `7.63e-15` | `6.79e-13` | 0 | `6/12.1/27` |

Our table-joined `swept_lean6n` SQL runs at `~129 ms`/step (3M/6M, 420 steps) and `~174 ms`/step (USD-CSA, 170 steps)
on 1 thread because of its wide table join and array indexing — not comparable to `lean6n`'s `~10.6 ms`/step. Scaling
`lean6n`'s rate to our step counts gives roughly `~4.5 s` / `~2.5 s` for 3M/6M (where `wide_joint_h0_db` at
`2.41 s` / `1.03 s` is `~2×` ahead) and `~1.8 s` / `~1.0 s` for USD-CSA (where the scaled sweep is ahead by `~1.3×`
to `1.5×`, though it is a lower bound since our coupled equations have up to 60–82 terms vs `lean6n`'s 7–20).
On `stress_250bp` USD-CSA, 8 sweeps leave 10 scenarios at residual `1.16e-10` and a 9th sweep clears all 10 (`4.48e-12`).

## 10. Exact 2×2 reverse benchmark (`bench_reverse_2x2.py`, zero scaling estimates)

Command (from repo root, offline with cached DuckDB 2.0.1, mains power, `projection_pullup` disabled, no problem data
written into SQL):

```bash
uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-21-multicurve/bench_reverse_2x2.py
```

`lean6n` bracket (best of 3 start, single run end): `1.141 s` (`0.842 s` rec) / `0.726 s` (`0.478 s` rec) start →
`1.149 s` (`0.843 s` rec) / `0.720 s` (`0.486 s` rec) end (< 1% drift). Base Jacobian inverse computed once inside
DuckDB at `sid = 0`: `634 ms` (EUR_D + EUR_3M, central diff + Gauss-Jordan), `112–116 ms` (3M/6M), `36–40 ms` (USD-CSA).

### Reverse Test #2 — `wide_joint_h0_db` on Neema's exact uncoupled `EUR_D + EUR_3M` (23 knots, 100,000 quote sets)

All 2,300,000 knots verified against `lean6n`'s `knots_out`:

| Solver | 1T | 4T | Max `\|diff\|` vs `lean6n` | Bad / 2.3M | Rounds |
|---|---:|---:|---:|---:|---|
| `lean6n` (rec / total) | `0.84 s` / `1.14 s` | `0.48 s` / `0.73 s` | reference | 0 | 23 (81 steps) |
| `wide_joint_h0_db` (fix=4, hand-written) | `2.06 s` | `1.34 s` | `3.33e-12` | 0 | 4 |
| `wide_joint_h0_db` (dyn, hand-written) | `2.33 s` | `1.47 s` | `6.12e-14` | 0 | 4–5 |
| `wide_joint_h0_db` (fix=5, hand-written) | `2.46 s` | `1.49 s` | `4.17e-14` | 0 | 5 |

### Reverse Test #1 — Neema-style scalar-column alternating sweep vs `wide_joint_h0_db` on both coupled cases

`swept_scalar` uses pure scalar columns (no array indexing), 1-row DB table coefficients, live-term separation per
knot, curve-alternating order (`c0→c1` on 3M/6M, `c1→c0` on USD-CSA), 3 steps on sweep 1 and 1 step per sweep in
`WITH RECURSIVE`.

| Case | Shocks | Solver (DuckDB 2.0.1) | `S=1` (4T) | `100k` (1T) | `100k` (4T) | QL err | Max res | Bad / 100k |
|---|---|---|---:|---:|---:|---:|---:|---:|
| `multicurve_tenor_basis` | `neema_8bp` | `swept_scalar` (`c0→c1`, `W=4`) | `4.08 s` | `5.65 s` | `5.16 s` | `1.37e-14` | `7.22e-15` | 0 |
| `multicurve_tenor_basis` | `neema_8bp` | `wide_joint_h0_db` (dyn, 5 rds) | `0.17 s` | `2.28 s` | `1.03 s` | `1.10e-14` | `1.19e-14` | 0 |
| `multicurve_tenor_basis` | `stress_250bp` | `swept_scalar` (`c0→c1`, `W=4`) | `4.09 s` | `5.76 s` | `4.87 s` | `2.05e-14` | `2.35e-10` | 567 |
| `multicurve_tenor_basis` | `stress_250bp` | `swept_scalar` (`c0→c1`, `W=5`) | `3.92 s` | `6.20 s` | `5.37 s` | `1.29e-14` | `1.42e-14` | 0 |
| `multicurve_tenor_basis` | `stress_250bp` | `wide_joint_h0_db` (dyn, 5–8 rds) | `0.17 s` | `2.96 s` | `1.36 s` | `1.24e-14` | `3.18e-14` | 0 |
| `multicurve_xccy_usd_csa` | `neema_8bp` | `swept_scalar` (`c1→c0`, `W=6`) | `2.03 s` | `4.03 s` | `3.38 s` | `2.69e-15` | `3.28e-15` | 0 |
| `multicurve_xccy_usd_csa` | `neema_8bp` | `wide_joint_h0_db` (dyn, 8–9 rds) | `0.11 s` | `2.57 s` | `1.16 s` | `2.39e-15` | `3.18e-14` | 0 |
| `multicurve_xccy_usd_csa` | `stress_250bp` | `swept_scalar` (`c1→c0`, `W=6`) | `2.12 s` | `4.12 s` | `3.18 s` | `1.99e-13` | `1.77e-09` | 7,652 |
| `multicurve_xccy_usd_csa` | `stress_250bp` | `swept_scalar` (`c1→c0`, `W=7`) | `2.13 s` | `4.48 s` | `3.44 s` | `4.44e-15` | `6.87e-11` | 0 |
| `multicurve_xccy_usd_csa` | `stress_250bp` | `wide_joint_h0_db` (dyn, 6–27 rds) | `0.10 s` | `3.75 s` | `1.61 s` | `7.24e-15` | `6.71e-13` | 0 |

On uncoupled curves, `lean6n` wins clearly (`2.8×–3.1×` on recursions, `2.0×` total). On coupled curves, hand-written
`wide_joint_h0_db` wins wall time in every row (`1.2×–2.5×` on 1T, `2.1×–5.0×` on 4T, `19×–24×` at `S=1` due to
`2–4 s` planning overhead from unrolling 17–30 coupled knots per sweep). Subtracting `S=1` planning cost makes pure
compute at 100,000 close to a tie: `~1.6–2.0 s` (1T) / `~1.1–1.4 s` (4T) for `swept_scalar` vs `~2.1–2.5 s` (1T) /
`~0.9–1.1 s` (4T) for `wide_joint_h0_db`.


