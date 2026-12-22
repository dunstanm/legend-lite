# Volatility, variance time and rate options

## Variance time

Option time is not calendar time. A surface's clock is a sum of layers of knots, each with a cumulative effective time
and a slope: a base layer weighting weekends and holidays, and event layers adding jumps. The clock is absolute: a
layer starts at or before the valuation time, and variance time from the valuation to a target is the layer's
cumulative time at the target less its cumulative time at the valuation. So one clock serves every valuation time
from its first knot on; a clock that starts after the valuation is refused. A surface with no clock is refused: calendar time is one explicit row with
slope 1.0. Beyond the clock's horizon the slope is 1.0.

## Surfaces

`MM_VOL_BINDING` picks the model per `(model, currency, index)`. `MM_VOL_POINT` is a grid over expiry and the
underlying's tenor (`TENOR_MONTHS`: a swaption's swap tenor; a caplet's index tenor or a futures option's contract
tenor once those products land). Volatility interpolates in total variance over clock time and linearly in tenor,
flat outside the grid.

| Model | Formula |
| --- | --- |
| `NORMAL` | Bachelier; shift must be zero |
| `SHIFTED_BLACK` | Black-76 on shifted forward and strike |
| `SABR` | Bachelier on the normal vol from SABR parameters |

All three are evaluated in the database with `meta::legend::lite::erf`. Cash settlement uses the cash annuity, with a series
expansion near a zero rate. The same formulas in Python exist only in the tests.

## Rate options

`pricing::rateOptionPvs` prices a European option on a rate from one row per option and scenario: the forward, the
strike, call or put on the rate, a scale (an annuity, or an accrual times a discount factor), the expiry and tenor
that find its volatility, and its lifecycle. It owns the vol lookup, the formulas, the exercise lifecycle and the
refusals, each refusal naming the product. `pricing::swaptionPvs` is the swaption's par rate and annuities
(`swaptionForwards`) passed to it, a payer swaption being a call on the swap rate.

It also takes the points to interpolate vol at: currency, index, expiry and tenor, read from the trades' own terms. The
vol is then applied to each option's live forward. The two inputs are separate because a grid point does not depend on
the forward, and today every read of the priced rows writes their whole query again.

An option on a rate future fits as the core stands: the future's convexity-adjusted rate, a scale of one where the
premium is margined, a call on the price being a put on the rate. Caps and floors do not yet. The core takes one
row per trade id; a vol binding is per `(model, currency, index)`, so a caplet surface cannot sit beside a
swaption surface on one index; variance time is the clock at expiry, where a caplet on a rate compounded in
arrears needs its own; and an expired option waits for a recorded decision.

## Exercise lifecycle

| State | Value |
| --- | --- |
| before expiry | the model value; a decision is not seen before its time (one dated before the expiry is refused) |
| expired, `EXPIRED` | zero |
| expired, `EXERCISED`, physical | the underlying swap on today's forward, until settlement |
| expired, `EXERCISED`, cash | the cash annuity at the recorded settlement rate; refused while none is recorded |

A decision is an event with its time (`PR_EXERCISE_EVENT`; the expiry, unless given), read as of the valuation time:
a scenario before it prices the option as live, so the same rows price a trade before and after its expiry in one
query. An expired swaption with no decision seen is refused whatever its settle date. After settlement a decided
swaption leaves the query; an exercised physical one must be rolled as cashflows. A scenario always
has an as-of time: given only a date, it is that date at the run's cut (`dates/asof.py`), never midnight.

## SABR

Hagan (2002) normal SABR with Obloj's correction, `beta` from 0 to 1; negative forwards and strikes at `beta = 0`.
Series expansions cover the points where the formula is 0/0: forward equal to strike, `beta` near 1 and `z` near 0.
`MM_SABR_POINT` parameters interpolate linearly in calendar expiry and tenor, while the normal-vol grid interpolates in
total variance over clock time.

*Checked by:* three values computed in 50-digit arithmetic outside the package
(`test_sabr_normal_vol_seams_and_golden_values`).
