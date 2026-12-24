# tail and init over a class's objects

**What was wrong.** `Person.all()->sortBy(x|$x.id)->tail()->project(...)`, and `init()`, were a raw database error.

**What changed.** `tail()` of stored objects is their `drop(1)`. `init()` is the sort turned round, its first dropped, and the
rest sorted back; with no sort beneath it, it is refused in lite's words. Both are written where `last()` over a sort already
was (`ChainNormalizer`).

**The difference.** legend-engine passes over both, and over `first`, `last` and `reverse`: every object comes back. Lite
answers Pure's rows (register: `order-functions-over-stored-objects`, for the owner's word).

**Not here.** `last()` and `reverse()` of objects in no order, still a raw database error; `tail()` of a to-many inside a
property's expression, refused; `init()` after `tail()`, refused.

**Tests.** `ClassOrderFunctionsIntegrationTest`.
