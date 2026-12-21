"""Executes legend-lite's generated Databricks-dialect SQL files on open-source Spark 4.3 (Docker).

Usage:
  docker run --rm \
    -v "$PWD/tools/quantlib-oracle":/oracle:ro \
    -v "$PWD/docs/records/pricing-2026-12-21-multicurve":/rec:ro \
    apache/spark:latest /opt/spark/bin/spark-submit /rec/check_lite_spark.py
"""
import gzip
import json
import math
import os
import re
import sys
import time

from pyspark.sql import SparkSession
from pyspark.sql import functions as F
from pyspark.sql.types import DoubleType, IntegerType, StringType, StructField, StructType

ORACLE = "/oracle"
SQL_DIR = "/rec/sql"
TOL = 1e-12


def inv_gj(A):
    n = len(A)
    M = [row[:] + [1.0 if i == j else 0.0 for j in range(n)] for i, row in enumerate(A)]
    for p in range(n):
        piv = M[p][p]
        M[p] = [v / piv for v in M[p]]
        for r in range(n):
            if r != p:
                fac = M[r][p]
                M[r] = [M[r][c] - fac * M[p][c] for c in range(2 * n)]
    return [row[n:] for row in M]


def compute_h0(case, x0):
    n = case["unknowns"]
    q0 = case["scenarios"][0]["quotes"]
    J = [[0.0] * n for _ in range(n)]
    for i, c0, c1, w in case["terms"]:
        ex = sum(ww * x0[jj] for jj, ww in w)
        e = (c0 + c1 * q0[i]) * math.exp(ex)
        for jj, ww in w:
            if jj >= 1:
                J[i][jj - 1] += e * ww
    return inv_gj(J)


def register_case_views(spark, case):
    n = case["unknowns"]
    x0 = [0.0] + [0.03 * t for ts in case["knot_times"] for t in ts[1:]]
    terms_sorted = sorted(case["terms"], key=lambda t: t[0])

    # Approach 1 views: parse JSON strings into Spark 4 native VARIANT (matching Databricks SEMISTRUCTURED -> VARIANT)
    l_scen_rows = [(sid, json.dumps(sc["quotes"])) for sid, sc in enumerate(case["scenarios"])]
    spark.createDataFrame(
        l_scen_rows,
        StructType([StructField("s", IntegerType(), False), StructField("q", StringType(), True)]),
    ).select("s", F.parse_json("q").alias("q")).createOrReplaceTempView("l_scen")

    eq_start = [0] * n
    eq_len = [0] * n
    tm_list = []
    for idx, (eq, c0, c1, w) in enumerate(terms_sorted):
        if eq_len[eq] == 0:
            eq_start[eq] = idx
        eq_len[eq] += 1
        d = {"i": eq, "c0": float(c0), "c1": float(c1)}
        for slot in range(4):
            d[f"j{slot}"] = int(w[slot][0]) if slot < len(w) else 0
            d[f"w{slot}"] = float(w[slot][1]) if slot < len(w) else 0.0
        tm_list.append(d)

    spark.createDataFrame(
        [(1, json.dumps(x0), json.dumps(case["k0"]), json.dumps(case["k1"]),
          json.dumps(eq_start), json.dumps(eq_len), json.dumps(tm_list))],
        StructType([
            StructField("id", IntegerType(), False),
            StructField("x0", StringType(), True),
            StructField("k0", StringType(), True),
            StructField("k1", StringType(), True),
            StructField("eq_start", StringType(), True),
            StructField("eq_len", StringType(), True),
            StructField("tm", StringType(), True),
        ]),
    ).select(
        "id",
        F.parse_json("x0").alias("x0"),
        F.parse_json("k0").alias("k0"),
        F.parse_json("k1").alias("k1"),
        F.parse_json("eq_start").alias("eq_start"),
        F.parse_json("eq_len").alias("eq_len"),
        F.parse_json("tm").alias("tm"),
    ).createOrReplaceTempView("l_case")

    # Approach 2 views
    t_rows = []
    w_rows = []
    for tid, (eq, c0, c1, w) in enumerate(terms_sorted):
        t_rows.append((tid, int(eq), float(c0), float(c1)))
        for j, ww in w:
            w_rows.append((tid, int(j), float(ww)))
    spark.createDataFrame(t_rows, ["tid", "eq_id", "c0", "c1"]).createOrReplaceTempView("terms")
    spark.createDataFrame(w_rows, ["tid", "j", "w"]).createOrReplaceTempView("term_w")
    spark.createDataFrame([(i, float(case["k0"][i]), float(case["k1"][i])) for i in range(n)],
                          ["eq_id", "k0", "k1"]).createOrReplaceTempView("eqs")
    spark.createDataFrame([(i, 0.0) for i in range(n)], ["i", "g"]).createOrReplaceTempView("gvec")
    q_rows = [(sid, i, float(sc["quotes"][i]))
              for sid, sc in enumerate(case["scenarios"]) for i in range(n)]
    x_rows = [(sid, k, float(x0[k]))
              for sid, _ in enumerate(case["scenarios"]) for k in range(n + 1)]
    spark.createDataFrame(q_rows, ["s", "eq_id", "q"]).createOrReplaceTempView("scen_q")
    spark.createDataFrame(x_rows, ["s", "k", "v"]).createOrReplaceTempView("seed_x")

    H = compute_h0(case, x0)
    h_rows = [(i, j, float(H[i][j])) for i in range(n) for j in range(n)]
    spark.createDataFrame(h_rows, ["i", "j", "h"]).createOrReplaceTempView("h0")
    return H


def judge_rel(rows, case, answers, n):
    got = {}
    its = {}
    dones = {}
    for r in rows:
        s = int(r["s"])
        k = int(r["k"])
        got.setdefault(s, [0.0] * (n + 1))[k] = float(r["v"])
        its[s] = int(r["it"])
        dones[s] = int(r["done"])
    worst = 0.0
    for sid, sc in enumerate(case["scenarios"]):
        ref = answers[(case["case"], sc["name"])]
        w = max(abs(a - b) for a, b in zip(got[sid], ref))
        worst = max(worst, w)
    return worst, its, dones


def judge_h0(rows, H, n):
    worst = 0.0
    got = {(int(r["i"]), int(r["j"])): float(r["h"]) for r in rows}
    for i in range(n):
        for j in range(n):
            worst = max(worst, abs(got.get((i, j), 0.0) - H[i][j]))
    return worst


def run_one(spark, label, mode, sql, judge_fn):
    try:
        best = 1e9
        rows = None
        for _ in range(2):
            t0 = time.time()
            rows = spark.sql(sql).collect()
            best = min(best, time.time() - t0)
        msg = judge_fn(rows)
        print(f"SPARK\t{label}\t{mode}\t{msg}\t{best * 1000:.0f}ms\t{len(sql)}c", flush=True)
        return True
    except Exception as e:
        err = str(e).replace("\n", " ").replace("\t", " ")[:400]
        print(f"SPARK\t{label}\t{mode}\tREFUSED: {err}\t{len(sql)}c", flush=True)
        return False


def main():
    spark = SparkSession.builder.master("local[4]").config("spark.ui.enabled", "false").getOrCreate()
    spark.sparkContext.setLogLevel("ERROR")
    answers = {}
    for line in gzip.open(os.path.join(ORACLE, "answers.jsonl.gz"), "rt"):
        a = json.loads(line)
        answers[(a["case"], a["scenario"])] = a["x"]

    print(f"SPARK_VERSION\t{spark.version}", flush=True)
    only = set(os.environ.get("ONLY_DRIVERS", "").split(",")) - {""}
    for case_name in ["multicurve_tenor_basis", "multicurve_xccy_usd_csa"]:
        case = json.load(open(os.path.join(ORACLE, "cases", f"{case_name}.json")))
        n = case["unknowns"]
        H = register_case_views(spark, case)

        for driver in ["list_recursive_pivot", "list_static5",
                       "rel_h0_stage", "rel_recursive_staged", "rel_recursive_single",
                       "rel_static12_staged", "list_recursive_fold"]:
            if only and driver not in only:
                continue
            path = os.path.join(SQL_DIR, f"databricks__{case_name}__{driver}.sql")
            if not os.path.exists(path):
                print(f"SPARK\t{case_name}\t{driver}\tMISSING", flush=True)
                continue
            sql = open(path).read()

            if driver == "rel_h0_stage":
                jfn = lambda rows, H=H, n=n: (
                    f"PASS max|H - ref|={judge_h0(rows, H, n):.2e}"
                    if judge_h0(rows, H, n) <= 1e-10
                    else f"DIFF max|H - ref|={judge_h0(rows, H, n):.2e}"
                )
            elif driver.startswith("rel_"):
                def jfn(rows, case=case, answers=answers, n=n):
                    w, its, dones = judge_rel(rows, case, answers, n)
                    st = "PASS" if w <= TOL else "DIFF"
                    return f"{st} max|x-QL|={w:.2e} rounds={list(its.values())} done={list(dones.values())}"
            else:
                def jfn(rows, case=case, answers=answers):
                    worst = 0.0
                    its = {}
                    for r in rows:
                        s = int(r["s"])
                        its[s] = int(r["it"])
                        xv = r["x"]
                        if hasattr(xv, "toJson"):
                            xs = json.loads(xv.toJson())
                        elif isinstance(xv, str):
                            xs = json.loads(xv)
                        else:
                            xs = list(xv)
                        ref = answers[(case["case"], case["scenarios"][s]["name"])]
                        worst = max(worst, max(abs(a - b) for a, b in zip(xs, ref)))
                    st = "PASS" if worst <= TOL else "DIFF"
                    return f"{st} max|x-QL|={worst:.2e} rounds={list(its.values())}"

            ok = run_one(spark, f"{case_name}\t{driver}", "VERBATIM", sql, jfn)
            if not ok and "WITH RECURSIVE" in sql:
                rec_lvl = 200 if driver == "list_recursive_pivot" else 45
                patched = re.sub(r"(WITH RECURSIVE\s+__WALK\d+)\s+AS\s*\(", rf"\1 MAX RECURSION LEVEL {rec_lvl} AS (", sql)
                if patched != sql:
                    run_one(spark, f"{case_name}\t{driver}", f"PATCHED(MAX_REC_LVL={rec_lvl})", patched, jfn)


if __name__ == "__main__":
    main()
