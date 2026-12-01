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
from datetime import date, timedelta

from pricing.instruments.rows import CashflowRow, OisObsRow
from pricing.market.data import CurveKnot, MarketData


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
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_DISCOUNT_BINDING {key!r}")
        disc_map[key] = db.discount_curve_id

    idx_map: dict[tuple[str, str], str] = {}
    for ib in market.index_bindings:
        key = (ib.model_id, ib.rate_index)
        if key in idx_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_INDEX_BINDING {key!r}")
        idx_map[key] = ib.proj_curve_id

    fix_map: dict[tuple[str, date], float] = {}
    for f in market.fixings:
        key = (f.rate_index, f.fixing_date)
        if key in fix_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_FIXING {key!r}")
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
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_CURVE_KNOT {kk!r}")
        seen_knots.add(kk)
        curves_by_key[(k.model_id, k.scenario_id, k.curve_id)].append(k)

    conv_map: dict[tuple[str, str, str, date, date], float] = {}
    for ca in market.convexity_adjustments:
        ck = (ca.model_id, ca.scenario_id, ca.rate_index, ca.start_date, ca.end_date)
        if ck in conv_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_CONVEXITY_ADJ {ck!r}")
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
    for f in market.fx_spots:
        fk = (f.scenario_id, f.from_ccy, f.to_ccy)
        if fk in fx_map:
            raise ValueError(f"DUPLICATE_KEY: duplicate PR_FX_SPOT {fk!r}")
        fx_map[fk] = f.fx_rate
    out: dict[tuple[str, str, str, str], float] = defaultdict(float)
    for (m, sc, tid, ccy, csa), npv in by_ccy.items():
        if ccy == rep:
            mult = 1.0
        else:
            if (sc, ccy, rep) not in fx_map:
                raise ValueError(f"MISSING_FX_SPOT: {(sc, ccy, rep)!r}")
            mult = fx_map[(sc, ccy, rep)]
            if not math.isfinite(mult) or mult <= 0.0:
                raise ValueError(f"MISSING_FX_SPOT: non-positive/non-finite FX spot {mult!r}")
        out[(m, sc, tid, csa)] += npv * mult
    return dict(out)
