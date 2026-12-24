"""
Store views, crossed: 99-view-cross-services.pure (their store, rows, mappings and services).

A view is a query the store gives a name: a ~filter on its table or through joins, a ~groupBy, ~distinct, columns that
are computed or read through a join, another view for its table. Each is easy alone, and is wrong where it meets the
query over it: a filter lost under a group, a join shared or not, a row counted twice. So this crosses

  view     what the class is mapped to: a table (the control), a table with quoted names, or a view of each kind
  use      what the query does: project, compare, look for what is absent, read a mapped null test, sort and cut, group,
           dedupe, fetch as a graph, ask whether one exists
  place    where the mapped object stands: at the root, under the class mapping's own ~filter, in a union with a table,
           through an included mapping, at a to-one end, in a to-many, as one column read through a join, or the view
           itself read as a relation
  api      the query written over a TDS or a Relation
  runtime  how the runtime gives the store its connection: by name, written in place, `connectionStores`, or a
           SingleConnectionRuntime

and picks services that cover every pair of values two of these take (`cells`).

The expected rows are computed here, from the rows below: each view's by the Python that says what it is, then the use.
"""
from __future__ import annotations

from collections import Counter
from dataclasses import dataclass, field
from itertools import combinations, product
from typing import Callable

from query import Spec

DB, DATA = "vx::DB", "vx::Data"

ACCOUNTS = [dict(zip(("ID", "SERIAL", "NAME", "OWNER", "STATUS", "QTY", "BALANCE", "PARENT"), r)) for r in (
    (1, 1, "alpha", 1, "open", 3, 120.5, None),
    (2, 2, "beta", 1, "open", 5, 80.0, 1),
    (3, 3, "gamma", 2, "shut", 3, 250.0, 2),
    (4, 4, "delta", 2, "open", None, 40.25, 3),
    (5, 5, "gamma", 3, None, 2, 150.0, 3),
    (6, 6, None, 9, "open", 4, None, 5),          # an owner that is not there
    (7, 7, "eta", None, "shut", 1, 300.0, 99),    # no owner, and a parent that is not there
    (8, 8, None, 3, "open", 5, 80.0, 7),
    (9, 2, "beta", 1, "open", 5, 80.0, 1),        # account 2 again but for its ID
    (10, 10, "iota", 4, "open", 6, 10.5, 3))]
OWNERS = [dict(zip(("ID", "NAME", "REGION", "BRANCH"), r)) for r in (
    (1, "Ann", "east", 1), (2, "Bob", "west", 2), (3, "Cyd", None, 1), (4, None, "east", None), (5, "Eve", "west", 1))]
BRANCHES = [dict(zip(("ID", "CITY"), r)) for r in ((1, "Paris"), (2, "Oslo"))]
NOTES = [dict(zip(("ID", "ROW_ID"), r)) for r in (
    (1, 1), (2, 2), (3, 7), (4, None), (5, 99), (6, 3), (7, 3), (8, 5), (9, 10), (10, 8), (11, 6))]


def _by_id(rows, key):
    return next((r for r in rows if key is not None and r["ID"] == key), {})


def _owner(a):
    return _by_id(OWNERS, a["OWNER"])


def _row(a, **over) -> dict:
    """The five columns every set below has, an account's own unless `over` says otherwise."""
    return {"ID": a["ID"], "OWNER": a["OWNER"], "LABEL": a["NAME"], "QTY": a["QTY"], "AMOUNT": a["BALANCE"], **over}


def _above(value, floor) -> bool:
    return value is not None and value > floor


def _open(a):
    return a["STATUS"] == "open"


def _grouped(accounts) -> list[dict]:
    """One row an owner, the accounts of none among them; an aggregate over nothing but absent values is absent."""
    out = []
    for owner in dict.fromkeys(a["OWNER"] for a in accounts):
        of = [a for a in accounts if a["OWNER"] == owner]
        values = {c: [a[c] for a in of if a[c] is not None] for c in ("NAME", "QTY", "BALANCE")}
        out.append({"ID": min(a["ID"] for a in of), "OWNER": owner, "LABEL": max(values["NAME"], default=None),
                    "QTY": sum(values["QTY"]) if values["QTY"] else None,
                    "AMOUNT": sum(values["BALANCE"]) if values["BALANCE"] else None})
    return out


def _unique(rows) -> list[dict]:
    return [dict(k) for k in dict.fromkeys(tuple(r.items()) for r in rows)]


@dataclass(frozen=True)
class View:
    """What a class is mapped to: a view by its directives and the columns that are not an account's own, or, with no
    `rows`, a table by its name and columns."""
    name: str
    rows: Callable[[], list[dict]]
    head: str = ""
    columns: dict = field(default_factory=dict, hash=False)
    table: str = ""

    def column(self, name: str) -> str:
        """A column as a mapping or a join reads it."""
        return f"{self.table or self.name}.{self.columns[name] if self.table else name}"


_PLAIN = {"ID": "ID", "OWNER": "OWNER", "LABEL": "NAME", "QTY": "QTY", "AMOUNT": "BALANCE"}
_AGGREGATES = {"ID": "min(ACCOUNT.ID)", "OWNER": "ACCOUNT.OWNER PRIMARY KEY", "LABEL": "max(ACCOUNT.NAME)",
               "QTY": "sum(ACCOUNT.QTY)", "AMOUNT": "sum(ACCOUNT.BALANCE)"}
_OF_KEPT = {c: f"Kept.{c}" + (" PRIMARY KEY" if c == "ID" else "") for c in _PLAIN}


def _through(join: str, name: str, kind: str = "") -> str:
    return f"~filter [{DB}]{kind}{join} | [{DB}]{name}"


VIEWS = [
    View("Account", lambda: [_row(a) for a in ACCOUNTS], table="ACCOUNT", columns=_PLAIN),
    View("Quoted", lambda: [_row(a) for a in ACCOUNTS[:5]], table='"held account"',
         columns={"ID": '"the id"', "OWNER": '"Owner"', "LABEL": '"first name"', "QTY": '"QTY"', "AMOUNT": '"sum"'}),
    View("OfQuoted", lambda: [_row(a) for a in ACCOUNTS[:5] if _above(a["QTY"], 2)], "~filter HeldMany",
         {"ID": '"held account"."the id" PRIMARY KEY', "OWNER": '"held account"."Owner"',
          "LABEL": '"held account"."first name"', "QTY": '"held account"."QTY"', "AMOUNT": '"held account"."sum"'}),
    View("Computed", lambda: [_row(a, LABEL=a["NAME"] and a["NAME"].upper(), QTY=None if a["QTY"] is None else a["QTY"] + 1,
                                   AMOUNT=a["BALANCE"] and a["BALANCE"] * 2) for a in ACCOUNTS], "",
         {"LABEL": "toUpper(ACCOUNT.NAME)", "QTY": "plus(ACCOUNT.QTY, 1)", "AMOUNT": "times(ACCOUNT.BALANCE, 2.0)"}),
    View("Kept", lambda: [_row(a) for a in ACCOUNTS if _open(a)], "~filter Open"),
    View("KeptEast", lambda: [_row(a) for a in ACCOUNTS if _owner(a).get("REGION") == "east"],
         _through("@AccountOwner", "East")),
    View("KeptNowhere", lambda: [_row(a) for a in ACCOUNTS if _owner(a).get("REGION") is None],
         _through("@AccountOwner", "Nowhere")),
    View("KeptNowhereInner", lambda: [_row(a) for a in ACCOUNTS if _owner(a) and _owner(a)["REGION"] is None],
         _through("@AccountOwner", "Nowhere", " (INNER) ")),
    View("KeptParis", lambda: [_row(a) for a in ACCOUNTS
                               if _by_id(BRANCHES, _owner(a).get("BRANCH")).get("CITY") == "Paris"],
         _through("@AccountOwner > @OwnerBranch", "InParis")),
    View("KeptByParent", lambda: [_row(a) for a in ACCOUNTS if _above(_by_id(ACCOUNTS, a["PARENT"]).get("BALANCE"), 100)],
         _through("@AccountParent", "Rich")),
    View("Unique", lambda: _unique([_row(a, ID=a["SERIAL"]) for a in ACCOUNTS]), "~distinct",
         {"ID": "ACCOUNT.SERIAL PRIMARY KEY"}),
    View("UniqueKept", lambda: _unique([_row(a, ID=a["SERIAL"]) for a in ACCOUNTS if _open(a)]),
         "~filter Open ~distinct", {"ID": "ACCOUNT.SERIAL PRIMARY KEY"}),
    View("Grouped", lambda: _grouped(ACCOUNTS), "~groupBy (ACCOUNT.OWNER)", _AGGREGATES),
    View("GroupedKept", lambda: _grouped([a for a in ACCOUNTS if _open(a)]), "~filter Open ~groupBy (ACCOUNT.OWNER)",
         _AGGREGATES),
    View("GroupedEast", lambda: _grouped([a for a in ACCOUNTS if _owner(a).get("REGION") == "east"]),
         _through("@AccountOwner", "East") + " ~groupBy (ACCOUNT.OWNER)", _AGGREGATES),
    View("GroupedEastInner", lambda: _grouped([a for a in ACCOUNTS if _owner(a).get("REGION") == "east"]),
         _through("@AccountOwner", "East", " (INNER) ") + " ~groupBy (ACCOUNT.OWNER)", _AGGREGATES),
    View("OfKept", lambda: [_row(a) for a in ACCOUNTS if _open(a) and _above(a["QTY"], 3)], "~filter KeptMany", _OF_KEPT),
    View("Named", lambda: [_row(a, LABEL=_owner(a).get("NAME")) for a in ACCOUNTS], "",
         {"LABEL": "@AccountOwner | OWNER.NAME"}),
    View("NamedEast", lambda: [_row(a, LABEL=_owner(a).get("NAME")) for a in ACCOUNTS
                               if _owner(a).get("REGION") == "east"],
         _through("@AccountOwner", "East"), {"LABEL": "@AccountOwner | OWNER.NAME"}),
]
BY_NAME = {v.name: v for v in VIEWS}

USES = ["project", "equals", "above", "absent", "nullTest", "top", "groups", "labels", "tree", "exists"]
PLACES = ["root", "filtered", "union", "included", "one", "many", "column", "accessor"]
APIS = ["tds", "relation"]
CONNECTION = f"RelationalDatabaseConnection{{0}}\n{{{{\n    store: {DB};\n    type: DuckDB;\n    specification: DuckDB {{{{ }}}};\n    auth: Test;\n}}}}"
# form -> (the runtime's keyword, how it gives the store its connection, what a test's data names that connection by)
RUNTIMES = {
    "named": ("Runtime", f"connections: [ {DB}: [ env: vx::Conn ] ]", "env"),
    "inline": ("Runtime", f"connections: [ {DB}: [ env: #{{ {CONNECTION.format('')} }}# ] ]", "env"),
    "stores": ("Runtime", f"connectionStores: [ vx::Conn: [ {DB} ] ]", "vx::Conn"),
    "single": ("SingleConnectionRuntime", "connection: vx::Conn", "vx::Conn"),
}


@dataclass(frozen=True)
class Cell:
    view: str
    use: str
    place: str
    api: str
    runtime: str

    @property
    def name(self) -> str:
        def cap(s):
            return s[0].upper() + s[1:]
        return f"VX_{self.view}_{cap(self.use)}_{cap(self.place)}{'' if self.api == 'relation' else '_Tds'}"

    @property
    def mapping(self) -> str:
        return f"vx::{self.place + '::' if self.place in ('filtered', 'union', 'included') else ''}{self.view}"


def valid(cell: Cell) -> bool:
    if cell.use == "exists" and cell.place != "many" or cell.use == "tree" and cell.place == "accessor":
        return False
    if cell.place == "accessor" and (cell.api == "tds" or cell.use == "nullTest" or cell.view == "Quoted"):
        return False
    # Read as one column, the object itself is not there to be asked
    if cell.place in ("many", "column") and cell.use == "nullTest":
        return False
    if cell.use == "tree" and cell.api == "tds":
        return False
    # Rows with nothing past their first column ask nothing of the view
    rows = _answer(cell)[1]
    return bool(rows) and (len(rows[0]) == 1 or any(x is not None for r in rows for x in list(r.values())[1:]))


def cells() -> list[Cell]:
    """Cells that cover every pair of values two axes can take together, picked greedily: each time the cell that covers
    the most pairs still open, and of equals the one whose values are the least used yet."""
    axes = ("view", "use", "place", "api", "runtime")
    every = [Cell(v.name, *rest) for v, *rest in product(VIEWS, USES, PLACES, APIS, RUNTIMES)]
    asked = {(c.view, c.use, c.place, c.api) for c in every if c.runtime == "named" and valid(c)}
    every = [c for c in every if (c.view, c.use, c.place, c.api) in asked]
    values = {c: [(a, getattr(c, a)) for a in axes] for c in every}
    covers = {c: frozenset(combinations(v, 2)) for c, v in values.items()}
    open_ = set().union(*covers.values())
    used = Counter()
    out = []
    while open_:
        best = max(every, key=lambda c: (len(covers[c] & open_), -sum(used[v] for v in values[c])))
        out.append(best)
        open_ -= covers[best]
        used.update(values[best])
    return out


# ---------------------------------------------------------------- the store, its rows and the mappings

_TABLES = {"ACCOUNT": (ACCOUNTS, "ID INTEGER PRIMARY KEY, SERIAL INTEGER, NAME VARCHAR(20), OWNER INTEGER, "
                                 "STATUS VARCHAR(10), QTY INTEGER, BALANCE DOUBLE, PARENT INTEGER"),
           "OWNER": (OWNERS, "ID INTEGER PRIMARY KEY, NAME VARCHAR(20), REGION VARCHAR(10), BRANCH INTEGER"),
           "BRANCH": (BRANCHES, "ID INTEGER PRIMARY KEY, CITY VARCHAR(20)"),
           "NOTE": (NOTES, "ID INTEGER PRIMARY KEY, ROW_ID INTEGER"),
           '"held account"': ([{"the id": a["ID"], "Owner": a["OWNER"], "first name": a["NAME"], "QTY": a["QTY"],
                                "sum": a["BALANCE"]} for a in ACCOUNTS[:5]],
                              '"the id" INTEGER PRIMARY KEY, "Owner" INTEGER, "first name" VARCHAR(20), "QTY" INTEGER, '
                              '"sum" DOUBLE')}


def _store() -> str:
    lines = [f"Table {name} ( {columns} )" for name, (_rows, columns) in _TABLES.items()]
    lines += ["Join AccountOwner(ACCOUNT.OWNER = OWNER.ID)", "Join OwnerBranch(OWNER.BRANCH = BRANCH.ID)",
              "Join AccountParent(ACCOUNT.PARENT = {target}.ID)",
              "Filter Open(ACCOUNT.STATUS = 'open')", "Filter Shut(ACCOUNT.STATUS = 'shut')",
              "Filter East(OWNER.REGION = 'east')", "Filter Nowhere(OWNER.REGION is null)",
              "Filter InParis(BRANCH.CITY = 'Paris')", "Filter Rich(ACCOUNT.BALANCE > 100)",
              "Filter KeptMany(Kept.QTY > 3)", 'Filter HeldMany("held account"."QTY" > 2)']
    for v in VIEWS:
        if not v.table:
            columns = {c: f"ACCOUNT.{own}" + (" PRIMARY KEY" if c == "ID" else "") for c, own in _PLAIN.items()} | v.columns
            lines.append(f"View {v.name} ( {v.head + ' ' if v.head else ''}"
                         + ", ".join(f"{c}: {x}" for c, x in columns.items()) + " )")
        lines += [f"Join Note{v.name}(NOTE.ROW_ID = {v.column('ID')})", f"Join Owner{v.name}(OWNER.ID = {v.column('OWNER')})",
                  f"Filter Many{v.name}({v.column('QTY')} > 2)"]
    return f"Database {DB}\n(\n" + "\n".join(f"    {x}" for x in lines) + "\n)"


def _set(head: str, body: list[str], properties: dict[str, str]) -> str:
    return (f"    {head}: Relational\n    {{\n" + "".join(f"        {b}\n" for b in body)
            + ",\n".join(f"        {p}: {x}" for p, x in properties.items()) + "\n    }")


def _own(v: View, name: str) -> str:
    return f"[{DB}]{v.column(name)}"


def _rows_set(v: View, head: str = "*vx::Row", keep: str = "") -> str:
    key = _own(v, "OWNER" if v.name.startswith("Grouped") else "ID")
    return _set(head, ([f"~filter [{DB}]{keep}"] if keep else []) + [f"~primaryKey ( {key} )",
                                                                    f"~mainTable [{DB}]{v.table or v.name}"],
                {"id": _own(v, "ID"), "owner": _own(v, "OWNER"), "label": _own(v, "LABEL"), "qty": _own(v, "QTY"),
                 "amount": _own(v, "AMOUNT"), "unlabelled": f"{_own(v, 'LABEL')} is null"})


def _mappings(v: View) -> list[str]:
    join = f"[{DB}]@Note{v.name}"
    note = _set("*vx::Note", [f"~primaryKey ( [{DB}]NOTE.ID )", f"~mainTable [{DB}]NOTE"],
                {"id": f"[{DB}]NOTE.ID", "row": join, "rowLabel": f"{join} | {_own(v, 'LABEL')}",
                 "rowOwner": f"{join} | {_own(v, 'OWNER')}", "rowAmount": f"{join} | {_own(v, 'AMOUNT')}"})
    holder = _set("*vx::Holder", [f"~primaryKey ( [{DB}]OWNER.ID )", f"~mainTable [{DB}]OWNER"],
                  {"id": f"[{DB}]OWNER.ID", "rows": f"[{DB}]@Owner{v.name}"})
    union = ("    *vx::Row: Operation\n    {\n        meta::pure::router::operations::"
             "union_OperationSetImplementation_1__SetImplementation_MANY_(seen, rest)\n    }")
    rest = _set("vx::Row[rest]", [f"~filter [{DB}]Shut", f"~primaryKey ( [{DB}]ACCOUNT.ID )", f"~mainTable [{DB}]ACCOUNT"],
                {"id": f"plus([{DB}]ACCOUNT.ID, 100)", "owner": f"[{DB}]ACCOUNT.OWNER", "label": f"[{DB}]ACCOUNT.NAME",
                 "qty": f"[{DB}]ACCOUNT.QTY", "amount": f"[{DB}]ACCOUNT.BALANCE",
                 "unlabelled": f"[{DB}]ACCOUNT.NAME is null"})
    return [f"Mapping vx::{v.name}\n(\n" + "\n\n".join((_rows_set(v), note, holder)) + "\n)",
            f"Mapping vx::filtered::{v.name}\n(\n{_rows_set(v, keep=f'Many{v.name}')}\n)",
            f"Mapping vx::union::{v.name}\n(\n" + "\n\n".join((union, _rows_set(v, 'vx::Row[seen]'), rest)) + "\n)",
            f"Mapping vx::included::{v.name}\n(\n    include mapping vx::{v.name}\n)"]


def _data() -> str:
    import emit

    out = ["###Data", f"Data {DATA}", "{", "  Relational", "  #{"]
    for name, (rows, _columns) in _TABLES.items():
        lines = [",".join(rows[0])] + [",".join(emit._csv_cell(x) for x in r.values()) for r in rows]
        out.append(f"    default.{emit._ident(name.strip(chr(34)))}:")
        out.append(" +\n".join(f"      '{line}\\n'" for line in lines) + ";")
    return "\n".join(out + ["  }#", "}"])


def _runtime(mapping: str, form: str) -> str:
    return mapping + form.capitalize() + "RT"


def build_model() -> str:
    """The pack but for its services."""
    out = ["###Pure",
           "Profile vx::Kind\n{\n    stereotypes: [mapped];\n    tags: [from];\n}",
           "'''\nSomething with a label\n'''\nClass <<vx::Kind.mapped>> vx::Labelled\n{\n    label: String[0..1];\n    unlabelled: Boolean[0..1];\n}",
           "Class {vx::Kind.from = 'a store'} vx::Measured\n{\n    <<vx::Kind.mapped>> qty: Integer[0..1];\n"
           "    {vx::Kind.from = 'BALANCE'} amount: Float[0..1];\n}",
           "Class vx::Row extends vx::Labelled, vx::Measured\n{\n    id: Integer[1];\n    owner: Integer[0..1];\n}",
           "Class vx::Note\n{\n    id: Integer[1];\n    (shared) row: vx::Row[0..1];\n    rowLabel: String[0..1];\n"
           "    rowOwner: Integer[0..1];\n    rowAmount: Float[0..1];\n}",
           "Class vx::Holder\n{\n    id: Integer[1];\n    (composite) rows: vx::Row[*];\n}",
           "###Relational", _store(), "###Mapping"]
    for v in VIEWS:
        out += _mappings(v)
    out += ["###Connection", CONNECTION.format(" vx::Conn"), "###Runtime"]
    for mapping, form in sorted({(c.mapping, c.runtime) for c in cells()}):
        kind, connected, _id = RUNTIMES[form]
        out.append(f"{kind} {_runtime(mapping, form)}\n{{\n    mappings: [ {mapping} ];\n    {connected};\n}}")
    return "\n\n".join(out + [_data()])


# ---------------------------------------------------------------- the calculator

def _objects(cell: Cell) -> list[dict]:
    """The rows of the set a query of vx::Row reads."""
    rows = BY_NAME[cell.view].rows()
    if cell.place == "filtered":
        return [r for r in rows if _above(r["QTY"], 2)]
    if cell.place == "union":
        return rows + [_row(a, ID=a["ID"] + 100) for a in ACCOUNTS if a["STATUS"] == "shut"]
    return rows


def _reached(cell: Cell) -> list[tuple]:
    """Each row the query's root has, as (its id, the mapped objects it reaches)."""
    rows = _objects(cell)
    if cell.place in ("one", "column"):
        return [(n["ID"], [r for r in rows if r["ID"] == n["ROW_ID"]]) for n in NOTES]
    if cell.place == "many":
        return [(o["ID"], [r for r in rows if r["OWNER"] == o["ID"]]) for o in OWNERS]
    return [(r["ID"], [r]) for r in rows]


def _sum(values):
    values = [v for v in values if v is not None]
    return float(sum(values)) if values else None


def _literal(values: list):
    """The value a comparison is with: one of these, held by nearest a third of them."""
    held = [v for v in values if v is not None]
    return min(sorted(set(held)), key=lambda x: abs(held.count(x) * 3 - len(held)), default=None)


def _project(api: str, columns: dict[str, str]) -> str:
    if api == "tds":
        return f"->project([{', '.join(f'x|{p}' for p in columns.values())}], [{', '.join(repr(n) for n in columns)}])"
    return f"->project(~[{', '.join(f'{n}: x|{p}' for n, p in columns.items())}])"


def _answer(cell: Cell) -> tuple[str, list[dict]]:
    """The service's query and its expected rows; no rows where the cell asks nothing of this view."""
    reached = _reached(cell)
    flat = [(k, r) for k, rs in reached for r in rs or [{}]]
    if cell.place == "accessor":
        return _accessor(cell, [r for _k, r in flat])
    root = {"one": "vx::Note", "column": "vx::Note", "many": "vx::Holder"}.get(cell.place, "vx::Row")
    path = {"one": "$x.row.", "many": "$x.rows.", "column": "$x.row"}.get(cell.place, "$x.")
    at = {c: path + (c.capitalize() if cell.place == "column" else c) for c in ("label", "owner", "amount")}
    head = f"{root}.all()"
    labels, amounts = [r.get("LABEL") for _k, r in flat], [r.get("AMOUNT") for _k, r in flat]
    if cell.use == "project":
        columns = {"id": "$x.id", "owner": at["owner"], "label": at["label"], "amount": at["amount"]}
        return (head + _project(cell.api, columns),
                [{"id": k, "owner": r.get("OWNER"), "label": r.get("LABEL"), "amount": r.get("AMOUNT")} for k, r in flat])
    if cell.use == "equals":
        lit = _literal(labels)
        return (f"{head}->filter(x|{at['label']} == '{lit}')" + _project(cell.api, {"id": "$x.id"}),
                [{"id": k} for k, rs in reached for r in rs if r["LABEL"] == lit]) if cell.place != "many" else ("", [])
    if cell.use == "above":
        floor = sorted(a for a in amounts if a is not None)[:1] or [0.0]
        return (f"{head}->filter(x|{at['amount']} > {floor[0]!r})" + _project(cell.api, {"id": "$x.id", "amount": at["amount"]}),
                [{"id": k, "amount": r["AMOUNT"]} for k, r in flat if _above(r.get("AMOUNT"), floor[0])]
                ) if cell.place != "many" else ("", [])
    if cell.use == "absent":
        test = {"one": "$x.row", "many": "$x.rows"}.get(cell.place, at["label"])
        return (f"{head}->filter(x|{test}->isEmpty())" + _project(cell.api, {"id": "$x.id"}),
                [{"id": k} for k, rs in reached if (not rs if cell.place in ("one", "many")
                                                   else not rs or rs[0]["LABEL"] is None)])
    if cell.use == "nullTest":
        return (f"{head}->filter(x|{path}unlabelled == true)" + _project(cell.api, {"id": "$x.id", "owner": at["owner"]}),
                [{"id": k, "owner": r["OWNER"]} for k, rs in reached for r in rs if r["LABEL"] is None])
    if cell.use == "top":
        cut = "->sort([asc('id'), desc('label')])->take(3)" if cell.api == "tds" else \
            "->sort([~id->ascending(), ~label->descending()])->limit(3)"
        rows = sorted(({"id": k, "label": r.get("LABEL")} for k, r in flat), key=lambda r: r["label"] or "", reverse=True)
        rows.sort(key=lambda r: r["id"])
        # Where an absent label is placed among an id's labels is the database's
        if any(a["id"] == b["id"] and None in (a["label"], b["label"]) for a, b in zip(rows, rows[1:])):
            return "", []
        return head + _project(cell.api, {"id": "$x.id", "label": at["label"]}) + cut, rows[:3]
    if cell.use == "groups":
        by, over = ("owner", "OWNER") if cell.place != "many" else ("label", "LABEL")
        if cell.api == "tds":
            text = (f"->groupBy([x|{at[by]}], [agg(x|{at['amount']}, y|$y->sum()), agg(x|$x.id, y|$y->count())], "
                    f"['{by}', 'amount', 'n'])")
        else:
            text = (_project(cell.api, {by: at[by], "amount": at["amount"], "id": "$x.id"})
                    + f"->groupBy(~[{by}], ~[amount: r|$r.amount: y|$y->sum(), n: r|$r.id: y|$y->count()])")
        return head + text, [{by: k, "amount": _sum(r.get("AMOUNT") for _i, r in flat if r.get(over) == k),
                              "n": sum(r.get(over) == k for _i, r in flat)}
                             for k in dict.fromkeys(r.get(over) for _i, r in flat)]
    if cell.use == "labels":
        return (head + _project(cell.api, {"label": at["label"]}) + "->distinct()",
                [{"label": x} for x in dict.fromkeys(labels)])
    if cell.use == "exists":
        floor = _literal([a for a in amounts if a is not None]) - 1
        return (f"{head}->filter(x|$x.rows->exists(r|$r.amount > {floor!r}))" + _project(cell.api, {"id": "$x.id"}),
                [{"id": k} for k, rs in reached if any(_above(r["AMOUNT"], floor) for r in rs)])
    def node(r):
        return {"label": r["LABEL"], "amount": r["AMOUNT"], "unlabelled": r["LABEL"] is None}
    shape = "label, amount, unlabelled"
    if cell.place == "one":
        body, rows = f"id, row{{{shape}}}", [{"id": k, "row": node(rs[0]) if rs else None} for k, rs in reached]
    elif cell.place == "many":
        body, rows = f"id, rows{{{shape}}}", [{"id": k, "rows": [node(r) for r in rs]} for k, rs in reached]
    elif cell.place == "column":
        body, rows = "id, rowLabel, rowAmount", [{"id": k, "rowLabel": r.get("LABEL"), "rowAmount": r.get("AMOUNT")}
                                                 for k, r in flat]
    else:
        body, rows = f"id, {shape}", [{"id": k} | node(r) for k, r in flat]
    return f"{head}->graphFetch(#{{{root}{{{body}}}}}#)->serialize(#{{{root}{{{body}}}}}#)", rows


def _accessor(cell: Cell, rows: list[dict]) -> tuple[str, list[dict]]:
    v = BY_NAME[cell.view]
    names = {c: v.columns[c] if v.table else c for c in _PLAIN}
    head, out = f"#>{{{DB}.{v.table or v.name}}}#", lambda cs, over: [{names[c]: r[c] for c in cs} for r in over]
    if cell.use == "project":
        return head + f"->select(~[{', '.join(names.values())}])", out(_PLAIN, rows)
    if cell.use == "equals":
        lit = _literal([r["LABEL"] for r in rows])
        return (f"{head}->filter(r|$r.{names['LABEL']} == '{lit}')->select(~[{names['ID']}])",
                out(["ID"], [r for r in rows if r["LABEL"] == lit]))
    if cell.use == "above":
        floor = min(r["AMOUNT"] for r in rows if r["AMOUNT"] is not None)
        return (f"{head}->filter(r|$r.{names['AMOUNT']} > {floor!r})->select(~[{names['ID']}, {names['AMOUNT']}])",
                out(["ID", "AMOUNT"], [r for r in rows if _above(r["AMOUNT"], floor)]))
    if cell.use == "absent":
        return (f"{head}->filter(r|$r.{names['LABEL']}->isEmpty())->select(~[{names['ID']}])",
                out(["ID"], [r for r in rows if r["LABEL"] is None]))
    if cell.use == "top":
        return (f"{head}->select(~[{names['ID']}, {names['LABEL']}])->sort([~{names['ID']}->descending()])->limit(3)",
                out(["ID", "LABEL"], sorted(rows, key=lambda r: -r["ID"])[:3]))
    if cell.use == "groups":
        return (f"{head}->groupBy(~[{names['OWNER']}], ~[amount: r|$r.{names['AMOUNT']}: y|$y->sum(), "
                f"n: r|$r.{names['ID']}: y|$y->count()])",
                [{names["OWNER"]: k, "amount": _sum(r["AMOUNT"] for r in rows if r["OWNER"] == k),
                  "n": sum(r["OWNER"] == k for r in rows)} for k in dict.fromkeys(r["OWNER"] for r in rows)])
    if cell.use == "labels":
        return (f"{head}->select(~[{names['LABEL']}])->distinct()",
                [{names["LABEL"]: x} for x in dict.fromkeys(r["LABEL"] for r in rows)])
    return "", []


def check() -> list[str]:
    """No two views have the same rows, so a directive that is lost changes an answer; but for the grouped view whose
    filter's join drops no row its condition would keep."""
    seen: dict[str, str] = {}
    out = []
    for v in VIEWS:
        key = str(sorted(map(str, v.rows())))
        if key in seen and {v.name, seen[key]} != {"GroupedEast", "GroupedEastInner"}:
            out.append(f"the views {seen[key]} and {v.name} have the same rows")
        seen.setdefault(key, v.name)
    return out


def specs() -> list[tuple[Spec, list[dict]]]:
    """Each cell as (its service, its expected rows)."""
    out = []
    for n, cell in enumerate(cells(), 1):
        text, rows = _answer(cell)
        s = Spec(f"stress::{cell.name}", f"/stress/view/cross/{n:03d}",
                 f"{cell.view}, {cell.use}, {cell.place}, over a {'TDS' if cell.api == 'tds' else 'Relation'}."
                 if cell.use != "tree" else f"{cell.view}, fetched as a graph, {cell.place}.", "vx::Row")
        s.text = text
        s.graph = {} if cell.use == "tree" else None
        s.mapping, s.runtime = cell.mapping, _runtime(cell.mapping, cell.runtime)
        s.data_element, s.connection = DATA, RUNTIMES[cell.runtime][2]
        out.append((s, rows))
    return out
