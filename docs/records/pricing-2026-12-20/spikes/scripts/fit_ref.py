#!/usr/bin/env python3
"""Reference solutions for PricingSpikeFitTest, matching PR #96's ZeroCurve / swap conventions
plus multi-currency USD/EUR XCCY basis and FX-forward formulas (LIN_ZERO only; wider or less-local
interpolation stencils fit the same weight-table shape).

Generates converged rates (tol=1e-14), exact analytic Jacobians, inverse Jacobians, and exact
adjoint portfolio quote deltas (lambda = J^{-T} g) for five systems:
  1. fit_coupled_3.txt          -- PR #96's 3-pillar coupled OIS curve (1Y, 1.5Y, 3Y), LIN_ZERO, 3 scens
  2. fit_two_curve_10x10.txt    -- 10 OIS + 10 IRS (1Y..20Y, annual/annual), LIN_ZERO, 5 scens
  3. fit_global_coupled.txt     -- 10 OIS + 10 IRS with U != 0 (broken-date + BLEND), LIN_ZERO, 3 scens
  4. fit_two_curve_100x100.txt  -- PR #96's 100 OIS + 100 IRS = 200 params, LIN_ZERO, 4 scens
  5. fit_xccy_4curve_lin.txt    -- 4-curve USD/EUR XCCY (USD_OIS, USD_3M, EUR_USDCSA, EUR_3M; N=40), LIN_ZERO, 5 scens

Verifies:
  - Cross-check of (1) and (2) directly against PR #96's CurveFitter / MultiCurveFitter
  - Central finite-difference Jacobian verification (< 1e-8) for global_coupled and 4-curve USD/EUR XCCY

Usage:
  python3 fit_ref.py [--out DIR] [--pr96-python PATH]
"""

from __future__ import annotations

import argparse
import math
import sys
from dataclasses import dataclass
from pathlib import Path


def rack_dates(tenor_years: float, start: float = 0.0, step: float = 1.0) -> list[float]:
    dates: list[float] = []
    end = round(float(start + tenor_years), 10)
    start_f = round(float(start), 10)
    t = end
    while t > start_f + 1e-9:
        dates.append(round(t, 10))
        t -= step
    dates.append(start_f)
    return sorted(dates)


def eval_weights(tenors: list[float], t: float, interp: str = 'LIN_ZERO') -> tuple[int, float, float]:
    """Returns (k, w0, wp) such that -ln D(t) = w0*r[k] + wp*r[k+1].

    Uses LIN_ZERO (linear in time on zero rates r(t), flat before first and past last knot).
    Wider or less-local interpolation stencils fit the same weight-table shape by adding
    neighbor weights (for example, a left neighbor weight at k-1).
    """
    if interp != 'LIN_ZERO':
        raise ValueError(f'Unknown interp {interp}')
    n = len(tenors)
    if t <= 0.0:
        return 0, 0.0, 0.0
    if t <= tenors[0]:
        return 0, t, 0.0
    if t >= tenors[-1]:
        return n - 1, t, 0.0
    for k in range(n - 1):
        if tenors[k] <= t <= tenors[k + 1]:
            if abs(t - tenors[k]) < 1e-12:
                return k, t, 0.0
            if abs(t - tenors[k + 1]) < 1e-12:
                return k + 1, t, 0.0
            w = (t - tenors[k]) / (tenors[k + 1] - tenors[k])
            return k, t * (1.0 - w), t * w
    return n - 1, t, 0.0


def eval_df_and_grad(
    curve_tenors: list[list[float]],
    offsets: list[int],
    rates: list[float],
    curve_id: int,
    t: float,
    interp: str,
) -> tuple[float, list[tuple[int, float]]]:
    if t <= 0.0:
        return 1.0, []
    k, w0, wp = eval_weights(curve_tenors[curve_id], t, interp)
    off = offsets[curve_id]
    neg_log_df = 0.0
    if w0 != 0.0:
        neg_log_df += w0 * rates[off + k]
    if wp != 0.0:
        neg_log_df += wp * rates[off + k + 1]
    df = math.exp(-neg_log_df)
    grads: list[tuple[int, float]] = []
    if w0 != 0.0:
        grads.append((off + k, -w0 * df))
    if wp != 0.0:
        grads.append((off + k + 1, -wp * df))
    return df, grads


def add_grad(dst: dict[int, float], src: list[tuple[int, float]], scale: float) -> None:
    for idx, val in src:
        dst[idx] = dst.get(idx, 0.0) + scale * val


@dataclass(frozen=True)
class Inst:
    inst_id: int
    kind: str  # 'OIS'=0, 'IRS'=1, 'BLEND'=2, 'FXFWD'=3, 'XCCY'=4
    start: float
    tenor: float
    blend_alpha: float = 0.0
    disc_curve: int = 0       # OIS/IRS/BLEND disc; FXFWD/XCCY foreign disc (EUR_USDCSA)
    proj_curve: int = 1       # IRS/BLEND proj; XCCY foreign proj (EUR_3M)
    disc_curve2: int = -1     # FXFWD/XCCY domestic disc (USD_OIS)
    proj_curve2: int = -1     # XCCY domestic proj (USD_3M)
    fixed_freq: float = 1.0
    float_freq: float = 1.0

    def coupons(self, step: float) -> list[tuple[float, float, float]]:
        pts = rack_dates(self.tenor, self.start, step)
        return [(pts[i], pts[i + 1], round(pts[i + 1] - pts[i], 10)) for i in range(len(pts) - 1)]


def eval_par_and_grad(
    inst: Inst,
    curve_tenors: list[list[float]],
    offsets: list[int],
    rates: list[float],
    interp: str,
) -> tuple[float, dict[int, float]]:
    t_end = round(inst.start + inst.tenor, 10)

    def fixed_annuity(c_disc: int, step: float) -> tuple[float, dict[int, float]]:
        ann = 0.0
        g_ann: dict[int, float] = {}
        for _, te, dt in inst.coupons(step):
            df_e, gd_e = eval_df_and_grad(curve_tenors, offsets, rates, c_disc, te, interp)
            ann += dt * df_e
            add_grad(g_ann, gd_e, dt)
        return ann, g_ann

    def ois_par_grad() -> tuple[float, dict[int, float]]:
        ann, g_ann = fixed_annuity(inst.disc_curve, inst.fixed_freq)
        ds, g_ds = eval_df_and_grad(curve_tenors, offsets, rates, inst.disc_curve, inst.start, interp)
        de, g_de = eval_df_and_grad(curve_tenors, offsets, rates, inst.disc_curve, t_end, interp)
        num = ds - de
        g_num: dict[int, float] = {}
        add_grad(g_num, g_ds, 1.0)
        add_grad(g_num, g_de, -1.0)
        par = num / ann
        grad = {k: (g_num.get(k, 0.0) - par * g_ann.get(k, 0.0)) / ann for k in set(g_num) | set(g_ann)}
        return par, grad

    def float_leg_pv_grad(c_disc: int, c_proj: int, step: float) -> tuple[float, dict[int, float]]:
        pv = 0.0
        gp: dict[int, float] = {}
        for ts, te, _ in inst.coupons(step):
            df_d, gd_d = eval_df_and_grad(curve_tenors, offsets, rates, c_disc, te, interp)
            df_ps, gp_ps = eval_df_and_grad(curve_tenors, offsets, rates, c_proj, ts, interp)
            df_pe, gp_pe = eval_df_and_grad(curve_tenors, offsets, rates, c_proj, te, interp)
            ratio = df_ps / df_pe
            pv += (ratio - 1.0) * df_d
            add_grad(gp, gd_d, ratio - 1.0)
            add_grad(gp, gp_ps, df_d / df_pe)
            add_grad(gp, gp_pe, -df_d * ratio / df_pe)
        return pv, gp

    def irs_par_grad() -> tuple[float, dict[int, float]]:
        ann, g_ann = fixed_annuity(inst.disc_curve, inst.fixed_freq)
        num, g_num = float_leg_pv_grad(inst.disc_curve, inst.proj_curve, inst.float_freq)
        par = num / ann
        grad = {k: (g_num.get(k, 0.0) - par * g_ann.get(k, 0.0)) / ann for k in set(g_num) | set(g_ann)}
        return par, grad

    if inst.kind == 'OIS':
        return ois_par_grad()
    if inst.kind == 'IRS':
        return irs_par_grad()
    if inst.kind == 'BLEND':
        p1, g1 = ois_par_grad()
        p2, g2 = irs_par_grad()
        a = inst.blend_alpha
        par = (1.0 - a) * p1 + a * p2
        grad = {k: (1.0 - a) * g1.get(k, 0.0) + a * g2.get(k, 0.0) for k in set(g1) | set(g2)}
        return par, grad
    if inst.kind == 'FXFWD':
        # q = F(T)/S0 - 1 = D_dom(T) / D_for(T) - 1  (dom = disc_curve2, for = disc_curve)
        d_dom, g_dom = eval_df_and_grad(curve_tenors, offsets, rates, inst.disc_curve2, t_end, interp)
        d_for, g_for = eval_df_and_grad(curve_tenors, offsets, rates, inst.disc_curve, t_end, interp)
        ratio = d_dom / d_for
        grad: dict[int, float] = {}
        add_grad(grad, g_dom, 1.0 / d_for)
        add_grad(grad, g_for, -ratio / d_for)
        return ratio - 1.0, grad
    if inst.kind == 'XCCY':
        # EUR_3M + s_basis (disc EUR_USDCSA) vs USD_3M (disc USD_OIS), constant notional exchanges
        ann, g_ann = fixed_annuity(inst.disc_curve, inst.float_freq)
        f_dom, gf_dom = float_leg_pv_grad(inst.disc_curve2, inst.proj_curve2, inst.float_freq)
        f_for, gf_for = float_leg_pv_grad(inst.disc_curve, inst.proj_curve, inst.float_freq)
        d_dom_t, gd_dom_t = eval_df_and_grad(curve_tenors, offsets, rates, inst.disc_curve2, t_end, interp)
        d_for_t, gd_for_t = eval_df_and_grad(curve_tenors, offsets, rates, inst.disc_curve, t_end, interp)
        num = (f_dom + d_dom_t) - (f_for + d_for_t)
        g_num: dict[int, float] = {}
        for k, v in gf_dom.items():
            g_num[k] = g_num.get(k, 0.0) + v
        add_grad(g_num, gd_dom_t, 1.0)
        for k, v in gf_for.items():
            g_num[k] = g_num.get(k, 0.0) - v
        add_grad(g_num, gd_for_t, -1.0)
        par = num / ann
        grad = {k: (g_num.get(k, 0.0) - par * g_ann.get(k, 0.0)) / ann for k in set(g_num) | set(g_ann)}
        return par, grad
    raise ValueError(f'Unknown kind {inst.kind}')


def eval_system(
    insts: list[Inst],
    curve_tenors: list[list[float]],
    rates: list[float],
    interp: str = 'LIN_ZERO',
) -> tuple[list[float], list[list[float]]]:
    n = len(insts)
    offsets: list[int] = []
    acc = 0
    for ct in curve_tenors:
        offsets.append(acc)
        acc += len(ct)
    pars = [0.0] * n
    jac = [[0.0] * n for _ in range(n)]
    for i, inst in enumerate(insts):
        p, g = eval_par_and_grad(inst, curve_tenors, offsets, rates, interp)
        pars[i] = p
        for j, v in g.items():
            jac[i][j] = v
    return pars, jac


def verify_fd_jacobian(
    name: str,
    insts: list[Inst],
    curve_tenors: list[list[float]],
    rates: list[float],
    interp: str,
    eps: float = 1e-7,
) -> float:
    _, jac = eval_system(insts, curve_tenors, rates, interp)
    n = len(rates)
    worst = 0.0
    for j in range(n):
        rp = list(rates)
        rm = list(rates)
        rp[j] += eps
        rm[j] -= eps
        pp, _ = eval_system(insts, curve_tenors, rp, interp)
        pm, _ = eval_system(insts, curve_tenors, rm, interp)
        for i in range(n):
            fd = (pp[i] - pm[i]) / (2.0 * eps)
            worst = max(worst, abs(fd - jac[i][j]))
    print(f'  FD Jacobian check [{name}]: max|dJ_fd|={worst:.2e}')
    assert worst < 1e-8, f'FD check failed on {name}: {worst}'
    return worst


def lu_factor(a: list[list[float]]) -> tuple[list[list[float]], list[int]]:
    n = len(a)
    lu = [list(row) for row in a]
    piv = list(range(n))
    for c in range(n):
        p = max(range(c, n), key=lambda r: abs(lu[r][c]))
        if p != c:
            lu[c], lu[p] = lu[p], lu[c]
            piv[c], piv[p] = piv[p], piv[c]
        diag = lu[c][c]
        if abs(diag) < 1e-18:
            raise ZeroDivisionError(f'Singular matrix at col {c}')
        for r in range(c + 1, n):
            f = lu[r][c] / diag
            lu[r][c] = f
            row_r, row_c = lu[r], lu[c]
            for k in range(c + 1, n):
                row_r[k] -= f * row_c[k]
    return lu, piv


def lu_solve(lu: list[list[float]], piv: list[int], b: list[float]) -> list[float]:
    n = len(b)
    y = [b[piv[i]] for i in range(n)]
    for r in range(1, n):
        row_r = lu[r]
        acc = y[r]
        for k in range(r):
            acc -= row_r[k] * y[k]
        y[r] = acc
    x = [0.0] * n
    for r in range(n - 1, -1, -1):
        row_r = lu[r]
        acc = y[r]
        for k in range(r + 1, n):
            acc -= row_r[k] * x[k]
        x[r] = acc / row_r[r]
    return x


def mat_inv(a: list[list[float]]) -> list[list[float]]:
    n = len(a)
    lu, piv = lu_factor(a)
    cols = [lu_solve(lu, piv, [1.0 if i == j else 0.0 for i in range(n)]) for j in range(n)]
    return [[cols[j][i] for j in range(n)] for i in range(n)]


def mat_mul(a: list[list[float]], b: list[list[float]]) -> list[list[float]]:
    n, m, p = len(a), len(b[0]), len(b)
    out = [[0.0] * m for _ in range(n)]
    for i in range(n):
        ai, oi = a[i], out[i]
        for k in range(p):
            aik = ai[k]
            if aik == 0.0:
                continue
            bk = b[k]
            for j in range(m):
                oi[j] += aik * bk[j]
    return out


def mat_inf_norm(a: list[list[float]]) -> float:
    return max(sum(abs(v) for v in row) for row in a)


def spectral_radius_power(a: list[list[float]], iters: int = 80) -> float:
    n = len(a)
    x = [1.0 / math.sqrt(n)] * n
    est = 0.0
    for _ in range(iters):
        y = [sum(a[i][j] * x[j] for j in range(n)) for i in range(n)]
        norm = math.sqrt(sum(v * v for v in y))
        if norm < 1e-30:
            return 0.0
        est = norm
        x = [v / norm for v in y]
    return est


def newton_fit(
    insts: list[Inst],
    curve_tenors: list[list[float]],
    quotes: list[float],
    init_rates: list[float] | None = None,
    interp: str = 'LIN_ZERO',
    tol: float = 1e-14,
    max_iter: int = 30,
) -> tuple[list[float], list[list[float]], list[list[float]], int]:
    r = list(quotes if init_rates is None else init_rates)
    for it in range(1, max_iter + 1):
        pars, jac = eval_system(insts, curve_tenors, r, interp)
        res = [quotes[i] - pars[i] for i in range(len(quotes))]
        max_res = max(abs(x) for x in res)
        lu, piv = lu_factor(jac)
        dr = lu_solve(lu, piv, res)
        r = [r[i] + dr[i] for i in range(len(r))]
        if max_res < tol:
            break
    pars_f, jac_f = eval_system(insts, curve_tenors, r, interp)
    max_err = max(abs(quotes[i] - pars_f[i]) for i in range(len(quotes)))
    if max_err > 1e-12:
        raise RuntimeError(f'Newton failed to converge: max_err={max_err:.3e}')
    return r, jac_f, mat_inv(jac_f), it


def solve_transpose(jac: list[list[float]], g: list[float]) -> list[float]:
    n = len(g)
    jt = [[jac[j][i] for j in range(n)] for i in range(n)]
    lu, piv = lu_factor(jt)
    return lu_solve(lu, piv, g)


def u_diagnostics(jac: list[list[float]]) -> tuple[int, float, float]:
    n = len(jac)
    L_mat = [[jac[i][j] if j <= i else 0.0 for j in range(n)] for i in range(n)]
    U_mat = [[jac[i][j] if j > i else 0.0 for j in range(n)] for i in range(n)]
    nnz_u = sum(1 for i in range(n) for j in range(i + 1, n) if abs(jac[i][j]) > 1e-14)
    if nnz_u == 0:
        return 0, 0.0, 0.0
    L_inv_U = mat_mul(mat_inv(L_mat), U_mat)
    return nnz_u, spectral_radius_power(L_inv_U), mat_inf_norm(L_inv_U)


def write_dataset(
    path: Path,
    name: str,
    curve_tenors: list[list[float]],
    insts: list[Inst],
    scenarios: list[tuple[str, list[float], list[float], list[float]]],
    interp: str = 'LIN_ZERO',
    jac_base: list[list[float]] | None = None,
    inv_base: list[list[float]] | None = None,
    g_vec: list[float] | None = None,
    lambda_vec: list[float] | None = None,
    extra_meta: dict[str, str] | None = None,
) -> None:
    lines: list[str] = []
    lines.append(f'# {name}')
    lines.append(f'INTERP {interp}')
    lines.append(f'N_CURVES {len(curve_tenors)}')
    lines.append(f'N_DISC {len(curve_tenors[0])}')
    lines.append(f'N_PROJ {len(curve_tenors[1]) if len(curve_tenors) > 1 else 0}')
    lines.append(f'N_SCEN {len(scenarios)}')
    if extra_meta:
        for k, v in extra_meta.items():
            lines.append(f'META {k} {v}')
    for cid, ct in enumerate(curve_tenors):
        lines.append(f'CURVE_TENORS {cid} ' + ' '.join(f'{t:.10f}' for t in ct))
    lines.append('DISC_TENORS ' + ' '.join(f'{t:.10f}' for t in curve_tenors[0]))
    if len(curve_tenors) > 1:
        lines.append('PROJ_TENORS ' + ' '.join(f'{t:.10f}' for t in curve_tenors[1]))
    for inst in insts:
        lines.append(
            f'INST {inst.inst_id} {inst.kind} {inst.start:.10f} {inst.tenor:.10f} {inst.blend_alpha:.10f}'
            f' {inst.disc_curve} {inst.proj_curve} {inst.disc_curve2} {inst.proj_curve2}'
            f' {inst.fixed_freq:.10f} {inst.float_freq:.10f}'
        )
    for s_idx, (label, quotes, init_r, conv_r) in enumerate(scenarios):
        lines.append(f'SCEN {s_idx} {label}')
        lines.append(f'QUOTES {s_idx} ' + ' '.join(f'{q:.17g}' for q in quotes))
        lines.append(f'INIT {s_idx} ' + ' '.join(f'{v:.17g}' for v in init_r))
        lines.append(f'RATES {s_idx} ' + ' '.join(f'{v:.17g}' for v in conv_r))
    if jac_base is not None:
        for i, row in enumerate(jac_base):
            nz = [f'{j}:{v:.17g}' for j, v in enumerate(row) if abs(v) > 0.0]
            lines.append(f'JAC0 {i} ' + ' '.join(nz))
    if inv_base is not None:
        for i, row in enumerate(inv_base):
            lines.append(f'INV0 {i} ' + ' '.join(f'{v:.17g}' for v in row))
    if g_vec is not None and lambda_vec is not None:
        lines.append('PORTFOLIO_G ' + ' '.join(f'{v:.17g}' for v in g_vec))
        lines.append('LAMBDA_REF ' + ' '.join(f'{v:.17g}' for v in lambda_vec))
    path.write_text('\n'.join(lines) + '\n', encoding='utf-8')


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('--out', type=Path, default=Path(__file__).resolve().parents[1] / 'data')
    parser.add_argument('--pr96-python', type=Path, default=None)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)

    pr96_ok = args.pr96_python is not None and args.pr96_python.is_dir()
    if pr96_ok:
        sys.path.insert(0, str(args.pr96_python))
        from pricing.marketmodels import CurveFitter, MultiCurveFitter, Pillar, ZeroCurve

    # ---- 1. fit_coupled_3.txt (PR #96 baseline) ----
    d3 = [1.0, 1.5, 3.0]
    i3 = [Inst(k, 'OIS', 0.0, t, disc_curve=0, proj_curve=0) for k, t in enumerate(d3)]
    q3_base = [0.030, 0.032, 0.035]
    scens3 = []
    for label, q in [('BASE', q3_base), ('PLUS_200BP', [x + 0.020 for x in q3_base]), ('STEEPENER', [0.020, 0.030, 0.050])]:
        r, j_f, inv_f, it = newton_fit(i3, [d3], q, init_rates=list(q3_base))
        scens3.append((label, q, list(q3_base), r))
        if label == 'BASE':
            j3_base, inv3_base = j_f, inv_f
            g3 = [1000.0, -500.0, 2500.0]
            lam3 = solve_transpose(j_f, g3)
        print(f'[coupled_3] {label}: it={it}')
    if pr96_ok:
        c3 = ZeroCurve('COUPLED', [Pillar('1Y', 1.0), Pillar('1.5Y', 1.5), Pillar('3Y', 3.0)])
        f3 = CurveFitter(c3, q3_base).fit(tol=1e-14)
        diff3 = max(abs(a - b) for a, b in zip(f3.rates, scens3[0][3]))
        diff3_inv = max(abs(f3.dr_dq[i][j] - inv3_base[i][j]) for i in range(3) for j in range(3))
        print(f'  PR#96 cross-check coupled_3: max|dr|={diff3:.2e}, max|d_inv|={diff3_inv:.2e}')
        assert diff3 < 1e-14 and diff3_inv < 1e-12
    write_dataset(args.out / 'fit_coupled_3.txt', 'fit_coupled_3', [d3], i3, scens3,
                  jac_base=j3_base, inv_base=inv3_base, g_vec=g3, lambda_vec=lam3)

    # ---- 2. fit_two_curve_10x10.txt (LIN_ZERO, annual/annual) ----
    t10 = [1.0, 2.0, 3.0, 4.0, 5.0, 7.0, 10.0, 12.0, 15.0, 20.0]
    i10 = ([Inst(k, 'OIS', 0.0, t, disc_curve=0, proj_curve=0) for k, t in enumerate(t10)]
           + [Inst(10 + k, 'IRS', 0.0, t, disc_curve=0, proj_curve=1) for k, t in enumerate(t10)])
    q10_ois = [0.030 + 0.010 * (1.0 - math.exp(-t / 6.0)) for t in t10]
    q10_irs = [q + 0.0018 + 0.0004 * (t / 20.0) for q, t in zip(q10_ois, t10)]
    q10_base = q10_ois + q10_irs

    def shift2(base, fn):
        return [base[k] + fn(t10[k]) for k in range(10)] + [base[10 + k] + fn(t10[k]) for k in range(10)]

    scens10 = []
    for label, q in [
        ('BASE', q10_base),
        ('PLUS_200BP', shift2(q10_base, lambda t: 0.0200)),
        ('MINUS_150BP', shift2(q10_base, lambda t: -0.0150)),
        ('STEEPENER', shift2(q10_base, lambda t: -0.0060 + 0.0009 * t)),
        ('INVERTED', shift2(q10_base, lambda t: 0.0150 - 0.0014 * t)),
    ]:
        r, j_f, inv_f, it = newton_fit(i10, [t10, t10], q, init_rates=list(q10_base))
        scens10.append((label, q, list(q10_base), r))
        if label == 'BASE':
            j10_base, inv10_base = j_f, inv_f
            g10 = [((-1.0) ** i) * (500.0 + 150.0 * (i % 10)) for i in range(20)]
            lam10 = solve_transpose(j_f, g10)
        print(f'[two_curve_10x10] {label}: it={it}')
    if pr96_ok:
        p10 = [Pillar(f'{int(t)}Y', t) for t in t10]
        mf10 = MultiCurveFitter(ZeroCurve('DISC', p10), q10_ois, ZeroCurve('PROJ', p10), q10_irs).fit(tol=1e-14)
        diff10 = max(abs(a - b) for a, b in zip(mf10.rates, scens10[0][3]))
        diff10_inv = max(abs(mf10.dr_dq[i][j] - inv10_base[i][j]) for i in range(20) for j in range(20))
        print(f'  PR#96 cross-check two_curve_10x10: max|dr|={diff10:.2e}, max|d_inv|={diff10_inv:.2e}')
        assert diff10 < 1e-14 and diff10_inv < 1e-12
    write_dataset(args.out / 'fit_two_curve_10x10.txt', 'fit_two_curve_10x10', [t10, t10], i10, scens10,
                  jac_base=j10_base, inv_base=inv10_base, g_vec=g10, lambda_vec=lam10)

    # ---- 3. fit_global_coupled.txt (U != 0 proxy) ----
    ig = list(i10)
    ig[2] = Inst(2, 'OIS', 0.0, 3.5, disc_curve=0, proj_curve=0)
    ig[5] = Inst(5, 'BLEND', 0.0, 7.0, blend_alpha=0.15, disc_curve=0, proj_curve=1)
    ig[9] = Inst(9, 'BLEND', 0.0, 20.0, blend_alpha=0.20, disc_curve=0, proj_curve=1)
    ig[16] = Inst(16, 'IRS', 0.0, 10.5, disc_curve=0, proj_curve=1)
    r_true_d = [0.030 + 0.010 * (1.0 - math.exp(-t / 6.0)) for t in t10]
    r_true_p = [r_true_d[k] + 0.0018 + 0.0004 * (t10[k] / 20.0) for k in range(10)]
    verify_fd_jacobian('global_coupled', ig, [t10, t10], r_true_d + r_true_p, 'LIN_ZERO')
    qg_base, _ = eval_system(ig, [t10, t10], r_true_d + r_true_p)
    initg = [r - 0.0020 for r in (r_true_d + r_true_p)]
    scensg = []
    for label, q in [
        ('BASE', qg_base),
        ('PLUS_200BP', eval_system(ig, [t10, t10], [x + 0.0200 for x in r_true_d + r_true_p])[0]),
        ('TWIST', eval_system(ig, [t10, t10],
                              [r_true_d[k] - 0.0060 + 0.0009 * t10[k] for k in range(10)]
                              + [r_true_p[k] - 0.0060 + 0.0009 * t10[k] for k in range(10)])[0]),
    ]:
        r, j_f, inv_f, it = newton_fit(ig, [t10, t10], q, init_rates=initg)
        scensg.append((label, q, initg, r))
        if label == 'BASE':
            jg_base, invg_base = j_f, inv_f
            _, jg_init = eval_system(ig, [t10, t10], initg)
            nnz_u, rho_u, norm_u = u_diagnostics(jg_init)
            _, rho_s, _ = u_diagnostics(j_f)
            g_g = [((-1.0) ** i) * (500.0 + 150.0 * (i % 10)) for i in range(20)]
            lam_g = solve_transpose(j_f, g_g)
        print(f'[global_coupled] {label}: it={it}')
    print(f'  global_coupled U: nnz(U)={nnz_u}, rho0={rho_u:.4f}, ||L0^-1U0||_inf={norm_u:.4f}, rho*={rho_s:.4f}')
    write_dataset(args.out / 'fit_global_coupled.txt', 'fit_global_coupled', [t10, t10], ig, scensg,
                  jac_base=jg_base, inv_base=invg_base, g_vec=g_g, lambda_vec=lam_g,
                  extra_meta={'NNZ_U': str(nnz_u), 'RHO_L_INV_U_0': f'{rho_u:.6f}',
                              'NORM_INF_L_INV_U_0': f'{norm_u:.6f}', 'RHO_L_INV_U_STAR': f'{rho_s:.6f}'})

    # ---- 4. fit_two_curve_100x100.txt (PR #96 200 coupled params) ----
    t100 = [0.25 * (i + 1) for i in range(100)]
    i100 = ([Inst(k, 'OIS', 0.0, t, disc_curve=0, proj_curve=0) for k, t in enumerate(t100)]
            + [Inst(100 + k, 'IRS', 0.0, t, disc_curve=0, proj_curve=1) for k, t in enumerate(t100)])
    q100_ois = [0.030 + 0.008 * (1.0 - 1.0 / (1.0 + 0.25 * t)) for t in t100]
    q100_irs = [q + 0.0015 + 0.0005 * (t / 25.0) for q, t in zip(q100_ois, t100)]
    q100_base = q100_ois + q100_irs
    scens100 = []
    for label, fn in [
        ('BASE', lambda t: 0.0),
        ('PLUS_200BP', lambda t: 0.0200),
        ('STEEPENER', lambda t: -0.0050 + 0.0006 * t),
        ('FLATTENER', lambda t: 0.0060 - 0.0005 * t),
    ]:
        q = [q100_ois[k] + fn(t100[k]) for k in range(100)] + [q100_irs[k] + fn(t100[k]) for k in range(100)]
        r, j_f, _, it = newton_fit(i100, [t100, t100], q, init_rates=list(q100_base))
        scens100.append((label, q, list(q100_base), r))
        if label == 'BASE':
            g100 = [((-1.0) ** i) * (200.0 + 50.0 * (i % 10)) for i in range(200)]
            lam100 = solve_transpose(j_f, g100)
            nnz_u100, _, _ = u_diagnostics(j_f)
        print(f'[two_curve_100x100] {label}: it={it}')
    write_dataset(args.out / 'fit_two_curve_100x100.txt', 'fit_two_curve_100x100', [t100, t100], i100, scens100,
                  g_vec=g100, lambda_vec=lam100, extra_meta={'NNZ_U': str(nnz_u100)})

    # ---- 5. 4-curve USD/EUR XCCY basis system (LIN_ZERO, N=40) ----
    # Curve ordering:
    #   0: USD_OIS      (10 USD OIS swaps, annual)
    #   1: USD_3M       (10 USD IRS, annual fixed vs semi-annual float, disc USD_OIS)
    #   2: EUR_USDCSA   (1Y EUR/USD FXFWD + 2Y..20Y XCCY basis EUR_3M+s vs USD_3M, semi-annual, notional exchanges)
    #   3: EUR_3M       (10 EUR IRS, annual fixed vs semi-annual float, disc EUR_USDCSA -> 2-way coupling U != 0!)
    ix: list[Inst] = []
    for k, t in enumerate(t10):
        ix.append(Inst(k, 'OIS', 0.0, t, disc_curve=0, proj_curve=0, fixed_freq=1.0, float_freq=1.0))
    for k, t in enumerate(t10):
        ix.append(Inst(10 + k, 'IRS', 0.0, t, disc_curve=0, proj_curve=1, fixed_freq=1.0, float_freq=0.5))
    for k, t in enumerate(t10):
        if k == 0:
            ix.append(Inst(20 + k, 'FXFWD', 0.0, t, disc_curve=2, proj_curve=3, disc_curve2=0, proj_curve2=1))
        else:
            ix.append(Inst(20 + k, 'XCCY', 0.0, t, disc_curve=2, proj_curve=3, disc_curve2=0, proj_curve2=1,
                           fixed_freq=0.5, float_freq=0.5))
    for k, t in enumerate(t10):
        ix.append(Inst(30 + k, 'IRS', 0.0, t, disc_curve=2, proj_curve=3, fixed_freq=1.0, float_freq=0.5))

    # Realistic USD/EUR curve levels (negative XCCY basis ~ -15bp..-28bp!)
    r_usd_ois = [0.036 + 0.008 * (1.0 - math.exp(-t / 6.0)) for t in t10]
    r_usd_3m = [r_usd_ois[k] + 0.0018 + 0.0004 * (t10[k] / 20.0) for k in range(10)]
    r_eur_3m = [0.024 + 0.009 * (1.0 - math.exp(-t / 7.0)) for t in t10]
    # Negative EUR/USD XCCY basis means EUR_USDCSA discount curve sits slightly BELOW EUR_OIS (higher DF)
    r_eur_usdcsa = [r_eur_3m[k] - 0.0018 - (0.0015 + 0.0012 * (t10[k] / 20.0)) for k in range(10)]
    r_x_base = r_usd_ois + r_usd_3m + r_eur_usdcsa + r_eur_3m
    # Realistic non-trivial starting guess (offset by ~10-20bp from truth so BASE iterates too)
    init_x = ([r - 0.0015 for r in r_usd_ois]
              + [r - 0.0010 for r in r_usd_3m]
              + [r + 0.0015 for r in r_eur_usdcsa]
              + [r + 0.0010 for r in r_eur_3m])
    x_tenors = [t10, t10, t10, t10]

    for interp, fname in [('LIN_ZERO', 'fit_xccy_4curve_lin.txt')]:
        verify_fd_jacobian(fname, ix, x_tenors, r_x_base, interp)
        qx_base, _ = eval_system(ix, x_tenors, r_x_base, interp)
        print(f'[{fname}] BASE quotes sample: USD_OIS_1Y={qx_base[0]*100:.3f}%, USD_3M_10Y={qx_base[16]*100:.3f}%, '
              f'FXFWD_1Y={qx_base[20]*100:.3f}%, XCCY_10Y={qx_base[26]*1e4:.1f}bp, EUR_3M_10Y={qx_base[36]*100:.3f}%')

        def shift_xccy(u_fn, e_fn, b_fn):
            ru_o = [r_usd_ois[k] + u_fn(t10[k]) for k in range(10)]
            ru_3 = [r_usd_3m[k] + u_fn(t10[k]) for k in range(10)]
            re_3 = [r_eur_3m[k] + e_fn(t10[k]) for k in range(10)]
            # Basis shock directly shifts EUR_USDCSA vs EUR_3M spread
            re_c = [r_eur_usdcsa[k] + e_fn(t10[k]) + b_fn(t10[k]) for k in range(10)]
            return eval_system(ix, x_tenors, ru_o + ru_3 + re_c + re_3, interp)[0]

        sx_defs = [
            ('BASE', qx_base),
            ('USD_PLUS_150BP', shift_xccy(lambda t: 0.0150, lambda t: 0.0, lambda t: 0.0)),
            ('EUR_MINUS_100BP', shift_xccy(lambda t: 0.0, lambda t: -0.0100, lambda t: 0.0)),
            ('BASIS_MINUS_40BP', shift_xccy(lambda t: 0.0, lambda t: 0.0, lambda t: -0.0040)),
            ('GLOBAL_STEEP', shift_xccy(lambda t: -0.0050 + 0.0007 * t, lambda t: -0.0030 + 0.0005 * t, lambda t: -0.0010)),
        ]
        scens_x = []
        for label, q in sx_defs:
            r, j_f, inv_f, it = newton_fit(ix, x_tenors, q, init_rates=init_x, interp=interp)
            scens_x.append((label, q, init_x, r))
            if label == 'BASE':
                jx_base, invx_base = j_f, inv_f
                _, jx_init = eval_system(ix, x_tenors, init_x, interp)
                nnz_ux, rho_ux0, norm_ux0 = u_diagnostics(jx_init)
                _, rho_uxs, _ = u_diagnostics(j_f)
                gx = [((-1.0) ** i) * (400.0 + 100.0 * (i % 10)) for i in range(40)]
                lamx = solve_transpose(j_f, gx)
            print(f'[{fname}] {label}: it={it}')
        print(f'  {fname} U: nnz(U)={nnz_ux}, rho0={rho_ux0:.4f}, ||L0^-1U0||_inf={norm_ux0:.4f}, rho*={rho_uxs:.4f}')
        write_dataset(
            args.out / fname, fname.removesuffix('.txt'), x_tenors, ix, scens_x,
            interp=interp, jac_base=jx_base, inv_base=invx_base, g_vec=gx, lambda_vec=lamx,
            extra_meta={'NNZ_U': str(nnz_ux), 'RHO_L_INV_U_0': f'{rho_ux0:.6f}',
                        'NORM_INF_L_INV_U_0': f'{norm_ux0:.6f}', 'RHO_L_INV_U_STAR': f'{rho_uxs:.6f}'},
        )


if __name__ == '__main__':
    main()
