"""
How a class is mapped, crossed with how a query reaches it: the services of 99-classmap-services.pure
(docs/designs/2026-12-23-parity-program.md, part 4).

A person is mapped one way on each AXIS below: how many mappings the class has, what its mapping extends, which
mapping it is written in, how the property a query reads is mapped, the mapping's own filter and grouping, its dates,
what is asked and through which projection. The models are the fewest found that hold every pair of values the grammar
can write together (`models`), a mapping, a runtime and a service each, over one store and one set of rows.

THE CALCULATOR is here too, `Answer`: scripts/corpus/oracle.py reads one mapping a class off the corpus's text, and
these are many mappings of one class. A model is a record of choices; `Text` writes it in Pure and `Answer` computes
its rows from the same record and the tables below, in objects: a set's rows, its filter, its properties, its dates.
Neither reads the other.

  python3 scripts/corpus/classmap.py <service> ...    those models alone, a file either engine runs
"""
from __future__ import annotations

import datetime
import json
import sys
from dataclasses import dataclass
from itertools import combinations

DB, CONN, DATA, KEY = "classmap::DB", "classmap::Conn", "classmap::Data", "classmapEnv"

# axis -> its values, the plain one first: a service's name leaves it out
AXES: dict[str, dict[str, str]] = {
    "source": {
        "table": "a table",
        "view": "a view, filtered and renaming nothing",
        "relation": "a relation function",
        "m2m": "another class, model-to-model over a chain",
    },
    "sets": {
        "one": "one mapping of the class",
        "two": "two, one of them the root; a property names the other",
        "union": "a union of two",
    },
    "extends": {
        "none": "extends nothing",
        "own": "extends a mapping of the same class",
        "super": "extends the mapping of the superclass",
        "deep": "extends a mapping that extends that of the superclass",
        "override": "extends a mapping of the same class and maps the property again",
    },
    "place": {
        "here": "all in the mapping of the runtime",
        "included": "all in a mapping it includes",
        "nested": "all in a mapping included by one it includes",
        "split": "the class here, what it extends and reaches in an included mapping",
    },
    "property": {
        "column": "a column",
        "expression": "a function of a column",
        "case": "a conditional",
        "enum": "an enumeration mapping",
        "joined": "a column through a join",
        "chained": "a column through two joins",
        "toone": "an object through a join",
        "tomany": "objects through a join",
        "embedded": "an embedded object",
        "inline": "an inline embedded object",
        "association": "the end of an association",
    },
    "rows": {
        "all": "every row",
        "filter": "a ~filter",
        "joinfilter": "a ~filter through a join",
        "distinct": "~distinct",
        "groupby": "~groupBy",
        "key": "a ~primaryKey",
    },
    "dates": {
        "none": "no dates",
        "business": "business dates",
        "processing": "processing dates",
        "both": "business and processing dates",
    },
    "asks": {
        "project": "a projection",
        "filter": "a filter on the property",
        "present": "whether the property is there",
        "group": "a grouping by the property",
        "cut": "a sort and a limit",
        "reached": "the class reached from another, one object",
        "back": "the class reached back through an association, many objects",
        "graph": "a graph fetch",
    },
    "form": {
        "tds": "a TDS",
        "relation": "a Relation",
    },
}
NAMES = list(AXES)


@dataclass(frozen=True)
class Model:
    source: str
    sets: str
    extends: str
    place: str
    property: str
    rows: str
    dates: str
    asks: str
    form: str

    @property
    def name(self) -> str:
        """`CM_Union_Split_Enum_Graph`: the values that are not the plain ones, in the axes' order. `none`-like plain
        values are unnamed, so a name says what is special of it."""
        said = [getattr(self, a) for a in NAMES if getattr(self, a) != next(iter(AXES[a]))]
        words = {"own": "ExtendsOwn", "super": "ExtendsSuper", "deep": "ExtendsDeep", "both": "Bitemporal",
                 "relation": "Relation", "m2m": "M2M", "toone": "ToOne", "tomany": "ToMany", "joinfilter": "JoinFilter",
                 "groupby": "GroupBy", "filter": "Filter", "group": "Grouped"}
        out = []
        for a in NAMES:
            v = getattr(self, a)
            if v == next(iter(AXES[a])):
                continue
            w = words.get(v, v.capitalize())
            if a == "source" and v == "relation":
                w = "Func"
            if a == "asks" and v == "filter":
                w = "Where"
            out.append(w)
        assert len(out) == len(said)
        return "CM_" + ("_".join(out) or "Plain")

    @property
    def pairs(self) -> frozenset:
        return frozenset(combinations([(a, getattr(self, a)) for a in NAMES], 2))


OBJECT = {"toone", "tomany", "embedded", "inline", "association"}
REACHED = {"reached", "back"}
OWN_ROW = {"column", "expression", "case", "enum"}


def why_not(m: Model) -> str | None:
    """What stops a model: the grammar, legend-engine's compiler, or an answer no rule decides."""
    if m.asks == "graph" and m.form != "tds":
        return "a graph fetch answers no projection: one form"
    if m.source == "relation":
        if m.property not in ("column", "expression", "enum", "embedded", "inline", "association"):
            return "a relation mapping reaches another class by a cross-store association alone"
        if m.asks in REACHED:
            return "a relational property's join lands on no relation mapping"
        if m.property == "inline" and m.place == "split":
            return "a relation mapping's inline set is written in its own mapping"
        if m.asks == "graph":
            return "a graph fetch over a relation mapping: legend-engine casts its set to a relational one"
        if m.extends != "none" or m.dates != "none" or m.rows not in ("all", "filter"):
            return "a relation mapping has no such clause; its filter is its function's"
    if m.source == "m2m":
        if m.property not in ("column", "expression", "case", "toone", "tomany"):
            return "a model-to-model mapping has no store's forms, and an enumeration's is F12's"
        if m.extends != "none" or m.dates != "none" or m.rows not in ("all", "filter"):
            return "a model-to-model mapping has ~src and ~filter alone"
        if m.form != "tds":
            return "F11: a Relation projection is refused over a model chain"
        if m.asks in REACHED:
            return "the class that reaches it would be mapped over the same chain: m2m.py's nested sets"
    if m.extends == "override" and m.property == "association":
        return "an association is mapped once, by its ends' mappings"
    if m.source == "view" and m.dates != "none":
        return "a view has no milestoning"
    if m.rows == "groupby":
        if m.property not in ("column", "enum"):
            return "a grouped mapping's properties are its keys and its aggregates"
        if m.extends != "none":
            return "the aggregate and the ~groupBy are written in one mapping"
    if m.rows in ("groupby", "distinct"):
        if m.asks == "graph":
            return "legend-engine refuses it by name: not allowed in graph fetch flow"
        if m.asks in REACHED:
            return "no key of a grouped mapping's is a join's column"
        if m.property not in OWN_ROW:
            return "the rows a join adds are not the mapping's own"
    if m.asks == "graph" and m.place == "split" and m.property in OBJECT - {"embedded"}:
        return "F55: a graph fetch from a mapping into one it includes dies at the suite's start"
    return None


def finding(m: Model) -> str | None:
    """The upstream finding (docs/UPSTREAM_FINDINGS.md) a model meets: legend-engine cannot say whether the rest of it
    is right, so it holds no pair, and WITNESSES keeps one model of each."""
    if m.rows in ("distinct", "groupby") and m.asks == "group" and m.form == "tds":
        return "F96"
    if m.property == "case" and m.asks in REACHED:
        return "F97"
    if m.source == "view" and m.rows == "distinct":
        return "F98"
    if m.source == "m2m" and m.sets == "union" and m.asks != "graph":
        return "F99"
    if m.source == "relation" and m.property == "association" and m.sets != "one":
        return "F100"
    if m.sets == "union" and (m.rows == "distinct" or m.rows == "groupby" and m.dates != "none"):
        return "F101"
    if m.source == "relation" and m.sets == "union" and m.property == "inline":
        return "F102"
    return None


def plain(**said: str) -> Model:
    return Model(**{a: next(iter(values)) for a, values in AXES.items()} | said)


WITNESSES = [
    plain(rows="distinct", asks="group"),
    plain(property="case", asks="reached"),
    plain(source="view", rows="distinct"),
    plain(source="m2m", sets="union"),
    plain(source="relation", sets="two", property="association"),
    plain(source="relation", sets="union", property="inline"),
    plain(sets="union", rows="distinct"),
    plain(sets="union", rows="groupby", dates="business"),
]


# the axes the corpus did not cross before this file: every three of them are held together, not only every two
CROSSED = ("sets", "extends", "place", "asks")


def held(m: Model) -> frozenset:
    """What a model holds: each pair of its values, and each three on the CROSSED axes."""
    return m.pairs | frozenset(combinations([(a, getattr(m, a)) for a in CROSSED], 3))


# the smallest models that showed something wrong or refused in lite and that the pairs do not hold as small
KEPT = [
    plain(property="case", rows="distinct"),
    plain(property="case", rows="distinct", asks="group", form="relation"),
    plain(property="enum", rows="groupby"),
    plain(rows="groupby", dates="business"),
    plain(sets="union", rows="groupby", asks="filter", form="relation"),
    plain(sets="union", place="included", property="enum", rows="groupby"),
    plain(sets="two", extends="own", place="included", property="association"),
    plain(sets="two", extends="super", place="included", property="association", asks="graph"),
    plain(source="view", sets="union", property="chained", asks="reached", form="relation"),
    plain(source="m2m", property="expression"),
]


def models() -> list[Model]:
    """The fewest models found that hold all that some model may hold: at each step, of the models holding the first
    thing not held yet, the one that holds the most others."""
    every: list[Model] = []
    def grow(done: list[str]) -> None:
        if len(done) == len(NAMES):
            m = Model(*done)
            if why_not(m) is None and finding(m) is None:
                every.append(m)
            return
        for v in AXES[NAMES[len(done)]]:
            grow(done + [v])
    grow([])
    holding: dict = {}
    for i, m in enumerate(every):
        for p in held(m):
            holding.setdefault(p, []).append(i)
    left = dict.fromkeys(sorted(holding, key=lambda p: (len(holding[p]), p)))
    out = []
    while left:
        of = holding[next(iter(left))]
        some = of[::max(1, len(of) // 150)]
        best = max(some, key=lambda i: (len(held(every[i]) & left.keys()), -i))
        out.append(every[best])
        for p in held(every[best]):
            left.pop(p, None)
    return sorted({*out, *WITNESSES, *KEPT}, key=lambda m: m.name)


# ---- the store: the tables a model's sets are read from, each beside its joins and its filter

PEOPLE = ["ID", "FIRST", "LAST", "KIND", "KIND2", "ACTIVE", "GRP", "LISTED", "FIRM_ID", "FIRM2_ID", "F_NAME"]
_TYPES = {"ID": "INTEGER", "GRP": "INTEGER", "FIRM_ID": "INTEGER", "FIRM2_ID": "INTEGER"}
# Persons 1 to 8 and 11 to 14. Two of a surname, no surname, no kind, no firm, a firm that is not there, a firm with
# no country, one not active, one not listed; two of a group alike and two of a group that differ.
_PERSON = [
    (1, "Ann", "Ash", "E", "C", "Y", 100, "Y", 1, 2, "Acme Ltd"),
    (2, "Bob", "Birch", "C", "E", "Y", 100, "Y", 1, 3, "Acme Ltd"),
    (3, "Cat", None, "E", "C", "Y", 200, "Y", 2, 1, "Bolt SA"),
    (4, "Dan", "Dale", None, "E", "Y", 300, "Y", None, 1, None),
    (5, "Eve", "Ash", "C", "E", "N", 300, "Y", 2, 1, "Bolt SA"),
    (6, "Fay", "Ash", "E", "C", "Y", 100, "N", 1, 2, "Acme Inc"),
    (7, "Gil", "Gray", "C", "E", "Y", 400, "Y", 9, 2, "Gone plc"),
    (8, "Hue", "Howe", "C", "E", "Y", 200, "Y", 3, 2, "Cove AG"),
]
_OTHER = [
    (11, "Hal", "Ash", "E", "C", "Y", 500, "Y", 3, 1, "Cove AG"),
    (12, "Ida", "Ives", "C", "E", "Y", 500, "Y", 1, 2, "Acme Ltd"),
    (13, "Jon", None, None, "E", "Y", 600, "Y", None, 2, None),
    (14, "Kim", "Kerr", "C", "E", "N", 600, "Y", 3, 1, "Cove AG"),
]
TABLES: dict[str, tuple[list[str], list[tuple]]] = {
    "CM_FIRM": (["ID", "NAME", "CITY", "COUNTRY"],
             [(1, "Acme", "London", "GB"), (2, "Bolt", "Paris", "FR"), (3, "Cove", "London", None),
              (4, "Dune", None, "GB")]),
    "CM_COUNTRY": (["CODE", "NAME"], [("GB", "Britain"), ("FR", "France"), ("DE", "Germany")]),
    "CM_TASK": (["ID", "TITLE", "PERSON_ID", "REVIEWER_ID"],
             [(1, "Plan", 1, 2), (2, "Build", 1, 3), (3, "Plan", 2, 1), (4, "Test", 6, 11), (5, "Ship", 3, 1),
              (6, "Plan", 11, 1), (7, "Test", 12, 2), (8, "Audit", 99, 12), (9, "Idle", None, None),
              (10, "Build", 5, 14), (11, "Ship", 14, 5),
              (12, "Audit", 8, 7)]),
}
_D = datetime.date
_T = datetime.datetime
FOREVER, FOREVER_T = _D(9999, 12, 31), _T(9999, 12, 31)
AT_BUSINESS, AT_PROCESSING = _D(2024, 6, 30), _T(2024, 6, 30, 12, 0, 0)
_DATED = {
    "business": (["FROM_D", "THRU_D"], [(_D(2020, 1, 1), FOREVER)]),
    "processing": (["IN_Z", "OUT_Z"], [(_T(2020, 1, 1), FOREVER_T)]),
    "both": (["FROM_D", "THRU_D", "IN_Z", "OUT_Z"], [(_D(2020, 1, 1), FOREVER, _T(2020, 1, 1), FOREVER_T)]),
}


def _versions(row: tuple, dates: str) -> list[tuple]:
    """A row's versions: persons 1 and 11 changed surname, kind and firm before the date asked, person 2 left before it
    and person 5 came after it; the rest have one version."""
    old = (row[0], row[1], "Olden", "C", "E", "Y", row[6], "Y", 3, 3, "Cove AG")
    b1, b2, b3 = _D(2020, 1, 1), _D(2024, 1, 1), _D(2025, 1, 1)
    p1, p2, p3 = _T(2020, 1, 1), _T(2024, 6, 30, 9, 0, 0), _T(2024, 6, 30, 15, 0, 0)
    if dates == "business":
        whole, first, second, later = (b1, FOREVER), (b1, b2), (b2, FOREVER), (b3, FOREVER)
    elif dates == "processing":
        whole, first, second, later = (p1, FOREVER_T), (p1, p2), (p2, FOREVER_T), (p3, FOREVER_T)
    else:
        whole, first = (b1, FOREVER, p1, FOREVER_T), (b1, FOREVER, p1, p2)
        second, later = (b2, FOREVER, p2, FOREVER_T), (b1, FOREVER, p3, FOREVER_T)
    if row[0] in (1, 11):
        out = [(*old, *first), (*row, *second)]
        # what was then known of the time before the change
        return out + ([(*old, b1, b2, p2, FOREVER_T)] if dates == "both" else [])
    return [(*row, *(first if row[0] == 2 and dates != "both" else later if row[0] == 5 else whole))]


for _base, _rows in (("CM_PERSON", _PERSON), ("CM_OTHER", _OTHER)):
    TABLES[_base] = (PEOPLE, _rows)
    for _dates, (_columns, _whole) in _DATED.items():
        TABLES[f"{_base}_{_dates.upper()}"] = (PEOPLE + _columns, [v for r in _rows for v in _versions(r, _dates)])


def table_of(m: Model, base: str) -> str:
    return base + ("_V" if m.source == "view" else "" if m.dates == "none" else "_" + m.dates.upper())


def store_text() -> str:
    out = ["###Relational", f"Database {DB}", "("]
    for name, (columns, _rows) in TABLES.items():
        lines = []
        dates = name.removeprefix("CM_").partition("_")[2].lower()
        if dates:
            stamps = {"business": "business(BUS_FROM = FROM_D, BUS_THRU = THRU_D, INFINITY_DATE = %9999-12-31)",
                      "processing": "processing(PROCESSING_IN = IN_Z, PROCESSING_OUT = OUT_Z, "
                                    "INFINITY_DATE = %9999-12-31T00:00:00.0000)"}
            said = [stamps[d] for d in stamps if dates in (d, "both")]
            out.append(f"   Table {name}\n   (\n      milestoning\n      (\n         "
                       + ",\n         ".join(said) + "\n      )")
        else:
            out.append(f"   Table {name}\n   (")
        for c in columns:
            kind = "DATE" if c in ("FROM_D", "THRU_D") else "TIMESTAMP" if c in ("IN_Z", "OUT_Z") else \
                "INTEGER" if c in _TYPES or c in ("PERSON_ID", "REVIEWER_ID") else "VARCHAR(32)"
            key = c in ("ID", "CODE", "FROM_D", "IN_Z")
            lines.append(f"      {c} {kind}" + (" PRIMARY KEY" if key else ""))
        out.append(",\n".join(lines) + "\n   )")
    for base in ("CM_PERSON", "CM_OTHER"):
        out.append(f"   Filter {base}_Listed({base}.LISTED = 'Y')")
        out.append(f"   View {base}_V\n   (\n      ~filter {base}_Listed\n"
                   + ",\n".join(f"      {c}: {base}.{c}" + (" PRIMARY KEY" if c == "ID" else "") for c in PEOPLE)
                   + "\n   )")
    for t in _people_tables():
        out += [f"   Join {t}_Firm({t}.FIRM_ID = CM_FIRM.ID)", f"   Join {t}_Firm2({t}.FIRM2_ID = CM_FIRM.ID)",
                f"   Join {t}_Task({t}.ID = CM_TASK.PERSON_ID)", f"   Join {t}_Task2({t}.ID = CM_TASK.REVIEWER_ID)",
                f"   Filter {t}_Active({t}.ACTIVE = 'Y')"]
    out += ["   Join CM_Firm_Country(CM_FIRM.COUNTRY = CM_COUNTRY.CODE)", "   Filter CM_InLondon(CM_FIRM.CITY = 'London')", ")"]
    return "\n".join(out)


def _people_tables() -> list[str]:
    return [f"{b}{x}" for b in ("CM_PERSON", "CM_OTHER") for x in ("", "_V", "_BUSINESS", "_PROCESSING", "_BOTH")]


def data_text() -> str:
    def cell(v) -> str:
        if v is None:
            return ""
        if isinstance(v, _T):
            return v.strftime("%Y-%m-%d %H:%M:%S") if v.year < 9999 else "9999-12-31 00:00:00"
        return str(v)
    out = ["###Data", f"Data {DATA}", "{", "  Relational", "  #{"]
    for name, (columns, rows) in sorted(TABLES.items()):
        body = "\\n' +\n      '".join([",".join(columns)] + [",".join(cell(v) for v in r) for r in rows])
        out.append(f"    default.{name}:\n      '{body}\\n';")
    return "\n".join(out + ["  }#", "}"])


# ---- the classes: a Person, a Task and their association for each kind of dates; one Firm

_STEREOTYPE = {"none": "", "business": "<<temporal.businesstemporal>> ",
               "processing": "<<temporal.processingtemporal>> ", "both": "<<temporal.bitemporal>> "}
_RELATION = "meta::pure::metamodel::relation::Relation<meta::pure::metamodel::type::Any>[1]"


def staff(dates: str) -> str:
    """A Firm's people, by the Person's dates: each association gives Firm an end of its own."""
    return "staff" if dates == "none" else f"{dates}Staff"


def classes_text() -> str:
    out = ["###Pure", "Enum classmap::Kind\n{\n   Employee,\n   Contractor\n}",
           "Class classmap::Party\n{\n   id: Integer[1];\n}",
           "Class classmap::Firm\n{\n   id: Integer[0..1];\n   name: String[0..1];\n   city: String[0..1];\n}"]
    for dates, stereotype in _STEREOTYPE.items():
        p = f"classmap::{dates}"
        out += [f"Class {stereotype}{p}::Person extends classmap::Party\n{{\n   name: String[0..1];\n"
                f"   kind: classmap::Kind[0..1];\n   firm: classmap::Firm[0..1];\n   tasks: {p}::Task[*];\n}}",
                f"Class {p}::Task\n{{\n   id: Integer[1];\n   title: String[0..1];\n"
                f"   person: {p}::Person[0..1];\n}}",
                f"Association {p}::Employment\n{{\n   employer: classmap::Firm[0..1];\n"
                f"   {staff(dates)}: {p}::Person[*];\n}}"]
    out += ["// what the model-to-model mappings read, mapped to the store in classmap::Source",
            "Class classmap::src::Person\n{\n   id: Integer[1];\n   name: String[0..1];\n   code: String[0..1];\n"
            "   active: String[0..1];\n   firm: classmap::src::Firm[0..1];\n   tasks: classmap::src::Task[*];\n}",
            "Class classmap::src::Other extends classmap::src::Person\n{\n}",
            "Class classmap::src::Firm\n{\n   id: Integer[1];\n   name: String[0..1];\n}",
            "Class classmap::src::Task\n{\n   id: Integer[1];\n   title: String[0..1];\n}"]
    for fn, table in (("people", "CM_PERSON"), ("others", "CM_OTHER"), ("firms", "CM_FIRM")):
        out.append(f"function classmap::fn::{fn}(): {_RELATION}\n{{\n   #>{{{DB}.{table}}}#\n}}")
        if fn != "firms":
            out.append(f"function classmap::fn::{fn}Active(): {_RELATION}\n{{\n"
                       f"   #>{{{DB}.{table}}}#->filter(r | $r.ACTIVE == 'Y')\n}}")
    return "\n\n".join(out)


def _col(table: str, column: str) -> str:
    return f"[{DB}]{table}.{column}"


def source_text() -> str:
    """classmap::Source, the relational mapping the model-to-model ones chain to, and the chain."""
    sets = []
    for cls, s, table in (("Person", "sp", "CM_PERSON"), ("Other", "sq", "CM_OTHER")):
        sets.append(f"   *classmap::src::{cls}[{s}]: Relational\n   {{\n      ~mainTable [{DB}]{table}\n"
                    f"      id: {_col(table, 'ID')},\n      name: {_col(table, 'LAST')},\n"
                    f"      code: {_col(table, 'KIND')},\n      active: {_col(table, 'ACTIVE')},\n"
                    f"      firm[sf]: [{DB}]@{table}_Firm,\n      tasks[st]: [{DB}]@{table}_Task\n   }}")
    for cls, s, table, column in (("Firm", "sf", "CM_FIRM", "name"), ("Task", "st", "CM_TASK", "title")):
        sets.append(f"   *classmap::src::{cls}[{s}]: Relational\n   {{\n      ~mainTable [{DB}]{table}\n"
                    f"      id: {_col(table, 'ID')},\n      {column}: {_col(table, column.upper())}\n   }}")
    return ("###Mapping\nMapping classmap::Source\n(\n" + "\n".join(sets) + "\n)\n\n###Connection\n"
            f"RelationalDatabaseConnection {CONN}\n{{\n   store: {DB};\n   type: DuckDB;\n"
            "   specification: DuckDB { };\n   auth: Test;\n}\n\n"
            "ModelChainConnection classmap::Chain\n{\n   mappings: [\n      classmap::Source\n   ];\n}")


# ---- a model in Pure

LEAF = {"column": "name", "expression": "name", "case": "name", "joined": "name", "chained": "name", "enum": "kind",
        "toone": "firm.name", "embedded": "firm.name", "inline": "firm.name", "tomany": "tasks.title",
        "association": "employer.name"}


class Text:
    """One model as Pure."""

    def __init__(self, m: Model) -> None:
        self.m = m
        self.pkg = f"classmap::{m.dates}"
        self.person = f"{self.pkg}::Person"
        self.legs = [("p", "CM_PERSON")] + ([("q", "CM_OTHER")] if m.sets != "one" else [])

    # -- the mapping

    def value(self, table: str, suffix: str, decoy: bool = False) -> str:
        """The property's own line in a relational set over `table`; `decoy` maps it another way, for the mapping that
        maps it again to win over."""
        p, n = self.m.property, "2" if decoy else ""
        one = _col(table, "FIRST") if decoy else _col(table, "LAST")
        if p == "enum":
            return f"kind: EnumerationMapping KindCodes: {_col(table, 'KIND' + n)}"
        if p in ("toone", "tomany"):
            return f"firm[f]: [{DB}]@{table}_Firm{n}" if p == "toone" else f"tasks[t]: [{DB}]@{table}_Task{n}"
        if p == "embedded":
            return f"firm\n      (\n         name: {_col(table, 'FIRST' if decoy else 'F_NAME')}\n      )"
        if p == "inline":
            return f"firm[f]: [{DB}]@{table}_Firm2" if decoy else f"firm () Inline[fi{suffix}]"
        if p == "column" or decoy:
            return f"name: {one}"
        return "name: " + {
            "expression": f"toUpper({one})",
            "case": f"case(equal({_col(table, 'KIND')}, 'E'), 'staff', 'other')",
            "joined": f"[{DB}]@{table}_Firm | {_col('CM_FIRM', 'NAME')}",
            "chained": f"[{DB}]@{table}_Firm > @CM_Firm_Country | {_col('CM_COUNTRY', 'NAME')}",
        }[p]

    def clauses(self, table: str) -> list[str]:
        rows = self.m.rows
        grouped = {"column": "LAST", "enum": "KIND"}.get(self.m.property, "")
        return {"all": [], "filter": [f"~filter [{DB}]{table}_Active"],
                "joinfilter": [f"~filter [{DB}](INNER) @{table}_Firm | [{DB}]CM_InLondon"], "distinct": ["~distinct"],
                "groupby": [f"~groupBy({_col(table, grouped)})"],
                "key": [f"~primaryKey({_col(table, 'ID')})"]}[rows]

    def relational(self, name: str, table: str, head: list[str], lines: list[str], root: bool, parent: str = "",
                   cls: str = "") -> str:
        out = head + ([] if parent else [f"~mainTable [{DB}]{table}"])
        return (f"   {'*' if root else ''}{cls or self.person}[{name}]{f' extends [{parent}]' if parent else ''}: "
                "Relational\n   {\n" + "".join(f"      {x}\n" for x in out)
                + ",\n".join(f"      {x}" for x in lines) + "\n   }")

    def leg(self, name: str, base: str, root: bool) -> tuple[list[str], list[str]]:
        """(what the leg extends, the leg) of a set of Person over `base`."""
        m, table, suffix = self.m, table_of(self.m, base), "" if name == "p" else "Q"
        if m.source == "relation":
            return [], [self.relation(name, "people" if base == "CM_PERSON" else "others", root, suffix)]
        if m.source == "m2m":
            return [], [self.model_to_model(name, "Person" if base == "CM_PERSON" else "Other", root)]
        id_line = "id: " + {"distinct": _col(table, "GRP"), "groupby": f"max({_col(table, 'ID')})"}.get(
            m.rows, _col(table, "ID"))
        own = [] if m.property == "association" else [self.value(table, suffix)]
        head = self.clauses(table)
        if m.extends == "none":
            return [], [self.relational(name, table, head, [id_line] + own, root)]
        parents, parent = [], name + "Base"
        # an included mapping that holds two mappings of the class names a root of its own
        apart = m.place == "split" and name == "p" and len(self.legs) > 1
        if m.extends in ("super", "deep"):
            parents.append(self.relational(parent, table, [], [id_line], name == "p" and len(self.legs) > 1,
                                           cls="classmap::Party"))
        else:
            also = [self.value(table, suffix, decoy=True)] if m.extends == "override" else []
            parents.append(self.relational(parent, table, [], [id_line] + also, apart))
        # a middle mapping, and a leg with nothing of its own, map a property nobody asks for
        idle = f"name: {_col(table, 'LAST')}" if LEAF[m.property] != "name" else \
            f"kind: EnumerationMapping KindCodes: {_col(table, 'KIND')}"
        if m.extends == "deep":
            parents.append(self.relational(name + "Middle", table, [], [idle], apart, parent))
            parent = name + "Middle"
        return parents, [self.relational(name, table, head, own or [idle], root, parent)]

    def relation(self, name: str, fn: str, root: bool, suffix: str) -> str:
        value = {"column": "name: LAST", "expression": "name: $src.LAST->toOne()->toUpper()",
                 "enum": "kind: EnumerationMapping KindCodes: KIND",
                 "embedded": "firm\n      (\n         name: F_NAME\n      )", "inline": f"firm () Inline[fi{suffix}]",
                 "association": "+firmRef: Integer[0..1]: FIRM_ID"}[self.m.property]
        fn += "Active" if self.m.rows == "filter" else ""
        return (f"   {'*' if root else ''}{self.person}[{name}]: Relation\n   {{\n"
                f"      ~func classmap::fn::{fn}():Relation<Any>[1]\n      id: ID,\n      {value}\n   }}")

    def model_to_model(self, name: str, source: str, root: bool) -> str:
        value = {"column": "name: $src.name", "expression": "name: $src.name->map(n | $n->toUpper())",
                 "case": "name: if($src.code == 'E', |'staff', |'other')", "toone": "firm[f]: $src.firm",
                 "tomany": "tasks[t]: $src.tasks"}[self.m.property]
        kept = "      ~filter $src.active == 'Y'\n" if self.m.rows == "filter" else ""
        return (f"   {'*' if root else ''}{self.person}[{name}]: Pure\n   {{\n"
                f"      ~src classmap::src::{source}\n{kept}      id: $src.id,\n      {value}\n   }}")

    def target(self) -> list[str]:
        """The sets the property reaches, and the enumeration's codes."""
        m, out = self.m, []
        firm, rooted = "classmap::Firm", m.property != "inline" or m.asks == "back"
        if m.source == "m2m":
            for p, cls, s, src, c in (("toone", firm, "f", "Firm", "name"),
                                      ("tomany", f"{self.pkg}::Task", "t", "Task", "title")):
                if m.property == p:
                    out.append(f"   *{cls}[{s}]: Pure\n   {{\n      ~src classmap::src::{src}\n"
                               f"      id: $src.id,\n      {c}: $src.{c}\n   }}")
            return out
        relation = m.source == "relation"
        if m.property == "inline":
            for i, (_s, base) in enumerate(self.legs):
                name = "fi" + "Q" * i
                if relation:
                    out.append(f"   {'*' if i == 0 else ''}{firm}[{name}]: Relation\n   {{\n      ~func classmap::fn::"
                               f"{'people' if i == 0 else 'others'}():Relation<Any>[1]\n      name: F_NAME\n   }}")
                else:
                    t = table_of(m, base)
                    out.append(self.relational(name, t, [], [f"name: {_col(t, 'F_NAME')}"], i == 0 and not rooted,
                                               cls=firm))
        if m.property in ("toone", "association") or m.asks == "back" or m.property == "inline" and m.extends == "override":
            if relation:
                out.append(f"   *{firm}[f]: Relation\n   {{\n      ~func classmap::fn::firms():Relation<Any>[1]\n"
                           "      id: ID,\n      name: NAME\n   }")
            else:
                out.append(self.relational("f", "CM_FIRM", [], [f"id: {_col('CM_FIRM', 'ID')}",
                                                             f"name: {_col('CM_FIRM', 'NAME')}"],
                                           rooted, cls=firm))
        if m.property == "tomany" and m.asks != "reached":
            out.append(self.task([]))
        if "KindCodes" in "".join(sum((sum(self.leg(s, b, False), []) for s, b in self.legs), [])):
            out.append("   classmap::Kind: EnumerationMapping KindCodes\n   {\n      Employee: 'E',\n"
                       "      Contractor: 'C'\n   }")
        return out

    def task(self, more: list[str]) -> str:
        return self.relational("t", "CM_TASK", [], [f"id: {_col('CM_TASK', 'ID')}", f"title: {_col('CM_TASK', 'TITLE')}"] + more,
                               True, cls=f"{self.pkg}::Task")

    def joins(self) -> list[str]:
        """The sets that reach this class: the association's, and the class a query reaches it from."""
        m, out = self.m, []
        if m.property == "association" or m.asks == "back":
            if m.source == "relation":
                ends = [x for s, _b in self.legs for x in (f"employer[{s}, f]: $this.firmRef == $that.id",
                                                           f"{staff(m.dates)}[f, {s}]: $this.id == $that.firmRef")]
                out.append(f"   {self.pkg}::Employment: XStore\n   {{\n      " + ",\n      ".join(ends) + "\n   }")
            else:
                # the association's other end lands on the mapping the property names
                back = self.reached_legs() if m.asks == "back" else self.legs
                ends = [x for s, b in back for x in (f"employer[{s}, f]: [{DB}]@{table_of(m, b)}_Firm",
                                                          f"{staff(m.dates)}[f, {s}]: [{DB}]@{table_of(m, b)}_Firm")]
                out.append(f"   {self.pkg}::Employment: Relational\n   {{\n      AssociationMapping\n      (\n         "
                           + ",\n         ".join(ends) + "\n      )\n   }")
        if m.asks == "reached":
            out.append(self.task([f"person[{s}]: [{DB}]@{table_of(m, b)}_Task" for s, b in self.reached_legs()]))
        return out

    def reached_legs(self) -> list[tuple[str, str]]:
        return self.legs[1:] if self.m.sets == "two" else self.legs

    def mappings(self) -> str:
        m = self.m
        parents, own = [], []
        if m.sets == "union":
            own.append(f"   *{self.person}: Operation\n   {{\n      meta::pure::router::operations::"
                       "union_OperationSetImplementation_1__SetImplementation_MANY_(p, q)\n   }")
        for name, base in self.legs:
            above, leg = self.leg(name, base, name == "p" and m.sets != "union"
                                  and (m.sets == "two" or m.extends in ("own", "deep", "override")))
            parents += above
            own += leg
        inner, outer = parents + self.target(), own + self.joins()
        if m.place != "split":
            inner, outer = [], inner + outer
        name = f"classmap::map::{m.name}"

        def mapping(suffix: str, includes: str, sets: list[str]) -> str:
            body = ([f"   include {name}{includes}"] if includes else []) + sets
            return f"Mapping {name}{suffix}\n(\n" + "\n".join(body) + "\n)"

        if m.place == "here" or m.place == "split" and not inner:
            return mapping("", "", outer)
        if m.place == "split":
            return mapping("_Inner", "", inner) + "\n\n" + mapping("", "_Inner", outer)
        if m.place == "included":
            return mapping("_Inner", "", outer) + "\n\n" + mapping("", "_Inner", [])
        return "\n\n".join([mapping("_Inner", "", outer), mapping("_Middle", "_Inner", []),
                            mapping("", "_Middle", [])])

    def runtime(self) -> str:
        chain = "      ModelStore: [ chain: classmap::Chain ],\n" if self.m.source == "m2m" else ""
        return (f"Runtime classmap::run::{self.m.name}\n{{\n   mappings:\n   [\n      classmap::map::{self.m.name}\n"
                f"   ];\n   connections:\n   [\n{chain}      {DB}: [ {KEY}: {CONN} ]\n   ];\n}}")

    # -- the query

    def dates(self) -> str:
        said = {"none": [], "business": [AT_BUSINESS], "processing": [AT_PROCESSING],
                "both": [AT_PROCESSING, AT_BUSINESS]}[self.m.dates]
        return ", ".join("%" + d.isoformat() for d in said)

    def query(self, wanted: str | None, limit: int | None) -> str:
        m, leaf = self.m, LEAF[self.m.property]
        tds = m.form == "tds"
        root, var = f"{self.person}.all({self.dates()})", f"$x.{leaf}"
        if m.asks == "reached":
            root = f"{self.pkg}::Task.all()"
            var = f"$x.person{f'({self.dates()})' if m.dates != 'none' else ''}.{leaf}"
        if m.asks == "back":
            root = "classmap::Firm.all()"
            var = f"$x.{staff(m.dates)}{f'({self.dates()})' if m.dates != 'none' else ''}.{leaf}"
        if m.asks == "graph":
            first, _, second = leaf.partition(".")
            tree = f"#{{{self.person}{{id, {first}{f'{{{second}}}' if second else ''}}}}}#"
            return f"{root}->graphFetch({tree})->serialize({tree})"
        if m.asks == "filter":
            literal = f"classmap::Kind.{wanted}" if m.property == "enum" else f"'{wanted}'"
            root += "->filter(x | " + (f"$x.tasks->exists(t | $t.title == {literal})" if m.property == "tomany"
                                       else f"{var} == {literal}") + ")"
        if m.asks == "present":
            root += f"->filter(x | {'$x.tasks' if m.property == 'tomany' else var}->isNotEmpty())"
        if m.asks == "group" and tds:
            return f"{root}->groupBy([x | {var}], [agg(x | $x.id, y | $y->count())], ['leaf', 'n'])"
        root += (f"->project([x | $x.id, x | {var}], ['id', 'leaf'])" if tds
                 else f"->project(~[id: x | $x.id, leaf: x | {var}])")
        if m.asks == "group":
            return root + "->groupBy(~[leaf], ~[n: x | $x.id : y | $y->count()])"
        if m.asks == "cut":
            return root + ("->sort([desc('id'), asc('leaf')])" if tds
                           else "->sort([~id->descending(), ~leaf->ascending()])") + f"->limit({limit})"
        return root


# ---- a model's rows

class Answer:
    """One model's answer, from the tables: the objects its mapping makes, and the query over them."""

    def __init__(self, m: Model) -> None:
        self.m = m

    @staticmethod
    def table(name: str) -> list[dict]:
        columns, rows = TABLES[name]
        return [dict(zip(columns, r)) for r in rows]

    def in_force(self, r: dict) -> bool:
        return ("FROM_D" not in r or r["FROM_D"] <= AT_BUSINESS < r["THRU_D"]) and \
            ("IN_Z" not in r or r["IN_Z"] <= AT_PROCESSING < r["OUT_Z"])

    @staticmethod
    def one(table: str, key: str, value) -> dict | None:
        found = [r for r in Answer.table(table) if value is not None and r[key] == value]
        return found[0] if found else None

    def leaf(self, r: dict) -> list:
        """The values the query's path reads off a row: one, None where there is none, or a to-many end's."""
        p = self.m.property
        firm = self.one("CM_FIRM", "ID", r["FIRM_ID"])
        if p == "tomany":
            return [t["TITLE"] for t in self.table("CM_TASK") if t["PERSON_ID"] == r["ID"]]
        if p == "chained":
            country = self.one("CM_COUNTRY", "CODE", firm and firm["COUNTRY"])
            return [country and country["NAME"]]
        return [{"column": lambda: r["LAST"], "expression": lambda: r["LAST"] and r["LAST"].upper(),
                 "case": lambda: "staff" if r["KIND"] == "E" else "other",
                 "enum": lambda: {"E": "Employee", "C": "Contractor", None: None}[r["KIND"]],
                 "embedded": lambda: r["F_NAME"], "inline": lambda: r["F_NAME"]}.get(
            p, lambda: firm and firm["NAME"])()]

    def leg(self, base: str) -> list[tuple[dict, dict]]:
        """(row, object) of a set over `base`: the object its id and its leaf's values."""
        m = self.m
        name = base if m.dates == "none" else f"{base}_{m.dates.upper()}"
        rows = [r for r in self.table(name) if self.in_force(r) and (m.source != "view" or r["LISTED"] == "Y")]
        if m.rows == "filter":
            rows = [r for r in rows if r["ACTIVE"] == "Y"]
        if m.rows == "joinfilter":
            rows = [r for r in rows if (self.one("CM_FIRM", "ID", r["FIRM_ID"]) or {}).get("CITY") == "London"]
        made = [(r, {"id": r["GRP"] if m.rows == "distinct" else r["ID"], "leaf": self.leaf(r)}) for r in rows]
        if m.rows == "distinct":
            # over every property the mapping has: a middle mapping's too
            also = (("LAST" if LEAF[m.property] != "name" else "KIND"),) if m.extends == "deep" else ()
            made = list({json.dumps([o, [r[c] for c in also]]): (r, o) for r, o in made}.values())
        if m.rows == "groupby":
            keyed: dict = {}
            for r, o in made:
                kept = keyed.setdefault(json.dumps(o["leaf"]), (r, o))
                kept[1]["id"] = max(kept[1]["id"], o["id"])
            made = list(keyed.values())
        return made

    def objects(self) -> list[dict]:
        bases = ["CM_PERSON", "CM_OTHER"] if self.m.sets == "union" else ["CM_PERSON"]
        return [o for b in bases for _r, o in self.leg(b)]

    def flat(self, objects: list[dict]) -> list[dict]:
        """A projection's rows: one a value of a to-many end, or one with none."""
        return [{"id": o["id"], "leaf": v} for o in objects for v in o["leaf"] or [None]]

    def wanted(self) -> str:
        """The value a filter asks for: one that keeps some objects and not all."""
        objects = self.objects()
        for v in sorted({v for o in objects for v in o["leaf"] if v is not None}):
            if 0 < sum(v in o["leaf"] for o in objects) < len(objects):
                return v
        raise ValueError(f"{self.m.name}: no value of the property tells its objects apart")

    def limit(self) -> int:
        """A cut that no tie, and no order of the absent values, can move."""
        rows = sorted(self.flat(self.objects()), key=lambda r: -r["id"])
        for n in range(2, len(rows)):
            if rows[n - 1]["id"] != rows[n]["id"] and any(r["leaf"] is not None for r in rows[:n]):
                return n
        raise ValueError(f"{self.m.name}: no cut its order decides")

    def rows(self) -> list[dict]:
        m, objects = self.m, self.objects()
        if m.asks in REACHED:
            bases = {"one": ["CM_PERSON"], "two": ["CM_OTHER"], "union": ["CM_PERSON", "CM_OTHER"]}[m.sets]
            people = [x for b in bases for x in self.leg(b)]
            origin, key, end = ("CM_TASK", "ID", "PERSON_ID") if m.asks == "reached" else ("CM_FIRM", "FIRM_ID", "ID")
            out = []
            for t in self.table(origin):
                found = [o for r, o in people if t[end] is not None and r[key] == t[end]]
                # one row an object reached, or one with nothing
                out += self.flat([{"id": t["ID"], "leaf": o["leaf"]} for o in found or [{"leaf": []}]])
            return out
        if m.asks == "filter":
            objects = [o for o in objects if self.wanted() in o["leaf"]]
        if m.asks == "present":
            objects = [o for o in objects if any(v is not None for v in o["leaf"])]
        if m.asks == "graph":
            return [self.fetched(o) for o in objects]
        rows = self.flat(objects)
        if m.asks == "group":
            return [{"leaf": v, "n": sum(r["leaf"] == v for r in rows)} for v in dict.fromkeys(r["leaf"] for r in rows)]
        if m.asks == "cut":
            return sorted(rows, key=lambda r: -r["id"])[:self.limit()]
        return rows

    def fetched(self, o: dict) -> dict:
        first, _, second = LEAF[self.m.property].partition(".")
        if self.m.property == "tomany":
            return {"id": o["id"], first: [{second: v} for v in o["leaf"]]}
        [v] = o["leaf"]
        # an embedded object is on its owner's row, so it is there whatever its values are
        there = v is not None or self.m.property in ("embedded", "inline")
        return {"id": o["id"], first: ({second: v} if there else None) if second else v}


# ---- the file

HEADER = """// How a class is mapped, crossed with how a query reaches it: {models} models that hold every pair of
// {values} ways a class can be mapped and asked for that the grammar can write together, each a mapping, a runtime and a
// service. A service's name says what is special of its model. Expectations come from the calculator beside the
// generator -- see scripts/corpus/classmap.py.
//
// GENERATED by scripts/corpus/build.py -- do not edit by hand.
"""


def describe(m: Model) -> str:
    return "; ".join(AXES[a][getattr(m, a)] for a in NAMES)


def service_text(m: Model) -> str:
    text, answer = Text(m), Answer(m)
    rows = answer.rows()
    if not rows or not any(v not in (None, []) for r in rows for k, v in r.items() if k not in ("id", "n")):
        raise ValueError(f"{m.name}: an empty or hollow answer tests nothing")
    graph = m.asks == "graph"
    payload = json.dumps({"builder": {"_type": "json"}, "values": rows} if graph else rows, separators=(",", ":"))
    query = text.query(answer.wanted() if m.asks == "filter" else None, answer.limit() if m.asks == "cut" else None)
    return f"""Service stress::{m.name}
{{
    pattern: '/stress/classmap/{m.name.lower()}';
    documentation: '{describe(m)}.';
    execution: Single
    {{
        query: |{query};
        mapping: classmap::map::{m.name};
        runtime: classmap::run::{m.name};
    }}
  testSuites:
  [
    {m.name}_suite:
    {{
      data:
      [
        connections:
        [
          {KEY}:
            Reference
            #{{
              {DATA}
            }}#
        ]
      ]
      tests:
      [
        expected_rows:
        {{
{"" if graph else "          serializationFormat: PURE_TDSOBJECT;" + chr(10)}          asserts:
          [
            matchesOracle:
              EqualToJson
              #{{
                expected:
                  ExternalFormat
                  #{{
                    contentType: 'application/json';
                    data: '{payload}';
                  }}#;
              }}#
          ]
        }}
      ]
    }}
  ]
}}"""


def render(every: list[Model]) -> str:
    names = {m.name for m in every}
    if len(names) != len(every):
        raise ValueError("two models of one name")
    texts = [Text(m) for m in every]
    return "\n\n".join([
        HEADER.format(models=len(every), values=sum(len(v) for v in AXES.values())), classes_text(), store_text(),
        source_text(), "###Mapping\nimport meta::pure::metamodel::relation::*;\nimport meta::pure::metamodel::type::*;",
        "\n\n".join(t.mappings() for t in texts), "###Runtime", "\n\n".join(t.runtime() for t in texts), data_text(),
        "###Service", "\n\n".join(service_text(m) for m in every)]) + "\n"


def feature_names(m: Model) -> list[str]:
    """The features parity.py counts a model for: each value that is not the plain one."""
    return [f"CM {a} {getattr(m, a)}" for a in NAMES if getattr(m, a) != next(iter(AXES[a]))]


if __name__ == "__main__":
    known = {m.name: m for m in models()}
    sys.stdout.write(render([known[name.removeprefix("stress::")] for name in sys.argv[1:]]))
