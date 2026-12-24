# A `~groupBy` set over a milestoned table

**What named it.** `CM_GroupBy_Business` of the class-mapping generator (17 models): "milestone filter pushdown through
TypedGroupBy is not supported yet".

**What was missing.** The date's filter is written over the table's own rows, beneath what the mapping does to them; it could
pass a filter, a join and a distinct, and not a grouping. It passes one now: the versions the date selects are what is
grouped, as in legend-engine 4.145.0.

**Tests.** `MilestonedGroupByTest`: two dates that select different versions of one group, a filter on the aggregate.
