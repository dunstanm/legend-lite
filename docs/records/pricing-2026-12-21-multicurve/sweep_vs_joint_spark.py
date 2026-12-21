"""Benchmarks swept knot-by-knot 1D bootstrap vs joint Newton on Spark 4.3 (Docker).

Compares three recursive Spark SQL solvers on both QuantLib coupled-curve cases (all 6 scenarios):
  1. joint_recursive   -- fit_sql.py full N x N Newton (4-5 recursion levels)
  2. s1_1knot_cap100   -- 1 knot * 1D Newton step per WITH RECURSIVE level, MAX RECURSION LEVEL 100
  3. s1_1knot_cap1000  -- same, MAX RECURSION LEVEL 1000 (or exact error if Spark refuses/OOMs)
  4. s2_1sweep_rec     -- 1 full sweep of all N knots (3 inner 1D steps/knot) per WITH RECURSIVE level
  5. s2_static1        -- single pass (1 sweep, no recursion)
  6. s2_static2        -- 2 sweeps (no recursion)

Usage:
  docker run --rm \
    -v "$PWD/tools/quantlib-oracle":/oracle:ro \
    -v "$PWD/docs/records/pricing-2026-12-21-multicurve":/rec:ro \
    apache/spark:latest /opt/spark/bin/spark-submit /rec/sweep_vs_joint_spark.py
"""
import glob
import gzip
import json
import os
import sys
import time

sys.path.insert(0, "/oracle")
import fit_sql
from pyspark.sql import SparkSession

HERE = "/oracle"
TOL = 1e-12


def data_cte(case, x0, order):
    terms = ",\n  ".join(
        f"({i}, {fit_sql.lit(c0)}, {fit_sql.lit(c1)}, {fit_sql.arr([j for j, _ in w], 'INT')}, {fit_sql.arr([v for _, v in w])})"
        for i, c0, c1, w in case["terms"]
    )
    scen = ",\n  ".join(f"({k}, {fit_sql.arr(s['quotes'])})" for k, s in enumerate(case["scenarios"]))
    return f"""terms(i, c0, c1, j, w) AS (VALUES
  {terms}),
tm AS (SELECT collect_list(named_struct('i', i, 'c0', c0, 'c1', c1, 'j', j, 'w', w)) AS tm FROM terms),
kk AS (SELECT {fit_sql.arr(case['k0'])} AS k0, {fit_sql.arr(case['k1'])} AS k1, {fit_sql.arr(x0)} AS x0, {fit_sql.arr(order, 'INT')} AS ord),
sc(s, q) AS (VALUES
  {scen})"""


def one_knot_update_expr(x_expr, i_expr, n_inner=1):
    """Updates knot i + 1 in x_expr via n_inner 1D Newton steps using tm, kk, sc."""
    cur = x_expr
    for _ in range(n_inner):
        cur = (
            f"transform({cur}, (v, idx) -> if(idx = ({i_expr}) + 1, "
            f"v - (kk.k0[{i_expr}] + kk.k1[{i_expr}] * sc.q[{i_expr}] + "
            f"aggregate(filter(tm.tm, t -> t.i = {i_expr}), 0D, (a, t) -> a + "
            f"(t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * ({cur})[jj]), 0D, (b, z) -> b + z)))) / "
            f"aggregate(filter(tm.tm, t -> t.i = {i_expr}), 0D, (a, t) -> a + "
            f"(t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * ({cur})[jj]), 0D, (b, z) -> b + z)) * "
            f"aggregate(zip_with(t.j, t.w, (jj, ww) -> if(jj = ({i_expr}) + 1, ww, 0D)), 0D, (b, z) -> b + z)), v))"
        )
    return cur


def s1_statement(case, max_rec):
    """1 knot * 1D Newton step per WITH RECURSIVE level (pillar-time order), stopping at max|f_i| <= 1e-13."""
    n = case["unknowns"]
    times = [t for ts in case["knot_times"] for t in ts[1:]]
    order = sorted(range(n), key=lambda i: (times[i], i))
    x0 = [0.0] + [0.03 * t for t in times]
    data = data_cte(case, x0, order)
    # Use a single inner derived table to compute updated x and residual err (max |f_i|) once per level.
    i_expr = f"kk.ord[it % {n}]"
    step_x = (
        f"transform(st.x, (v, idx) -> if(idx = {i_expr} + 1, "
        f"v - (kk.k0[{i_expr}] + kk.k1[{i_expr}] * sc.q[{i_expr}] + "
        f"aggregate(filter(tm.tm, t -> t.i = {i_expr}), 0D, (a, t) -> a + "
        f"(t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * st.x[jj]), 0D, (b, z) -> b + z)))) / "
        f"aggregate(filter(tm.tm, t -> t.i = {i_expr}), 0D, (a, t) -> a + "
        f"(t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * st.x[jj]), 0D, (b, z) -> b + z)) * "
        f"aggregate(zip_with(t.j, t.w, (jj, ww) -> if(jj = {i_expr} + 1, ww, 0D)), 0D, (b, z) -> b + z)), v))"
    )
    # Check max|f_i| every N steps (end of each full sweep) to avoid paying full residual check every knot.
    res_expr = (
        f"if((it + 1) % {n} = 0, "
        f"aggregate(sequence(0, {n - 1}), 0D, (mx, ii) -> greatest(mx, abs("
        f"kk.k0[ii] + kk.k1[ii] * sc.q[ii] + "
        f"aggregate(filter(tm.tm, t -> t.i = ii), 0D, (a, t) -> a + "
        f"(t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * xnew[jj]), 0D, (b, z) -> b + z)))))), "
        f"1D)"
    )
    solver = f"""fit(s, it, x, err) MAX RECURSION LEVEL {max_rec} AS (
  SELECT sc.s AS s, 0 AS it, kk.x0 AS x, CAST(1 AS DOUBLE) AS err FROM sc CROSS JOIN kk
  UNION ALL
  SELECT s, it + 1 AS it, xnew AS x, {res_expr} AS err
  FROM (
    SELECT st.s, st.it, sc.q, kk.k0, kk.k1, tm.tm, {step_x} AS xnew
    FROM fit st JOIN sc ON sc.s = st.s CROSS JOIN tm CROSS JOIN kk
    WHERE st.err > 1e-13 AND st.it < {max_rec}
  ) u
  CROSS JOIN (SELECT k0, k1 FROM kk) _k
)
SELECT s, max(it) AS rounds, max_by(err, it) AS err, max_by(x, it) AS x FROM fit GROUP BY s ORDER BY s"""
    # Avoid redundant _k cross join by passing k0, k1, q, tm through subquery u
    solver = f"""fit(s, it, x, err) MAX RECURSION LEVEL {max_rec} AS (
  SELECT sc.s AS s, 0 AS it, kk.x0 AS x, CAST(1 AS DOUBLE) AS err FROM sc CROSS JOIN kk
  UNION ALL
  SELECT u.s, u.it + 1 AS it, u.xnew AS x,
    if((u.it + 1) % {n} = 0,
      aggregate(sequence(0, {n - 1}), 0D, (mx, ii) -> greatest(mx, abs(
        u.k0[ii] + u.k1[ii] * u.q[ii] +
        aggregate(filter(u.tm, t -> t.i = ii), 0D, (a, t) -> a +
          (t.c0 + t.c1 * u.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * u.xnew[jj]), 0D, (b, z) -> b + z)))))),
      1D) AS err
  FROM (
    SELECT st.s, st.it, sc.q, kk.k0, kk.k1, tm.tm, {step_x} AS xnew
    FROM fit st JOIN sc ON sc.s = st.s CROSS JOIN tm CROSS JOIN kk
    WHERE st.err > 1e-13 AND st.it < {max_rec}
  ) u
)
SELECT s, max(it) AS rounds, max_by(err, it) AS err, max_by(x, it) AS x FROM fit GROUP BY s ORDER BY s"""
    return "WITH RECURSIVE\n" + data + ",\n" + solver, len(solver)


def s2_sweep_step(n, src, where="", n_inner=3):
    """One full sweep of all N knots in pillar-time order using aggregate(sequence(0, N-1), ...)."""
    # Inner 3-step 1D Newton per knot using nested aggregate(sequence(0, n_inner - 1), xv, ...)
    inner = (
        f"aggregate(sequence(0, {n_inner - 1}), xx, (cur, _) -> "
        f"transform(cur, (v, idx) -> if(idx = kk.ord[pos] + 1, "
        f"v - (kk.k0[kk.ord[pos]] + kk.k1[kk.ord[pos]] * sc.q[kk.ord[pos]] + "
        f"aggregate(filter(tm.tm, t -> t.i = kk.ord[pos]), 0D, (a, t) -> a + "
        f"(t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * cur[jj]), 0D, (b, z) -> b + z)))) / "
        f"aggregate(filter(tm.tm, t -> t.i = kk.ord[pos]), 0D, (a, t) -> a + "
        f"(t.c0 + t.c1 * sc.q[t.i]) * exp(aggregate(zip_with(t.j, t.w, (jj, ww) -> ww * cur[jj]), 0D, (b, z) -> b + z)) * "
        f"aggregate(zip_with(t.j, t.w, (jj, ww) -> if(jj = kk.ord[pos] + 1, ww, 0D)), 0D, (b, z) -> b + z)), v)))"
    )
    return f"""SELECT s, it + 1 AS it, xnew AS x,
    aggregate(zip_with(xnew, x, (a, b) -> abs(a - b)), 0D, (mx, d) -> greatest(mx, d)) AS err
  FROM (
    SELECT st.s, st.it, st.x,
      aggregate(sequence(0, {n - 1}), st.x, (xx, pos) -> {inner}) AS xnew
    FROM {src} st JOIN sc ON sc.s = st.s CROSS JOIN tm CROSS JOIN kk{where}
  ) u"""


def s2_statement(case, mode, rounds=None, cap=40, n_inner=3):
    n = case["unknowns"]
    times = [t for ts in case["knot_times"] for t in ts[1:]]
    order = sorted(range(n), key=lambda i: (times[i], i))
    x0 = [0.0] + [0.03 * t for t in times]
    data = data_cte(case, x0, order)
    seed = "SELECT sc.s AS s, 0 AS it, kk.x0 AS x, CAST(1 AS DOUBLE) AS err FROM sc CROSS JOIN kk"
    if mode == "recursive":
        solver = f"""fit(s, it, x, err) MAX RECURSION LEVEL {cap + 5} AS (
  {seed}
  UNION ALL
  {s2_sweep_step(n, 'fit', f' WHERE st.err > 1e-13 AND st.it < {cap}', n_inner)}
)
SELECT s, max(it) AS rounds, max_by(err, it) AS err, max_by(x, it) AS x FROM fit GROUP BY s ORDER BY s"""
        return "WITH RECURSIVE\n" + data + ",\n" + solver, len(solver)
    chain = [f"r0 AS ({seed})"] + [f"r{k} AS (\n  {s2_sweep_step(n, f'r{k - 1}', '', n_inner)})" for k in range(1, rounds + 1)]
    solver = ",\n".join(chain) + f"\nSELECT s, it AS rounds, err, x FROM r{rounds} ORDER BY s"
    return "WITH\n" + data + ",\n" + solver, len(solver)


def run_bench(spark, case, answers, label, sql, solver_chars):
    try:
        best = 1e9
        rows = None
        for _ in range(2):
            t0 = time.time()
            rows = spark.sql(sql).collect()
            best = min(best, time.time() - t0)
        parts = []
        worst_all = 0.0
        for r in rows:
            sc_name = case["scenarios"][r["s"]]["name"]
            ref = answers[(case["case"], sc_name)]
            w = max(abs(a - b) for a, b in zip(r["x"], ref))
            worst_all = max(worst_all, w)
            parts.append(f"{sc_name}:{r['rounds']}lvl/{w:.2e}({w/10*1e4:.2f}bp)")
        status = "PASS" if worst_all <= TOL else "DIFF"
        print(f"BENCH\t{case['case']}\t{label}\t{status}\t{best * 1000:.0f}ms\t{len(sql)}c(solver={solver_chars}c)\t" + " | ".join(parts), flush=True)
    except Exception as e:
        err = str(e).replace("\n", " ").replace("\t", " ")[:400]
        print(f"BENCH\t{case['case']}\t{label}\tREFUSED\t{len(sql)}c(solver={solver_chars}c)\t{err}", flush=True)


def main():
    spark = SparkSession.builder.master("local[4]").config("spark.ui.enabled", "false").getOrCreate()
    spark.sparkContext.setLogLevel("ERROR")
    answers = {}
    for line in gzip.open(os.path.join(HERE, "answers.jsonl.gz"), "rt"):
        a = json.loads(line)
        answers[(a["case"], a["scenario"])] = a["x"]
    print(f"BENCH_SPARK\t{spark.version}", flush=True)

    for path in sorted(glob.glob(os.path.join(HERE, "cases", "*.json"))):
        case = json.load(open(path))
        sql, sc = fit_sql.statement(case, "recursive")
        run_bench(spark, case, answers, "joint_recursive", sql, sc)

        sql, sc = s1_statement(case, 100)
        run_bench(spark, case, answers, "s1_1knot_cap100", sql, sc)

        sql, sc = s1_statement(case, 1000)
        run_bench(spark, case, answers, "s1_1knot_cap1000", sql, sc)

        sql, sc = s2_statement(case, "recursive", cap=40, n_inner=3)
        run_bench(spark, case, answers, "s2_1sweep_rec", sql, sc)

        sql, sc = s2_statement(case, "static", rounds=1, n_inner=3)
        run_bench(spark, case, answers, "s2_static1", sql, sc)

        sql, sc = s2_statement(case, "static", rounds=2, n_inner=3)
        run_bench(spark, case, answers, "s2_static2", sql, sc)


if __name__ == "__main__":
    main()
