"""Judges the non-local fitter on Spark against QuantLib's frozen answers (README.md). Run by check_spark.sh inside
the Spark image; reads this directory, writes nothing. QuantLib is not needed: the answers are committed."""
import glob
import gzip
import hashlib
import json
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fit_sql
from pyspark.sql import SparkSession

HERE = os.path.dirname(os.path.abspath(__file__))
TOLERANCE = 1e-12        # |knot - QuantLib's|, in -ln(discount factor)
snap_digest = hashlib.sha256(open(os.path.join(HERE, "snap.py"), "rb").read()).hexdigest()
spark = SparkSession.builder.master("local[4]").config("spark.ui.enabled", "false").getOrCreate()
spark.sparkContext.setLogLevel("ERROR")
answers = {}
for line in gzip.open(os.path.join(HERE, "answers.jsonl.gz"), "rt"):
    a = json.loads(line)
    answers[(a["case"], a["scenario"])] = a
print(f"JUDGE Spark {spark.version}; answers from QuantLib {sorted({a['quantlib'] for a in answers.values()})}")
failed = 0
for path in sorted(glob.glob(os.path.join(HERE, "cases", "*.json"))):
    text = open(path).read().strip()
    case = json.loads(text)
    digest = hashlib.sha256(text.encode()).hexdigest()
    for mode, rounds in (("recursive", None), ("static", 5)):
        sql, solver_chars = fit_sql.statement(case, mode, rounds)
        label = f"{case['case']} {mode}{'' if rounds is None else ' ' + str(rounds)}"
        try:
            best = 1e9
            for _ in range(2):
                t0 = time.time()
                rows = spark.sql(sql).collect()
                best = min(best, time.time() - t0)
        except Exception as e:
            failed += 1
            print(f"JUDGE {label}: REFUSED: " + str(e).replace("\n", " ")[:400])
            continue
        for r in rows:
            s = case["scenarios"][r["s"]]["name"]
            a = answers.get((case["case"], s))
            if a is None:
                verdict = "UNSNAPPED"
            elif a["case_sha256"] != digest or a.get("snap_sha256") != snap_digest:
                verdict = "STALE"
            else:
                worst = max(abs(u - v) for u, v in zip(r["x"], a["x"]))
                verdict = ("PASS" if worst <= TOLERANCE and r["err"] <= 1e-12 else "DIFF") + \
                    f" max|knot - QuantLib| {worst:.1e}, last step {r['err']:.1e}"
            failed += not verdict.startswith("PASS")
            print(f"JUDGE {label} {s}: {r['rounds']} rounds, {verdict}")
        print(f"JUDGE {label}: {case['unknowns']} knots, {len(case['terms'])} terms, statement {len(sql)} characters "
              f"(the solver {solver_chars}), best of 2 {best * 1000:.0f} ms")
print("JUDGE", "ALL PASS" if not failed else f"{failed} NOT PASSING")
sys.exit(1 if failed else 0)
