# The store's `sqlNull()` in an arm of a `case`

**What was wrong.** A property mapped to `case(c, v, sqlNull())` (or `if`), found while reading other rows; no corpus
service had one. Over a number or a date the value read right, but `isEmpty` was false of it on every row. Over a text
the property was refused, and `coalesce` over such a case failed. A property mapped to `sqlNull()` alone was refused.

**Why.** `sqlNull()` is declared to answer an instance of a class, so the choice between it and a value was typed `Any`,
which is held as a JSON document, and its null as the document `null`, which is there.

**What changed.** Where a mapping's `case`, `if` or property chooses `sqlNull()`, it is Pure's `[]`: no value, of the
other arm's type.

**A second wrong answer, on the same road.** A String mapped to `case(K = 'A', 'yes', null)` has the shape of an
enumeration's decode, and a comparison of it with a String was written over the column the CASE reads: `s == 'A'` kept
the row whose value is `'yes'`, and `s == 'yes'` kept none. That rewriting is now only an enumeration's.

**Tests.** `StoreNullArmIntegrationTest`; 34 new corpus services (`UO_Arm*`): the last arm and the first, over a number,
a text, a date and an enumeration, projected, tested for absence, compared, sorted and grouped.
