# toOneMany over stored objects

**What was wrong.** `x|$x.tasks.title->toOneMany()` in a projection answered the right number of rows, each value in a list
of one, and an aggregate over it (`count`, `sum`, `joinStrings`) was refused. `Person.all()->toOneMany()->project(...)` was a
raw database error.

**What legend-engine does** (probed on 4.145.0): it passes over the call inside a store query, as it does over `toOne()`.
Every form answers what the same query without it answers.

**What changed.** The resolver takes the call off stored objects, and off what a query reads from them, before anything else
reads the query (`ChainNormalizer.withoutToOneMany`). A list the query wrote keeps its check, whatever a
condition around it reads.

**Not here.** `exists` and `forAll` over the values of a property that holds one in each object (`$x.tasks.title`, `$x.name`)
were a raw database error, and are refused by name now, with the call or without it. With it an `exists` in a filter used to
answer, the call hiding the read; the read itself is being built on its own.

A model-to-model transform's own `toOneMany()` still answers a list of one: legend-engine runs a transform in memory for a
graph fetch, where the call does check, so it is a question of its own.

**Tests.** `ToOneManyIntegrationTest`.
