"""
The Pure-test rows: legend-engine's own Pure tests that the relational corpus does not hold, on legend-lite, a row a test
(docs/designs/2026-12-23-parity-program.md, step 6). They are a floor to pass, never the measure.

  bazel run //scripts/corpus:pure_tests                      the counts and the work list, from the committed file
  bazel run //scripts/corpus:pure_tests -- --cause <words>   the tests of one cause
  bazel run //scripts/corpus:update_pure_tests               run the tests and write the file again

parity/pure-rows.tsv holds one line a test: its family, its name, what legend-engine does with it (upstream's own build
runs it and it passes; this lane does not run legend-engine), what lite does with it on DuckDB
(//spec:semi_structured_verdicts, //spec:model_to_model_verdicts), and the cause. No count is committed. A row that
leaves `same` is a test whose answer moved: the user's call (AGENTS.md, the dev loop's step 6).
"""
from __future__ import annotations

import json
import re
import sys
from collections import Counter, defaultdict
from pathlib import Path

PINNED = Path(__file__).resolve().parent / "parity" / "pure-rows.tsv"
HEADER = ["family", "test", "engine", "duckdb", "cause"]
OUT_OF_SCOPE = "out of the program's scope: "

# tests that call legend-engine's own functions over a graph fetch tree or its router, and run no query
INTERNALS = re.compile(
    r"::sourceTreeCalc::|::enrichSourceTeeNode::|::directConditionalCurrents::|::graphFetch::tests::routing::"
    r"|::propertyTreeConversion::")
# DuckDB's own error, as its driver words every class of it
DATABASE_RAISES = re.compile(r"^DataError: .*\b[A-Z][A-Za-z ]* Error: ")
XML = "::modelToModel::test::xmlStore::"

# lite's message -> its cause, first match; a message none matches is refused under its own words, so a new refusal
# shows as a new cause and never joins an old one
CAUSES: list[tuple[str, str]] = [
    # the second: a mapping such a file declares
    (r"does not parse: |is not a known class, mapping, runtime", "a file lite does not parse"),
    (r"unknown function 'explodeSemiStructured'", "the store function explodeSemiStructured"),
    (r"engine dynafunction 'array_\w+'", "the store functions over arrays (array_max and the like)"),
    (r"typeName_Any_1__String_1_", "typeName of a semi-structured value"),
    (r"^MappingResolutionException: property '(firm|customer|tradeContent|address|instanceContent|tags)' of class", "a Binding on a column"),
    (r"^MappingResolutionException: association '.*' is not mapped", "a model-to-model query over a source association"),
    (r"a property of source class '.*' its own mapping leaves out",
     "a model-to-model transform that reads a property the source's own mapping leaves out"),
    (r"M2M explosion", "a model-to-model explosion (property*)"),
    (r"a graph over a class mapped in Pure reads a child through \w+ of .*, which is no join",
     "a model-to-model graph fetch child read from an object nested in its source"),
    (r"reads a target set that is not mapped in Pure", "a model-to-model property handed on to a class no Pure set maps"),
    (r"is not supported: its model-to-model set in '.*' gives it",
     "a model-to-model property that is an object or a list, read as a value"),
    (r"a query over a class mapped in Pure, '.*', reads", "a model-to-model transform lite does not plan yet"),
    (r"over a row of .*: the row carries no columns of", "a subtype test or a match over a source's object"),
    (r"object-space expression node Typed\w+ is not substitutable", "an expression over objects lite does not plan yet"),
    (r"^MappingResolutionException: property '.*' of class '.*' (is not mapped in|has no binding in) mapping",
     "a property its class's own set does not map"),
    (r"mapped through multiple set IDs", "all() over a class mapped by several sets"),
    (r"^MappingResolutionException: class '.*' is not mapped", "a model connection of objects as the source"),
    (r"ambiguous overload of '.*::mapping::", "a function and a mapping of one name"),
    (r"^resolve: ambiguous reference", "a name two imported packages hold"),
    (r"Unknown type: '[^']*~[^']*'", "a Measure's unit as a type"),
    (r"^NotImplementedException: derived graph leaf|graph child '.*' of class '.*' has no sub-tree",
     "a graph fetch leaf that is a derived property over more than its own columns"),
    (r"^NotImplementedException: graph child '", "a graph fetch child mapped by an embedded or model-to-model property"),
    (r"class query under TypedEval", "a query called through a function value"),
    (r"TypedMilestonedAccess", "a milestoned property in a model-to-model transform"),
    (r"uses the whole source instance", "a model-to-model transform that passes on the whole source object"),
    (r"JSON-sourced class '.*' declares no scalar", "a JSON source class with no plain property of its own"),
    (r"object-space operation TypedGraphFetch", "a graph fetch over objects"),
    (r"serialize config flag", "a serialize option lite does not have"),
    (r"model-to-model binding node Typed\w+ is not substitutable", "a model-to-model transform lite cannot compose yet"),
    (r"reads one value by its place|compares in order, and its actual", "an assert on the order of rows no sort gives"),
    (r"^NotImplementedException: multi-hop navigation|^NotImplementedException: aggregate '",
     "a navigation of several steps into a document"),
    (r"unknown function '|which the platform does not carry yet", "a function lite does not have"),
    (r"^type: from\(\) argument", "a mapping held in a variable"),
]
_CAUSES = [(re.compile(rx), cause) for rx, cause in CAUSES]
_JSON = re.compile(r"^AssertFailed: JSON strings don't represent semantically same object, expected: (.*), actual: (.*)$")


def json_difference(expected: str, actual: str) -> str:
    want, got = json.loads(expected), json.loads(actual)
    if got == [want]:
        return "one result is written as a list of one"
    if '"source":' in expected and '"source":' not in actual:
        return "a checked fetch leaves out the source record"
    return "a value differs"


def classify(test: str, kind: str, reason: str) -> tuple[str, str]:
    if kind == "pass":
        return "same", ""
    if INTERNALS.search(test):
        return "refused", OUT_OF_SCOPE + "legend-engine's own functions over a graph fetch tree"
    if XML in test:
        return "refused", OUT_OF_SCOPE + "XML, a later family"
    m = _JSON.match(reason)
    if m:
        return "wrong", json_difference(m[1], m[2])
    if reason.startswith("AssertFailed: ") and "rows underivable" not in reason:
        return "wrong", "a value differs"
    if DATABASE_RAISES.search(reason):
        return "wrong", "the database raises"
    for rx, cause in _CAUSES:
        if rx.search(reason):
            return "refused", cause
    return "refused", "unnamed: " + re.sub(r"\d+", "N", reason)[:100].strip()


def write(out: Path, verdicts: list[Path]) -> None:
    rows = []
    for path in verdicts:
        for line in path.read_text(encoding="utf-8").splitlines():
            family, test, kind, reason = line.split("\t")
            rows.append((family, test, "same", *classify(test, kind, reason)))
    if not rows or len({r[:2] for r in rows}) != len(rows):
        raise SystemExit("pure_tests.py: no tests, or one named twice")
    lines = ["# legend-engine's own Pure tests on legend-lite (scripts/corpus/pure_tests.py; "
             "bazel run //scripts/corpus:update_pure_tests)", "\t".join(HEADER)]
    lines += ["\t".join(r) for r in sorted(rows)]
    out.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")


def read() -> list[dict[str, str]]:
    lines = PINNED.read_text(encoding="utf-8").splitlines()
    if lines[1].split("\t") != HEADER:
        raise SystemExit(f"pure_tests.py: {PINNED.name} has another header")
    return [dict(zip(HEADER, line.split("\t"), strict=True)) for line in lines[2:]]


def board(rows: list[dict[str, str]]) -> list[str]:
    out = []
    scoped = [r for r in rows if not r["cause"].startswith(OUT_OF_SCOPE)]
    for family in sorted({r["family"] for r in rows}):
        by = Counter(r["duckdb"] for r in scoped if r["family"] == family)
        apart = sum(r["family"] == family for r in rows) - sum(by.values())
        out.append(f"{family}: tests {sum(by.values())}: same {by['same']}, refused {by['refused']}, wrong {by['wrong']}"
                   + (f"; {apart} more out of scope" if apart else ""))
    causes: dict[tuple[str, str], Counter[str]] = defaultdict(Counter)
    for r in scoped:
        if r["duckdb"] != "same":
            causes[(r["duckdb"], r["cause"])][r["family"]] += 1
    out += ["", "THE WORK LIST"]
    for (verdict, cause), families in sorted(causes.items(), key=lambda kv: (-sum(kv[1].values()), kv[0])):
        out.append(f"  {sum(families.values()):5d}  {verdict:8s} {cause}  ({', '.join(sorted(families))})")
    return out


def main() -> None:
    args = sys.argv[1:]
    if args and args[0] == "--write":
        write(Path(args[1]), [Path(a) for a in args[2:]])
        return
    rows = read()
    if args and args[0] == "--cause":
        want = " ".join(args[1:])
        hits = [r for r in rows if want in r["cause"]]
        print("\n".join("\t".join(r[k] for k in HEADER) for r in hits))
        print(f"\n{len(hits)} rows", file=sys.stderr)
        return
    print("\n".join(board(rows)))


if __name__ == "__main__":
    main()
