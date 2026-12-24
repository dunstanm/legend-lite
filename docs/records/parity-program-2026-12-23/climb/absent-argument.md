# A mapped function of an absent column (no corpus test)

Found by a sweep of every mapping function over columns that are null (137 functions, lite on DuckDB against
legend-engine on H2).

**What was wrong,** each where legend-engine answers null:

- `decodeBase64(T.S)` answered an empty text: the padding is a concatenation, which reads a null as an empty text.
- `substring(T.S, T.N)`, `N` null, answered the whole text: DuckDB's `greatest`, which clamps the start, skips a null.
- `bitShiftLeft(T.I, T.N)` and `bitShiftRight`, `N` null, raised "max bits allowed is 62": the check asked whether the
  count is in range and raised otherwise.

**What changed.** DuckDB's padding is joined by `||`, which a null makes null; the clamp keeps a null start; the check asks whether the
count is out of range. No SQL size pin rises.

**Test.** `AbsentArgumentIntegrationTest`.
