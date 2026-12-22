"""Does the key's kind matter?  100,000 swaps, 2 payouts each, 6.5 million coupons: value each trade, by a whole number,
by a short text key and by a long one; and the join from a payout to its trade by the instrument."""
import duckdb, time
c = duckdb.connect(); c.execute("SET threads=4"); print("duckdb", duckdb.__version__)
c.execute("""CREATE TABLE payout AS SELECT t AS tid, 'SW'||lpad(t::VARCHAR,8,'0') AS sid, 'OTC-SWAP-2026-12-'||lpad(t::VARCHAR,12,'0') AS lid,
  p AS pid, CASE p WHEN 0 THEN 'FIXED' ELSE 'FLOAT' END AS pname, 1e6+t AS n FROM range(100000) a(t), range(2) b(p)""")
c.execute("CREATE TABLE trade AS SELECT DISTINCT tid, 'TRADE-'||lpad(tid::VARCHAR,14,'0') AS trade_id, sid, lid, 'CSA'||(tid%5) AS csa FROM payout")
def best(q):
    b = 9
    for _ in range(5):
        t = time.perf_counter(); r = c.execute(q).fetchone(); b = min(b, time.perf_counter() - t)
    return b * 1000, r
for name, k, k2 in [("whole number", "tid", "pid"), ("text, 10 characters", "sid", "pname"), ("text, 29 characters", "lid", "pname")]:
    q = f"""SELECT count(*), sum(v) FROM (SELECT {k}, csa, sum(n*x.cf*0.0001) v FROM payout JOIN trade USING ({k}),
        (SELECT range AS cf FROM range(33)) x GROUP BY {k}, csa)"""
    print("%-22s %7.1f ms  %s" % ((name,) + best(q)))
q = """WITH d AS (SELECT *, row_number() OVER () AS no FROM trade)
  SELECT count(*), sum(v) FROM (SELECT no, sum(n*x.cf*0.0001) v FROM (SELECT p.n, d.no FROM payout p JOIN d USING (lid)) p, (SELECT range AS cf FROM range(33)) x GROUP BY no)"""
print("%-22s %7.1f ms  %s" % (("long text, numbered first",) + best(q)))
