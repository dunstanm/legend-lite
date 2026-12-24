# How a class is mapped, crossed with how a query reaches it (from 2026-12-24)

The design: `docs/designs/2026-12-23-parity-program.md`, part 4. The generator is `scripts/corpus/classmap.py`; its
services are `stress::CM_*` in `99-classmap-services.pure`, and `bazel run //scripts/corpus:parity -- --cause <words>`
lists lite's answers with the rest of the corpus.

- **A model is nine choices:** what the class is read from, how many mappings it has, what its mapping extends, which
  mapping it is written in, how the property asked for is mapped, the mapping's own filter and grouping, its dates,
  what is asked, and a TDS or a Relation. The models are the fewest found that hold every pair of choices the grammar
  can write together, and every three of the number of mappings, `extends`, the place and what is asked. What cannot be
  written, and why, is `why_not`.
- **The answers** come from the calculator in the same file, which computes a model's rows from its choices and the
  tables, and never reads the Pure it writes. `oracle.py` could not: it reads one mapping a class.
- **On legend-engine** 174 of the 182 answer the same. The other 8 are one small model of each shape it fails, F96 to
  F102 in `docs/UPSTREAM_FINDINGS.md`, which the other models leave out.
- **A name says what is special:** `CM_Union_Split_ToOne_Graph` is a union, its parts in an included mapping, an object
  through a join, fetched as a graph; the rest is plain.

One model alone, a file either engine runs:

    python3 scripts/corpus/classmap.py CM_Case_Distinct > one.pure

**What lite does with them** (2026-12-24, DuckDB): 160 right, 3 wrong, 19 refused. Before they were committed, 13,500
such models were run on lite alone; the smallest of each cause they showed is kept in `KEPT`. The one wrong answer
where legend-engine is right: under `~distinct`, a property computed from a column is kept distinct by the column.
