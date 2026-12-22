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
