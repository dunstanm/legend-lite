# Pricing spikes in lite: can it be built for real? (2026-12-21)

The brief (the user, 2026-12-21, signing off both pricing pages): "go straight to the spikes to actually see if this
can be built for real". Each spike writes a pricing method in lite's Pure, plans it through lite and runs the SQL lite
writes, then checks every number against QuantLib 1.44.1 or an independent re-implementation. This is spike code: it
reports and asserts nothing, and none of it is for `main`. It is a running record; results are added as each spike ends.

## What the spikes found so far

| Spike | What lite priced | Exact? | Speed (DuckDB 2.0.1, 4 cores) |
|---|---|---|---|
| 1A. Tree: American put, CRR | 100 strikes x 1000 steps, one recursive query | 1.2e-14 relative to QuantLib | 4.3 s (QuantLib 0.58 s, one thread) |
| 1B. Tree: Bermudan swaption, Hull-White | 100 strikes x 600 steps; tree fitted once, shared | 1.0e-13 relative | 7.6 s (QuantLib 38.9 s: it refits per swaption) |
| 2. Monte Carlo: European and Asian calls | up to 1M paths x 12 dates; quasi-random numbers and the inverse normal (AS241) in Pure | the same estimator in numpy to 4e-14 | Asian 1M paths 3.9 s (QuantLib 4.0 s; numpy 1.3 s) |
| 3. Linear rates | 7 swaps (fixed, term-rate and overnight legs), an FRA, a deposit; four curve set-ups | all 232 coupons: dates exact, amounts 3.6e-14; NPVs within 2e-8 on notionals of 1e6 to 2e7 | the book in 125 ms |

Spike 3 covers: business-day calendars from holiday lists (TARGET, US SOFR and their join), QuantLib's backward
schedule rule with stubs and end of month, payment lags on another calendar, five day counts (ACT/360, ACT/365F,
30/360 bond basis, 30E/360, ACT/ACT ISDA), term-rate coupons with the index's own value and maturity dates, overnight
coupons compounded daily (plain, with a 2-day lookback, with a 2-day lockout), an FRA, a deposit, and four curve
set-ups: linear zero rates or log-linear discount factors, with a flat forward or a flat zero rate after the last knot.

## What it taught about lite

- **A filter after a window is folded under it** unless it filters a window column (register S16, legend-engine's
  and PCT's semantics). The first tree was 780% off until the step filtered on the window's own column.
- **Row-level lets are written out at every read.** The inverse normal as a Pure function made 52k characters of SQL
  and ran 2 to 6 times slower than the same steps as columns (5k to 8k characters).
- **A once-used let inside a recursive step is recomputed every iteration** (the Hull-White tree's first form, 38 s).
- **DuckDB misjudges generated ranges.** It estimates `UNNEST(range(...))` at one row, so lookups that shared a
  calendar-name key were joined to each other first: a near cross product that filled 26 GB of temporary space. One
  integer key per lookup (calendar number * 100000 + day number) removed it: 125 ms.
- **Gaps in lite's dialects:** H2 has no placement for an unnest and no column list on a recursive CTE; Postgres gets
  no cast aligning a recursion's column types. **Database limits:** SQLite allows no window in a recursive step;
  Postgres allows no aggregate in one; SQLite's ranges (through JSON lists) are slow.

## Next

Scale-out, the user's question (2026-12-21): a 100,000-swap book in one DuckDB, then sharded by instrument across
DuckDBs run at once, with identical answers; then the same on Snowflake and Databricks. After that: options with
`erf` (#107), curve building with quote deltas.

## Running them

`scripts/` holds the spike tests and the QuantLib reference scripts; `data/` holds the references they wrote and the
linear-rates spike's input. To run one, copy its test into `core/src/test/java/com/legend/integration/`, the data
into `core/src/test/resources/pricing-spike/`, and add a target to `core/BUILD.bazel`:

```
junit_test(
    name = "pricing_spike_lr_test",
    memory_mb = 4096,
    size = "large",
    jvm_flags = ["-Dspike.dir=core/src/test/resources/pricing-spike"],
    data = glob(["src/test/resources/pricing-spike/*.txt", "src/test/resources/pricing-spike/*.sql"]),
    select = ["--select-class=com.legend.integration.PricingSpikeLrTest"],
    runtime_deps = [":drivers"],
    srcs = ["src/test/java/com/legend/integration/PricingSpikeLrTest.java"],
    deps = _TS_EWMA_FORMS_DEPS,
)
```

then `bazel test //core:pricing_spike_lr_test --test_output=streamed --test_env=SPIKE_ONLY=DuckDB`. The references
need QuantLib 1.44.1 and numpy (`scripts/*_ref.py`, each with its usage line).
