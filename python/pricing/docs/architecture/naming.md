# Naming: one string for every value

Everything the library quotes, fits or differentiates has a name, and the name is its key in a table, a snapshot, a
risk report or a Jacobian (`market/names.py`).

```
<ROLE>~<TYPE>~<ASSET>~<CLASS>~<INDEX>~<INDEX>...
```

| Part | Meaning | Examples |
| --- | --- | --- |
| `ROLE` | which side of a model the value is on | `MD` market data: what the market shows, quoted in transactions and on screens. `MM` market model: a number a model holds, which needs that model's code to interpret |
| `TYPE` | the kind of market | `IR`, `FX`, `IR_VOL` |
| `ASSET` | what it belongs to | a currency `USD`, an FX pair `EURUSD`, a curve or surface id `USD-OIS`, `USD-SABR`, written with dashes as the CSA terms it links to (a curve id `USD_OIS` is named `USD-OIS`) |
| `CLASS` | the instrument quoted, or the quantity held | `SOFR-SWAP`, `TERM-3M-SWAP` (the rate is named, since a currency has several; `OIS-SWAP` or `SWAP` where a quote states no index), `DEPO`, `XCCY`, `SPOT`, `ZERO`, `JUMP`, `ALPHA` |
| `INDEX` | one coordinate each; as many as the value's dimension | a tenor `5Y`, an event code, a date for a dated event |

| Name | Is |
| --- | --- |
| `MD~IR~USD~SOFR-SWAP~5Y` | the 5Y USD SOFR swap par rate |
| `MM~IR~USD-OIS~ZERO~5Y` | a fitted knot of the USD OIS curve |
| `MM~IR_VOL~USD-SABR~ALPHA~6M~12M` | a point of a two-dimensional surface |
| `MD~FX~USDJPY~SPOT` | the market's spot rate JPY/USD, yen per dollar, settling on the spot date |
| `MM~FX~JPYUSD~TODAY` | the model's rate today USD/JPY, the amount of USD for one yen |
| `MM~IR~USD-OIS~ZERO~5Y\|MD~IR~USD~SOFR-SWAP~5Y` | a sensitivity: d(knot) / d(quote) |

Why one string: a table keyed by name needs no schema per kind of value, and a new kind (a correlation curve, a spread
curve) needs no new table or type. Why positional slots: any such table can be grouped by role, type, asset, class or any
index. Why the role prefix: market data and market-model values are different things with similar shapes, and risk is
reported at both levels (to a model's parameters directly, or carried back to market quotes through a calibration's
Jacobian).

Rules: a slot holds no `~`, `|`, `@` or space (`~` separates slots because a slot needs richer text than one word:
`SOFR-SWAP`, `USD-OIS`, a ticker such as `BRK.B`; `@` is kept for a quote-side suffix such as `@bid`); a float is not an index (use a tenor, a date or a
code). `market_name`, `model_name`, `sensitivity_name` build names and `parse_name` splits them.

A name means the same on every valuation date. A curve pillar, a quote and a grid's expiry are named by tenor, never
by date: the date is data on the row, so risk and fitted values join by name across a run of as-of times.
`tenor_label(start, end)` reads the label off two dates (business days below a week, whole weeks below 26 days, otherwise the
nearest whole month, in years when whole), so a spot lag or a business-day adjustment does not move it. A knot's and
an expiry's tenor is from the valuation date; a quote's is from its effective date to its maturity. Two pillars that
read as one tenor are refused (`pillar_labels`), not merged. Below a week the count is of business days, so the next business day is `1B` on a Friday as on a Monday (weekdays,
unless a calendar's own test is passed for its holidays). Limit: a dated pillar (a meeting, a futures expiry) has no
tenor; give it its own name (`param_ids`).

Every parameter of a parameter map is named this way, and the calibration engine refuses one that is not.

An FX pair is written UNDER then OVER, and its rate is OVER/UNDER, an amount of OVER for one unit of UNDER: `USDJPY`
is JPY/USD. The market's spot is named in the market's direction; the model's rate today is always held as USD/CCY and
its name carries the pair (`JPYUSD`), so the name says which way up the number is (`model_and_store.md`, FX).
