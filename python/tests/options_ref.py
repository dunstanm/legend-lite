"""Closed-form Bachelier, displaced Black-76, normal CDF, total-variance interpolation, and cash-settled annuity math."""

from __future__ import annotations

import math

from pricing.market.symbols import require_finite


def norm_cdf(x: float) -> float:
    """Standard normal cumulative distribution function ``Phi(x)``."""
    return 0.5 * (1.0 + math.erf(x * 0.7071067811865475))


def cash_settled_annuity(rate: float, n_periods: int, freq: int) -> float:
    """Evaluate ISDA cash-settled swaption annuity with 5th-order Horner Taylor seam across ``S = 0``."""
    require_finite("rate", rate)
    if freq < 1 or n_periods < 1 or (rate + float(freq)) <= 0.0:
        raise ValueError(f"Invalid cash-settled annuity inputs: rate={rate}, n_periods={n_periods}, freq={freq}")
    n = float(n_periods)
    f = float(freq)
    u = rate / f
    if abs(n * u) < 1.0e-2:
        t1 = (n + 1.0) / 2.0
        t2 = t1 * (n + 2.0) / 3.0
        t3 = t2 * (n + 3.0) / 4.0
        t4 = t3 * (n + 4.0) / 5.0
        t5 = t4 * (n + 5.0) / 6.0
        return (n / f) * (1.0 - u * (t1 - u * (t2 - u * (t3 - u * (t4 - u * t5)))))
    return (1.0 - (1.0 + u) ** (-n)) / rate


def total_variance_interp_vol(w_target: float, w0: float, w1: float, vol0: float, vol1: float) -> float:
    """Linearly interpolate implied volatility in total variance ``vol^2 * W`` across ``[w0, w1]``."""
    require_finite("w_target", w_target)
    require_finite("w0", w0)
    require_finite("w1", w1)
    require_finite("vol0", vol0)
    require_finite("vol1", vol1)
    if w_target <= w0:
        return float(vol0)
    if w1 <= w0 or w_target >= w1 or w_target <= 0.0:
        return float(vol1)
    alpha = (w_target - w0) / (w1 - w0)
    v0 = vol0 * vol0 * w0
    v1 = vol1 * vol1 * w1
    v = v0 + alpha * (v1 - v0)
    return math.sqrt(v / w_target) if v > 0.0 else 0.0


def bachelier_swaption_pv(
    annuity: float,
    fwd_rate: float,
    strike: float,
    eff_expiry_t: float,
    normal_vol: float,
    notional: float = 1.0,
    is_payer: bool = True,
    pay_receive: float = 1.0,
) -> float:
    """Closed-form Bachelier (normal) European swaption PV."""
    if (
        annuity <= 0.0
        or notional <= 0.0
        or normal_vol < 0.0
        or eff_expiry_t <= 0.0
        or pay_receive not in (-1.0, 1.0)
        or not math.isfinite(annuity + fwd_rate + strike + eff_expiry_t + normal_vol + notional + pay_receive)
    ):
        raise ValueError("Invalid Bachelier swaption inputs")
    std = normal_vol * math.sqrt(eff_expiry_t)
    if std <= 1.0e-12:
        opt = max(fwd_rate - strike, 0.0) if is_payer else max(strike - fwd_rate, 0.0)
    else:
        d = (fwd_rate - strike) / std
        pdf = 0.3989422804014327 * math.exp(-0.5 * d * d)
        if is_payer:
            opt = (fwd_rate - strike) * norm_cdf(d) + std * pdf
        else:
            opt = (strike - fwd_rate) * norm_cdf(-d) + std * pdf
    return pay_receive * notional * annuity * opt


def shifted_black_swaption_pv(
    annuity: float,
    fwd_rate: float,
    strike: float,
    shift: float,
    eff_expiry_t: float,
    black_vol: float,
    notional: float = 1.0,
    is_payer: bool = True,
    pay_receive: float = 1.0,
) -> float:
    """Closed-form displaced Black-76 European swaption PV."""
    if (
        annuity <= 0.0
        or notional <= 0.0
        or black_vol < 0.0
        or shift < 0.0
        or eff_expiry_t <= 0.0
        or (fwd_rate + shift) <= 1.0e-15
        or (strike + shift) <= 1.0e-15
        or pay_receive not in (-1.0, 1.0)
        or not math.isfinite(annuity + fwd_rate + strike + shift + eff_expiry_t + black_vol + notional + pay_receive)
    ):
        raise ValueError("Invalid Shifted Black-76 swaption inputs")
    fs = fwd_rate + shift
    ks = strike + shift
    std = black_vol * math.sqrt(eff_expiry_t)
    omega = 1.0 if is_payer else -1.0
    if std <= 1.0e-12:
        opt = max(omega * (fwd_rate - strike), 0.0)
    else:
        d1 = (math.log(fs / ks) + 0.5 * std * std) / std
        d2 = d1 - std
        opt = omega * (fs * norm_cdf(omega * d1) - ks * norm_cdf(omega * d2))
    return pay_receive * notional * annuity * opt
