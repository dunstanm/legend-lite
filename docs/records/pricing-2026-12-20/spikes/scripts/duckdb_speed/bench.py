"""Times versions of one spike's SQL and checks every answer against the first version's.
usage: bench.py <options|monte_carlo|trees|swaps> <version,version...> [threads,threads] [repeats]
Versions are the module's VERSIONS. Each runs in a fresh DuckDB; the time is the statement and the fetch of its answer."""
import importlib, os, sys, time
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))   # also under python -I
from common import session

def run(sql, tables, threads, repeats):
    c = session(threads); tables(c)
    times = []
    for _ in range(repeats):
        t0 = time.perf_counter()
        out = c.execute(sql).fetchnumpy()
        times.append(time.perf_counter() - t0)
    c.close()
    return times, list(out.values())   # masked where null

def diff(ref, got):
    """the worst difference, relative to the column's largest value; the keys must be the same"""
    worst = 0.0
    for a, b in zip(ref, got, strict=True):
        if len(a) != len(b): return "%d ROWS, NOT %d" % (len(b), len(a))
        if np.ma.getmaskarray(a).any() or np.ma.getmaskarray(b).any(): return "NULLS"
        a, b = np.asarray(a), np.asarray(b)
        if a.dtype.kind in "fO" and b.dtype.kind in "fO" and not isinstance(a[0], str):
            if not (np.isfinite(a.astype(float)).all() and np.isfinite(b.astype(float)).all()): return "NOT FINITE"
            worst = max(worst, float(np.max(np.abs(a.astype(float) - b.astype(float))) / np.max(np.abs(a.astype(float)))))
        elif not np.array_equal(a, b): return "KEYS DIFFER"
    return "%.1e" % worst

if __name__ == "__main__":
    m = importlib.import_module(sys.argv[1])
    threads = [int(t) for t in (sys.argv[3] if len(sys.argv) > 3 else "1,4").split(",")]
    repeats = int(sys.argv[4]) if len(sys.argv) > 4 else 3
    ref = {}
    for name in sys.argv[2].split(","):
        tables, make = m.VERSIONS[name]
        sql = make(); cells = []; off = []
        for t in threads:
            times, got = run(sql, tables, t, repeats)
            off.append(diff(ref.setdefault(tables, got), got))
            cells.append("%d thread%s %.3f s (to %.3f)" % (t, "s"[:t > 1], min(times), max(times)))
        print("%-12s %6d chars  %s; %d rows, off by %s" % (name, len(sql), ", ".join(cells), len(got[0]), " and ".join(off)), flush=True)
