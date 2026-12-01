"""Tests for the layered curve and vol-clock parameter maps, fitted through the calibration engine."""

from __future__ import annotations

import datetime as dt
import math
import unittest

from oracle import oracle_cashflow_pvs, oracle_eval_vol_clock
from pricing import (
    DEFAULT_MODEL_ID,
    CompositeParamMap,
    ConstrainedAlmSsnSolver,
    ConvexityAdjustmentRow,
    CurveKnot,
    DiscountBinding,
    FreeJumpCurveParamMap,
    IndexBinding,
    MarketData,
    MarketFitter,
    MarketPatch,
    OisFutureSpec,
    OisSwapSpec,
    ScenarioRow,
    SectionedCurveParamMap,
    SpreadOverlayCurveParamMap,
    UniformCurveParamMap,
    VolClockEventParamMap,
    VolTimeClock,
    each_scenario,
    expand_ois_future_to_cashflows,
    expand_ois_swap_to_cashflows,
    to_utc_datetime,
)
from pricing.dates.calendars import TableCalendar


class GenericLayeredFittersTest(unittest.TestCase):
    """Verify MarketPatch, CompositeParamMap, FreeJumpCurveParamMap, SpreadOverlay, and VolClockEventParamMap."""

    def setUp(self) -> None:
        usny = TableCalendar("USNY", {}, valid_from_year=2025, valid_to_year=2031)
        self.calendars = {"USNY": usny, "US_SOFR": usny}

    def test_free_jump_curve_param_map_recovers_fomc_hike(self) -> None:
        val_d = dt.date(2026, 1, 2)
        fomc_date = dt.date(2026, 3, 18)
        p_dates = (dt.date(2026, 6, 18), dt.date(2027, 1, 4), dt.date(2028, 1, 3))
        true_rates = (0.040, 0.041, 0.042)
        true_jump = 0.0025

        pm = FreeJumpCurveParamMap(
            "USD_OIS",
            val_d,
            p_dates,
            (fomc_date,),
            jump_names=("FOMC_MAR",),
            interp_method="QUAD_LOCAL",
            initial_rates=(0.038, 0.038, 0.038),
            initial_jumps=(0.0,),
        )
        base_mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_d),),
            curve_knots=(),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", DEFAULT_MODEL_ID),),
            index_bindings=(IndexBinding("USD-SOFR", "USD_OIS", DEFAULT_MODEL_ID),),
        )
        # Generate exact synthetic par rates from the true parameterized market
        true_mkt = pm.build_patch(model_id=DEFAULT_MODEL_ID, scenario_id="BASE", params=true_rates + (true_jump,)).apply_to(base_mkt)
        fut0, _ = expand_ois_future_to_cashflows(
            OisFutureSpec("F0", "USD", 2026, 3, 96.0), calendars=self.calendars
        )
        conv = ConvexityAdjustmentRow("USD-SOFR", fut0[0].obs_start_date, fut0[0].obs_end_date, 0.0001)
        true_mkt = MarketPatch(convexity_adjustments=(conv,)).apply_to(true_mkt)

        swap_quotes_cfs = []
        for idx, mat in enumerate(p_dates):
            c0, _ = expand_ois_swap_to_cashflows(
                OisSwapSpec(f"S{idx}", "USD", val_d, mat, 1_000_000.0, 0.0), calendars=self.calendars, valuation_date=val_d
            )
            c1, _ = expand_ois_swap_to_cashflows(
                OisSwapSpec(f"S{idx}", "USD", val_d, mat, 1_000_000.0, 0.01), calendars=self.calendars, valuation_date=val_d
            )
            pv0 = oracle_cashflow_pvs(c0, true_mkt)[(DEFAULT_MODEL_ID, "BASE", f"S{idx}", "USD", "USD")]
            pv1 = oracle_cashflow_pvs(c1, true_mkt)[(DEFAULT_MODEL_ID, "BASE", f"S{idx}", "USD", "USD")]
            par_k = 0.01 * pv0 / (pv0 - pv1)
            ck, _ = expand_ois_swap_to_cashflows(
                OisSwapSpec(f"S{idx}", "USD", val_d, mat, 1_000_000.0, par_k), calendars=self.calendars, valuation_date=val_d
            )
            swap_quotes_cfs.extend(ck)

        # Futures price from true_mkt (fixed_rate = (100 - Q) / 100)
        fut_zero, _ = expand_ois_future_to_cashflows(
            OisFutureSpec("F0", "USD", 2026, 3, 100.0), calendars=self.calendars
        )
        pv_f0 = oracle_cashflow_pvs(fut_zero, true_mkt)[(DEFAULT_MODEL_ID, "BASE", "F0", "USD", "USD")]
        fair_fut_price = 100.0 + 100.0 * (pv_f0 / (1_000_000.0 * fut_zero[0].dcf))
        fut_par, _ = expand_ois_future_to_cashflows(
            OisFutureSpec("F0", "USD", 2026, 3, fair_fut_price),
            calendars=self.calendars,
        )
        trade_rows = tuple(swap_quotes_cfs) + tuple(fut_par)
        mkt_with_conv = MarketPatch(convexity_adjustments=(conv,)).apply_to(base_mkt)

        def _res(m: MarketData):
            pvs = oracle_cashflow_pvs(trade_rows, m)
            return [
                pvs[(DEFAULT_MODEL_ID, "BASE", "S0", "USD", "USD")] / 1e6,
                pvs[(DEFAULT_MODEL_ID, "BASE", "S1", "USD", "USD")] / 1e6,
                pvs[(DEFAULT_MODEL_ID, "BASE", "S2", "USD", "USD")] / 1e6,
                pvs[(DEFAULT_MODEL_ID, "BASE", "F0", "USD", "USD")] / 1e6,
            ]

        res = MarketFitter(pm).fit(mkt_with_conv, each_scenario(_res))
        self.assertTrue(res.converged)
        self.assertLess(res.max_abs_residual, 1e-9)
        for got, exp in zip(res.params, true_rates + (true_jump,)):
            self.assertAlmostEqual(got, exp, places=6)

    def test_vol_clock_event_param_map_and_spread_overlay_and_composite(self) -> None:
        val_d = dt.date(2026, 1, 2)
        val_ts = to_utc_datetime(val_d, "NY_1000")
        ev_ts = dt.datetime(2026, 3, 18, 18, 0, 0)
        horizon = dt.datetime(2026, 8, 1, 0, 0, 0)
        base_clk = VolTimeClock(val_d, valuation_cut="NY_1000", weekend_weight=0.5, calendar=self.calendars["USNY"])

        ev_pm = VolClockEventParamMap(
            "USD_SURF",
            base_clk,
            (ev_ts,),
            horizon_ts=horizon,
            event_codes=("FOMC_MAR",),
            initial_weight_days=(0.5,),
        )
        base_mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_d, val_ts),),
            curve_knots=(CurveKnot("USD_OIS", 0, dt.date(2027, 1, 4), 0.04, "LOG_LINEAR_DF", "BASE", DEFAULT_MODEL_ID),),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", DEFAULT_MODEL_ID),),
        )
        # Case 1: interior solution w = 2.0 days -> recovered cleanly with active_mask=(False,)
        target_post = dt.datetime(2026, 4, 15, 14, 0, 0)
        base_w = base_clk.effective_time(target_post, vol_surface_id="USD_SURF")
        target_w = base_w + 2.0 / 365.0

        res_int = MarketFitter(ev_pm).fit(
            base_mkt,
            each_scenario(lambda m: [oracle_eval_vol_clock(m.vol_clock_knots, val_ts, target_post) - target_w]),
        )
        self.assertTrue(res_int.converged)
        self.assertAlmostEqual(res_int.params[0], 2.0, places=6)
        self.assertEqual(res_int.active_mask, (False,))

        # Case 2: negative unconstrained target activates w >= 0 lower bound via ConstrainedAlmSsnSolver
        neg_target_w = base_w - 1.0 / 365.0
        res_bnd = MarketFitter(ev_pm, solver=ConstrainedAlmSsnSolver()).fit(
            base_mkt,
            each_scenario(lambda m: [oracle_eval_vol_clock(m.vol_clock_knots, val_ts, target_post) - neg_target_w]),
        )
        self.assertAlmostEqual(res_bnd.params[0], 0.0, places=7)
        self.assertEqual(res_bnd.active_mask, (True,))

        # SpreadOverlayCurveParamMap + SectionedCurveParamMap + CompositeParamMap
        sec_pm = SectionedCurveParamMap(
            "USD_SEC", val_d, (dt.date(2026, 6, 18), dt.date(2027, 1, 4), dt.date(2028, 1, 3)), dt.date(2027, 1, 4)
        )
        spr_pm = SpreadOverlayCurveParamMap(
            "USD_SPR", val_d, (dt.date(2027, 1, 4),), base_mkt.curve_knots
        )
        comp = CompositeParamMap([UniformCurveParamMap("U", val_d, (dt.date(2027, 1, 4),)), sec_pm, spr_pm, ev_pm])
        patch = comp.build_patch(model_id=DEFAULT_MODEL_ID, scenario_id="BASE", params=comp.initial_guess)
        self.assertEqual(len(patch.vol_clock_knots), len(ev_pm.build_patch(model_id=DEFAULT_MODEL_ID, scenario_id="BASE", params=(0.5,)).vol_clock_knots))
        self.assertGreater(len(patch.curve_knots), 5)


if __name__ == "__main__":
    unittest.main()
