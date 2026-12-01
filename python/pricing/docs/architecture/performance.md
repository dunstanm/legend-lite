# Speed: one query on DuckDB and on ClickHouse

How long the two heavy uses of `pricing::cashflowPvs()` take: fitting a curve, and the key-rate risk of a book of
daily-compounded OIS swaps. Measured 2026-12-03 on the code of this slice (5b). It is a measurement, not a
test: nothing pins these numbers, and they are from single runs on one laptop.

| Workload | Rows in | DuckDB: wall (database) | ClickHouse: wall (database) |
| --- | --- | --- | --- |
| 30-pillar OIS curve fit (5 Newton steps, 6 queries) | 1,623 | 0.9 s (0.4 s) | 5.4 s (4.7 s) |
| key-rate risk, 100 OIS swaps (61 scenarios, 1 query) | 199,702 | 0.5 s (0.2 s) | 1.4 s (1.0 s) |
| key-rate risk, 1,000 OIS swaps (61 scenarios, 1 query) | 1,986,065 | 3.6 s (1.6 s) | 4.1 s (2.0 s) |
| key-rate risk, 3,000 OIS swaps (61 scenarios, 1 query) | 5,944,315 | 10.5 s (4.2 s) | 9.3 s (3.2 s) |

Wall is the whole Python call; the part in brackets is the time inside the database. Rolling the trades into rows is
not in either figure: it is Python, done once, and takes about 3.3 s per 1,000 swaps.

What the numbers say:

- The risk run is one query however large the book. Parallel DV01 and thirty key rates are 61 scenarios of one curve,
  priced together; a daily-compounded coupon's observation rows are worked once per valuation time, not once per
  scenario, which is what keeps 5.9 million rows in seconds.
- On large books the two databases are close, and ClickHouse is ahead in the database at 3,000 swaps. On small inputs
  DuckDB is several times faster: a fit is six small queries, and ClickHouse spends its time planning a large
  statement, not computing.
- Both give the same values: over the 3,000-swap book the largest difference in a trade's PV is 3e-09.

How it was measured, and what that limits:

- DuckDB is the shipped route (`ll.Frames`, the plan's SQL as planned). ClickHouse is NOT a route the library ships
  or tests: the same query was planned for the ClickHouse dialect and sent over HTTP by a harness, its tables loaded
  as Arrow into `Memory` tables (the load is in the wall time, not in the database time).
- The harness writes bound parameters into the ClickHouse statement as literals, and wraps one construct the dialect
  writes wrongly today (a raise used as a condition is an `Int64`, which ClickHouse refuses). The second is a dialect
  defect to fix before ClickHouse can be a tested route.
- ClickHouse 26.3 (a local server) and DuckDB 1.5.5 (in process), 14 ARM cores, 35 GB, WSL2.
- The curve is 30 knots, log-linear in discount factors; the swaps run 1 to 20 years.

Against slice 2e, the first with both workloads (same machine, same day): the fit took DuckDB 0.9 s (0.4 s) and
ClickHouse 3.6 s (2.8 s), the 3,000-swap risk 10.2 s (4.1 s) and 8.9 s (2.8 s).
The later slices widen the query (FX, futures, curve layers), which costs ClickHouse on small inputs and leaves
the large runs where they were.
