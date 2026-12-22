"""What the DuckDB speed scripts share: each spike's tables, made as its test makes them, in a fresh in-memory DuckDB
set up as lite's sessions run."""
import os, re
import duckdb
HERE = os.path.dirname(os.path.abspath(__file__))
DATA = os.path.join(HERE, "..", "..", "data")

def session(threads):
    c = duckdb.connect()
    c.execute("SET disabled_optimizers = 'projection_pullup'")   # as lite's DuckDB sessions run
    c.execute("SET threads = %d" % threads)
    c.execute("SET enable_progress_bar = false")
    return c

def load(c, file, only=""):
    for line in open(os.path.join(DATA, file)):
        if line.strip() and only in line:
            c.execute(line.strip().rstrip(";"))

RATES = """cals (cal VARCHAR, ci INTEGER); holiday (hcal VARCHAR, hd DATE)
knots (curve VARCHAR, pillar VARCHAR, kd DATE, z DOUBLE); curves (curve VARCHAR, cid INTEGER, interp VARCHAR, extrap VARCHAR)
legs (trade INTEGER, leg INTEGER, dir INTEGER, kind VARCHAR, ccy VARCHAR, notional DOUBLE, start_d DATE, end_d DATE, months INTEGER, cal VARCHAR, bdc VARCHAR, eom INTEGER, paycal VARCHAR, paylag INTEGER, dc VARCHAR, rate DOUBLE, idx VARCHAR, lookback INTEGER, lockout INTEGER, shift INTEGER)
indices (idx VARCHAR, tenor INTEGER, fixdays INTEGER, icl VARCHAR, ibdc VARCHAR, ieom INTEGER, idc VARCHAR, pcurve VARCHAR)
fras (trade INTEGER, fidx VARCHAR, fv DATE, fm DATE, k DOUBLE, notional DOUBLE, dir INTEGER)
deposits (trade INTEGER, ccy VARCHAR, notional DOUBLE, ds DATE, de DATE, k DOUBLE, dc VARCHAR)
scen (sid INTEGER, scurve VARCHAR, spillar VARCHAR, dz DOUBLE)"""
OPTIONS = """spots (pair VARCHAR, spot DOUBLE)
fxo (trade INTEGER, pair VARCHAR, fcurve VARCHAR, dcurve VARCHAR, expiry DATE, k DOUBLE, w INTEGER, notional DOUBLE, vol DOUBLE)
caps (trade INTEGER, k DOUBLE, w INTEGER, vol DOUBLE, model VARCHAR)
swaptions (trade INTEGER, expiry DATE, k DOUBLE, w INTEGER, vol DOUBLE, model VARCHAR)"""

def create(c, tables):
    for t in re.split(r"[;\n]", tables):
        c.execute("CREATE TABLE " + re.sub(r"([A-Z])([,)])", r"\1 NOT NULL\2", t.strip()))

def rates(c):
    create(c, RATES)
    load(c, "lr_data.sql")
    c.execute("DELETE FROM curves")
    c.execute("INSERT INTO curves VALUES ('EUR_D', 1, 'LINEAR_ZERO', 'FLAT_FWD'), ('EUR_3M', 2, 'LINEAR_ZERO', 'FLAT_FWD'), ('USD_D', 3, 'LINEAR_ZERO', 'FLAT_FWD')")

def swaps(c, copies=14286, shards=1, shard=0):
    """copies x 7 swaps, those of one shard, the FRA and the deposit (on shard 0), and the 89 scenarios"""
    rates(c)
    load(c, "risk_scen.sql")
    c.execute("CREATE TEMP TABLE base AS SELECT * FROM legs"); c.execute("DELETE FROM legs")
    c.execute("""INSERT INTO legs SELECT trade + 100 * g, leg, dir, kind, ccy, notional * (1 + (g % 7) * 0.125), start_d + CAST(g % 97 AS INTEGER),
        end_d + CAST(g % 97 AS INTEGER), months, cal, bdc, eom, paycal, paylag, dc, rate + CAST(g % 11 AS DOUBLE) * 0.00006103515625, idx, lookback, lockout, shift
        FROM base, range(0, {}) t(g) WHERE g % {} = {}""".format(copies, shards, shard))
    c.execute("DROP TABLE base")
    if shard: c.execute("DELETE FROM fras"); c.execute("DELETE FROM deposits")

def options(c, copies=7143):
    """copies x 14 options: 5 FX options, 4 caps and floors, 5 swaptions"""
    rates(c)
    create(c, OPTIONS)
    for t in ("legs", "fras", "deposits"): c.execute("DELETE FROM " + t)
    load(c, "opt_data.sql")
    NF, VF, KF = "(1 + CAST(g % 5 AS DOUBLE) * 0.125)", "(1 + CAST(g % 11 AS DOUBLE) * 0.03125)", "CAST(g % 11 AS DOUBLE) * 0.00006103515625"
    T, DAY = "CAST(trade + 1000 * g AS INTEGER)", "{} + CAST(g % 97 AS INTEGER)"
    for t, cols in (("fxo", [T, "pair", "fcurve", "dcurve", DAY.format("expiry"), "k * (1 + CAST(g % 7 AS DOUBLE) * 0.015625)", "w", "notional * " + NF, "vol * " + VF]),
            ("caps", [T, "k + " + KF, "w", "vol * " + VF, "model"]),
            ("swaptions", [T, DAY.format("expiry"), "k + " + KF, "w", "vol * " + VF, "model"]),
            ("legs", [T, "leg", "dir", "kind", "ccy", "notional * " + NF, DAY.format("start_d"), DAY.format("end_d"), "months", "cal", "bdc", "eom", "paycal", "paylag",
                "dc", "CASE WHEN kind = 'FIXED' THEN rate + " + KF + " ELSE rate END", "idx", "lookback", "lockout", "shift"])):
        c.execute("CREATE TEMP TABLE base AS SELECT * FROM " + t); c.execute("DELETE FROM " + t)
        c.execute("INSERT INTO %s SELECT %s FROM base, range(0, %d) gen(g)" % (t, ", ".join(cols), copies))
        c.execute("DROP TABLE base")

def one(c):
    c.execute("CREATE TABLE one (x INTEGER NOT NULL)"); c.execute("INSERT INTO one VALUES (1)")

def strikes(c, lo, hi, n=100):
    c.execute("CREATE TABLE trades (trade INTEGER NOT NULL, k DOUBLE NOT NULL)")
    c.execute("INSERT INTO trades VALUES " + ", ".join("(%d, %r)" % (i, lo + (hi - lo) * i / (n - 1)) for i in range(n)))
    one(c)
def asian_one(c):   # one's twin: bench.py compares the versions that name the same tables
    one(c)

def unguarded(sql):
    """lite's SQL without its checks for a zero divisor: a measurement of what they cost, since each check reads the
    divisor once more"""
    mark = " = 0 THEN error(chr(31) || ("
    while mark in sql:
        end = sql.index(mark); i = end; depth = 0
        while not (depth == 0 and sql.startswith("WHEN ", i)):   # back to the check's own WHEN
            i -= 1
            depth += (sql[i] == ")") - (sql[i] == "(")
        els = sql.index(" || chr(31)) ", end) + len(" || chr(31)) ")
        if sql.startswith("ELSE ", els) and sql[:i].endswith("CASE "):   # CASE WHEN d = 0 THEN .. ELSE x END is x
            j = els + 5; depth = 0; k = j; case = 0
            while True:
                depth += (sql[k] == "(") - (sql[k] == ")")
                case += sql.startswith("CASE ", k) and depth == 0
                if depth == 0 and sql.startswith(" END", k):
                    if case == 0: break
                    case -= 1
                k += 1
            sql = sql[:i - 5] + "(" + sql[j:k] + ")" + sql[k + 4:]
        else:   # one WHEN among others
            sql = sql[:i] + sql[els:]
    return sql

def puts(c):
    strikes(c, 80.0, 120.0)
def swaptions(c):
    strikes(c, 0.02, 0.04)
