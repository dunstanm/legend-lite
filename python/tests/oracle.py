"""A second, plain-float implementation of the pricing project's rules, strictly for tests.

Never imported by any runtime ``python/pricing`` module (enforced by AST guard in
``test_pricing.py``). It follows Pure's rules step for step, so a parity test catches a
translation error in the SQL, not an error in the rules themselves: the rules are pinned by
the hand-computed closed forms in the tests (review N3, 2026-12-01).
"""

from __future__ import annotations

from typing import Any

import math
from collections import defaultdict
from collections.abc import Sequence
from datetime import date, datetime, timedelta

from pricing.dates.vol_clock import VolClockKnotRow, to_utc_datetime
from pricing.instruments.rows import CashflowRow, OisObsRow, SwaptionLegRow, SwaptionRow
from pricing.market.data import CurveKnot, MarketData, SabrPointRow, VolPointRow
from options_ref import (
    bachelier_swaption_pv,
    cash_settled_annuity,
    shifted_black_swaption_pv,
    total_variance_interp_vol,
)
from sabr_ref import sabr_normal_vol


def _own_markets(market: MarketData) -> MarketData:
    """``market`` with each scenario holding its own copy of the market it names: the oracle reads by scenario."""
    import dataclasses

    shared = [s for s in market.scenarios if s.market_id != s.scenario_id]
    if not shared:
        return market
    changes = {}
    for f in dataclasses.fields(market):
        rows = getattr(market, f.name)
        if f.name == "scenarios" or not rows or not hasattr(rows[0], "scenario_id") or f.name == "sabr_quotes":
            continue
        changes[f.name] = rows + tuple(dataclasses.replace(r, scenario_id=s.scenario_id) for s in shared for r in rows if r.scenario_id == s.market_id)
    return dataclasses.replace(market, **changes)


def oracle_discount_factor(
    knots: Sequence[CurveKnot],
    valuation_date: date,
    target_date: date,
) -> float:
    """Evaluate ``P(valuation_date, target_date)`` matching ``pricing::discountFactorFacts`` across layers."""
    t = (target_date - valuation_date).days / 365.0
    if t < 0.0:
        raise ValueError(f"CURVE_KNOT_INVALID: target_date={target_date} < valuation_date={valuation_date}")
    if t == 0.0:
        return 1.0
    if not knots:
        raise ValueError("MISSING_CURVE_KNOTS: Empty curve knots")

    by_layer: dict[str, list[CurveKnot]] = defaultdict(list)
    for k in knots:
        if not (math.isfinite(k.zero_rate)):
            raise ValueError(f"CURVE_KNOT_INVALID: non-finite knot parameter on {k!r}")
        by_layer[k.layer_id].append(k)

    sum_i = 0.0
    for layer_id, layer_knots in by_layer.items():
        ordered = sorted(layer_knots, key=lambda k: (k.knot_date, k.knot_idx))
        ts = [(k.knot_date - valuation_date).days / 365.0 for k in ordered]
        if ts[0] <= 0.0:
            raise ValueError(f"CURVE_KNOT_INVALID: layer {layer_id!r} knotDate <= valuationDate")
        for i in range(1, len(ordered)):
            if ts[i] <= ts[i - 1] or ordered[i].knot_idx <= ordered[i - 1].knot_idx:
                raise ValueError(f"CURVE_KNOT_INVALID: layer {layer_id!r} non-increasing knotDate/knotIdx")
        rs = [k.zero_rate for k in ordered]
        if t <= ts[0]:
            sum_i += rs[0] * t
        elif t >= ts[-1]:
            kl = ordered[-1]
            if kl.interp_method == "QUAD_LOCAL":
                # flat forward at the last chord's slope (a layer of one knot: at its zero rate)
                n = len(ts)
                slope = rs[-1] if n == 1 else (rs[-1] * ts[-1] - rs[-2] * ts[-2]) / (ts[-1] - ts[-2])
                sum_i += rs[-1] * ts[-1] + slope * (t - ts[-1])
            else:
                sum_i += kl.zero_rate * t
        else:
            for i in range(len(ts) - 1):
                if ts[i] <= t < ts[i + 1]:
                    k0 = ordered[i]
                    t0, t1 = ts[i], ts[i + 1]
                    r0, r1 = rs[i], rs[i + 1]
                    tau = t - t0
                    w = tau / (t1 - t0)
                    if k0.interp_method == "QUAD_LOCAL":
                        # starts at the slope of the chord to the left (the first segment: at its zero rate), meets r1 * t1
                        slope = r0 if i == 0 else (r0 * t0 - rs[i - 1] * ts[i - 1]) / (t0 - ts[i - 1])
                        curv = (r1 * t1 - r0 * t0 - slope * (t1 - t0)) / ((t1 - t0) ** 2)
                        sum_i += r0 * t0 + tau * (slope + tau * curv)
                    elif k0.interp_method == "LOG_LINEAR_DF":
                        sum_i += r0 * t0 + w * (r1 * t1 - r0 * t0)
                    elif k0.interp_method == "LINEAR_ZERO":
                        sum_i += (r0 + w * (r1 - r0)) * t
                    elif k0.interp_method == "LINEAR_DF":
                        df0 = math.exp(-r0 * t0)
                        df1 = math.exp(-r1 * t1)
                        sum_i += -math.log(df0 + w * (df1 - df0))
                    else:
                        raise ValueError(f"Unsupported interp_method {k0.interp_method!r}")
                    break
    return math.exp(-sum_i)


def _fixing_index(cf: CashflowRow) -> str:
    from pricing.market.symbols import normalize_rate_index

    assert cf.rate_index is not None
    return normalize_rate_index(cf.rate_index)


def _term_fixing_known(cf: CashflowRow, val_date: date, val_ts: Any, fix_map: dict, fix_times: dict) -> bool:
    """The fixing rule for a term coupon: before its fixing time, projected; from it, a supplied fixing is used; with
    none supplied it is still projected until the following day, and from then the fixing is missing."""
    if cf.fixing_date is None:
        return cf.obs_start_date < val_date
    fixing_ts, required_ts = fix_times[(_fixing_index(cf), cf.fixing_date)]
    have = (cf.rate_index, cf.fixing_date) in fix_map
    if val_ts >= fixing_ts and have:
        return True
    if val_ts >= required_ts:
        raise ValueError(f"MISSING_FIXING: {(cf.rate_index, cf.fixing_date)!r} is required and absent")
    return False


def _obs_realised(cf: CashflowRow, o: OisObsRow, val_ts: Any, fix_map: dict, fix_times: dict) -> bool:
    """A daily observation is realised from its fixing time, once its fixing is supplied."""
    return val_ts >= fix_times[(_fixing_index(cf), o.fixing_date)][0] and (cf.rate_index, o.fixing_date) in fix_map


def oracle_cashflow_pvs(
    cashflows: Sequence[CashflowRow],
    market: MarketData,
    *,
    ois_obs: Sequence[OisObsRow] = (),
) -> dict[tuple[str, str, str, str, str], float]:
    market = _own_markets(market)
    """Independent plain-Python valuation matching ``pricing::cashflowPvs()``."""
    disc_map: dict[tuple[str, str, str], str] = {}
    for db in market.discount_bindings:
        key = (db.model_id, db.ccy, db.csa)
        if key in disc_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_DISCOUNT_BINDING {key!r}")
        disc_map[key] = db.discount_curve_id

    idx_map: dict[tuple[str, str], str] = {}
    for ib in market.index_bindings:
        key = (ib.model_id, ib.rate_index)
        if key in idx_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_INDEX_BINDING {key!r}")
        idx_map[key] = ib.proj_curve_id

    fix_map: dict[tuple[str, date], float] = {}
    for f in market.fixings:
        key = (f.rate_index, f.fixing_date)
        if key in fix_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MD_FIXING {key!r}")
        fix_map[key] = f.fixing_rate

    seen_scen: set[str] = set()
    for s in market.scenarios:
        if s.scenario_id in seen_scen:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_SCENARIO {s.scenario_id!r}")
        seen_scen.add(s.scenario_id)

    seen_knots: set[tuple[str, str, str, str, int]] = set()
    curves_by_key: dict[tuple[str, str, str], list[CurveKnot]] = defaultdict(list)
    for k in market.curve_knots:
        kk = (k.model_id, k.scenario_id, k.curve_id, k.layer_id, k.knot_idx)
        if kk in seen_knots:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_CURVE_KNOT {kk!r}")
        seen_knots.add(kk)
        curves_by_key[(k.model_id, k.scenario_id, k.curve_id)].append(k)

    conv_map: dict[tuple[str, str, str, date, date], float] = {}
    for ca in market.convexity_adjustments:
        ck = (ca.model_id, ca.scenario_id, ca.rate_index, ca.start_date, ca.end_date)
        if ck in conv_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_CONVEXITY_ADJ {ck!r}")
        conv_map[ck] = ca.adj

    seen_cfs: set[tuple[str, str, int]] = set()
    for cf in cashflows:
        ck = (cf.trade_id, cf.leg_id, cf.cf_idx)
        if ck in seen_cfs:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_CASHFLOW {ck!r}")
        seen_cfs.add(ck)

    seen_obs: set[tuple[str, str, int, int]] = set()
    obs_by_cf: dict[tuple[str, str, int], list[OisObsRow]] = defaultdict(list)
    for o in ois_obs:
        ok = (o.trade_id, o.leg_id, o.cf_idx, o.obs_idx)
        if ok in seen_obs:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_OIS_OBS {ok!r}")
        seen_obs.add(ok)
        obs_by_cf[(o.trade_id, o.leg_id, o.cf_idx)].append(o)

    from pricing.market.fixing_times import fixing_time_rows

    fix_times = {
        (t.rate_index, t.fixing_date): (t.fixing_ts, t.fixing_required_ts)
        for t in fixing_time_rows(cashflows, ois_obs, market.fixing_times)
    }
    models = sorted({b.model_id for b in market.discount_bindings})
    out: dict[tuple[str, str, str, str, str], float] = defaultdict(float)

    for model_id in models:
        for scen in market.scenarios:
            val_date = scen.valuation_date
            for cf in cashflows:
                if cf.pay_date <= val_date:
                    continue
                d_curve_id = disc_map[(model_id, cf.ccy, cf.csa)]
                d_knots = curves_by_key[(model_id, scen.scenario_id, d_curve_id)]
                df_pay = oracle_discount_factor(d_knots, val_date, cf.pay_date)

                if cf.coupon_type == "FIXED":
                    rate = cf.fixed_rate
                elif cf.coupon_type == "TERM_INDEX":
                    assert cf.rate_index is not None and cf.obs_start_date is not None
                    assert cf.obs_end_date is not None and cf.obs_dcf is not None
                    is_seasoned = _term_fixing_known(cf, val_date, scen.valuation_ts, fix_map, fix_times)
                    if is_seasoned:
                        assert cf.fixing_date is not None
                        rate = fix_map[(cf.rate_index, cf.fixing_date)] + cf.spread
                    else:
                        if cf.obs_start_date < val_date or cf.obs_end_date < val_date:
                            raise ValueError(
                                f"INVALID_CASHFLOW: unseasoned TERM_INDEX coupon {cf.trade_id}/{cf.cf_idx} "
                                f"has observation date before valuationDate={val_date}"
                            )
                        p_curve_id = idx_map[(model_id, cf.rate_index)]
                        p_knots = curves_by_key[(model_id, scen.scenario_id, p_curve_id)]
                        df_s = oracle_discount_factor(p_knots, val_date, cf.obs_start_date)
                        df_e = oracle_discount_factor(p_knots, val_date, cf.obs_end_date)
                        rate = ((df_s / df_e) - 1.0) / cf.obs_dcf + cf.spread
                elif cf.coupon_type in ("OIS_COMPOUNDED", "OIS_FUTURE"):
                    assert cf.rate_index is not None and cf.obs_start_date is not None
                    assert cf.obs_end_date is not None and cf.obs_dcf is not None
                    p_curve_id = idx_map[(model_id, cf.rate_index)]
                    p_knots = curves_by_key[(model_id, scen.scenario_id, p_curve_id)]
                    rows = sorted(
                        obs_by_cf[(cf.trade_id, cf.leg_id, cf.cf_idx)],
                        key=lambda o: (o.accrual_start_date, o.obs_idx),
                    )
                    hist = [o for o in rows if _obs_realised(cf, o, scen.valuation_ts, fix_map, fix_times)]
                    if cf.obs_start_date < val_date and not rows:
                        raise ValueError("MISSING_FIXING: started OIS coupon has no PR_OIS_OBS rows")
                    realized = 1.0
                    stub_start = cf.obs_start_date
                    if rows:
                        # the same rule as Pure: any rows means the whole schedule, contiguous, realised rows a prefix
                        if rows[0].accrual_start_date != cf.obs_start_date:
                            raise ValueError("MISSING_FIXING: OIS observation schedule does not start at obsStartDate")
                        prev_end = rows[0].accrual_start_date
                        for o in rows:
                            if o.accrual_start_date != prev_end:
                                raise ValueError("MISSING_FIXING: gap in PR_OIS_OBS accrual intervals")
                            prev_end = o.accrual_end_date
                        if prev_end != cf.obs_end_date:
                            raise ValueError("MISSING_FIXING: OIS observation schedule does not end at obsEndDate")
                        unrealized = [o for o in rows if o not in hist]
                        if hist and unrealized and hist[-1].accrual_end_date != unrealized[0].accrual_start_date:
                            raise ValueError("MISSING_FIXING: realized PR_OIS_OBS rows are not a prefix of the schedule")
                        for o in unrealized:
                            if scen.valuation_ts >= fix_times[(_fixing_index(cf), o.fixing_date)][1]:
                                raise ValueError(f"MISSING_FIXING: {(cf.rate_index, o.fixing_date)!r} is required and absent")
                        for o in hist:
                            if (cf.rate_index, o.fixing_date) not in fix_map:
                                raise ValueError(f"MISSING_FIXING: {(cf.rate_index, o.fixing_date)!r}")
                            realized *= 1.0 + fix_map[(cf.rate_index, o.fixing_date)] * o.weight_dcf
                        if hist:
                            stub_start = hist[-1].accrual_end_date
                    if stub_start < cf.obs_end_date:
                        # days accrued but not yet published are projected over as many days from the valuation date
                        gap = 1.0
                        if stub_start < val_date:
                            gap_days = (min(cf.obs_end_date, val_date) - stub_start).days
                            gap = 1.0 / oracle_discount_factor(p_knots, val_date, val_date + timedelta(days=gap_days))
                        if stub_start > val_date:
                            ahead = oracle_discount_factor(p_knots, val_date, stub_start) / oracle_discount_factor(p_knots, val_date, cf.obs_end_date)
                        elif cf.obs_end_date > val_date:
                            ahead = 1.0 / oracle_discount_factor(p_knots, val_date, cf.obs_end_date)
                        else:
                            ahead = 1.0
                        proj = gap * ahead
                    else:
                        proj = 1.0
                    rate = ((realized * proj) - 1.0) / cf.obs_dcf + cf.spread
                    if cf.coupon_type == "OIS_FUTURE":
                        conv_key = (model_id, scen.scenario_id, cf.rate_index, cf.obs_start_date, cf.obs_end_date)
                        if conv_key not in conv_map:
                            raise ValueError(f"MISSING_CONVEXITY_ADJ: {conv_key!r}")
                        conv_adj = conv_map[conv_key]
                        if not math.isfinite(conv_adj):
                            raise ValueError(f"MISSING_CONVEXITY_ADJ: non-finite {conv_adj!r}")
                        pv = cf.notional * (cf.fixed_rate - (rate + conv_adj)) * cf.dcf * cf.pay_receive
                        out[(model_id, scen.scenario_id, cf.trade_id, cf.ccy, cf.csa)] += pv
                        continue
                elif cf.coupon_type == "FRA":
                    if cf.pay_date != cf.accrual_start_date:
                        raise ValueError(
                            f"INVALID_CASHFLOW: FRA {cf.trade_id}/{cf.cf_idx} pay_date={cf.pay_date} "
                            f"!= accrual_start_date={cf.accrual_start_date}"
                        )
                    assert cf.rate_index is not None and cf.obs_start_date is not None
                    assert cf.obs_end_date is not None and cf.obs_dcf is not None
                    is_seasoned = _term_fixing_known(cf, val_date, scen.valuation_ts, fix_map, fix_times)
                    if is_seasoned:
                        assert cf.fixing_date is not None
                        l_rate = fix_map[(cf.rate_index, cf.fixing_date)] + cf.spread
                    else:
                        if cf.obs_start_date < val_date or cf.obs_end_date < val_date:
                            raise ValueError(
                                f"INVALID_CASHFLOW: unseasoned FRA coupon {cf.trade_id}/{cf.cf_idx} "
                                f"has observation date before valuationDate={val_date}"
                            )
                        p_curve_id = idx_map[(model_id, cf.rate_index)]
                        p_knots = curves_by_key[(model_id, scen.scenario_id, p_curve_id)]
                        df_s = oracle_discount_factor(p_knots, val_date, cf.obs_start_date)
                        df_e = oracle_discount_factor(p_knots, val_date, cf.obs_end_date)
                        l_rate = ((df_s / df_e) - 1.0) / cf.obs_dcf + cf.spread
                    pv = (
                        cf.notional
                        * ((l_rate - cf.fixed_rate) * cf.dcf / (1.0 + l_rate * cf.dcf))
                        * cf.pay_receive
                        * df_pay
                    )
                    out[(model_id, scen.scenario_id, cf.trade_id, cf.ccy, cf.csa)] += pv
                    continue
                elif cf.coupon_type == "NOTIONAL_EXCHANGE":
                    pv = cf.notional * cf.pay_receive * df_pay
                    out[(model_id, scen.scenario_id, cf.trade_id, cf.ccy, cf.csa)] += pv
                    continue
                else:
                    raise ValueError(f"Unsupported coupon_type {cf.coupon_type!r}")

                pv = cf.notional * rate * cf.dcf * cf.pay_receive * df_pay
                out[(model_id, scen.scenario_id, cf.trade_id, cf.ccy, cf.csa)] += pv

    return dict(out)


def oracle_trade_pvs_in_ccy(
    cashflows: Sequence[CashflowRow],
    market: MarketData,
    reporting_ccy: str,
    *,
    ois_obs: Sequence[OisObsRow] = (),
) -> dict[tuple[str, str, str, str], float]:
    """Independent plain-Python valuation matching ``pricing::tradePvsInCcy(reportingCcy)``."""
    rep = reporting_ccy.strip().upper()
    by_ccy = oracle_cashflow_pvs(cashflows, market, ois_obs=ois_obs)
    fx_map: dict[tuple[str, str, str], float] = {}
    for f in market.fx_todays:
        fk = (f.model_id, f.scenario_id, f.ccy)
        if fk in fx_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_FX_TODAY {fk!r}")
        fx_map[fk] = f.today_value
    out: dict[tuple[str, str, str, str], float] = defaultdict(float)
    for (m, sc, tid, ccy, csa), npv in by_ccy.items():
        if ccy == rep:
            mult = 1.0
        else:
            if (m, sc, ccy) not in fx_map or (m, sc, rep) not in fx_map:
                raise ValueError(f"MISSING_FX_TODAY: {(m, sc, ccy, rep)!r}")
            mult = fx_map[(m, sc, ccy)] / fx_map[(m, sc, rep)]
            if not math.isfinite(mult) or mult <= 0.0:
                raise ValueError(f"MISSING_FX_TODAY: non-positive/non-finite FX spot {mult!r}")
        out[(m, sc, tid, csa)] += npv * mult
    return dict(out)


def oracle_eval_vol_clock(
    knots: Sequence[VolClockKnotRow],
    val_ts: datetime,
    target_ts: datetime,
) -> float:
    """Evaluate additive ``MM_VOL_CLOCK_KNOT`` variance time ``W(val_ts -> target_ts)`` matching Pure SQL."""
    v_ts = to_utc_datetime(val_ts)
    t_ts = to_utc_datetime(target_ts)
    if not knots:
        raise ValueError("MISSING_VOL_CLOCK: no MM_VOL_CLOCK_KNOT rows for this surface, model and scenario")
    by_layer: dict[str, list[VolClockKnotRow]] = {}
    for k in knots:
        by_layer.setdefault(k.layer_id, []).append(k)
    total = 0.0
    for lid, ks in sorted(by_layer.items()):
        ks.sort(key=lambda r: (r.knot_ts, r.knot_idx))
        for i in range(len(ks) - 1):
            if ks[i + 1].knot_ts <= ks[i].knot_ts or ks[i + 1].cum_eff_years < ks[i].cum_eff_years:
                raise ValueError(f"VOL_SURFACE_INVALID: Non-monotone MM_VOL_CLOCK_KNOT on layer {lid!r}")
        # the clock is absolute: a layer must have started by val_ts, and W is its cumulative time at the target less
        # its cumulative time at val_ts
        if ks[0].knot_ts > v_ts:
            raise ValueError(
                f"VOL_SURFACE_INVALID: MM_VOL_CLOCK_KNOT layer {lid!r} starts after val_ts: {ks[0].knot_ts} > {v_ts}"
            )

        def cumulative(at: datetime, ks: list[VolClockKnotRow] = ks) -> float:
            chosen = ks[-1]
            for i in range(len(ks) - 1):
                if ks[i].knot_ts <= at < ks[i + 1].knot_ts:
                    chosen = ks[i]
                    break
            return chosen.cum_eff_years + chosen.slope_per_year * (at - chosen.knot_ts).total_seconds() / (365.0 * 86400.0)

        total += cumulative(max(t_ts, ks[0].knot_ts)) - cumulative(v_ts)
    return total


def _interp_vol_grid(
    points: Sequence[VolPointRow],
    clock_knots: Sequence[VolClockKnotRow],
    val_ts: datetime,
    expiry_ts: datetime,
    tenor_months: int,
) -> tuple[float, float, float]:
    """Interpolate ``(eff_expiry_t, vol, shift)`` matching ``pricing::volPointInterpolate``."""
    if not points:
        raise ValueError("MISSING_VOL_SURFACE: Empty MM_VOL_POINT surface")
    expiries = sorted({p.expiry_ts for p in points})
    tenors = sorted({p.tenor_months for p in points})
    if any(e <= val_ts for e in expiries):
        raise ValueError("VOL_SURFACE_INVALID: vol point expiry_ts <= valuation_ts")
    if tenor_months < 1:
        raise ValueError("VOL_SURFACE_INVALID: tenor_months < 1")
    grid: dict[tuple[datetime, int], VolPointRow] = {}
    shifts: set[float] = set()
    for p in points:
        if (p.expiry_ts, p.tenor_months) in grid:
            raise ValueError("VOL_SURFACE_INVALID: duplicate (expiry_ts, tenor_months) point")
        grid[(p.expiry_ts, p.tenor_months)] = p
        shifts.add(p.shift)
    if len(grid) != len(expiries) * len(tenors) or len(shifts) != 1:
        raise ValueError("VOL_SURFACE_INVALID: non-rectangular grid or non-constant shift across vol surface")
    shift = next(iter(shifts))
    w_grid = {e: oracle_eval_vol_clock(clock_knots, val_ts, e) for e in expiries}
    if any(w <= 0.0 for w in w_grid.values()):
        raise ValueError("VOL_SURFACE_INVALID: non-positive effective time on vol surface grid")
    eff_t = oracle_eval_vol_clock(clock_knots, val_ts, expiry_ts)
    if eff_t <= 0.0:
        raise ValueError("VOL_DOMAIN_INVALID: eff_expiry_t <= 0")

    def _interp_tenor_at(exp_ts: datetime) -> float:
        if tenor_months <= tenors[0]:
            return grid[(exp_ts, tenors[0])].vol
        if tenor_months >= tenors[-1]:
            return grid[(exp_ts, tenors[-1])].vol
        for j in range(len(tenors) - 1):
            t0, t1 = tenors[j], tenors[j + 1]
            if t0 <= tenor_months < t1:
                alpha = (tenor_months - t0) / (t1 - t0)
                v0 = grid[(exp_ts, t0)].vol
                v1 = grid[(exp_ts, t1)].vol
                return v0 + alpha * (v1 - v0)
        raise AssertionError("unreachable")

    if expiry_ts <= expiries[0]:
        return eff_t, _interp_tenor_at(expiries[0]), shift
    if expiry_ts >= expiries[-1]:
        return eff_t, _interp_tenor_at(expiries[-1]), shift
    for i in range(len(expiries) - 1):
        e0, e1 = expiries[i], expiries[i + 1]
        if e0 <= expiry_ts < e1:
            vol0 = _interp_tenor_at(e0)
            vol1 = _interp_tenor_at(e1)
            vol = total_variance_interp_vol(eff_t, w_grid[e0], w_grid[e1], vol0, vol1)
            return eff_t, vol, shift
    raise AssertionError("unreachable")


def _interp_sabr_grid(
    points: Sequence[SabrPointRow],
    clock_knots: Sequence[VolClockKnotRow],
    val_ts: datetime,
    expiry_ts: datetime,
    tenor_months: int,
) -> tuple[float, float, float, float, float]:
    """Interpolate ``(eff_expiry_t, alpha, beta, rho, nu)`` matching ``pricing::sabrParamInterpolate``."""
    if not points:
        raise ValueError("MISSING_VOL_SURFACE: Empty MM_SABR_POINT surface")
    expiries = sorted({p.expiry_ts for p in points})
    tenors = sorted({p.tenor_months for p in points})
    if any(e <= val_ts for e in expiries):
        raise ValueError("VOL_SURFACE_INVALID: SABR point expiry_ts <= valuation_ts")
    if tenor_months < 1:
        raise ValueError("VOL_SURFACE_INVALID: tenor_months < 1")
    grid: dict[tuple[datetime, int], SabrPointRow] = {}
    betas: set[float] = set()
    for p in points:
        if (p.expiry_ts, p.tenor_months) in grid:
            raise ValueError("VOL_SURFACE_INVALID: duplicate (expiry_ts, tenor_months) SABR point")
        grid[(p.expiry_ts, p.tenor_months)] = p
        betas.add(p.beta)
    if len(grid) != len(expiries) * len(tenors) or len(betas) != 1:
        raise ValueError("VOL_SURFACE_INVALID: non-rectangular SABR grid or non-uniform beta")
    beta = next(iter(betas))
    eff_t = oracle_eval_vol_clock(clock_knots, val_ts, expiry_ts)
    if eff_t <= 0.0:
        raise ValueError("VOL_DOMAIN_INVALID: eff_expiry_t <= 0")

    if expiry_ts <= expiries[0]:
        i0, i1, we = 0, 0, 0.0
    elif expiry_ts >= expiries[-1]:
        i0, i1, we = len(expiries) - 1, len(expiries) - 1, 0.0
    else:
        i0, i1, we = 0, 0, 0.0
        for i in range(len(expiries) - 1):
            if expiries[i] <= expiry_ts < expiries[i + 1]:
                i0, i1 = i, i + 1
                we = (expiry_ts - expiries[i]).total_seconds() / (expiries[i + 1] - expiries[i]).total_seconds()
                break

    if tenor_months <= tenors[0]:
        j0, j1, wt = 0, 0, 0.0
    elif tenor_months >= tenors[-1]:
        j0, j1, wt = len(tenors) - 1, len(tenors) - 1, 0.0
    else:
        j0, j1, wt = 0, 0, 0.0
        for j in range(len(tenors) - 1):
            if tenors[j] <= tenor_months < tenors[j + 1]:
                j0, j1 = j, j + 1
                wt = (tenor_months - tenors[j]) / (tenors[j + 1] - tenors[j])
                break

    p00 = grid[(expiries[i0], tenors[j0])]
    p01 = grid[(expiries[i0], tenors[j1])]
    p10 = grid[(expiries[i1], tenors[j0])]
    p11 = grid[(expiries[i1], tenors[j1])]

    def _bilerp(attr: str) -> float:
        v0 = getattr(p00, attr) + wt * (getattr(p01, attr) - getattr(p00, attr))
        v1 = getattr(p10, attr) + wt * (getattr(p11, attr) - getattr(p10, attr))
        return v0 * (1.0 - we) + v1 * we

    return eff_t, _bilerp("alpha"), beta, _bilerp("rho"), _bilerp("nu")


def oracle_swaption_pvs(
    swaptions: Sequence[SwaptionRow],
    swaption_legs: Sequence[SwaptionLegRow],
    market: MarketData,
) -> dict[tuple[str, str, str, str, str], float]:
    market = _own_markets(market)
    """Independent plain-Python European swaption valuation matching ``pricing::swaptionPvs()``."""
    scen_ids = {s.scenario_id for s in market.scenarios}
    if len(scen_ids) != len(market.scenarios):
        raise ValueError("DUPLICATE_KEY: duplicate PR_SCENARIO.SCENARIO_ID")
    model_ids = sorted(
        {k.model_id for k in market.curve_knots}
        | {b.model_id for b in market.discount_bindings}
        | {b.model_id for b in market.index_bindings}
    )
    if not model_ids and swaptions and market.scenarios:
        raise ValueError("MISSING_DISCOUNT_BINDING: no models defined in market data")

    disc_map: dict[tuple[str, str, str], str] = {}
    for b in market.discount_bindings:
        k = (b.model_id, b.ccy, b.csa)
        if k in disc_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_DISCOUNT_BINDING {k!r}")
        disc_map[k] = b.discount_curve_id

    idx_map: dict[tuple[str, str], str] = {}
    for b in market.index_bindings:
        k = (b.model_id, b.rate_index)
        if k in idx_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_INDEX_BINDING {k!r}")
        idx_map[k] = b.proj_curve_id

    vb_map: dict[tuple[str, str, str], tuple[str, str]] = {}
    for b in market.vol_bindings:
        k = (b.model_id, b.ccy, b.rate_index)
        if k in vb_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_VOL_BINDING {k!r}")
        vb_map[k] = (b.vol_model, b.vol_surface_id)

    curves_by_key: dict[tuple[str, str, str], list[CurveKnot]] = defaultdict(list)
    seen_knots: set[tuple[str, str, str, str, int]] = set()
    for ck in market.curve_knots:
        pk = (ck.model_id, ck.scenario_id, ck.curve_id, ck.layer_id, ck.knot_idx)
        if pk in seen_knots:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_CURVE_KNOT {pk!r}")
        seen_knots.add(pk)
        curves_by_key[(ck.model_id, ck.scenario_id, ck.curve_id)].append(ck)

    vp_by_key: dict[tuple[str, str, str], list[VolPointRow]] = defaultdict(list)
    seen_vp: set[tuple[str, str, str, int]] = set()
    for vp in market.vol_points:
        pk = (vp.model_id, vp.scenario_id, vp.vol_surface_id, vp.point_idx)
        if pk in seen_vp:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_VOL_POINT {pk!r}")
        seen_vp.add(pk)
        vp_by_key[(vp.model_id, vp.scenario_id, vp.vol_surface_id)].append(vp)

    sp_by_key: dict[tuple[str, str, str], list[SabrPointRow]] = defaultdict(list)
    seen_sp: set[tuple[str, str, str, int]] = set()
    for sp in market.sabr_points:
        pk = (sp.model_id, sp.scenario_id, sp.vol_surface_id, sp.point_idx)
        if pk in seen_sp:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_SABR_POINT {pk!r}")
        seen_sp.add(pk)
        sp_by_key[(sp.model_id, sp.scenario_id, sp.vol_surface_id)].append(sp)

    vk_by_key: dict[tuple[str, str, str], list[VolClockKnotRow]] = defaultdict(list)
    seen_vk: set[tuple[str, str, str, str, int]] = set()
    for vk in market.vol_clock_knots:
        pk = (vk.model_id, vk.scenario_id, vk.vol_surface_id, vk.layer_id, vk.knot_idx)
        if pk in seen_vk:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_VOL_CLOCK_KNOT {pk!r}")
        seen_vk.add(pk)
        vk_by_key[(vk.model_id, vk.scenario_id, vk.vol_surface_id)].append(vk)

    legs_by_trade: dict[str, list[SwaptionLegRow]] = defaultdict(list)
    seen_legs: set[tuple[str, str, int]] = set()
    for leg in swaption_legs:
        pk = (leg.trade_id, leg.leg_id, leg.cf_idx)
        if pk in seen_legs:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_SWAPTION_LEG {pk!r}")
        seen_legs.add(pk)
        legs_by_trade[leg.trade_id].append(leg)

    seen_swps: set[str] = set()
    out: dict[tuple[str, str, str, str, str], float] = {}
    for model_id in model_ids:
        for scen in market.scenarios:
            val_date = scen.valuation_date
            val_ts = (
                scen.valuation_ts
                if scen.valuation_ts is not None
                else datetime(val_date.year, val_date.month, val_date.day, 0, 0, 0)
            )
            for swp in swaptions:
                pass  # checked outside loops below
            for swp in swaptions:
                if swp.trade_id not in seen_swps:
                    seen_swps.add(swp.trade_id)
                if not (swp.settle_date > val_date or (swp.settle_date == val_date and swp.expiry_ts.date() == val_date)):
                    # settled: gone from the query, unless it expired with no decision seen, which is refused by name
                    seen = swp.exercise_ts is not None and swp.exercise_ts <= val_ts
                    if swp.expiry_ts <= val_ts and not seen:
                        raise ValueError(f"MISSING_EXERCISE_DECISION: {swp.trade_id!r}")
                    continue
                if (model_id, swp.ccy, swp.csa) not in disc_map:
                    raise ValueError(f"MISSING_DISCOUNT_BINDING: {(model_id, swp.ccy, swp.csa)!r}")
                if (model_id, swp.rate_index) not in idx_map:
                    raise ValueError(f"MISSING_INDEX_BINDING: {(model_id, swp.rate_index)!r}")
                d_curve = disc_map[(model_id, swp.ccy, swp.csa)]
                p_curve = idx_map[(model_id, swp.rate_index)]
                d_knots = curves_by_key[(model_id, scen.scenario_id, d_curve)]
                p_knots = curves_by_key[(model_id, scen.scenario_id, p_curve)]
                legs = legs_by_trade.get(swp.trade_id, [])
                if swp.expiry_ts.date() > swp.settle_date or swp.settle_date < val_date:
                    raise ValueError(f"INVALID_SWAPTION: {swp.trade_id!r}")
                fixed_cnt = sum(1 for lg in legs if lg.coupon_type == "FIXED")
                float_cnt = sum(1 for lg in legs if lg.coupon_type in ("TERM_INDEX", "OIS_COMPOUNDED"))
                if fixed_cnt < 1 or float_cnt < 1 or fixed_cnt != swp.n_periods:
                    raise ValueError(f"INVALID_SWAPTION: {swp.trade_id!r} leg counts invalid")
                phys_ann = 0.0
                float_pv = 0.0
                for lg in legs:
                    if lg.pay_date <= val_date or lg.accrual_end_date < lg.accrual_start_date or lg.dcf <= 0.0:
                        raise ValueError(f"INVALID_SWAPTION: invalid leg row on {swp.trade_id!r}")
                    df_pay = oracle_discount_factor(d_knots, val_date, lg.pay_date)
                    if lg.coupon_type == "FIXED":
                        if lg.ccy != swp.ccy or lg.csa != swp.csa or abs(lg.fixed_rate - swp.strike) > 1e-12:
                            raise ValueError(f"INVALID_SWAPTION: mismatched fixed leg on {swp.trade_id!r}")
                        phys_ann += lg.dcf * df_pay
                    elif lg.coupon_type in ("TERM_INDEX", "OIS_COMPOUNDED"):
                        if (
                            lg.obs_start_date is None
                            or lg.obs_end_date is None
                            or lg.obs_dcf is None
                            or lg.obs_start_date < val_date
                            or lg.obs_end_date <= lg.obs_start_date
                            or lg.obs_dcf <= 0.0
                            or lg.rate_index != swp.rate_index
                        ):
                            raise ValueError(f"INVALID_SWAPTION: invalid float leg on {swp.trade_id!r}")
                        df_s = oracle_discount_factor(p_knots, val_date, lg.obs_start_date)
                        df_e = oracle_discount_factor(p_knots, val_date, lg.obs_end_date)
                        proj_rate = ((df_s / df_e) - 1.0) / lg.obs_dcf + lg.spread
                        float_pv += lg.dcf * proj_rate * df_pay
                    else:
                        raise ValueError(f"INVALID_SWAPTION: unsupported coupon_type {lg.coupon_type!r}")
                if phys_ann <= 0.0:
                    raise ValueError(f"INVALID_SWAPTION: non-positive physical annuity on {swp.trade_id!r}")
                fwd_rate = float_pv / phys_ann
                if swp.settlement_type == "CASH":
                    if swp.swap_tenor_months * swp.cash_freq != swp.n_periods * 12:
                        raise ValueError(f"INVALID_SWAPTION: cash settlement period mismatch on {swp.trade_id!r}")
                    df_settle = oracle_discount_factor(d_knots, val_date, swp.settle_date)
                    annuity = df_settle * cash_settled_annuity(fwd_rate, swp.n_periods, swp.cash_freq)
                else:
                    annuity = phys_ann

                past_exp = swp.expiry_ts <= val_ts
                # a decision is an event with its time: seen from that time on
                decision = swp.exercise_decision if (swp.exercise_ts is not None and swp.exercise_ts <= val_ts) else None
                if not past_exp and decision is not None:
                    raise ValueError(f"PREMATURE_EXERCISE_DECISION: exercise_decision on live swaption {swp.trade_id!r}")
                if past_exp and decision is None:
                    raise ValueError(f"MISSING_EXERCISE_DECISION: {swp.trade_id!r}")

                if past_exp:
                    if decision == "EXPIRED":
                        pv = 0.0
                    elif swp.settlement_type == "PHYSICAL":
                        omega = 1.0 if swp.is_payer else -1.0
                        pv = swp.pay_receive * swp.notional * phys_ann * omega * (fwd_rate - swp.strike)
                    elif swp.settlement_rate is not None:
                        # cash-settled at the rate fixed at expiry: the cash annuity at that rate, paid on the settle date
                        omega = 1.0 if swp.is_payer else -1.0
                        df_settle = oracle_discount_factor(d_knots, val_date, swp.settle_date)
                        cash_ann = cash_settled_annuity(swp.settlement_rate, swp.n_periods, swp.cash_freq)
                        pv = swp.pay_receive * swp.notional * df_settle * cash_ann * omega * (swp.settlement_rate - swp.strike)
                    else:
                        # the same refusal as Pure: a cash settlement is fixed at expiry; with no rate recorded it has no value
                        raise ValueError(f"MISSING_SETTLEMENT_RATE: exercised cash-settled swaption {swp.trade_id!r}")
                    out[(model_id, scen.scenario_id, swp.trade_id, swp.ccy, swp.csa)] = pv
                    continue

                if (model_id, swp.ccy, swp.rate_index) not in vb_map:
                    raise ValueError(f"MISSING_VOL_BINDING: {(model_id, swp.ccy, swp.rate_index)!r}")
                vol_model, surf_id = vb_map[(model_id, swp.ccy, swp.rate_index)]
                ck_pts = vk_by_key.get((model_id, scen.scenario_id, surf_id), [])
                if vol_model == "SABR":
                    sabr_pts = sp_by_key.get((model_id, scen.scenario_id, surf_id), [])
                    if not sabr_pts:
                        raise ValueError(f"MISSING_VOL_SURFACE: {(model_id, scen.scenario_id, surf_id)!r}")
                    eff_t, alpha, beta, rho, nu = _interp_sabr_grid(
                        sabr_pts, ck_pts, val_ts, swp.expiry_ts, swp.swap_tenor_months
                    )
                    try:
                        nvol = sabr_normal_vol(fwd_rate, swp.strike, eff_t, alpha, beta, rho, nu)
                    except ValueError as exc:
                        raise ValueError(f"VOL_DOMAIN_INVALID: {exc}") from exc
                    pv = bachelier_swaption_pv(
                        annuity, fwd_rate, swp.strike, eff_t, nvol,
                        notional=swp.notional, is_payer=swp.is_payer, pay_receive=swp.pay_receive,
                    )
                    out[(model_id, scen.scenario_id, swp.trade_id, swp.ccy, swp.csa)] = pv
                    continue
                surf_pts = vp_by_key.get((model_id, scen.scenario_id, surf_id), [])
                if not surf_pts:
                    raise ValueError(f"MISSING_VOL_SURFACE: {(model_id, scen.scenario_id, surf_id)!r}")
                eff_t, vol, shift = _interp_vol_grid(surf_pts, ck_pts, val_ts, swp.expiry_ts, swp.swap_tenor_months)
                if vol_model == "NORMAL":
                    if shift != 0.0:
                        raise ValueError(f"VOL_DOMAIN_INVALID: NORMAL model requires shift=0, got {shift}")
                    pv = bachelier_swaption_pv(
                        annuity, fwd_rate, swp.strike, eff_t, vol,
                        notional=swp.notional, is_payer=swp.is_payer, pay_receive=swp.pay_receive,
                    )
                elif vol_model == "SHIFTED_BLACK":
                    if (fwd_rate + shift) <= 1.0e-15 or (swp.strike + shift) <= 1.0e-15:
                        raise ValueError("VOL_DOMAIN_INVALID: shifted forward/strike must be > 0")
                    pv = shifted_black_swaption_pv(
                        annuity, fwd_rate, swp.strike, shift, eff_t, vol,
                        notional=swp.notional, is_payer=swp.is_payer, pay_receive=swp.pay_receive,
                    )
                else:
                    raise ValueError(f"VOL_DOMAIN_INVALID: unsupported vol_model {vol_model!r}")
                out[(model_id, scen.scenario_id, swp.trade_id, swp.ccy, swp.csa)] = pv
    return out


def oracle_swaption_pvs_in_ccy(
    swaptions: Sequence[SwaptionRow],
    swaption_legs: Sequence[SwaptionLegRow],
    market: MarketData,
    reporting_ccy: str,
) -> dict[tuple[str, str, str, str], float]:
    """Independent plain-Python valuation matching ``pricing::swaptionPvsInCcy(reportingCcy)``."""
    rep = reporting_ccy.strip().upper()
    by_ccy = oracle_swaption_pvs(swaptions, swaption_legs, market)
    fx_map: dict[tuple[str, str, str], float] = {}
    for f in market.fx_todays:
        fk = (f.model_id, f.scenario_id, f.ccy)
        if fk in fx_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate MM_FX_TODAY {fk!r}")
        fx_map[fk] = f.today_value
    out: dict[tuple[str, str, str, str], float] = defaultdict(float)
    for (m, sc, tid, ccy, csa), npv in by_ccy.items():
        if ccy == rep:
            mult = 1.0
        else:
            if (m, sc, ccy) not in fx_map or (m, sc, rep) not in fx_map:
                raise ValueError(f"MISSING_FX_TODAY: {(m, sc, ccy, rep)!r}")
            mult = fx_map[(m, sc, ccy)] / fx_map[(m, sc, rep)]
            if not math.isfinite(mult) or mult <= 0.0:
                raise ValueError(f"MISSING_FX_TODAY: non-positive/non-finite FX spot {mult!r}")
        out[(m, sc, tid, csa)] += npv * mult
    return dict(out)
