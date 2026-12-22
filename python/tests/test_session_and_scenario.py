"""Tests for the portfolio book, the pricing session and scenario risk (slice 4a)."""

from __future__ import annotations

import datetime as dt
import unittest

from pricing import (
    CurveZeroRateMap,
    fx_today_map,
    run_book_sensitivities,
    sabr_param_map,
    vol_point_map,
    CurveKnot,
    DiscountBinding,
    FixingRow,
    FxTodayRow,
    IndexBinding,
    MarketData,
    MarketSession,
    PortfolioBook,
    PurePricingEngine,
    SabrPointRow,
    ScenarioRow,
    SwapSpec,
    SwaptionSpec,
    VolBinding,
    VolClockKnotRow,
    VolPointRow,
    to_utc_datetime,
)
from pricing.dates.calendars import TableCalendar


class SessionAndScenarioTest(unittest.TestCase):
    """Verify PortfolioBook, MarketSession bumps, the scenario builders, and the database's portfolio totals."""

    def setUp(self) -> None:
        usny = TableCalendar("USNY", {}, valid_from_year=2025, valid_to_year=2031)
        self.calendars = {"USNY": usny, "US_SOFR": usny}

    def test_portfolio_book_session_and_bump_builders(self) -> None:
        val_d = dt.date(2026, 1, 2)
        val_ts = to_utc_datetime(val_d, "NY_1000")
        e1 = to_utc_datetime(dt.date(2026, 7, 2), "NY_1000")
        swap = SwapSpec("SW_1", "USD", dt.date(2026, 1, 6), dt.date(2027, 1, 6), 1_000_000.0, 0.042)
        swp = SwaptionSpec("SWP_1", "USD", dt.date(2026, 7, 2), "1Y", 0.042, 1_000_000.0, True, "PHYSICAL", "USD-SOFR")
        book = PortfolioBook.from_specs([swap, swp], calendars=self.calendars, valuation_date=val_d)
        self.assertEqual(len(book.cashflows), 5)
        self.assertEqual(len(book.swaptions), 1)
        self.assertGreater(len(book.swaption_legs), 0)

        mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_d, val_ts),),
            curve_knots=(CurveKnot("USD_OIS", 0, dt.date(2027, 1, 6), 0.042, "LOG_LINEAR_DF", "BASE", "M1"),),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(
                IndexBinding("USD-SOFR", "USD_OIS", "M1"),
                IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),
            ),
            fx_todays=(FxTodayRow("USD", 1.0, "BASE", "M1"), FxTodayRow("EUR", 1.0 / 0.92, "BASE", "M1")),
            vol_bindings=(VolBinding("USD", "USD-SOFR", "NORMAL", "USD_S", "M1"),),
            vol_points=(VolPointRow("USD_S", 0, e1, 12, 0.008, 0.0, "BASE", "M1"),),
            sabr_points=(SabrPointRow("USD_SABR", 0, e1, 12, 0.008, 0.0, -0.2, 0.35, "BASE", "M1"),),
        )
        # a session shifts any named parameters through a parameter map; it knows no market table
        sess = MarketSession(mkt)
        zero = CurveZeroRateMap(mkt)
        sess_c = sess.shift(zero, {pid: 1e-4 for pid in zero.param_ids})
        self.assertAlmostEqual(sess_c.market_data.curve_knots[0].zero_rate, 0.0421, places=12)
        vols = vol_point_map(mkt)
        self.assertEqual(vols.param_ids, ("MM~IR_VOL~USD-S~VOL~6M~12M",))
        sess_v = sess.shift(vols, {vols.param_ids[0]: 5e-4})
        self.assertAlmostEqual(sess_v.market_data.vol_points[0].vol, 0.0085, places=12)
        alpha = sabr_param_map(mkt, "ALPHA")
        self.assertAlmostEqual(sess.shift(alpha, {alpha.param_ids[0]: 5e-4}).market_data.sabr_points[0].alpha, 0.0085, places=12)
        fx = fx_today_map(mkt, model_id="M1")
        self.assertEqual(set(fx.param_ids), {"MM~FX~USDUSD~TODAY", "MM~FX~EURUSD~TODAY"})  # model values, shifted relatively
        moved = {f.ccy: f.today_value for f in sess.shift(fx, {"MM~FX~EURUSD~TODAY": 0.01}).market_data.fx_todays}
        self.assertAlmostEqual(moved["EUR"], 1.01 / 0.92, places=12)
        self.assertEqual(moved["USD"], 1.0)
        # A3: a shift that leaves the domain is refused by name, never clamped
        with self.assertRaisesRegex(ValueError, "outside its domain"):
            sess.shift(vols, {vols.param_ids[0]: -0.5})
        # a map shifts the rows it was built from: used on a market that has moved on (the session after the curve
        # shift), it is refused by name, where it used to shift the old rows in silence (review of 2026-12-03)
        with self.assertRaisesRegex(ValueError, "STALE_PARAMETER_MAP"):
            sess_c.shift(zero, {zero.param_ids[0]: 1e-4})
        self.assertIsNotNone(sess_c.shift(CurveZeroRateMap(sess_c.market_data), {zero.param_ids[0]: 1e-4}))

    def test_portfolio_totals_are_the_databases_and_collisions_are_refused(self) -> None:
        # A4 (2026-12-01): total_npv reads pricing::portfolioNpvsInCcy, computed by the database; Python adds nothing
        val_d = dt.date(2026, 1, 2)
        val_ts = to_utc_datetime(val_d, "NY_1000")
        e1 = to_utc_datetime(dt.date(2026, 7, 2), "NY_1000")
        swap = SwapSpec("SW_1", "USD", dt.date(2026, 1, 6), dt.date(2027, 1, 6), 1_000_000.0, 0.042)
        swp = SwaptionSpec("SWP_1", "USD", dt.date(2026, 7, 2), "1Y", 0.042, 1_000_000.0, True, "PHYSICAL", "USD-SOFR")
        book = PortfolioBook.from_specs([swap, swp], calendars=self.calendars, valuation_date=val_d)
        mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_d, val_ts),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2027, 1, 6), 0.042, "LOG_LINEAR_DF", "BASE", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2028, 1, 6), 0.043, "LOG_LINEAR_DF", "BASE", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-SOFR", "USD_OIS", "M1"), IndexBinding("USD-TERM-3M", "USD_OIS", "M1")),
            fx_todays=(FxTodayRow("USD", 1.0, "BASE", "M1"), FxTodayRow("EUR", 1.0 / 0.92, "BASE", "M1")),
            # the swap's first period fixes two business days before 2026-01-06: on the valuation date, so published
            fixings=(FixingRow("USD-TERM-3M", val_d, 0.042),),
            vol_bindings=(VolBinding("USD", "USD-SOFR", "NORMAL", "USD_S", "M1"),),
            vol_points=(VolPointRow("USD_S", 0, e1, 12, 0.008, 0.0, "BASE", "M1"),),
            vol_clock_knots=(VolClockKnotRow("USD_S", "BASE", 0, val_ts, 0.0, 1.0, "BASE", "M1"),),
        )
        engine = PurePricingEngine()
        native = engine.price(book, mkt)
        # book risk to any named parameters, in one pricing of the book over all the moves: here the grid vol
        vols = vol_point_map(mkt)
        vega = run_book_sensitivities(book, mkt, vols, bump=1e-5)
        self.assertEqual(vega.scenario_count, 5)  # base, parallel up and down, the one point up and down
        swaption_key = ("M1", "SWP_1", "USD", "USD")
        self.assertGreater(vega.delta[swaption_key][vols.param_ids[0]], 0.0)  # long an option: positive vega
        self.assertAlmostEqual(vega.delta[("M1", "SW_1", "USD", "USD")][vols.param_ids[0]], 0.0, places=6)  # a swap has none
        self.assertAlmostEqual(
            vega.delta[swaption_key]["PARALLEL"], vega.delta[swaption_key][vols.param_ids[0]], delta=1e-6 * abs(vega.delta[swaption_key]["PARALLEL"])
        )
        self.assertEqual(set(native.totals), {("M1", "BASE", "USD", "USD")})
        self.assertAlmostEqual(native.totals[("M1", "BASE", "USD", "USD")], sum(native.trade_pvs().values()), places=6)
        with self.assertRaisesRegex(ValueError, "reporting currency"):
            native.total_npv(model_id="M1", scenario_id="BASE")
        eur = engine.price(book, mkt, reporting_ccy="EUR")
        self.assertAlmostEqual(eur.total_npv(model_id="M1", scenario_id="BASE"), 0.92 * native.totals[("M1", "BASE", "USD", "USD")], places=6)
        # a trade id used by both a swap and a swaption is refused rather than summed in silence
        clash = PortfolioBook.from_specs(
            [swap, SwaptionSpec("SW_1", "USD", dt.date(2026, 7, 2), "1Y", 0.042, 1_000_000.0, True, "PHYSICAL", "USD-SOFR")],
            calendars=self.calendars, valuation_date=val_d,
        )
        with self.assertRaisesRegex(ValueError, "both a cashflow trade and a swaption"):
            engine.price(clash, mkt).trade_pvs()


if __name__ == "__main__":
    unittest.main()
