"""Computes QuantLib 1.44.1 central finite-difference quote deltas dx/dQ (h = 1e-6) without editing snap.py.

Usage:
  .venv/bin/python \
    docs/records/pricing-2026-12-21-multicurve/bump_deltas.py
"""
import json
import os
import sys
import time

import QuantLib as ql

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", "..", ".."))
ORACLE = os.path.join(REPO, "tools", "quantlib-oracle")
sys.path.insert(0, ORACLE)
import snap

H = 1e-6


def main():
    t0 = time.time()
    p = snap.pins(ORACLE)
    ql.IborCoupon.createIndexedCoupons()
    out = {
        "quantlib": p["QUANTLIB_VERSION"],
        "python": p["PYTHON_MINOR"],
        "h": H,
        "cases": {},
    }
    for name, build, scenarios, _curves, _source in snap.CASES:
        scens = scenarios()
        case_out = {}
        for s_name, q_base in scens:
            n = len(q_base)
            x_base, _, _ = build(q_base, False)
            dx_dq = [[0.0] * n for _ in range(n)]
            max_fwd_vs_ctr = 0.0
            h_overrides = {}
            for j in range(n):
                h_use = H
                xp = xm = None
                for cand in (H, 2.0 * H):
                    qp = list(q_base)
                    qm = list(q_base)
                    qp[j] += cand
                    qm[j] -= cand
                    try:
                        xp, _, _ = build(qp, False)
                        xm, _, _ = build(qm, False)
                        h_use = cand
                        break
                    except SystemExit:
                        continue
                if xp is None or xm is None:
                    raise RuntimeError(f"{name} {s_name} quote {j}: snap builder did not settle")
                if h_use != H:
                    h_overrides[str(j)] = h_use
                for k in range(1, n + 1):
                    ctr = (xp[k] - xm[k]) / (2.0 * h_use)
                    fwd = (xp[k] - x_base[k]) / h_use
                    dx_dq[k - 1][j] = ctr
                    max_fwd_vs_ctr = max(max_fwd_vs_ctr, abs(fwd - ctr))
            case_out[s_name] = {
                "n": n,
                "max_fwd_vs_ctr": max_fwd_vs_ctr,
                "h_overrides": h_overrides,
                "dx_dq": dx_dq,
            }
            ov = f" h_overrides={h_overrides}" if h_overrides else ""
            print(f"BUMP\t{name}\t{s_name}\tn={n}\tmax|fwd-ctr|={max_fwd_vs_ctr:.3e}{ov}", flush=True)
        out["cases"][name] = case_out

    dest = os.path.join(ORACLE, "deltas_ref.json")
    with open(dest, "w", encoding="utf-8") as f:
        json.dump(out, f, sort_keys=True, separators=(",", ":"))
        f.write("\n")
    print(f"WROTE {dest} in {time.time() - t0:.1f}s (QuantLib {p['QUANTLIB_VERSION']}, h={H})")


if __name__ == "__main__":
    main()
