# The model-to-model matrix (212 new services)

**What was missing.** The corpus had 34 model-to-model services, each a feature by itself; none crossed how a property is
computed with how it is used, which set it comes from and how that set is reached.

**What it is.** `scripts/corpus/m2m_cross.py`: 17 ways of computing a property (a copy, a condition, a function of
yours, a value through a link, a count, a sum, an enumeration, a constant) by 15 uses (projected, computed on, filtered
six ways, grouped, totalled, sorted, distinct, fetched as a graph), over six shapes of Pure set (plain, two with a
`~filter`, a union, routed by set id, included), reached as itself, through its own source, through a to-one link and
through a to-many one, one or two Pure mappings deep. The services cover every pair of those choices, and the answers
are the corpus's own calculator's.

**Legend-engine 4.145.0.** 104 of the 212 pass. Each of the other 108 has one cause in `quarantine.py`: 33 are unions
over a chain (F86), 24 a nested set's `~filter` (F160, new), 15 a count or a sum in a transform (F162, new), 13 `size()` over
a filtered to-many end (F43), 13 a value computed on an object that is not there (F8, F54, F68), 4 a sum of nothing (F82), 2
a filter through a link to a filtered class (F161, new), 2 a source's derived property in a graph (F84), and one each of F87 and
F163 (new). 31 of the 108 are wrong answers with no error.

**Lite.** 163 pass, 49 are refused by name, none is wrong (39, 173 and none before the design's steps 1 and 2, which
plan a query over a mapped class as a query over its source: `docs/designs/2026-12-23-model-to-model-as-source-queries.md`).
The 49: 30 a navigation to a class whose set is a union of Pure sets (the design's step 4); 12 a transform that sums
values that may be none (Pure's sum of none is 0, the database's is no value: F82, a ruling of its own); 4 an
aggregate or an `exists` over a navigation of a navigation, which the relational path refuses too; and one each of a
constant read through a to-many navigation, a graph's child that is a filtered list, and a list of objects projected as
a value.
