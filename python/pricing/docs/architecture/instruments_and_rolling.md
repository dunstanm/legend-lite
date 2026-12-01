# Instruments and rolling

A spec is the trade's terms. *Rolling* a trade expands those terms into the rows the pricing library reads: schedules
are generated, dates adjusted for the calendars' current holidays, and the year fractions that depend on them computed.
The database sees only the rows.

Rolling is a start-of-day preparation for pricing, not the booking of a trade: execution, the legal record between
counterparties and accounting live elsewhere. A trade is rolled again after a life-cycle event: a swaption exercised
into a physical swap, a trade moved from bilateral to cleared and so to another CSA, or a holiday change that moves a
date.

| Spec | Becomes |
| --- | --- |
| `SwapSpec` (fixed against a term index) | fixed and `TERM_INDEX` cashflows |

## Defaults that are refused or fixed

- A discount binding with no CSA means the currency's own collateral; it never picks another currency's curve.
- A CSA is one upper-case code (`normalize_csa`): trimmed, upper-cased, and refused if it is empty or holds a space,
  `.`, `,`, `|` or `-`. It is written into curve and parameter names and into keys, which use those characters. The
  trade and the discount binding hold to the one rule, so the two sides of the join are spelled alike.
- A swap that names no frequencies takes its currency's (`DEFAULT_SWAP_FREQS_BY_CCY`, fixed / float): USD 1Y / 3M,
  EUR 1Y / 6M, JPY 6M / 6M. A named term index gives the floating side its own tenor. A currency with no entry is
  refused unless both are given; it is never given another currency's (AUD has none: its convention turns on the
  tenor). From the calibration slice a swap quote resolves through the same rule (`resolve_swap_freqs`), so a curve
  fitted to default quotes prices a default trade on the same index.
- A fixing lag after the accrual start is refused.
- An index whose tenor contradicts the leg's frequency is refused.

## Running a query

`engines/pure_runner.py` holds one compiled plan per query, builds one Arrow table per store table with the store's own
schema, registers them in `ll.Frames`, and runs the plan on DuckDB. A refusal the database raises is re-raised as `PricingRefusal`
(see [error handling](error_handling.md)).
