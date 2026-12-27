# tools/quantlib-oracle: QuantLib's own answers for pricing parity

This tool holds QuantLib's frozen answers for pricing cases that a future pricing library's parity test will judge
against (`docs/designs/2026-12-20-pricing-v1-linear-rates.md` and
`docs/designs/2026-12-21-pricing-and-risk-architecture.md`). Each case lives under `cases/<name>.json`; `snap.py`
runs QuantLib on every case and scenario, cross-checks the result against independent equations or closed forms, and
writes the frozen answers into `answers.jsonl.gz` and their summary rows into `ledger.tsv`.

**CI never runs QuantLib.** It is not in `MODULE.bazel`, `pyproject.toml`, `uv.lock`, or any locked requirement file.
Only a person runs the live check (`--check`), locally, after editing a case or `snap.py`, and before landing a change
to the answers. The checker reports:

- `VERSION`: the installed QuantLib or Python minor version does not match `pins.env`.
- `UNSNAPPED`: a case or scenario is missing from `answers.jsonl.gz` or `ledger.tsv`.
- `STALE`: a case JSON, `case_sha256`, or `snap_sha256` differs from what `snap.py` computes now.
- `DRIFT`: a frozen numeric answer moved by more than `1e-14` (absolute for values with magnitude `<= 1`, relative
  for larger values), a date or string changed, an equation residual crossed `1e-11`, or a `ledger.tsv` digest
  differs.
- `GONE`: a row remains in `answers.jsonl.gz` or `ledger.tsv` for a case or scenario no longer in `snap.py`.

## Prerequisites

- **Python 3 on the pinned stack.** `pins.env` holds `QUANTLIB_VERSION=1.44.1` and `PYTHON_MINOR=3.12`.
  `requirements.txt` reads `pins.env`; `snap.sh` installs from it into its interpreter when that holds another
  release, and `snap.py` refuses any other installed release or Python minor.
- Make a local `.venv` in the checkout (`uv venv --python 3.12 .venv`) or point `QUANTLIB_ORACLE_PYTHON` at an
  existing venv with the pinned release. With neither, `snap.sh` refuses rather than installing into a system Python.

## Commands

```sh
tools/quantlib-oracle/snap.sh --write
tools/quantlib-oracle/snap.sh --check
bazel run //tools/quantlib-oracle:snap -- --check
```

## Case families

### `multicurve` (2 cases, 6 scenarios)

Curve sets that form a dependency cycle, so no single sequential bootstrap can build them. Each case writes the
instrument equations in terms of `x_j = -ln D(knot_j)` so a database can evaluate them with no QuantLib:

```text
sum over the instrument's terms of (c0 + c1 * quote) * exp(sum_j w_j * x_j)  +  k0 + k1 * quote  =  0
```

`snap.py` refuses any scenario whose worst equation residual at QuantLib's knots exceeds `1e-11` on unit notional.
The knots `x` come from QuantLib's curves; the equation coefficients in `cases/*.json` are extracted from QuantLib's
instruments by `snap.py` and verified to `< 1e-11` against QuantLib's knots.

- `multicurve_tenor_basis` (30 knots, 459 terms, scenarios `QUANTLIB_TEST`, `STEEP_WIDE_BASIS`,
  `INVERTED_TIGHT_BASIS`): QuantLib's own `testMultiCurveTwoPiecewiseYieldCurves` from
  `test-suite/piecewiseyieldcurve.cpp` (EURIBOR 3M from FRAs and 3M-against-6M basis swaps; EURIBOR 6M from basis
  swaps and swaps; fixed 2% flat discount curve), solved by `ql.MultiCurve`.
- `multicurve_xccy_usd_csa` (17 knots, 378 terms, scenarios `BASE`, `WIDE_BASIS_STEEP`,
  `POSITIVE_BASIS_INVERTED`): EUR swaps collateralised in USD. The EUR discount curve under USD collateral comes from
  liquid FX-resetting (mark-to-market) ESTR-against-SOFR cross-currency basis swaps
  (`ql.MtMCrossCurrencyBasisSwapRateHelper`, where the resetting USD leg stays at par on the USD collateral curve)
  reading the ESTR curve, and the ESTR curve comes from ESTR OIS discounted on that same EUR discount curve. Solved
  directly by `ql.MultiCurve`.

### `schedule` (6 cases, 12 scenarios)

Schedule generation, business-day conventions, joint calendars, payment lags, fixing offsets, and all six phase-1
day counts (`ACT/360`, `ACT/365F`, `30/360`, `30E/360`, `30E/360_ISDA`, `ACT/ACT_ISDA`). Each case JSON records the
exact inputs and the reference calendar's holiday list covering `[effective - 30 days, termination + 30 days]`.
`dates` come from `ql.Schedule` and `year_fractions` come from QuantLib's `DayCounter`s; `payment_date` (`+lag`,
`Following`) and `fixing_date` (`offset`, `Preceding`) are computed via QuantLib's `Calendar.advance` using our
lag/offset conventions (not read from a QuantLib swap leg), and `calendar_days` is `end - start`.

- `schedule_backward_short_front`: backward generation with a short front stub on `TARGET`.
- `schedule_backward_long_front`: backward generation with a long front stub (`first_date` set) on `TARGET`.
- `schedule_forward_short_back`: forward generation with a short back stub on `US_FED`.
- `schedule_forward_long_back`: forward generation with a long back stub (`next_to_last_date` set) on `US_FED`.
- `schedule_eom_leap_feb` (`EOM_TRUE`, `EOM_FALSE`, `TERM_FEB_28`): end-of-month rule across leap-year February
  (`2024-02-29` to `2025-05-30`, plus `TERM_FEB_28` terminating on `2025-02-28`) on `TARGET`. Asserts `EOM_TRUE` and
  `EOM_FALSE` produce distinct period dates, and compares the identical period `2024-11-29` to `2025-02-28` across
  `EOM_TRUE` (non-termination: `30E/360_ISDA` differs from `30E/360`) and `TERM_FEB_28` (termination: `30E/360_ISDA`
  equals `30E/360`).
- `schedule_joint_cal_conventions` (`UNADJUSTED`, `FOLLOWING`, `MODIFIED_FOLLOWING`, `PRECEDING`,
  `MODIFIED_PRECEDING`): joint calendar `TARGET` + `US_FED` with all five conventions producing distinct schedules.

### `overnight` (1 case, 7 scenarios)

Compounded SOFR coupons (`ql.OvernightIndexedCoupon`) over a sloped discount curve given explicitly as `(date, df)`
knots in `cases/overnight_compounded_coupons.json`, notional `1,000,000`, spread `10 bp`. `rate`, `amount`,
`accrual_days` (under the coupon day count, e.g. `90` for `30/360`), `tau` (`accrualPeriod`), `tau_c` (`sum(dt)`),
and `discount_factor_pay` come directly from `ql.OvernightIndexedCoupon` and `ql.DiscountCurve`. `payment_date` is
computed via `Calendar.advance`, `pv` is `amount * discount_factor_pay`, and `obs_days` and `compound_factor` are
derived by `snap.py`'s independent daily-compounding cross-check (which verifies `rate` and `pv` to relative error
`< 1e-12`).

- `PLAIN`: unshifted, no lookback, no lockout, no payment lag, `ACT/360`.
- `LOOKBACK_5B_NO_SHIFT`: 5-business-day lookback without observation shift.
- `LOOKBACK_5B_OBS_SHIFT_DIFF_DAYS`: 5-business-day lookback with observation shift, chosen so total observation
  days differ from accrual days (making the `tau / tau_c` factor strictly non-unit).
- `COUPON_DC_30_360`: coupon day count `30/360` over `ACT/360` SOFR.
- `LOCKOUT_3B`: 3-business-day lockout.
- `PAYMENT_LAG_2B`: 2-business-day payment lag.
- `SEASONED_PARTIAL_FIXINGS`: seasoned period with explicit deterministic historical fixings stored in the case JSON.

## Books: legend-lite's own tables in, the pricing library's own rows out

A book is rows of the tables the pricing library reads: trades and their versions, a contract's terms and payouts,
curves and their bindings, fixings, calendars, valuations. `books.py` reads those rows, asks QuantLib, and writes its
answers in the columns the library's functions return (`pricing::values`, `pricing::deltas`), so a test compares row
with row. `books.tsv` lists the books:

| Book | Its rows | QuantLib's answers | Held to them |
|---|---|---|---|
| `pricing_v1` | `core/src/test/resources/pricing/book.csv` (114 trades, 33 booked cashflows) | `core/src/test/resources/pricing/quantlib.csv` (1,056 values) and `quantlib-deltas.csv` (2,993 deltas) | `PricingValuesTest` |
| `overnight_terms` | `pricing_v1`'s markets, calendars and fixings, with `books/overnight_terms/trades.csv` in place of its trades (13 trades) | `books/overnight_terms/values.csv` (84 values) | nothing yet: the library refuses these terms as `UNPRICED_TERMS` until version 1's second part |

`overnight_terms` is the overnight rate's other forms: a lookback, a lookback with an observation shift, a lock-out,
both together, an averaged rate, a spread, on SOFR, SONIA and ESTR, under way and yet to start. `mapping/hand.py`
holds each form to a daily calculation written out there, with every day fixed, half of them and none (1e-13 at the
worst); `--check` runs it, so a QuantLib whose words change their meaning is noticed.

```
tools/quantlib-oracle/snap.sh --write | --check          the cases above, then every book
python -I tools/quantlib-oracle/books.py --write [book]  freeze a book's answers and its ledger row
python -I tools/quantlib-oracle/books.py --check [book]  DRIFT, STALE, UNSNAPPED or GONE
python -I tools/quantlib-oracle/books.py compare book rows.csv [tolerance]
python -I tools/quantlib-oracle/books.py curves book
```

- **To add a trade:** add its rows to the book, run `--write`, and read what changed. A frozen answer keeps its digits
  where the new one differs only in the last ones (1e-12 of the value), so a snap on another machine changes the lines
  that changed and no others.
- **To add a book:** one row of `books.tsv`. Any database's rows in the same file format will do, a demo's included.
  A book may be several files: after the first, each is `add:<file>` (its rows join the tables before it, as a test's
  seed is put together) or `replace:<file>` (its tables take their place), so a book of new trades shares another's
  markets and calendars and holds them once.
- **To judge any run:** `compare` takes a file of rows in `pricing::values`' or `pricing::deltas`' columns, from a
  test, a notebook or a demo's DuckDB file, and prints each row that is missing, extra or further off than the tolerance (1e-10 of the larger
  of 1 and the value), and the row furthest apart. It needs no QuantLib.
- **`books.ledger.tsv`** holds, for each book, the digests of its rows, of its answers and of the mapping's code.
  `--check` says `STALE` when any of the three is no longer what the answers were frozen from.

### The mapping, one module for each thing a row describes

| `mapping/` | Reads | Gives QuantLib |
|---|---|---|
| `tables.py` | the book's file | rows by key, and the rows in force on a day as on record at a time |
| `conventions.py` | the words a column holds | its object for each: a day's move, a day count, a weekday, a side |
| `calendars.py` | `CC_CALENDAR`, `CC_HOLIDAY`, `PR_JOINT_CALENDAR` | a calendar of its weekend and holidays, or two joined |
| `curves.py` | `MD_CURVE`, `MD_CURVE_KNOT`, `MD_MARKET` | a curve of a model on a market's day |
| `indices.py` | `MD_RATE_INDEX`, `MD_FIXING` | an index, and the fixings that had arrived by a time |
| `schedules.py` | `PR_RATE_PAYOUT`'s dates and roll | the days a leg's periods start and end on |
| `legs.py` | `PR_RATE_PAYOUT`, `PR_AMOUNT_PAYOUT` | a payout's flows |
| `deltas.py` | `MD_CURVE_KNOT`, and all `values.py` reads | each trade's gain for a basis point on each knot of each curve |
| `values.py` | `TC_TRADE`, `TC_TRADE_VERSION`, `TC_TRADE_PAYMENT`, `PR_TERMS`, `PR_PAYOUT`, the CSA and the bindings | each payout's and payment's worth |
| `names.py` | a curve's knot | its name (below) |
| `hand.py` | nothing | the overnight forms' daily calculation, held to QuantLib's coupon |

A new product is a module and its rows. **A row the mapping cannot give QuantLib is refused by name, never valued as
if the column were not there.** A refused row stops its book: a skipped row would be a missing answer.

| Reason | When |
|---|---|
| `UNSUPPORTED_BY_ORACLE` | a word or a term no module reads yet: a payment at a period's start on a leg that is not a term rate's, a stub's rate other than the index's, an averaged rate with a lookback or a lock-out (QuantLib prices none) |
| `QUANTLIB_DIFFERS` | QuantLib's answer is known not to be the contract's (below) |
| `QUANTLIB_REFUSES` | QuantLib's own error, most often a fixing it was not given |
| `ROWS` | a row that should be there once is there twice or not at all (the terms or the trade's version in force, a value's key); a number that is not one; a flag that is not 0 or 1; a comma in a key |

A curve is built to 60 years from its market's day, and a payment after that is refused.

### Deltas: to a curve's own knots

`pricing::deltas` is what a trade gains as the zero rate at one knot of one curve rises by a basis point, the other
knots staying: a sensitivity to the model's own numbers, not to a quote, since no curve here is fitted. `deltas.py`
has QuantLib value the book with the knot 1 and 2 basis points higher and lower, and puts the two slopes together
(Richardson), so that only rounding is left. A trade's payouts and payments in a currency are one delta; one under
1e-7 is left out. A delta is rounded to 8 places, and is held to 1e-7 of the larger of 1 and itself where a value is
held to 1e-12.

An FRA (`PAYMENT_TIMING` of `PERIOD_START_DISCOUNTED`) pays at its period's start, discounted over the period at the
period's own rate: what `ql.ForwardRateAgreement` pays, written out in `legs.py`, since that class works it out only
for a period that is its index's own.

### Where QuantLib and a contract differ

- **A lock-out's count.** A contract's lock-out of n days uses the frozen rate n times (ISDA's memorandum on
  compounding); QuantLib's `lockoutDays` of n uses it n + 1 times. `LOCKOUT_DAYS` holds the contract's count and
  QuantLib is given n - 1, so a contract's 1 day is no lock-out at all. The case `LOCKOUT_3B` above is QuantLib's 3: a
  contract's 4 days.
- **A period that turns on a day its index does not fix,** with a lookback, a shift or a lock-out: QuantLib and ISDA
  count from different days. A compounded rate that is shifted, with no lock-out, is put together as ISDA counts
  (`legs.shifted`): the rate is QuantLib's over the days from so many open days before the period's start to so many
  before its end, each counted from the day itself, and it is paid on the period's own length. `hand.py` holds that
  to a daily calculation, from open days and from a Saturday to a Sunday. Any other such leg is refused.
- **A shift by no days** (`IS_OBSERVATION_SHIFT` = 1, `LOOKBACK_DAYS` = 0) is no shift. A shift with no
  `LOOKBACK_DAYS` at all is refused.
- **A spread compounded daily** (`COMPOUNDED_WITH_SPREAD`): measured on QuantLib 1.44.1, a coupon wholly ahead with
  10 bp compounded daily is worth exactly what it is with no spread (411,530.15 on 10 million for a year at 4%; by hand
  422,176.11). The spread is counted on the days already fixed and left out of the days forecast. Refused, so this
  form has no oracle here yet.

`mapping/` began as `core/src/test/resources/pricing/quantlib.py` of #449, taken apart by concept, and follows it
through #460 (deltas), #468 (FRAs), and, as of main on 2026-12-27, an overnight rate read some days early and the
cashflows another system booked (`PR_CASHFLOW`, `mapping/booked.py`: each paid over the days its own row says). The
1,056 values and 2,993 deltas that script froze are unchanged: every one is within the tolerance above of what the
mapping gives, and keeps its digits. The script is still there and still writes the same two files; the book
`pricing_v1` gives the same answers from the same rows, so the script can go when its owner chooses.

**Not followed yet:** the script's third file, `quantlib-cashflows.csv` (what each contract still pays, cashflow by
cashflow, for `pricing::cashflows`). A book's answers here are a key and one number; a cashflow is a row of dates
and several numbers, so it needs a kind of answer of its own.

### One name for each market value

`names.py` writes and checks the names proposed on #442: `<ROLE>~<TYPE>~<ASSET>~<CLASS>~<INDEX>...`, where `MD` is
market data (`MD~IR~USD~SOFR-SWAP~5Y`, `MD~FX~EURUSD~SPOT`) and `MM` is a market model's number
(`MM~IR~USD_SOFR~ZERO~5Y`). The tables hold no quotes yet, so the one use today is a knot's name: `books.py curves`
prints each knot of a book by its name, with the discount factor QuantLib reads there, which says whether a value
that is off is off in the curve or in the coupon. Quotes, a fit's knots and sensitivities (`name|name`) are to be
keyed the same way when they come.
