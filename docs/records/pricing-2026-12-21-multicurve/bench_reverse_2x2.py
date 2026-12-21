"""2x2 exact reverse benchmark on DuckDB v2.0.1 (mains power, projection_pullup disabled, zero data literals):

  Reverse Test #1 (Neema's scalar-column alternating sweep on OUR two coupled cases):
    - Multicase tenor basis (N=30, c0_then_c1): 4 sweeps (and 5 under stress)
    - Multicurve xccy USD CSA (N=17, c1_then_c0): 6 sweeps (and 7, 8 under stress)
    - Uses ALL of Neema's lean6n/unrolled_g techniques: pure scalar columns x1..xN (no array indexing),
      1-row DB table for coefficients (no data literals), live-term separation (frozen const_part computed
      once per knot, 1D Newton over ONLY the live terms depending on x[k]), 3 steps on sweep 1 + 1 step/sweep
      in WITH RECURSIVE for sweeps 2..W.
    - Timed directly beside our wide_joint_h0_db on the exact same tables and scenarios.

  Reverse Test #2 (OUR wide_joint_h0_db on Neema's exact uncoupled EUR_D + EUR_3M, 23 knots, 100,000 quote sets):
    - Uses Neema's exact curve_speed/common.py setup & variants.lean6n() structural tables (kd, k3, qw).
    - Pivots kd (12 rows) and k3 (11 rows) into 1-row DB tables inside DuckDB (zero data literals).
    - Computes the 23x23 Jacobian J0 at sid = 0 inside DuckDB (central difference h = 1e-6) and inverts it
      via relational Gauss-Jordan into 1-row h0_wide (timed separately).
    - Runs wide_joint_h0_db (frozen H0 + Anderson, dynamic and fixed rounds) on 100,000 quote sets (1T & 4T).
    - Checks ALL 2,300,000 knots against lean6n's exact knots_out reference.

Usage (from repo root, offline with cached DuckDB 2.0.1):
  uv run --no-project --offline --with duckdb==2.0.1 python3 docs/records/pricing-2026-12-21-multicurve/bench_reverse_2x2.py
"""
import math
import os
import sys
import time
from pathlib import Path
import duckdb

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import bench_duckdb_100k as B

CURVE_SPEED = HERE.parent / "pricing-2026-12-20" / "spikes" / "scripts" / "curve_speed"
sys.path.insert(0, str(CURVE_SPEED))


def power_status() -> str:
    try:
        ac = Path("/sys/class/power_supply/AC1/online").read_text().strip()
        st = Path("/sys/class/power_supply/BAT1/status").read_text().strip()
        cap = Path("/sys/class/power_supply/BAT1/capacity").read_text().strip()
        return f"AC1={ac} BAT1={st} {cap}%"
    except OSError:
        return "power=unknown"


# =====================================================================
# Reverse Test #1: Neema-style scalar-column alternating sweep on coupled cases
# =====================================================================

def _scalar_sweep_body(cd, order: list[int], m_steps: int, src_sql: str, keep_extra: str = "") -> str:
    """One full sweep over `order` using pure scalar columns x1..xN, 1-row case_wide, and live-term separation."""
    n = cd["n"]
    x_pass = ", ".join(f"x{k}" for k in range(1, n + 1))
    # Build sequentially from inner subquery outward, updating one knot column x_{k_var} per stage.
    # For each knot: compute `const_part` (all terms independent of x_{k_var}) ONCE, then run `m_steps`
    # scalar 1D Newton steps touching ONLY the live terms depending on x_{k_var}.
    # All coefficients come from `case_wide` (alias cm) joined once at the innermost FROM.
    # Carry quotes q0..q_{n-1} as scalar columns.
    q_pass = ", ".join(f"q{i}" for i in range(n))
    cm_pass = ", ".join(
        [f"k0_{i}" for i in range(n)] + [f"k1_{i}" for i in range(n)]
        + [f"c0_{t[0]}" for t in cd["terms"]]
        + [f"c1_{t[0]}" for t in cd["terms"]]
        + [f"w_{t[0]}_{wi}" for t in cd["terms"] for wi in range(len(t[4]))]
    )
    sql = src_sql
    for pos, eq in enumerate(order):
        k_var = eq + 1
        eq_terms = cd["by_eq"][eq]
        const_parts = [f"k0_{eq} + k1_{eq} * q{eq}"]
        live_terms = []
        for tid, _, c0, c1, ws in eq_terms:
            w_self = 0.0
            other_ws = []
            for wi, (j, w) in enumerate(ws):
                if j == k_var:
                    w_self += w
                    self_wi = wi
                elif j >= 1:
                    other_ws.append((wi, j, w))
            coef = f"c0_{tid}" if c1 == 0.0 else f"(c0_{tid} + c1_{tid} * q{eq})"
            if w_self == 0.0:
                if not other_ws:
                    const_parts.append(f"{coef}")
                else:
                    lin = " + ".join(f"w_{tid}_{wi} * x{j}" for wi, j, _ in other_ws)
                    const_parts.append(f"{coef} * exp({lin})")
            else:
                # For live term: precompute coef_t and lin_other_t ONCE (even across m_steps Newton steps!)
                lin_o = " + ".join(f"w_{tid}_{wi} * x{j}" for wi, j, _ in other_ws) if other_ws else "0.0::DOUBLE"
                live_terms.append((tid, coef, lin_o, self_wi))

        # Keep cm_pass only if later knots remain in this sweep
        keep_cm = f", {cm_pass}" if pos < len(order) - 1 else ""
        keep_q = f", {q_pass}" if pos < len(order) - 1 else ""
        other_xs = ", ".join(f"x{k}" for k in range(1, n + 1) if k != k_var)
        x_in_order = ", ".join(f"x{k}" for k in range(1, n + 1))

        # Stage A: evaluate const_part (cp) and each live term's (lc_t, lp_t) ONCE
        pre_defs = [" + ".join(const_parts) + " AS cp"]
        live_pass = []
        for tid, coef, lin_o, self_wi in live_terms:
            pre_defs.append(f"{coef} AS lc_{tid}")
            pre_defs.append(f"{lin_o} AS lp_{tid}")
            live_pass.extend([f"lc_{tid}", f"lp_{tid}", f"w_{tid}_{self_wi}"])
        if m_steps > 1:
            # Need w_{tid}_{self_wi} alive across inner Newton steps (already in sql if keep_cm, else pass explicitly)
            w_keep = [f"w_{tid}_{self_wi}" for tid, _, _, self_wi in live_terms] if pos == len(order) - 1 else []
            live_w_extra = (", " + ", ".join(w_keep)) if w_keep else ""
        else:
            w_keep = [f"w_{tid}_{self_wi}" for tid, _, _, self_wi in live_terms] if pos == len(order) - 1 else []
            live_w_extra = (", " + ", ".join(w_keep)) if w_keep else ""

        sql = (
            f"SELECT {keep_extra}{other_xs}, x{k_var}{keep_q}{keep_cm}, "
            + ", ".join(pre_defs) + live_w_extra
            + f" FROM ({sql})"
        )
        # Stage B: m_steps 1D Newton steps over ONLY live_terms
        cur_x = f"x{k_var}"
        live_names = ", ".join(f"lc_{tid}, lp_{tid}" for tid, _, _, _ in live_terms)
        for st in range(m_steps):
            e_defs = [
                f"lc_{tid} * exp(lp_{tid} + w_{tid}_{self_wi} * {cur_x}) AS le_{tid}"
                for tid, _, _, self_wi in live_terms
            ]
            f_expr = "cp + " + " + ".join(f"le_{tid}" for tid, _, _, _ in live_terms)
            df_expr = " + ".join(f"w_{tid}_{self_wi} * le_{tid}" for tid, _, _, self_wi in live_terms)
            keep_inner = (f", cp, {live_names}{live_w_extra}" if st < m_steps - 1 else "")
            sql = (
                f"SELECT {keep_extra}{other_xs}, "
                f"{cur_x} - (({f_expr}) / ({df_expr})) AS x{k_var}"
                f"{keep_q}{keep_cm}{keep_inner} "
                f"FROM (SELECT {keep_extra}{other_xs}, {cur_x}{keep_q}{keep_cm}, cp, {live_names}{live_w_extra}, "
                + ", ".join(e_defs)
                + f" FROM ({sql}))"
            )
    return sql


def run_swept_scalar_rec(c, cd, order: list[int], sweeps: int, m1: int = 3, m2: int = 1, out_table: str = "out_ss") -> float:
    """Two-stage scalar-column alternating sweep: Stage 1 (1 sweep, m1 steps/knot) + Stage 2 (WITH RECURSIVE, W-1 sweeps, m2 step/knot)."""
    n = cd["n"]
    x_cols = ", ".join(f"x{k}" for k in range(1, n + 1))
    q_cols = ", ".join(f"qw.q{i}" for i in range(n))
    init_x = ", ".join(f"cm.x0_{k} AS x{k}" for k in range(1, n + 1))
    cm_cols = ", ".join(
        [f"cm.k0_{i}" for i in range(n)] + [f"cm.k1_{i}" for i in range(n)]
        + [f"cm.c0_{t[0]}" for t in cd["terms"]]
        + [f"cm.c1_{t[0]}" for t in cd["terms"]]
        + [f"cm.w_{t[0]}_{wi}" for t in cd["terms"] for wi in range(len(t[4]))]
    )

    t0 = time.perf_counter()
    # Stage 1: sweep 1 (m1 Newton steps per knot, no recursion)
    src1 = f"SELECT qw.s, {init_x}, {q_cols}, {cm_cols} FROM q_wide qw CROSS JOIN case_wide cm"
    body1 = _scalar_sweep_body(cd, order, m1, src1, keep_extra="s, ")
    c.execute(f"CREATE OR REPLACE TEMP TABLE ss_s1 AS SELECT s, {x_cols} FROM ({body1})")

    if sweeps > 1:
        w_xs = ", ".join(f"w.x{k}" for k in range(1, n + 1))
        src2 = (
            f"SELECT w.s, w.r, {w_xs}, {q_cols}, {cm_cols} "
            f"FROM w JOIN q_wide qw ON w.s = qw.s CROSS JOIN case_wide cm WHERE w.r < {sweeps - 1}"
        )
        body2 = _scalar_sweep_body(cd, order, m2, src2, keep_extra="s, r, ")
        c.execute(f"""
            CREATE OR REPLACE TABLE {out_table} AS
            WITH RECURSIVE w AS (
              SELECT s, 0 AS r, {x_cols} FROM ss_s1
              UNION ALL
              SELECT s, r + 1 AS r, {x_cols} FROM ({body2})
            )
            SELECT s, {x_cols} FROM w WHERE r = {sweeps - 1}
        """)
    else:
        c.execute(f"CREATE OR REPLACE TABLE {out_table} AS SELECT s, {x_cols} FROM ss_s1")
    dt = time.perf_counter() - t0
    c.execute("DROP TABLE IF EXISTS ss_s1")
    return dt


# =====================================================================
# Reverse Test #2: Our wide_joint_h0_db on Neema's exact EUR_D + EUR_3M (23 knots, 100k)
# =====================================================================

def run_neema_lean6n(threads: int, repeat: int = 3):
    """Runs Neema's exact variants.lean6n() at 100,000 quote sets and returns (best_total, best_rec, c)."""
    import common as NC
    import variants as NV

    c = NC.connect(100000, threads)
    stmts = NV.lean6n()
    best_total = 1e9
    best_rec = 1e9
    for rep in range(repeat):
        t0 = time.perf_counter()
        rec_t = 0.0
        for tname, sql in stmts:
            ts = time.perf_counter()
            c.execute(f"CREATE OR REPLACE TEMP TABLE {tname} AS {sql}")
            el = time.perf_counter() - ts
            if tname in ("__let15", "__let18"):
                rec_t += el
        wall = time.perf_counter() - t0
        if wall < best_total:
            best_total = wall
            best_rec = rec_t
    return best_total, best_rec, c


def build_neema_wide_tables(c):
    """Pivots Neema's kd (12 rows) and k3 (11 rows) into 1-row DB tables inside DuckDB (zero data literals)."""
    # Quote wide table: qd_1..qd_12, q3_1..q3_11
    qd_cols = ", ".join(f"max(CASE WHEN qcurve = 'EUR_D' AND qk = {k} THEN q END) AS qd_{k}" for k in range(1, 13))
    q3_cols = ", ".join(f"max(CASE WHEN qcurve = 'EUR_3M' AND qk = {k} THEN q END) AS q3_{k}" for k in range(1, 12))
    c.execute(f"CREATE OR REPLACE TEMP TABLE nw_q AS SELECT sid, {qd_cols}, {q3_cols} FROM quotes GROUP BY sid")

    # Pivot kd (12 rows) -> 1-row nw_kd
    kd_meta_cols = ["np", "pst"] + [f"{col}_{j}" for j in range(1, 8) for col in ("rl", "fa", "a2", "a", "b")]
    kd_piv = ", ".join(
        f"max(CASE WHEN k = {k} THEN {col} END) AS d{k}_{col}"
        for k in range(1, 13) for col in kd_meta_cols
    )
    c.execute(f"CREATE OR REPLACE TEMP TABLE nw_kd AS SELECT {kd_piv} FROM kd")

    # Pivot k3 (11 rows) -> 1-row nw_k3
    k3_meta_cols = (
        ["role_1", "has_a", "has_f", "tau", "pst"]
        + [f"{col}_{j}" for j in range(1, 21) for col in ("fa", "sg", "da", "db", "ayf", "asg", "ada", "adb", "sa2", "sa", "b")]
        + [f"{col}_{m}" for m in range(1, 5) for col in ("ffk", "fyf", "fsg", "fda", "fdb")]
    )
    k3_piv = ", ".join(
        f"max(CASE WHEN k = {k} THEN {col} END) AS t{k}_{col}"
        for k in range(1, 12) for col in k3_meta_cols
    )
    c.execute(f"CREATE OR REPLACE TEMP TABLE nw_k3 AS SELECT {k3_piv} FROM k3")

    # Read ONLY the structural metadata booleans/NULLness (NOT values!) to avoid emitting dead NULL SQL terms
    kd_np = {r[0]: r[1] for r in c.execute("SELECT k, np FROM kd ORDER BY k").fetchall()}
    kd_active = {}
    for k in range(1, 13):
        cols = [f"rl_{j}" for j in range(1, 8)]
        row = c.execute(f"SELECT {', '.join(cols)} FROM kd WHERE k = {k}").fetchone()
        kd_active[k] = [(j, row[j - 1]) for j in range(1, 8) if row[j - 1] is not None]
    k3_meta = {}
    for k in range(1, 12):
        role1, has_a, has_f, tau = c.execute(f"SELECT role_1, has_a, has_f, tau FROM k3 WHERE k = {k}").fetchone()
        fa_row = c.execute("SELECT " + ", ".join(f"fa_{j}" for j in range(1, 21)) + f" FROM k3 WHERE k = {k}").fetchone()
        ayf_row = c.execute("SELECT " + ", ".join(f"ayf_{j}" for j in range(1, 21)) + f" FROM k3 WHERE k = {k}").fetchone()
        fyf_row = c.execute("SELECT " + ", ".join(f"fyf_{m}" for m in range(1, 5)) + f" FROM k3 WHERE k = {k}").fetchone()
        ffk_row = c.execute("SELECT " + ", ".join(f"ffk_{m}" for m in range(1, 5)) + f" FROM k3 WHERE k = {k}").fetchone()
        k3_meta[k] = {
            "is_rat": role1 == "RAT",
            "has_a": bool(has_a),
            "has_f": bool(has_f),
            "has_tau": tau is not None,
            "s3_slots": [j for j in range(1, 21) if fa_row[j - 1] is not None],
            "sa_slots": [j for j in range(1, 21) if ayf_row[j - 1] is not None],
            "sf_slots": [(m, int(ffk_row[m - 1])) for m in range(1, 5) if fyf_row[m - 1] is not None],
        }
    return {"kd_np": kd_np, "kd_active": kd_active, "k3_meta": k3_meta}


def _neema_23_residuals_sql(meta, x_pfx: str = "x", q_alias: str = "qw", d_alias: str = "kd", t_alias: str = "k3") -> tuple[list[str], list[str]]:
    """Returns (stage1_eur_d_dfs_and_pre, stage2_f1_to_f23) matching Neema's unrolled_g.py equations verbatim, zero data literals."""
    # EUR_D knots: x1..x12 (z_1..z_12); EUR_3M knots: x13..x23 (y_1..y_11)
    # Build EUR_D discount factor list zs0 = list_value(0.0, x1..x12) once in stage 1 (same as lean6n!)
    zs = "zs0"
    def df_expr(k: int, pfx: str, j: int) -> str:
        return (
            f"exp(0.0::DOUBLE - ({t_alias}.t{k}_{pfx}da_{j} * {zs}[{t_alias}.t{k}_{pfx}sg_{j}] "
            f"+ {t_alias}.t{k}_{pfx}db_{j} * {zs}[{t_alias}.t{k}_{pfx}sg_{j} + 1]))"
        )

    f_defs = []
    # EUR_D: k = 1..12 -> f0..f11
    for k in range(1, 13):
        q = f"{q_alias}.qd_{k}"
        qp = f"{q_alias}.qd_{k - 1 if k > 1 else 1}"
        zp = f"{x_pfx}{k - 1}" if k >= 2 else "0.0::DOUBLE"
        zpp = f"{x_pfx}{k - 2}" if k >= 3 else "0.0::DOUBLE"
        rat = f"({q} / {qp})"
        parts = []
        if k >= 2:
            k1_e = f"(1.0::DOUBLE - {rat})" if meta["kd_np"][k] > 0 else "1.0::DOUBLE"
            parts.append(f"{k1_e} * exp(0.0::DOUBLE - {d_alias}.d1_pst * {x_pfx}1)")
        for j, rl in meta["kd_active"][k]:
            c_j = f"(0.0::DOUBLE - {q} * {d_alias}.d{k}_fa_{j})" if rl == 1 else (rat if rl == 2 else f"{d_alias}.d{k}_fa_{j}")
            p_j = f"{d_alias}.d{k}_a2_{j} * {zpp} + {d_alias}.d{k}_a_{j} * {zp} + {d_alias}.d{k}_b_{j} * {x_pfx}{k}"
            parts.append(f"{c_j} * exp(0.0::DOUBLE - ({p_j}))")
        f_defs.append(" + ".join(parts) + f" AS f{k - 1}")

    # EUR_3M: k = 1..11 -> f12..f22 (knots x13..x23)
    # Precompute annuities an_k and fra1_5 once? For compactness we can emit stage1 expressions `an_k`, `fra1_k`, `c_k_j`
    pre_defs = [f"list_value(0.0::DOUBLE, {', '.join(f'{x_pfx}{k}' for k in range(1, 13))}) AS zs0"]
    for k in range(1, 12):
        km = meta["k3_meta"][k]
        if km["has_a"]:
            an_e = " + ".join(f"{t_alias}.t{k}_ayf_{i} * {df_expr(k, 'a', i)}" for i in km["sa_slots"])
            pre_defs.append(f"({an_e}) AS an_{k}")
        if km["has_f"]:
            fr_e = " + ".join(f"{t_alias}.t{k}_fyf_{m} * {q_alias}.q3_{fk} * {df_expr(k, 'f', m)}" for m, fk in km["sf_slots"])
            pre_defs.append(f"({fr_e}) AS fr_{k}")
        if not km["is_rat"]:
            for j in km["s3_slots"]:
                pre_defs.append(f"{t_alias}.t{k}_fa_{j} * {df_expr(k, '', j)} AS c_{k}_{j}")

    for k in range(1, 12):
        km = meta["k3_meta"][k]
        q = f"{q_alias}.q3_{k}"
        qp = f"{q_alias}.q3_{k - 1 if k > 1 else 1}"
        yk = f"{x_pfx}{12 + k}"
        yp = f"{x_pfx}{12 + k - 1}" if k >= 2 else "0.0::DOUBLE"
        ypp = f"{x_pfx}{12 + k - 2}" if k >= 3 else "0.0::DOUBLE"
        if km["is_rat"]:
            p_1 = f"{t_alias}.t{k}_sa2_1 * {ypp} + {t_alias}.t{k}_sa_1 * {yp} + {t_alias}.t{k}_b_1 * {yk}"
            f_defs.append(
                f"(0.0::DOUBLE - (1.0::DOUBLE + {q} * {t_alias}.t{k}_tau)) "
                f"+ {t_alias}.t{k}_fa_1 * exp(0.0::DOUBLE - ({p_1})) AS f{11 + k}"
            )
        else:
            # First swap (k=5) uses fra1_5 (anp is NULL); subsequent swaps use qp * an_{k-1}
            has_prev_a = (k > 1 and meta["k3_meta"][k - 1]["has_a"])
            base_leg = f"({qp} * an_{k - 1})" if has_prev_a else f"fr_{k}"
            sc = " + ".join(f"c_{k}_{j}" for j in km["s3_slots"])
            terms_e = " + ".join(
                f"c_{k}_{j} * exp(0.0::DOUBLE - ({t_alias}.t{k}_sa2_{j} * {ypp} + {t_alias}.t{k}_sa_{j} * {yp} + {t_alias}.t{k}_b_{j} * {yk}))"
                for j in km["s3_slots"]
            )
            f_defs.append(f"({base_leg} - {q} * an_{k}) - ({sc}) + ({terms_e}) AS f{11 + k}")
    return pre_defs, f_defs


def compute_neema_h0_db(c, meta) -> float:
    """Computes seed_x (initial guess = quote at each knot), 23x23 J0 via central finite diff h=1e-6 at sid=0,
    and inverts J0 inside DuckDB via relational Gauss-Jordan into 1-row nw_h0_wide."""
    n = 23
    h = 1e-6
    t0 = time.perf_counter()

    # Build 1-row initial guess table nw_x0 from sid=0 quotes (same initial guess as lean6n: q_k!)
    x0_cols = ", ".join(
        [f"qd_{k} AS x{k}" for k in range(1, 13)] + [f"q3_{k} AS x{12 + k}" for k in range(1, 12)]
    )
    c.execute(f"CREATE OR REPLACE TEMP TABLE nw_x0 AS SELECT {x0_cols} FROM nw_q WHERE sid = 0")

    # Build 2*n perturbed rows (j=0..n-1, sgn=-1/+1) at sid=0 and evaluate exact F(x) in DuckDB
    pert_parts = []
    for j in range(n):
        for sgn, lbl in ((1.0, 1), (-1.0, -1)):
            xs = ", ".join(
                f"x0.x{k} + ({sgn * h!r}::DOUBLE) AS x{k}" if k == j + 1 else f"x0.x{k} AS x{k}"
                for k in range(1, n + 1)
            )
            pert_parts.append(f"SELECT {j} AS j, {lbl} AS sgn, {xs} FROM nw_x0 x0")
    pert_sql = " UNION ALL ".join(pert_parts)
    # In pre_defs and f_defs, quotes come from qw (nw_q WHERE sid=0), kd from nw_kd, k3 from nw_k3
    # Re-use _neema_23_residuals_sql with aliases matching our subquery
    pre_defs, f_defs = _neema_23_residuals_sql(meta, x_pfx="x", q_alias="qw", d_alias="kd", t_alias="k3")
    # Pass through kd and k3 columns referenced in f_defs via a clean CTE using exact pre+f projection
    # Actually simplest in DuckDB: evaluate f_defs in the same scope as pre_defs (inner SELECT holds zs0, an_*, fr_*, c_*, plus q*, kd.*, k3.*, x*)!
    pre_sql = f"""
        SELECT p.j, p.sgn, {", ".join(f"p.x{k}" for k in range(1, n + 1))},
               qw.*, kd.*, k3.*, {", ".join(pre_defs)}
        FROM ({pert_sql}) p
        CROSS JOIN (SELECT * FROM nw_q WHERE sid = 0) qw
        CROSS JOIN nw_kd kd
        CROSS JOIN nw_k3 k3
    """
    # Rewrite column refs in f_defs to bare names (since qw.*, kd.*, k3.* are in the inner SELECT)
    f_defs_bare = [fd.replace("qw.", "").replace("kd.", "").replace("k3.", "") for fd in f_defs]
    f_cols = ", ".join(f_defs_bare)
    # Wait: pre_sql has both p.x* and kd/k3/qw; safe and zero ambiguity since prefixes differ!
    j_unpiv = " UNION ALL ".join(
        f"SELECT {i} AS i, j, (max(CASE WHEN sgn = 1 THEN f{i} END) - max(CASE WHEN sgn = -1 THEN f{i} END)) / ({2.0 * h!r}::DOUBLE) AS v FROM _nw_fd GROUP BY j"
        for i in range(n)
    )
    c.execute(f"CREATE OR REPLACE TEMP TABLE _nw_fd AS SELECT j, sgn, {f_cols} FROM ({pre_sql})")
    c.execute(f"CREATE OR REPLACE TEMP TABLE _nw_jmat AS {j_unpiv}")

    # Relational Gauss-Jordan inversion (exact same SQL pattern as PricingSpikeMultiCurveTest.invertFullGJ)
    c.execute(f"""
        CREATE OR REPLACE TEMP TABLE _nw_h0 AS
        WITH RECURSIVE
        gvec AS (SELECT range::INT AS i FROM range(0, {n})),
        grid AS (SELECT a.i, b.i AS j FROM gvec a CROSS JOIN gvec b),
        aug AS (
          SELECT 0 AS k, g.i, g.j, coalesce(jm.v, 0.0::DOUBLE) AS v FROM grid g LEFT JOIN _nw_jmat jm ON g.i = jm.i AND g.j = jm.j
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
    piv = ", ".join(f"max(CASE WHEN i = {i} AND j = {j} THEN h END) AS h_{i}_{j}" for i in range(n) for j in range(n))
    c.execute(f"CREATE OR REPLACE TEMP TABLE nw_h0_wide AS SELECT {piv} FROM _nw_h0")
    c.execute("DROP TABLE IF EXISTS _nw_fd; DROP TABLE IF EXISTS _nw_jmat; DROP TABLE IF EXISTS _nw_h0")
    return time.perf_counter() - t0


def run_neema_wide_joint(c, meta, rounds: int, dynamic: bool, tol: float = 1e-11, out_table: str = "nw_out") -> float:
    """Runs our wide_joint_h0_db (frozen H0 + Anderson, zero data literals) on Neema's exact 23-knot EUR_D + EUR_3M."""
    n = 23
    pre_defs, f_defs = _neema_23_residuals_sql(meta, x_pfx="x", q_alias="qw", d_alias="kd", t_alias="k3")
    f_defs_bare = [fd.replace("qw.", "").replace("kd.", "").replace("k3.", "") for fd in f_defs]
    pre_names = [pd.split(" AS ")[-1].strip() for pd in pre_defs]

    # Seed from each scenario's own quotes (identical to lean6n's seed: u = q!)
    init_x = ", ".join(
        [f"qw.qd_{k} AS x{k}, qw.qd_{k} AS vp{k}, 0.0::DOUBLE AS pp{k}" for k in range(1, 13)]
        + [f"qw.q3_{k} AS x{12 + k}, qw.q3_{k} AS vp{12 + k}, 0.0::DOUBLE AS pp{12 + k}" for k in range(1, 12)]
    )
    state_pass = ", ".join(f"w.x{k}, w.vp{k}, w.pp{k}" for k in range(1, n + 1))
    state_plain = ", ".join(f"x{k}, vp{k}, pp{k}" for k in range(1, n + 1))
    hm_pass = ", ".join(f"hm.h_{i}_{j}" for i in range(n) for j in range(n))
    h_plain = ", ".join(f"h_{i}_{j}" for i in range(n) for j in range(n))
    p_defs = ["-(" + " + ".join(f"h_{i}_{j} * f{j}" for j in range(n)) + f") AS p{i + 1}" for i in range(n)]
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
        done_expr = f"CASE WHEN done <> 0 THEN done WHEN mp >= 0.0::DOUBLE AND mp <= {tol!r}::DOUBLE THEN 1 WHEN NOT (mp >= 0.0::DOUBLE) THEN -1 ELSE 0 END"
        it_expr = "CASE WHEN done <> 0 THEN it ELSE it + 1 END"
    else:
        upd_cols = ", ".join(
            f"(1.0::DOUBLE - beta) * (x{k} + p{k}) + beta * (vp{k} + pp{k}) AS x{k}, x{k} AS vp{k}, p{k} AS pp{k}"
            for k in range(1, n + 1)
        )
        where_filter = f"w.it < {rounds}"
        final_filter = f"it = {rounds}"
        done_expr = f"CASE WHEN mp >= 0.0::DOUBLE AND mp <= {tol!r}::DOUBLE THEN 1 ELSE 0 END"
        it_expr = "it + 1"

    x_cols = ", ".join(f"x{k}" for k in range(1, n + 1))
    # Only pass the needed kd/k3 columns to s1b (avoid carrying unused columns)
    q_need = ", ".join([f"qw.qd_{k}" for k in range(1, 13)] + [f"qw.q3_{k}" for k in range(1, 12)])
    sql = f"""
        CREATE OR REPLACE TEMP TABLE {out_table} AS
        WITH RECURSIVE w AS (
          SELECT qw.sid, 0 AS it, 0 AS done, {init_x} FROM nw_q qw
          UNION ALL
          SELECT sid, {it_expr} AS it, {done_expr} AS done, {upd_cols}
          FROM (
            SELECT sid, it, done, {state_plain}, {p_pass}, {mp_expr} AS mp,
              CASE WHEN it > 0 AND ({den_expr}) > 1e-30::DOUBLE
                   THEN greatest(-5.0::DOUBLE, least(5.0::DOUBLE, ({num_expr}) / ({den_expr})))
                   ELSE 0.0::DOUBLE END AS beta
            FROM (
              SELECT sid, it, done, {state_plain}, {", ".join(p_defs)}
              FROM (
                SELECT sid, it, done, {state_plain}, {h_plain}, {", ".join(f_defs_bare)}
                FROM (
                  SELECT w.sid, w.it, w.done, {state_pass}, {q_need}, kd.*, k3.*, {hm_pass},
                         {", ".join(pre_defs)}
                  FROM w JOIN nw_q qw ON w.sid = qw.sid
                  CROSS JOIN nw_kd kd CROSS JOIN nw_k3 k3 CROSS JOIN nw_h0_wide hm
                  WHERE {where_filter}
                ) s1a
              ) s1b
            ) s2
          ) s3
        )
        SELECT sid, it, done, {x_cols} FROM w WHERE {final_filter}
    """
    t0 = time.perf_counter()
    c.execute(sql)
    return time.perf_counter() - t0


def check_neema_vs_lean6n(c, out_table: str) -> tuple[int, float, int]:
    """Checks all 2,300,000 knots against lean6n's knots_out reference."""
    unpiv = " UNION ALL ".join(
        [f"SELECT sid, 'EUR_D' AS curve, {k}::INT AS k, x{k} AS z FROM {out_table}" for k in range(1, 13)]
        + [f"SELECT sid, 'EUR_3M' AS curve, {k}::INT AS k, x{12 + k} AS z FROM {out_table}" for k in range(1, 12)]
    )
    cnt, max_d, bad = c.execute(f"""
        SELECT count(*), max(abs(a.z - b.z)), count(*) FILTER (WHERE a.z IS NULL OR isnan(a.z) OR abs(a.z - b.z) > 1e-11)
        FROM ({unpiv}) a FULL JOIN knots_out b USING (sid, curve, k)
    """).fetchone()
    return cnt, (float("nan") if max_d is None else max_d), bad


def main():
    print(f"=== START {time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())} | {power_status()} ===")
    answers = B.load_answers()

    # Bracket start: lean6n 1T and 4T (best of 3)
    l1_tot, l1_rec, c1 = run_neema_lean6n(1, repeat=3)
    c1.close()
    l4_tot, l4_rec, c4 = run_neema_lean6n(4, repeat=3)
    print(f"BRACKET_START\tlean6n\t100000\t1T\ttotal={l1_tot:.3f}s\trec={l1_rec:.3f}s")
    print(f"BRACKET_START\tlean6n\t100000\t4T\ttotal={l4_tot:.3f}s\trec={l4_rec:.3f}s", flush=True)

    # ==========================================================
    # Reverse Test #2: Our wide_joint_h0_db on Neema's EUR_D + EUR_3M (100k)
    # ==========================================================
    print("\n--- REVERSE TEST #2: wide_joint_h0_db on Neema's exact EUR_D + EUR_3M (23 uncoupled knots, 100k) ---")
    meta = build_neema_wide_tables(c4)
    h0_s = compute_neema_h0_db(c4, meta)
    print(f"STAGE_H0\tneema_eur\t{h0_s*1000:.1f}ms", flush=True)

    for th in (1, 4):
        c4.execute(f"SET threads = {th}")
        best_dyn = 1e9
        for _ in range(3):
            dt = run_neema_wide_joint(c4, meta, rounds=10, dynamic=True, tol=1e-11, out_table="nw_out")
            best_dyn = min(best_dyn, dt)
        it_min, it_avg, it_max = c4.execute("SELECT min(it), avg(it), max(it) FROM nw_out").fetchone()
        cnt, max_d, bad = check_neema_vs_lean6n(c4, "nw_out")
        print(f"RT2\tneema_eur\twide_joint_h0_db(dyn)\t100000\t{th}T\t{best_dyn:.3f}s\tvs_lean6n={max_d:.2e}\tbad={bad}/{cnt}\tit={it_min}/{it_avg:.1f}/{it_max}", flush=True)

        best_fix = 1e9
        for _ in range(3):
            dt = run_neema_wide_joint(c4, meta, rounds=4, dynamic=False, tol=1e-11, out_table="nw_outf")
            best_fix = min(best_fix, dt)
        cnt, max_d, bad = check_neema_vs_lean6n(c4, "nw_outf")
        print(f"RT2\tneema_eur\twide_joint_h0_db(fix=4)\t100000\t{th}T\t{best_fix:.3f}s\tvs_lean6n={max_d:.2e}\tbad={bad}/{cnt}\tfixed=4", flush=True)

        best_fix5 = 1e9
        for _ in range(3):
            dt = run_neema_wide_joint(c4, meta, rounds=5, dynamic=False, tol=1e-11, out_table="nw_outf5")
            best_fix5 = min(best_fix5, dt)
        cnt, max_d, bad = check_neema_vs_lean6n(c4, "nw_outf5")
        print(f"RT2\tneema_eur\twide_joint_h0_db(fix=5)\t100000\t{th}T\t{best_fix5:.3f}s\tvs_lean6n={max_d:.2e}\tbad={bad}/{cnt}\tfixed=5", flush=True)
    c4.close()

    # ==========================================================
    # Reverse Test #1: Neema-style scalar-column alternating sweep on OUR coupled cases
    # ==========================================================
    print("\n--- REVERSE TEST #1: scalar-column alternating sweep vs wide_joint_h0_db on OUR coupled cases ---")
    print("RT1\tCASE\tDIST\tSOLVER\tS\tTHREADS\tTIME_S\tQL_ERR\tMAX_RES\tBAD\tEXTRA")
    configs = [
        ("multicurve_tenor_basis", "c0_then_c1", [4, 5], 10),
        ("multicurve_xccy_usd_csa", "c1_then_c0", [5, 6, 7], 14),
    ]
    for cname, ord_name, sw_list, jcap in configs:
        cd = B.load_case(cname)
        nk0 = cd["nk0"]
        n = cd["n"]
        order = (list(range(nk0)) + list(range(nk0, n))) if ord_name == "c0_then_c1" else (list(range(nk0, n)) + list(range(nk0)))
        for dist in ("neema_8bp", "stress_250bp"):
            for s_count in (1, 1000, 100000):
                c = B.connect(4)
                B.setup_tables(c, cd, dist, s_count)
                h0_s = B.compute_h0_db(c, n)
                if s_count == 1:
                    print(f"STAGE_H0\t{cname}\t{dist}\t{h0_s*1000:.1f}ms", flush=True)
                ths = (1, 4) if s_count == 100000 else (4,)
                for sw in sw_list:
                    if dist == "neema_8bp" and sw > sw_list[0] + (1 if cname == "multicurve_xccy_usd_csa" else 0):
                        continue
                    for th in ths:
                        c.execute(f"SET threads = {th}")
                        best_t = 1e9
                        reps = 2 if s_count == 100000 else 1
                        for _ in range(reps):
                            dt = run_swept_scalar_rec(c, cd, order, sw, m1=3, m2=1, out_table="out_ss")
                            best_t = min(best_t, dt)
                        rows, mr, bad, qe = B.check_residuals(c, cd, answers, dist, s_count, "wide_cols", "out_ss")
                        print(f"RT1\t{cname}\t{dist}\tswept_scalar({ord_name},W={sw})\t{s_count}\t{th}T\t{best_t:.3f}\t{qe:.2e}\t{mr:.2e}\t{bad}/{rows}\trounds={sw}", flush=True)
                for th in ths:
                    c.execute(f"SET threads = {th}")
                    cap = 30 if dist == "stress_250bp" else jcap
                    best_t = 1e9
                    reps = 2 if s_count == 100000 else 1
                    for _ in range(reps):
                        dt = B.run_wide_joint_h0_db(c, cd, cap, True, out_table="out_wj")
                        best_t = min(best_t, dt)
                    it_min, it_avg, it_max = c.execute("SELECT min(it), avg(it), max(it) FROM out_wj").fetchone()
                    rows, mr, bad, qe = B.check_residuals(c, cd, answers, dist, s_count, "wide_cols", "out_wj")
                    print(f"RT1\t{cname}\t{dist}\twide_joint_h0_db(dyn)\t{s_count}\t{th}T\t{best_t:.3f}\t{qe:.2e}\t{mr:.2e}\t{bad}/{rows}\tit={it_min}/{it_avg:.1f}/{it_max}", flush=True)
                c.close()

    # Bracket end: lean6n 1T and 4T
    e1_tot, e1_rec, c1e = run_neema_lean6n(1, repeat=1)
    c1e.close()
    e4_tot, e4_rec, c4e = run_neema_lean6n(4, repeat=1)
    c4e.close()
    print(f"\nBRACKET_END\tlean6n\t100000\t1T\ttotal={e1_tot:.3f}s\trec={e1_rec:.3f}s")
    print(f"BRACKET_END\tlean6n\t100000\t4T\ttotal={e4_tot:.3f}s\trec={e4_rec:.3f}s")
    print(f"=== END {time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())} | {power_status()} ===")


if __name__ == "__main__":
    main()
