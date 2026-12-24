# convertTimeZone in a query (no corpus test)

**What was missing.** `$x.at->map(t|$t->convertTimeZone('Asia/Tokyo', 'yyyy-MM-dd HH:mm:ss'))` was refused, "which the
platform does not carry yet". A relational mapping's `convertTimeZone` was answered already.

**What changed.** The function is declared with legend-engine's signature (dateExtension.pure) and lowered by the rule
the mapping's has. Legend-engine 4.145.0's answers are the test's: a summer and a winter instant, in zones each side of
UTC, projected and in a filter.

**Found beside it.** A format's letter that lite does not read was written as itself: `dd/MM/yy` answered `04/06/yy`, in a
mapping too, where legend-engine answers `04/06/24`. It is refused by name now. A two-digit year is the gap left: it
needs a spelling in each of 13 dialects.

**Test.** `ConvertTimeZoneIntegrationTest`, on DuckDB and H2; SQLite has no time zones.
