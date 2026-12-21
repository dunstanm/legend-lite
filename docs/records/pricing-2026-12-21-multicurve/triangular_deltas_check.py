"""Measures triangular-Jacobian quote-delta errors across all 4 knot orderings vs true coupled dx/dQ.

Stdlib-only. Reads committed tools/quantlib-oracle/{cases/*.json, answers.jsonl.gz, deltas_ref.json}.
Usage: python3 docs/records/pricing-2026-12-21-multicurve/triangular_deltas_check.py
"""
import gzip
import json
import math
from pathlib import Path

HERE = Path(__file__).resolve().parent
ORACLE = HERE.parent.parent.parent / "tools" / "quantlib-oracle"


def inv_full(A):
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


def inv_lower_in_order(J, order):
    n = len(J)
    L = [[0.0] * n for _ in range(n)]
    for r_pos, i in enumerate(order):
        for c_pos, j in enumerate(order):
            if c_pos <= r_pos:
                L[r_pos][c_pos] = J[i][j]
    Linv_p = inv_full(L)
    out = [[0.0] * n for _ in range(n)]
    for r_pos, i in enumerate(order):
        for c_pos, j in enumerate(order):
            out[i][j] = Linv_p[r_pos][c_pos]
    return out


def main():
    answers = {}
    with gzip.open(ORACLE / "answers.jsonl.gz", "rt", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                a = json.loads(line)
                answers[(a["case"], a["scenario"])] = a["x"]
    deltas_ref = json.loads((ORACLE / "deltas_ref.json").read_text(encoding="utf-8"))["cases"]

    print("TRI\tCASE\tSCENARIO\tORDERING\tMAX_ABS\tZEROED_BIG\tPAR_ERR_C0_PCT\tPAR_ERR_C1_PCT\tWORST_PAIR")
    for name in ("multicurve_tenor_basis", "multicurve_xccy_usd_csa"):
        c = json.loads((ORACLE / "cases" / f"{name}.json").read_text(encoding="utf-8"))
        n = c["unknowns"]
        nk0 = len(c["knot_times"][0]) - 1
        times = [t for ts in c["knot_times"] for t in ts[1:]]
        curve_of = [0 if i < nk0 else 1 for i in range(n)]

        orderings = [
            ("pillar_time_c0_first", sorted(range(n), key=lambda i: (times[i], curve_of[i], i))),
            ("pillar_time_c1_first", sorted(range(n), key=lambda i: (times[i], -curve_of[i], i))),
            ("curve0_then_curve1", list(range(n))),
            ("curve1_then_curve0", list(range(nk0, n)) + list(range(nk0))),
        ]

        for sc in c["scenarios"]:
            q = sc["quotes"]
            x = answers[(name, sc["name"])]
            J = [[0.0] * n for _ in range(n)]
            dfdq = list(c["k1"])
            for i, c0, c1, w in c["terms"]:
                ee = math.exp(sum(a * x[j] for j, a in w))
                e = (c0 + c1 * q[i]) * ee
                dfdq[i] += c1 * ee
                for j, a in w:
                    if j >= 1:
                        J[i][j - 1] += e * a
            H_true = inv_full(J)
            D_true = [[-H_true[r][col] * dfdq[col] for col in range(n)] for r in range(n)]

            # Cross-check analytic D_true against QuantLib 1e-6 central bump reference
            ref = deltas_ref[name][sc["name"]]["dx_dq"]
            ref_err = max(abs(D_true[r][col] - ref[r][col]) for r in range(n) for col in range(n))
            assert ref_err < 1e-8, f"{name} {sc['name']} analytic vs QuantLib bump diff={ref_err}"

            for o_name, ord_ in orderings:
                H_tri = inv_lower_in_order(J, ord_)
                D_tri = [[-H_tri[r][col] * dfdq[col] for col in range(n)] for r in range(n)]
                max_abs = 0.0
                worst = None
                zeroed = 0
                for r in range(n):
                    for col in range(n):
                        ae = abs(D_tri[r][col] - D_true[r][col])
                        if ae > max_abs:
                            max_abs = ae
                            worst = (r + 1, col, round(D_tri[r][col], 4), round(D_true[r][col], 4))
                        if abs(D_true[r][col]) > 1e-2 and abs(D_tri[r][col]) < 1e-12:
                            zeroed += 1
                par_c0 = abs(sum(D_tri[nk0 - 1]) - sum(D_true[nk0 - 1])) / abs(sum(D_true[nk0 - 1])) * 100.0
                par_c1 = abs(sum(D_tri[n - 1]) - sum(D_true[n - 1])) / abs(sum(D_true[n - 1])) * 100.0
                print(
                    f"TRI\t{name}\t{sc['name']}\t{o_name}\t{max_abs:.3e}\t{zeroed}\t"
                    f"{par_c0:.2f}%\t{par_c1:.2f}%\t{worst}"
                )


if __name__ == "__main__":
    main()
