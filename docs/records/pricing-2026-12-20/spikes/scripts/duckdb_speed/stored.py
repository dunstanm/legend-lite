"""What it saves to keep the per-day tables (calendars, curves, forwards, payment days, overnight growth) stored, not made
inside the pricing statement. usage: stored.py"""
import re, sys, time
from common import session, swaps
from swaps import npv
from bench import diff

def steps(sql):
    """the WITH steps of a statement, in order, and what follows them"""
    out, i = [], sql.index("WITH ") + 5
    while True:
        m = re.compile(r"\s*(?:--[^\n]*\n\s*)*(\w+) AS (?:NOT MATERIALIZED |MATERIALIZED )?\(").match(sql, i)
        j, depth, quoted = m.end(), 1, False
        while depth:
            if sql[j] == "'": quoted = not quoted
            if not quoted: depth += (sql[j] == "(") - (sql[j] == ")")
            j += 1
        out.append((m[1], sql[m.start():j].strip(), sql[m.end():j - 1]))
        if sql[j] != ",": return out, sql[j:]
        i = j + 1
DAILY = "days marked adj bdays conv adjd nodes segs grid adjm ixs rules fdates fwds paydays pays odays overnight".split()

if __name__ == "__main__":
    all_steps, rest = steps(npv())
    for copies in (1, 14286):
        for threads in (1, 4):
            c = session(threads); swaps(c, copies)
            best = lambda q: min((lambda t0: (c.execute(q).fetchnumpy(), time.perf_counter() - t0)[1])(time.perf_counter()) for _ in range(5))
            whole, ref = best(npv()), list(c.execute(npv()).fetchnumpy().values())
            t0 = time.perf_counter()
            for name, _, body in all_steps:
                if name in DAILY: c.execute("CREATE TABLE %s AS %s" % (name, body))
            made = time.perf_counter() - t0
            q = "WITH " + ",\n".join(text for name, text, _ in all_steps if name not in DAILY) + rest
            print("%6d swaps, %d thread%s: one statement %.3f s; per-day tables made in %.3f s, then priced in %.3f s (%s)" % (7 * copies, threads, "s"[:threads > 1], whole, made, best(q),
                diff(ref, list(c.execute(q).fetchnumpy().values()))))
