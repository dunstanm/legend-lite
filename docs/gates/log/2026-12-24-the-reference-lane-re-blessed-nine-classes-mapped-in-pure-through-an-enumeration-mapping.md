# 2026-12-24 — the reference lane re-blessed: nine classes mapped in Pure through an enumeration mapping

Branch `claude/optimistic-clarke-4jpkaz` (PR #490). `//spec:update_reference_lane_test` moved, and every moved line has
one cause: a property of a class mapped in Pure may be written through an enumeration mapping, where lite refused the
class. Nine classes of legend-engine's own test mappings are written so, and each now has its mapping function, typed.

| line | was | now | cause |
|---|---|---|---|
| our functions | 16,713 | 16,722 | `Address` in seven mappings of the mapping-feature tests (`meta::pure::mapping::modelToModel::test::mft`), `Synonym` in the two cross-store mappings over JSON (`M2MCrossStoreMapping`, `JsonCrossStoreMapping`) |
| our bodies typed | 17,818 | 17,827 | the same nine |
| ours only | 4,677 | 4,686 | the same nine: a mapping's functions are lite's own |
