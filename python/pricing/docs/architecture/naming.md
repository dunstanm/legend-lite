# Naming: one string for every value

Everything the library quotes, fits or differentiates has a name, and the name is its key in a table, a snapshot, a
risk report or a Jacobian (`market/names.py`).

```
<ROLE>_<SUBJECT>_<MEASURE>.<INDEX>.<INDEX>...
```

| Part | Meaning | Examples |
| --- | --- | --- |
| `ROLE` | which side of a model the value is on | `MD` market data: what the market shows. `MP` model parameter: what a model holds |
| `SUBJECT` | what it belongs to; may contain underscores | `USD_OIS`, `EURUSD`, `USD_SABR` |
| `MEASURE` | one word for what is measured | `QUOTE`, `SPOT`, `ZERO`, `JUMP`, `ALPHA` |
| `INDEX` | one coordinate each; as many as the value's dimension | a tenor `5Y`, an event code, a date for a dated event |

| Name | Is |
| --- | --- |
| `MD_USD_OIS_QUOTE.5Y` | the 5Y USD overnight-index swap par rate |
| `MP_USD_OIS_ZERO.5Y` | a fitted knot of the USD OIS curve |
| `MP_USD_SABR_ALPHA.6M.12M` | a point of a two-dimensional surface |
| `MP_USD_OIS_ZERO.5Y\|MD_USD_OIS_QUOTE.5Y` | a sensitivity: d(knot) / d(quote) |

Why one string: a table keyed by name needs no schema per kind of value, and a new kind (a correlation curve, a spread
curve) needs no new table or type. Why regular splits: any such table can be grouped by role, subject, measure or any
index. Why the role prefix: market data and model parameters are different things with similar shapes, and risk is
reported at both levels (to a model's parameters directly, or carried back to market quotes through a calibration's
Jacobian).

Rules: a token holds no `.`, `|` or space; the measure is one word; a float is not an index (use a tenor, a date or a
code). `market_name`, `param_name`, `sensitivity_name` build names and `parse_name` splits them.

A name means the same on every valuation date. A curve pillar, a quote and a grid's expiry are named by tenor, never
by date: the date is data on the row, so risk and fitted values join by name across a run of as-of times.
`tenor_label(start, end)` reads the label off two dates (business days below a week, whole weeks below 26 days, otherwise the
nearest whole month, in years when whole), so a spot lag or a business-day adjustment does not move it. A knot's and
an expiry's tenor is from the valuation date; a quote's is from its effective date to its maturity. Two pillars that
read as one tenor are refused (`pillar_labels`), not merged. Below a week the count is of business days, so the next business day is `1B` on a Friday as on a Monday (weekdays,
unless a calendar's own test is passed for its holidays). Limit: a dated pillar (a meeting, a futures expiry) has no
tenor; give it its own name (`param_ids`).

Every parameter of a parameter map is named this way, and the calibration engine refuses one that is not.
