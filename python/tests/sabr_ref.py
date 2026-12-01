"""Hagan normal SABR in plain floats: a reference for tests. The product's kernel is Pure's ``pricing::sabrNormalVol``."""

from __future__ import annotations

import math
from collections.abc import Sequence

from pricing.market.symbols import require_finite


def _sabr_z_over_x_py(z: float, rho: float) -> float:
    r2 = rho * rho
    if abs(z) < 5.0e-3:
        x_over_z = 1.0 + z * (
            0.5 * rho
            + z
            * (
                (3.0 * r2 - 1.0) / 6.0
                + z
                * (
                    ((5.0 * r2 - 3.0) * rho) / 8.0
                    + z
                    * (
                        (35.0 * r2 * r2 - 30.0 * r2 + 3.0) / 40.0
                        + z * (((63.0 * r2 * r2 - 70.0 * r2 + 15.0) * rho) / 48.0)
                    )
                )
            )
        )
        return 1.0 / x_over_z
    rad = math.sqrt(1.0 - 2.0 * rho * z + z * z)
    if z >= rho:
        return z / math.log((rad + (z - rho)) / (1.0 - rho))
    return (-z) / math.log((rad + (rho - z)) / (1.0 + rho))


def sabr_normal_vol(
    fwd_rate: float,
    strike: float,
    eff_expiry_t: float,
    alpha: float,
    beta: float,
    rho: float,
    nu: float,
) -> float:
    """Exact power-backbone Hagan (2002) Normal SABR implied volatility with arithmetic ``f_mid = 0.5 * (F + K)``."""
    for nm, val in (
        ("fwd_rate", fwd_rate),
        ("strike", strike),
        ("eff_expiry_t", eff_expiry_t),
        ("alpha", alpha),
        ("beta", beta),
        ("rho", rho),
        ("nu", nu),
    ):
        require_finite(f"sabr.{nm}", val)
    if eff_expiry_t < 0.0 or alpha <= 1.0e-12 or nu < 0.0 or not (0.0 <= beta <= 1.0) or abs(rho) >= 1.0:
        raise ValueError(f"Invalid SABR parameters: W={eff_expiry_t}, alpha={alpha}, beta={beta}, rho={rho}, nu={nu}")
    if beta > 0.0 and (fwd_rate <= 0.0 or strike <= 0.0):
        raise ValueError(f"SABR with beta={beta} requires positive F and K, got F={fwd_rate}, K={strike}")

    dfk = fwd_rate - strike
    if beta == 0.0:
        integ = dfk
        lead = alpha
        corr_inner = ((2.0 - 3.0 * rho * rho) / 24.0) * nu * nu
    else:
        f_mid = 0.5 * (fwd_rate + strike)
        c_mid = f_mid**beta
        eps = dfk / (2.0 * f_mid)
        if abs(eps) < 1.0e-2:
            e2 = eps * eps
            b1 = beta * (beta + 1.0) / 6.0
            b2 = b1 * (beta + 2.0) * (beta + 3.0) / 20.0
            b3 = b2 * (beta + 4.0) * (beta + 5.0) / 42.0
            series = 1.0 + e2 * (b1 + e2 * (b2 + e2 * b3))
            integ = (dfk / c_mid) * series
            lead = (alpha * c_mid) / series
        else:
            om_beta = 1.0 - beta
            if om_beta < 1.0e-4:
                lfk = math.log(fwd_rate / strike)
                hl = 0.5 * om_beta * lfk
                integ = (
                    ((fwd_rate * strike) ** (0.5 * om_beta))
                    * lfk
                    * (1.0 + hl * hl * ((1.0 / 6.0) + (hl * hl) / 120.0))
                )
            else:
                integ = (fwd_rate**om_beta - strike**om_beta) / om_beta
            lead = (alpha * dfk) / integ
        corr_inner = (
            (-beta * (2.0 - beta) * alpha * alpha) / (24.0 * (f_mid ** (2.0 - 2.0 * beta)))
            + (0.25 * rho * nu * alpha * beta) / (f_mid ** (1.0 - beta))
            + ((2.0 - 3.0 * rho * rho) / 24.0) * nu * nu
        )
    z = (nu / alpha) * integ
    z_over_x = _sabr_z_over_x_py(z, rho)
    corr = 1.0 + eff_expiry_t * corr_inner
    if corr <= 0.0:
        raise ValueError(f"Non-positive SABR asymptotic time factor {corr}")
    return lead * z_over_x * corr
