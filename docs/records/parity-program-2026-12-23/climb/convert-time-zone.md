# convertTimeZone in a query (no corpus test)

**What was missing.** `$x.at->map(t|$t->convertTimeZone('Asia/Tokyo', 'yyyy-MM-dd HH:mm:ss'))` was refused, "which the
platform does not carry yet". A relational mapping's `convertTimeZone` was answered already.

**What changed.** The function is declared with legend-engine's signature (dateExtension.pure), whose body is
`format('%t{[zone]format}', time)`, and lowered by the rule lite's `format` has for that text. Legend-engine 4.145.0's
answers are the test's: a summer and a winter instant, in zones each side of UTC, projected and in a filter.

**A mapping's too.** It read its format as the parse functions do, so `hh` was the 24-hour hour, a quoted `"T"` kept its
quotes and `dd/MM/yy` answered `04/06/yy`. It takes the same rule now.

**Found beside it.** `SSSSSS` wrote the milliseconds twice, in `format`'s `%t` as well. A run of three, six or nine is one
fraction; another count is refused by name.

**What is left.** Refused by name: a two-digit year, a month's or a weekday's name, and `SSS` on H2.

**Test.** `ConvertTimeZoneIntegrationTest`, on DuckDB and H2; SQLite has no time zones.
