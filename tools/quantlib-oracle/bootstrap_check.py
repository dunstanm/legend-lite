"""Dependency-structure and repeated-bootstrap sweep check for the QuantLib multi-curve oracle cases.

Reads the committed cases/*.json and answers.jsonl.gz relative to this script (no QuantLib, numpy, or scipy needed):
  - computes strongly connected components (Tarjan) of each case's Jacobian sparsity graph to prove neither case
    can be reordered to lower triangular;
  - runs a knot-by-knot 1D Newton bootstrap in pillar-time order across sweeps to measure the single-pass error
    and the number of outer sweeps needed to reach 1e-12.

Usage: python3 tools/quantlib-oracle/bootstrap_check.py
"""
import gzip
import json
import math
from pathlib import Path

HERE = Path(__file__).resolve().parent


def tarjan_scc_sizes(n, adj):
    index = 0
    indices = [-1] * n
    low = [0] * n
    on_stack = [False] * n
    stack = []
    sizes = []

    def strongconnect(v):
        nonlocal index
        indices[v] = low[v] = index
        index += 1
        stack.append(v)
        on_stack[v] = True
        for w in adj[v]:
            if indices[w] == -1:
                strongconnect(w)
                low[v] = min(low[v], low[w])
            elif on_stack[w]:
                low[v] = min(low[v], indices[w])
        if low[v] == indices[v]:
            size = 0
            while True:
                w = stack.pop()
                on_stack[w] = False
                size += 1
                if w == v:
                    break
            sizes.append(size)

    for v in range(n):
        if indices[v] == -1:
            strongconnect(v)
    return sorted(sizes, reverse=True)


def main():
    ans = {}
    with gzip.open(HERE / "answers.jsonl.gz", "rt", encoding="utf-8") as f:
        for line in f:
            if line.strip():
                a = json.loads(line)
                ans[(a["case"], a["scenario"])] = a["x"]

    for name in ("multicurve_tenor_basis", "multicurve_xccy_usd_csa"):
        c = json.loads((HERE / "cases" / f"{name}.json").read_text(encoding="utf-8"))
        n = c["unknowns"]
        adj = [set() for _ in range(n)]
        for i, _c0, _c1, w in c["terms"]:
            for j, _ in w:
                adj[i].add(j - 1)
        sizes = tarjan_scc_sizes(n, adj)
        nk = [len(t) - 1 for t in c["knot_times"]]
        offsets = [sum(nk[:a]) for a in range(len(nk))]

        def curve_of(idx):
            for cid, off in enumerate(offsets):
                if off <= idx < off + nk[cid]:
                    return cid
            raise ValueError(idx)

        cross = [[0 for _ in nk] for _ in nk]
        above_diag = 0
        for i in range(n):
            ci = curve_of(i)
            for j in adj[i]:
                cross[ci][curve_of(j)] += 1
                if j > i:
                    above_diag += 1
        print(
            f"{name}: {n} knots; entries by (instrument's curve, knot's curve) {cross}; "
            f"above diagonal {above_diag}; irreducible blocks: largest {sizes[0]} knots, "
            f"{sum(1 for s in sizes if s > 1)} block(s) over one knot"
        )

        # knot-by-knot bootstrap, one instrument one knot, in pillar-time order across curves; other knots as they stand
        s = c["scenarios"][0]
        q = s["quotes"]
        xq = ans[(name, s["name"])]
        times = [t for ts in c["knot_times"] for t in ts[1:]]
        order = sorted(range(n), key=lambda i: times[i])
        by = {}
        for i, c0, c1, w in c["terms"]:
            by.setdefault(i, []).append((c0, c1, w))

        def f_df(i, x):
            f = c["k0"][i] + c["k1"][i] * q[i]
            d = 0.0
            for c0, c1, w in by.get(i, []):
                e = (c0 + c1 * q[i]) * math.exp(sum(a * x[j] for j, a in w))
                f += e
                d += e * sum(a for j, a in w if j == i + 1)
            return f, d

        x = [0.0] + [0.03 * t for t in times]
        for sweep in range(1, 200):
            for i in order:
                for _ in range(50):
                    f, d = f_df(i, x)
                    step = f / d
                    x[i + 1] -= step
                    if abs(step) < 1e-15:
                        break
            err = max(abs(a - b) for a, b in zip(x, xq))
            if sweep in (1, 2, 3) or err < 1e-12:
                print(
                    f"   knot-by-knot bootstrap, sweep {sweep}: max|knot - QuantLib| {err:.1e}  "
                    f"(zero-rate error at 10Y about {err / 10 * 1e4:.2f} bp)"
                )
            if err < 1e-12:
                break


if __name__ == "__main__":
    main()
