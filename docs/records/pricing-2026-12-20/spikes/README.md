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
| 3, at scale | 100,002 swaps (below) | QuantLib on 709 of them: within 6.5e-8 on notionals up to 3.5e7; every database the same trades as DuckDB to 1.5e-14 | 1.46 s on one DuckDB; 18-25 s on Snowflake, 10 s on Databricks, both staged |
| 3, risk | the book under 89 curve scenarios in one query; exact deltas to all 36 curve knots (below) | every scenario's NPVs within 3.1e-8 of QuantLib; the deltas within 3e-11 of the trade's largest delta, the reference's own noise | test book: 89 scenarios 0.76 s, all deltas 0.28 s (one NPV 0.14 s); 100,002 swaps: deltas 3.4 s, 89 scenarios (8.9M repricings) 39 s, 5.8 s on 8 machines |
| 4. Options with `erf` (#107) | 5 FX options (Garman-Kohlhagen), 4 caps and floors (81 caplets), 5 European swaptions; Black and Bachelier; four curve set-ups; 100,002 at scale (below) | within 2.9e-9 of QuantLib on notionals of 5e6 to 2e7 (4e-14 relative); every caplet's dates and forward exact; 100,002 options: within 4.8e-9 on every database | 14 options 0.13 s; 100,002 in 0.85 s on one DuckDB, 8.5 to 13.5 s on Snowflake, 6.3 to 6.7 s on Databricks |

Spike 3 covers: business-day calendars from holiday lists (TARGET, US SOFR and their join), QuantLib's backward
schedule rule with stubs and end of month, payment lags on another calendar, five day counts (ACT/360, ACT/365F,
30/360 bond basis, 30E/360, ACT/ACT ISDA), term-rate coupons with the index's own value and maturity dates, overnight
coupons compounded daily (plain, with a 2-day lookback, with a 2-day lockout), an FRA, a deposit, and four curve
set-ups: linear zero rates or log-linear discount factors, with a flat forward or a flat zero rate after the last knot.

## Scale-out: sharded DuckDBs, Snowflake and Databricks

The user's question (2026-12-21): "can we run it massively in parallel on embarrassing parallel duckdbs sharded by
instrument or can we run in snowflake/Databricks in massive parallel". The book: 14,286 copies of the 7 swaps, made in
each database from the base book (copy g: trade + 100 g, notional times 1 + (g mod 7)/8, rate plus (g mod 11) 2^-14,
dates (g mod 97) days later, every step exact in binary), so 100,002 swaps, 157,146 legs, about 3.3 million coupons and
7 million overnight days. QuantLib priced 100 of the copies (`lr_ref.py`'s `shifted`, `data/lr_scaled_expected.txt`).
The warehouses ran at their present sizes: Snowflake's Small (shared with other jobs at the time), Databricks's
serverless 2X-Small.

| Where | How | 100,002 swaps |
|---|---|---|
| DuckDB, one, 4 threads | the query as lite writes it | 1.46 s: about 140 ms fixed (calendars, grid), then 13 us a swap (12.5k, 25k, 50k swaps: 0.41, 0.59, 0.81 s) |
| DuckDB, 2 at once, 2 threads each | split by copy | 1.37 s wall |
| DuckDB, 4 at once, 1 thread each | split by copy | 1.37 s wall, each shard 1.25 to 1.34 s |
| Snowflake, Small | as lite writes it | did not finish: a 28-billion-row cross join, cancelled at 10 minutes |
| Snowflake, Small | staged, and lite's flatten patched | 18 to 25 s: compiling 5 to 8 s, running 12.5 to 17 s |
| Databricks, 2X-Small | as lite writes it | 58 to 70 s: compiling about 31 s, tasks 7 to 9 s, the rest scheduling |
| Databricks, 2X-Small | staged | 10.2 to 10.6 s: compiling 4 s, running 6 s |
| DuckDB, one, 4 threads | staged | 6.6 s (4 at once: 3.6 s wall) |

Every run priced all 100,004 trades (the swaps, the FRA and the deposit), the same trades as one DuckDB, to 1.5e-14
relative (the order of a sum's terms differs); against QuantLib, within 6.5e-8 on notionals up to 3.5e7. The base
book matched QuantLib on both warehouses too: all 232 coupons (2.9e-14 on Snowflake, 3.6e-14 on Databricks), the NPVs
within 1.5e-8 under all four curve set-ups.

**Staged** (`SPIKE_REF=staged`): the business days, the adjustment table and the discount-factor grid are reference
tables made before the pricing query, each by its own lite query; the harness stores each with `CREATE TABLE ... AS`
the query's statement, standing in for a materialised let, which lite does not have. It is the shape a real system has
anyway: calendars and curve grids are built once a day and shared by every book.

What it showed:

- **Sharding by instrument works.** No trade reads another, a shard's fixed cost is about 140 ms, and four 1-thread
  DuckDBs each pricing a quarter matched one 4-thread DuckDB pricing it all: across machines, throughput grows with
  the machines.
- **Snowflake's optimizer, given lite's query as it is, joined two lookup tables before the legs** (business days by
  legs, 2.9 billion rows, then 28 billion). Two things together: a lookup keyed by an expression over two tables (the
  payment date: the adjusted end's business-day number from one table plus the payment lag from another) and generated
  calendars it sizes as tiny. A stored table of day numbers made it worse (the base book took 65 to 98 s); staging the
  reference tables removed every such join.
- **Lite's Snowflake dialect expands one list quadratically.** A lateral flatten of a list flattens the list's
  positions and reads each element as `GET(list, INDEX)`, which builds a per-row list again for each element: an
  overnight coupon's 250 days cost 250 x 250. Flattening the list itself and reading `VALUE` (`scripts/
  snowflake-flatten-spike.diff`, on the spike branch only) took the staged book from over 5 minutes to 18 to 25 s. It is
  a product fix to make properly, with its tests.
- **Databricks's cost was fixed overhead:** a 31-second compile and about 25 seconds of scheduling for the 37,000
  characters of SQL, the same for 9 trades as for 100,002. Staged: 4 s and 6 s.
- **Compiling is the warehouses' fixed cost:** 5 to 18 s on Snowflake, 4 to 31 s on Databricks, against
  milliseconds on DuckDB. A small book on a warehouse pays it every time; a big one spreads it.
- **The best shape differs by engine:** staged is the warehouses' fix, but DuckDB was 4.5 times slower staged (6.6 s
  against 1.46 s).

## Risk: scenarios and exact deltas

The user asked earlier whether risk is "an approximation of the delta or the real math derivative" and whether it
matters. This part computes both in lite, on the linear-rates book, and checks both against QuantLib
(`lr_risk_ref.py`, `data/risk_*`).

- **Scenarios** (`SPIKE_ONLY=Risk`): a table of every knot's shift by scenario, 89 of them: each of the 36 knots
  (3 curves x 12 pillars) 1bp up and 1bp down, parallel shifts of 1, 10 and 100bp each way, a steepener, a flattener,
  each currency alone, and six irregular shocks. One query prices the book under all of them: the dates, schedules and
  year fractions are worked out once; each scenario repeats only the curve's grid (scenario x curve x day) and the
  coupons' lookups into it.
- **Exact deltas**: the derivative of each trade's NPV by each knot's zero rate, by the chain rule. A discount factor on
  the grid moves with at most two knots (its segment's ends; after the last knot with a flat forward, the last two), so
  a sensitivity grid holds each day's derivative of -log(discount factor) by those knots, at most two rows a day. Each
  price lookup then becomes at most two sensitivity rows, multiplied by the price's own derivative by that lookup
  (written out by hand for fixed, term-rate and overnight coupons, the lookback and lockout days included, the FRA and
  the deposit), and a trade's delta to a knot is their sum. 64,000 characters of SQL; no scenario, no bump.
- **QuantLib's deltas** are central differences at 2e-4 and 1e-4, combined (Richardson): at smaller bumps QuantLib's
  own rounding dominated (at 1e-5 the reference was 9e-10 off, the noisier side of the comparison).

| | Test book (9 trades) | 100,002 swaps, one DuckDB, 4 cores |
|---|---|---|
| One NPV | 0.14 s | 1.46 s |
| 89 scenarios, one query | 0.76 s; 801 NPVs within 3.1e-8 of QuantLib | 8.9 million repricings: 8 slices of 12,500 swaps, each in a fresh DuckDB, 4.1 to 5.8 s each: 39 s one after another (4.4 us a repricing), 5.8 s on 8 machines |
| Exact deltas, all 36 knots, all four curve set-ups | 0.28 to 0.31 s; within 2e-11 (linear zero) and 3e-11 (log-linear discount factors) of each trade's largest delta, against QuantLib | 3.4 s, 1.13 million (trade, knot) rows; the test book's within 2e-11 |
| 1bp bumps from the scenarios | central: within 4e-8 of the exact deltas (and of QuantLib's own 1bp bumps to 5.5e-12); one-sided: 2.5e-4 off | |

What it showed:

- **Exact deltas cost about two pricings, whatever the number of knots**, because each discount factor moves with at
  most two knots. Bump-and-reprice needs a repricing per bump: 72 for these 36 central deltas.
- **The approximation matters only for one-sided bumps:** central 1bp bumps were within 4e-8 of the exact derivative,
  one-sided ones 2.5e-4 off. Exact deltas are cheaper and need no bump size.
- **Scenarios share the dates.** At 100,002 swaps a scenario's repricing cost 4.4 us against 14.6 us for a fresh
  pricing, because the schedules are computed once.
- **The chain rule was written by hand, product by product.** For every product, lite should derive it: an automatic
  differentiation step in the compiler over the typed tree (a design question, not decided here).
- **Memory, not CPU, set the slice size.** A quarter of the book (25,000 swaps x 89 scenarios) in one DuckDB came near
  its 8 GB limit on this 15 GB machine: three quarters took about 9 s and one, which spilled to disk, 49 s (an earlier
  run in one session spilled in three). Slices of 12,500 swaps stayed at 4 to 6 s.

## Options with `erf` (spike 4)

dunstanm's `erf` (#107, `meta::legend::lite::erf`), cherry-picked onto the spike branch under their name, gives the
normal distribution function N(x) = (1 + erf(x / sqrt 2)) / 2 in the database; Java computes nothing. The book
(`opt_ref.py`, `data/opt_*`), on the linear-rates spike's calendars and curves:

- **FX options:** five EUR/USD calls and puts, a week to three years, Garman-Kohlhagen (QuantLib's analytic European
  engine): the forward from the spot and the two currencies' discount factors to the expiry, discounted to the expiry.
  That is the textbook form QuantLib computes by default; the market's spot lag and premium date are a follow-up.
- **Caps and floors on E3M:** four, two Black and two Bachelier, 81 caplets. Each caplet's fixing date is two TARGET
  business days before its period starts; its forward is on the index's own dates (indexed coupons); its volatility
  runs to the fixing date (ACT/365F); it is discounted from its payment date.
- **European swaptions on E3M swaps:** five, three Black and two Bachelier, from 3 months into 10 years to 5 years into
  5 years, physically settled: the annuity from the fixed leg's own schedule, the forward swap rate from the floating
  leg's.

Each product writes rows of (forward, strike, call or put, standard deviation, scale, model), and one step prices
every row: the product knows its dates and its forward, the model knows only the row. The scaled book is 7,143
copies of the 14 (copy g: trade + 1000 g, dates (g mod 97) days later, strikes, notionals and volatilities moved by
exact binary steps), 100,002 options; QuantLib priced 100 copies (`opt_scaled_expected.txt`). The warehouses ran at
their present sizes, staged as in the scale-out above.

| | 14 options, four curve set-ups | 100,002 options |
|---|---|---|
| Against QuantLib | within 2.9e-9 on notionals of 5e6 to 2e7 (4e-14 relative); every caplet's fixing, end and payment dates and its forward exact; each swaption's annuity and forward to 2e-15 relative | 1,414 of them: within 4.8e-9 on notionals up to 3e7, on every database |
| DuckDB, one, 4 threads | 0.13 s | 0.85 s (8.5 us an option); 2, 4 and 8 at once: the same answers to 8e-15, 0.85 to 1.3 s wall on this 4-core machine |
| Snowflake, Small | 7 to 19 s: compiling 7 to 18 s, running 0.5 to 0.8 s | 8.5 to 13.5 s: compiling 4 to 9 s, running 4.3 to 4.5 s; the same answers as DuckDB to 3e-13 |
| Databricks, 2X-Small | 5.5 to 6.1 s | 6.3 to 6.7 s; the same answers as DuckDB to 8e-15 |

Those times write `erf` once in the query. How the query calls `erf` mattered more than anything else in it
(`SPIKE_ERF_STEP`):

| `erf` in the query | DuckDB, 14 options | DuckDB, 100,002 | Snowflake, 100,002 | Databricks, 100,002 |
|---|---|---|---|---|
| Three calls on an expression (`none`) | 0.32 s | not run | refused | refused |
| Three calls on a column, with `distinct()` before them (`distinct`) | 0.14 to 0.16 s | 1.0 s | 33 to 38 s: compiling 27 to 31 s, running 5.8 to 6.6 s | 4.6 to 4.8 s |
| One call on a column: each option row stacked as one or two terms c N(a) + z (`union`) | 0.13 s | 0.85 s | 8.5 to 13.5 s: compiling 4 to 9 s | 6.3 to 6.7 s |

What it showed:

- **Options run in the database at QuantLib's precision.** One `erf` gives Black and Bachelier for every product.
- **Snowflake and Databricks refuse `erf` of an expression.** That is #107's design: its expansion reads its argument
  77 times, and only DuckDB (which shares the repeated expression), SQLite and BigQuery (which bind it once) take an
  expression. Lite merges an `extend` into the step after it, so `extend(~u: ...)->extend(~n: erf($x.u))` still hands
  `erf` an expression; a step that makes the argument a column is needed (#107's own test uses `distinct()`, as did
  this spike).
- **Each `erf` call costs about 5,500 characters of SQL, and on Snowflake seconds of compiling.** Three calls took 27
  to 42 s to compile against 1.5 to 6.6 s to run; one call, 4 to 18 s. On DuckDB, an expression argument expanded
  inline cost 0.18 s more on the test book.
- **Databricks computed a step read twice, twice.** Writing `erf` once reads the option rows twice (a Black row is two
  terms), and Databricks took 6.5 s against 4.7 s for the three-call form, consistent with Spark inlining a common
  table expression at each read; Snowflake and DuckDB were faster with one call.

## What it taught about lite

- **A filter after a window is folded under it** unless it filters a window column (register S16, legend-engine's
  and PCT's semantics). The first tree was 780% off until the step filtered on the window's own column.
- **Row-level lets are written out at every read.** The inverse normal as a Pure function made 52k characters of SQL
  and ran 2 to 6 times slower than the same steps as columns (5k to 8k characters).
- **A once-used let inside a recursive step is recomputed every iteration** (the Hull-White tree's first form, 38 s).
- **DuckDB misjudges generated ranges.** It estimates `UNNEST(range(...))` at one row, so lookups that shared a
  calendar-name key were joined to each other first: a near cross product that filled 26 GB of temporary space. One
  integer key per lookup (calendar number * 100000 + day number) removed it: 125 ms.
- **`erf` of a computed value is refused on Snowflake, Databricks and four other dialects** (#107's own open item,
  "a column shared within a step"), and every option formula computes its argument. Its expansion is written out at
  every call, about 5,500 characters each, which Snowflake pays for in compiling. Both want lite to write a computed
  value once per row however often a step reads it.
- **Gaps in lite's dialects:** H2 has no placement for an unnest and no column list on a recursive CTE; Postgres gets
  no cast aligning a recursion's column types; on DuckDB an Integer window sum is a HUGEINT, which `range` refuses (the
  spike passes the bounds through a Float); Snowflake's flatten of one list is quadratic (above). **Database limits:**
  SQLite allows no window in a recursive step; Postgres allows no aggregate in one; SQLite's ranges (through JSON lists)
  are slow.

## Next

Open for the user: a bigger book or bigger warehouses (both cost money); the two dialect fixes as product changes;
whether lite should have materialised lets (a design); whether lite should derive deltas itself (a design); how lite
should write a computed value once per row, for `erf`'s argument (a design, with #107's owner). Then: curve building
with quote deltas.

## Running them

`scripts/` holds the spike tests and the QuantLib reference scripts; `data/` holds the references they wrote and the
linear-rates spike's input. To run one, copy its test into `core/src/test/java/com/legend/integration/`, the data
into `core/src/test/resources/pricing-spike/`, and add a target to `core/BUILD.bazel`:

```
junit_test(
    name = "pricing_spike_lr_test",
    memory_mb = 4096,
    size = "enormous",
    env_inherit = ["LEGENDLITE_PCT_CLOUD_PROPERTIES"],
    jvm_flags = [
        "-Dspike.dir=core/src/test/resources/pricing-spike",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
    ],
    data = glob(["src/test/resources/pricing-spike/*.txt", "src/test/resources/pricing-spike/*.sql"]),
    select = ["--select-class=com.legend.integration.PricingSpikeLrTest"],
    runtime_deps = [":drivers", "@databricks_jdbc//jar", "@snowflake_jdbc//jar"],
    srcs = ["src/test/java/com/legend/integration/PricingSpikeLrTest.java"],
    deps = _TS_EWMA_FORMS_DEPS,
)
```

then `bazel test //core:pricing_spike_lr_test --test_output=streamed` (the base book on DuckDB), with
`--test_env=SPIKE_ONLY=Scale` (the scaled book on one and on 2 and 4 DuckDBs), `Snowflake` or `Databricks` (with
`LEGENDLITE_PCT_CLOUD_PROPERTIES` naming the account file `tools/cloud-lane-credentials.sh` writes), and
`--test_env=SPIKE_REF=staged` for staged reference tables; `--test_env=SPIKE_ONLY=Risk` (the scenarios and the exact
deltas on the test book) and `RiskScale` (both at growing sizes; `--test_env=SPIKE_SLICES=8` prices the largest book's
scenarios in 8 slices, each in a fresh DuckDB). The options spike's target is the same with both tests in `srcs`
(`PricingSpikeLrTest.java` and `PricingSpikeOptTest.java`), `pricing_spike_opt_test` and
`--select-class=com.legend.integration.PricingSpikeOptTest`; it needs #107's commit, and takes `SPIKE_ONLY=Scale`,
`Snowflake` or `Databricks`, `SPIKE_REF=staged`, and `SPIKE_ERF_STEP=distinct` (the default), `none` or `union`. The
references need QuantLib 1.44.1 and numpy (`scripts/*_ref.py`, each with its usage line).
