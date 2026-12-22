"""Arithmetic on a column that came through a join. 1 million rows; each matches 3 rows of 30 columns, as a coupon meets
its scenarios. usage: micro_flat.py"""
import time
from common import session
c = session(1); K = 30
c.execute("CREATE TABLE l AS SELECT CAST(range % 2000 AS INTEGER) AS k, 1.0 + range * 1e-6 AS x, 0.5 + range * 1e-7 AS r FROM range(0, 1000000)")
c.execute("CREATE TABLE d AS SELECT CAST(k AS INTEGER) AS k, s, %s FROM range(0, 2000) a(k), range(0, 3) b(s)" % ", ".join("0.9 + (k + %d) * 1e-5 AS d%d" % (i, i) for i in range(K)))
S = lambda f: ", ".join("sum(%s)" % f.replace("#", str(i)) for i in range(K))
for name, q in {
    "the join alone": "SELECT sum(x), %s FROM l JOIN d USING (k)" % S("d#"),
    "x * d + x * r": "SELECT %s FROM l JOIN d USING (k)" % S("x * d# * (d# + r)"),
    "the same, x and r computed first": "SELECT %s FROM (SELECT x + 0.0E0 AS x, r + 0.0E0 AS r, d.* FROM l JOIN d USING (k))" % S("x * d# * (d# + r)"),
    "x and x * r computed first": "SELECT %s FROM (SELECT x + 0.0E0 AS x, x * r AS xr, d.* FROM l JOIN d USING (k))" % S("d# * (x * d# + xr)"),
}.items():
    best = 1e9
    for _ in range(3):
        t0 = time.perf_counter(); r = c.execute(q).fetchone(); best = min(best, time.perf_counter() - t0)
    print("%-36s %6.0f ms   %.3f" % (name, best * 1e3, r[0]))
