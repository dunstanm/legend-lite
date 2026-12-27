# Copyright 2026 Legend Contributors
# SPDX-License-Identifier: Apache-2.0
"""THE QUANTLIB ORACLE'S BOOKS: what QuantLib says the trades of a book are worth, and what each gains as a curve moves.

A book is rows of legend-lite's own tables (books.tsv names each book's files).  The mapping package reads the rows the
pricing library reads and asks QuantLib; the answers are written in the columns the library's functions return
(pricing::values, pricing::deltas), so a test compares row with row.  A person runs --write and commits the
answers; CI never runs QuantLib.

To add a trade, add its rows to the book, run --write, and read what changed.

usage: books.py --write [book]            freeze QuantLib's answers, and books.ledger.tsv
       books.py --check [book]            report DRIFT, STALE, UNSNAPPED, GONE or HAND (exit 1 on any)
       books.py compare book file [tol]   judge a file of rows (a function's columns) against the frozen answers of
                                          the same columns; needs no QuantLib
       books.py curves book               each knot by its name, and the discount factor QuantLib reads there
"""
import csv
import hashlib
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)  # python -I leaves the script's folder off the path
LEDGER = os.path.join(HERE, "books.ledger.tsv")
QUANTLIB = "1.44.1"
# How far an answer may be from the one frozen, relative to the larger of 1 and the answer: two machines' last digits.
# A frozen answer this close is kept as it is written.  A delta is a difference of values a basis point apart, rounded
# to 8 places, so its last digits are the values' last digits.
DRIFT = {"values": 1e-12, "deltas": 1e-7}
KEY = slice(0, -1)

from mapping.tables import ANSWERS  # noqa: E402 (after the path)


def books():
    with open(os.path.join(HERE, "books.tsv"), encoding="utf-8") as f:
        lines = [l for l in f.read().splitlines() if l and not l.startswith("#")]
    return {r["book"]: r for r in csv.DictReader(lines, delimiter="\t")}


def chosen(name):
    known = books()
    if name is not None and name not in known:
        sys.exit("no book %s in books.tsv; it has %s" % (name, ", ".join(known)))
    return [known[name]] if name else list(known.values())


def inputs(book):
    """A book's files, each with whether its tables take the place of those before it."""
    found = []
    for i, part in enumerate(book["input"].split(" ")):
        how, _, path = part.rpartition(":")
        if how not in (("",) if i == 0 else ("add", "replace")):
            sys.exit("%s: its input %s is not a file, then add:<file> or replace:<file>" % (book["book"], part))
        found.append((os.path.join(ROOT, path), how == "replace"))
    return found


def outputs(book):
    """A book's answers: each kind it has, with its file."""
    return [(kind, os.path.join(ROOT, book[kind])) for kind in ANSWERS if book[kind] != "-"]


def sha(*paths):
    h = hashlib.sha256()
    for path in paths:
        with open(path, "rb") as f:
            h.update(f.read().replace(b"\r\n", b"\n"))  # a checkout's line endings are not a change
    return h.hexdigest()


def mapping_sha():
    """One digest of the code that reads a book: an answer frozen by other code is stale."""
    h = hashlib.sha256()
    for path in sorted([os.path.join(HERE, "books.py")] + [os.path.join(HERE, "mapping", f)
                       for f in os.listdir(os.path.join(HERE, "mapping")) if f.endswith(".py")]):
        with open(path, "rb") as f:
            h.update(os.path.basename(path).encode() + b"\0" + f.read().replace(b"\r\n", b"\n") + b"\0")
    return h.hexdigest()


def load(book):
    from mapping.tables import Book
    texts = []
    for path, replaces in inputs(book):
        with open(path, encoding="utf-8") as f:
            texts.append((f.read(), replaces))
    return Book(*texts)


def quantlib():
    import QuantLib as ql
    if ql.__version__ != QUANTLIB:
        sys.exit("this is QuantLib %s; the answers are QuantLib %s's" % (ql.__version__, QUANTLIB))


def answers(book):
    """QuantLib's answers of each kind the book has.  A key that would not survive its file, or is there twice, is
    refused."""
    from mapping import values
    from mapping.tables import OracleRefusal
    held, found = load(book), {}
    for kind, _ in outputs(book):
        rows, seen = values.every(held) if kind == "values" else moved(book, values.valuations(held)), set()
        for r in rows:
            key = tuple(map(str, r[KEY]))
            if any(c in part for part in key for c in ',"\r\n'):
                raise OracleRefusal("ROWS", "a comma, a quote or a line end in the key %s" % (key,))
            if key in seen:
                raise OracleRefusal("ROWS", "two answers for %s" % (key,))
            seen.add(key)
        found[kind] = rows
    return found


def run_deltas(book, valuation, model):
    from mapping import deltas
    return deltas.deltas(load(book), valuation, model)


def moved(book, runs):
    """Each valuation's deltas, a process each: a delta is the book valued four times for each knot of each curve."""
    import multiprocessing
    with multiprocessing.Pool() as pool:
        return [r for part in pool.starmap(run_deltas, [(book, valuation, model) for valuation, model in runs])
                for r in part]


def text(kind, found, path):
    """The answers as a file.  One already frozen keeps its digits where the new one differs only by NOISE, so a
    snap on another machine changes the lines that changed."""
    was = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            was = {tuple(r)[KEY]: r[-1] for r in list(csv.reader(f.read().splitlines()))[1:]}

    def digits(key, value):
        old = was.get(tuple(map(str, key)))
        return old if old is not None and abs(float(old) - value) <= DRIFT[kind] * max(1.0, abs(value)) else repr(value)
    return ",".join(ANSWERS[kind]) + "\n" + "".join(",".join(map(str, r[KEY])) + "," + digits(r[KEY], r[-1]) + "\n"
                                                    for r in found)


def kept(path, kind=None):
    """A file of answers by key, and its kind.  Columns that are no function's, or a key there twice, is refused."""
    with open(path, encoding="utf-8") as f:
        rows = list(csv.reader(f.read().splitlines()))
    kinds = [k for k, columns in ANSWERS.items() if rows and tuple(rows[0]) == columns and kind in (None, k)]
    if not kinds:
        sys.exit("%s: its columns are not %s" % (path, " or ".join(",".join(ANSWERS[k]) for k in ([kind] if kind else ANSWERS))))
    found = {}
    for r in rows[1:]:
        if len(r) != len(rows[0]) or tuple(r[KEY]) in found:
            sys.exit("%s: a row of another width, or a key twice: %s" % (path, ",".join(r)))
        found[tuple(r[KEY])] = float(r[-1])
    return found, kinds[0]


def ledger():
    if not os.path.exists(LEDGER):
        return {}
    with open(LEDGER, encoding="utf-8") as f:
        lines = [l for l in f.read().splitlines() if l and not l.startswith("#")]
    return {r["book"]: r for r in csv.DictReader(lines, delimiter="\t")}


def digests(book):
    return dict(input_sha256=sha(*[p for p, _ in inputs(book)]), answers_sha256=sha(*[p for _, p in outputs(book)]),
                mapping_sha256=mapping_sha())


def write(name):
    quantlib()
    rows = ledger()
    for book in chosen(name):
        found = answers(book)
        for kind, path in outputs(book):
            frozen = text(kind, found[kind], path)
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "w", encoding="utf-8", newline="\n") as f:
                f.write(frozen)
        rows[book["book"]] = dict(book=book["book"], quantlib=QUANTLIB, answers=sum(map(len, found.values())),
                                  **digests(book))
        print("WROTE %s: %s" % (book["book"], ", ".join("%d %s" % (len(found[k]), k) for k in found)))
    columns = ("book", "quantlib", "answers", "input_sha256", "answers_sha256", "mapping_sha256")
    with open(LEDGER, "w", encoding="utf-8", newline="\n") as f:
        f.write("# THE QUANTLIB ORACLE'S BOOKS' LEDGER (README.md, \"Books\"): what each book's answers were frozen from.\n"
                "# Written by books.py --write; never edited by hand.\n")
        f.write("\t".join(columns) + "\n")
        for b in sorted(set(rows) & set(books())):
            f.write("\t".join(str(rows[b][c]) for c in columns) + "\n")


def proofs():
    """What the mapping's words are held to, each: its line, how far off it is, and how far it may be."""
    from mapping import hand
    gap, where = hand.worst()
    yield ("HAND %d overnight forms, fixed, half fixed and ahead: furthest from QuantLib %.1e (%s)" % (
        len(hand.FORMS) + len(hand.SHIFTED), gap, where), gap, hand.TOLERANCE)


def check(name):
    quantlib()
    rows, issues = ledger(), []
    for line, gap, tolerance in proofs():
        print(line)
        if not gap <= tolerance:
            issues.append("HAND: " + line + ": QuantLib's words no longer mean the contract's")
    for book in chosen(name):
        b, led = book["book"], rows.get(book["book"])
        if led is None:
            issues.append("UNSNAPPED: %s: not in books.ledger.tsv" % b)
            continue
        for column, now in digests(book).items():
            if led[column] != now:
                issues.append("STALE: %s: %s is no longer what the answers were frozen from" % (b, column))
        found = answers(book)
        for kind, path in outputs(book):
            was, now = kept(path, kind)[0], {tuple(map(str, r[KEY])): r[-1] for r in found[kind]}
            off = [k for k in sorted(set(was) | set(now))
                   if k not in was or k not in now or not abs(was[k] - now[k]) <= DRIFT[kind] * max(1.0, abs(was[k]))]
            issues += ["DRIFT: %s: %s kept %s now %s" % (b, " ".join(k), was.get(k), now.get(k)) for k in off]
            print("CHECK %s: %d %s, %d differ" % (b, len(now), kind, len(off)))
    for b in sorted(set(rows) - set(books())) if name is None else []:
        issues.append("GONE: %s: in books.ledger.tsv but not in books.tsv" % b)
    if issues:
        sys.exit("\n".join(issues))


def compare(name, path, tolerance):
    """A file of a function's rows against the frozen answers of the same columns: within the tolerance times the
    larger of 1 and the answer."""
    (book,) = chosen(name)
    now, kind = kept(path)
    if book[kind] == "-":
        sys.exit("%s has no %s" % (name, kind))
    was = kept(os.path.join(ROOT, book[kind]), kind)[0]
    both = sorted(set(was) & set(now))
    gap = {k: abs(was[k] - now[k]) / max(1.0, abs(was[k])) for k in both}
    off = [k for k in both if not gap[k] <= tolerance]
    for label, keys in (("MISSING", sorted(set(was) - set(now))), ("EXTRA", sorted(set(now) - set(was)))):
        for k in keys:
            print(label, *k)
    for k in off:
        print("OFF", *k, "QuantLib", was[k], "given", now[k], "by %.1e" % gap[k])
    worst = max(both, key=gap.get) if both else None
    print("%d %s compared, %d off, %d missing, %d extra; furthest apart %s" % (
        len(both), kind, len(off), len(set(was) - set(now)), len(set(now) - set(was)),
        "%.1e at %s" % (gap[worst], " ".join(worst)) if worst else "none"))
    sys.exit(1 if off or set(was) ^ set(now) else 0)


def curves(name):
    quantlib()
    from mapping import curves as c, names
    (book,) = chosen(name)
    b = load(book)
    print("MODEL_ID,MARKET_ID,NAME,KNOT_DATE,KNOT_VALUE,DISCOUNT_FACTOR")
    for kind in b.rows("MD_CURVE"):
        for market in b.rows("MD_MARKET"):
            model, m, curve = kind["MODEL_ID"], market["MARKET_ID"], kind["CURVE_ID"]
            if c.knots(b, model, m, curve):
                handle = c.curve(b, model, m, curve)
                for row, date, value in c.knots(b, model, m, curve):
                    print(",".join([model, m, names.knot(kind, row), row["KNOT_DATE"], repr(value),
                                    repr(handle.discount(date))]))


def main(args):
    if args[:1] == ["--write"] and len(args) <= 2:
        write(args[1] if len(args) == 2 else None)
    elif args[:1] == ["--check"] and len(args) <= 2:
        check(args[1] if len(args) == 2 else None)
    elif args[:1] == ["compare"] and len(args) in (3, 4):
        compare(args[1], args[2], float(args[3]) if len(args) == 4 else 1e-10)
    elif args[:1] == ["curves"] and len(args) == 2:
        curves(args[1])
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
