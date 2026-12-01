# Curve layers and left-only interpolation

A curve is the sum of its layers' integrated rates, `I(t) = sum over layers`, so `P(0, t) = exp(-I(t))`. Layers live on
their own knot dates: a base of benchmark zero rates, central-bank jumps and spreads combine without re-gridding each
other.

## The rule: interpolation is left-only

A discount factor between two knots depends on those two knots and on knots to their left, never on a knot to the
right of its segment's end.

With benchmarks at 1, 2, 5, 7, 10 and 15 years, the discount factor at 7.5 years has risk to 5, 7 and 10 and none to
15. A benchmark's risk stays at the benchmarks that bracket it and the ones before, which is where it is hedged.
Smoothness comes from the left, and no global fit is solved: a move in the 15 year point cannot reach the 7 year
segment. A symmetric spline (a natural cubic, a centred local cubic) breaks the rule and is refused by name.

| Method | `I(t)` between two knots | Knots it reads |
| --- | --- | --- |
| `LOG_LINEAR_DF` | linear: a flat forward | the segment's two |
| `LINEAR_ZERO` | zero rate linear | the segment's two |
| `LINEAR_DF` | discount factor linear | the segment's two |
| `QUAD_LOCAL` | the quadratic that starts at the slope of the chord before it and meets its next knot | the segment's two and the one before |

`QUAD_LOCAL` is the default of the layer builders. Its first segment starts at its own zero rate. Past the last knot
the forward is flat at the last chord's slope, so a date beyond the curve reads the last two knots.

## The database writes the curve from the knots

Nothing is stored beside a knot's zero rate. `pricing::evalQuadLocalRate` takes the knot before a segment beside
its own two (one more lagged knot in the segment relation), so:

- moving a knot is rebuilding the curve: a zero-rate bump changes one number and the database does the rest;
- the calibrator solves a `QUAD_LOCAL` curve's knots like any other method's, and the curve reprices its quotes;
- a sectioned layer is its knots: each segment takes the method of the knot it starts at. With a log-linear front the
  first `QUAD_LOCAL` segment starts at the front's forward rate, so the forward is continuous across the cutoff.

A step-jump layer (`StepJumpLayer`) is ordinary `LOG_LINEAR_DF` knots: the integrated rate is linear between jump
dates, so there is a knot at each jump date and one closing knot, which carries the final step.

Past the last knot a `LOG_LINEAR_DF` layer holds the zero rate flat, so the step layer's closing knot stands 100 years
after the last jump: every date a trade can reach is between knots.

## Bumps

A zero-rate bump at knot `i` moves that knot. Under `QUAD_LOCAL` the two segments around the knot move, and the one
after them (which starts at the moved chord's slope); nothing at or before the knot to its left, and nothing past the
next two knots. A parallel bump `b` moves `I(t)` by `b t` at every date: `QUAD_LOCAL` carries a straight line exactly.

*Checked by:* `test_interpolation_is_left_only_a_discount_factor_has_no_risk_to_a_knot_right_of_its_segment` (every
layer method, by the database's own discount factors, each knot moved in a scenario of its own),
`test_a_zero_rate_shift_moves_the_knot_and_the_curve_is_rebuilt_on_it`, and
`test_quad_local_sectioned_and_composite_jump_layers` against an oracle written apart.
