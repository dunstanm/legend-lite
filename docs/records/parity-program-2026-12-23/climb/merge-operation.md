# A class mapped by a merge operation (2 tests, catalog U4)

**What the rows named.** "all() over a class mapped by several sets": `UO_Merge`, `UO_MergeTds`.

**What was missing.** Lite kept no merge operation, so its class had sets and no root to read.

**What changed.** A merge of relational sets has its sets' rows, as a union has: legend-engine's router resolves both alike
(`router_operations.pure`).

**What is refused, by name.** A graph fetch of it, where the objects its lambda matches would be one object (legend-engine
merges only model-to-model sets there, and fails on relational ones), and a merge of any other sets.

**Tests.** `MergeOperationIntegrationTest`.
