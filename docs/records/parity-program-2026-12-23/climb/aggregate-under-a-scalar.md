# A reduce that computes with its reducers (no corpus test)

**What was missing.** `agg(x|$x.v, y|$y->sum() + 1)` ended in an internal error, "aggregate reducer argument of kind
TypedCollection": `plus` is also a reducer (`$y->plus()`), so `+` between two values was read as one over a group.
`y|$y->isEmpty()` and `y|$y->sum() - $y->min()->toOne()` ended in another, "no row scope".

**What changed.** A `plus` written between values is arithmetic. Whether a group holds a value is read off its values'
count. The path for a scalar over one reducer is gone: the path for several takes it.

**Legend-engine.** 4.145.0 answers `$y->sum() + 1` alike (asked over 12 kinds of value, grouped, over no key, over no row
and over TDS). Its `isEmpty` in a reduce is wrong or refused (F40).

**Test.** `AggregateUnderAScalarIntegrationTest`.
