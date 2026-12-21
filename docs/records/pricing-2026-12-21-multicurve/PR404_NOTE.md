We put together two harder QuantLib 1.44.1 coupled curve examples as a fixture you can test against, whichever solver you prefer. Everything — oracle, Pure tests, Spark scripts, and DuckDB 2.0.1 benchmarks — is on our fork as a single commit rebased onto PR #404 (`d8c26b5938`): https://github.com/dunstanm/legend-lite/tree/spike/quantlib-oracle-multicurve. Happy to share `tools/quantlib-oracle/` on its own.

### Coupled oracle cases and sweeping a bootstrap

In both cases a single bootstrap pass misses the market quotes by basis points:

- **EURIBOR 3M/6M cycle** (`multicurve_tenor_basis`, 30 knots): one pass misses by 7.45 to 42.32 bp; two passes miss by 0.82 to 5.09 bp.
- **USD-collateralised ESTR + ESTR/SOFR basis** (`multicurve_xccy_usd_csa`, 17 knots): one pass misses by 28.10 to 45.30 bp; two passes miss by 0.13 to 0.39 bp.

Repeatedly sweeping a bootstrap of the kind spike 5 built fixes both cases (matching QuantLib within 2.1e-14). Alternating curve by curve cuts the sweep count sharply compared with pillar-time order: 4 sweeps on 3M/6M (5 under wide stress) and 6 sweeps on USD-CSA (7 under wide stress).

Spike 5's actual `qdeltaQuery()` on `d8c26b5938` keeps all off-diagonal entries (`r != c`) and multiplies out the five-factor Neumann series, so it already matches QuantLib's coupled quote deltas on all six scenarios of both cases (max error 1.8e-15 on 3M/6M, 1.8e-15 to 3.6e-15 on USD-CSA).

### Multi-parameter solvers

We also tested a multi-parameter simultaneous solver — the approach QuantLib's `MultiCurve` takes for coupled curves — beside sweeping on these two cases. The same solver shape is also used for least-squares best fits, smoothed curves, and future vol or model calibrations; those other cases are untested here.

#### DuckDB: Pure skinny solver, then wide rows for 100,000 scenarios

Our committed Pure implementation uses a skinny relational table (`(scenario, knot)` rows, 3.5 to 7.0 KB SQL) and works for any knot count. It uses a joint Newton step where the Jacobian is inverted once at the base quotes and reused for every scenario, with one-step Anderson acceleration. On a single market scenario it finishes in **6 to 11 ms** (base inverse setup runs once in 36 to 40 ms on USD-CSA and 112 to 116 ms on 3M/6M). At 100,000 scenarios, however, it slows to **17.46 s** (3M/6M) and **23.40 s** (USD-CSA) on 4 threads because each round expands `(scenario, term)` and `(scenario, i, j)` into tens of millions of rows for `GROUP BY`.

To see what DuckDB can do without that row expansion, we also wrote a wide-row version in hand-written SQL (`bench_reverse_2x2.py`, one row per scenario, all coefficients and the base inverse read from DuckDB tables; not yet built in Pure because wide columns fix the knot count in the query). We timed it on DuckDB 2.0.1 (`projection_pullup` disabled) on the same machine against spike 5's `lean6n` (on `EUR_D + EUR_3M`) and a scalar-column alternating sweep using `lean6n`'s techniques (on both coupled cases), under both `common.py`'s ±7.93 bp shocks (143 unique shapes) and wide stress shocks (−200 to +250 bp parallel, ±150 bp twist, ±60 bp basis; 190,217 unique shapes).

| Problem | Shocks | Solver (DuckDB 2.0.1) | 1 scenario (4T) | 100k (1T) | 100k (4T) | Residual > 1e-10 | Rounds |
|---|---|---|---:|---:|---:|---:|---|
| Uncoupled EUR_D+EUR_3M (23) | ±7.93 bp | Spike 5 `lean6n` (rec / total) | — | 0.84 s / 1.14 s | 0.48 s / 0.73 s | 0 | 23 (81 steps) |
| Uncoupled EUR_D+EUR_3M (23) | ±7.93 bp | Wide-row joint Newton (fix=4 / dyn) | — | 2.06 s / 2.33 s | 1.34 s / 1.47 s | 0 | 4 / 4 to 5 |
| Coupled 3M/6M (30) | ±7.93 bp | Scalar sweep (`c0→c1`, 4 sweeps) | 4.08 s | 5.65 s | 5.16 s | 0 | 4 |
| Coupled 3M/6M (30) | ±7.93 bp | Wide-row joint Newton (dyn) | 0.17 s | 2.28 s | 1.03 s | 0 | 5 |
| Coupled 3M/6M (30) | ±250 bp | Scalar sweep (`c0→c1`, 4 sweeps) | 4.09 s | 5.76 s | 4.87 s | 567 | 4 |
| Coupled 3M/6M (30) | ±250 bp | Scalar sweep (`c0→c1`, 5 sweeps) | 3.92 s | 6.20 s | 5.37 s | 0 | 5 |
| Coupled 3M/6M (30) | ±250 bp | Wide-row joint Newton (dyn) | 0.17 s | 2.96 s | 1.36 s | 0 | 5 to 8 |
| Coupled USD-CSA (17) | ±7.93 bp | Scalar sweep (`c1→c0`, 6 sweeps) | 2.03 s | 4.03 s | 3.38 s | 0 | 6 |
| Coupled USD-CSA (17) | ±7.93 bp | Wide-row joint Newton (dyn) | 0.11 s | 2.57 s | 1.16 s | 0 | 8 to 9 |
| Coupled USD-CSA (17) | ±250 bp | Scalar sweep (`c1→c0`, 6 sweeps) | 2.12 s | 4.12 s | 3.18 s | 7,652 | 6 |
| Coupled USD-CSA (17) | ±250 bp | Scalar sweep (`c1→c0`, 7 sweeps) | 2.13 s | 4.48 s | 3.44 s | 0 | 7 |
| Coupled USD-CSA (17) | ±250 bp | Wide-row joint Newton (dyn) | 0.10 s | 3.75 s | 1.61 s | 0 | 6 to 27 |

*Key:* `c0→c1` / `c1→c0` = curve sweep order; `fix=4` / `dyn` = fixed rounds vs dynamic stopping; `rec / total` = recursions only vs full query; `1T / 4T` = 1 or 4 threads.

On both coupled cases, subtracting one-scenario planning cost makes pure compute at 100,000 close to a tie: ~1.6 to 2.0 s (1T) / ~1.1 to 1.4 s (4T) for the scalar sweep vs ~2.1 to 2.5 s (1T) / ~0.9 to 1.1 s (4T) for joint Newton. In wall time, our sweep pays about 2 s (USD-CSA) and about 4 s (3M/6M) of planning overhead even for one scenario (within run-to-run jitter) because each sweep writes out all 17 to 30 knots inside one statement; that is a limit of our sweep's shape rather than sweeping itself. Under ±250 bp stress, fixed sweeps missed 567 scenarios on 3M/6M (4 sweeps) and 7,652 on USD-CSA (6 sweeps); one extra sweep clears both, narrowly on USD-CSA (worst residual 6.9e-11 against the 1e-10 bar).

On uncoupled `EUR_D + EUR_3M` (all 2.3 million knots within 6.1e-14 of `lean6n`; 3.3e-12 for `fix=4`), **`lean6n` wins clearly** — ~2.0× faster end to end (1.14 s / 0.73 s vs 2.33 s / 1.47 s) and faster on recursions on both 1 and 4 threads, without the ~0.6 to 0.8 s base-inverse set-up.

#### Spark 4.3.0 (proxy for Databricks)

We tested Spark 4.3.0 as a proxy for Databricks, where both approaches face recursion limits: Spark forbids aggregates and windows inside `WITH RECURSIVE` (blocking the skinny Pure solver) and caps recursion at 100 levels by default (blocking one-knot-per-level sweeps, which need 102 to 360 levels). In hand-written Spark SQL, putting one full sweep (in pillar-time order) or one full joint Newton step inside each recursion level stays under the cap and roughly ties: 0.93 s (8 levels) vs 0.81 s (4 to 5 levels) on USD-CSA, and 1.54 s (12 levels) vs 1.21 s (4 levels) on 3M/6M.

**Status:** Single clean commit on `spike/quantlib-oracle-multicurve` rebased onto PR #404 `d8c26b5938` (no `core/src/main` or `snap.py` changes).
