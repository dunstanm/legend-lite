"""QuantLib's and numpy's times beside the hand-written SQL, one thread, called from Python.
usage: references.py options|swaps|european|trees"""
import math, os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import numpy as np
what = sys.argv[1]
if what in ("options", "swaps"):   # 100 copies of the book, each trade built and priced once
    import lr_ref as L, opt_ref as O
    t0 = time.perf_counter(); n = 0
    for g in range(100):
        n += len(O.npvs("LINEAR_ZERO", "FLAT_FWD", O.shifted(g)) if what == "options" else L.npvs("LINEAR_ZERO", "FLAT_FWD", L.shifted(g), False))
    t = time.perf_counter() - t0
    print("QuantLib, %s: %d in %.2f s, %.0f us each; 100,002 would take %.1f s" % (what, n, t, t / n * 1e6, t / n * 100002))
elif what == "european":
    sys.argv = ["x", "1000000", "/dev/null"]
    exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "mc_ref.py")).read().split("# QuantLib references")[0])
    for _ in range(3):
        t0 = time.perf_counter()
        u = 0.5 + (np.arange(1000000, dtype=float) + 1.0) * (1.0 / 1.618033988749895)
        st = 100.0 * np.exp(0.03 - 0.045 + 0.3 * ppnd16(u - np.floor(u)))
        p = math.exp(-0.05) * np.mean(np.maximum(st - 100.0, 0.0))
        print("numpy, European, a million paths: %.3f s (%.12f)" % (time.perf_counter() - t0, p))
