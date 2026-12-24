# A calendar function in a column (no corpus test)

**What was wrong.** `$x.day->ytd('NY', %2022-11-16, $x.fte)` in a column of a `project` ended in an internal error ("no
scalar lowering registered"). In a `groupBy`'s aggregate it was answered where it stood alone, not under another function.

**What legend-engine answers.** 4.145.0, asked: the value for a row whose date the report's period holds, nothing for
another, in a column, beside other columns, under another function, over a navigation and in an aggregate. In a filter it
fails.

**What changed.** The two calendar rows of a call are joined wherever a column or an aggregate holds it, and the call is
lowered as the value it is (`CalendarAgg`): in a column, and in a group's, a window's and a whole relation's aggregate. A
sorted relation keeps its order. In a filter, a key and a pivot it is refused by name.

**How it was compared.** The 32 functions in 20 forms each (640 queries): the reports' ends on a weekend, in January, at a
year's end and on a day the calendar has not; a filter before; other reducers; other aggregates beside; a navigation; no
date and no value. 574 answer as legend-engine does. 64 legend-engine fails on and lite answers: over a relation's
`groupBy`, and a report's end read from a row. 2 differ in a sum's last digit (`pwa` and `pywa` in January).

**Test.** `CalendarColumnIntegrationTest`.
