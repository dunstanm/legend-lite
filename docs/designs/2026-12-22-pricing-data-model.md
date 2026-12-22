# The pricing data model, rethought: each fact in one place, stored as the contract states it (2026-12-22)

**Signed off:** Not yet signed off.

This page changes the tables of the two signed pricing pages, `2026-12-21-pricing-and-risk-architecture.md` and
`2026-12-20-pricing-v1-linear-rates.md`. Their products, phases, risk and speed rules stay. #436 put the signed tables
on
`main`. Nothing reads them yet, so changing them now costs one PR.

The user, 2026-12-22: "Deep review or step back and rethink holistically so we get to good expert outcome that is
designed correctly and expertly".

## The problem

#436 built what the two pages ask for. Its tables were then tested against real trades, and compared with how five other
systems describe the same things: CDM, FpML, OpenGamma's Strata, ORE and QuantLib. The tables have six faults. The
evidence is in `docs/records/pricing-2026-12-20/data-model/`.

1. **Some ordinary trades would get a wrong price, and nothing would say so.** 32 kinds of trade were booked as well as
   the table allows, and priced from its columns alone. QuantLib agrees on 22. The other 10 are off by 6 to 25,155 on a
   notional of 10 million, because the table has no column for what makes them different.
2. **A market has no date.** A curve's zero rates and discount factors are measured from the day it was built, and no
   table says which day that was. Friday's curve read on Monday is off by 1,851 on a 5-year swap of 10 million.
3. **A swap's terms have three homes:** `core_instrument::InterestRateSwap`, `trade_capture::TradeLeg` and pricing's
   payouts. Nothing says which is right.
4. **A scenario belongs to one day and one market.** A standing stress, such as rates up 1%, must be entered again every
   day.
5. **A past valuation cannot be run again once a trade is changed.** Payouts are keyed by trade, with no version, so the
   old terms are overwritten.
6. **Results have no home.** The pages name `RSK_SENSITIVITY`, `RSK_STRESS_RESULT` and `PPR_PRODUCT_PRICE`. None of them
   can hold one trade's value under one curve model and one scenario.

## The rulings it rests on

- **Invariant 4:** no fallbacks. What version 1 cannot price is refused by name, so a table must be able to say it.
- **G10, determinism:** a past valuation reruns to the same answer.
- **The project contract** (`projects/CONTRACT.md`): one project a folder, its own prefix, and no cycles.
- **The signed pages:** products as combinations of payouts, conventions as data from closed lists, and "what is stored
  is what is priced".
- It changes no ruling, and adds no difference from legend-engine. It changes two signed designs, so it needs the user's
  word.

## The approach

### Five rules

1. **Each fact has one home,** in the lowest project that owns it. An *instrument* is the contract or the security
   itself: a swap, a deposit, a bond. Its terms belong to it. Who traded it, when and how much belongs to the trade.
   Pricing owns no facts: it is functions over the other projects' tables.
2. **Terms are stored as the contract states them.** Dates are the unadjusted ones, with the roll and each date's own
   convention. What a booking tool can work out, such as an end date from a tenor, it works out before storing.
3. **A table can say what version 1 cannot price.** A choice that every such contract makes has a column, whose closed
   list includes the values version 1 refuses. Anything else sets one flag: this contract has a term these columns do
   not hold. CDM has the same flag. Both are refused by name, never mispriced.
4. **A row that prices is never edited.** A changed contract is a new instrument, and the trade's next version names it.
   A corrected fixing is a later publication. A changed market or curve model is a new id. New collateral terms start
   on a date.
5. **A valuation is not a scenario.** A valuation is a day, a time and a market. A scenario is shocks alone, and can be
   used on any valuation.

### The tables

| Project | Its tables for pricing | What changes from #436 |
|---|---|---|
| `market-data` | indices, fixings, curves, knots and bindings; **`MD_MARKET`**; `MD_CALENDAR_DAY`, `MD_JOINT_CALENDAR` | `MD_MARKET` holds each market's day, which its knots are measured from. The calendar tables move here from pricing, because an index's fixing calendar can be a joint one and market-data cannot read pricing |
| **`instrument-terms`** (new, prefix `IT_`; reads core-instrument and market-data) | `IT_PAYOUT`, `IT_RATE_PAYOUT`, `IT_AMOUNT_PAYOUT`, `IT_CASHFLOW` | Pricing's payouts and booked cashflows move here, keyed by `INSTRUMENT_ID` in place of `TRADE_ID` |
| `trade-capture` | `TC_TRADE_VERSION`, `TC_ENTITY_CSA` | Each version of a trade names its instrument, side, book, counterparty and own CSA. A pair's CSA has the date it starts from, in its key. `TC_TRADE_LEG` keeps packages of several instruments, and loses its start and end dates, rate, index, spread and direction |
| `risk-core` | **`RSK_VALUATION`**; scenarios, their sets and shocks | `RSK_VALUATION` takes the day, the time and the market back from the scenario: it is #108's `PR_SCENARIO` under a truer name. A scenario's severity, horizon and owner become optional, since a bump has none. A shock's `IS_RELATIVE` goes, since `SHOCK_TYPE` says the same |
| `core-book` | a book's legal entity | none |
| `pricing` | none | The library's functions only |

**Why the terms go with the instrument.** CDM and Strata both keep a contract's terms with the product, and the
 quantity, price and parties with the trade. This repository half does already: a trade must name its instrument, and a
 swap is one.
- A bond's terms are entered once, not once for every trade in it.
- A swap that is cleared, transferred or shared between funds keeps its terms. Only its trades change.
- Phase 2 builds curves from quotes on instruments that nobody has traded, and an option's underlying is an instrument.
- A swap trade needs no made-up values. It is a quantity of 1 in its own instrument, at the price paid for it, usually
  0. Ending 40% of it early is a new version with a quantity of 0.6. This settles the architecture page's open decision
  on the trade's columns.

A payout's direction is as the trade's buyer sees it. So a trade's value is its side, times its quantity, times its
instrument's value.

### A leg of coupons: `IT_RATE_PAYOUT`

New columns are in bold. Values marked * can be stored, and version 1 refuses them by name.

| It says | Columns |
|---|---|
| What | currency, notional |
| Its dates | start, **first regular date**, **last regular date**, end. They replace the stub's kind and the tenor |
| Its periods | frequency; **roll rule** (a day of the month, the month's end, or IMM's third Wednesday); roll day. The rule replaces the end-of-month flag |
| How it accrues | calendar, convention, **start date's convention**, **end date's convention**, day count (with **30E/360 (ISDA)**) |
| When it pays | timing, lag, calendar, **convention** |
| Its rate | a fixed rate; or an index, a spread, **a fixing offset** and **the stub's rate** (the index's own, or interpolated*) |
| An overnight rate | **method** (compounded, compounded with its spread*, averaged*), lookback, observation shift, lock-out |

- **The flag is `IT_PAYOUT`'s `HAS_OTHER_TERMS`.** On any payout, it refuses the whole instrument. A falling notional, a
  floor, a rate set at a period's end and a right to end the swap early all set it, until their phases give them
  columns.
- **The roll day is always stated,** so an adjusted end date entered by mistake does not fit the roll, and is refused.
- **An FRA stores its fixed rate as a fixed rate,** beside its index. #436's page books it as a negative spread.

### How a valuation reads them

```
 a valuation: day, time, market --+
 a scenario: shocks --------------+--> each curve's knots, shocked --> discount factors, forward rates --+
 a curve model: curves, bindings -+                                                                      |
                                                                                                         v
 the trades in force at that time --> instruments --> payouts --> coupons (dates only) --------------> values
                                  --> the CSA: the trade's own, else its two entities' --> the discount curve
```

- **A value is keyed by valuation, curve model, scenario, trade and currency.** A book in several currencies is not
  summed until phase 2 brings FX rates.
- **A valuation's day must be its market's day,** or it is refused by name (`MARKET_DATE_MISMATCH`). Carrying a market
  to a later day needs a rule, and different rules give different values. The rule comes with phase 2's P&L explain.
- **Every time is UTC,** as the platform's DateTime already is.
- **Two shocks that move one curve's same pillar are refused** (`INVALID_SHOCK`), whichever risk factors they name.

### Later phases add tables and columns, and change no key

| Phase | What it adds |
|---|---|
| 2 | a table of dated steps, for a notional, a rate or a spread that changes; bonds, in the same payout tables; FX settlements; quotes, by market and instrument |
| 3 | an option payout and its exercise times; volatility points, keyed as knots are |
| 4 | a credit payout; credit and inflation curves |
| 5 | several exercise times for one option |
| 6 | a scripted payout; a trade's netting set, from legal-netting |

### Three corrections to version 1

- **An overnight coupon's growth is P(start)/P(end) only when its index fixes on both days.** Otherwise it is compounded
  by days. SOFR does not fix on Good Friday, when New York banks are open, and the shortcut is then off by up to 0.28 on
  10 million, against the 0.001 version 1 promises.
- **A lock-out of n days uses the frozen rate n times,** as ISDA's memorandum and Strata have it. QuantLib uses it n + 1
  times, so a contract's n is QuantLib's n − 1.
- **30E/360 (ISDA) is on version 1's list.** dunstanm's frozen cases (#441) cover it.

## What it will not do

- **Price more than version 1's products.** Averaging, interpolated stubs and falling notionals can be stored or
  flagged, and are refused.
- **Keep a calendar's history.** A holiday announced later moves a past valuation: up to 43 on 10 million in one test.
- **Say whether a shock moves a zero rate or a quote.** Version 1's rates factors are zero rates. Phase 2 adds quotes,
  and a column to tell them apart.
- **Design the result tables.** Version 1's risk PR does, at the key above.
- **Change `core-instrument`.** The compiler's stress model is linked to it. Its swap columns stay as a headline, and
  pricing never reads them.

## Considered, and not chosen

- **Payouts by trade and version.** It works for swaps, and one of the two researchers preferred it. But every trade in
  a bond would copy the bond's terms, and an instrument that is quoted and never traded would have nowhere to go.
- **A column for each of the 35 or so terms the other systems hold.** Version 1 would only refuse most of them. The flag
  does that now, and each gets its column in the phase that prices it.
- **Legend's milestoned tables, for history.** The library reads tables directly, for speed, and milestoning applies to
  classes. Only two tables need history by time, and a trade's versions already have it.
- **Payouts left in `pricing`.** Settlement, trade events and phase 2's curves need terms and not the pricing library.

## The proof

- **Before building,** in the record: 27 of the 32 trades priced exactly from the proposed columns, the other 5 refused,
  and none wrong; the dates two filed contracts print (61 of 61, and 60 of 61, where the bank's own calendar differs);
  and all 12 of dunstanm's frozen schedules.
- **In the tables' PR:**
  - every project compiles alone, and all of them together;
  - `PricingTablesTest` books those trades, and reads every column back with a value of its own, on DuckDB, H2 and
    SQLite;
  - a changed trade is read as it was before the change and after it;
  - one stress is used on two days.
- **In version 1's PRs:** the 27 trades against QuantLib, the 5 refusals, and dunstanm's frozen cases.
- No existing test's expected answer changes.

## Tier and landing

- **Tier 2:** a design. It lands on the user's word, with the two signed pages amended to match.
- **Then one PR changes the tables,** with no valuation. dunstanm stays the author of what they wrote.
- **Then version 1's three PRs,** as designed.

## Questions for dunstanm

1. Terms by instrument: does anything on a desk need them by trade?
2. The names, here and in #436.
3. Lock-out: is ISDA's count of days the one to store? #441's `LOCKOUT_3B` would then be a contract's 4 days.
4. All three filed contracts we found have a falling notional or an averaged rate. Should either come before phase 2?
5. Is a stub's rate between two tenors common enough to be in version 1?
