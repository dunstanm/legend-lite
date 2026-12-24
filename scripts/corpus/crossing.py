"""
What the crossed generators share (m2m_cross.py, view_cross.py, chain_cross.py): the choice of cells, the text of a set,
a projection and a data element.
"""
from __future__ import annotations

from collections import Counter
from itertools import combinations


def pairwise(every: list, axes: tuple[str, ...], whole: tuple[str, ...] = ()) -> list:
    """Cells of `every` that cover each pair of values two axes take together in one of them, and all that the axes
    `whole` do, picked greedily: each time the cell that covers the most still open, and of equals the one whose values
    are the least used yet."""
    values = {c: [(a, getattr(c, a)) for a in axes] for c in every}
    covers = {c: frozenset([*combinations(v, 2), tuple(x for x in v if x[0] in whole)]) for c, v in values.items()}
    open_ = set().union(*covers.values())
    used = Counter()
    out = []
    while open_:
        best = max(every, key=lambda c: (len(covers[c] & open_), -sum(used[v] for v in values[c])))
        out.append(best)
        open_ -= covers[best]
        used.update(values[best])
    return out


def literal(values: list):
    """The value a comparison is with: one of these, held by nearest a third of them."""
    held = [v for v in values if v is not None]
    return min(sorted(set(held)), key=lambda x: abs(held.count(x) * 3 - len(held)), default=None)


def project(api: str, columns: dict[str, str]) -> str:
    """The object `x`'s columns, over a TDS or a Relation."""
    if api == "tds":
        return f"->project([{', '.join(f'x|{p}' for p in columns.values())}], [{', '.join(repr(n) for n in columns)}])"
    return f"->project(~[{', '.join(f'{n}: x|{p}' for n, p in columns.items())}])"


def relational_set(head: str, body: list[str], properties: dict[str, str]) -> str:
    """A relational class mapping: its directives, then its properties, an embedded object's in parentheses."""
    return (f"    {head}: Relational\n    {{\n" + "".join(f"        {b}\n" for b in body)
            + ",\n".join(f"        {p}{'' if x.startswith('(') else ':'} {x}" for p, x in properties.items()) + "\n    }")


def data_element(name: str, tables: dict[str, list[dict]]) -> str:
    """A ###Data element of these tables' rows, a table's columns those of its first row."""
    import emit

    out = ["###Data", f"Data {name}", "{", "  Relational", "  #{"]
    for table, rows in tables.items():
        lines = [",".join(rows[0])] + [",".join(emit._csv_cell(x) for x in r.values()) for r in rows]
        out.append(f"    default.{emit._ident(table.strip(chr(34)))}:")
        out.append(" +\n".join(f"      '{line}\\n'" for line in lines) + ";")
    return "\n".join(out + ["  }#", "}"])
