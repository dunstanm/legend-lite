# The pricing data model rethought: the evidence (2026-12-22)

The user, 2026-12-22, on the tables #436 had just put on `main`: "Hold on what exactly did we do here? Did we do a deep
audit and review?", and then: "Deep review or step back and rethink holistically so we get to good expert outcome that
is designed correctly and expertly". This record holds the tests and the reading behind
`docs/designs/2026-12-22-pricing-data-model.md`. The scripts are in `scripts/`; they need QuantLib 1.44.1, and nothing
in the build runs them.

## 1. Can a table hold a real trade well enough to price it?

`trades.py` writes each trade as its contract states it and has QuantLib price it. It then books the trade in a table's
columns, as well as a careful person could, and a separate pricer that reads only those columns prices it again. The
two pricers share the curves and the holiday lists, and nothing else.

The errors are in currency, on a notional of 10 million. "Refused" means the row says it holds a term version 1 does
not price. The trades were chosen to cover the kinds a desk has, so the counts say which kinds fail, not how often.

| Trade | #436's table | The proposed table | What #436's table cannot say |
|---|---|---|---|
| SOFR swap, 10 years | exact | exact | |
| €STR swap, 5 years | exact | exact | |
| SONIA swap, 5 years | exact | exact | |
| 6M EURIBOR swap, 10 years | exact | exact | |
| 3M against 6M EURIBOR | exact | exact | |
| Term SOFR swap, 5 years | exact | exact | |
| 5-year swap starting in 5 years | exact | exact | |
| Short first period | exact | exact | |
| Long first period | exact | exact | |
| Short last period | exact | exact | |
| Month-end swap | exact | exact | |
| Paid 2 days late, on two cities' calendar | exact | exact | |
| Four-weekly swap | exact | exact | |
| SOFR, 5-day lookback with shift | exact | exact | |
| SOFR, 2-day lock-out | exact | exact | |
| FRA, 3 months in 3 months | exact | exact | |
| 6-month deposit | exact | exact | |
| Overnight deposit | exact | exact | |
| Starts on a weekend, rolls on the 21st | exact | exact | |
| Accrues modified following, pays following | exact | exact | the payment's own convention (no date differed) |
| Short periods at both ends | exact | exact | (booked as two payouts) |
| First period's rate already agreed | exact | exact | (booked as a known amount and the rest) |
| Rolls on third Wednesdays (IMM) | 6.30 | exact | the roll |
| Matched to a bond: whole coupons, paid on the next good day | 57.19 | exact | the payment's own convention |
| Fixes 5 days before, not 2 | 849.32 | exact | the trade's own fixing offset |
| Start date not moved, the others are | 1,416.71 | exact | the start date's own convention |
| Last date not moved, the others are | 1,605.13 | exact | the end date's own convention |
| First period's rate between two tenors | 844.36 | refused | the stub's rate |
| 3-month rate compounded, paid yearly | 1,833.24 | refused | several resets to a payment |
| Averaged overnight rate | 6,814.51 | refused | averaging |
| Spread compounded with the rate | 18,492.02 | refused | the spread's place |
| Rate set at each period's end | 25,155.34 | refused | when the rate is set |
| **Total of 32** | **22 exact, 10 wrong** | **27 exact, 5 refused, none wrong** | |

The last row's truth has no convexity adjustment. The spread's truth is the definition, because QuantLib's coupon drops
that spread (section 7).

## 2. The dates two filed contracts print

`filed_contracts.py`. Two Term SOFR swaps filed with the SEC print the start of every period:
- [The 2022 one](https://www.sec.gov/Archives/edgar/data/1308208/000156459022016869/ulh-ex102_78.htm) starts on 29 April
  2022, rolls on the last day of each month, and ends on "April 30, 2027, with No Adjustment". **The proposed columns
  give 61 of its 61 dates.**
- [The 2025 one](https://www.sec.gov/Archives/edgar/data/1069533/000143774925028650/ex_859369.htm) starts on 5 September
  2025, rolls on the 1st, and prints its end as 3 September 2030, already adjusted. Booked from the unadjusted 1
  September, the columns give **60 of its 61 dates**. The other is 4 January 2028, where New York banks are open on the
  3rd by QuantLib's calendar: the bank's own calendar differs. Booked with a roll read from the printed end date, they
  give 11.

Both contracts' notionals fall over time. [A third](https://www.sec.gov/Archives/edgar/data/729580/000143774923006172/ex_484277.htm)
averages SOFR with a 5-day lookback and has a floor. So version 1 refuses all three by name, and #436's table would have
taken all three. The rows were read from the filings by a page-extraction tool.

## 3. dunstanm's frozen schedules

`oracle_schedules.py <tools/quantlib-oracle>`, on #441. The proposed columns give the period, payment and fixing dates
of **all 12 schedule scenarios** as QuantLib's frozen answers have them. The cases use explicit stub dates and roll
their payments by a convention of their own, which #436's table has no column for. They also cover 30E/360 (ISDA),
which
#436's day counts leave out.

## 4. A curve whose day no table states

`curve_date.py`. A 5-year SOFR swap of 10 million, worth nothing on the curve's own day. The same dated knots are then
read on a later day, as a table with no curve date reads them.

| | Knots hold discount factors | Knots hold zero rates |
|---|---|---|
| Monday's curve, read on Tuesday | −685 | +253 |
| Friday's curve, read on Monday | −1,851 | +760 |

Nothing raises an error. The zero rates' error comes from the curve's slope, and is nil on a flat one.

## 5. How five other systems describe a leg

Read from their own definitions: CDM 7.14.0 (and the FpML 5.13 types it ships), OpenGamma Strata 2.12.78, ORE 1.8.18 and
QuantLib 1.44.1. "Error" is a researcher's calculation of what leaving the term out costs on one leg of 100 million over
five years at 4%.

| Term | Kept separate by | Error |
|---|---|---|
| Payment convention, apart from the accrual's | all five | the wrong day |
| End date's convention | all five | 11,000 a day |
| Start date's convention | CDM, FpML, Strata | 11,000 a day |
| Roll: a day, month end or IMM | all five; one value in CDM, FpML and Strata | 49 of 61 dates |
| First and last regular dates | all five | the stub at the wrong end |
| Fixing offset of the trade, apart from the index's | all five | another day's rate |
| Averaged or compounded overnight rate | all five | 345,000 |
| Spread inside the daily compounding | ORE, QuantLib | 204,000 at 1% |
| A stub's rate: the index's, or between two tenors | all five | 44,000 at four months |
| Terms not held at all | CDM's `EconomicTerms.nonStandardisedTerms`: "additional economic terms exist that have not been included in the product representation" | |

- **The contract and the trade are separate things.** CDM's `Trade` holds a product, whose `economicTerms` are its
  payouts, and a `TradeLot` of quantity and price. Strata's `SwapTrade` holds a `Swap`, and its `FixedCouponBondTrade`
  holds a bond, a quantity and a price. In this repository `core_instrument::InterestRateSwap` is an instrument
  already, and its note says of a swap's legs that "they are the instrument".
- **Terms are never changed in place.** CDM raises `AssignedIdentifier.version` "each time the transaction terms"
  change; FpML's `VersionedTradeId` has a version and a date. Strata's objects cannot be changed.
- **An empty field is a trap,** because each system fills it differently. For a lookback FpML takes ISDA's default,
  "typically 5"; for an observation shift ORE says yes and QuantLib no.

## 6. How they separate markets, scenarios and valuations

- **A market has a date.** Strata's `MarketData` holds the valuation date, and its `CurveMetadata` none. ORE's market is
  loaded for an as-of date, and when a simulation moves the date it must say how (`ConstantDiscounts` or
  `ForwardForward`). A QuantLib curve has a reference date.
- **A scenario has neither.** Strata's `ScenarioDefinition` is filters and perturbations with names, applied to "a set
  of base market data". ORE's `StressTest` is an identifier and shifts.
- **To run a past valuation again,** everything it read must be pinned: the trades' version, the fixings known by then,
  the market, the curve configuration, the collateral terms and the calendars. Sizes on a similar swap: the discount
  rate up 25bp, 2,391; one holiday added, up to 43; one fixing revised by 1bp, 8.
- **Collateral terms apply from a date.** LCH moved its dollar swaps to SOFR discounting on one, and discounts Mexican
  peso swaps at the dollar rate. So the discount curve is keyed by the trade's currency as well, as #108's binding is.

## 7. Traps for the frozen answers

`overnight.py` and `trades.py`.
- **A lock-out of n days is QuantLib's n − 1.** ISDA's memorandum on compounding: "the final fixing is used a number of
  times equal to the specified number". Strata's `rateCutOffDays` agrees. QuantLib's `lockoutDays` of n uses it n + 1
  times. #441's `LOCKOUT_3B` is therefore a contract's 4-day lock-out.
- **Version 1's shortcut for an overnight coupon is not always exact.** Growth over a period is P(start)/P(end) only
  when the index fixes on both days. SOFR does not fix on Good Friday, when New York banks are open: a period ending
  then is off by 0.04 on 10 million, and one starting then by 0.28. Version 1 promises 0.001.
- **QuantLib's `compoundSpreadDaily` drops the spread** for days still to fix, unless a lookback is set.
- **ORE and QuantLib put a stub at opposite ends** when the contract does not say.

## 8. The standard swaps, as the market trades them

The accrual and payment conventions are modified following in every row. The sources are at the end.

| Swap | Fixed / floating frequency | Day counts | Calendar | Payment lag | Fixing |
|---|---|---|---|---|---|
| USD SOFR | annual / annual | ACT/360 | New York | 2 | US government bond days |
| EUR €STR | annual / annual | ACT/360 | TARGET | 1 | TARGET |
| EUR 3M EURIBOR, 1 year | annual / quarterly | 30/360, ACT/360 | TARGET | 0 | 2 TARGET days before |
| EUR 6M EURIBOR, over 1 year | annual / semi-annual | 30/360, ACT/360 | TARGET | 0 | 2 TARGET days before |
| GBP SONIA | annual / annual | ACT/365F | London | 0 | London |
| JPY TONA | annual (semi-annual also quoted) | ACT/365F | Tokyo | 2 | Tokyo |
| CHF SARON | annual / annual | ACT/360 | Zurich | 2 | Zurich |
| AUD BBSW, 3M to 3 years | quarterly / quarterly | ACT/365F | Sydney | 0 | Sydney, same day |
| AUD BBSW, 6M from 4 years | semi-annual / semi-annual | ACT/365F | Sydney | 0 | Sydney, same day |
| CAD CORRA | semi-annual / semi-annual | ACT/365F | Toronto | 1 | Toronto |
| USD Term SOFR | no published standard found | ACT/360 | New York | 0 | 2 US government bond days before |

An overnight swap of a year or less usually pays once, at its end. Strata's own €STR convention has a payment lag of 2,
where four market sources have 1.

**Sources:** a trade-execution table in [a 2024 CFTC filing](https://www.cftc.gov/filings/orgrules/rules0522241168.pdf);
[the South African Reserve Bank's 2023 survey](https://www.resbank.co.za/content/dam/sarb/publications/media-releases/2023/zaronia-based-derivatives/Market%20conventions%20for%20ZARONIA-based%20derivatives.pdf);
TP ICAP's 2021 templates for [€STR](https://tpicap.com/coexpartners/sites/g/files/escbpb136/files/2021-10/IRP%20MET%20TEMPLATE%20EUR%20OIS%20ESTR%202021.pdf),
[CHF](https://tpicap.com/coexpartners/sites/g/files/escbpb136/files/2021-10/IRP%20MET%20TEMPLATE%20CHF%20OIS%202021.pdf),
[EUR](https://tpicap.com/coexpartners/sites/g/files/escbpb146/files/2021-04/IRP%20MET%20TEMPLATE%20EUR%20IRS.pdf),
[AUD](https://tpicap.com/coexpartners/sites/g/files/escbpb146/files/2021-04/IRP%20MET%20TEMPLATE%20AUD%20IRS.pdf) and
[CAD](https://tpicap.com/coexpartners/sites/g/files/escbpb146/files/2021-04/IRP%20MET%20TEMPLATE%20CAD%20OIS_0.pdf);
[AFMA's June 2024 conventions](https://afma.com.au/getattachment/Standards/Market-Conventions/Sections/Content/Interest-Rate-Derivative-Conventions-2024-06.pdf?lang=en-AU);
[Tokyo Tanshi](https://www.tokyotanshi.co.jp/en/market_report/market_data/tona/swap.html);
and Strata's shipped conventions.

## 9. Do text keys cost too much?

`keys.py`: 100,000 swaps, 6.6 million coupons, grouped by trade on DuckDB 2.0.1 with 4 threads. By a whole number,
52 ms; by a text key of 10 characters, 95 ms; by one of 29, 85 ms; by the long one, numbered first, 43 ms. The library
can number its contracts itself, so the tables keep readable keys.

## What was not checked

- ORE was not run on these trades, and its user guide was not read. What is said of it comes from its schemas and a few
  small runs.
- The TP ICAP templates are from 2021.
- The two filed contracts' dates were extracted by a model reading the page.
- No pricing expert has read this page yet.
