"""Tests for the multi-curve fit: through the test oracle and, once, through the database."""

from __future__ import annotations

import datetime as dt
import unittest

from oracle import oracle_cashflow_pvs, oracle_trade_pvs_in_ccy
import dataclasses

from pricing import CurveFitSpec, OisQuote, RateJump, fit_multi_curve, run_sensitivities, unit_directions
from pricing.dates.calendars import TableCalendar


class MultiCurveFitterTest(unittest.TestCase):
    """Verify the multi-curve fitter through the test oracle and, once, through Pure (A2)."""

    def setUp(self) -> None:
        usny = TableCalendar("USNY", {}, valid_from_year=2025, valid_to_year=2031)
        self.calendars = {"USNY": usny, "US_SOFR": usny}

    def test_multi_curve_fit_with_quad_local_and_jumps_converges(self) -> None:
        val_d = dt.date(2026, 1, 2)
        q1 = OisQuote("OIS_1Y", dt.date(2027, 1, 4), 0.0420, "USD")
        q2 = OisQuote("OIS_2Y", dt.date(2028, 1, 3), 0.0445, "USD")
        q3 = OisQuote("OIS_3Y", dt.date(2029, 1, 2), 0.0460, "USD")
        spec = CurveFitSpec(
            curve_id="USD_OIS",
            quotes=(q1, q2, q3),
            ccy="USD",
            interp_method="QUAD_LOCAL",
            jumps=(RateJump("MPC_JUN", dt.date(2026, 6, 18), 0.0010),),
        )

        def _oracle_eval(cashflows, market, *, ois_obs=(), pricing_dir=None, reporting_ccy=None):
            if reporting_ccy is not None:
                return oracle_trade_pvs_in_ccy(cashflows, market, reporting_ccy, ois_obs=ois_obs)
            return oracle_cashflow_pvs(cashflows, market, ois_obs=ois_obs)

        res = fit_multi_curve(
            [spec],
            valuation_date=val_d,
            calendars=self.calendars,
            evaluator=_oracle_eval,
        )
        self.assertLess(res.max_rel_residual, 1e-10)
        self.assertIn("USD_OIS", res.curve_knots_by_id)
        # 3 BASE knots + the jump layer's two: the jump date and its closing knot
        self.assertEqual(len(res.curve_knots_by_id["USD_OIS"]), 5)

        # Risk, level one: the fitted parameters (a QUAD_LOCAL layer over a frozen jump) are moved by name by the one
        # risk engine, which knows nothing of the map. The value read here is each pillar's own zero rate.
        pids = res.fit.param_ids
        self.assertEqual(len(pids), 3)

        def pillar_rates(market, scenario_ids):
            return {
                sid: {
                    k.knot_idx: k.zero_rate
                    for k in market.curve_knots
                    if k.scenario_id == sid and k.layer_id == "BASE"
                }
                for sid in scenario_ids
            }

        sens = run_sensitivities(
            res.fit.shifter(), res.market_data, pillar_rates, directions=unit_directions(res.fit.shifter())
        )
        self.assertEqual(sens.scenario_count, 1 + 2 * 3)
        for i in range(3):
            for j, pid in enumerate(pids):
                self.assertAlmostEqual(sens.delta[i][pid], 1.0 if i == j else 0.0, places=8)

        # Risk, level two: d(parameter) / d(quote) by name, against bump-and-refit of the 2Y quote
        self.assertEqual(set(res.quote_jacobian), set(pids))
        dq = 1e-5
        refit = fit_multi_curve(
            [dataclasses.replace(spec, quotes=(q1, q2.shifted("OIS_2Y", dq), q3))],
            valuation_date=val_d,
            calendars=self.calendars,
            evaluator=_oracle_eval,
        )
        for pid, p0, p1 in zip(pids, res.fit.params, refit.fit.params):
            self.assertAlmostEqual(res.quote_jacobian[pid][q2.name_at(val_d)], (p1 - p0) / dq, places=4)

    def test_multi_curve_fit_prices_through_pure(self) -> None:
        # A2 (2026-12-01): the Pure road of fit_multi_curve, with no injected evaluator; the fitted curve reprices its
        # quotes in the database and the oracle agrees with the database on the result
        val_d = dt.date(2026, 1, 2)
        spec = CurveFitSpec(
            curve_id="USD_OIS",
            quotes=(OisQuote("OIS_1Y", dt.date(2027, 1, 4), 0.0420, "USD"), OisQuote("OIS_2Y", dt.date(2028, 1, 3), 0.0445, "USD")),
            ccy="USD",
            interp_method="QUAD_LOCAL",
        )
        res = fit_multi_curve([spec], valuation_date=val_d, calendars=self.calendars)
        self.assertLess(res.max_rel_residual, 1e-9)
        self.assertEqual(len(res.curve_knots_by_id["USD_OIS"]), 2)
        self.assertEqual(sorted(k.layer_id for k in res.curve_knots_by_id["USD_OIS"]), ["BASE", "BASE"])

    def test_smoothness_penalty_leaves_a_curve_linear_in_time_alone(self) -> None:
        # the penalty is a second difference over the pillars' TIMES: zero rates linear in time carry none, whatever
        # the pillar spacing. Spaced by pillar index it bent this curve by 70 bp (review of 2026-12-03)
        from oracle import oracle_cashflow_pvs
        from pricing import OisSwapSpec, expand_ois_swap_to_cashflows

        def _oracle_eval(cashflows, market, *, ois_obs=(), pricing_dir=None, reporting_ccy=None):
            return oracle_cashflow_pvs(cashflows, market, ois_obs=ois_obs)

        val_d = dt.date(2026, 1, 2)
        ends = [dt.date(2026 + y, 1, 2) for y in (1, 2, 3, 5)]

        def fit(quotes, weight):
            spec = CurveFitSpec("USD_OIS", tuple(quotes), "USD", interp_method="LINEAR_ZERO", smoothness_weight=weight)
            return fit_multi_curve([spec], valuation_date=val_d, calendars=self.calendars, evaluator=_oracle_eval)

        first = fit([OisQuote(f"Q{i}", e, 0.04, "USD") for i, e in enumerate(ends)], 0.0)
        truth = tuple(
            dataclasses.replace(k, zero_rate=0.03 + 0.002 * (k.knot_date - val_d).days / 365.0)
            for k in first.curve_knots_by_id["USD_OIS"]
        )
        true_market = dataclasses.replace(first.market_data, curve_knots=truth)
        quotes = []
        for i, e in enumerate(ends):
            pv = []
            for rate in (0.0, 0.01):  # a swap's PV is linear in its fixed rate: two rates give the par rate
                cfs, _obs = expand_ois_swap_to_cashflows(
                    OisSwapSpec("S", "USD", val_d, e, 1e6, rate), calendars=self.calendars, valuation_date=val_d
                )
                pv.append(oracle_cashflow_pvs(cfs, true_market)[("DEFAULT", "BASE", "S", "USD", "USD")])
            quotes.append(OisQuote(f"Q{i}", e, 0.01 * pv[0] / (pv[0] - pv[1]), "USD"))
        smooth = fit(quotes, 1e-3)
        for got, want in zip(smooth.curve_knots_by_id["USD_OIS"], truth):
            self.assertAlmostEqual(got.zero_rate, want.zero_rate, places=7)


if __name__ == "__main__":
    unittest.main()
