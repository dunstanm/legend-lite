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
| 5. Curve building with quote deltas | EUR_D from 12 ESTR OIS quotes, then EUR_3M from a deposit, 3 FRAs and 7 swaps discounted on it, by QuantLib's iterative bootstrap; exact quote deltas; up to 100,000 quote sets in one query (below) | knots within 3.8e-15 (linear zero) and 6.8e-15 (log-linear) of QuantLib; 736 quote deltas within 1.6e-11 of each trade's largest delta, against bump and rebuild | both curves 0.27 to 0.33 s; 100,000 quote sets 12.5 s, 6.0 s with lets stored, 4.0 s on 4 single-thread DuckDBs (QuantLib's fastest: about 20 s on 4 cores) |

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

## Curve building with quote deltas (spike 5)

Two EUR curves bootstrapped from market quotes in lite's Pure, in dependency order, with exact quote deltas, then
many quote sets at once (`scripts/curve_ref.py`, `data/curve_*`):

- **The curves:** EUR_D, the overnight curve, from 12 ESTR OIS quotes (1W to 20Y); then EUR_3M, the E3M curve, from
  a deposit, three FRAs and seven swaps (2Y to 20Y) against E3M, discounted on EUR_D. QuantLib's helpers and market
  conventions: TARGET, spot T+2, modified following, OIS ACT/360 annual, swaps fixed annual 30/360 against quarterly
  E3M with indexed coupons. Linear zero rates or log-linear discount factors.
- **The method is QuantLib's iterative bootstrap:** each knot is solved by Newton's method so that its instrument
  prices to zero, knot after knot. In lite, one recursion per curve, each round one Newton step for every quote set
  at once, so 100,000 quote sets take no more rounds than one. Each instrument's equation has one shape: up to 20
  terms c exp(-(a2 z[k-2] + a z[k-1] + b z[k])) and two constants, the coefficients made from the schedules and the
  quotes before the recursion starts, so the recursion holds no aggregate and no window (what Snowflake's and
  Databricks's recursions allow). EUR_3M's equations read EUR_D's knots from the first recursion.
- **Quote deltas are exact:** each trade's NPV derivative to each of the 23 quotes, from its exact knot deltas (spike
  3's) and the curves' Jacobian (each instrument's exact delta to each knot), solved in SQL: the Jacobian is
  triangular, so a short series inverts it exactly. QuantLib's reference bumps each quote by 1 and 2 basis points
  each way and rebuilds both curves (central differences, Richardson-combined).

What it showed, on DuckDB 2.0.1 with 4 threads:

| | Linear zero rates | Log-linear discount factors |
|---|---|---|
| Both curves' 23 knots against QuantLib | within 3.8e-15; every label and date exact; 0.27 to 0.33 s | within 6.8e-15 |
| The linear-rates book on lite's curves, against QuantLib on its own | within 1.3e-7 on notionals of 1e6 to 2e7 | within 1.5e-8 |
| The 23 curve instruments repriced | \|NPV\| at most 5.2e-9 on 1e6 | at most 8.2e-10 |
| 736 quote deltas against QuantLib's bump and rebuild | within 8.6e-12 of each trade's largest delta; 0.34 to 0.55 s | within 1.6e-11 |
| 1,000, 10,000 and 100,000 quote sets in one query | 0.53, 2.0 and 12.5 s | 0.53, 1.8 and 12.0 s |
| 100,000 quote sets, each let stored as a table first (the harness, `SPIKE_STAGE=lets`) | 6.0 s | 5.8 s |

At 100,000 quote sets, every one of the 2.3 million knots is there, and the sampled ones are within 1.2e-14 of
QuantLib. A curve instrument's delta to the other quotes is exactly 0 in lite; QuantLib's bumps show about 1.5e-6.

**Against QuantLib's speed**, one quote set being one rebuild of both curves (`scripts/curve_ql_timing.py`,
`scripts/curve_np_floor.py`):

| | One curve pair, one thread | 100,000 quote sets |
|---|---|---|
| QuantLib, both curves built afresh (from Python) | 4.3 to 5.0 ms | about 110 to 125 s on 4 cores |
| QuantLib, the quotes moved in place (`setValue`) | 0.8 ms (linear zero), 1.6 ms (log-linear) | about 20 and 40 s on 4 cores |
| lite on one DuckDB, one query | | 11.3 to 12.5 s, 4 threads |
| lite on one DuckDB, each let stored as a table first | | 5.8 to 6.0 s, 4 threads |
| lite on 4 DuckDBs at once, 25,000 quote sets each, lets stored | about 0.15 ms (3.6 to 4.0 s for 25,000) | 4.0 s on 4 cores |
| numpy, the same method in arrays | 10.5 to 11.1 us | 1.05 to 1.11 s on one core |

QuantLib is the accuracy reference, not the speed one: it builds one curve at a time, and its fastest use (moving
the quotes and letting it rebuild) is 5 to 10 times slower than lite per core. Bare arithmetic in arrays is the floor,
about 14 times faster than lite per core.

**Where lite's time goes** (DuckDB's own profile of the 100,000 run: 34 s of work on 4 threads):

- **53%: building EUR_3M's equations,** which need EUR_D's discount factor at every swap payment date, for every
  quote set. Most of it is two joins in the wrong order: DuckDB joined 8 million discount factors to 2.3 million
  quotes on the quote set's number alone (184 million rows, twice) before the join that brings them to 7.6 million.
  It cannot estimate the sizes of the common table expressions it reads. With its join reordering switched off (a
  measurement, not a proposal), the run took 7.2 s; with each let stored as a table first, so that DuckDB knows their
  sizes, 5.8 to 6.5 s, the same knots to 8.7e-16.
- **39%: the two recursions:** the Newton arithmetic (about 6 s of work), joining each round to its coefficients
  (about 4 s), and keeping every round's rows (about 3.5 s: 9.6 million rounds are kept for 2.3 million knots).
- **8%: the rest.**

**Sharded DuckDBs** (`scripts/curve_shard.py`, `scripts/curve_run_shards.py`: the SQL lite writes, in DuckDB 2.0.1's
Python package, 100,000 quote sets split by quote set, each shard its own DuckDB process, started together; the
shards' knots add up to the single run's to 1e-12):

| On this 4-core machine | One query | Each let stored first |
|---|---|---|
| One DuckDB, 4 threads | 11.3 s | 5.9 s |
| Two DuckDBs, 2 threads each | | 5.3 s |
| Four DuckDBs, 1 thread each | 6.3 s | 4.0 s (each shard 3.6 to 4.0 s) |

One DuckDB does not keep four threads busy here (the recursion's rounds are short), so four single-threaded shards
beat it by half again. The shards share nothing, so more cores or machines take more shards.

**On the warehouses** (Snowflake Small, Databricks 2X-Small, at their present sizes):

- **As lite writes it, neither compiles the one statement in time:** Snowflake spent 735 s compiling, none running,
  when it was cancelled; Databricks 11.5 minutes compiling against 32 s of tasks (with the spike's recursion-limit
  patch, below), cancelled; consistent with Spark inlining a common table expression at each read (spike 4).
- **Snowflake, each let stored as a table first** (the harness): the base bootstrap 50 to 55 s (19 statements of 1
  to 10 s each), knots within 3.8e-15 and 6.8e-15; NPVs 19 to 23 s, within 1.5e-8 to 4.6e-8; quote deltas 49 to 59 s,
  within 8.6e-12 and 1.6e-11; 1,000 quote sets 32.8 s (linear zero) and 43.5 s (log-linear); 10,000 quote sets 49.9 s
  (linear zero), every knot within 1.2e-14. The rest (10,000 log-linear, and Databricks stored) was not run: the
  user paused the warehouses for DuckDB.
- **Snowflake answered wrong in silence first:** the knots were off by 2.8e-2. A recursion's seed wrote its Float
  literals (0.0, 1.0) as lite writes every Float literal on Snowflake, the DECIMAL of its digits (`NUMBER(1,1)`), and
  Snowflake takes a recursion's column types from its seed: every round's value was rounded to one decimal place.
  Measured alone: a seed of `CAST(0.0 AS NUMBER(1,1))` adding 0.0277 a round gives 0, 0, 0, 0; seeded from a DOUBLE,
  0, 0.0277, 0.0554, 0.0831. The spike seeds from a column (`$x.g - $x.g`), which is a Float. A lite bug.

**On ClickHouse** (lite's embedded 26.3.60.2 on this machine, through lite's own runner; lite already stores each
shared let as a temporary table on ClickHouse, `PlanMaker.stagedShared`):

- **As lite writes it, it is refused:** "a date outside the years 1900 to 2299" on every row, though every date is
  inside. ClickHouse clamps a date outside 1900 to 2299 in silence, so lite writes each date step as `CASE WHEN <out
  of range> THEN <raise> ELSE <step> END`. Under an `ARRAY JOIN` (lite's `range()->flatten()`), ClickHouse computes
  any part of an expression that reads no array-joined column before the join, for every row, whatever the CASE's
  condition (its `EXPLAIN` shows it), and the date raise reads no column. Lite already makes a raise read its own
  values for this reason (PR #130), but the date raise has none. A lite bug.
- **A Float literal's column is refused by `sum`:** lite writes a Float literal as the DECIMAL of its digits on
  ClickHouse too; concatenated with a Float column, ClickHouse 26 makes the column a `Variant(Decimal(2, 1),
  Float64)`, which `sum` refuses. The spike computes those constants from the row (`dateDiff($x.d, $x.d,
  DurationUnit.DAYS)->toFloat() + 1.0`). The same root as Snowflake's.
- **With the raise patched to read its own range check** (`scripts/clickhouse-date-raise-spike.diff`): every answer
  right (knots within 3.8e-15 and 6.8e-15, quote deltas within 8.6e-12 and 1.6e-11, 2.3 million knots within 1.2e-14),
  but 45 to 50 s at every size: the check repeats the date's whole expression, and dates nest, so the schedule's
  statement grew from 48 KB to 232 KB and took 23.5 s to plan (1.7 s before). A real fix reads one value a row.
- **The engine's own speed, without the date check** (`SPIKE_CH_NOGUARD`, the same diff): the base 3.1 to 3.4 s
  (NPVs 0.5 s, quote deltas 1.0 to 1.4 s); 1,000 quote sets 3.4 to 3.6 s; 10,000 5.5 to 6.1 s; 100,000 18.1 to 18.4 s,
  every knot within 1.2e-14. About 3 s fixed, then slower than DuckDB at every size on this machine.

**On Deephaven** (the pinned Community 43.1; planning only, `scripts/PricingSpikeTargetsTest.java`): lite refuses all
five spikes before running anything: the tree on its column `k` (a name Deephaven's formulas reserve), the Hull-White
tree on "a recursive WITH reached Deephaven: no shape yet", every other on "function UNNEST reached Deephaven: no shape
yet"; with the calendars' days from a table (`SPIKE_CAL=table`), spikes 3 to 5 next on "a join with no equality
between its sides reached Deephaven: no shape yet (DH20)". ClickHouse plans all of them. What Deephaven has of its
own (its jars at 43.1 and its documentation):

- **Built in:** a generalized Black-Scholes (price, Greeks, implied volatility; its normal distribution a polynomial
  approximation), interpolation of arrays (nearest, linear, PCHIP, spline), 23 `update_by` operations (exponential and
  rolling windows, cumulative), business calendars (business-day arithmetic, no day counts; the shipped calendars are
  "examples"), random numbers (not seedable).
- **Not built in:** curves, bonds, swaps, day counts, Monte Carlo, trees; every pricing example in its documentation
  and blog is user code. No loop: "no table can depend on itself, and the graph has no loops".
- **Not reachable from lite by default:** over gRPC, the road lite takes, the server checks every formula against
  an allow-list (`ColumnExpressionValidator`, `dh-defaults.prop`): primitives, strings, numbers, `java.time` and the
  annotated function library (`Numeric`: exp, log, sqrt, statistics; `Random`; the calendars' static functions, on
  the server's default calendar). Black-Scholes, the interpolator, a named calendar's methods and the bundled
  commons-math3 (with `erf`) are refused unless the server's operator allows them; Python functions never. So the
  options spike's normal distribution has no form there by default.
- **Its SQL** (experimental, Flight SQL): no recursion, no unnest, no window functions, no outer joins.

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
- **A Float literal written as a DECIMAL answered wrong in silence** (spike 5). Lite writes a Float literal as the
  DECIMAL of its digits on Snowflake, ClickHouse and BigQuery (register S20: the DOUBLE literal waits on those lanes'
  measurement). Snowflake takes a recursion's column types from its seed, so a seed of `0.0` made the column
  `NUMBER(1,1)` and every round was rounded to one decimal place: knots 2.8e-2 off, and no error. On ClickHouse 26 the
  same literal beside a Float column makes a `Variant` column that `sum` refuses. The spikes' most serious finding: the
  one wrong answer with no error.
- **ClickHouse refused correct dates under an unnest** (spike 5): lite's range check on a date step is computed before
  the join, for every row, because it reads no column. A real fix computes the date once a row and checks that value;
  the spike's check repeats the date's expression, which made the schedule's statement 5 times bigger and 14 times
  slower to plan.
- **Stored lets decide whether a warehouse can run a big query at all.** Without them neither Snowflake nor Databricks
  compiled spike 5's one statement in over 11 minutes; with them Snowflake ran it in 50 to 55 s. On DuckDB they halved
  spike 5 (12.5 to 6.0 s) but made the linear-rates book 4.5 times slower; lite already stores shared lets on
  ClickHouse. When to store a let differs by engine and by query: a design.
- **Recursions:** Databricks refuses a recursion past 100 rounds or a million rows unless the query raises both (`MAX
  RECURSION LEVEL`, `LIMIT ALL`), which lite does not write (`scripts/databricks-recursion-spike.diff`); lite writes a
  filter on the recursive reference as a derived table, which Snowflake refuses ("'__WALK0' is an invalid Recursive
  CTE"), so the spike puts its round cap in the join's condition; a let over a recursion's result, read twice, was
  written out at each read, the recursion with it, so the spike reads each recursion by name.

## Next

The five spikes are done. Open for the user:

- **Lite bugs to fix as product changes, each with its tests:** the Float literal written as a DECIMAL (Snowflake's
  silent rounding, ClickHouse's `Variant`; register S20's open measurement), ClickHouse's date check under an unnest,
  Snowflake's quadratic flatten of one list, DuckDB's HUGEINT window sum that `range` refuses, Snowflake's refused
  filter on a recursive reference, and Databricks's recursion limits.
- **Designs:** whether lite should store lets as tables, and when, per engine (the strongest evidence: the warehouses
  cannot compile spike 5 without it); whether lite should derive deltas itself; how lite should write a computed
  value once per row (`erf`'s argument, ClickHouse's date check).
- **Money:** a bigger book or bigger warehouses; spike 5's staged runs on Databricks and its 10,000 log-linear run on
  Snowflake (paused with the warehouses).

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

The curve spike's target, with ClickHouse's embedded server among its data:

```
junit_test(
    name = "pricing_spike_curve_test",
    memory_mb = 4096,
    size = "enormous",
    env_inherit = ["LEGENDLITE_PCT_CLOUD_PROPERTIES"],
    jvm_flags = [
        "-Dspike.dir=core/src/test/resources/pricing-spike",
        "-Dembedded.postgres.root=$(rlocationpath @embedded_postgres//:pg/PG_ROOT)",
        "-Dembedded.clickhouse.root=$(rlocationpath @embedded_clickhouse//:clickhouse/CLICKHOUSE_ROOT)",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
    ],
    data = glob(["src/test/resources/pricing-spike/*.txt", "src/test/resources/pricing-spike/*.sql"]) + [
        "@embedded_postgres//:pg/PG_ROOT",
        "@embedded_postgres//:postgres",
        "@embedded_clickhouse//:clickhouse",
        "@embedded_clickhouse//:clickhouse/CLICKHOUSE_ROOT",
    ],
    select = ["--select-class=com.legend.integration.PricingSpikeCurveTest"],
    runtime_deps = [":drivers", "@clickhouse_jdbc//jar", "@databricks_jdbc//jar", "@snowflake_jdbc//jar"],
    srcs = [
        "src/test/java/com/legend/integration/PricingSpikeLrTest.java",
        "src/test/java/com/legend/integration/PricingSpikeCurveTest.java",
    ],
    deps = _TS_EWMA_FORMS_DEPS,
)
```

With no switch it runs on DuckDB: both curves, the book, the quote deltas, then 1,000, 10,000 and 100,000 quote sets
(`--test_env=SPIKE_SIZES=1000,10000` to choose, `SPIKE_SCEN=0` for none); `--test_env=SPIKE_ONLY=ClickHouse`,
`Snowflake` or `Databricks` runs it there (the warehouses take `SPIKE_BASE=0` to skip the base runs);
`SPIKE_STAGE=lets` stores each let as a table first; `SPIKE_SQL=1` prints the bootstrap's SQL (`all`: every statement
of a staged plan); `SPIKE_STEPS=1` times each statement alone; `SPIKE_CAL=table` takes the calendars' days from a
table. ClickHouse needs `scripts/clickhouse-date-raise-spike.diff` (with it, `SPIKE_CH_NOGUARD=1` writes no date
check at all), Databricks `scripts/databricks-recursion-spike.diff`.

`PricingSpikeTargetsTest` plans every spike for Deephaven and ClickHouse (`SPIKE_TARGETS` to choose): a target with
the same data and flags, all seven test files in `srcs` (the six spikes' and its own),
`--select-class=com.legend.integration.PricingSpikeTargetsTest`, 6144 MB and `runtime_deps = [":drivers",
"@clickhouse_jdbc//jar"]`. The sharded DuckDB runs need DuckDB 2.0.1's Python package; from this folder,
`python3 scripts/curve_run_shards.py data/curve_boot_duckdb.sql data 100000 4 1 staged` (the bootstrap's SQL as lite
wrote it on 2026-12-21; `SPIKE_SQL=1` prints it again).
