# shift-left-of-a-negative

| id | kind | legend-pure / legend-engine | lite | why, decided by | evidence | owner |
|---|---|---|---|---|---|---|
| shift-left-of-a-negative | outcome (`bitShiftLeft` of a negative Integer on DuckDB; PROPOSED 2026-12-24, waits on the owner's word) | legend-pure's `bitShiftLeft` is Java's `<<` on a long, so `-1->bitShiftLeft(1)` is `-2`. legend-engine's DuckDB SQL is the database's `<<`, which refuses a negative left operand ("Cannot left-shift negative number -1"), so a query fails when any of its rows holds one (F78) | lite answers `-2`, in every edition | an answer where legend-engine has none: no query that legend-engine answers is answered otherwise. A count past 62 at legend-engine's door is still the database's own (`0` shifted by 70 is `0`; any other value raises) | `ExtendCheckerTest.BitwiseExtend`; `stress::VP_BitShiftLeft`, `VN_BitShiftLeft`, `VF_BitShiftLeft` | |
