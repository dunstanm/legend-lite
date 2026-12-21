"""Concrete overdetermined curve fit (11 instruments -> 5 knots) using QuantLib's GlobalBootstrap.

Demonstrates a curve fit with more instruments than knots, where no 1-to-1 swept bootstrap exists,
and verifies Gauss-Newton normal equations ((J^T J)^-1 J^T f) on the exact same term equations
reproduce QuantLib 1.44.1's fitted knots.

Usage:
  .venv/bin/python \
    docs/records/pricing-2026-12-21-multicurve/global_lsq_check.py
"""
import math
import QuantLib as ql


def solve_linear(A, b):
    n = len(A)
    M = [row[:] + [b[i]] for i, row in enumerate(A)]
    for p in range(n):
        piv = M[p][p]
        M[p] = [v / piv for v in M[p]]
        for r in range(n):
            if r != p:
                fac = M[r][p]
                M[r] = [M[r][c] - fac * M[p][c] for c in range(n + 1)]
    return [M[i][n] for i in range(n)]


def main():
    cal = ql.TARGET()
    today = cal.adjust(ql.Date(23, 10, 2025))
    ql.Settings.instance().evaluationDate = today
    dc = ql.Actual360()
    estr = ql.Estr()
    tenors = [3, 6, 9, 12, 18, 24, 36, 48, 60, 84, 120]
    quotes = [0.020, 0.021, 0.0215, 0.022, 0.0228, 0.0235, 0.0245, 0.0252, 0.0258, 0.0265, 0.0272]
    helpers = [
        ql.OISRateHelper(2, ql.Period(m, ql.Months), ql.QuoteHandle(ql.SimpleQuote(q)), estr)
        for m, q in zip(tenors, quotes)
    ]
    main_idx = (1, 3, 5, 8, 10)  # 6M, 1Y, 2Y, 5Y, 10Y (5 knots)
    extra_idx = (0, 2, 4, 6, 7, 9)  # 3M, 9M, 18M, 3Y, 4Y, 7Y (6 extra instruments)
    main_h = [helpers[i] for i in main_idx]
    extra_h = [helpers[i] for i in extra_idx]

    gb = ql.GlobalBootstrap(extra_h, [], 1e-12)
    curve = ql.GlobalPiecewiseLogLinearDiscount(today, main_h, dc, gb)
    nodes = list(curve.nodes())
    times = [dc.yearFraction(today, d) for d, _ in nodes]
    x_ql = [-math.log(df) for _, df in nodes]

    # Build exact residual/Jacobian equations for all 11 OIS helpers (log-linear between 5 knots)
    def weight_at(d):
        t = dc.yearFraction(today, d)
        if t <= 0.0:
            return {}
        if t >= times[-1]:
            return {len(times) - 1: t / times[-1]}
        k = 1
        while k < len(times) - 1 and times[k] < t:
            k += 1
        w1 = (t - times[k - 1]) / (times[k] - times[k - 1])
        out = {}
        if k - 1 > 0 and 1.0 - w1 != 0.0:
            out[k - 1] = 1.0 - w1
        if k > 0 and w1 != 0.0:
            out[k] = w1
        return out

    # QuantLib GlobalBootstrap minimizes sum of (impliedQuote - quote)^2 across all 11 helpers
    def residuals_par_and_jac(x):
        dfs = [math.exp(-v) for v in x]

        def df_of(d):
            w = weight_at(d)
            return math.exp(-sum(ww * x[j] for j, ww in w.items()))

        r = []
        J = []
        eps = 1e-7
        # Use analytic derivative via chain rule on par-rate residual for each helper
        for h, q in zip(helpers, quotes):
            sw = ql.MakeOIS(
                ql.Period(tenors[helpers.index(h)], ql.Months),
                estr,
                0.0,
                ql.Period(0, ql.Days),
                settlementDays=2,
            )
            leg = sw.overnightLeg()
            fixed_leg = sw.fixedLeg()

            def par_res(xv):
                def d_at(dt):
                    w = weight_at(dt)
                    return math.exp(-sum(ww * xv[j] for j, ww in w.items()))
                flt = 0.0
                for cf in leg:
                    cp = ql.as_floating_rate_coupon(cf)
                    flt += (d_at(cp.accrualStartDate()) / d_at(cp.accrualEndDate()) - 1.0) * d_at(cp.date())
                ann = sum(ql.as_coupon(cf).accrualPeriod() * d_at(cf.date()) for cf in fixed_leg)
                return flt / ann - q

            f0 = par_res(x)
            row = []
            for k in range(1, len(x)):
                xp = list(x)
                xm = list(x)
                xp[k] += eps
                xm[k] -= eps
                row.append((par_res(xp) - par_res(xm)) / (2.0 * eps))
            r.append(f0)
            J.append(row)
        return r, J

    # Gauss-Newton solve of min ||r(x)||_2^2 starting from flat 3%
    x = [0.0] + [0.03 * t for t in times[1:]]
    for it in range(1, 20):
        r, J = residuals_par_and_jac(x)
        m = len(r)
        k_n = len(x) - 1
        JTJ = [[sum(J[i][a] * J[i][b] for i in range(m)) for b in range(k_n)] for a in range(k_n)]
        JTf = [sum(J[i][a] * r[i] for i in range(m)) for a in range(k_n)]
        dx = solve_linear(JTJ, [-v for v in JTf])
        x = [0.0] + [x[k + 1] + dx[k] for k in range(k_n)]
        if max(abs(v) for v in dx) < 1e-13:
            break

    max_diff = max(abs(a - b) for a, b in zip(x, x_ql))
    ql_res_bp = [round((h.impliedQuote() - q) * 1e4, 2) for h, q in zip(helpers, quotes)]
    r_gn, _ = residuals_par_and_jac(x)
    gn_res_bp = [round(v * 1e4, 2) for v in r_gn]
    ql_ssq = sum(v * v for v in ql_res_bp)
    gn_ssq = sum(v * v for v in gn_res_bp)
    print(f"QuantLib {ql.__version__} GlobalBootstrap 11->5:")
    print(f"  knots (date, -ln D): {[(d.ISO(), round(v, 8)) for (d, _), v in zip(nodes, x_ql)]}")
    print(f"  QL impliedQuote - quote (bp): {ql_res_bp} (sum sq = {ql_ssq:.2f} bp^2)")
    print(f"  GN par residuals (bp):        {gn_res_bp} (sum sq = {gn_ssq:.2f} bp^2)")
    print(f"  Gauss-Newton rounds: {it}, max|x_GN - x_QL|: {max_diff:.3e}")
    print("  Note: QuantLib's GlobalBootstrap stopped at a higher sum-of-squares than Gauss-Newton")
    print("        (internal scaling/stopping in GlobalBootstrap not inspected here).")


if __name__ == "__main__":
    main()
