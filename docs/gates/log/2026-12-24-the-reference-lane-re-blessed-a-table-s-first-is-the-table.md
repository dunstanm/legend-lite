# 2026-12-24 — the reference lane re-blessed: a table's `first()`, `head()`, `last()` and `at(0)` are the table (553 calls are no nodes now)

Branch `claude/parity-table-first` (PR #525). `//spec:update_reference_lane_test` moved, and every moved line has one
cause: a table is one value, so the type-checker answers the table for a call that picks its one value, and the typed
body holds no node for that call. The lane compares nodes, so it finds none where it agreed before.

| line | moves by | cause |
|---|---|---|
| AGREE | 553 down | the calls below, each now the table it was called on |
| ABSENT | 553 up | the same |
| ABSENT `at` | 542 up | `at(0)` of one table; the relational store's sources write `$result.values->at(0)`, the one table an `execute` answers, 747 times |
| ABSENT `first` | 11 up (a new line) | `first()` of one table |

No body that typed before fails now, no function's count moves, and no other bucket moves. The 553 are calls lite
still reads as legend-pure does: what they answer is the receiver, which the lane has no bucket for.
