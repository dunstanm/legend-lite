# 2026-12-23 — the reference lane re-blessed: a `from()`'s runtime kept as written until it is inlined (ten more calls seen)

Branch `claude/optimistic-clarke-4jpkaz` (PR #469). `//spec:update_reference_lane_test` moved, and every moved line has
one cause: where a `from()`'s runtime is a value that may hold a model connection, the typed tree now keeps that value
(`TypedFrom.runtimeValue`), until the inliner has read its connections. Until now the type checker read the value and
dropped it, so the calls written inside it were in no typed tree. No node that was there has gone.

| line | was | now | cause |
|---|---|---|---|
| AGREE | 80,603 | 80,610 | seven of those calls, typed as the reference types them |
| ABSENT | 81,328 | 81,321 | the same seven: `getRuntimeWithModelConnection` 2 -> 0, `runtime` 6 -> 4, `runtimeM2M2R` 2 -> 0, `sourceRuntime` 1 -> 0 |
| EXTRA | 18,534 | 18,535 | one `plus`, the `'data:application/json,' + $sourceFirms` of `chainWithFilter`'s runtime |

The other two of the ten are in `core_external_format_json`, whose functions the lane does not compare.

The four `runtime` calls still absent are `testPaginated.pure`'s: that runtime holds no model connection, so it is read,
and dropped, where it is typed, as before.
