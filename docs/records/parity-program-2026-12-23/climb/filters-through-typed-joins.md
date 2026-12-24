# A `~filter` through typed joins (10 tests)

**What the rows named.** 10 tests refused with "an inner-joined mapping ~filter whose condition is true of an absent
value".

**What was wrong.** A class mapping's `~filter` through joins was taken for an `(INNER)` one as soon as its first join
had a type, `(OUTER)` too, and an `(INNER)` one was planned as a left join with the condition after it. That is right
only where no null passes the condition. Two of the conditions a null passes were not known as such, and kept rows
whose join had found nothing, with no error: `not(LABEL = 'Prime')`, and two columns compared that are both null.

**What changed.** Each join keeps its own type. A leading `(INNER)` join drops the rows it finds no match for: its own
condition is added to the filter's wherever a null would pass that. An `(OUTER)` or untyped one keeps them. The store
function `nullSafeEqual`, which such conditions use, is known.

**Refused where `main` answers.** An `(INNER)` join after an outer one, where a null passes the condition:
legend-engine nests the two (`orders LEFT JOIN (allocations INNER JOIN accounts)`), so an order with one allocation
that has an account and one that has none is one row there. Lite's plain left joins made it two.

**How the rows moved.** All 10 are `same`, from refused.

**Tests.** `FilterThroughJoinsTest`: every condition over every typing, its answers legend-engine's own.
