"""DuckDB 2.0.1 benchmark: zero-data-literal wide-row joint Newton vs lean6n-style swept bootstrap vs skinny Pure.

Every equation coefficient, knot index, weight, and Jacobian inverse H0 is read from DuckDB tables
(no problem data is written into SQL literals). Uses the exact DuckDB setting from lite/common.py:
  SET disabled_optimizers = 'projection_pullup'

Usage (offline with cached DuckDB 2.0.1):
  uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-21-multicurve/bench_duckdb_100k.py
"""
import gzip
import json
import math
import time
from pathlib import Path
import duckdb

HERE = Path(__file__).resolve().parent
ORACLE = HERE.parent.parent.parent / "tools" / "quantlib-oracle"
STEP_TOL = 1e-12
RES_TOL = 1e-10
MAX_W = 4


def load_case(name: str):
    c = json.loads((ORACLE / "cases" / f"{name}.json").read_text(encoding="utf-8"))
    n = c["unknowns"]
    nk0 = len(c["knot_times"][0]) - 1
    times = [t for ts in c["knot_times"] for t in ts[1:]]
    x0 = [0.0] + [0.03 * t for t in times]
    terms = []
    by_eq = [[] for _ in range(n)]
    for tid, (eq, c0, c1, ws) in enumerate(c["terms"]):
        terms.append((tid, eq, float(c0), float(c1), [(int(j), float(w)) for j, w in ws]))
        by_eq[eq].append(terms[-1])
    order = sorted(range(n), key=lambda i: (times[i], 0 if i < nk0 else 1, i))
    return {
        "name": name,
        "n": n,
        "nk0": nk0,
        "times": times,
        "k0": [float(v) for v in c["k0"]],
        "k1": [float(v) for v in c["k1"]],
        "x0": x0,
        "terms": terms,
        "by_eq": by_eq,
        "scenarios": [(s["name"], [float(q) for q in s["quotes"]]) for s in c["scenarios"]],
        "order": order,
    }


def load_answers():
    out = {}
    with gzip.open(ORACLE / "answers.jsonl.gz", "rt", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                a = json.loads(line)
                out[(a["case"], a["scenario"])] = [float(v) for v in a["x"]]
    return out


def connect(threads: int):
    c = duckdb.connect()
    c.execute("SET disabled_optimizers = 'projection_pullup'")
    c.execute(f"SET threads = {threads}")
    return c


def setup_tables(c, cd, dist: str, s_count: int):
    n = cd["n"]
    nk0 = cd["nk0"]
    c.execute("""
        DROP TABLE IF EXISTS terms; DROP TABLE IF EXISTS term_w; DROP TABLE IF EXISTS eqs;
        DROP TABLE IF EXISTS gvec; DROP TABLE IF EXISTS q_base; DROP TABLE IF EXISTS scen_q;
        DROP TABLE IF EXISTS q_wide; DROP TABLE IF EXISTS x0_ref; DROP TABLE IF EXISTS seed_x;
        DROP TABLE IF EXISTS kd; DROP TABLE IF EXISTS case_arr; DROP TABLE IF EXISTS h0;
        DROP TABLE IF EXISTS h0_wide;
    """)
    c.execute("CREATE TABLE terms (tid INT, eq_id INT, c0 DOUBLE, c1 DOUBLE)")
    c.execute("CREATE TABLE term_w (tid INT, j INT, w DOUBLE)")
    c.execute("CREATE TABLE eqs (eq_id INT, k0 DOUBLE, k1 DOUBLE)")
    c.execute("CREATE TABLE gvec (i INT, g DOUBLE)")
    c.execute("CREATE TABLE q_base (sc_idx INT, eq_id INT, curve INT, k INT, t DOUBLE, q DOUBLE)")

    term_rows = []
    tw_rows = []
    for tid, eq, c0, c1, ws in cd["terms"]:
        term_rows.append((tid, eq, c0, c1))
        for j, w in ws:
            tw_rows.append((tid, j, w))
    c.executemany("INSERT INTO terms VALUES (?,?,?,?)", term_rows)
    c.executemany("INSERT INTO term_w VALUES (?,?,?)", tw_rows)
    c.executemany("INSERT INTO eqs VALUES (?,?,?)", [(i, cd["k0"][i], cd["k1"][i]) for i in range(n)])
    c.executemany("INSERT INTO gvec VALUES (?,?)", [(i, 0.0) for i in range(n)])
    qb_rows = []
    for si, (_, qs) in enumerate(cd["scenarios"]):
        for i in range(n):
            curve = 0 if i < nk0 else 1
            k = i + 1 if i < nk0 else i - nk0 + 1
            qb_rows.append((si, i, curve, k, cd["times"][i], qs[i]))
    c.executemany("INSERT INTO q_base VALUES (?,?,?,?,?,?)", qb_rows)

    if dist == "neema_8bp":
        sql = "CREATE TABLE scen_q AS SELECT 0::INT AS s, eq_id, q FROM q_base WHERE sc_idx = 0"
        if s_count > 1:
            sql += f"""
                UNION ALL SELECT g::INT AS s, b.eq_id,
                  b.q + CAST(((g % 11) - 5) AS DOUBLE) * CAST(0.0001220703125 AS DOUBLE)
                      + CAST((((g * 7 + b.k * 3 + b.curve) % 13) - 6) AS DOUBLE) * CAST(0.000030517578125 AS DOUBLE) AS q
                FROM q_base b, range(1, {s_count}) t(g) WHERE b.sc_idx = 0
            """
        c.execute(sql)
    elif dist == "stress_250bp":
        n_base = min(s_count, len(cd["scenarios"]))
        parts = [f"SELECT {si}::INT AS s, eq_id, q FROM q_base WHERE sc_idx = {si}" for si in range(n_base)]
        if s_count > n_base:
            max_t = cd["times"][-1]
            # Coprime moduli 97, 53, 37 => 190,217 unique curve shapes
            parts.append(f"""
                SELECT g::INT AS s, b.eq_id, b.q
                  + (CAST((g % 97) AS DOUBLE) / 96.0::DOUBLE * 0.045::DOUBLE - 0.020::DOUBLE)
                  + (CAST(((g * 17) % 53) AS DOUBLE) / 52.0::DOUBLE * 0.030::DOUBLE - 0.015::DOUBLE) * (b.t / {max_t!r}::DOUBLE - 0.5::DOUBLE)
                  + CASE WHEN b.curve = 1 THEN (CAST(((g * 31) % 37) AS DOUBLE) / 36.0::DOUBLE * 0.012::DOUBLE - 0.006::DOUBLE) ELSE 0.0::DOUBLE END AS q
                FROM q_base b, range({n_base}, {s_count}) t(g) WHERE b.sc_idx = 0
            """)
        c.execute("CREATE TABLE scen_q AS " + " UNION ALL ".join(parts))
    else:
        raise ValueError(dist)

    c.execute("CREATE TABLE x0_ref (k INT, v DOUBLE)")
    c.executemany("INSERT INTO x0_ref VALUES (?,?)", [(k, cd["x0"][k]) for k in range(n + 1)])
    c.execute(f"CREATE TABLE seed_x AS SELECT g::INT AS s, r.k, r.v FROM range(0, {s_count}) t(g), x0_ref r")

    # Pre-pivoted quotes table (s, q0..q_{n-1}, q_arr)
    q_cols = ", ".join(f"max(CASE WHEN eq_id = {i} THEN q END) AS q{i}" for i in range(n))
    q_arr = ", ".join(f"q{i}" for i in range(n))
    c.execute(f"CREATE TABLE q_wide AS SELECT s, {q_arr}, list_value({q_arr}) AS q_arr FROM (SELECT s, {q_cols} FROM scen_q GROUP BY s)")

    # Per-knot equation table for lean6n-style swept bootstrap (1 row per knot in pillar-time order)
    max_terms = max(len(ts) for ts in cd["by_eq"])
    kd_cols = ["pos INT", "eq_id INT", "k_var INT", "k0 DOUBLE", "k1 DOUBLE", "x_init DOUBLE"]
    for t in range(1, max_terms + 1):
        kd_cols.append(f"c0_{t} DOUBLE, c1_{t} DOUBLE, ws_{t} DOUBLE")
        for wi in range(MAX_W):
            kd_cols.append(f"j{wi}_{t} INT, w{wi}_{t} DOUBLE")
    c.execute(f"CREATE TABLE kd ({', '.join(kd_cols)})")
    kd_rows = []
    for pos, eq in enumerate(cd["order"]):
        k_var = eq + 1
        row = [pos, eq, k_var, cd["k0"][eq], cd["k1"][eq], cd["x0"][k_var]]
        eq_ts = cd["by_eq"][eq]
        for t_idx in range(max_terms):
            if t_idx < len(eq_ts):
                _, _, c0, c1, ws = eq_ts[t_idx]
                w_self = sum(w for j, w in ws if j == k_var)
                row.extend([c0, c1, w_self])
                for wi in range(MAX_W):
                    if wi < len(ws):
                        row.extend([ws[wi][0], ws[wi][1]])
                    else:
                        row.extend([0, 0.0])
            else:
                row.extend([0.0, 0.0, 0.0])
                for _ in range(MAX_W):
                    row.extend([0, 0.0])
        kd_rows.append(tuple(row))
    placeholders = ",".join("?" for _ in kd_rows[0])
    c.executemany(f"INSERT INTO kd VALUES ({placeholders})", kd_rows)

    # 1-row DB table holding all equation metadata as arrays for wide_joint_h0_db (zero SQL data literals)
    c0_all = [t[2] for t in cd["terms"]]
    c1_all = [t[3] for t in cd["terms"]]
    eq_all = [t[1] for t in cd["terms"]]
    j_cols = [[t[4][wi][0] if wi < len(t[4]) else 0 for t in cd["terms"]] for wi in range(MAX_W)]
    w_cols = [[t[4][wi][1] if wi < len(t[4]) else 0.0 for t in cd["terms"]] for wi in range(MAX_W)]
    c.execute("""
        CREATE TABLE case_arr (
          k0 DOUBLE[], k1 DOUBLE[], x0 DOUBLE[],
          eq_id INT[], c0 DOUBLE[], c1 DOUBLE[],
          j0 INT[], w0 DOUBLE[], j1 INT[], w1 DOUBLE[],
          j2 INT[], w2 DOUBLE[], j3 INT[], w3 DOUBLE[]
        )
    """)
    c.execute(
        "INSERT INTO case_arr VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
        (cd["k0"], cd["k1"], cd["x0"], eq_all, c0_all, c1_all,
         j_cols[0], w_cols[0], j_cols[1], w_cols[1], j_cols[2], w_cols[2], j_cols[3], w_cols[3]),
    )
    # Also 1-row scalar wide table for equations so wide_joint_h0_db uses zero array indexing
    cm_defs = []
    cm_vals = []
    for i in range(n):
        cm_defs.extend([f"k0_{i} DOUBLE", f"k1_{i} DOUBLE", f"x0_{i+1} DOUBLE"])
        cm_vals.extend([cd["k0"][i], cd["k1"][i], cd["x0"][i + 1]])
    for tid, eq, c0, c1, ws in cd["terms"]:
        cm_defs.extend([f"c0_{tid} DOUBLE", f"c1_{tid} DOUBLE"])
        cm_vals.extend([c0, c1])
        for wi, (j, w) in enumerate(ws):
            cm_defs.append(f"w_{tid}_{wi} DOUBLE")
            cm_vals.append(w)
    c.execute(f"CREATE TABLE case_wide ({', '.join(cm_defs)})")
    c.execute(f"INSERT INTO case_wide VALUES ({','.join('?' for _ in cm_vals)})", tuple(cm_vals))


def compute_h0_db(c, n: int) -> float:
    """Computes H0 = J(x0, q0)^-1 inside DuckDB via relational Gauss-Jordan and stores h0 and 1-row h0_wide."""
    t0 = time.perf_counter()
    c.execute(f"""
        CREATE OR REPLACE TABLE h0 AS
        WITH RECURSIVE
        xs AS (SELECT k, v FROM seed_x WHERE s = 0),
        ex AS (SELECT tw.tid, sum(tw.w * xs.v) AS es FROM term_w tw JOIN xs ON tw.j = xs.k GROUP BY tw.tid),
        qs AS (SELECT eq_id, q FROM scen_q WHERE s = 0),
        ev AS (SELECT t.tid, t.eq_id AS i, (t.c0 + t.c1 * qs.q) * exp(ex.es) AS e
               FROM terms t JOIN qs ON t.eq_id = qs.eq_id JOIN ex ON t.tid = ex.tid),
        jmat AS (SELECT ev.i, tw.j - 1 AS j, sum(ev.e * tw.w) AS v
                 FROM ev JOIN term_w tw ON ev.tid = tw.tid AND tw.j >= 1 GROUP BY ev.i, tw.j - 1),
        grid AS (SELECT a.i, b.i AS j FROM gvec a CROSS JOIN gvec b),
        aug AS (
          SELECT 0 AS k, g.i, g.j, coalesce(jm.v, 0.0::DOUBLE) AS v FROM grid g LEFT JOIN jmat jm ON g.i = jm.i AND g.j = jm.j
          UNION ALL
          SELECT 0 AS k, g.i, g.j + {n} AS j, CASE WHEN g.i = g.j THEN 1.0::DOUBLE ELSE 0.0::DOUBLE END AS v FROM grid g
        ),
        gj AS (
          SELECT k, i, j, v FROM aug
          UNION ALL
          SELECT k + 1, i, j,
            CASE WHEN i = k THEN pkj / CASE WHEN abs(pkk) < 1e-14::DOUBLE THEN 0.0::DOUBLE/0.0::DOUBLE ELSE pkk END
                 ELSE v - (pik / CASE WHEN abs(pkk) < 1e-14::DOUBLE THEN 0.0::DOUBLE/0.0::DOUBLE ELSE pkk END) * pkj END AS v
          FROM (
            SELECT k, i, j, v,
              sum(CASE WHEN j = k THEN v ELSE 0.0::DOUBLE END) OVER (PARTITION BY k, i) AS pik,
              sum(CASE WHEN i = k THEN v ELSE 0.0::DOUBLE END) OVER (PARTITION BY k, j) AS pkj,
              sum(CASE WHEN i = k AND j = k THEN v ELSE 0.0::DOUBLE END) OVER (PARTITION BY k) AS pkk
            FROM gj WHERE k < {n}
          ) s
        )
        SELECT i, j - {n} AS j, v AS h FROM gj WHERE k = {n} AND j >= {n}
    """)
    piv = ", ".join(
        f"max(CASE WHEN i = {i} AND j = {j} THEN h END) AS h_{i}_{j}"
        for i in range(n) for j in range(n)
    )
    c.execute(f"CREATE OR REPLACE TABLE h0_wide AS SELECT {piv} FROM h0")
    return time.perf_counter() - t0


def run_swept_lean6n(c, cd, sweeps: int, m1: int = 3, m2: int = 1, out_table: str = "out_sw") -> tuple[float, int]:
    """Fair lean6n-style table-joined lockstep sweep: joins only 1 row of `kd` per round (zero CASE over knots, zero data literals)."""
    n = cd["n"]
    max_terms = max(len(ts) for ts in cd["by_eq"])

    def stage_sql(seed_sql: str, total_rounds: int, pos_expr: str, m_steps: int) -> str:
        # Unroll m_steps Newton steps inside the recursive step (all reading the single active kd row `d`).
        # DuckDB executes all rows in lockstep; only 1 row of kd is joined per round.
        d_ws_pass = ", ".join(f"ws_{t}" for t in range(1, max_terms + 1))
        d_j_pass = ", ".join(f"c0_{t}, c1_{t}, ws_{t}, " + ", ".join(f"j{wi}_{t}, w{wi}_{t}" for wi in range(MAX_W)) for t in range(1, max_terms + 1))
        d_j_alias = ", ".join(
            f"d.c0_{t}, d.c1_{t}, d.ws_{t}, " + ", ".join(f"d.j{wi}_{t}, d.w{wi}_{t}" for wi in range(MAX_W))
            for t in range(1, max_terms + 1)
        )
        body = (
            f"SELECT w.s, w.r, w.x_arr, qw.q_arr[d.eq_id + 1] AS q_act, d.k_var, d.k0, d.k1, {d_j_alias} "
            f"FROM w JOIN q_wide qw ON w.s = qw.s "
            f"CROSS JOIN (SELECT * FROM kd WHERE pos = {pos_expr}) d "
            f"WHERE w.r < {total_rounds}"
        )
        for st in range(m_steps):
            e_defs = []
            for t in range(1, max_terms + 1):
                lin = " + ".join(f"w{wi}_{t} * x_arr[j{wi}_{t} + 1]" for wi in range(MAX_W))
                e_defs.append(f"(c0_{t} + c1_{t} * q_act) * exp({lin}) AS e_{t}")
            f_sum = "k0 + k1 * q_act + " + " + ".join(f"e_{t}" for t in range(1, max_terms + 1))
            df_sum = " + ".join(f"ws_{t} * e_{t}" for t in range(1, max_terms + 1))
            upd_list = ", ".join(
                "0.0::DOUBLE" if k == 0 else f"CASE WHEN k_var = {k} THEN x_arr[{k+1}] - (({f_sum}) / ({df_sum})) ELSE x_arr[{k+1}] END"
                for k in range(n + 1)
            )
            keep_d = f", q_act, k_var, k0, k1, {d_j_pass}" if st < m_steps - 1 else ""
            body = (
                f"SELECT s, r, list_value({upd_list}) AS x_arr{keep_d} "
                f"FROM (SELECT s, r, x_arr, q_act, k_var, k0, k1, {d_j_pass}, {', '.join(e_defs)} FROM ({body}))"
            )
        return f"""
            WITH RECURSIVE w AS (
              {seed_sql}
              UNION ALL
              SELECT s, r + 1 AS r, x_arr FROM ({body})
            )
            SELECT s, x_arr FROM w WHERE r = {total_rounds}
        """

    x0_list = ", ".join(f"max(CASE WHEN k = {k} THEN v END)" for k in range(n + 1))
    seed1 = f"SELECT qw.s, 0 AS r, x0s.x_arr FROM q_wide qw CROSS JOIN (SELECT list_value({x0_list}) AS x_arr FROM x0_ref) x0s"
    t0 = time.perf_counter()
    c.execute("CREATE OR REPLACE TEMP TABLE sw_s1 AS " + stage_sql(seed1, n, "(SELECT max(r) FROM w)", m1))
    if sweeps > 1:
        rounds2 = (sweeps - 1) * n
        seed2 = "SELECT s, 0 AS r, x_arr FROM sw_s1"
        c.execute(f"CREATE OR REPLACE TABLE {out_table} AS " + stage_sql(seed2, rounds2, f"(SELECT max(r) % {n} FROM w)", m2))
    else:
        c.execute(f"CREATE OR REPLACE TABLE {out_table} AS SELECT s, x_arr FROM sw_s1")
    ms = time.perf_counter() - t0
    c.execute("DROP TABLE IF EXISTS sw_s1")
    return ms, n + (sweeps - 1) * n


def run_wide_joint_h0_db(c, cd, rounds: int, dynamic: bool, out_table: str = "out_wj") -> float:
    """Wide-row frozen-H0 + Anderson joint Newton reading EVERY coefficient and H0 from DB tables (zero data literals)."""
    n = cd["n"]
    # Build expressions referencing ONLY columns from `w`, `qw`, `cm` (case_wide), `hm` (h0_wide)
    init_x = ", ".join(f"cm.x0_{k} AS x{k}, cm.x0_{k} AS vp{k}, 0.0::DOUBLE AS pp{k}" for k in range(1, n + 1))
    x_cols = ", ".join(f"x{k}" for k in range(1, n + 1))
    state_pass = ", ".join(f"w.x{k}, w.vp{k}, w.pp{k}" for k in range(1, n + 1))
    state_plain = ", ".join(f"x{k}, vp{k}, pp{k}" for k in range(1, n + 1))

    f_defs = []
    for i in range(n):
        parts = [f"cm.k0_{i} + cm.k1_{i} * qw.q{i}"]
        for tid, eq, c0, c1, ws in cd["by_eq"][i]:
            lin = " + ".join(
                "0.0::DOUBLE" if j == 0 else f"cm.w_{tid}_{wi} * w.x{j}"
                for wi, (j, _) in enumerate(ws)
            )
            coef = f"cm.c0_{tid}" if c1 == 0.0 else f"(cm.c0_{tid} + cm.c1_{tid} * qw.q{i})"
            parts.append(f"{coef} * exp({lin})")
        f_defs.append(" + ".join(parts) + f" AS f{i}")

    hm_pass = ", ".join(f"hm.h_{i}_{j}" for i in range(n) for j in range(n))
    p_defs = [
        "-(" + " + ".join(f"h_{i}_{j} * f{j}" for j in range(n)) + f") AS p{i+1}"
        for i in range(n)
    ]
    p_pass = ", ".join(f"p{k}" for k in range(1, n + 1))
    num_expr = " + ".join(f"p{k} * (p{k} - pp{k})" for k in range(1, n + 1))
    den_expr = " + ".join(f"(p{k} - pp{k}) * (p{k} - pp{k})" for k in range(1, n + 1))
    mp_expr = "greatest(" + ", ".join(f"abs(p{k})" for k in range(1, n + 1)) + ")"

    if dynamic:
        upd_cols = ", ".join(
            f"CASE WHEN done <> 0 THEN x{k} ELSE (1.0::DOUBLE - beta) * (x{k} + p{k}) + beta * (vp{k} + pp{k}) END AS x{k}, "
            f"CASE WHEN done <> 0 THEN vp{k} ELSE x{k} END AS vp{k}, "
            f"CASE WHEN done <> 0 THEN pp{k} ELSE p{k} END AS pp{k}"
            for k in range(1, n + 1)
        )
        where_filter = f"w.done = 0 AND w.it < {rounds}"
        final_filter = f"done <> 0 OR it = {rounds}"
        done_expr = f"CASE WHEN done <> 0 THEN done WHEN mp >= 0.0::DOUBLE AND mp <= {STEP_TOL!r}::DOUBLE THEN 1 WHEN NOT (mp >= 0.0::DOUBLE) THEN -1 ELSE 0 END"
        it_expr = "CASE WHEN done <> 0 THEN it ELSE it + 1 END"
    else:
        upd_cols = ", ".join(
            f"(1.0::DOUBLE - beta) * (x{k} + p{k}) + beta * (vp{k} + pp{k}) AS x{k}, x{k} AS vp{k}, p{k} AS pp{k}"
            for k in range(1, n + 1)
        )
        where_filter = f"w.it < {rounds}"
        final_filter = f"it = {rounds}"
        done_expr = f"CASE WHEN mp >= 0.0::DOUBLE AND mp <= {STEP_TOL!r}::DOUBLE THEN 1 ELSE 0 END"
        it_expr = "it + 1"

    sql = f"""
        CREATE OR REPLACE TABLE {out_table} AS
        WITH RECURSIVE w AS (
          SELECT qw.s, 0 AS it, 0 AS done, {init_x}
          FROM q_wide qw CROSS JOIN case_wide cm
          UNION ALL
          SELECT s, {it_expr} AS it, {done_expr} AS done, {upd_cols}
          FROM (
            SELECT s, it, done, {state_plain}, {p_pass}, {mp_expr} AS mp,
              CASE WHEN it > 0 AND ({den_expr}) > 1e-30::DOUBLE
                   THEN greatest(-5.0::DOUBLE, least(5.0::DOUBLE, ({num_expr}) / ({den_expr})))
                   ELSE 0.0::DOUBLE END AS beta
            FROM (
              SELECT s, it, done, {state_plain}, {", ".join(p_defs)}
              FROM (
                SELECT w.s, w.it, w.done, {state_pass}, {hm_pass}, {", ".join(f_defs)}
                FROM w JOIN q_wide qw ON w.s = qw.s CROSS JOIN case_wide cm CROSS JOIN h0_wide hm
                WHERE {where_filter}
              ) s1
            ) s2
          ) s3
        )
        SELECT s, it, done, {x_cols} FROM w WHERE {final_filter}
    """
    t0 = time.perf_counter()
    c.execute(sql)
    return time.perf_counter() - t0


def run_rel_skinny(c, cap: int = 30, out_table: str = "out_rel") -> float:
    """Exact committed Approach 2 skinny (s, k) solver from PricingSpikeMultiCurveTest.relStep."""
    sql = f"""
        CREATE OR REPLACE TABLE {out_table} AS
        WITH RECURSIVE st AS (
          SELECT s, k, v, v AS vp, 0.0::DOUBLE AS pp, 0 AS it, 0 AS done FROM seed_x
          UNION ALL
          SELECT s, k,
            CASE WHEN k = 0 THEN 0.0::DOUBLE
                 WHEN done <> 0 THEN v
                 ELSE (1.0::DOUBLE - beta) * (v + pv) + beta * (vp + pp) END AS v,
            CASE WHEN done <> 0 THEN vp ELSE v END AS vp,
            CASE WHEN done <> 0 THEN pp ELSE pv END AS pp,
            CASE WHEN done <> 0 THEN it ELSE it + 1 END AS it,
            CASE WHEN done <> 0 THEN done
                 WHEN maxp >= 0.0::DOUBLE AND maxp <= {STEP_TOL!r}::DOUBLE THEN 1
                 WHEN NOT (maxp >= 0.0::DOUBLE) THEN -1 ELSE 0 END AS done
          FROM (
            SELECT *,
              CASE WHEN it > 0 AND den > 1e-30::DOUBLE THEN greatest(-5.0::DOUBLE, least(5.0::DOUBLE, num / den)) ELSE 0.0::DOUBLE END AS beta
            FROM (
              SELECT j.*,
                max(abs(j.pv)) OVER (PARTITION BY j.s) AS maxp,
                sum(CASE WHEN j.k >= 1 THEN j.pv * (j.pv - j.pp) ELSE 0.0::DOUBLE END) OVER (PARTITION BY j.s) AS num,
                sum(CASE WHEN j.k >= 1 THEN (j.pv - j.pp) * (j.pv - j.pp) ELSE 0.0::DOUBLE END) OVER (PARTITION BY j.s) AS den
              FROM (
                SELECT a.s, a.k, a.v, a.vp, a.pp, a.it, a.done,
                  CASE WHEN a.k = 0 THEN 0.0::DOUBLE ELSE pvec.p END AS pv
                FROM (SELECT * FROM st WHERE done = 0 AND it < {cap}) a
                LEFT JOIN (
                  SELECT f.s, h0.i + 1 AS pk, sum(0.0::DOUBLE - h0.h * f.fv) AS p
                  FROM (
                    SELECT sq.s, e.eq_id, (e.k0 + e.k1 * sq.q) + te.tv AS fv
                    FROM eqs e JOIN scen_q sq ON e.eq_id = sq.eq_id
                    JOIN (
                      SELECT ex.s, t.eq_id, sum((t.c0 + t.c1 * sq2.q) * exp(ex.es)) AS tv
                      FROM (
                        SELECT a2.s, tw.tid, sum(tw.w * a2.v) AS es
                        FROM (SELECT s, k, v FROM st WHERE done = 0 AND it < {cap}) a2
                        JOIN term_w tw ON tw.j = a2.k GROUP BY a2.s, tw.tid
                      ) ex
                      JOIN terms t ON t.tid = ex.tid
                      JOIN scen_q sq2 ON sq2.s = ex.s AND sq2.eq_id = t.eq_id
                      GROUP BY ex.s, t.eq_id
                    ) te ON te.s = sq.s AND te.eq_id = e.eq_id
                  ) f JOIN h0 ON f.eq_id = h0.j GROUP BY f.s, h0.i
                ) pvec ON a.s = pvec.s AND a.k = pvec.pk
              ) j
            ) j2
          ) j3
        )
        SELECT s, k, it, done, v FROM st WHERE done <> 0 OR it = {cap}
    """
    t0 = time.perf_counter()
    c.execute(sql)
    return time.perf_counter() - t0


def check_residuals(c, cd, answers, dist: str, s_count: int, mode: str, table: str):
    """Independent residual and QuantLib oracle check for all S scenarios."""
    n = cd["n"]
    if mode == "skinny":
        x_tab = table
    elif mode == "wide_arr":
        unpiv = " UNION ALL ".join(f"SELECT s, {k}::INT AS k, x_arr[{k+1}] AS v FROM {table}" for k in range(n + 1))
        c.execute(f"CREATE OR REPLACE TEMP TABLE _chk_x AS {unpiv}")
        x_tab = "_chk_x"
    elif mode == "wide_cols":
        unpiv = " UNION ALL ".join(
            [f"SELECT s, 0::INT AS k, 0.0::DOUBLE AS v FROM {table}"]
            + [f"SELECT s, {k}::INT AS k, x{k} AS v FROM {table}" for k in range(1, n + 1)]
        )
        c.execute(f"CREATE OR REPLACE TEMP TABLE _chk_x AS {unpiv}")
        x_tab = "_chk_x"
    else:
        raise ValueError(mode)

    # Fast residual via wide columns (exact same formula, zero joins against term_w)
    if mode in ("wide_arr", "wide_cols"):
        x_ref = (lambda j: "0.0::DOUBLE" if j == 0 else f"w.x_arr[{j+1}]") if mode == "wide_arr" else (lambda j: "0.0::DOUBLE" if j == 0 else f"w.x{j}")
        abs_eqs = []
        for i in range(n):
            parts = [f"cm.k0_{i} + cm.k1_{i} * qw.q{i}"]
            for tid, eq, c0, c1, ws in cd["by_eq"][i]:
                lin = " + ".join("0.0::DOUBLE" if j == 0 else f"cm.w_{tid}_{wi} * {x_ref(j)}" for wi, (j, _) in enumerate(ws))
                coef = f"cm.c0_{tid}" if c1 == 0.0 else f"(cm.c0_{tid} + cm.c1_{tid} * qw.q{i})"
                parts.append(f"{coef} * exp({lin})")
            abs_eqs.append("abs(" + " + ".join(parts) + ")")
        rows, max_res, bad = c.execute(f"""
            SELECT count(*), max(mf), count(*) FILTER (WHERE mf IS NULL OR isnan(mf) OR mf > {RES_TOL})
            FROM (SELECT greatest({", ".join(abs_eqs)}) AS mf FROM {table} w JOIN q_wide qw ON w.s = qw.s CROSS JOIN case_wide cm)
        """).fetchone()
    else:
        rows, max_res, bad = c.execute(f"""
            WITH ex AS (SELECT x.s, tw.tid, sum(tw.w * x.v) AS es FROM {x_tab} x JOIN term_w tw ON tw.j = x.k GROUP BY x.s, tw.tid),
                 te AS (SELECT ex.s, t.eq_id, sum((t.c0 + t.c1 * sq.q) * exp(ex.es)) AS tv
                        FROM ex JOIN terms t ON t.tid = ex.tid JOIN scen_q sq ON sq.s = ex.s AND sq.eq_id = t.eq_id
                        GROUP BY ex.s, t.eq_id),
                 fv AS (SELECT sq.s, e.eq_id, abs((e.k0 + e.k1 * sq.q) + te.tv) AS af
                        FROM eqs e JOIN scen_q sq ON e.eq_id = sq.eq_id JOIN te ON te.s = sq.s AND te.eq_id = e.eq_id),
                 per_s AS (SELECT s, max(af) AS mf FROM fv GROUP BY s)
            SELECT count(*), max(mf), count(*) FILTER (WHERE mf IS NULL OR isnan(mf) OR mf > {RES_TOL}) FROM per_s
        """).fetchone()

    n_oracle = min(s_count, len(cd["scenarios"])) if dist == "stress_250bp" else 1
    ql_err = 0.0
    for si in range(n_oracle):
        ref = answers[(cd["name"], cd["scenarios"][si][0])]
        for k, v in c.execute(f"SELECT k, v FROM {x_tab} WHERE s = {si}").fetchall():
            d = abs(v - ref[k])
            if math.isnan(d) or d > ql_err:
                ql_err = d
    if mode != "skinny":
        c.execute("DROP TABLE IF EXISTS _chk_x")
    return rows, (float("nan") if max_res is None else max_res), bad, ql_err


def main():
    answers = load_answers()
    c0 = connect(1)
    ver = c0.execute("SELECT version()").fetchone()[0]
    c0.close()
    print(f"DUCKDB_VERSION={ver} (projection_pullup disabled, ZERO SQL data literals)")
    print("CASE\tDIST\tSOLVER\tS\tTHREADS\tTIME_S\tQL_ERR\tMAX_RES\tBAD\tEXTRA")

    for cname in ("multicurve_xccy_usd_csa", "multicurve_tenor_basis"):
        cd = load_case(cname)
        sweeps_list = [8, 9] if cname == "multicurve_xccy_usd_csa" else [12]
        joint_dyn_cap = 14 if cname == "multicurve_xccy_usd_csa" else 10
        joint_fix = 10 if cname == "multicurve_xccy_usd_csa" else 7

        for dist in ("neema_8bp", "stress_250bp"):
            for s_count in (1, 1000, 100000):
                c = connect(4)
                setup_tables(c, cd, dist, s_count)
                h0_s = compute_h0_db(c, cd["n"])
                if s_count == 1:
                    print(f"STAGE_H0\t{cname}\t{dist}\t{h0_s*1000:.1f}ms")

                threads_to_run = (1, 4) if s_count == 100000 else (4,)

                # 1. Fair lean6n-style swept bootstrap (table-joined, 1 row of kd per round, zero data literals)
                for sw in sweeps_list:
                    if dist == "neema_8bp" and sw > sweeps_list[0]:
                        continue
                    for th in threads_to_run:
                        c.execute(f"SET threads = {th}")
                        dt, rds = run_swept_lean6n(c, cd, sw, m1=3, m2=1, out_table="out_sw")
                        rows, mr, bad, qe = check_residuals(c, cd, answers, dist, s_count, "wide_arr", "out_sw")
                        print(f"{cname}\t{dist}\tswept_lean6n(W={sw})\t{s_count}\t{th}T\t{dt:.3f}\t{qe:.2e}\t{mr:.2e}\t{bad}/{rows}\trounds={rds}", flush=True)

                # 2. Wide-row frozen-H0 + Anderson joint Newton (DB tables for case + H0, zero data literals)
                for th in threads_to_run:
                    c.execute(f"SET threads = {th}")
                    cap = 30 if dist == "stress_250bp" else joint_dyn_cap
                    dt = run_wide_joint_h0_db(c, cd, cap, True, out_table="out_wj")
                    it_min, it_avg, it_max = c.execute("SELECT min(it), avg(it), max(it) FROM out_wj").fetchone()
                    rows, mr, bad, qe = check_residuals(c, cd, answers, dist, s_count, "wide_cols", "out_wj")
                    print(f"{cname}\t{dist}\twide_joint_h0_db(dyn)\t{s_count}\t{th}T\t{dt:.3f}\t{qe:.2e}\t{mr:.2e}\t{bad}/{rows}\tit={it_min}/{it_avg:.1f}/{it_max}", flush=True)

                if s_count == 100000 and dist == "neema_8bp":
                    for th in (1, 4):
                        c.execute(f"SET threads = {th}")
                        dt = run_wide_joint_h0_db(c, cd, joint_fix, False, out_table="out_wjf")
                        rows, mr, bad, qe = check_residuals(c, cd, answers, dist, s_count, "wide_cols", "out_wjf")
                        print(f"{cname}\t{dist}\twide_joint_h0_db(fix={joint_fix})\t{s_count}\t{th}T\t{dt:.3f}\t{qe:.2e}\t{mr:.2e}\t{bad}/{rows}\tfixed", flush=True)

                # 3. Committed Pure Approach 2 skinny relational solver (4T)
                c.execute("SET threads = 4")
                dt = run_rel_skinny(c, cap=30, out_table="out_rel")
                it_min, it_avg, it_max = c.execute("SELECT min(it), avg(it), max(it) FROM out_rel WHERE k = 1").fetchone()
                rows, mr, bad, qe = check_residuals(c, cd, answers, dist, s_count, "skinny", "out_rel")
                print(f"{cname}\t{dist}\trel_skinny(A2)\t{s_count}\t4T\t{dt:.3f}\t{qe:.2e}\t{mr:.2e}\t{bad}/{rows}\tit={it_min}/{it_avg:.1f}/{it_max}", flush=True)
                c.close()


if __name__ == "__main__":
    main()
