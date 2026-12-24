# toOneMany over stored objects

**What was wrong.** `x|$x.tasks.title->toOneMany()` in a projection answered the right number of rows, each value in a list
of one, and an aggregate over it (`count`, `sum`, `joinStrings`) was refused. `Person.all()->toOneMany()->project(...)` was a
raw database error.

**What legend-engine does** (probed on 4.145.0): it passes over the call inside a store query, as it does over `toOne()`.
Every form answers what the same query without it answers.

**What changed.** The resolver takes the call off stored objects, and off what a query reads from them, before anything else
reads the query (`ChainNormalizer.withoutToOneMany`). A list the query wrote keeps its check, whatever a
condition around it reads.

**Not here.** `exists` and `forAll` over a list of plain values reached through a join are a raw database error without the
call, and so now with it; that read is being changed on its own.

A model-to-model transform's own `toOneMany()` still answers a list of one: legend-engine runs a transform in memory for a
graph fetch, where the call does check, so it is a question of its own.

**Tests.** `ToOneManyIntegrationTest`.
