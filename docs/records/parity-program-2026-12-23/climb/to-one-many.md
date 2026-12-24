# toOneMany over stored objects

**What was wrong.** `x|$x.tasks.title->toOneMany()` in a projection answered the right number of rows, each value in a list
of one, and an aggregate over it (`count`, `sum`, `joinStrings`) was refused. `Person.all()->toOneMany()->project(...)` was a
raw database error.

**What legend-engine does** (probed on 4.145.0): it passes over the call inside a store query, as it does over `toOne()`.
Every form there answers what the same query without it answers.

**What changed.** The resolver takes the call off stored objects, and off what a query reads from them, before anything else
reads the query (`ChainNormalizer.withoutToOneMany`). A list the query wrote keeps its check, whatever a
condition around it reads.

**Not here.** Where `exists` or `forAll` asks the call's plain values straight, the call stays, and the query answers as it
did: without it those two cannot read such values inside a row yet. That read is being built on its own. `forAll` is asked
of a joined row at a time there, a wrong answer that stands until then. A call over a value the query computes from a stored
one (`$x.name->toOne()->toUpper()->toOneMany()`), or over an `if` with a written branch, still answers a list of one.

A model-to-model transform's own `toOneMany()` still answers a list of one: legend-engine runs a transform in memory for a
graph fetch, where the call does check, so it is a question of its own.

**Tests.** `ToOneManyIntegrationTest`.
