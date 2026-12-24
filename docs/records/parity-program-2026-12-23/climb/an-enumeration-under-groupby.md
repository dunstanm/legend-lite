# An enumeration's property of a `~groupBy` set

**What named it.** `CM_Enum_GroupBy` of the class-mapping generator (25 models): "PropertyMapping 'EnumeratedColumn' is not
supported under ~groupBy".

**What was missing.** Only a plain column or expression could be a grouped set's key or aggregate. An enumeration's line is
now the code it reads, grouped as any other, and decoded above the grouping. So two codes of one value stay two groups, as
in legend-engine 4.145.0.

**Tests.** `EnumerationUnderGroupByTest`: a key, an aggregate (`max` of the codes), a key read through a join (legend-engine
fails on that one), a filter on the value and on the aggregate.
