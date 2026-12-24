# tail and init over a class's objects

**What was wrong.** `Person.all()->sortBy(x|$x.id)->tail()->project(...)`, and `init()`, were a raw database error. Over two
sorts (`->sortBy(a)->sortBy(b)`), the objects the later sort holds equal are in the earlier sort's order; main left that
order to the database, and `last()` and `reverse()` turned only the later sort round.

**What changed.** `tail()` of stored objects is their `drop(1)`. `init()` is the order turned round, its first dropped, and
the rest sorted back; with no sort beneath it, it is refused in lite's words. The other way round of an order is by every
key of it (`ChainNormalizer.reversed`), and a sort over a sorted source keeps that source's keys as its tie-breakers in one
`ORDER BY` (`Sorts.sortBy`). So `tail()`, `init()`, `last()` and `reverse()` over two sorts answer Pure's rows on every
database, and the sort tests' SQL is smaller (the lean SQL baseline went down).

**The difference.** legend-engine passes over both, and over `first`, `last` and `reverse`: every object comes back. Lite
answers Pure's rows (register: `order-functions-over-stored-objects`, for the owner's word).

**Refused by name.** `tail()` or `init()` followed by a function that reads a to-many property of the objects left: a
`project` or `groupBy` column, a `filter`, a `map` (`->tail()->project([x|$x.tasks.title], ['t'])`). The property's join
would sit beneath the cut, which would then count joined rows. That shape is wrong on main for `take`, `limit`, `slice`,
`drop`, `first` and `last`; it is pull request #393's (a cut before a fan-out), and `tail` and `init` take its rule once it
is in. The refusal is wider than the wrong answers: a `count()` or a `joinStrings()` of the to-many in a column would have
been right. Navigating from the cut (`->tail().tasks.title`) is answered.

**Not here.** `last()` and `reverse()` of objects in no order, still a raw database error; `tail()` of a to-many inside a
property's expression, refused.

**Tests.** `ClassOrderFunctionsIntegrationTest`.
