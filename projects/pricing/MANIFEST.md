# pricing

Layer 4. Depends on **collateral-core**, **core-calendar**, **market-data**, **market-model**, **risk-core** and **trade-capture**. Package root `pricing::`,
prefixes `PR_` / `Pr_` / `pr`. Trades as payouts, booked cashflows, and the calendars their dates roll on. Nothing is
valued yet. The designs are `docs/designs/2026-12-21-pricing-and-risk-architecture.md` and
`docs/designs/2026-12-20-pricing-v1-linear-rates.md`; the booked cashflows are dunstanm's, from #108.

| element | kind | note |
| --- | --- | --- |
| pricing::PrPayout | class | one payment obligation of a trade: its kind and its direction (+1 received, -1 paid); `trade`, `ratePayout`, `amountPayout` |
| pricing::PrRatePayout | class | a leg of coupons: schedule, payment, day count and rate; `index` |
| pricing::PrAmountPayout | class | a known amount on a date |
| pricing::PrCashflow | class | a cashflow another system resolved; `trade`, `index` |
| pricing::PrJointCalendar | class | a joint calendar and one calendar it joins; `joinedCalendar` |
| pricing::PrCalendarDay | class | one day of one calendar: its number among the business days, and its date under each convention |
| pricing::PrPayoutKind | enum | RATE, AMOUNT |
| pricing::PrFrequencyUnit | enum | WEEK, MONTH, TERM (one period from start to end) |
| pricing::PrStub | enum | NONE, SHORT_FRONT, LONG_FRONT, SHORT_BACK, LONG_BACK |
| pricing::PrPaymentTiming | enum | PERIOD_END, PERIOD_START_DISCOUNTED (an FRA's) |
| pricing::PrCouponType | enum | a booked cashflow's: FIXED, TERM_INDEX |
| pricing::Store | store | PR_PAYOUT, PR_RATE_PAYOUT, PR_AMOUNT_PAYOUT, PR_CASHFLOW, PR_JOINT_CALENDAR, PR_CALENDAR_DAY; includes its six dependencies' stores |
| pricing::Mapping | mapping | sets `prPayout`, `prRatePayout`, `prAmountPayout`, `prCashflow`, `prJointCalendar`, `prCalendarDay`; includes its six dependencies' mappings |

Joins: `Pr_PayoutTrade`, `Pr_PayoutRate`, `Pr_PayoutAmount`, `Pr_RateIndex`, `Pr_CashflowTrade`, `Pr_CashflowIndex`,
`Pr_JoinedCalendar`.

## How a product is booked

| Product | Payouts |
| --- | --- |
| swap | 2 rate, one of each direction |
| FRA struck at K | 1 rate: frequency `TERM`, timing `PERIOD_START_DISCOUNTED`, spread -K |
| deposit | 1 rate (frequency `TERM`) and 2 amount: the principal out, and back |

## Conventions

- **Nothing defaults:** a payout states every convention it uses. A column is null only where another says it has no
  meaning: an end date where a tenor is given, a frequency's length at `TERM`, a spread on a fixed coupon, a lookback on
  a rate that is not overnight.
- **A payout's amounts are unsigned:** its direction is `PR_PAYOUT`'s.
- **A trade's CSA** follows the usual route `(CB_BOOK.LEGAL_ENTITY_ID, TC_COUNTERPARTY.ENTITY_ID) ->
  COL_CSA_APPROX.CSA_APPROX`, overridden only when `TC_TRADE.SIDE_LETTER_CSA` holds another simplified regime code
  (`USD-OIS`, `USD-GOV`, `EUR-OIS`, etc.). Both drive `MM_DISCOUNT_BINDING`, so no table here holds one.
- **`PR_CALENDAR_DAY`** is built once, from core-calendar's weekends and holidays. A date is unadjusted by not being
  looked up.
