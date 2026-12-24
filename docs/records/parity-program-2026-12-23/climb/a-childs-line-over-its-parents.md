# A child's line of a property its parent maps

**What named it.** The class-mapping generator's wrong answer (lane 5): `p extends [pBase]`, where the parent maps
`firm[f]: @Person_Firm2` and the child `firm ( ... ) Otherwise([f]: @Person_Firm)`, answered the parent's join.

**What was wrong.** A set that extends another took the parent's lines and replaced one only by a line of its own with
the same property and the same target set. An embedded object names no target set, so the parent's join stayed beside
the child's `Otherwise`, and won. The same the other way round (a join over the parent's `Otherwise`), over two levels,
and for a child's line to another set than the parent's (both were then read).

**What changed.** A child's lines of a property stand for it alone, whatever set the parent's went to, as legend-pure
inherits only the lines of a property the child has none of (`allPropertyMappings`). The parent's own lines of a
property the child does not map each stay, as before.

**Tests.** `ExtendedSetOverridesTest`, ten answers of legend-engine 4.145.0: an `Otherwise` over a join (projected,
filtered, fetched), a join over an `Otherwise`, two levels, both an `Otherwise`, a line to another set, one line for the
parent's two, and the parent's two where the child has none.
