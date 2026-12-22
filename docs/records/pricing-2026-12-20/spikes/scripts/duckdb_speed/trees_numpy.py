"""The Bermudan swaptions' tree in numpy, and the check of trees.py's blocks at every node, not only at the price.
usage: trees_numpy.py"""
import math
import numpy as np

A, SIGMA, N, DT, H = 0.1, 0.01, 600, 6 / 600, 510
V2 = SIGMA ** 2 / (2 * A) * (1 - math.exp(-2 * A * DT)); DX = math.sqrt(V2) * math.sqrt(3); J = np.arange(-H, H + 1)
K = np.floor(J * DX * math.exp(-A * DT) / DX + 0.5).astype(int); E = J * DX * math.exp(-A * DT) - K * DX; S3 = math.sqrt(3) / math.sqrt(V2)
P = [(1 + E * E / V2 - E * S3) / 6, (2 - E * E / V2) / 3, (1 + E * E / V2 + E * S3) / 6]; C = np.clip(K + H, 1, 2 * H - 1); D = np.exp(-J * DX * DT)
def back(v):
    return D * (P[0] * v[..., C - 1] + P[1] * v[..., C] + P[2] * v[..., C + 1])
def swaptions():
    strikes = (0.02 + 0.02 * np.arange(100) / 99)[:, None]; q = np.zeros(2 * H + 1); q[H] = 1; phi = []
    for i in range(N):
        phi.append(math.log((q * D).sum() / math.exp(-0.03 * (i + 1) * DT)) / DT)
        q = sum(np.bincount(C + b, q * D * math.exp(-phi[i] * DT) * p, 2 * H + 1) for b, p in zip((-1, 0, 1), P))
    b = np.repeat(100 * (1 + strikes), 2 * H + 1, 1); o = np.zeros_like(b)
    for i in range(N - 1, -1, -1):
        b, o = back(b) * math.exp(-phi[i] * DT), back(o) * math.exp(-phi[i] * DT)
        if i % 100 == 0 and 100 <= i <= 500: o = np.maximum(o, 100 - b)
        if i % 100 == 0 and 200 <= i <= 500: b = b + 100 * strikes
    return o[:, H]
if __name__ == "__main__":
    import trees
    from common import session
    v = np.ones(2 * H + 1)
    for _ in range(N): v = back(v)
    for B, S in ((8, 5), (10, 5), (20, 10)):
        sql = trees.swaption_blocks(B, S); sql = sql[:sql.rindex("\nSELECT trade,")] + " SELECT b, %s FROM ones WHERE i = 600 ORDER BY b" % ", ".join("v%d" % m for m in range(B))
        c = session(1); trees.swaptions(c)
        got = np.array(c.execute(sql).fetchall(), float)[:, 1:].ravel()[520 - 501:520 + 502]   # the tree's nodes, -501 to 501
        print("%d x %d: %d nodes, worst %.1e relative" % (B, S, len(got), np.abs(got / v[H - 501:H + 502] - 1).max()))
