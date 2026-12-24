"""
Properties mapped through joins, crossed: 99-chain-cross-services.pure (their store, rows, mappings and services).

A property reaches another table through one join or several. That is easy where every row leads on, and is wrong where
one does not: a middle row whose next one is missing, an object that reaches nothing against one that reaches a row
with no value, a value that comes twice, an object that comes back once for each row it reaches. So this crosses

  what    what the joins lead to: a value, one computed with the object's own, one inside an embedded object, an object
          or objects (mapped by the class, or by an association), a list of values, a list of computed ones
  links   how many joins there are
  use     what the query does: project, compare, look for what is absent or present, group, fetch as a graph; and of
          many: ask whether one exists or is contained, count, take the largest, join as a text, keep what has several
  place   where the object stands: at the root, behind another navigation, under its mapping's own ~filter, in a union,
          over a view, through an included mapping
  later   how the joins after the first are typed: not, or (INNER)
  api     the query written over a TDS or a Relation

and picks services that cover every pair of values two of these take, and every use of each of them by its length.

The expected rows are computed here, from the rows below, as Pure reads them: a row that leads nowhere reaches nothing,
wherever on the way that is, and a row with no value is no element of a list.
"""
from __future__ import annotations

from dataclasses import dataclass
from itertools import product

import crossing
from query import Spec

DB, DATA = "cx::DB", "cx::Data"

# each table, the column that leads on, and its rows: ID, CODE, QTY and that column
LEVELS = ["TRADE", "BOOK", "DESK", "REGION"]
_ROWS = {
    "TRADE": ("BOOK", [(1, "ace", 10, 1), (2, "bolt", 20, 1), (3, "cog", 30, 2), (4, "dune", 40, 3), (5, "echo", 50, None),
                       (6, "fig", None, 9), (7, None, 70, 4), (8, "gum", 80, 5), (9, "ace", 90, 2), (10, "hemp", 100, 8)]),
    "BOOK": ("DESK", [(1, "ink", 1, 1), (2, "jade", 2, 2), (3, "kelp", 3, None), (4, None, 4, 8), (5, "lime", 5, 3),
                      (6, "moss", 6, 4), (7, None, 7, 1), (8, "nave", 8, 7)]),
    "DESK": ("REGION", [(1, "nut", 100, 1), (2, "opal", 200, 1), (3, None, 300, 2), (4, "pine", 400, 4), (5, "quill", 500, 9),
                        (6, "rust", None, 3), (7, "reed", 700, 5)]),
    "REGION": (None, [(1, "sage", 70), (2, None, 8), (3, "teak", None), (4, "umber", 11), (5, "vine", 5), (6, "wren", 14)]),
    "FILL": ("TRADE", [(1, 1), (2, 3), (3, 4), (4, 8), (5, None), (6, 99), (7, 1), (8, 7), (9, 10)]),
    "OFFICE": ("REGION", [(1, 1), (2, 2), (3, 3), (4, 4), (5, None), (6, 88), (7, 1), (8, 5)])}


def _table(name: str) -> list[dict]:
    on, rows = _ROWS[name]
    columns = ["ID"] + (["CODE", "QTY"] if name in LEVELS else []) + ([on] if on else [])
    return [dict(zip(columns, r)) for r in rows]


TABLES = {name: _table(name) for name in _ROWS}

UP, DOWN = "up", "down"
# what -> (which way its joins lead, whether an association maps it)
WHATS = {"Value": (UP, False), "Sum": (UP, False), "Inside": (UP, False), "One": (UP, False), "OneLinked": (UP, True),
         "Many": (DOWN, False), "ManyLinked": (DOWN, True), "List": (DOWN, False), "Loud": (DOWN, False)}
OBJECTS = {"One", "OneLinked", "Many", "ManyLinked"}
USES = {UP: ["project", "equals", "absent", "present", "groups", "tree"],
        DOWN: ["project", "groups", "exists", "contains", "absent", "count", "largest", "joined", "several", "tree"]}
PLACES = ["root", "behind", "filtered", "union", "view", "included"]
ROOT = {UP: "TRADE", DOWN: "REGION"}
BEHIND = {UP: "FILL", DOWN: "OFFICE"}


@dataclass(frozen=True)
class Cell:
    what: str
    links: int
    use: str
    place: str
    later: str
    api: str

    @property
    def way(self) -> str:
        return WHATS[self.what][0]

    @property
    def name(self) -> str:
        return (f"CX_{self.what}{self.links}_{self.use.capitalize()}_{self.place.capitalize()}"
                f"{'_Inner' if self.later == 'inner' else ''}{'_Tds' if self.api == 'tds' else ''}")

    @property
    def mapping(self) -> str:
        """Its package says what is around the class's set, its name how the joins are written."""
        around = "plain" if self.place in ("root", "behind") else self.place
        return (f"cx::{self.way}::{around}::{'Linked' if WHATS[self.what][1] else 'Mapped'}"
                f"{'Inner' if self.later == 'inner' else ''}")


def valid(cell: Cell) -> bool:
    # One join has none after it, and a fetch is of no table
    if cell.links == 1 and cell.later == "inner" or cell.use == "tree" and cell.api == "tds":
        return False
    # An association joins the sets themselves, by their ids where the class has two
    if WHATS[cell.what][1] and cell.place in ("union", "view"):
        return False
    return cell.use in USES[cell.way]


def cells() -> list[Cell]:
    axes = {"what": WHATS, "links": (1, 2, 3), "use": dict.fromkeys(USES[UP] + USES[DOWN]), "place": PLACES,
            "later": ("untyped", "inner"), "api": ("relation", "tds")}
    return crossing.pairwise([c for c in (Cell(*v) for v in product(*axes.values())) if valid(c)], tuple(axes),
                             whole=("what", "links", "use"))


# ---------------------------------------------------------------- the store and the mappings

_CLASS = {name: name.capitalize() for name in TABLES}
# a level's name, as a property of the level below or above is called
_ONE = {name: name.lower() for name in LEVELS}
_JOIN = {UP: ["TradeBook", "BookDesk", "DeskRegion"], DOWN: ["DeskRegion", "BookDesk", "TradeBook"]}


def _at(way: str, links: int) -> str:
    """The table `links` joins away from the root of `way`."""
    return LEVELS[links] if way == UP else LEVELS[3 - links]


def _store() -> str:
    lines = []
    for name, (on, _rows) in _ROWS.items():
        own = ", CODE VARCHAR(10), QTY INTEGER" if name in LEVELS else ""
        lines.append(f"Table {name} ( ID INTEGER PRIMARY KEY{own}{f', {on} INTEGER' if on else ''} )")
        if on:
            lines.append(f"Join {_CLASS[name]}{_CLASS[on]}({name}.{on} = {on}.ID)")
    lines += ["View TradeView ( ID: TRADE.ID PRIMARY KEY, CODE: TRADE.CODE, QTY: TRADE.QTY, BOOK: TRADE.BOOK )",
              "View RegionView ( ID: REGION.ID PRIMARY KEY, CODE: REGION.CODE, QTY: REGION.QTY )",
              "Join TradeViewBook(TradeView.BOOK = BOOK.ID)", "Join DeskRegionView(DESK.REGION = RegionView.ID)",
              "Filter TradeKept(TRADE.QTY > 15)", "Filter RegionKept(REGION.QTY > 7)",
              "Filter TradeAgain(TRADE.QTY > 75)", "Filter RegionAgain(REGION.QTY > 10)"]
    return f"Database {DB}\n(\n" + "\n".join(f"    {x}" for x in lines) + "\n)"


def _joins(way: str, links: int, later: str, view: bool = False) -> str:
    names = _JOIN[way][:links]
    if view:
        names[0] = "TradeViewBook" if way == UP else "DeskRegionView"
    return f" > {'(INNER) ' if later == 'inner' else ''}".join(f"[{DB}]@{n}" for n in names)


def _own(table: str) -> dict[str, str]:
    return {c.lower(): f"[{DB}]{table}.{c}" for c in ("ID", "CODE", "QTY")}


def _set(head: str, table: str, properties: dict[str, str], keep: str = "") -> str:
    return crossing.relational_set(head, ([f"~filter [{DB}]{keep}"] if keep else [])
                                   + [f"~primaryKey ( [{DB}]{table}.ID )", f"~mainTable [{DB}]{table}"], properties)


def _root(way: str, later: str, linked: bool, table: str) -> dict[str, str]:
    """The root's properties: its own, and those its joins lead to."""
    out = _own(table)
    inside = []
    for links in (1, 2, 3):
        to = _at(way, links)
        name, joins = _ONE[to], _joins(way, links, later, view=table.endswith("View"))
        if way == UP:
            out[f"{name}Code"] = f"{joins} | {to}.CODE"
            out[f"{name}Sum"] = f"plus([{DB}]{table}.QTY, {joins} | {to}.QTY)"
            inside.append(f"{name}: {joins} | {to}.CODE")
        else:
            out[f"{name}Codes"] = f"{joins} | {to}.CODE"
            out[f"{name}Loud"] = f"{joins} | toUpper({to}.CODE)"
        if not linked:
            out[name if way == UP else name + "s"] = joins
    return out | ({"spot": f"( {', '.join(inside)} )"} if inside else {})


def _mapping(name: str) -> str:
    _cx, way, around, how = name.split("::")
    linked, later = how.startswith("Linked"), "inner" if how.endswith("Inner") else "untyped"
    if around == "included":
        return f"Mapping {name}\n(\n    include mapping cx::{way}::plain::{how}\n)"
    root, behind = ROOT[way], BEHIND[way]
    head, table = f"cx::{_CLASS[root]}", _CLASS[root] + "View" if around == "view" else root
    body = _root(way, later, linked, table)
    if around == "union":
        sets = [f"    *{head}: Operation\n    {{\n        meta::pure::router::operations::"
                "union_OperationSetImplementation_1__SetImplementation_MANY_(all, again)\n    }",
                _set(f"{head}[all]", table, body),
                _set(f"{head}[again]", table, body | {"id": f"plus([{DB}]{table}.ID, 100)"}, f"{_CLASS[root]}Again")]
    else:
        sets = [_set(f"*{head}", table, body, f"{_CLASS[root]}Kept" if around == "filtered" else "")]
    sets += [_set(f"*cx::{_CLASS[t]}", t, _own(t)) for t in LEVELS if t != root]
    sets.append(_set(f"*cx::{_CLASS[behind]}", behind, {"id": f"[{DB}]{behind}.ID",
                                                        _ONE[root]: f"[{DB}]@{_CLASS[behind]}{_CLASS[root]}"}))
    if linked:
        for links in (1, 2, 3):
            to = _at(way, links)
            low, high = (root, to) if way == UP else (to, root)
            between = LEVELS.index(high) - LEVELS.index(low)
            first = LEVELS.index(low)
            up = _JOIN[UP][first:first + between]
            typed = f" > {'(INNER) ' if later == 'inner' else ''}"
            sets.append(f"    cx::{_CLASS[low]}{_CLASS[high]}: Relational\n    {{\n        AssociationMapping\n        (\n"
                        f"            {_ONE[high]}: {typed.join(f'[{DB}]@{j}' for j in up)},\n"
                        f"            {_ONE[low]}s: {typed.join(f'[{DB}]@{j}' for j in reversed(up))}\n        )\n    }}")
    return f"Mapping {name}\n(\n" + "\n\n".join(sets) + "\n)"


def _classes() -> list[str]:
    up = [_ONE[_at(UP, n)] for n in (1, 2, 3)]
    down = [_ONE[_at(DOWN, n)] for n in (1, 2, 3)]
    trade = [f"{n}Code: String[0..1];" for n in up] + [f"{n}Sum: Integer[0..1];" for n in up] + ["spot: cx::Spot[0..1];"]
    region = [f"{n}Codes: String[*];" for n in down] + [f"{n}Loud: String[*];" for n in down]
    out = ["Class cx::Thing\n{\n    id: Integer[1];\n    code: String[0..1];\n    qty: Integer[0..1];\n}",
           "Class cx::Spot\n{\n" + "\n".join(f"    {n}: String[0..1];" for n in up) + "\n}"]
    for name, lines in (("Trade", trade), ("Book", []), ("Desk", []), ("Region", region)):
        out.append(f"Class cx::{name} extends cx::Thing\n{{\n" + "".join(f"    {x}\n" for x in lines) + "}")
    out += [f"Class cx::{_CLASS[b]}\n{{\n    id: Integer[1];\n    {_ONE[t]}: cx::{_CLASS[t]}[0..1];\n}}"
            for b, t in (("FILL", "TRADE"), ("OFFICE", "REGION"))]
    for low, high in (("TRADE", "BOOK"), ("TRADE", "DESK"), ("TRADE", "REGION"), ("BOOK", "REGION"), ("DESK", "REGION")):
        out.append(f"Association cx::{_CLASS[low]}{_CLASS[high]}\n{{\n    {_ONE[low]}s: cx::{_CLASS[low]}[*];\n"
                   f"    {_ONE[high]}: cx::{_CLASS[high]}[0..1];\n}}")
    return out


def build_model() -> str:
    """The pack but for its services."""
    named = sorted({c.mapping for c in cells()})
    named = sorted({*named, *(m.replace("::included::", "::plain::") for m in named)})
    out = ["###Pure", *_classes(), "###Relational", _store(), "###Mapping", *map(_mapping, named), "###Connection",
           f"RelationalDatabaseConnection cx::Conn\n{{\n    store: {DB};\n    type: DuckDB;\n"
           "    specification: DuckDB { };\n    auth: Test;\n}", "###Runtime"]
    out += [f"Runtime {m}RT\n{{\n    mappings: [ {m} ];\n    connections: [ {DB}: [ env: cx::Conn ] ];\n}}" for m in named]
    return "\n\n".join(out + [crossing.data_element(DATA, TABLES)])


# ---------------------------------------------------------------- the calculator

def _next(row: dict, way: str, table: str) -> list[dict]:
    """The rows one join of `way` leads to from a row of `table`."""
    if way == UP:
        to = LEVELS[LEVELS.index(table) + 1]
        return [r for r in TABLES[to] if r["ID"] == row[to]]
    return [r for r in TABLES[LEVELS[LEVELS.index(table) - 1]] if r[table] == row["ID"]]


def _reached(cell: Cell) -> list[tuple[int, dict | None, list[dict]]]:
    """Each object of the query's root, as (its id, the row it reads its joins from, the rows they lead to)."""
    table = ROOT[cell.way]
    of = [(r["ID"], r) for r in TABLES[table]]
    if cell.place == "filtered":
        of = [(k, r) for k, r in of if (r["QTY"] or 0) > (15 if cell.way == UP else 7)]
    if cell.place == "union":
        of += [(k + 100, r) for k, r in of if (r["QTY"] or 0) > (75 if cell.way == UP else 10)]
    if cell.place == "behind":
        of = [(b["ID"], next((r for r in TABLES[table] if r["ID"] == b[table]), None)) for b in TABLES[BEHIND[cell.way]]]
    out = []
    for k, row in of:
        rows, at = [row] if row else [], table
        for n in range(1, cell.links + 1):
            rows = [x for r in rows for x in _next(r, cell.way, at)]
            at = _at(cell.way, n)
        out.append((k, row, rows))
    return out


def _answer(cell: Cell) -> tuple[str, list[dict]]:
    """The service's query and its expected rows."""
    reached = _reached(cell)
    level = _ONE[_at(cell.way, cell.links)]
    behind = f"{_ONE[ROOT[cell.way]]}." if cell.place == "behind" else ""
    root = f"cx::{_CLASS[BEHIND[cell.way] if behind else ROOT[cell.way]]}"
    head = f"{root}.all()"
    leads, leaf = {"Value": (f"{level}Code", ""), "Sum": (f"{level}Sum", ""), "Inside": (f"spot.{level}", ""),
                   "List": (f"{level}Codes", ""), "Loud": (f"{level}Loud", "")}.get(
                       cell.what, (level if cell.way == UP else f"{level}s", ".code"))
    at, value = f"$x.{behind}{leads}", f"$x.{behind}{leads}{leaf}"
    read = {"Sum": lambda own, r: None if None in (own["QTY"], r["QTY"]) else own["QTY"] + r["QTY"],
            "Loud": lambda _own, r: r["CODE"] and r["CODE"].upper()}.get(cell.what, lambda _own, r: r["CODE"])
    values = {k: [read(own, r) for r in rows] for k, own, rows in reached}
    flat = [(k, v) for k, vs in values.items() for v in vs or [None]]
    # a list's elements, and the rows an object's navigation reaches
    held = {k: rows if cell.what in OBJECTS else [v for v in values[k] if v is not None] for k, _own, rows in reached}
    lit = crossing.literal([v for vs in values.values() for v in vs])
    written = lit if isinstance(lit, int) else f"'{lit}'"
    ids, project = {"id": "$x.id"}, lambda columns: crossing.project(cell.api, columns)

    def keep(test: str, holds) -> tuple[str, list[dict]]:
        return f"{head}->filter(x|{test})" + project(ids), [{"id": k} for k in values if holds(k)]

    if cell.use == "project":
        return head + project(ids | {"v": value}), [{"id": k, "v": v} for k, v in flat]
    if cell.use == "equals":
        return keep(f"{value} == {written}", lambda k: lit in values[k])
    if cell.use == "absent":
        return keep(f"{at}->isEmpty()", lambda k: not held[k])
    if cell.use == "present":
        return (f"{head}->filter(x|{at}->isNotEmpty())" + project(ids | {"v": value}),
                [{"id": k, "v": v} for k, v in flat if held[k]])
    if cell.use == "groups":
        text = (f"->groupBy([x|{value}], [agg(x|$x.id, y|$y->count())], ['v', 'n'])" if cell.api == "tds"
                else project({"v": value, "id": "$x.id"}) + "->groupBy(~[v], ~[n: r|$r.id: y|$y->count()])")
        return head + text, [{"v": v, "n": sum(w == v for _k, w in flat)} for v in dict.fromkeys(v for _k, v in flat)]
    if cell.use == "exists":
        one = f"r|$r.code == {written}" if leaf else f"r|$r == {written}"
        return keep(f"{at}->exists({one})", lambda k: lit in values[k])
    if cell.use == "contains":
        return keep(f"{value}->contains({written})", lambda k: lit in values[k])
    counted = f"{at}.id->count()" if leaf else f"{at}->count()"
    if cell.use == "several":
        return keep(f"{counted} > 1", lambda k: len(held[k]) > 1)
    if cell.use == "count":
        return head + project(ids | {"n": counted}), [{"id": k, "n": len(held[k])} for k in values]
    if cell.use == "largest":
        sizes = {k: [r["QTY"] for r in held[k] if r["QTY"] is not None] if leaf else [len(v) for v in held[k]] for k in held}
        most = f"{at}.qty->max()" if leaf else f"{at}->map(r|$r->length())->max()"
        return head + project(ids | {"n": most}), [{"id": k, "n": max(vs, default=None)} for k, vs in sizes.items()]
    if cell.use == "joined":
        texts = {k: [v for v in vs if v is not None] for k, vs in values.items()}
        return (head + project(ids | {"n": f"{value}->joinStrings(',')->length()"}),
                [{"id": k, "n": len(",".join(vs)) if vs else None} for k, vs in texts.items()])

    def fetched(own, rows):
        """What the root's joins lead to, under the property the query fetches."""
        found = [read(own, r) for r in rows]
        if cell.what in ("Value", "Sum"):
            return {leads: found[0] if found else None}
        if cell.what == "Inside":
            return {"spot": {level: found[0] if found else None}}
        if cell.what in ("List", "Loud"):
            return {leads: [v for v in found if v is not None]}
        objects = [{"id": r["ID"], "code": r["CODE"]} for r in rows]
        return {leads: objects if cell.way == DOWN else objects[0] if objects else None}

    asked = {"Inside": f"spot{{{level}}}"}.get(cell.what, f"{leads}{{id, code}}" if leaf else leads)
    inner = behind.rstrip(".")
    tree = f"#{{{root}{{id, {f'{inner}{{{asked}}}' if inner else asked}}}}}#"
    return (f"{head}->graphFetch({tree})->serialize({tree})",
            [{"id": k} | ({inner: fetched(own, rows) if own else None} if inner else fetched(own, rows))
             for k, own, rows in reached])


def specs() -> list[tuple[Spec, list[dict]]]:
    """Each cell as (its service, its expected rows)."""
    out = []
    for n, cell in enumerate(cells(), 1):
        text, rows = _answer(cell)
        s = Spec(f"stress::{cell.name}", f"/stress/chain/cross/{n:03d}",
                 f"{cell.what} through {cell.links} join(s), {cell.use}, {cell.place}, later joins {cell.later}.", "cx::Thing")
        s.text = text
        s.graph = {} if cell.use == "tree" else None
        s.mapping, s.runtime = cell.mapping, cell.mapping + "RT"
        s.data_element, s.connection = DATA, "env"
        out.append((s, rows))
    return out
