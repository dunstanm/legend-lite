"""Integration and invariant tests for ``pricing``."""

from __future__ import annotations

import ast
import dataclasses
import datetime as dt
import math
import unittest
from pathlib import Path

from oracle import (
    oracle_cashflow_pvs,
    oracle_discount_factor,
    oracle_eval_vol_clock,
    oracle_swaption_pvs,
    oracle_swaption_pvs_in_ccy,
    oracle_trade_pvs_in_ccy,
)
from pricing import (
    CurveZeroRateMap,
    Direction,
    chain_to_inputs,
    model_name,
    tenor_label,
    run_sensitivities,
    unit_directions,
    BDConvention,
    BaseCurveLayer,
    Calendar,
    CompositeCurve,
    ConvexityAdjustmentRow,
    CurveKnot,
    DEFAULT_EXPIRY_CUT,
    DEFAULT_MODEL_ID,
    DepositQuote,
    DfTarget,
    DiscountBinding,
    EventWeight,
    FixingRow,
    FloatFloatSwapSpec,
    FraSpec,
    FxTodayRow,
    IndexBinding,
    JointCalendar,
    MARKET_CUTS,
    MarketData,
    QuoteRow,
    OisFutureSpec,
    OisQuote,
    OisSwapSpec,
    RateJump,
    SabrPointRow,
    ScenarioRow,
    SectionedCurveLayer,
    SpreadOverlayLayer,
    StepJumpLayer,
    SwapQuote,
    SwapSpec,
    SwaptionSpec,
    VolBinding,
    VolClockKnotRow,
    VolPointRow,
    VolTimeClock,
    XccyBasisQuote,
    XccySwapSpec,
    add_months,
    build_leg_schedule,
    calendars_from_cc_tables,
    calibrate_curve,
    calibrate_xccy_basis_curve,
    default_cut_for_ccy,
    discount_curve_symbol,
    expand_float_float_swap_to_cashflows,
    expand_fra_to_cashflows,
    expand_ois_future_to_cashflows,
    expand_ois_swap_to_cashflows,
    expand_swap_to_cashflows,
    expand_swaption_to_rows,
    expand_xccy_swap_to_cashflows,
    fit_sabr_slice,
    fit_sabr_slice_result,
    get_index_convention,
    imm_date,
    imm_quarter_end,
    load_calendars_from_pure,
    make_convexity_adjustment,
    market_tz,
    next_imm_dates,
    proj_curve_symbol,
    resolve_calendar,
    resolve_cut_time,
    run_pure_cashflow_pvs,
    run_pure_discount_factors,
    run_pure_swaption_pvs,
    run_pure_swaption_pvs_in_ccy,
    run_pure_trade_pvs_in_ccy,
    run_risk_report,
    to_utc_datetime,
    year_fraction,
    cashflow_pv_values,
    parallel_direction,
    add_tenor,
)
from pricing.engines.pure_runner import _CASHFLOW_PVS_QUERY, _get_plan, compile_pricing_sql
from pricing.instruments.rows import CashflowRow
from pricing.market.data import LAYER_INTERP_METHODS
from pricing.tools.holiday_rules import generate_cc_tables
from sabr_ref import sabr_normal_vol
from options_ref import bachelier_swaption_pv, cash_settled_annuity, shifted_black_swaption_pv, total_variance_interp_vol


class PricingBoundaryGuardsTest(unittest.TestCase):
    """Verify Python runtime pricing contains no raw SQL engines or tools imports."""

    def test_no_raw_sql_or_tools_imports_in_runtime_pricing(self) -> None:
        pricing_root = Path(__file__).resolve().parent.parent / "pricing"
        py_files = sorted(p for p in pricing_root.rglob("*.py") if p.is_file())
        self.assertGreater(len(py_files), 5)

        banned_modules = {"duckdb", "sqlite3", "oracle", "tests"}
        for path in py_files:
            rel = path.relative_to(pricing_root)
            tree = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
            is_tools = rel.parts[0] == "tools"
            for node in ast.walk(tree):
                if isinstance(node, ast.Import):
                    for alias in node.names:
                        top = alias.name.split(".")[0]
                        self.assertNotIn(top, banned_modules, f"Banned import {alias.name} in {rel}")
                        if not is_tools:
                            self.assertFalse(
                                alias.name == "pricing.tools" or alias.name.startswith("pricing.tools."),
                                f"Runtime module {rel} must not import pricing.tools ({alias.name})",
                            )
                elif isinstance(node, ast.ImportFrom):
                    mod = node.module or ""
                    top = mod.split(".")[0]
                    self.assertNotIn(top, banned_modules, f"Banned import from {mod} in {rel}")
                    self.assertNotIn("oracle", mod.split("."), f"Runtime module {rel} must not import oracle ({mod})")
                    if not is_tools:
                        self.assertFalse(
                            mod == "pricing.tools" or mod.startswith("pricing.tools."),
                            f"Runtime module {rel} must not import pricing.tools ({mod})",
                        )
                elif isinstance(node, ast.Attribute):
                    self.assertNotEqual(
                        node.attr,
                        "execute",
                        f"Runtime module {rel} must not call .execute(); use ll.Frames",
                    )


class AsOfRuleTest(unittest.TestCase):
    """The run's one rule tying a scenario's as-of time to its valuation date (pricing.dates.asof)."""

    def test_a_date_is_valued_at_the_runs_cut_and_a_time_must_agree_with_its_date(self) -> None:
        from pricing.dates.asof import as_of_date, as_of_ts
        from pricing.market.data import ScenarioRow

        # a date alone: that date at the run's cut, 17:00 New York (22:00 UTC in winter, 21:00 in summer)
        self.assertEqual(ScenarioRow("S", dt.date(2026, 1, 2)).valuation_ts, dt.datetime(2026, 1, 2, 22, 0))
        self.assertEqual(ScenarioRow("S", dt.date(2026, 7, 2)).valuation_ts, dt.datetime(2026, 7, 2, 21, 0))
        self.assertEqual(ScenarioRow("S", dt.date(2026, 1, 2)).to_record()["VALUATION_TS"], dt.datetime(2026, 1, 2, 22, 0))
        # a time too: kept (a naive time is UTC), and its date under the rule must be the date given
        morning = dt.datetime(2026, 1, 2, 13, 30)
        self.assertEqual(ScenarioRow("S", dt.date(2026, 1, 2), morning).valuation_ts, morning)
        self.assertEqual(as_of_date(dt.datetime(2026, 1, 3, 2, 0)), dt.date(2026, 1, 2))  # 21:00 New York, the day before
        with self.assertRaisesRegex(ValueError, "AS_OF_MISMATCH"):
            ScenarioRow("S", dt.date(2026, 1, 3), dt.datetime(2026, 1, 3, 2, 0))
        self.assertEqual(as_of_date(as_of_ts(dt.date(2026, 3, 8))), dt.date(2026, 3, 8))  # a daylight-saving change day


class MarketStateTest(unittest.TestCase):
    """Market state is separate from the scenario: several as-of times read one market (PR_SCENARIO.MARKET_ID)."""

    def test_scenarios_that_name_one_market_price_off_its_rows(self) -> None:
        from pricing.engines.pure_runner import run_pure_cashflow_pvs
        from pricing.market.data import CurveKnot, DiscountBinding, MarketData, ScenarioRow

        d = dt.date(2026, 1, 2)
        pay = dt.date(2027, 1, 4)
        flow = CashflowRow("T", "FIXED", 0, "USD", "USD", "FIXED", None, d, pay, None, None, None, pay, 1.0, None, 1_000_000.0, 0.04, 0.0, 1.0)

        def knots(market_id: str) -> tuple:
            return (
                CurveKnot("USD_OIS", 0, dt.date(2026, 7, 2), 0.041, "LOG_LINEAR_DF", market_id, "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 7, 2), 0.044, "LOG_LINEAR_DF", market_id, "M1"),
            )

        bind = (DiscountBinding("USD", "USD_OIS", "USD", "M1"),)
        morning, noon = dt.datetime(2026, 1, 2, 14, 0), dt.datetime(2026, 1, 2, 17, 0)
        # two as-of times, ONE set of curve rows
        shared = MarketData(
            scenarios=(ScenarioRow("AM", d, morning, "MKT"), ScenarioRow("NOON", d, noon, "MKT")),
            curve_knots=knots("MKT"),
            discount_bindings=bind,
        )
        # the same, each scenario with a market of its own (its id, when none is named)
        own = MarketData(
            scenarios=(ScenarioRow("AM", d, morning), ScenarioRow("NOON", d, noon)),
            curve_knots=knots("AM") + knots("NOON"),
            discount_bindings=bind,
        )
        got, want = run_pure_cashflow_pvs([flow], shared), run_pure_cashflow_pvs([flow], own)
        self.assertEqual(set(got), {("M1", "AM", "T", "USD", "USD"), ("M1", "NOON", "T", "USD", "USD")})
        for k in want:
            self.assertAlmostEqual(got[k], want[k], places=9)
        # a scenario that names a market holding no curve rows is refused by name
        orphan = MarketData(scenarios=(ScenarioRow("AM", d, morning, "NOWHERE"),), curve_knots=knots("MKT"), discount_bindings=bind)
        with self.assertRaisesRegex(Exception, "MISSING_CURVE_KNOTS"):
            run_pure_cashflow_pvs([flow], orphan)


class PricingRefusalTest(unittest.TestCase):
    """A refusal the model raises in the database reaches Python as PricingRefusal: the model's own text, the raw
    database error kept as its cause."""

    D = dt.date(2026, 1, 2)
    TS = dt.datetime(2026, 1, 2, 14, 0)
    PAY = dt.date(2027, 1, 4)

    def _market(self, market_id: str = "MKT", extra_bindings: tuple = ()):
        from pricing.market.data import CurveKnot, DiscountBinding, IndexBinding, MarketData, ScenarioRow

        return MarketData(
            scenarios=(ScenarioRow("AM", self.D, self.TS, market_id),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2026, 7, 2), 0.041, "LOG_LINEAR_DF", "MKT", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 7, 2), 0.044, "LOG_LINEAR_DF", "MKT", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"), *extra_bindings),
            index_bindings=(IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),),
        )

    def _fixed(self, trade_id: str = "T") -> CashflowRow:
        return CashflowRow(trade_id, "FIXED", 0, "USD", "USD", "FIXED", None, self.D, self.PAY, None, None, None, self.PAY,
                           1.0, None, 1_000_000.0, 0.04, 0.0, 1.0)

    def test_the_message_is_the_models_own_text_and_the_raw_error_is_the_cause(self) -> None:
        from pricing import PricingRefusal

        # a term coupon whose fixing date has passed, with no fixing: the model names the cashflow
        seasoned = CashflowRow("SEASONED", "FLOAT", 0, "USD", "USD", "TERM_INDEX", "USD-TERM-3M", dt.date(2025, 12, 1), dt.date(2026, 3, 2),
                               dt.date(2025, 11, 27), dt.date(2025, 12, 1), dt.date(2026, 3, 2), dt.date(2026, 3, 2), 0.25, 0.25,
                               1_000_000.0, 0.0, 0.0, 1.0)
        with self.assertRaises(PricingRefusal) as caught:
            run_pure_cashflow_pvs([seasoned], self._market())
        e = caught.exception
        self.assertEqual(str(e), "MISSING_FIXING: SEASONED/FLOAT/0")
        self.assertEqual(e.code, "MISSING_FIXING")
        self.assertIsInstance(e, ValueError)  # a refused input, caught with the runner's own input checks
        self.assertIsNotNone(e.__cause__)
        self.assertNotIsInstance(e.__cause__, PricingRefusal)
        self.assertIn("MISSING_FIXING: SEASONED/FLOAT/0", str(e.__cause__))  # the database's error, as it arrived

    def test_a_discount_factor_refusal_names_the_cashflow_that_needed_it(self) -> None:
        from pricing import PricingRefusal

        # the scenario names a market that holds no curve rows: the lookup answers with a refusal, the pricer raises it
        with self.assertRaises(PricingRefusal) as caught:
            run_pure_cashflow_pvs([self._fixed("T9")], self._market("NOWHERE"))
        self.assertEqual(str(caught.exception), "MISSING_CURVE_KNOTS: model M1, scenario AM, curve USD_OIS, for T9/FIXED/0")
        self.assertEqual(caught.exception.code, "MISSING_CURVE_KNOTS")
        # asked for a target and no cashflow, the same refusal names the key alone
        with self.assertRaises(PricingRefusal) as caught:
            run_pure_discount_factors(self._market("NOWHERE"), [DfTarget("USD_OIS", self.PAY, "AM", "M1")])
        self.assertEqual(str(caught.exception), "MISSING_CURVE_KNOTS: model M1, scenario AM, curve USD_OIS")
        # and a good market prices
        self.assertEqual(len(run_pure_cashflow_pvs([self._fixed()], self._market())), 1)

    def test_a_duplicated_cashflow_key_a_repeated_binding_row_and_a_scenario_loaded_twice_are_refused_by_name(self) -> None:
        import dataclasses
        from unittest import mock

        from pricing import PricingRefusal
        from pricing.engines import pure_runner
        from pricing.market.data import DiscountBinding

        # the same cashflow key under another CSA: counted on (trade, leg, index) alone, before any lookup
        other_csa = CashflowRow("T", "FIXED", 0, "USD", "EUR", "FIXED", None, self.D, self.PAY, None, None, None, self.PAY,
                                1.0, None, 1_000_000.0, 0.04, 0.0, 1.0)
        both_csas = self._market(extra_bindings=(DiscountBinding("USD", "USD_OIS", "EUR", "M1"),))
        # one cashflow, its discount binding loaded twice: without a refusal its value would be summed twice
        bound_twice = self._market(extra_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),))
        # Python refuses a duplicate key before it loads a table; with that check off, the database is the one asked
        with mock.patch.object(pure_runner, "_require_unique", lambda *args, **kwargs: None):
            with self.assertRaises(PricingRefusal) as caught:
                run_pure_cashflow_pvs([self._fixed(), other_csa], both_csas)
            self.assertEqual(str(caught.exception), "DUPLICATE_KEY: PR_CASHFLOW T/FIXED/0")
            with self.assertRaises(PricingRefusal) as caught:
                run_pure_cashflow_pvs([self._fixed()], bound_twice)
            self.assertEqual(str(caught.exception), "DUPLICATE_KEY: a scenario, binding, market or fixing row repeats, for T/FIXED/0")
            # a scenario id loaded twice, its two rows naming different markets: the lookup refuses the key (it once
            # answered a blend of the two), and so does the pricer, each by name
            from pricing.market.data import ScenarioRow

            twice = self._market()
            twice = dataclasses.replace(twice, scenarios=(*twice.scenarios, ScenarioRow("AM", self.D, self.TS, "NOWHERE")))
            with self.assertRaises(PricingRefusal) as caught:
                run_pure_discount_factors(twice, [DfTarget("USD_OIS", self.PAY, "AM", "M1")])
            self.assertEqual(str(caught.exception), "DUPLICATE_KEY: PR_SCENARIO AM")
            with self.assertRaisesRegex(PricingRefusal, "^DUPLICATE_KEY: "):
                run_pure_cashflow_pvs([self._fixed()], twice)
        # and with the check on, Python refuses first, by the same name
        with self.assertRaisesRegex(ValueError, "DUPLICATE_KEY") as caught:
            run_pure_cashflow_pvs([self._fixed()], bound_twice)
        self.assertNotIsInstance(caught.exception, PricingRefusal)

    def test_only_the_models_codes_are_refusals_and_queries_have_one_run_site(self) -> None:
        import inspect

        import legend_lite as ll
        from pricing import PricingRefusal
        from pricing.engines import pure_runner

        codes = pure_runner._refusal_codes()
        for code in ("MISSING_SCENARIO", "MISSING_CURVE_KNOTS", "CURVE_KNOT_INVALID", "MISSING_DISCOUNT_BINDING", "MISSING_INDEX_BINDING",
                     "INVALID_CASHFLOW", "MISSING_FIXING", "DUPLICATE_KEY"):
            self.assertIn(code, codes)
        # a code inside another message is not a refusal: the line must open with it
        self.assertIsNone(next((m for m in pure_runner._REFUSAL_LINE.finditer("Binder Error: column \"MISSING_FIXING: x\" not found")
                                if m.group(2) in codes), None))
        self.assertEqual(pure_runner._REFUSAL_LINE.search("Invalid Input Error: MISSING_FIXING: T/FLOAT/0\nmore").group(1), "MISSING_FIXING: T/FLOAT/0")
        # a database error that is not the model's (here: no table was registered) is raised as it is
        plan, _ = pure_runner._get_plan("cashflow_pvs", pure_runner._CASHFLOW_PVS_QUERY)
        frames = ll.Frames()
        try:
            with frames.serving():
                with self.assertRaises(Exception) as caught:
                    pure_runner._run(frames, plan)
        finally:
            frames.close()
        self.assertNotIsInstance(caught.exception, PricingRefusal)
        # every pricing query is sent by _run, so no run site can leak a raw refusal
        source = inspect.getsource(pure_runner)
        self.assertEqual(source.count("frames.run("), 2, "frames.run( belongs to _run alone (its two forms)")
        self.assertEqual(source.count("frames.run("), inspect.getsource(pure_runner._run).count("frames.run("))


class CalendarAndScheduleTest(unittest.TestCase):
    """Verify core-calendar Pure joins, JointCalendar, half-days, and ISDA schedules."""

    @classmethod
    def setUpClass(cls) -> None:
        cls.cc_tables = generate_cc_tables(
            calendars=("WEEKENDS", "USNY", "US_SOFR", "US_GOVT", "TARGET", "GBLO", "JPTO"),
            start_year=2023,
            end_year=2029,
        )
        cls.calendars = load_calendars_from_pure(
            cls.cc_tables["CC_CALENDAR"],
            cls.cc_tables["CC_HOLIDAY"],
            valid_from_year=2023,
            valid_to_year=2029,
        )

    def test_pure_core_calendar_join_half_days_and_weekends(self) -> None:
        # Static offline dict path matches Pure-joined tables
        direct = calendars_from_cc_tables(
            self.cc_tables["CC_CALENDAR"],
            self.cc_tables["CC_HOLIDAY"],
            valid_from_year=2023,
            valid_to_year=2029,
        )
        self.assertEqual(set(self.calendars), set(direct))

        # Good Friday 2023-04-07 is SIFMA half-day (IS_HALF_DAY=True):
        # default (treat_half_day_as_holiday=False) treats US_GOVT as business day, US_SOFR as holiday
        self.assertTrue(self.calendars["US_GOVT"].is_business_day(dt.date(2023, 4, 7)))
        self.assertFalse(self.calendars["US_SOFR"].is_business_day(dt.date(2023, 4, 7)))

        # With treat_half_day_as_holiday=True, US_GOVT also closes on Good Friday 2023-04-07
        strict_govt = load_calendars_from_pure(
            self.cc_tables["CC_CALENDAR"],
            self.cc_tables["CC_HOLIDAY"],
            calendar_ids=("US_GOVT",),
            treat_half_day_as_holiday=True,
        )["US_GOVT"]
        self.assertFalse(strict_govt.is_business_day(dt.date(2023, 4, 7)))

        # WEEKENDS has zero holiday rows; explicit bounds required unless passed
        with self.assertRaisesRegex(ValueError, "zero rows in CC_HOLIDAY_COUNT"):
            load_calendars_from_pure(
                self.cc_tables["CC_CALENDAR"],
                self.cc_tables["CC_HOLIDAY"],
                calendar_ids=("WEEKENDS",),
            )
        self.assertTrue(self.calendars["WEEKENDS"].is_business_day(dt.date(2025, 1, 1)))
        self.assertFalse(self.calendars["WEEKENDS"].is_business_day(dt.date(2025, 1, 4)))

        # Out-of-horizon refusal
        with self.assertRaisesRegex(ValueError, "outside loaded coverage"):
            self.calendars["USNY"].is_business_day(dt.date(2032, 1, 5))

    def test_joint_calendar_and_isda_day_counts(self) -> None:
        ny_lon = resolve_calendar("USNY+GBLO", self.calendars)
        self.assertIsInstance(ny_lon, JointCalendar)
        # 2025-05-05: UK Early May Bank Holiday (GBLO closed, USNY open) -> closed in joint
        self.assertFalse(ny_lon.is_business_day(dt.date(2025, 5, 5)))
        # 2025-07-04: US Independence Day -> closed in joint
        self.assertFalse(ny_lon.is_business_day(dt.date(2025, 7, 4)))
        # Adjust Friday 2025-07-04 FOLLOWING -> Monday 2025-07-07
        self.assertEqual(ny_lon.adjust(dt.date(2025, 7, 4), BDConvention.FOLLOWING), dt.date(2025, 7, 7))

        # ACT/ACT_ISDA splitting across leap / non-leap year
        yf_leap = year_fraction(dt.date(2024, 7, 1), dt.date(2025, 7, 1), "ACT/ACT_ISDA")
        self.assertAlmostEqual(yf_leap, 184 / 366.0 + 181 / 365.0, places=12)

        # 30/360_US Feb EOM: d1=2025-01-31 -> 30, d2=2025-02-28 (Feb EOM not applied unless d1 is Feb EOM)
        self.assertAlmostEqual(year_fraction(dt.date(2025, 1, 31), dt.date(2025, 2, 28), "30/360_US"), 28 / 360.0, places=12)
        # When d1 is Feb EOM (2025-02-28 -> 30) and d2=2025-08-31 (-> 30 because d1>=30), diff is 6*30/360 = 0.5
        self.assertAlmostEqual(year_fraction(dt.date(2025, 2, 28), dt.date(2025, 8, 31), "30/360_US"), 0.5, places=12)

    def test_18m_front_stub_and_payment_lag_schedule(self) -> None:
        # 18M annual schedule from 2025-01-15 to 2026-07-15 backward => [2025-01-15, 2025-07-15, 2026-07-15]
        periods = build_leg_schedule(
            dt.date(2025, 1, 15),
            dt.date(2026, 7, 15),
            calendars=self.calendars,
            freq="1Y",
            day_count="30/360_US",
            payment_calendar="USNY",
            payment_lag_days=2,
            coupon_type="FIXED",
        )
        self.assertEqual(len(periods), 2)
        self.assertEqual(periods[0].accrual_start_date, dt.date(2025, 1, 15))
        self.assertEqual(periods[0].accrual_end_date, dt.date(2025, 7, 15))
        self.assertEqual(periods[0].pay_date, dt.date(2025, 7, 17))
        self.assertEqual(add_months(dt.date(2024, 1, 31), 1, end_of_month=True), dt.date(2024, 2, 29))


class PureRatesPricingIntegrationTest(unittest.TestCase):
    """End-to-end Pure execution tests via ``legend_lite.Frames``."""

    @classmethod
    def setUpClass(cls) -> None:
        tables = generate_cc_tables(calendars=("USNY", "US_SOFR", "TARGET"), start_year=2025, end_year=2031)
        cls.calendars = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])

    def test_names_split_into_role_type_asset_class_and_index(self) -> None:
        from pricing import market_name, model_name, parse_name, pillar_labels, sensitivity_name, tenor_label

        quote = market_name("IR", "USD", "OIS-SWAP", "5Y")
        knot = model_name("IR", "usd_ois", "zero", tenor_label(dt.date(2026, 1, 2), dt.date(2031, 1, 6)))
        self.assertEqual(quote, "MD~IR~USD~OIS-SWAP~5Y")
        self.assertEqual(knot, "MM~IR~USD-OIS~ZERO~5Y")
        parsed = parse_name(model_name("IR_VOL", "USD_SABR", "ALPHA", "6M", "12M"))
        self.assertEqual(
            (parsed.role, parsed.type, parsed.asset, parsed.class_, parsed.index),
            ("MM", "IR_VOL", "USD-SABR", "ALPHA", ("6M", "12M")),
        )
        self.assertTrue(parse_name(quote).is_market_data and parse_name(knot).is_market_model)
        self.assertEqual(sensitivity_name(knot, quote), "MM~IR~USD-OIS~ZERO~5Y|MD~IR~USD~OIS-SWAP~5Y")
        for bad in ("USD_OIS~5Y", "XX~IR~USD~OIS-SWAP~5Y", "MD~IR~USD", "MD~IR~USD~OIS-SWAP~~5Y", "MD_USD_OIS_QUOTE.5Y", "MD~IR~USD~OIS-SWAP~5Y@bid"):
            with self.assertRaises(ValueError):
                parse_name(bad)
        with self.assertRaises(ValueError):
            market_name("IR", "USD", "OIS-SWAP", 0.5)  # a float is not a coordinate: use a tenor or a date
        with self.assertRaises(ValueError):
            model_name("IR", "USD_OIS", "ZERO~RATE", "5Y")  # a slot holds no separator
        # a pillar is named by its tenor, so its name is the same on every valuation date; a spot lag or a business-day
        # adjustment does not move it, and two pillars that read as one tenor are refused
        d0 = dt.date(2026, 1, 2)
        for end, label in (
            (dt.date(2026, 1, 5), "1B"), (dt.date(2026, 1, 8), "4B"), (dt.date(2026, 1, 13), "1W"), (dt.date(2026, 1, 20), "2W"), (dt.date(2026, 2, 6), "1M"),
            (dt.date(2026, 7, 6), "6M"), (dt.date(2027, 1, 6), "1Y"), (dt.date(2027, 7, 2), "18M"), (dt.date(2030, 12, 31), "5Y"),
            (dt.date(2056, 1, 4), "30Y"), (d0, "0B"),
        ):
            self.assertEqual(tenor_label(d0, end), label, msg=str(end))
        # below a week the count is of business days: the next business day is 1B on a Friday (d0) as on a Monday,
        # and a calendar that closes the Monday makes Tuesday the next one
        self.assertEqual(tenor_label(dt.date(2026, 1, 5), dt.date(2026, 1, 6)), "1B")
        self.assertEqual(tenor_label(d0, dt.date(2026, 1, 6)), "2B")
        self.assertEqual(tenor_label(d0, dt.date(2026, 1, 6), lambda d: d.weekday() < 5 and d != dt.date(2026, 1, 5)), "1B")
        self.assertEqual(tenor_label(dt.date(2027, 3, 1), dt.date(2032, 3, 3)), tenor_label(d0, dt.date(2031, 1, 6)))
        self.assertEqual(pillar_labels("USD_OIS", d0, (dt.date(2027, 1, 2), dt.date(2028, 1, 2))), ("1Y", "2Y"))
        with self.assertRaisesRegex(ValueError, "both read as 1Y"):
            pillar_labels("USD_OIS", d0, (dt.date(2027, 1, 2), dt.date(2027, 1, 6)))
        with self.assertRaises(ValueError):
            tenor_label(d0, dt.date(2026, 1, 1))

    def test_conventions_and_unregistered_refusal(self) -> None:
        self.assertEqual(discount_curve_symbol("usd"), "USD_OIS")
        self.assertEqual(discount_curve_symbol("USD", "EUR"), "USD_DISC_EUR")
        self.assertEqual(proj_curve_symbol("USD-TERM-3M"), "USD_3M")
        self.assertEqual(get_index_convention("EUR-EURIBOR-6M").fixing_lag_days, -2)
        with self.assertRaises(KeyError):
            get_index_convention("USD-FAKE-4M")

    def test_term_swap_fixed_leg_uses_irs_day_count(self) -> None:
        # A SwapSpec is a term-index swap: its fixed leg follows the IRS convention, not the OIS one.
        # EUR 30E/360 over one whole year is exactly 1.0 (ACT/360 would be 365/360); USD 30/360 over two
        # half-years sums to exactly 1.0 (review S1, 2026-12-01).
        eur = SwapSpec(
            "EUR_IRS", "EUR", dt.date(2026, 1, 7), dt.date(2027, 1, 7), 10_000_000.0, 0.03,
            fixed_freq="1Y", float_freq="6M", rate_index="EUR-EURIBOR-6M",
        )
        eur_fixed = [r for r in expand_swap_to_cashflows(eur, calendars=self.calendars) if r.coupon_type == "FIXED"]
        self.assertEqual(len(eur_fixed), 1)
        self.assertAlmostEqual(eur_fixed[0].dcf, 1.0, places=12)
        usd = SwapSpec(
            "USD_IRS", "USD", dt.date(2026, 1, 7), dt.date(2027, 1, 7), 10_000_000.0, 0.04,
            fixed_freq="6M", float_freq="3M", rate_index="USD-TERM-3M",
        )
        usd_fixed = [r for r in expand_swap_to_cashflows(usd, calendars=self.calendars) if r.coupon_type == "FIXED"]
        self.assertEqual(len(usd_fixed), 2)
        self.assertAlmostEqual(sum(r.dcf for r in usd_fixed), 1.0, places=12)
        # a binding with no CSA is the currency's own collateral, never another currency's
        self.assertEqual(DiscountBinding("EUR", "EUR_OIS").csa, "EUR")

    def test_target_curve_discount_factors_and_interp_modes(self) -> None:
        val_date = dt.date(2026, 1, 2)
        k1 = dt.date(2027, 1, 2)
        k2 = dt.date(2028, 1, 2)
        mid = dt.date(2027, 7, 3)

        knots = [
            CurveKnot("USD_OIS", 0, k1, 0.04, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M_LLDF"),
            CurveKnot("USD_OIS", 1, k2, 0.05, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M_LLDF"),
            CurveKnot("USD_OIS", 0, k1, 0.04, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M_LINZ"),
            CurveKnot("USD_OIS", 1, k2, 0.05, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M_LINZ"),
            CurveKnot("USD_OIS", 0, k1, 0.04, interp_method="LINEAR_DF", scenario_id="BASE", model_id="M_LDF"),
            CurveKnot("USD_OIS", 1, k2, 0.05, interp_method="LINEAR_DF", scenario_id="BASE", model_id="M_LDF"),
        ]
        market = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=tuple(knots),
            discount_bindings=(),
        )
        targets = [
            DfTarget("USD_OIS", mid, scenario_id="BASE", model_id="M_LLDF"),
            DfTarget("USD_OIS", k2, scenario_id="BASE", model_id="M_LLDF"),
            DfTarget("USD_OIS", mid, scenario_id="BASE", model_id="M_LINZ"),
            DfTarget("USD_OIS", mid, scenario_id="BASE", model_id="M_LDF"),
        ]
        dfs = run_pure_discount_factors(market, targets)

        t1 = (k1 - val_date).days / 365.0
        t2 = (k2 - val_date).days / 365.0
        tm = (mid - val_date).days / 365.0
        w = (tm - t1) / (t2 - t1)
        expected_lldf = math.exp(-((1 - w) * 0.04 * t1 + w * 0.05 * t2))
        expected_linz = math.exp(-(((1 - w) * 0.04 + w * 0.05) * tm))
        p1, p2 = math.exp(-0.04 * t1), math.exp(-0.05 * t2)
        expected_ldf = (1 - w) * p1 + w * p2

        self.assertAlmostEqual(dfs[("M_LLDF", "BASE", "USD_OIS", mid)], expected_lldf, places=12)
        self.assertAlmostEqual(dfs[("M_LLDF", "BASE", "USD_OIS", k2)], p2, places=12)
        self.assertAlmostEqual(dfs[("M_LINZ", "BASE", "USD_OIS", mid)], expected_linz, places=12)
        self.assertAlmostEqual(dfs[("M_LDF", "BASE", "USD_OIS", mid)], expected_ldf, places=12)

    def test_rolled_swap_valuation_multi_model_shared_scenario_and_dual_csa(self) -> None:
        val_date = dt.date(2026, 1, 2)
        # Spot/forward 2.5Y swap so fixingDate = 2026-01-05 > val_date (2026-01-02) and maturity falls between 2Y and 3Y knots
        eff = dt.date(2026, 1, 7)
        mat = dt.date(2028, 7, 7)

        knots_base = (
            CurveKnot("USD_OIS", 0, dt.date(2027, 1, 7), 0.04, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M1"),
            CurveKnot("USD_OIS", 1, dt.date(2028, 1, 7), 0.045, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M1"),
            CurveKnot("USD_OIS", 2, dt.date(2029, 1, 7), 0.048, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M1"),
            CurveKnot("USD_OIS", 0, dt.date(2027, 1, 7), 0.04, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M2"),
            CurveKnot("USD_OIS", 1, dt.date(2028, 1, 7), 0.045, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M2"),
            CurveKnot("USD_OIS", 2, dt.date(2029, 1, 7), 0.048, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M2"),
            # Collateral EUR CSA discount curve for M1
            CurveKnot("USD_DISC_EUR", 0, dt.date(2027, 1, 7), 0.035, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M1"),
            CurveKnot("USD_DISC_EUR", 1, dt.date(2028, 1, 7), 0.040, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M1"),
            CurveKnot("USD_DISC_EUR", 2, dt.date(2029, 1, 7), 0.043, interp_method="LOG_LINEAR_DF", scenario_id="BASE", model_id="M1"),
            # Shared +10bp parallel shock scenario across both models on USD_OIS
            CurveKnot("USD_OIS", 0, dt.date(2027, 1, 7), 0.041, interp_method="LOG_LINEAR_DF", scenario_id="UP10", model_id="M1"),
            CurveKnot("USD_OIS", 1, dt.date(2028, 1, 7), 0.046, interp_method="LOG_LINEAR_DF", scenario_id="UP10", model_id="M1"),
            CurveKnot("USD_OIS", 2, dt.date(2029, 1, 7), 0.049, interp_method="LOG_LINEAR_DF", scenario_id="UP10", model_id="M1"),
            CurveKnot("USD_OIS", 0, dt.date(2027, 1, 7), 0.041, interp_method="LINEAR_ZERO", scenario_id="UP10", model_id="M2"),
            CurveKnot("USD_OIS", 1, dt.date(2028, 1, 7), 0.046, interp_method="LINEAR_ZERO", scenario_id="UP10", model_id="M2"),
            CurveKnot("USD_OIS", 2, dt.date(2029, 1, 7), 0.049, interp_method="LINEAR_ZERO", scenario_id="UP10", model_id="M2"),
            CurveKnot("USD_DISC_EUR", 0, dt.date(2027, 1, 7), 0.036, interp_method="LOG_LINEAR_DF", scenario_id="UP10", model_id="M1"),
            CurveKnot("USD_DISC_EUR", 1, dt.date(2028, 1, 7), 0.041, interp_method="LOG_LINEAR_DF", scenario_id="UP10", model_id="M1"),
            CurveKnot("USD_DISC_EUR", 2, dt.date(2029, 1, 7), 0.044, interp_method="LOG_LINEAR_DF", scenario_id="UP10", model_id="M1"),
            CurveKnot("USD_DISC_EUR", 0, dt.date(2027, 1, 7), 0.035, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M2"),
            CurveKnot("USD_DISC_EUR", 1, dt.date(2028, 1, 7), 0.040, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M2"),
            CurveKnot("USD_DISC_EUR", 2, dt.date(2029, 1, 7), 0.043, interp_method="LINEAR_ZERO", scenario_id="BASE", model_id="M2"),
            CurveKnot("USD_DISC_EUR", 0, dt.date(2027, 1, 7), 0.036, interp_method="LINEAR_ZERO", scenario_id="UP10", model_id="M2"),
            CurveKnot("USD_DISC_EUR", 1, dt.date(2028, 1, 7), 0.041, interp_method="LINEAR_ZERO", scenario_id="UP10", model_id="M2"),
            CurveKnot("USD_DISC_EUR", 2, dt.date(2029, 1, 7), 0.044, interp_method="LINEAR_ZERO", scenario_id="UP10", model_id="M2"),
        )
        bindings = (
            DiscountBinding("USD", "USD_OIS", csa="USD", model_id="M1"),
            DiscountBinding("USD", "USD_DISC_EUR", csa="EUR", model_id="M1"),
            DiscountBinding("USD", "USD_OIS", csa="USD", model_id="M2"),
            DiscountBinding("USD", "USD_DISC_EUR", csa="EUR", model_id="M2"),
        )
        idx_bindings = (
            IndexBinding("USD-TERM-3M", "USD_OIS", model_id="M1"),
            IndexBinding("USD-TERM-3M", "USD_OIS", model_id="M2"),
        )
        market = MarketData(
            scenarios=(ScenarioRow("BASE", val_date), ScenarioRow("UP10", val_date)),
            curve_knots=knots_base,
            discount_bindings=bindings,
            index_bindings=idx_bindings,
        )

        # A term coupon whose fixing date is the valuation date, with no fixing supplied: still projected that day (a
        # fixing arrives a little after its time), and MISSING_FIXING from the following day (the fixing rule, 2026-12-03)
        seasoned_cfs = expand_swap_to_cashflows(
            SwapSpec("SW_SEASONED", "USD", dt.date(2026, 1, 6), mat, 10_000_000.0, fixed_rate=0.04, csa="USD", rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        same_day = run_pure_cashflow_pvs(seasoned_cfs, market)
        self.assertTrue(same_day and all(math.isfinite(v) for v in same_day.values()))
        following = val_date + dt.timedelta(days=1)
        next_day_market = MarketData(
            scenarios=(ScenarioRow("BASE", following), ScenarioRow("UP10", following)),
            curve_knots=knots_base,
            discount_bindings=bindings,
            index_bindings=idx_bindings,
        )
        with self.assertRaisesRegex(Exception, "MISSING_FIXING"):
            run_pure_cashflow_pvs(seasoned_cfs, next_day_market)

        # Unseasoned TERM_INDEX (fixingDate > val_date) whose observation period started before val_date fails loudly
        past_start_unseasoned = CashflowRow(
            trade_id="SW_PAST_OBS",
            leg_id="FLOAT",
            cf_idx=0,
            ccy="USD",
            csa="USD",
            coupon_type="TERM_INDEX",
            rate_index="USD-TERM-3M",
            accrual_start_date=dt.date(2025, 12, 1),
            accrual_end_date=dt.date(2026, 3, 2),
            fixing_date=dt.date(2026, 1, 12),
            obs_start_date=dt.date(2025, 12, 1),
            obs_end_date=dt.date(2026, 3, 2),
            pay_date=dt.date(2026, 3, 2),
            dcf=0.25,
            obs_dcf=0.25,
            notional=10_000_000.0,
            fixed_rate=0.0,
            spread=0.0,
            pay_receive=1.0,
        )
        with self.assertRaisesRegex(Exception, "INVALID_CASHFLOW"):
            run_pure_cashflow_pvs([past_start_unseasoned], market)

        probe_swap = SwapSpec("SW_PAR", "USD", eff, mat, 10_000_000.0, fixed_rate=0.04, csa="USD", rate_index="USD-TERM-3M")
        cfs = expand_swap_to_cashflows(probe_swap, calendars=self.calendars, valuation_date=val_date)
        pvs = run_pure_cashflow_pvs(cfs, market)

        # Zero fixed-rate float PV vs unit-rate fixed PV: check M1 payer gains when rates rise +10bp
        base_m1 = pvs[("M1", "BASE", "SW_PAR", "USD", "USD")]
        up10_m1 = pvs[("M1", "UP10", "SW_PAR", "USD", "USD")]
        self.assertGreater(up10_m1, base_m1)
        # M1 (LOG_LINEAR_DF) and M2 (LINEAR_ZERO) share UP10 scenario and both produce finite distinct PVs
        self.assertIn(("M2", "BASE", "SW_PAR", "USD", "USD"), pvs)
        self.assertIn(("M2", "UP10", "SW_PAR", "USD", "USD"), pvs)
        self.assertNotAlmostEqual(pvs[("M1", "BASE", "SW_PAR", "USD", "USD")], pvs[("M2", "BASE", "SW_PAR", "USD", "USD")], places=4)

        # Par swap check using closed-form DF ratio at start/end of single-curve swap
        fixed_dates = sorted({r.pay_date for r in cfs if r.coupon_type == "FIXED"})
        df_map = run_pure_discount_factors(
            market,
            [DfTarget("USD_OIS", d, "BASE", "M1") for d in [eff, *fixed_dates]],
        )
        float_pv_par = 10_000_000.0 * (df_map[("M1", "BASE", "USD_OIS", eff)] - df_map[("M1", "BASE", "USD_OIS", fixed_dates[-1])])
        annuity = sum(10_000_000.0 * r.dcf * df_map[("M1", "BASE", "USD_OIS", r.pay_date)] for r in cfs if r.coupon_type == "FIXED")
        par_rate = float_pv_par / annuity
        par_cfs = expand_swap_to_cashflows(
            SwapSpec("SW_EXACT_PAR", "USD", eff, mat, 10_000_000.0, fixed_rate=par_rate, csa="USD", rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        par_npv = run_pure_cashflow_pvs(par_cfs, market)[("M1", "BASE", "SW_EXACT_PAR", "USD", "USD")]
        self.assertAlmostEqual(par_npv, 0.0, places=6)

        # Dual-CSA comparison on EUR collateral
        eur_csa_cfs = expand_swap_to_cashflows(
            SwapSpec("SW_EUR_CSA", "USD", eff, mat, 10_000_000.0, fixed_rate=0.04, csa="EUR", rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        eur_pvs = run_pure_cashflow_pvs(eur_csa_cfs, market)
        self.assertIn(("M1", "BASE", "SW_EUR_CSA", "USD", "EUR"), eur_pvs)
        self.assertNotAlmostEqual(eur_pvs[("M1", "BASE", "SW_EUR_CSA", "USD", "EUR")], base_m1, places=2)

    def test_rolling_guards_duplicate_keys_calendars_and_hand_computed_pv(self) -> None:
        # P1 at rolling + float_freq vs index tenor mismatch + CashflowRow validation
        with self.assertRaises(ValueError):
            SwapSpec("SW_LAG", "USD", dt.date(2026, 1, 6), dt.date(2027, 1, 6), 1_000_000.0, 0.04, fixing_lag_days=2)
        with self.assertRaises(ValueError):
            expand_swap_to_cashflows(
                SwapSpec("SW_MISMATCH", "USD", dt.date(2026, 1, 6), dt.date(2027, 1, 6), 1_000_000.0, 0.04, float_freq="6M", rate_index="USD-TERM-3M"),
                calendars=self.calendars,
            )
        for bad_pr in (0.0, 2.0):
            with self.assertRaises(ValueError):
                CashflowRow(
                    "T1", "FIXED", 0, "USD", "USD", "FIXED", None,
                    dt.date(2026, 1, 6), dt.date(2027, 1, 6), None, None, None, dt.date(2027, 1, 6),
                    1.0, None, 1_000_000.0, 0.04, 0.0, bad_pr,
                )

        # String "false" in load_calendars_from_pure must parse as False, and gap years must raise ValueError
        gap_cals_tbl = {
            "CALENDAR_ID": ["TST", "OFF"],
            "CALENDAR_NAME": ["Test", "Off"],
            "FINANCIAL_CENTRE": ["NYC", "NYC"],
            "COUNTRY_CODE": ["US", "US"],
            "TIME_ZONE": ["UTC", "UTC"],
            "WEEKEND_DAYS": ["SAT,SUN", "SAT,SUN"],
            "IS_ACTIVE": ["true", "false"],
        }
        gap_hols_tbl = {
            "HOLIDAY_ID": ["H25", "H27", "HALF"],
            "CALENDAR_ID": ["TST", "TST", "TST"],
            "HOLIDAY_DATE": [dt.date(2025, 1, 1), dt.date(2027, 1, 1), dt.date(2025, 12, 24)],
            "HOLIDAY_YEAR": [2025, 2027, 2025],
            "HOLIDAY_NAME": ["NY25", "NY27", "Eve"],
            "IS_OBSERVED": ["true", "true", "true"],
            "IS_HALF_DAY": ["false", "false", "true"],
        }
        loaded_gap = load_calendars_from_pure(gap_cals_tbl, gap_hols_tbl)
        self.assertEqual(list(loaded_gap.keys()), ["TST"])
        self.assertTrue(loaded_gap["TST"].is_business_day(dt.date(2025, 12, 24)))
        self.assertFalse(loaded_gap["TST"].is_business_day(dt.date(2027, 1, 1)))
        with self.assertRaisesRegex(ValueError, "gap year"):
            loaded_gap["TST"].is_business_day(dt.date(2026, 6, 15))

        # P2 duplicate primary keys across all registered tables raise DUPLICATE_KEY
        val_date = dt.date(2026, 1, 2)
        base_cf = CashflowRow(
            "HAND1", "FIXED", 0, "USD", "USD", "FIXED", None,
            dt.date(2026, 1, 2), dt.date(2027, 1, 2), None, None, None, dt.date(2027, 1, 2),
            1.0, None, 1_000_000.0, 0.045, 0.0, -1.0,
        )
        flt_cf = CashflowRow(
            "HAND1", "FLOAT", 0, "USD", "USD", "TERM_INDEX", "USD-TERM-3M",
            dt.date(2026, 1, 2), dt.date(2027, 1, 2), dt.date(2026, 1, 5), dt.date(2026, 1, 2), dt.date(2027, 1, 2), dt.date(2027, 1, 2),
            1.0, 1.0, 1_000_000.0, 0.0, 0.002, 1.0,
        )
        base_knots = (
            CurveKnot("USD_OIS", 0, dt.date(2026, 7, 3), 0.05, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("USD_OIS", 1, dt.date(2027, 1, 2), 0.05, "LOG_LINEAR_DF", "BASE", "M1"),
        )
        base_mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=base_knots,
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),),
        )
        for bad_cfs, bad_mkt in (
            ([base_cf, base_cf], base_mkt),
            ([base_cf], MarketData(base_mkt.scenarios, base_knots, base_mkt.discount_bindings + base_mkt.discount_bindings, base_mkt.index_bindings)),
            ([base_cf], MarketData(base_mkt.scenarios, base_knots, base_mkt.discount_bindings, base_mkt.index_bindings + base_mkt.index_bindings)),
            ([base_cf], MarketData(base_mkt.scenarios + base_mkt.scenarios, base_knots, base_mkt.discount_bindings, base_mkt.index_bindings)),
            ([base_cf], MarketData(base_mkt.scenarios, base_knots + (base_knots[0],), base_mkt.discount_bindings, base_mkt.index_bindings)),
        ):
            with self.assertRaisesRegex(ValueError, "DUPLICATE_KEY"):
                run_pure_cashflow_pvs(bad_cfs, bad_mkt)

        # Verify Pure itself raises DUPLICATE_KEY / CURVE_KNOT_INVALID over unconstrained ll.Frames
        import legend_lite as ll
        from pricing.engines.pure_runner import _CASHFLOW_PVS_QUERY, _get_plan, _rows_to_table

        plan, schemas = _get_plan("cashflow_pvs", _CASHFLOW_PVS_QUERY)
        # the same key twice, and the same key under another CSA: Pure counts duplicates on (tradeId, legId, cfIdx)
        # alone, so a row that differs only in CCY or CSA is still a duplicate (review N1, 2026-12-01)
        other_csa_cf = CashflowRow(
            "HAND1", "FIXED", 0, "USD", "EUR", "FIXED", None,
            dt.date(2026, 1, 2), dt.date(2027, 1, 2), None, None, None, dt.date(2027, 1, 2),
            1.0, None, 1_000_000.0, 0.045, 0.0, -1.0,
        )
        for dup_rows in ([base_cf, base_cf], [base_cf, other_csa_cf]):
            frames = ll.Frames()
            try:
                frames.register("PR_SCENARIO", _rows_to_table((s.to_record() for s in base_mkt.scenarios), schemas["PR_SCENARIO"]))
                frames.register("MM_CURVE_KNOT", _rows_to_table((k.to_record() for k in base_knots), schemas["MM_CURVE_KNOT"]))
                frames.register("MM_DISCOUNT_BINDING", _rows_to_table((b.to_record() for b in (*base_mkt.discount_bindings, DiscountBinding("USD", "USD_OIS", "EUR", "M1"))), schemas["MM_DISCOUNT_BINDING"]))
                frames.register("MM_INDEX_BINDING", _rows_to_table((b.to_record() for b in base_mkt.index_bindings), schemas["MM_INDEX_BINDING"]))
                frames.register("PR_CASHFLOW", _rows_to_table((c.to_record() for c in dup_rows), schemas["PR_CASHFLOW"]))
                frames.register("MD_FIXING", _rows_to_table([], schemas["MD_FIXING"]))
                frames.register("MD_FIXING_TIME", _rows_to_table([], schemas["MD_FIXING_TIME"]))
                frames.register("PR_OIS_OBS", _rows_to_table([], schemas["PR_OIS_OBS"]))
                frames.register("MM_CONVEXITY_ADJ", _rows_to_table([], schemas["MM_CONVEXITY_ADJ"]))
                with frames.serving():
                    with self.assertRaisesRegex(Exception, "DUPLICATE_KEY"):
                        frames.run(plan)
            finally:
                frames.close()

        # Hand-computed 1-period swap PV on flat 5% continuous zero curve (exp(-0.05 * days/365))
        pvs = run_pure_cashflow_pvs([base_cf, flt_cf], base_mkt)
        p1y = math.exp(-0.05 * 365.0 / 365.0)
        expected = 1_000_000.0 * (((1.0 / p1y - 1.0) + 0.002) - 0.045) * 1.0 * p1y
        self.assertAlmostEqual(pvs[("M1", "BASE", "HAND1", "USD", "USD")], expected, places=7)

    def test_multi_dialect_sql_compilation_and_sizes(self) -> None:
        dialects = ("DuckDB", "H2", "SQLite", "Postgres", "Snowflake", "BigQuery", "Databricks", "ClickHouse", "Trino")
        sizes: dict[str, int] = {}
        for d in dialects:
            sql = compile_pricing_sql("pricing::cashflowPvs()", d)
            self.assertIn("pr_cashflow", sql.lower(), f"Missing PR_CASHFLOW scan for dialect {d}")
            sizes[d] = len(sql.encode("utf-8"))
        # Measured SQL sizes (2026-12-01, with curve layers and OIS futures): DuckDB 44,942 B, SQLite 46,019 B,
        # H2 55,366 B (the earlier version of this slice measured 62,200 / 62,881 / 78,856 B under 64 / 65 / 81 KB)
        # 2026-12-03, the fixing rule (the owner's ruling: a fixing is read from its time, required from the following
        # day): the query joins each fixing's time for term coupons and for daily observations, and looks up one more
        # discount factor for days accrued but not yet published; the pins move up with it
        # 2026-12-03, left-only interpolation (the owner's rule: a discount factor has no risk to a knot right of its
        # segment; the symmetric splines are removed): QUAD_LOCAL is written by the database from its knots, so a
        # segment carries the knot before it. Measured 50,979 to 52,628 B on DuckDB (SQLite 58,868, H2 64,718); the
        # pins move from 52,000 / 58,000 / 63,500 with it
        # 2026-12-03, pricing::discountFactorFacts (a refusal is data, raised where its answer is joined back; a
        # cashflow's key is counted before the lookup; a scenario loaded twice is refused by the lookup): measured
        # DuckDB 52,628 to 53,481 B, SQLite 58,868 to 62,081 B, H2 64,718 to 65,637 B; the pins move from 53,500 / 59,500 / 65,500 with it
        self.assertLess(sizes["DuckDB"], 54_500, f"DuckDB SQL grew unexpectedly: {sizes}")
        self.assertLess(sizes["SQLite"], 63_000, f"SQLite SQL grew unexpectedly: {sizes}")
        self.assertLess(sizes["H2"], 66_500, f"H2 SQL grew unexpectedly: {sizes}")


class StencilRiskTest(unittest.TestCase):
    """Verify batched scenario-stencil DV01, Gamma, KR01 additivity, cross-Gamma, and multi-model comparisons."""

    def test_zero_coupon_closed_form_dv01_gamma_additivity_and_cross_gamma(self) -> None:
        val_date = dt.date(2026, 1, 2)
        k0 = dt.date(2027, 1, 2)
        k1 = dt.date(2028, 1, 2)
        k2 = dt.date(2029, 1, 2)
        # Cashflow placed strictly between k0 and k1 so both pillars move its integrated rate
        pay = dt.date(2027, 7, 3)

        zc_cf = (
            CashflowRow(
                trade_id="ZC_1",
                leg_id="FIXED",
                cf_idx=0,
                ccy="USD",
                csa="USD",
                coupon_type="FIXED",
                rate_index=None,
                accrual_start_date=val_date,
                accrual_end_date=pay,
                fixing_date=None,
                obs_start_date=None,
                obs_end_date=None,
                pay_date=pay,
                dcf=1.0,
                obs_dcf=None,
                notional=10_000_000.0,
                fixed_rate=1.0,
                spread=0.0,
                pay_receive=1.0,
            ),
        )
        market = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, k0, 0.040, "LOG_LINEAR_DF", "BASE", "M_LLDF"),
                CurveKnot("USD_OIS", 1, k1, 0.045, "LOG_LINEAR_DF", "BASE", "M_LLDF"),
                CurveKnot("USD_OIS", 2, k2, 0.048, "LOG_LINEAR_DF", "BASE", "M_LLDF"),
                CurveKnot("USD_OIS", 0, k0, 0.040, "LINEAR_ZERO", "BASE", "M_LINZ"),
                CurveKnot("USD_OIS", 1, k1, 0.045, "LINEAR_ZERO", "BASE", "M_LINZ"),
                CurveKnot("USD_OIS", 2, k2, 0.048, "LINEAR_ZERO", "BASE", "M_LINZ"),
            ),
            discount_bindings=(
                DiscountBinding("USD", "USD_OIS", "USD", "M_LLDF"),
                DiscountBinding("USD", "USD_OIS", "USD", "M_LINZ"),
            ),
        )

        k0_name, k1_name, k2_name = (model_name("IR", "USD_OIS", "ZERO", tenor_label(val_date, k)) for k in (k0, k1, k2))
        self.assertEqual(k0_name, "MM~IR~USD-OIS~ZERO~1Y")
        self.assertEqual(CurveZeroRateMap(market).param_ids, (k0_name, k1_name, k2_name))  # one name across both models

        report = run_risk_report(
            zc_cf,
            market,
            bump_bp=1.0,
            include_kr01=True,
            include_kr01_gamma=True,
            cross_gamma_pairs=[(k0_name, k1_name)],
        )
        # 1 BASE + 2 PAR + 6 KR + 4 XG = 13 shared scenarios across both models in ONE Pure call
        self.assertEqual(report.scenario_count, 13)

        t = (pay - val_date).days / 365.0
        for mid in ("M_LLDF", "M_LINZ"):
            tr = report.trades[(mid, "ZC_1", "USD", "USD")]
            # Exact PV = N * exp(-r(t) * t): under a +1bp parallel zero bump (both LOG_LINEAR_DF and LINEAR_ZERO shift I(t) by +1bp * t!)
            expected_dv01 = -t * tr.pv * 1e-4
            expected_gamma = (t * t) * tr.pv * 1e-8
            self.assertLess(abs(tr.parallel_dv01 - expected_dv01) / abs(expected_dv01), 1e-7)
            self.assertLess(abs(tr.parallel_gamma - expected_gamma) / abs(expected_gamma), 1e-4)

            # Exact KR01 additivity (to O(h^2) finite-difference discretization = ~2.5e-9 relative):
            self.assertLess(abs(sum(tr.kr01.values()) - tr.parallel_dv01) / abs(tr.parallel_dv01), 1e-8)
            # Zero sensitivity to k2 beyond pay date
            self.assertAlmostEqual(tr.kr01[k2_name], 0.0, places=10)

        # Cross-gamma analytical check on LOG_LINEAR_DF between k0 and k1:
        # I(t) = (1 - w)*r0*t0 + w*r1*t1 => dI/dr0 = (1-w)*t0, dI/dr1 = w*t1
        # d^2 PV / (dr0 dr1) = ((1-w)*t0) * (w*t1) * PV * 1e-8
        t0 = (k0 - val_date).days / 365.0
        t1 = (k1 - val_date).days / 365.0
        w = (t - t0) / (t1 - t0)
        tr_lldf = report.trades[("M_LLDF", "ZC_1", "USD", "USD")]
        expected_xg = ((1.0 - w) * t0) * (w * t1) * tr_lldf.pv * 1e-8
        actual_xg = tr_lldf.cross_gamma[(k0_name, k1_name)]
        self.assertGreater(actual_xg, 0.0)
        self.assertLess(abs(actual_xg - expected_xg) / abs(expected_xg), 1e-5)

        # Multi-model comparison: M_LLDF vs M_LINZ give different bucket KR01s over identical shocks
        tr_linz = report.trades[("M_LINZ", "ZC_1", "USD", "USD")]
        self.assertNotAlmostEqual(tr_lldf.kr01[k0_name], tr_linz.kr01[k0_name], places=2)

        # R1: unknown curve_ids / model_ids must raise KeyError (never silently return zero risk)
        with self.assertRaisesRegex(KeyError, "USD_TYPO"):
            run_risk_report(zc_cf, market, curve_ids=["USD_TYPO"], include_kr01=False)
        with self.assertRaisesRegex(KeyError, "USD_TYPO"):
            CurveZeroRateMap(market, curve_ids=["USD_TYPO"])

        # the generic engine underneath: any direction over named parameters, per unit of parameter, and a
        # sensitivity to parameters carried to the inputs they were fitted to by a Jacobian (the chain rule)
        knots = CurveZeroRateMap(market)
        front = Direction("FRONT", {k0_name: 1.0, k1_name: 1.0})
        seen: list[int] = []

        def values(m, scenario_ids):
            seen.append(len(scenario_ids))
            pvs = run_pure_cashflow_pvs(zc_cf, m)
            return {sid: {(mo, tr): pv for (mo, s, tr, _c, _a), pv in pvs.items() if s == sid} for sid in scenario_ids}

        sens = run_sensitivities(knots, market, values, directions=[front, *unit_directions(knots)])
        self.assertEqual(seen, [9])  # the base and an up and a down for each of four directions: one pricing run
        d = sens.delta[("M_LLDF", "ZC_1")]
        self.assertAlmostEqual(d["FRONT"], d[k0_name] + d[k1_name], delta=abs(d["FRONT"]) * 1e-7)
        # the public adapter for cashflow trades gives the engine the report's own numbers, per unit of parameter
        par = run_sensitivities(knots, market, cashflow_pv_values(zc_cf), directions=[parallel_direction(knots)])
        self.assertAlmostEqual(par.delta[("M_LLDF", "ZC_1", "USD", "USD")]["PARALLEL"] * 1e-4, tr_lldf.parallel_dv01, places=6)
        # cross pairs alone price only the directions they name: 1 base + 2 parallel + 2 x 2 named + 4 cross = 11
        only_xg = run_risk_report(zc_cf, market, include_kr01=False, cross_gamma_pairs=[(k0_name, k1_name)])
        self.assertEqual(only_xg.scenario_count, 11)
        self.assertAlmostEqual(d[k0_name] * 1e-4, tr_lldf.kr01[k0_name], delta=abs(tr_lldf.kr01[k0_name]) * 1e-9)
        quote_risk = chain_to_inputs(
            {k0_name: d[k0_name], k1_name: d[k1_name]},
            {k0_name: {"MD~IR~USD~OIS-SWAP~1Y": 1.0}, k1_name: {"MD~IR~USD~OIS-SWAP~1Y": 0.5, "MD~IR~USD~OIS-SWAP~2Y": 2.0}},
        )
        self.assertAlmostEqual(quote_risk["MD~IR~USD~OIS-SWAP~1Y"], d[k0_name] + 0.5 * d[k1_name], delta=1e-6)
        self.assertAlmostEqual(quote_risk["MD~IR~USD~OIS-SWAP~2Y"], 2.0 * d[k1_name], delta=1e-6)
        with self.assertRaisesRegex(KeyError, "no calibration Jacobian row"):
            chain_to_inputs({k2_name: 1.0}, {k0_name: {}})
        with self.assertRaisesRegex(KeyError, "NO_SUCH_MODEL"):
            run_risk_report(zc_cf, market, model_ids=["NO_SUCH_MODEL"], include_kr01=False)


class FixingsAndOisTest(unittest.TestCase):
    """Verify MD_FIXING, PR_OIS_OBS, seasoned TERM_INDEX, and G10 compounded OIS swaps."""

    @classmethod
    def setUpClass(cls) -> None:
        tables = generate_cc_tables(calendars=("USNY", "US_SOFR", "TARGET", "GBLO"), start_year=2025, end_year=2030)
        cls.calendars = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])

    def test_seasoned_term_swap_and_future_ois_swaps_g10(self) -> None:
        val_date = dt.date(2026, 1, 8)
        knots = (
            CurveKnot("USD_OIS", 0, dt.date(2026, 7, 8), 0.041, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("USD_OIS", 1, dt.date(2027, 1, 8), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("USD_OIS", 2, dt.date(2028, 1, 8), 0.047, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("EUR_OIS", 0, dt.date(2027, 1, 8), 0.032, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("EUR_OIS", 1, dt.date(2028, 1, 8), 0.034, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("GBP_OIS", 0, dt.date(2027, 1, 8), 0.045, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("GBP_OIS", 1, dt.date(2028, 1, 8), 0.046, "LOG_LINEAR_DF", "BASE", "M1"),
        )
        fixings = (FixingRow("USD-TERM-3M", dt.date(2026, 1, 6), 0.0432),)
        market = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=knots,
            discount_bindings=(
                DiscountBinding("USD", "USD_OIS", "USD", "M1"),
                DiscountBinding("EUR", "EUR_OIS", "EUR", "M1"),
                DiscountBinding("GBP", "GBP_OIS", "GBP", "M1"),
            ),
            index_bindings=(
                IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),
                IndexBinding("USD-SOFR", "USD_OIS", "M1"),
                IndexBinding("EUR-ESTR", "EUR_OIS", "M1"),
                IndexBinding("GBP-SONIA", "GBP_OIS", "M1"),
            ),
            fixings=fixings,
        )

        # Seasoned 3M IRS started 2026-01-08 with fixingDate 2026-01-06 <= val_date 2026-01-08
        irs_cfs = expand_swap_to_cashflows(
            SwapSpec("IRS_SEAS", "USD", dt.date(2026, 1, 8), dt.date(2027, 1, 8), 1_000_000.0, 0.042, rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        irs_pvs = run_pure_cashflow_pvs(irs_cfs, market)
        self.assertIn(("M1", "BASE", "IRS_SEAS", "USD", "USD"), irs_pvs)

        # Future SOFR, ESTR, SONIA OIS swaps (starting 2026-01-12 > val_date)
        sofr_cfs, sofr_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec("OIS_USD", "USD", dt.date(2026, 1, 12), dt.date(2028, 1, 12), 5_000_000.0, 0.043, lookback_days=2),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        self.assertNotEqual(sofr_obs, ())  # observation rows are contract facts: rolled for future periods too
        _, none_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec("OIS_USD", "USD", dt.date(2026, 1, 12), dt.date(2028, 1, 12), 5_000_000.0, 0.043, lookback_days=2),
            calendars=self.calendars,
            valuation_date=val_date,
            emit_all_obs=False,
        )
        self.assertEqual(none_obs, ())  # by explicit choice a future coupon telescopes without rows
        estr_cfs, estr_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec("OIS_EUR", "EUR", dt.date(2026, 1, 12), dt.date(2028, 1, 12), 5_000_000.0, 0.033),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        sonia_cfs, sonia_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec("OIS_GBP", "GBP", dt.date(2026, 1, 12), dt.date(2028, 1, 12), 5_000_000.0, 0.045),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        pvs = run_pure_cashflow_pvs(sofr_cfs + estr_cfs + sonia_cfs, market, ois_obs=sofr_obs + estr_obs + sonia_obs)
        self.assertIn(("M1", "BASE", "OIS_USD", "USD", "USD"), pvs)
        self.assertIn(("M1", "BASE", "OIS_EUR", "EUR", "EUR"), pvs)
        self.assertIn(("M1", "BASE", "OIS_GBP", "GBP", "GBP"), pvs)

    def test_partially_fixed_sofr_ois_lookback_and_risk_stencil(self) -> None:
        val_date = dt.date(2026, 1, 15)
        eff = dt.date(2026, 1, 12)
        mat = dt.date(2026, 4, 13)
        ois_cfs, ois_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec(
                "OIS_PARTIAL",
                "USD",
                eff,
                mat,
                10_000_000.0,
                fixed_rate=0.04,
                fixed_freq="1Y",
                float_freq="1Y",
                lookback_days=2,
                observation_shift=True,
                lockout_days=1,
            ),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        self.assertGreater(len(ois_obs), 50)
        hist_obs = [o for o in ois_obs if o.fixing_date < val_date]
        self.assertGreaterEqual(len(hist_obs), 3)

        fixings = tuple(
            FixingRow("USD-SOFR", d, 0.0415 + 0.0002 * i)
            for i, d in enumerate(sorted({o.fixing_date for o in hist_obs}))
        )
        market = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2026, 7, 15), 0.042, "LOG_LINEAR_DF", "BASE", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 1, 15), 0.045, "LOG_LINEAR_DF", "BASE", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-SOFR", "USD_OIS", "M1"),),
            fixings=fixings,
        )
        pvs = run_pure_cashflow_pvs(ois_cfs, market, ois_obs=ois_obs)

        fix_map = {f.fixing_date: f.fixing_rate for f in fixings}
        realized = 1.0
        for o in hist_obs:
            realized *= 1.0 + fix_map[o.fixing_date] * o.weight_dcf
        flt_row = [r for r in ois_cfs if r.coupon_type == "OIS_COMPOUNDED"][0]
        fix_row = [r for r in ois_cfs if r.coupon_type == "FIXED"][0]
        dfs = run_pure_discount_factors(
            market,
            [DfTarget("USD_OIS", flt_row.obs_end_date, "BASE", "M1"), DfTarget("USD_OIS", flt_row.pay_date, "BASE", "M1")],
        )
        df_end = dfs[("M1", "BASE", "USD_OIS", flt_row.obs_end_date)]
        df_pay = dfs[("M1", "BASE", "USD_OIS", flt_row.pay_date)]
        expected_flt = 10_000_000.0 * ((realized / df_end - 1.0) / flt_row.obs_dcf) * flt_row.dcf * df_pay
        expected_fix = -10_000_000.0 * 0.04 * fix_row.dcf * df_pay
        self.assertAlmostEqual(pvs[("M1", "BASE", "OIS_PARTIAL", "USD", "USD")], expected_flt + expected_fix, places=6)

        # Risk stencil over seasoned OIS runs cleanly end-to-end (payer swap has positive DV01)
        risk = run_risk_report(ois_cfs, market, ois_obs=ois_obs)
        self.assertGreater(risk.trades[("M1", "OIS_PARTIAL", "USD", "USD")].parallel_dv01, 0.0)

        # P2: duplicate MD_FIXING and PR_OIS_OBS refused
        with self.assertRaisesRegex(ValueError, "DUPLICATE_KEY"):
            run_pure_cashflow_pvs(
                ois_cfs,
                MarketData(market.scenarios, market.curve_knots, market.discount_bindings, market.index_bindings, fixings + (fixings[0],)),
                ois_obs=ois_obs,
            )
        with self.assertRaisesRegex(ValueError, "DUPLICATE_KEY"):
            run_pure_cashflow_pvs(ois_cfs, market, ois_obs=ois_obs + (ois_obs[0],))

    def test_a_fixing_is_read_from_its_time_and_required_from_the_following_day(self) -> None:
        # The fixing rule (the owner, 2026-12-03), stepped through a day: before the fixing time the coupon is projected
        # off the curve, whether or not a fixing is in the table (no look-ahead); from the fixing time a supplied fixing
        # is used; with none supplied the coupon is still projected until the following day; from then it is missing
        from zoneinfo import ZoneInfo

        from pricing.market.fixing_times import fixing_time_row

        def utc(y: int, m: int, d: int, hh: int, mm: int, zone: str) -> dt.datetime:
            return dt.datetime(y, m, d, hh, mm, tzinfo=ZoneInfo(zone)).astimezone(dt.UTC).replace(tzinfo=None)

        knots = (
            CurveKnot("USD_OIS", 0, dt.date(2026, 7, 8), 0.041, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("USD_OIS", 1, dt.date(2027, 1, 8), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
        )

        def market(valuation_date: dt.date, as_of: dt.datetime, fixings: tuple) -> MarketData:
            return MarketData(
                scenarios=(ScenarioRow("BASE", valuation_date, as_of),),
                curve_knots=knots,
                discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
                index_bindings=(IndexBinding("USD-TERM-3M", "USD_OIS", "M1"), IndexBinding("USD-SOFR", "USD_OIS", "M1")),
                fixings=fixings,
            )

        def both(cfs, mkt, obs=()):  # the database, checked against the oracle
            pure = run_pure_cashflow_pvs(cfs, mkt, ois_obs=obs)
            ref = oracle_cashflow_pvs(cfs, mkt, ois_obs=obs)
            self.assertEqual(set(pure), set(ref))
            for k in ref:
                self.assertAlmostEqual(pure[k], ref[k], places=6)
            return next(iter(pure.values()))

        # --- a term coupon fixing on Thursday 2026-01-08 (Term SOFR: 05:00 Chicago that day)
        fix_day = dt.date(2026, 1, 8)
        term = CashflowRow(
            "TERM", "FLOAT", 0, "USD", "USD", "TERM_INDEX", "USD-TERM-3M", dt.date(2026, 1, 12), dt.date(2026, 4, 13),
            fix_day, dt.date(2026, 1, 12), dt.date(2026, 4, 13), dt.date(2026, 4, 13), 0.25, 0.25, 10_000_000.0, 0.0, 0.0, 1.0,
        )
        self.assertEqual(fixing_time_row("USD-TERM-3M", fix_day).fixing_ts, utc(2026, 1, 8, 5, 0, "America/Chicago"))
        high = (FixingRow("USD-TERM-3M", fix_day, 0.0900),)  # far from the curve's forward, so reading it shows
        before, after = utc(2026, 1, 8, 4, 0, "America/Chicago"), utc(2026, 1, 8, 6, 0, "America/Chicago")
        projected = both([term], market(fix_day, before, ()))
        self.assertAlmostEqual(both([term], market(fix_day, before, high)), projected, places=6)  # supplied early: not read
        fixed = both([term], market(fix_day, after, high))
        p_pay = math.exp(-0.041 * (term.pay_date - fix_day).days / 365.0)  # flat at the first knot's rate before it
        self.assertAlmostEqual(fixed, 10_000_000.0 * 0.09 * 0.25 * p_pay, places=6)
        self.assertGreater(fixed, 1.5 * projected)
        self.assertAlmostEqual(both([term], market(fix_day, after, ())), projected, places=6)  # due, not supplied: projected
        next_day = dt.date(2026, 1, 9)
        with self.assertRaisesRegex(Exception, "MISSING_FIXING"):
            run_pure_cashflow_pvs([term], market(next_day, utc(2026, 1, 9, 9, 0, "America/New_York"), ()))
        with self.assertRaisesRegex(ValueError, "MISSING_FIXING"):
            oracle_cashflow_pvs([term], market(next_day, utc(2026, 1, 9, 9, 0, "America/New_York"), ()))

        # --- an overnight coupon: Wednesday 2026-01-07's SOFR is published Thursday 08:00 New York
        cfs, obs = expand_ois_swap_to_cashflows(
            OisSwapSpec("OIS", "USD", dt.date(2026, 1, 5), dt.date(2026, 4, 6), 10_000_000.0, fixed_rate=0.04, fixed_freq="1Y", float_freq="1Y"),
            calendars=self.calendars,
        )
        history = tuple(FixingRow("USD-SOFR", d, 0.0410) for d in (dt.date(2026, 1, 5), dt.date(2026, 1, 6)))
        wednesday = (FixingRow("USD-SOFR", dt.date(2026, 1, 7), 0.0900),)
        thursday = dt.date(2026, 1, 8)
        early, late = utc(2026, 1, 8, 7, 0, "America/New_York"), utc(2026, 1, 8, 9, 0, "America/New_York")
        unpublished = both(cfs, market(thursday, early, history), obs)  # Wednesday's day accrued, projected off the curve
        self.assertAlmostEqual(both(cfs, market(thursday, early, history + wednesday), obs), unpublished, places=6)
        published = both(cfs, market(thursday, late, history + wednesday), obs)
        self.assertGreater(published, unpublished + 500.0)  # one day at 9% against about 4% on 10M
        self.assertAlmostEqual(both(cfs, market(thursday, late, history), obs), unpublished, places=6)
        friday = dt.date(2026, 1, 9)
        with self.assertRaisesRegex(Exception, "MISSING_FIXING"):
            run_pure_cashflow_pvs(cfs, market(friday, utc(2026, 1, 9, 7, 0, "America/New_York"), history), ois_obs=obs)
        with self.assertRaisesRegex(ValueError, "MISSING_FIXING"):
            oracle_cashflow_pvs(cfs, market(friday, utc(2026, 1, 9, 7, 0, "America/New_York"), history), ois_obs=obs)

    def test_ois_lookback_no_shift_lockout_saturday_val_and_missing_obs_rows(self) -> None:
        # O1: Lookback 5 WITHOUT observation shift, 10m SOFR OIS started 2026-04-01, valued 2026-04-09
        val_lb = dt.date(2026, 4, 9)
        lb_cfs, lb_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec(
                "OIS_LB5",
                "USD",
                dt.date(2026, 4, 1),
                dt.date(2026, 7, 1),
                10_000_000.0,
                fixed_rate=0.04,
                fixed_freq="1Y",
                float_freq="1Y",
                lookback_days=5,
                observation_shift=False,
                lockout_days=0,
            ),
            calendars=self.calendars,
            valuation_date=val_lb,
        )
        lb_real_rows = [o for o in lb_obs if o.fixing_date < val_lb]
        stub_start = max(o.accrual_end_date for o in lb_real_rows)
        self.assertGreater(stub_start, val_lb)  # lookback without shift realizes accrual dates after val_lb

        lb_fixings = tuple(
            FixingRow("USD-SOFR", d, 0.042 + 0.0001 * i)
            for i, d in enumerate(sorted({o.fixing_date for o in lb_real_rows}))
        )
        lb_mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_lb),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2026, 10, 9), 0.043, "LOG_LINEAR_DF", "BASE", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 4, 9), 0.045, "LOG_LINEAR_DF", "BASE", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-SOFR", "USD_OIS", "M1"),),
            fixings=lb_fixings,
        )
        lb_pv = run_pure_cashflow_pvs(lb_cfs, lb_mkt, ois_obs=lb_obs)[("M1", "BASE", "OIS_LB5", "USD", "USD")]
        fix_map = {f.fixing_date: f.fixing_rate for f in lb_fixings}
        lb_real = 1.0
        for o in lb_real_rows:
            lb_real *= 1.0 + fix_map[o.fixing_date] * o.weight_dcf
        flt_row = [r for r in lb_cfs if r.coupon_type == "OIS_COMPOUNDED"][0]
        fix_row = [r for r in lb_cfs if r.coupon_type == "FIXED"][0]
        p_stub = math.exp(-0.043 * ((stub_start - val_lb).days / 365.0))
        p_end = math.exp(-0.043 * ((flt_row.obs_end_date - val_lb).days / 365.0))
        p_pay = math.exp(-0.043 * ((flt_row.pay_date - val_lb).days / 365.0))
        exp_lb_pv = (
            10_000_000.0 * (((lb_real * (p_stub / p_end) - 1.0) / flt_row.obs_dcf) * flt_row.dcf - 0.04 * fix_row.dcf) * p_pay
        )
        self.assertAlmostEqual(lb_pv, exp_lb_pv, places=6)

        # O1: Lockout 5 valued inside lockout window (2026-04-09 for period ending 2026-04-13)
        lk_cfs, lk_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec(
                "OIS_LK5",
                "USD",
                dt.date(2026, 1, 12),
                dt.date(2026, 4, 13),
                10_000_000.0,
                fixed_rate=0.04,
                fixed_freq="1Y",
                float_freq="1Y",
                lockout_days=5,
            ),
            calendars=self.calendars,
            valuation_date=val_lb,
        )
        lk_real_rows = [o for o in lk_obs if o.fixing_date < val_lb]
        self.assertEqual(max(o.accrual_end_date for o in lk_real_rows), dt.date(2026, 4, 13))
        lk_fixings = tuple(
            FixingRow("USD-SOFR", d, 0.042)
            for d in sorted({o.fixing_date for o in lk_real_rows})
        )
        lk_mkt = MarketData(
            lb_mkt.scenarios, lb_mkt.curve_knots, lb_mkt.discount_bindings, lb_mkt.index_bindings, fixings=lk_fixings
        )
        lk_pv = run_pure_cashflow_pvs(lk_cfs, lk_mkt, ois_obs=lk_obs)[("M1", "BASE", "OIS_LK5", "USD", "USD")]
        lk_real = 1.0
        for o in lk_real_rows:
            lk_real *= 1.0 + 0.042 * o.weight_dcf
        lk_flt = [r for r in lk_cfs if r.coupon_type == "OIS_COMPOUNDED"][0]
        lk_fix = [r for r in lk_cfs if r.coupon_type == "FIXED"][0]
        p_lk_pay = math.exp(-0.043 * ((lk_flt.pay_date - val_lb).days / 365.0))
        exp_lk_pv = (
            10_000_000.0 * (((lk_real - 1.0) / lk_flt.obs_dcf) * lk_flt.dcf - 0.04 * lk_fix.dcf) * p_lk_pay
        )
        self.assertAlmostEqual(lk_pv, exp_lk_pv, places=6)

        # O2: Saturday valuation (2026-01-17) across the MLK weekend. Friday's SOFR is not published until the next
        # weekday, so on Saturday the realised rows stop at Thursday's fixing (accrual to Friday 2026-01-16) though
        # Friday's fixing is in the table: it is not read before its time. The day accrued since Friday is projected
        # at the curve's rate over one day from the valuation date (the fixing rule, 2026-12-03)
        val_sat = dt.date(2026, 1, 17)
        sat_cfs, sat_obs = expand_ois_swap_to_cashflows(
            OisSwapSpec(
                "OIS_SAT",
                "USD",
                dt.date(2026, 1, 12),
                dt.date(2026, 4, 13),
                10_000_000.0,
                fixed_rate=0.04,
                fixed_freq="1Y",
                float_freq="1Y",
            ),
            calendars=self.calendars,
            valuation_date=val_sat,
        )
        sat_real_rows = [o for o in sat_obs if o.fixing_date < dt.date(2026, 1, 16)]
        sat_stub = max(o.accrual_end_date for o in sat_real_rows)
        self.assertEqual(sat_stub, dt.date(2026, 1, 16))
        sat_fixings = tuple(
            FixingRow("USD-SOFR", d, 0.0415) for d in sorted({o.fixing_date for o in sat_obs if o.fixing_date < val_sat})
        )
        self.assertIn(dt.date(2026, 1, 16), {f.fixing_date for f in sat_fixings})  # Friday's is supplied, and not read
        sat_mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_sat),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2026, 7, 17), 0.042, "LOG_LINEAR_DF", "BASE", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 1, 17), 0.045, "LOG_LINEAR_DF", "BASE", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-SOFR", "USD_OIS", "M1"),),
            fixings=sat_fixings,
        )
        sat_pv = run_pure_cashflow_pvs(sat_cfs, sat_mkt, ois_obs=sat_obs)[("M1", "BASE", "OIS_SAT", "USD", "USD")]
        sat_real = 1.0
        for o in sat_real_rows:
            sat_real *= 1.0 + 0.0415 * o.weight_dcf
        s_flt = [r for r in sat_cfs if r.coupon_type == "OIS_COMPOUNDED"][0]
        s_fix = [r for r in sat_cfs if r.coupon_type == "FIXED"][0]
        gap_growth = math.exp(0.042 * ((val_sat - sat_stub).days / 365.0))  # 1 / P(valuation + the days accrued)
        p_s_end = math.exp(-0.042 * ((s_flt.obs_end_date - val_sat).days / 365.0))
        p_s_pay = math.exp(-0.042 * ((s_flt.pay_date - val_sat).days / 365.0))
        exp_sat_pv = (
            10_000_000.0 * (((sat_real * gap_growth / p_s_end - 1.0) / s_flt.obs_dcf) * s_flt.dcf - 0.04 * s_fix.dcf) * p_s_pay
        )
        self.assertAlmostEqual(sat_pv, exp_sat_pv, places=6)

        # O3: Deleting first, middle, or last realized observation row must fail loudly with MISSING_FIXING
        sat_obs_list = list(sat_obs)
        last_real_idx = len(sat_real_rows) - 1
        for drop_idx in (0, 1, last_real_idx):
            incomplete = tuple(o for i, o in enumerate(sat_obs_list) if i != drop_idx)
            with self.assertRaisesRegex(Exception, "MISSING_FIXING"):
                run_pure_cashflow_pvs(sat_cfs, sat_mkt, ois_obs=incomplete)
        # S3: a missing FUTURE row is refused too -- the schedule is whole or it is not, whatever the fixing date
        self.assertGreater(len(sat_obs_list), last_real_idx + 3, "rolling emits the whole schedule by default")
        incomplete_future = tuple(o for i, o in enumerate(sat_obs_list) if i != last_real_idx + 2)
        with self.assertRaisesRegex(Exception, "MISSING_FIXING"):
            run_pure_cashflow_pvs(sat_cfs, sat_mkt, ois_obs=incomplete_future)
        with self.assertRaisesRegex(ValueError, "MISSING_FIXING"):
            oracle_cashflow_pvs(sat_cfs, sat_mkt, ois_obs=incomplete_future)


class CurveCalibrationAndOracleTest(unittest.TestCase):
    """Verify Pure-Newton curve calibration, independent test oracle parity, and 30-pillar speed."""

    @classmethod
    def setUpClass(cls) -> None:
        tables = generate_cc_tables(calendars=("USNY", "US_SOFR", "GBLO"), start_year=2025, end_year=2060)
        cls.calendars = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])
        _get_plan("cashflow_pvs", _CASHFLOW_PVS_QUERY)

    def test_dual_curve_calibration_and_independent_oracle_parity(self) -> None:
        val_date = dt.date(2026, 1, 2)
        eff = dt.date(2026, 1, 7)
        ois_quotes = [
            DepositQuote("OIS_3M", dt.date(2026, 4, 6), 0.0410, "USD", effective_date=eff),
            DepositQuote("OIS_6M", dt.date(2026, 7, 6), 0.0420, "USD", effective_date=eff),
            OisQuote("OIS_1Y", dt.date(2027, 1, 6), 0.0430, "USD", effective_date=eff),
            OisQuote("OIS_2Y", dt.date(2028, 1, 6), 0.0445, "USD", effective_date=eff),
            OisQuote("OIS_5Y", dt.date(2031, 1, 6), 0.0465, "USD", effective_date=eff),
        ]
        ois_res = calibrate_curve(
            ois_quotes,
            valuation_date=val_date,
            curve_id="USD_OIS",
            ccy="USD",
            calendars=self.calendars,
            interp_method="LOG_LINEAR_DF",
        )
        self.assertLess(ois_res.max_rel_residual, 1e-11)

        # Sequentially calibrate USD_3M projection curve using calibrated USD_OIS as discount curve
        sw_quotes = [
            SwapQuote("IRS_1Y", dt.date(2027, 1, 6), 0.0448, "USD", effective_date=eff),
            SwapQuote("IRS_2Y", dt.date(2028, 1, 6), 0.0462, "USD", effective_date=eff),
            SwapQuote("IRS_3Y", dt.date(2029, 1, 6), 0.0470, "USD", effective_date=eff),
            SwapQuote("IRS_5Y", dt.date(2031, 1, 6), 0.0485, "USD", effective_date=eff),
        ]
        proj_res = calibrate_curve(
            sw_quotes,
            valuation_date=val_date,
            curve_id="USD_3M",
            ccy="USD",
            calendars=self.calendars,
            base_market=ois_res.market_data,
            index_bindings=(IndexBinding("USD-TERM-3M", "USD_3M", DEFAULT_MODEL_ID),),
        )
        self.assertLess(proj_res.max_rel_residual, 1e-11)

        # Cross-check off-knot swap & seasoned OIS against independent plain-Python oracle.py
        off_knot_swap = expand_swap_to_cashflows(
            SwapSpec("PORT_1", "USD", dt.date(2026, 4, 15), dt.date(2029, 10, 15), 2_500_000.0, 0.045, rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        pure_pvs = run_pure_cashflow_pvs(off_knot_swap, proj_res.market_data)
        oracle_pvs = oracle_cashflow_pvs(off_knot_swap, proj_res.market_data)
        self.assertAlmostEqual(
            pure_pvs[(DEFAULT_MODEL_ID, "BASE", "PORT_1", "USD", "USD")],
            oracle_pvs[(DEFAULT_MODEL_ID, "BASE", "PORT_1", "USD", "USD")],
            places=8,
        )
        pure_dfs = run_pure_discount_factors(
            proj_res.market_data,
            [DfTarget("USD_OIS", dt.date(2029, 7, 15), "BASE", DEFAULT_MODEL_ID)],
        )
        self.assertAlmostEqual(
            pure_dfs[(DEFAULT_MODEL_ID, "BASE", "USD_OIS", dt.date(2029, 7, 15))],
            oracle_discount_factor(ois_res.knots, val_date, dt.date(2029, 7, 15)),
            places=12,
        )

    def test_30_pillar_ois_curve_calibration_benchmark(self) -> None:
        val_date = dt.date(2026, 1, 2)
        eff = dt.date(2026, 1, 6)
        tenors_months = [1, 2, 3, 6, 9] + [12 * y for y in range(1, 26)]
        self.assertEqual(len(tenors_months), 30)

        quotes = []
        for idx, m in enumerate(tenors_months):
            mat = add_tenor(eff, f"{m}M")
            par = 0.038 + 0.008 * (1.0 - pow(2.718281828459045, -m / 84.0))
            if m <= 9:
                quotes.append(DepositQuote(f"P30_{m}M", mat, par, "USD", effective_date=eff))
            else:
                quotes.append(OisQuote(f"P30_{m // 12}Y", mat, par, "USD", effective_date=eff))

        res = calibrate_curve(
            quotes,
            valuation_date=val_date,
            curve_id="USD_OIS_30",
            ccy="USD",
            calendars=self.calendars,
            interp_method="LOG_LINEAR_DF",
        )
        print(
            f"CALIBRATION_30_PILLAR_BENCHMARK: iters={res.iterations} elapsed_s={res.elapsed_seconds:.3f} max_rel={res.max_rel_residual:.2e}"
        )
        self.assertLess(res.max_rel_residual, 1e-10)
        self.assertLessEqual(res.iterations, 6)
        self.assertEqual(res.pricing_runs, res.iterations)  # one query per Newton iteration

    def test_a_fit_reads_its_markets_quotes_from_the_quote_table_by_name(self) -> None:
        # MD_QUOTE holds the number, the quote holds the instrument. A snapped market and a shocked one are two
        # markets of the same names; a fit of either reads its own rows, and the knots move as the Jacobian says.
        from pricing import QuoteRow, quote_rows, quotes_from_rows, shocked_quote_rows

        val_date = dt.date(2026, 1, 2)
        eff = dt.date(2026, 1, 6)
        quotes = [
            DepositQuote("D6M", dt.date(2026, 7, 6), 0.042, "USD", effective_date=eff),
            OisQuote("O1Y", dt.date(2027, 1, 6), 0.044, "USD", effective_date=eff, rate_index="USD-SOFR"),
            OisQuote("O2Y", dt.date(2028, 1, 6), 0.045, "USD", effective_date=eff, rate_index="USD-SOFR"),
        ]
        snap = quote_rows(quotes, "SNAP")
        self.assertEqual(
            [(r.market_id, r.name, r.value) for r in snap],
            [("SNAP", "MD~IR~USD~DEPO~6M", 0.042), ("SNAP", "MD~IR~USD~SOFR-SWAP~1Y", 0.044), ("SNAP", "MD~IR~USD~SOFR-SWAP~2Y", 0.045)],
        )
        h = 1e-5
        table = snap + shocked_quote_rows(snap, "SNAP", "UP_2Y", {"MD~IR~USD~SOFR-SWAP~2Y": h})
        self.assertEqual(quotes_from_rows(quotes, table, "SNAP"), tuple(quotes))
        moved = quotes_from_rows(quotes, table, "UP_2Y")
        self.assertEqual([q.fixed_rate for q in moved[1:]], [0.044, 0.045 + h])

        def fit(qs):
            return calibrate_curve(qs, valuation_date=val_date, curve_id="USD_OIS", ccy="USD", calendars=self.calendars, model_id="M1")

        base, up = fit(quotes_from_rows(quotes, table, "SNAP")), fit(moved)
        for (pid, row), k0, k1 in zip(base.quote_jacobian.items(), base.knots, up.knots):
            self.assertTrue(pid.startswith("MM~IR~USD-OIS~ZERO~"))
            self.assertAlmostEqual((k1.zero_rate - k0.zero_rate) / h, row["MD~IR~USD~SOFR-SWAP~2Y"], delta=1e-4)
        # refusals: a quote the market does not hold, a shift of a name it does not hold, a name held twice,
        # a model name in the quote table, two quotes of one name
        with self.assertRaises(KeyError):
            quotes_from_rows(quotes, table, "NOT_A_MARKET")
        with self.assertRaises(KeyError):
            shocked_quote_rows(snap, "SNAP", "X", {"MD~IR~USD~SOFR-SWAP~5Y": h})
        with self.assertRaises(ValueError):
            quotes_from_rows(quotes, snap + snap, "SNAP")
        with self.assertRaises(ValueError):
            QuoteRow("SNAP", "MM~IR~USD-OIS~ZERO~2Y", 0.04)
        with self.assertRaises(ValueError):
            quote_rows([quotes[1], quotes[1]], "SNAP")

    def test_fx_today_is_the_spot_quote_carried_back_from_the_spot_date(self) -> None:
        # The market quotes spot, which settles on the spot date; the model holds each currency's value today
        # (MM_FX_TODAY), the spot carried back over the two discount curves under one collateral.
        from pricing import FxSpotQuote, QuoteRow, fx_spot_date, fx_today_rate, fx_today_rows, quote_rows
        from pricing.engines.pure_runner import run_pure_discount_factors

        tables = generate_cc_tables(calendars=("USNY", "TARGET"), start_year=2025, end_year=2027)
        cals = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])
        us = cals["USNY"]
        # two business days on the non-USD currency's calendar; a New York holiday in between does not delay spot,
        # one on the spot date does; a holiday of the other currency in between does delay it
        self.assertFalse(us.is_business_day(dt.date(2026, 11, 26)))  # Thanksgiving, a business day in TARGET
        self.assertEqual(fx_spot_date(dt.date(2026, 11, 25), "EUR", "USD", cals), dt.date(2026, 11, 27))
        self.assertEqual(fx_spot_date(dt.date(2026, 11, 24), "EUR", "USD", cals), dt.date(2026, 11, 27))
        self.assertEqual(fx_spot_date(dt.date(2025, 12, 31), "USD", "EUR", cals), dt.date(2026, 1, 5))

        val = dt.date(2026, 1, 2)
        spot_date = fx_spot_date(val, "EUR", "USD", cals)
        self.assertEqual(spot_date, dt.date(2026, 1, 6))
        mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2027, 1, 4), 0.045, "LOG_LINEAR_DF"),
                CurveKnot("EUR_DISC_USD", 0, dt.date(2027, 1, 4), 0.020, "LOG_LINEAR_DF"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD"), DiscountBinding("EUR", "EUR_DISC_USD", "USD")),
        )
        spot = FxSpotQuote("EURUSD", "EUR", "USD", 1.10)
        self.assertEqual(quote_rows([spot], "SNAP"), (QuoteRow("SNAP", "MD~FX~EURUSD~SPOT", 1.10),))
        rows = fx_today_rows([spot], mkt, valuation_date=val, calendars=cals)
        self.assertEqual([(r.ccy, r.model_id, r.scenario_id) for r in rows], [("USD", DEFAULT_MODEL_ID, "BASE"), ("EUR", DEFAULT_MODEL_ID, "BASE")])
        self.assertEqual(rows[0].today_value, 1.0)
        dfs = run_pure_discount_factors(
            mkt, [DfTarget("USD_OIS", spot_date), DfTarget("EUR_DISC_USD", spot_date)]
        )
        df_usd, df_eur = dfs[(DEFAULT_MODEL_ID, "BASE", "USD_OIS", spot_date)], dfs[(DEFAULT_MODEL_ID, "BASE", "EUR_DISC_USD", spot_date)]
        self.assertAlmostEqual(rows[1].today_value, 1.10 * df_usd / df_eur, places=14)
        # USD rates are the higher, so a EUR for exchange today is worth less than one at spot
        self.assertLess(rows[1].today_value, 1.10)
        self.assertAlmostEqual(rows[1].today_value / 1.10, math.exp(-(0.045 - 0.020) * 4 / 365), places=9)
        # the same quote the other way round gives the same value; a cross, or a currency quoted twice, is refused
        other = fx_today_rows([FxSpotQuote("USDEUR", "USD", "EUR", 1 / 1.10)], mkt, valuation_date=val, calendars=cals)
        self.assertAlmostEqual(other[1].today_value, rows[1].today_value, places=14)
        with self.assertRaises(ValueError):
            fx_today_rows([FxSpotQuote("X", "EUR", "GBP", 0.85)], mkt, valuation_date=val, calendars=cals)
        with self.assertRaises(ValueError):
            fx_today_rows([spot, FxSpotQuote("USDEUR", "USD", "EUR", 0.9)], mkt, valuation_date=val, calendars=cals)
        # pricing reads the ratio of two rows; a currency with no row is refused
        priced = dataclasses.replace(mkt, fx_todays=rows)
        self.assertAlmostEqual(fx_today_rate(priced, "USD", "EUR"), 1.0 / rows[1].today_value, places=14)
        with self.assertRaises(KeyError):
            fx_today_rate(priced, "JPY", "USD")

    def test_quote_risk_is_knot_risk_through_the_calibration_jacobian(self) -> None:
        # Risk at two levels. Level 1: a trade's sensitivity to the model's own parameters, the fitted knots.
        # Level 2: the same risk carried back to the market quotes through the calibration's Jacobian. It is
        # checked the slow way: move one quote, fit again, reprice.
        val_date = dt.date(2026, 1, 2)
        eff = dt.date(2026, 1, 6)
        quotes = [
            DepositQuote("D6M", dt.date(2026, 7, 6), 0.042, "USD", effective_date=eff),
            OisQuote("O1Y", dt.date(2027, 1, 6), 0.044, "USD", effective_date=eff),
            OisQuote("O2Y", dt.date(2028, 1, 6), 0.045, "USD", effective_date=eff),
        ]
        self.assertEqual([q.name for q in quotes], ["MD~IR~USD~DEPO~6M", "MD~IR~USD~OIS-SWAP~1Y", "MD~IR~USD~OIS-SWAP~2Y"])

        def fit(qs):
            return calibrate_curve(qs, valuation_date=val_date, curve_id="USD_OIS", ccy="USD", calendars=self.calendars, model_id="M1")

        res = fit(quotes)
        self.assertEqual(set(res.quote_jacobian), {k for k in CurveZeroRateMap(res.market_data).param_ids})
        pay = dt.date(2027, 7, 6)
        trade = (
            CashflowRow(
                "ZC", "FIXED", 0, "USD", "USD", "FIXED", None, val_date, pay, None, None, None, pay,
                1.0, None, 10_000_000.0, 1.0, 0.0, 1.0,
            ),
        )
        key = ("M1", "ZC", "USD", "USD")
        report = run_risk_report(trade, res.market_data, include_kr01=True)
        knot_risk = {name: per_bp / 1e-4 for name, per_bp in report.trades[key].kr01.items()}  # per unit of rate
        quote_risk = chain_to_inputs(knot_risk, res.quote_jacobian)
        self.assertEqual(set(quote_risk), {q.name for q in quotes})
        h = 1e-5
        for i, q in enumerate(quotes):
            moved = list(quotes)
            moved[i] = q.shifted(q.quote_id, h)
            pv_moved = run_pure_cashflow_pvs(trade, fit(moved).market_data)[("M1", "BASE", "ZC", "USD", "USD")]
            refit = (pv_moved - report.trades[key].pv) / h
            self.assertAlmostEqual(quote_risk[q.name], refit, delta=1e-3 * max(abs(refit), 1.0) + 50.0, msg=q.name)
        # the trade pays between the 1Y and 2Y quotes, so those carry its risk
        self.assertGreater(abs(quote_risk[quotes[1].name]) + abs(quote_risk[quotes[2].name]), abs(quote_risk[quotes[0].name]))

    def test_deposit_day_count_defaults_and_multi_model_base_market_isolation(self) -> None:
        # B1: GBP DepositQuote defaults to ACT/365F, hand-computed zero rate matches exact log(1 + r*tau)/t
        val_date = dt.date(2026, 1, 2)
        gbp_mat = dt.date(2026, 7, 2)
        gbp_q = DepositQuote("GBP_6M", gbp_mat, 0.048, "GBP", effective_date=val_date)
        self.assertEqual(gbp_q.day_count, "ACT/365F")
        gbp_res = calibrate_curve(
            [gbp_q],
            valuation_date=val_date,
            curve_id="GBP_OIS",
            ccy="GBP",
            calendars=self.calendars,
        )
        t_gbp = (gbp_mat - val_date).days / 365.0
        expected_zero = math.log(1.0 + 0.048 * t_gbp) / t_gbp
        self.assertAlmostEqual(gbp_res.knots[0].zero_rate, expected_zero, places=10)

        # B2: Challenger model calibrated onto base_market stays isolated from BASE model's bindings
        usd_val = dt.date(2026, 1, 2)
        usd_eff = dt.date(2026, 1, 6)
        usd_quotes = [
            DepositQuote("D6M", dt.date(2026, 7, 6), 0.042, "USD", effective_date=usd_eff),
            OisQuote("O1Y", dt.date(2027, 1, 6), 0.044, "USD", effective_date=usd_eff),
        ]
        m1_res = calibrate_curve(
            usd_quotes,
            valuation_date=usd_val,
            curve_id="USD_OIS",
            ccy="USD",
            calendars=self.calendars,
            model_id="M1",
            interp_method="LOG_LINEAR_DF",
        )
        m2_res = calibrate_curve(
            usd_quotes,
            valuation_date=usd_val,
            curve_id="USD_OIS",
            ccy="USD",
            calendars=self.calendars,
            model_id="CHALLENGER",
            interp_method="LINEAR_ZERO",
            base_market=m1_res.market_data,
        )
        self.assertEqual({k.model_id for k in m2_res.market_data.curve_knots}, {"M1", "CHALLENGER"})
        self.assertEqual({b.model_id for b in m2_res.market_data.discount_bindings}, {"M1", "CHALLENGER"})

        # Conflicting valuation_date on same scenario_id raises ValueError; distinct scenario_id succeeds
        with self.assertRaises(ValueError):
            calibrate_curve(
                [DepositQuote("D6M_N", dt.date(2026, 7, 7), 0.043, "USD", effective_date=dt.date(2026, 1, 7))],
                valuation_date=dt.date(2026, 1, 5),
                curve_id="USD_OIS",
                ccy="USD",
                calendars=self.calendars,
                model_id="M1",
                scenario_id="BASE",
                base_market=m1_res.market_data,
            )
        day2_res = calibrate_curve(
            [DepositQuote("D6M_D2", dt.date(2026, 7, 7), 0.043, "USD", effective_date=dt.date(2026, 1, 7))],
            valuation_date=dt.date(2026, 1, 5),
            curve_id="USD_OIS",
            ccy="USD",
            calendars=self.calendars,
            model_id="M1",
            scenario_id="DAY2",
            base_market=m1_res.market_data,
        )
        self.assertEqual({s.scenario_id for s in day2_res.market_data.scenarios}, {"BASE", "DAY2"})


class FraAndXccyTest(unittest.TestCase):
    """Verify FRAs, notional exchanges, reporting-currency FX conversion, and XCCY basis calibration."""

    @classmethod
    def setUpClass(cls) -> None:
        tables = generate_cc_tables(calendars=("USNY", "US_SOFR", "TARGET"), start_year=2025, end_year=2035)
        cls.calendars = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])

    def test_fra_unseasoned_and_seasoned_oracle_parity(self) -> None:
        val_date = dt.date(2026, 1, 2)
        market = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2026, 7, 6), 0.041, "LOG_LINEAR_DF", "BASE", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 1, 6), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),),
            fixings=(FixingRow("USD-TERM-3M", dt.date(2025, 12, 31), 0.0475),),
        )
        # Forward FRA 3x6 + seasoned advance-settled FRA (eff=2026-01-05 Mon -> fixingDate=2025-12-31 <= valDate, pay_date=2026-01-05)
        fra_fut = expand_fra_to_cashflows(
            FraSpec("FRA_3X6", "USD", dt.date(2026, 4, 2), dt.date(2026, 7, 2), 5_000_000.0, 0.040, rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        fra_seas = expand_fra_to_cashflows(
            FraSpec(
                "FRA_SEAS",
                "USD",
                dt.date(2026, 1, 5),
                dt.date(2026, 4, 5),
                5_000_000.0,
                0.040,
                rate_index="USD-TERM-3M",
            ),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        self.assertEqual(fra_seas[0].fixing_date, dt.date(2025, 12, 31))
        self.assertEqual(fra_seas[0].pay_date, fra_seas[0].accrual_start_date)

        all_fra = fra_fut + fra_seas
        pure_pvs = run_pure_cashflow_pvs(all_fra, market)
        oracle_pvs = oracle_cashflow_pvs(all_fra, market)
        for tid in ("FRA_3X6", "FRA_SEAS"):
            self.assertAlmostEqual(
                pure_pvs[("M1", "BASE", tid, "USD", "USD")],
                oracle_pvs[("M1", "BASE", tid, "USD", "USD")],
                places=8,
            )

        # Hand-computed closed-form checks for advance-settled forward & seasoned FRAs
        p_s_fut = math.exp(-0.041 * (fra_fut[0].obs_start_date - val_date).days / 365.0)
        p_e_fut = math.exp(-0.041 * (fra_fut[0].obs_end_date - val_date).days / 365.0)
        fwd_fut = ((p_s_fut / p_e_fut) - 1.0) / fra_fut[0].obs_dcf
        expected_fut = 5_000_000.0 * ((fwd_fut - 0.040) * fra_fut[0].dcf / (1.0 + fwd_fut * fra_fut[0].dcf)) * p_s_fut
        self.assertAlmostEqual(pure_pvs[("M1", "BASE", "FRA_3X6", "USD", "USD")], expected_fut, places=8)

        p_seas_pay = math.exp(-0.041 * (fra_seas[0].pay_date - val_date).days / 365.0)
        expected_seas = 5_000_000.0 * ((0.0475 - 0.040) * fra_seas[0].dcf / (1.0 + 0.0475 * fra_seas[0].dcf)) * p_seas_pay
        self.assertAlmostEqual(pure_pvs[("M1", "BASE", "FRA_SEAS", "USD", "USD")], expected_seas, places=8)

        # F1: Rolling-time & SQL-time refusal of non-advance-settled FRA and positive fixing lag
        with self.assertRaises(ValueError):
            FraSpec("FRA_LAG", "USD", dt.date(2026, 4, 2), dt.date(2026, 7, 2), 5_000_000.0, 0.040, fixing_lag_days=1)
        with self.assertRaises(ValueError):
            expand_fra_to_cashflows(
                FraSpec(
                    "FRA_ARREARS",
                    "USD",
                    dt.date(2026, 4, 2),
                    dt.date(2026, 7, 2),
                    5_000_000.0,
                    0.040,
                    rate_index="USD-TERM-3M",
                    pay_date=dt.date(2026, 7, 2),
                ),
                calendars=self.calendars,
                valuation_date=val_date,
            )
        arrears_fra_cf = CashflowRow(
            trade_id="FRA_BAD_PAY",
            leg_id="FRA",
            cf_idx=0,
            ccy="USD",
            csa="USD",
            coupon_type="FRA",
            rate_index="USD-TERM-3M",
            accrual_start_date=dt.date(2026, 4, 2),
            accrual_end_date=dt.date(2026, 7, 2),
            fixing_date=dt.date(2026, 3, 31),
            obs_start_date=dt.date(2026, 4, 2),
            obs_end_date=dt.date(2026, 7, 2),
            pay_date=dt.date(2026, 7, 2),
            dcf=fra_fut[0].dcf,
            obs_dcf=fra_fut[0].obs_dcf,
            notional=5_000_000.0,
            fixed_rate=0.040,
            spread=0.0,
            pay_receive=1.0,
        )
        with self.assertRaisesRegex(Exception, "INVALID_CASHFLOW"):
            run_pure_cashflow_pvs([arrears_fra_cf], market)
        with self.assertRaisesRegex(ValueError, "INVALID_CASHFLOW"):
            oracle_cashflow_pvs([arrears_fra_cf], market)

        # Unseasoned FRA whose observation period started before val_date must fail loudly (never price at 0.0)
        past_start_unseasoned_fra = CashflowRow(
            trade_id="FRA_PAST_OBS",
            leg_id="FRA",
            cf_idx=0,
            ccy="USD",
            csa="USD",
            coupon_type="FRA",
            rate_index="USD-TERM-3M",
            accrual_start_date=dt.date(2025, 12, 1),
            accrual_end_date=dt.date(2026, 3, 2),
            fixing_date=dt.date(2026, 1, 12),
            obs_start_date=dt.date(2025, 12, 1),
            obs_end_date=dt.date(2026, 3, 2),
            pay_date=dt.date(2026, 3, 2),
            dcf=0.25,
            obs_dcf=0.25,
            notional=5_000_000.0,
            fixed_rate=0.040,
            spread=0.0,
            pay_receive=1.0,
        )
        with self.assertRaisesRegex(Exception, "INVALID_CASHFLOW"):
            run_pure_cashflow_pvs([past_start_unseasoned_fra], market)
        with self.assertRaisesRegex(ValueError, "INVALID_CASHFLOW"):
            oracle_cashflow_pvs([past_start_unseasoned_fra], market)

    def test_xccy_ois_dual_csa_fx_shock_and_basis_calibration(self) -> None:
        val_date = dt.date(2026, 1, 2)
        eff = dt.date(2026, 1, 7)

        usd_res = calibrate_curve(
            [
                OisQuote("U1Y", dt.date(2027, 1, 7), 0.042, "USD", effective_date=eff),
                OisQuote("U2Y", dt.date(2028, 1, 7), 0.044, "USD", effective_date=eff),
            ],
            valuation_date=val_date,
            curve_id="USD_OIS",
            ccy="USD",
            calendars=self.calendars,
        )
        eur_res = calibrate_curve(
            [
                OisQuote("E1Y", dt.date(2027, 1, 7), 0.031, "EUR", effective_date=eff),
                OisQuote("E2Y", dt.date(2028, 1, 7), 0.033, "EUR", effective_date=eff),
            ],
            valuation_date=val_date,
            curve_id="EUR_OIS",
            ccy="EUR",
            calendars=self.calendars,
            base_market=usd_res.market_data,
        )
        mkt_with_fx = MarketData(
            scenarios=eur_res.market_data.scenarios,
            curve_knots=eur_res.market_data.curve_knots,
            discount_bindings=eur_res.market_data.discount_bindings,
            index_bindings=eur_res.market_data.index_bindings,
            # the market quotes spot USD/EUR, which sets a swap's notionals; the model holds each currency's rate today
            quotes=(QuoteRow("BASE", "MD~FX~EURUSD~SPOT", 1.10),),
            fx_todays=(FxTodayRow("EUR", 1.10), FxTodayRow("USD", 1.0)),
        )
        # Calibrate EUR_DISC_USD from 1Y and 2Y EUR/USD XCCY OIS basis swaps (-15bp and -18bp on EUR leg)
        basis_quotes = [
            XccyBasisQuote("XC_1Y", dt.date(2027, 1, 7), -0.0015, "EUR", "USD", effective_date=eff),
            XccyBasisQuote("XC_2Y", dt.date(2028, 1, 7), -0.0018, "EUR", "USD", effective_date=eff),
        ]
        xccy_res = calibrate_xccy_basis_curve(
            basis_quotes,
            valuation_date=val_date,
            curve_id="EUR_DISC_USD",
            calendars=self.calendars,
            base_market=mkt_with_fx,
        )
        self.assertLess(xccy_res.max_rel_residual, 1e-10)

        # the second level of risk: d(knot) / d(basis quote), by name, against bump-and-refit of the 2Y quote
        self.assertEqual({k for row in xccy_res.quote_jacobian.values() for k in row}, {q.name for q in basis_quotes})
        self.assertEqual(basis_quotes[1].name, "MD~IR~EURUSD~XCCY~2Y")
        dq = 1e-5
        refit = calibrate_xccy_basis_curve(
            [basis_quotes[0], basis_quotes[1].shifted("XC_2Y", dq)],
            valuation_date=val_date,
            curve_id="EUR_DISC_USD",
            calendars=self.calendars,
            base_market=mkt_with_fx,
        )
        self.assertEqual(len(xccy_res.quote_jacobian), 2)
        for (pid, row), k0, k1 in zip(xccy_res.quote_jacobian.items(), xccy_res.knots, refit.knots):
            self.assertTrue(pid.startswith("MM~IR~EUR-DISC-USD~ZERO~"))
            self.assertAlmostEqual(row[basis_quotes[1].name], (k1.zero_rate - k0.zero_rate) / dq, places=4)

        # Standalone off-market XCCY swap with non-zero spreads on BOTH EUR and USD legs
        xc_cfs, xc_obs = expand_xccy_swap_to_cashflows(
            XccySwapSpec(
                "XC_PORT",
                pay_ccy="EUR",
                receive_ccy="USD",
                effective_date=eff,
                termination_date=dt.date(2028, 1, 7),
                pay_notional=1_000_000.0,
                receive_notional=1_100_000.0,
                csa="USD",
                pay_spread=0.0010,
                receive_spread=0.0015,
            ),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        leg_pvs = run_pure_cashflow_pvs(xc_cfs, xccy_res.market_data, ois_obs=xc_obs)
        usd_leg = leg_pvs[(DEFAULT_MODEL_ID, "BASE", "XC_PORT", "USD", "USD")]
        eur_leg = leg_pvs[(DEFAULT_MODEL_ID, "BASE", "XC_PORT", "EUR", "USD")]
        self.assertGreater(abs(usd_leg), 1000.0)
        self.assertGreater(abs(eur_leg), 1000.0)

        pure_rep = run_pure_trade_pvs_in_ccy(xc_cfs, xccy_res.market_data, "USD", ois_obs=xc_obs)
        oracle_rep = oracle_trade_pvs_in_ccy(xc_cfs, xccy_res.market_data, "USD", ois_obs=xc_obs)
        self.assertAlmostEqual(pure_rep[(DEFAULT_MODEL_ID, "BASE", "XC_PORT", "USD")], usd_leg + 1.10 * eur_leg, places=7)
        self.assertAlmostEqual(
            pure_rep[(DEFAULT_MODEL_ID, "BASE", "XC_PORT", "USD")],
            oracle_rep[(DEFAULT_MODEL_ID, "BASE", "XC_PORT", "USD")],
            places=7,
        )

        # F2: Rolling-time refusals for fixed+spread XCCY leg and TERM index tenor mismatch
        with self.assertRaises(ValueError):
            XccySwapSpec(
                "XC_BAD_SPR",
                pay_ccy="EUR",
                receive_ccy="USD",
                effective_date=eff,
                termination_date=dt.date(2028, 1, 7),
                pay_notional=1_000_000.0,
                receive_notional=1_100_000.0,
                csa="USD",
                pay_fixed_rate=0.03,
                pay_spread=0.001,
            )
        with self.assertRaises(ValueError):
            expand_xccy_swap_to_cashflows(
                XccySwapSpec(
                    "XC_BAD_TENOR",
                    pay_ccy="EUR",
                    receive_ccy="USD",
                    effective_date=eff,
                    termination_date=dt.date(2028, 1, 7),
                    pay_notional=1_000_000.0,
                    receive_notional=1_100_000.0,
                    csa="USD",
                    pay_freq="1Y",
                    pay_index="EUR-EURIBOR-3M",
                ),
                calendars=self.calendars,
                valuation_date=val_date,
            )

        # P2: Duplicate MM_FX_TODAY refused in both Pure runner, direct ll.Frames SQL, and Python oracle
        dup_fx_mkt = MarketData(
            scenarios=xccy_res.market_data.scenarios,
            curve_knots=xccy_res.market_data.curve_knots,
            discount_bindings=xccy_res.market_data.discount_bindings,
            index_bindings=xccy_res.market_data.index_bindings,
            fx_todays=(FxTodayRow("EUR", 1.10), FxTodayRow("EUR", 1.11), FxTodayRow("USD", 1.0)),
        )
        with self.assertRaisesRegex(Exception, "DUPLICATE_KEY"):
            run_pure_trade_pvs_in_ccy(xc_cfs, dup_fx_mkt, "USD", ois_obs=xc_obs)
        with self.assertRaisesRegex(ValueError, "DUPLICATE_KEY"):
            oracle_trade_pvs_in_ccy(xc_cfs, dup_fx_mkt, "USD", ois_obs=xc_obs)
        import legend_lite as ll
        from pricing.engines.pure_runner import _TRADE_PVS_IN_CCY_QUERY, _get_plan, _rows_to_table

        fx_plan, fx_schemas = _get_plan("trade_pvs_in_ccy", _TRADE_PVS_IN_CCY_QUERY)
        fx_frames = ll.Frames()
        try:
            fx_frames.register("PR_SCENARIO", _rows_to_table((s.to_record() for s in dup_fx_mkt.scenarios), fx_schemas["PR_SCENARIO"]))
            fx_frames.register("MM_CURVE_KNOT", _rows_to_table((k.to_record() for k in dup_fx_mkt.curve_knots), fx_schemas["MM_CURVE_KNOT"]))
            fx_frames.register("MM_DISCOUNT_BINDING", _rows_to_table((b.to_record() for b in dup_fx_mkt.discount_bindings), fx_schemas["MM_DISCOUNT_BINDING"]))
            fx_frames.register("MM_INDEX_BINDING", _rows_to_table((b.to_record() for b in dup_fx_mkt.index_bindings), fx_schemas["MM_INDEX_BINDING"]))
            fx_frames.register("PR_CASHFLOW", _rows_to_table((c.to_record() for c in xc_cfs), fx_schemas["PR_CASHFLOW"]))
            fx_frames.register("MD_FIXING", _rows_to_table([], fx_schemas["MD_FIXING"]))
            from pricing.market.fixing_times import fixing_time_rows

            fx_frames.register(
                "MD_FIXING_TIME", _rows_to_table((t.to_record() for t in fixing_time_rows(xc_cfs, xc_obs)), fx_schemas["MD_FIXING_TIME"])
            )
            fx_frames.register("PR_OIS_OBS", _rows_to_table((o.to_record() for o in xc_obs), fx_schemas["PR_OIS_OBS"]))
            fx_frames.register("MM_CONVEXITY_ADJ", _rows_to_table([], fx_schemas["MM_CONVEXITY_ADJ"]))
            fx_frames.register("MM_FX_TODAY", _rows_to_table((f.to_record() for f in dup_fx_mkt.fx_todays), fx_schemas["MM_FX_TODAY"]))
            with fx_frames.serving():
                with self.assertRaisesRegex(Exception, "DUPLICATE_KEY"):
                    fx_frames.run(fx_plan, {"reportingCcy": "USD"})
        finally:
            fx_frames.close()

        # Shared FX spot shock + parallel curve bump in Pure
        shock_mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_date), ScenarioRow("FX_UP", val_date)),
            curve_knots=xccy_res.market_data.curve_knots
            + tuple(
                CurveKnot(k.curve_id, k.knot_idx, k.knot_date, k.zero_rate, k.interp_method, "FX_UP", k.model_id)
                for k in xccy_res.market_data.curve_knots
            ),
            discount_bindings=xccy_res.market_data.discount_bindings,
            index_bindings=xccy_res.market_data.index_bindings,
            fx_todays=(
                FxTodayRow("EUR", 1.10), FxTodayRow("USD", 1.0),
                FxTodayRow("EUR", 1.15, "FX_UP"), FxTodayRow("USD", 1.0, "FX_UP"),
            ),
        )
        shock_rep = run_pure_trade_pvs_in_ccy(xc_cfs, shock_mkt, "USD", ois_obs=xc_obs)
        self.assertNotAlmostEqual(
            shock_rep[(DEFAULT_MODEL_ID, "BASE", "XC_PORT", "USD")],
            shock_rep[(DEFAULT_MODEL_ID, "FX_UP", "XC_PORT", "USD")],
            places=2,
        )


class CurveLayersAndFuturesTest(unittest.TestCase):
    """Verify curve layers and their left-only interpolation, OIS futures with convexity, and tenor basis swaps."""

    @classmethod
    def setUpClass(cls) -> None:
        tables = generate_cc_tables(calendars=("USNY", "US_SOFR", "TARGET", "GBLO"), start_year=2025, end_year=2035)
        cls.calendars = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])

    def test_quad_local_sectioned_and_composite_jump_layers(self) -> None:
        val_date = dt.date(2026, 1, 2)
        pillars = (
            dt.date(2026, 7, 2),
            dt.date(2027, 1, 2),
            dt.date(2028, 1, 2),
            dt.date(2031, 1, 2),
        )
        zeros = (0.040, 0.043, 0.046, 0.049)

        # a symmetric spline is refused by name: it would read knots to the right of its segment
        for meth in ("CUBIC_SMOOTH", "CUBIC_LOCAL", "QUAD_SMOOTH"):
            with self.assertRaisesRegex(ValueError, "left-only"):
                BaseCurveLayer(pillars, zeros, meth).to_knots(model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date)

        # QUAD_LOCAL is its knots and nothing else: the pillars' discount factors recovered,
        # and the forward continuous across each interior knot (a segment starts at the slope of the chord before it)
        quad = BaseCurveLayer(pillars, zeros).to_knots(model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date)
        self.assertEqual({k.interp_method for k in quad}, {"QUAD_LOCAL"})
        tenors = [(d - val_date).days / 365.0 for d in pillars]
        for d, z, t in zip(pillars, zeros, tenors):
            self.assertAlmostEqual(oracle_discount_factor(quad, val_date, d), math.exp(-z * t), places=14)
        day = dt.timedelta(days=1)
        for i in range(1, len(pillars)):
            chord = (zeros[i] * tenors[i] - zeros[i - 1] * tenors[i - 1]) / (tenors[i] - tenors[i - 1])
            fwd_after = -math.log(oracle_discount_factor(quad, val_date, pillars[i] + day) / oracle_discount_factor(quad, val_date, pillars[i])) * 365.0
            self.assertAlmostEqual(fwd_after, chord, places=4, msg=str(pillars[i]))

        # CompositeCurve: Sectioned base + MPC step jump layer + spread overlay
        sec_layer = SectionedCurveLayer(
            pillar_dates=pillars,
            zero_rates=zeros,
            cutoff_date=dt.date(2027, 1, 2),
            front_method="LOG_LINEAR_DF",
            back_method="QUAD_LOCAL",
            layer_id="BASE_SEC",
        )
        jmp_date = dt.date(2026, 10, 2)
        jmp_layer = StepJumpLayer((RateJump("MPC_OCT", jmp_date, 0.0025),), layer_id="MPC_JUMPS")
        spr_layer = SpreadOverlayLayer(
            pillar_dates=(dt.date(2027, 1, 2), dt.date(2031, 1, 2)),
            spread_zero_rates=(0.001, 0.0015),
            interp_method="LOG_LINEAR_DF",
            layer_id="BASIS",
        )
        comp = CompositeCurve("USD_OIS", (sec_layer, jmp_layer, spr_layer))
        knots = comp.to_knots(model_id="M1", scenario_id="BASE", valuation_date=val_date)

        self.assertEqual([k.interp_method for k in knots if k.layer_id == "BASE_SEC"], ["LOG_LINEAR_DF", "QUAD_LOCAL", "QUAD_LOCAL", "QUAD_LOCAL"])

        # Pure and the oracle agree at the valuation date, the jump date and a date past the jump
        t_eval = dt.date(2027, 7, 2)
        mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=knots,
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
        )
        targets = tuple(
            DfTarget("USD_OIS", d, model_id="M1")
            for d in (val_date, jmp_date, t_eval, dt.date(2026, 3, 2), dt.date(2029, 6, 1), dt.date(2031, 1, 2), dt.date(2040, 1, 2))
        )
        pure_dfs = run_pure_discount_factors(mkt, targets)
        for tgt in targets:
            odf = oracle_discount_factor(knots, val_date, tgt.target_date)
            self.assertAlmostEqual(pure_dfs[("M1", "BASE", "USD_OIS", tgt.target_date)], odf, places=12)

        # Before jump date, jump contribution is 0; at t_eval, jump adds +0.0025 * (t_eval - jmp_date)/365
        base_only = BaseCurveLayer(pillars, zeros, layer_id="B")
        base_knots = sec_layer.to_knots(model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date)
        df_base_jmp = oracle_discount_factor(base_knots, val_date, jmp_date)
        df_with_jmp = oracle_discount_factor(base_knots + jmp_layer.to_knots(model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date), val_date, jmp_date)
        self.assertAlmostEqual(df_base_jmp, df_with_jmp, places=12)
        t_after = (t_eval - jmp_date).days / 365.0
        df_base_after = oracle_discount_factor(base_knots, val_date, t_eval)
        df_with_after = oracle_discount_factor(base_knots + jmp_layer.to_knots(model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date), val_date, t_eval)
        self.assertAlmostEqual(-math.log(df_with_after / df_base_after), 0.0025 * t_after, places=12)
        self.assertGreater(len(base_only.to_knots(model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date)), 0)

    def test_interpolation_is_left_only_a_discount_factor_has_no_risk_to_a_knot_right_of_its_segment(self) -> None:
        # The curve rule, on the owner's example (2026-12-03): benchmarks at 1, 2, 5, 7, 10 and 15 years. A discount
        # factor at 7.5 years "must only have risk to 5, 7, 10, and not to 15". Every method a layer offers is held to
        # it by the database's own answer: each knot is moved in a scenario of its own and the discount factors read.
        val_date = dt.date(2026, 1, 2)
        years = (1, 2, 5, 7, 10, 15)
        bench = tuple(dt.date(2026 + y, 1, 2) for y in years)
        zeros = (0.040, 0.042, 0.045, 0.047, 0.048, 0.049)
        dates = (dt.date(2026, 7, 2), dt.date(2027, 7, 2), dt.date(2029, 1, 2), dt.date(2032, 1, 2), dt.date(2033, 7, 2),
                 dt.date(2038, 1, 2), dt.date(2045, 1, 2))
        want_quad = {dt.date(2026, 7, 2): {1}, dt.date(2027, 7, 2): {1, 2}, dt.date(2029, 1, 2): {1, 2, 5}, dt.date(2032, 1, 2): {2, 5, 7},
                     dt.date(2033, 7, 2): {5, 7, 10}, dt.date(2038, 1, 2): {7, 10, 15}, dt.date(2045, 1, 2): {10, 15}}
        for method in sorted(LAYER_INTERP_METHODS):
            scenarios, knots = [ScenarioRow("BASE", val_date)], []
            for sid, moved in [("BASE", None)] + [(f"UP_{y}Y", i) for i, y in enumerate(years)]:
                rates = tuple(z + (1e-4 if i == moved else 0.0) for i, z in enumerate(zeros))
                knots.extend(BaseCurveLayer(bench, rates, method).to_knots(model_id="M1", scenario_id=sid, curve_id="USD_OIS", valuation_date=val_date))
                if moved is not None:
                    scenarios.append(ScenarioRow(sid, val_date))
            market = MarketData(scenarios=tuple(scenarios), curve_knots=tuple(knots), discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),))
            dfs = run_pure_discount_factors(market, [DfTarget("USD_OIS", d, s.scenario_id, "M1") for d in dates for s in scenarios])
            for d in dates:
                moved_by = {y for y in years if dfs[("M1", f"UP_{y}Y", "USD_OIS", d)] != dfs[("M1", "BASE", "USD_OIS", d)]}
                seg_end = next((y for y, b in zip(years, bench) if b >= d), years[-1])
                self.assertFalse({y for y in moved_by if y > seg_end}, f"{method} at {d}: risk to a knot right of its segment, {sorted(moved_by)}")
                if method == "QUAD_LOCAL":
                    self.assertEqual(moved_by, want_quad[d], f"QUAD_LOCAL at {d}")  # the three knots it is written from
                else:
                    self.assertLessEqual(len(moved_by), 2, f"{method} at {d}: {sorted(moved_by)}")

    def test_a_zero_rate_shift_moves_the_knot_and_the_curve_is_rebuilt_on_it(self) -> None:
        # A shift of the BASE layer's zero rates moves the knots alone: the database writes the curve from them, so
        # the shifted curve is the curve rebuilt (the oracle builds it apart), and the jump layer is left alone.
        val_date = dt.date(2026, 1, 2)
        pillars = (dt.date(2026, 7, 2), dt.date(2027, 1, 2), dt.date(2028, 1, 2), dt.date(2031, 1, 2))
        zeros = (0.040, 0.043, 0.046, 0.049)
        base = BaseCurveLayer(pillars, zeros).to_knots(
            model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date
        )
        jumps = StepJumpLayer((RateJump("FOMC", dt.date(2026, 9, 16), 0.0025),), layer_id="MPC_JUMPS").to_knots(
            model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date
        )
        knots = tuple(base) + tuple(jumps)
        market = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=knots,
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
        )
        zero_rates = CurveZeroRateMap(market)
        self.assertEqual(len(zero_rates.param_ids), 4)  # the BASE pillars; the jump layer is not a parameter here

        def shifted(shifts: dict[str, float]) -> list[CurveKnot]:
            return list(zero_rates.shift_patch(scenario_id="BASE", shifts=shifts).apply_to(market).curve_knots)

        def delta_i(bumped: list[CurveKnot], d: dt.date) -> float:
            return -math.log(oracle_discount_factor(bumped, val_date, d)) + math.log(oracle_discount_factor(knots, val_date, d))

        # a parallel shift b moves I(t) by b * t everywhere: QUAD_LOCAL carries a straight line exactly
        up = shifted({pid: 1e-4 for pid in zero_rates.param_ids})
        for d in (dt.date(2026, 3, 1), dt.date(2026, 12, 31), dt.date(2027, 1, 2), dt.date(2027, 1, 3), dt.date(2029, 6, 1), dt.date(2032, 1, 1)):
            self.assertAlmostEqual(delta_i(up, d), 1e-4 * (d - val_date).days / 365.0, places=13, msg=str(d))
        # one pillar: the shifted knots are the layer's own with that zero rate moved, nothing stored beside them
        kr = shifted({model_name("IR", "USD_OIS", "ZERO", tenor_label(val_date, pillars[1])): 1e-4})
        rebuilt = BaseCurveLayer(pillars, (0.040, 0.0431, 0.046, 0.049)).to_knots(model_id="M1", scenario_id="BASE", curve_id="USD_OIS", valuation_date=val_date)
        self.assertEqual([k for k in kr if k.layer_id == "BASE"], list(rebuilt))
        t1 = (pillars[1] - val_date).days / 365.0
        self.assertAlmostEqual(delta_i(kr, pillars[1]), 1e-4 * t1, places=13)
        # it moves the segments on either side and the one after (which starts at the moved chord's slope); nothing
        # at or before the knot to its left, nothing at the other pillars, nothing past the last knot
        self.assertNotEqual(delta_i(kr, dt.date(2026, 10, 1)), 0.0)
        self.assertNotEqual(delta_i(kr, dt.date(2027, 7, 2)), 0.0)
        self.assertNotEqual(delta_i(kr, dt.date(2029, 6, 1)), 0.0)
        for d in (dt.date(2026, 3, 1), pillars[0], pillars[2], pillars[3], dt.date(2035, 1, 1)):
            self.assertAlmostEqual(delta_i(kr, d), 0.0, places=15, msg=str(d))
        self.assertEqual(
            [(k.layer_id, k.knot_idx, k.zero_rate) for k in up if k.layer_id == "MPC_JUMPS"],
            [(k.layer_id, k.knot_idx, k.zero_rate) for k in jumps],
        )

    def test_imm_ois_futures_convexity_and_float_float_basis_swap(self) -> None:
        val_date = dt.date(2026, 1, 2)
        self.assertEqual(imm_date(2026, 3), dt.date(2026, 3, 18))
        self.assertEqual(imm_quarter_end(2026, 12), dt.date(2027, 3, 17))
        self.assertEqual(next_imm_dates(val_date, 2), [dt.date(2026, 3, 18), dt.date(2026, 6, 17)])

        fut_spec = OisFutureSpec("SFRH6", "USD", 2026, 3, quoted_price=95.60, notional=1_000_000.0, is_long=True)
        fut_cfs, fut_obs = expand_ois_future_to_cashflows(fut_spec, calendars=self.calendars, valuation_date=val_date)
        conv_row = make_convexity_adjustment(fut_spec, adj=0.00015, calendars=self.calendars, model_id="M1")

        # Tenor basis swap: USD-SOFR vs USD-TERM-3M
        basis_spec = FloatFloatSwapSpec(
            "FF_1",
            "USD",
            effective_date=dt.date(2026, 1, 6),
            termination_date=dt.date(2027, 1, 6),
            notional=2_000_000.0,
            leg1_index="USD-SOFR",
            leg2_index="USD-TERM-3M",
            leg1_spread=0.0010,
        )
        ff_cfs, ff_obs = expand_float_float_swap_to_cashflows(basis_spec, calendars=self.calendars, valuation_date=val_date)

        # Tenor mismatch on TERM leg refuses at rolling
        with self.assertRaises(ValueError):
            expand_float_float_swap_to_cashflows(
                FloatFloatSwapSpec(
                    "FF_BAD",
                    "USD",
                    dt.date(2026, 1, 6),
                    dt.date(2027, 1, 6),
                    1_000_000.0,
                    "USD-SOFR",
                    "USD-TERM-3M",
                    leg2_freq="1Y",
                ),
                calendars=self.calendars,
                valuation_date=val_date,
            )

        knots = (
            CurveKnot("USD_OIS", 0, dt.date(2026, 7, 6), 0.042, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("USD_OIS", 1, dt.date(2027, 1, 6), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
        )
        mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_date),),
            curve_knots=knots,
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(
                IndexBinding("USD-SOFR", "USD_OIS", "M1"),
                IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),
            ),
            fixings=(FixingRow("USD-TERM-3M", dt.date(2026, 1, 2), 0.0425),),
            convexity_adjustments=(conv_row,),
        )
        all_cfs = fut_cfs + ff_cfs
        all_obs = fut_obs + ff_obs
        pure_pvs = run_pure_cashflow_pvs(all_cfs, mkt, ois_obs=all_obs)
        oracle_pvs = oracle_cashflow_pvs(all_cfs, mkt, ois_obs=all_obs)
        for tid in ("SFRH6", "FF_1"):
            self.assertAlmostEqual(pure_pvs[("M1", "BASE", tid, "USD", "USD")], oracle_pvs[("M1", "BASE", tid, "USD", "USD")], places=8)

        # Hand-computed OIS future PV (undiscounted)
        cf_f = fut_cfs[0]
        df_s = math.exp(-0.042 * (cf_f.obs_start_date - val_date).days / 365.0)
        df_e = math.exp(-0.042 * (cf_f.obs_end_date - val_date).days / 365.0)
        fwd_ois = ((df_s / df_e) - 1.0) / cf_f.obs_dcf
        expected_fut = 1_000_000.0 * (((100.0 - 95.60) / 100.0) - (fwd_ois + 0.00015)) * 0.25 * 1.0
        self.assertAlmostEqual(pure_pvs[("M1", "BASE", "SFRH6", "USD", "USD")], expected_fut, places=8)

        # Missing convexity adjustment refuses with MISSING_CONVEXITY_ADJ (no 0.0 fallback)
        no_conv_mkt = MarketData(
            scenarios=mkt.scenarios,
            curve_knots=mkt.curve_knots,
            discount_bindings=mkt.discount_bindings,
            index_bindings=mkt.index_bindings,
        )
        with self.assertRaisesRegex(Exception, "MISSING_CONVEXITY_ADJ"):
            run_pure_cashflow_pvs(fut_cfs, no_conv_mkt, ois_obs=fut_obs)
        with self.assertRaisesRegex(ValueError, "MISSING_CONVEXITY_ADJ"):
            oracle_cashflow_pvs(fut_cfs, no_conv_mkt, ois_obs=fut_obs)


class SwaptionsAndVolClockTest(unittest.TestCase):
    """Verify European swaptions (Bachelier/Shifted Black), cash annuity seam, and DST vol clocks."""

    def setUp(self) -> None:
        tables = generate_cc_tables(calendars=("USNY", "US_SOFR"), start_year=2025, end_year=2031)
        self.calendars: dict[str, Calendar] = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])

    def test_options_math_put_call_parity_and_cash_annuity_seam(self) -> None:
        # Bachelier put-call parity including negative rates & strikes
        for fwd, k in ((0.032, 0.045), (-0.005, -0.012), (0.0, 0.0)):
            ann = 4.25
            t_eff = 0.75
            vol = 0.0085
            notional = 5_000_000.0
            payer = bachelier_swaption_pv(ann, fwd, k, t_eff, vol, notional=notional, is_payer=True)
            rec = bachelier_swaption_pv(ann, fwd, k, t_eff, vol, notional=notional, is_payer=False)
            self.assertAlmostEqual(payer - rec, notional * ann * (fwd - k), places=9)

        # Shifted Black-76 put-call parity with shift allowing negative forward/strike
        fwd_sb, k_sb, shift = -0.008, -0.005, 0.03
        payer_sb = shifted_black_swaption_pv(4.0, fwd_sb, k_sb, shift, 1.25, 0.22, notional=2_000_000.0, is_payer=True)
        rec_sb = shifted_black_swaption_pv(4.0, fwd_sb, k_sb, shift, 1.25, 0.22, notional=2_000_000.0, is_payer=False)
        self.assertAlmostEqual(payer_sb - rec_sb, 2_000_000.0 * 4.0 * (fwd_sb - k_sb), places=9)

        # ISDA cash-settled annuity C^0 continuity across S = 0 seam
        a0 = cash_settled_annuity(0.0, 5, 2)
        a_eps = cash_settled_annuity(1e-5, 5, 2)
        self.assertAlmostEqual(a0, 2.5, places=12)
        self.assertLess(abs(a_eps - a0), 1e-4)
        # Seam boundary around |n * S / f| = 1e-2 (rate = 1e-2 * 2 / 5 = 0.004)
        a_left = cash_settled_annuity(0.0039999999, 5, 2)
        a_right = cash_settled_annuity(0.0040000001, 5, 2)
        self.assertLess(abs(a_right - a_left), 1e-8)

        # Total-variance interpolation
        w0, w1, vol0, vol1 = 0.5, 1.0, 0.0080, 0.0090
        w_mid = 0.75
        tv_expected = math.sqrt((0.5 * vol0 * vol0 * w0 + 0.5 * vol1 * vol1 * w1) / w_mid)
        self.assertAlmostEqual(total_variance_interp_vol(w_mid, w0, w1, vol0, vol1), tv_expected, places=14)

    def test_dst_vol_clock_weekend_and_event_jumps(self) -> None:
        # EST vs EDT cutover + weekend weight + FOMC event jump
        val_winter = dt.date(2026, 1, 2)
        fomc_ts = dt.datetime(2026, 3, 18, 18, 0, 0)
        clock = VolTimeClock(
            val_winter,
            valuation_cut="NY_1000",
            weekend_weight=0.25,
            calendar=self.calendars["USNY"],
            events=(EventWeight(fomc_ts, "FOMC_MAR", weight_days=1.75),),
        )
        # 2026-01-02 is EST -> 10:00 NY == 15:00 UTC; 2026-04-02 is EDT -> 10:00 NY == 14:00 UTC
        self.assertEqual(resolve_cut_time("NY_1000", dt.date(2026, 1, 2)), dt.time(15, 0, 0))
        self.assertEqual(resolve_cut_time("NY_1000", dt.date(2026, 4, 2)), dt.time(14, 0, 0))
        self.assertEqual(default_cut_for_ccy("JPY"), "TOK_1500")
        self.assertEqual(market_tz("UTC"), dt.UTC)
        self.assertIn("LON_1100", MARKET_CUTS)

        pre_event = dt.datetime(2026, 3, 18, 14, 0, 0)
        post_event = dt.datetime(2026, 3, 18, 19, 0, 0)
        knots = clock.to_clock_knots(
            model_id="M1",
            scenario_id="BASE",
            vol_surface_id="USD_SWPTN",
            horizon_ts=dt.datetime(2026, 7, 15, 14, 0, 0),
        )
        t_pre_dir = clock.effective_time(pre_event, vol_surface_id="USD_SWPTN")
        t_post_dir = clock.effective_time(post_event, vol_surface_id="USD_SWPTN")
        self.assertAlmostEqual(t_pre_dir, oracle_eval_vol_clock(knots, clock.valuation_ts, pre_event), places=12)
        self.assertAlmostEqual(t_post_dir, oracle_eval_vol_clock(knots, clock.valuation_ts, post_event), places=12)
        # Post-event vs pre-event gains 5h calendar time + 1.75 event jump days
        self.assertAlmostEqual(t_post_dir - t_pre_dir, (5.0 / 24.0 + 1.75) / 365.0, places=12)

    def test_swaptions_end_to_end_and_refusals(self) -> None:
        val_date = dt.date(2026, 1, 2)
        val_ts = to_utc_datetime(val_date, "NY_1000")
        exp_6m = dt.date(2026, 7, 2)
        exp_1y = dt.date(2027, 1, 4)

        clock = VolTimeClock(
            val_date,
            valuation_cut="NY_1000",
            weekend_weight=0.5,
            calendar=self.calendars["USNY"],
            events=(EventWeight(dt.datetime(2026, 3, 18, 18, 0, 0), "FOMC", 1.5),),
        )
        clock_knots = tuple(
            clock.to_clock_knots(
                model_id="M1",
                scenario_id="BASE",
                vol_surface_id="USD_NORM",
                horizon_ts=dt.datetime(2027, 2, 1, 0, 0, 0),
            )
        )

        spec_phys = SwaptionSpec(
            "SWP_PHYS", "USD", expiry=exp_6m, swap_tenor="2Y", strike=0.042, notional=1_000_000.0,
            is_payer=True, settlement_type="PHYSICAL", rate_index="USD-SOFR",
        )
        spec_cash = SwaptionSpec(
            "SWP_CASH", "USD", expiry=exp_6m, swap_tenor="2Y", strike=0.042, notional=1_000_000.0,
            is_payer=False, settlement_type="CASH", rate_index="USD-SOFR",
        )
        spec_expired = SwaptionSpec(
            "SWP_EXP", "USD", expiry=dt.datetime(2026, 1, 2, 14, 0, 0), settle_date=dt.date(2026, 1, 6),
            swap_tenor="1Y", strike=0.040, notional=1_000_000.0, is_payer=True,
            rate_index="USD-SOFR", exercise_decision="EXPIRED",
        )
        spec_exer = SwaptionSpec(
            "SWP_EXER", "USD", expiry=dt.datetime(2026, 1, 2, 14, 0, 0), settle_date=dt.date(2026, 1, 6),
            swap_tenor="1Y", strike=0.035, notional=1_000_000.0, is_payer=True,
            rate_index="USD-SOFR", exercise_decision="EXERCISED",
        )
        swps = []
        legs = []
        for sp in (spec_phys, spec_cash, spec_expired, spec_exer):
            row, lrows = expand_swaption_to_rows(sp, calendars=self.calendars)
            swps.append(row)
            legs.extend(lrows)

        e1 = to_utc_datetime(exp_6m, "NY_1000")
        e2 = to_utc_datetime(exp_1y, "NY_1000")
        vol_pts = (
            VolPointRow("USD_NORM", 0, e1, 12, 0.0080, 0.0, "BASE", "M1"),
            VolPointRow("USD_NORM", 1, e1, 24, 0.0084, 0.0, "BASE", "M1"),
            VolPointRow("USD_NORM", 2, e2, 12, 0.0090, 0.0, "BASE", "M1"),
            VolPointRow("USD_NORM", 3, e2, 24, 0.0092, 0.0, "BASE", "M1"),
        )
        curve_knots = (
            CurveKnot("USD_OIS", 0, dt.date(2026, 7, 2), 0.042, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("USD_OIS", 1, dt.date(2028, 7, 6), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
        )
        mkt = MarketData(
            scenarios=(ScenarioRow("BASE", val_date, val_ts),),
            curve_knots=curve_knots,
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-SOFR", "USD_OIS", "M1"),),
            fx_todays=(FxTodayRow("USD", 1.0, "BASE", "M1"), FxTodayRow("EUR", 1.0 / 0.92, "BASE", "M1")),
            vol_bindings=(VolBinding("USD", "USD-SOFR", "NORMAL", "USD_NORM", "M1"),),
            vol_points=vol_pts,
            vol_clock_knots=clock_knots,
        )
        pure = run_pure_swaption_pvs(swps, legs, mkt)
        ref = oracle_swaption_pvs(swps, legs, mkt)
        self.assertEqual(set(pure.keys()), set(ref.keys()))
        for k in ref:
            self.assertAlmostEqual(pure[k], ref[k], places=6)
        self.assertEqual(pure[("M1", "BASE", "SWP_EXP", "USD", "USD")], 0.0)
        self.assertGreater(pure[("M1", "BASE", "SWP_EXER", "USD", "USD")], 0.0)

        pure_eur = run_pure_swaption_pvs_in_ccy(swps, legs, mkt, "EUR")
        ref_eur = oracle_swaption_pvs_in_ccy(swps, legs, mkt, "EUR")
        for k in ref_eur:
            self.assertAlmostEqual(pure_eur[k], ref_eur[k], places=6)

        # Refusal check: MISSING_VOL_BINDING
        no_vb_mkt = MarketData(
            scenarios=mkt.scenarios, curve_knots=mkt.curve_knots,
            discount_bindings=mkt.discount_bindings, index_bindings=mkt.index_bindings,
            vol_points=mkt.vol_points, vol_clock_knots=mkt.vol_clock_knots,
        )
        with self.assertRaisesRegex(__import__("pricing").PricingRefusal, "^MISSING_VOL_BINDING: "):
            run_pure_swaption_pvs(swps[:1], [l for l in legs if l.trade_id == "SWP_PHYS"], no_vb_mkt)
        with self.assertRaisesRegex(ValueError, "MISSING_VOL_BINDING"):
            oracle_swaption_pvs(swps[:1], [l for l in legs if l.trade_id == "SWP_PHYS"], no_vb_mkt)

        phys_legs = [l for l in legs if l.trade_id == "SWP_PHYS"]

        # the clock is absolute (2026-12-03): one started a week before the valuation serves it, to the same values,
        # its time up to the valuation taken away; one that starts after the valuation is refused
        def clock_from(start: dt.date) -> tuple:
            c = VolTimeClock(
                start,
                valuation_cut="NY_1000",
                weekend_weight=0.5,
                calendar=self.calendars["USNY"],
                events=(EventWeight(dt.datetime(2026, 3, 18, 18, 0, 0), "FOMC", 1.5),),
            )
            return tuple(
                c.to_clock_knots(model_id="M1", scenario_id="BASE", vol_surface_id="USD_NORM", horizon_ts=dt.datetime(2027, 2, 1, 0, 0, 0))
            )

        earlier = dataclasses.replace(mkt, vol_clock_knots=clock_from(val_date - dt.timedelta(days=7)))
        pure_earlier = run_pure_swaption_pvs(swps, legs, earlier)
        ref_earlier = oracle_swaption_pvs(swps, legs, earlier)
        for k in pure:
            self.assertAlmostEqual(pure_earlier[k], pure[k], places=6)
            self.assertAlmostEqual(ref_earlier[k], pure[k], places=6)
        later = dataclasses.replace(mkt, vol_clock_knots=clock_from(val_date + dt.timedelta(days=7)))
        with self.assertRaisesRegex(Exception, "VOL_SURFACE_INVALID"):
            run_pure_swaption_pvs(swps[:1], phys_legs, later)
        with self.assertRaisesRegex(ValueError, "VOL_SURFACE_INVALID"):
            oracle_swaption_pvs(swps[:1], phys_legs, later)

        # exercise is an event read by time (2026-12-03). A decision is seen from its time on (the expiry, unless
        # given): the same swaption, decided EXPIRED, is live an hour before its expiry and worth nothing after it, in
        # ONE query
        key = lambda scen, trade: ("M1", scen, trade, "USD", "USD")  # noqa: E731
        from pricing.market.params import with_scenario_copies

        exp_legs = [l for l in legs if l.trade_id == "SWP_EXP"]
        hour_before = dt.datetime(2026, 1, 2, 13, 0, 0)  # SWP_EXP expires 14:00 UTC; the valuation above is 15:00
        both = with_scenario_copies(earlier, "BASE", ["HOUR_BEFORE"])
        both = dataclasses.replace(
            both,
            scenarios=tuple(ScenarioRow(s.scenario_id, val_date, hour_before) if s.scenario_id == "HOUR_BEFORE" else s for s in both.scenarios),
        )
        across = run_pure_swaption_pvs([swps[2]], exp_legs, both)
        ref_across = oracle_swaption_pvs([swps[2]], exp_legs, both)
        self.assertEqual(across[key("BASE", "SWP_EXP")], 0.0)  # past its expiry, the decision seen: expired worthless
        self.assertGreater(across[key("HOUR_BEFORE", "SWP_EXP")], 100.0)  # before it: live, the decision not yet seen
        for k in ref_across:
            self.assertAlmostEqual(across[k], ref_across[k], places=6)

        # a decision dated before the expiry is refused by its own name (not as invalid terms)
        early = dataclasses.replace(swps[0], exercise_decision="EXERCISED", exercise_ts=val_ts)
        with self.assertRaisesRegex(Exception, "PREMATURE_EXERCISE_DECISION: swaption SWP_PHYS"):
            run_pure_swaption_pvs([early], phys_legs, mkt)
        with self.assertRaisesRegex(ValueError, "PREMATURE_EXERCISE_DECISION"):
            oracle_swaption_pvs([early], phys_legs, mkt)

        # an expired swaption with no decision is refused whatever its settle date: it used to leave the query in
        # silence once it had settled (review of 2026-12-03)
        undecided = dataclasses.replace(swps[2], exercise_decision=None, exercise_ts=None)
        after_settle = dataclasses.replace(earlier, scenarios=(ScenarioRow("BASE", dt.date(2026, 1, 7)),))
        with self.assertRaisesRegex(Exception, "MISSING_EXERCISE_DECISION: swaption SWP_EXP"):
            run_pure_swaption_pvs([undecided], exp_legs, after_settle)
        with self.assertRaisesRegex(ValueError, "MISSING_EXERCISE_DECISION"):
            oracle_swaption_pvs([undecided], exp_legs, after_settle)
        self.assertEqual(run_pure_swaption_pvs([swps[2]], exp_legs, after_settle), {})  # decided EXPIRED and settled: gone

        # an exercised cash-settled swaption is valued at its recorded settlement rate: the cash annuity at that rate,
        # paid on the settle date; with no rate recorded it is still refused
        cash_spec = dataclasses.replace(spec_exer, trade_id="SWP_EXER_CASH", settlement_type="CASH")
        cash_row, cash_legs = expand_swaption_to_rows(cash_spec, calendars=self.calendars)
        with self.assertRaisesRegex(Exception, "MISSING_SETTLEMENT_RATE"):
            run_pure_swaption_pvs([cash_row], cash_legs, mkt)
        settled = dataclasses.replace(cash_row, settlement_rate=0.0410)
        cash_pv = run_pure_swaption_pvs([settled], cash_legs, mkt)[key("BASE", "SWP_EXER_CASH")]
        cash_ann = sum((1.0 + 0.0410 / settled.cash_freq) ** -k / settled.cash_freq for k in range(1, settled.n_periods + 1))
        df_settle = math.exp(-0.042 * (settled.settle_date - val_date).days / 365.0)  # flat at the first knot's rate before it
        self.assertAlmostEqual(cash_pv, 1_000_000.0 * df_settle * cash_ann * (0.0410 - 0.035), places=6)
        self.assertAlmostEqual(oracle_swaption_pvs([settled], cash_legs, mkt)[key("BASE", "SWP_EXER_CASH")], cash_pv, places=6)


class SabrSwaptionTest(unittest.TestCase):
    """Verify exact power-backbone Hagan Normal SABR math, calibration, and Pure parity."""

    def setUp(self) -> None:
        tables = generate_cc_tables(calendars=("USNY", "US_SOFR"), start_year=2025, end_year=2031)
        self.calendars: dict[str, Calendar] = load_calendars_from_pure(tables["CC_CALENDAR"], tables["CC_HOLIDAY"])

    def test_sabr_normal_vol_seams_and_golden_values(self) -> None:
        # beta = 0.0 allows negative forwards and strikes cleanly
        v_neg = sabr_normal_vol(-0.005, -0.012, 1.5, alpha=0.0085, beta=0.0, rho=-0.25, nu=0.35)
        self.assertGreater(v_neg, 0.0085)

        # C^0 continuity across ATM (eps -> 0) and beta -> 1 seams
        f = 0.04
        t = 1.0
        v_atm = sabr_normal_vol(f, f, t, alpha=0.04, beta=0.5, rho=-0.2, nu=0.3)
        v_near = sabr_normal_vol(f, f + 1e-7, t, alpha=0.04, beta=0.5, rho=-0.2, nu=0.3)
        self.assertLess(abs(v_atm - v_near), 1e-8)

        v_b1 = sabr_normal_vol(0.04, 0.05, 1.0, alpha=0.20, beta=1.0, rho=-0.3, nu=0.4)
        v_b9999 = sabr_normal_vol(0.04, 0.05, 1.0, alpha=0.20, beta=0.99999, rho=-0.3, nu=0.4)
        self.assertLess(abs(v_b1 - v_b9999), 5e-5)

        # Out-of-domain negative strike when beta > 0 raises ValueError
        with self.assertRaises(ValueError):
            sabr_normal_vol(0.04, -0.005, 1.0, alpha=0.04, beta=0.5, rho=-0.2, nu=0.3)

        # Golden values (D4, 2026-12-01): Hagan (2002) normal SABR with Obloj's zeta, evaluated in 50-digit decimal
        # arithmetic outside this package; the kernel matches them to 1e-12 (its own rounding is ~1e-16)
        for (f_ref, k_ref, t_ref, a_ref, b_ref, r_ref, n_ref), expected in (
            ((0.04, 0.025, 1.5, 0.2, 0.5, -0.6, 0.45), 0.03404265087613125),
            ((0.04, 0.06, 1.5, 0.04 * 0.04 ** -0.3, 0.3, 0.4, 0.45), 0.04526188804638678),
            ((-0.005, -0.012, 2.0, 0.008, 0.0, -0.3, 0.4), 0.008738013890731342),
        ):
            self.assertAlmostEqual(sabr_normal_vol(f_ref, k_ref, t_ref, a_ref, b_ref, r_ref, n_ref), expected, places=12)

    def test_sabr_kernel_in_the_database_matches_the_golden_values(self) -> None:
        # the same 50-digit values, asserted on Pure's own kernel (pricing::sabrQuoteVols), not on the Python
        # reference: the review of 2026-12-03 found the goldens pinned only the test's formula
        from pricing.engines.pure_runner import run_pure_sabr_quote_vols
        from pricing.market.data import SabrQuoteRow

        goldens = (
            ((0.04, 0.025, 1.5, 0.2, 0.5, -0.6, 0.45), 0.03404265087613125),
            ((0.04, 0.06, 1.5, 0.04 * 0.04 ** -0.3, 0.3, 0.4, 0.45), 0.04526188804638678),
            ((-0.005, -0.012, 2.0, 0.008, 0.0, -0.3, 0.4), 0.008738013890731342),
        )
        quotes = tuple(SabrQuoteRow(f"G{i}", *args) for i, (args, _expected) in enumerate(goldens))
        market = MarketData(
            scenarios=(ScenarioRow("BASE", dt.date(2026, 1, 2)),), curve_knots=(), discount_bindings=(), sabr_quotes=quotes
        )
        vols = run_pure_sabr_quote_vols(market)
        for i, (_args, expected) in enumerate(goldens):
            self.assertAlmostEqual(vols[("BASE", f"G{i}")], expected, places=12)

    def test_fit_sabr_slice_recovers_smile_parameters(self) -> None:
        # the fit runs on the calibration engine and prices its residuals with Pure's own SABR kernel, one query
        # per iteration; the targets come from the plain-float reference, so the two kernels are also compared
        fwd = 0.042
        t_eff = 1.0
        true_alpha, true_rho, true_nu = 0.038, -0.22, 0.38
        strikes = [0.025, 0.033, 0.042, 0.051, 0.060]
        targets = [sabr_normal_vol(fwd, k, t_eff, true_alpha, 0.5, true_rho, true_nu) for k in strikes]
        fit = fit_sabr_slice_result(fwd, t_eff, strikes, targets, beta=0.5, asset="USD_SABR", slice_label="1Y")
        self.assertEqual(fit.param_ids, ("MM~IR_VOL~USD-SABR~ALPHA~1Y", "MM~IR_VOL~USD-SABR~RHO~1Y", "MM~IR_VOL~USD-SABR~NU~1Y"))
        self.assertTrue(fit.converged)
        self.assertLessEqual(fit.pricing_runs, fit.iterations + 1)  # one query an iteration (and at most a closing one)
        a_hat, r_hat, n_hat = fit.params
        self.assertAlmostEqual(a_hat, true_alpha, places=7)
        self.assertAlmostEqual(r_hat, true_rho, places=6)
        self.assertAlmostEqual(n_hat, true_nu, places=6)
        self.assertEqual(fit_sabr_slice(fwd, t_eff, strikes, targets, beta=0.5), fit.params)
        # a smile the model cannot reach keeps its parameters inside the domain: the bound is active, not a clamp
        steep = [0.012, 0.009, 0.008, 0.009, 0.012]
        bounded = fit_sabr_slice_result(fwd, t_eff, strikes, steep, beta=0.5, asset="USD_SABR", slice_label="1Y")
        self.assertLessEqual(abs(bounded.params[1]), 0.999 + 1e-9)
        self.assertGreater(bounded.params[0], 0.0)

    def test_derived_derivatives_fit_and_risk_match_bumped_scenarios(self) -> None:
        # the compiler derives d(vol)/d(alpha, rho, nu) from the kernel that prices (meta::legend::lite::vjp); the
        # same engine fits with that Jacobian and the same risk result is filled from it, with no bumped scenario
        from pricing import Direction, run_sensitivities, sensitivities_from_gradients, unit_directions
        from pricing.engines.pure_runner import run_pure_sabr_quote_vol_grads, run_pure_sabr_quote_vols

        fwd, t_eff = 0.042, 1.0
        strikes = [0.025, 0.030, 0.036, 0.042, 0.048, 0.054, 0.060]
        quotes = [0.00905, 0.00842, 0.00790, 0.00768, 0.00781, 0.00815, 0.00866]  # a smile no SABR meets exactly
        kw = dict(beta=0.5, asset="USD_SABR", slice_label="1Y")
        bumped = fit_sabr_slice_result(fwd, t_eff, strikes, quotes, **kw)
        derived = fit_sabr_slice_result(fwd, t_eff, strikes, quotes, jacobian="derived", **kw)
        self.assertTrue(bumped.converged and derived.converged)
        for b, d in zip(bumped.params, derived.params):
            self.assertAlmostEqual(b, d, places=6)
        self.assertEqual(len(derived.jacobian), len(strikes))
        with self.assertRaises(ValueError):
            fit_sabr_slice_result(fwd, t_eff, strikes, quotes, jacobian="guess", **kw)

        # risk of every quote's model vol to the fitted parameters: bumped scenarios against the derived gradient
        shifter = derived.shifter()
        pm = derived.param_map

        def quote_vols(market, scenario_ids):
            vols = run_pure_sabr_quote_vols(market)
            return {sid: {qid: vols[(sid, qid)] for qid in pm.quote_ids} for sid in scenario_ids}

        directions = (*unit_directions(shifter), Direction("ALPHA_AND_NU", {derived.param_ids[0]: 1.0, derived.param_ids[2]: 0.5}))
        by_bumps = run_sensitivities(shifter, derived.market_data, quote_vols, directions=directions, scenario_id="FIT", bump=1e-6)
        self.assertEqual(by_bumps.scenario_count, 1 + 2 * 4)
        got = run_pure_sabr_quote_vol_grads(derived.market_data)
        a_id, r_id, n_id = derived.param_ids
        base = {qid: got[("FIT", qid)][0] for qid in pm.quote_ids}
        grads = {qid: {a_id: got[("FIT", qid)][1]["alpha"], r_id: got[("FIT", qid)][1]["rho"], n_id: got[("FIT", qid)][1]["nu"]} for qid in pm.quote_ids}
        by_derivative = sensitivities_from_gradients(base, grads, directions=directions)
        self.assertEqual(by_derivative.scenario_count, 1)
        for qid in pm.quote_ids:
            self.assertAlmostEqual(by_derivative.base[qid], by_bumps.base[qid], places=14)
            for d in directions:
                self.assertAlmostEqual(by_derivative.delta[qid][d.name], by_bumps.delta[qid][d.name], places=7)
        with self.assertRaises(KeyError):
            sensitivities_from_gradients(base, grads, directions=(Direction("X", {"MM~IR_VOL~USD-SABR~BETA~1Y": 1.0}),))

    def test_sabr_swaptions_end_to_end_and_refusals(self) -> None:
        val_date = dt.date(2026, 1, 2)
        val_ts = to_utc_datetime(val_date, "NY_1000")
        exp_6m = dt.date(2026, 7, 2)
        exp_1y = dt.date(2027, 1, 4)
        e1 = to_utc_datetime(exp_6m, "NY_1000")
        e2 = to_utc_datetime(exp_1y, "NY_1000")

        r1, l1 = expand_swaption_to_rows(
            SwaptionSpec("SABR_PAY", "USD", exp_6m, "2Y", 0.048, 1_000_000.0, True, "PHYSICAL", "USD-SOFR"),
            calendars=self.calendars,
        )
        r2, l2 = expand_swaption_to_rows(
            SwaptionSpec("SABR_NEG", "USD", exp_6m, "2Y", -0.005, 1_000_000.0, False, "PHYSICAL", "USD-SOFR"),
            calendars=self.calendars,
        )
        knots = (
            CurveKnot("USD_OIS", 0, dt.date(2026, 7, 2), 0.042, "LOG_LINEAR_DF", "BASE", "M1"),
            CurveKnot("USD_OIS", 1, dt.date(2028, 7, 6), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
        )
        # beta = 0.0 allows negative strike cleanly
        sabr_b0 = (
            SabrPointRow("USD_SABR", 0, e1, 12, 0.0080, 0.0, -0.20, 0.35, "BASE", "M1"),
            SabrPointRow("USD_SABR", 1, e1, 24, 0.0084, 0.0, -0.18, 0.32, "BASE", "M1"),
            SabrPointRow("USD_SABR", 2, e2, 12, 0.0086, 0.0, -0.20, 0.34, "BASE", "M1"),
            SabrPointRow("USD_SABR", 3, e2, 24, 0.0090, 0.0, -0.18, 0.30, "BASE", "M1"),
        )
        mkt_b0 = MarketData(
            scenarios=(ScenarioRow("BASE", val_date, val_ts),),
            curve_knots=knots,
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-SOFR", "USD_OIS", "M1"),),
            vol_bindings=(VolBinding("USD", "USD-SOFR", "SABR", "USD_SABR", "M1"),),
            sabr_points=sabr_b0,
            # calendar variance time is one explicit clock row; a surface with none is MISSING_VOL_CLOCK
            vol_clock_knots=(VolClockKnotRow("USD_SABR", "BASE", 0, val_ts, 0.0, 1.0, "BASE", "M1"),),
        )
        pure0 = run_pure_swaption_pvs([r1, r2], l1 + l2, mkt_b0)
        ref0 = oracle_swaption_pvs([r1, r2], l1 + l2, mkt_b0)
        for k in ref0:
            self.assertAlmostEqual(pure0[k], ref0[k], places=6)

        # beta = 0.5 with negative strike refuses VOL_DOMAIN_INVALID
        sabr_b05 = (
            SabrPointRow("USD_SABR", 0, e1, 24, 0.040, 0.5, -0.20, 0.35, "BASE", "M1"),
            SabrPointRow("USD_SABR", 1, e2, 24, 0.042, 0.5, -0.18, 0.32, "BASE", "M1"),
        )
        mkt_b05 = MarketData(
            scenarios=mkt_b0.scenarios,
            curve_knots=mkt_b0.curve_knots,
            discount_bindings=mkt_b0.discount_bindings,
            index_bindings=mkt_b0.index_bindings,
            vol_bindings=mkt_b0.vol_bindings,
            sabr_points=sabr_b05,
            vol_clock_knots=mkt_b0.vol_clock_knots,
        )
        with self.assertRaisesRegex(Exception, "VOL_DOMAIN_INVALID"):
            run_pure_swaption_pvs([r2], l2, mkt_b05)
        with self.assertRaisesRegex(ValueError, "VOL_DOMAIN_INVALID"):
            oracle_swaption_pvs([r2], l2, mkt_b05)


class CsaAndFrequencyDefaultsTest(unittest.TestCase):
    """A CSA is one upper-case code wherever it is given; a swap's frequencies default by currency."""

    D0, D1 = dt.date(2026, 1, 6), dt.date(2028, 1, 6)

    def test_a_csa_is_one_upper_case_code_wherever_it_is_given(self) -> None:
        from pricing import normalize_csa

        self.assertEqual(normalize_csa(" usd "), "USD")
        self.assertEqual(normalize_csa("eur_cash2"), "EUR_CASH2")
        with self.assertRaisesRegex(ValueError, "csa must not be empty"):
            normalize_csa("  ")
        # a CSA is written into names (parts joined by '.' and '-') and keys (joined by '|'), so it holds none of them
        for bad in ("USD CASH", "USD.CASH", "USD,EUR", "USD|EUR", "USD-CASH", "USD\tCASH"):
            with self.assertRaisesRegex(ValueError, "csa must be one code with no space", msg=bad):
                normalize_csa(bad)
        # the binding and the trade hold to the one rule, so the two sides of the join are spelled alike
        self.assertEqual(DiscountBinding("USD", "USD_DISC_EUR", " eur ").csa, "EUR")
        self.assertEqual(DiscountBinding("USD", "USD_OIS").csa, "USD")
        self.assertEqual(SwapSpec("S", "USD", self.D0, self.D1, 1e6, 0.04, csa=" eur ").csa, "EUR")
        self.assertEqual(SwapSpec("S", "USD", self.D0, self.D1, 1e6, 0.04).csa, "USD")
        for make in (
            lambda: DiscountBinding("USD", "USD_OIS", "US-D"),
            lambda: SwapSpec("S", "USD", self.D0, self.D1, 1e6, 0.04, csa="EUR.CASH"),
        ):
            with self.assertRaisesRegex(ValueError, "csa must be one code"):
                make()
        with self.assertRaisesRegex(ValueError, "csa must not be empty"):
            SwapSpec("S", "USD", self.D0, self.D1, 1e6, 0.04, csa=" ")

    def test_swap_frequencies_default_by_currency_and_by_the_named_index(self) -> None:
        from pricing import default_swap_freqs, default_term_index
        from pricing.dates.schedule import tenor_to_months

        def freqs(ccy: str, **kwargs: object) -> tuple[str | None, str | None]:
            spec = SwapSpec("S", ccy, self.D0, self.D1, 1e6, 0.04, **kwargs)
            return spec.fixed_freq, spec.float_freq

        self.assertEqual(freqs("USD"), ("1Y", "3M"))
        self.assertEqual(freqs("eur"), ("1Y", "6M"))
        self.assertEqual(freqs("JPY"), ("6M", "6M"))
        self.assertEqual(default_swap_freqs("jpy"), ("6M", "6M"))
        # a named term index gives the floating frequency its own tenor; the fixed side keeps the currency's
        self.assertEqual(freqs("USD", rate_index="USD-TERM-6M"), ("1Y", "6M"))
        self.assertEqual(freqs("EUR", rate_index="EUR-EURIBOR-3M"), ("1Y", "3M"))
        # what is given is kept, each side on its own
        self.assertEqual(freqs("USD", fixed_freq="6M"), ("6M", "3M"))
        self.assertEqual(freqs("EUR", fixed_freq="6M", float_freq="3M"), ("6M", "3M"))
        # a currency with no convention registered is refused by name, never given another's; given both, it stands
        with self.assertRaisesRegex(KeyError, "No default swap frequencies registered for currency 'GBP'"):
            SwapSpec("S", "GBP", self.D0, self.D1, 1e6, 0.04)
        with self.assertRaisesRegex(KeyError, "No default swap frequencies"):
            SwapSpec("S", "GBP", self.D0, self.D1, 1e6, 0.04, fixed_freq="1Y")
        self.assertEqual(freqs("GBP", fixed_freq="1Y", float_freq="6M"), ("1Y", "6M"))
        # AUD's convention turns on the tenor (quarterly to 3Y, semi-annual beyond): no one default, so none is given
        with self.assertRaisesRegex(KeyError, "No default swap frequencies registered for currency 'AUD'"):
            SwapSpec("S", "AUD", self.D0, self.D1, 1e6, 0.04)
        # the defaults book: a USD swap with none given expands on the 3M index, a EUR one on the 6M
        self.assertEqual(default_term_index("EUR", tenor_to_months(freqs("EUR")[1])), "EUR-EURIBOR-6M")


class ScenarioBuilderAndProjectionCurveTest(unittest.TestCase):
    """Scenario copies and their patches in one pass; a map shifts only the scenario it was built on; a floating
    coupon projected off a curve of its own."""

    D = dt.date(2026, 1, 2)
    START, END, PAY = dt.date(2026, 7, 2), dt.date(2026, 10, 2), dt.date(2026, 10, 2)

    def _market(self, *scenario_ids: str) -> MarketData:
        ids = scenario_ids or ("BASE",)
        return MarketData(
            scenarios=tuple(ScenarioRow(sid, self.D) for sid in ids),
            curve_knots=tuple(
                k
                for i, sid in enumerate(ids)
                for k in (
                    CurveKnot("USD_OIS", 0, self.START, 0.040 + 0.01 * i, "LOG_LINEAR_DF", sid, "M1"),
                    CurveKnot("USD_OIS", 1, self.PAY, 0.042 + 0.01 * i, "LOG_LINEAR_DF", sid, "M1"),
                    CurveKnot("USD_3M", 0, self.START, 0.045 + 0.01 * i, "LOG_LINEAR_DF", sid, "M1"),
                    CurveKnot("USD_3M", 1, self.END, 0.048 + 0.01 * i, "LOG_LINEAR_DF", sid, "M1"),
                )
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-TERM-3M", "USD_3M", "M1"),),
        )

    def _coupon(self) -> CashflowRow:
        # fixes in the future, observed from START to END (both knots of the projection curve), paid at the
        # discount curve's second knot
        return CashflowRow("FLT", "FLOAT", 0, "USD", "USD", "TERM_INDEX", "USD-TERM-3M", self.START, self.END,
                           dt.date(2026, 6, 30), self.START, self.END, self.PAY, 0.25, 0.26, 10_000_000.0, 0.0, 0.001, 1.0)

    def test_scenarios_and_their_patches_are_built_in_one_pass(self) -> None:
        from unittest import mock

        from pricing.market.params import MarketPatch, with_scenario_copies, with_scenarios

        market = self._market()
        knots = CurveZeroRateMap(market)
        moves = {"UP": {knots.param_ids[0]: 1e-4}, "DN": {knots.param_ids[-1]: -1e-4}, "SAME": {}}
        patches = {sid: knots.shift_patch(scenario_id=sid, shifts=shift) for sid, shift in moves.items()}
        # the long way: copy the scenario, then apply each patch to the whole market in turn
        long_way = with_scenario_copies(market, "BASE", list(moves))
        for patch in patches.values():
            long_way = patch.apply_to(long_way)
        with mock.patch.object(MarketPatch, "apply_to", side_effect=AssertionError("a patch was applied to the market")):
            one_pass = with_scenarios(market, "BASE", patches)
        for table in ("scenarios", "curve_knots", "discount_bindings", "index_bindings"):
            self.assertEqual(len(getattr(one_pass, table)), len(getattr(long_way, table)), table)
            self.assertEqual(set(getattr(one_pass, table)), set(getattr(long_way, table)), table)
        self.assertEqual({s.scenario_id for s in one_pass.scenarios}, {"BASE", "UP", "DN", "SAME"})
        moved = {(k.scenario_id, k.curve_id, k.knot_idx): k.zero_rate for k in one_pass.curve_knots}
        self.assertAlmostEqual(moved[("UP", "USD_3M", 0)] - moved[("BASE", "USD_3M", 0)], 1e-4, places=12)
        self.assertEqual(moved[("SAME", "USD_OIS", 1)], moved[("BASE", "USD_OIS", 1)])
        # a plain copy is the same builder with nothing to write
        self.assertEqual(set(with_scenarios(market, "BASE", {"X": None}).curve_knots), set(with_scenario_copies(market, "BASE", ["X"]).curve_knots))
        # refused: a new scenario under an id the market holds (its rows would be there twice), and a patch that
        # writes another scenario's rows than its own
        with self.assertRaisesRegex(ValueError, r"already holds \['BASE'\]"):
            with_scenarios(market, "BASE", {"BASE": None})
        with self.assertRaisesRegex(ValueError, "the patch for scenario 'UP' writes curve_knots rows of \\['DN'\\]"):
            with_scenarios(market, "BASE", {"UP": patches["DN"]})
        # the risk engine builds its scenarios this way: no patch is applied to the growing market
        priced: list[int] = []

        def values(batched: MarketData, scenario_ids):
            priced.append(len(batched.curve_knots))
            return {sid: {"sum": sum(k.zero_rate for k in batched.curve_knots if k.scenario_id == sid)} for sid in scenario_ids}

        with mock.patch.object(MarketPatch, "apply_to", side_effect=AssertionError("a patch was applied to the market")):
            risk = run_sensitivities(knots, market, values, directions=unit_directions(knots))
        self.assertEqual(priced, [4 * (1 + 2 * len(knots.param_ids))])
        self.assertTrue(all(abs(d - 1.0) < 1e-9 for d in risk.delta["sum"].values()))

    def test_a_map_shifts_only_the_scenario_it_was_built_on(self) -> None:
        from pricing.risk.curve_report import cashflow_pv_values

        market = self._market("BASE", "LATE")
        late = CurveZeroRateMap(market, scenario_id="LATE")
        self.assertEqual(late.scenario_id, "LATE")
        self.assertEqual(CurveZeroRateMap(market).scenario_id, "BASE")
        values = cashflow_pv_values([self._coupon()])
        # shifting BASE with LATE's map would move BASE from LATE's rates (1% higher here), with nothing raised
        with self.assertRaisesRegex(
            ValueError, "STALE_PARAMETER_MAP: the map was built on scenario 'LATE' and is asked to shift scenario 'BASE'"
        ):
            run_sensitivities(late, market, values, directions=unit_directions(late), scenario_id="BASE")
        on_late = run_sensitivities(late, market, values, directions=unit_directions(late), scenario_id="LATE")
        on_base = run_sensitivities(CurveZeroRateMap(market), market, values, directions=unit_directions(late))
        key = ("M1", "FLT", "USD", "USD")
        self.assertNotAlmostEqual(on_late.base[key], on_base.base[key], places=2)

    def test_a_floating_coupon_is_projected_off_its_own_curve_and_discounted_off_another(self) -> None:
        import dataclasses

        from pricing.risk.curve_report import cashflow_pv_values

        market, cf = self._market(), self._coupon()
        t_s, t_e, t_p = ((d - self.D).days / 365.0 for d in (self.START, self.END, self.PAY))
        ratio = math.exp(-0.045 * t_s) / math.exp(-0.048 * t_e)  # the projection curve's P(start) / P(end)
        forward = (ratio - 1.0) / cf.obs_dcf
        p_pay = math.exp(-0.042 * t_p)  # the discount curve's P(pay)
        expected = cf.notional * (forward + cf.spread) * cf.dcf * p_pay
        pv = run_pure_cashflow_pvs([cf], market)[("M1", "BASE", "FLT", "USD", "USD")]
        self.assertAlmostEqual(pv, expected, places=6)
        # the forward is the projection curve's alone: bound to the discount curve it is another number
        single = dataclasses.replace(market, index_bindings=(IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),))
        self.assertGreater(abs(run_pure_cashflow_pvs([cf], single)[("M1", "BASE", "FLT", "USD", "USD")] - pv), 100.0)
        # risk to each curve, against the closed form: the coupon reads both projection knots and the pay knot
        knots = CurveZeroRateMap(market)
        risk = run_sensitivities(knots, market, cashflow_pv_values([cf]), directions=unit_directions(knots), bump=1e-5)
        delta = risk.delta[("M1", "FLT", "USD", "USD")]
        scale = cf.notional * cf.dcf * p_pay / cf.obs_dcf
        name = lambda curve, d: model_name("IR", curve, "ZERO", tenor_label(self.D, d))  # noqa: E731
        want = {
            name("USD_3M", self.START): scale * (-t_s) * ratio,
            name("USD_3M", self.END): scale * t_e * ratio,
            name("USD_OIS", self.START): 0.0,
            name("USD_OIS", self.PAY): -t_p * expected,
        }
        self.assertEqual(set(delta), set(want))
        for pid, d in want.items():
            self.assertAlmostEqual(delta[pid], d, delta=max(1e-3, 1e-6 * abs(d)), msg=pid)


class DuplicateFixingTest(unittest.TestCase):
    """A fixing loaded twice: refused as DUPLICATE_KEY when a coupon reads it, whatever the two rows say. The store
    declares MD_FIXING's key, but the tables these tests load are frames, which carry no keys: with Python's own
    check switched off nothing stops the second row but the model."""

    @classmethod
    def setUpClass(cls) -> None:
        FixingsAndOisTest.setUpClass.__func__(cls)

    FIX_DAY = dt.date(2026, 1, 8)

    def _market(self, valuation_date: dt.date, as_of: dt.datetime, fixings: tuple) -> MarketData:
        return MarketData(
            scenarios=(ScenarioRow("BASE", valuation_date, as_of),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2026, 7, 8), 0.041, "LOG_LINEAR_DF", "BASE", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 1, 8), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-TERM-3M", "USD_OIS", "M1"), IndexBinding("USD-SOFR", "USD_OIS", "M1")),
            fixings=fixings,
        )

    def test_a_fixing_loaded_twice_that_a_coupon_reads_is_a_duplicate_key(self) -> None:
        from unittest import mock

        from pricing import PricingRefusal
        from pricing.engines import pure_runner

        term = CashflowRow(
            "TERM", "FLOAT", 0, "USD", "USD", "TERM_INDEX", "USD-TERM-3M", dt.date(2026, 1, 12), dt.date(2026, 4, 13),
            self.FIX_DAY, dt.date(2026, 1, 12), dt.date(2026, 4, 13), dt.date(2026, 4, 13), 0.25, 0.25, 10_000_000.0, 0.0, 0.0, 1.0,
        )
        fixed = CashflowRow("FIXED", "FIXED", 0, "USD", "USD", "FIXED", None, self.FIX_DAY, dt.date(2026, 4, 13), None, None, None,
                            dt.date(2026, 4, 13), 0.25, None, 1_000_000.0, 0.04, 0.0, 1.0)
        after = dt.datetime(2026, 1, 8, 12, 0)  # past Term SOFR's 05:00 Chicago fixing time, in UTC
        once = (FixingRow("USD-TERM-3M", self.FIX_DAY, 0.09),)
        differing = once + (FixingRow("USD-TERM-3M", self.FIX_DAY, 0.05),)
        key = ("M1", "BASE", "TERM", "USD", "USD")
        good = run_pure_cashflow_pvs([term], self._market(self.FIX_DAY, after, once))[key]
        # Python refuses the key before any table is loaded
        with self.assertRaisesRegex(ValueError, "DUPLICATE_KEY: duplicate primary key .* in MD_FIXING") as caught:
            run_pure_cashflow_pvs([term], self._market(self.FIX_DAY, after, differing))
        self.assertNotIsInstance(caught.exception, PricingRefusal)
        with mock.patch.object(pure_runner, "_require_unique", lambda *args, **kwargs: None):
            # the two rows differ, or say the same: either way the coupon would be valued twice, so it is refused
            for twice in (differing, once + once):
                with self.assertRaises(PricingRefusal) as caught:
                    run_pure_cashflow_pvs([term], self._market(self.FIX_DAY, after, twice))
                self.assertEqual(str(caught.exception), "DUPLICATE_KEY: a scenario, binding, market or fixing row repeats, for TERM/FLOAT/0")
                self.assertEqual(caught.exception.code, "DUPLICATE_KEY")
            # a trade that reads no fixing is priced beside the duplicate, and the fixing read once prices as before
            self.assertEqual(len(run_pure_cashflow_pvs([fixed], self._market(self.FIX_DAY, after, differing))), 1)
            self.assertAlmostEqual(run_pure_cashflow_pvs([term], self._market(self.FIX_DAY, after, once))[key], good, places=9)

            # an overnight coupon: one of the days it compounds is loaded twice
            cfs, obs = expand_ois_swap_to_cashflows(
                OisSwapSpec("OIS", "USD", dt.date(2026, 1, 5), dt.date(2026, 4, 6), 10_000_000.0, fixed_rate=0.04, fixed_freq="1Y", float_freq="1Y"),
                calendars=self.calendars,
            )
            history = tuple(FixingRow("USD-SOFR", d, 0.0410) for d in (dt.date(2026, 1, 5), dt.date(2026, 1, 6), dt.date(2026, 1, 7)))
            late = dt.datetime(2026, 1, 8, 14, 0)  # past SOFR's 08:00 New York publication of the 7th, in UTC
            self.assertEqual(len(run_pure_cashflow_pvs(cfs, self._market(self.FIX_DAY, late, history), ois_obs=obs)), 1)
            with self.assertRaises(PricingRefusal) as caught:
                run_pure_cashflow_pvs(cfs, self._market(self.FIX_DAY, late, history + (FixingRow("USD-SOFR", dt.date(2026, 1, 6), 0.05),)), ois_obs=obs)
            self.assertEqual(str(caught.exception), "DUPLICATE_KEY: a daily observation or its fixing given twice, for OIS/FLOAT/0")


class FraFixingAndReportingRefusalTest(unittest.TestCase):
    """A FRA's duplicated fixing is a DUPLICATE_KEY; pricing::tradePvsInCcy's refusals arrive as PricingRefusal."""

    @classmethod
    def setUpClass(cls) -> None:
        FixingsAndOisTest.setUpClass.__func__(cls)

    VAL = dt.date(2026, 1, 2)

    def _market(self, fixings: tuple = (), fx_todays: tuple = ()) -> MarketData:
        return MarketData(
            scenarios=(ScenarioRow("BASE", self.VAL),),
            curve_knots=(
                CurveKnot("USD_OIS", 0, dt.date(2026, 7, 6), 0.041, "LOG_LINEAR_DF", "BASE", "M1"),
                CurveKnot("USD_OIS", 1, dt.date(2027, 1, 6), 0.044, "LOG_LINEAR_DF", "BASE", "M1"),
            ),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
            index_bindings=(IndexBinding("USD-TERM-3M", "USD_OIS", "M1"),),
            fixings=fixings,
            fx_todays=fx_todays,
        )

    def _fra(self, trade_id: str, effective: dt.date, end: dt.date) -> list:
        return expand_fra_to_cashflows(
            FraSpec(trade_id, "USD", effective, end, 5_000_000.0, 0.040, rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=self.VAL,
        )

    def test_a_duplicate_fixing_read_by_a_fra_is_a_duplicate_key(self) -> None:
        from unittest import mock

        from pricing import PricingRefusal
        from pricing.engines import pure_runner

        seasoned = self._fra("FRA_SEAS", dt.date(2026, 1, 5), dt.date(2026, 4, 5))  # fixed on 2025-12-31
        forward = self._fra("FRA_3X6", dt.date(2026, 4, 2), dt.date(2026, 7, 2))
        once = (FixingRow("USD-TERM-3M", dt.date(2025, 12, 31), 0.0475),)
        twice = once + (FixingRow("USD-TERM-3M", dt.date(2025, 12, 31), 0.0480),)
        self.assertEqual(len(run_pure_cashflow_pvs(seasoned + forward, self._market(once))), 2)
        with mock.patch.object(pure_runner, "_require_unique", lambda *args, **kwargs: None):
            with self.assertRaises(PricingRefusal) as caught:
                run_pure_cashflow_pvs(seasoned + forward, self._market(twice))
            self.assertEqual(caught.exception.code, "DUPLICATE_KEY")
            ref = "/".join((seasoned[0].trade_id, seasoned[0].leg_id, str(seasoned[0].cf_idx)))
            self.assertEqual(str(caught.exception), f"DUPLICATE_KEY: a scenario, binding, market or fixing row repeats, for {ref}")
            # the FRA that fixes in the future reads no fixing, and prices beside the duplicate
            self.assertEqual(len(run_pure_cashflow_pvs(forward, self._market(twice))), 1)

    def test_reporting_currency_refusals_arrive_as_pricing_refusals(self) -> None:
        from unittest import mock

        from pricing import PricingRefusal
        from pricing.engines import pure_runner

        forward = self._fra("FRA_3X6", dt.date(2026, 4, 2), dt.date(2026, 7, 2))
        spot = (FxTodayRow("USD", 1.0, "BASE", "M1"), FxTodayRow("EUR", 1.0 / 0.9, "BASE", "M1"))
        self.assertEqual(len(run_pure_trade_pvs_in_ccy(forward, self._market(fx_todays=spot), "EUR")), 1)
        # no value today for the reporting currency: the model's refusal, its code and the database's error
        with self.assertRaises(PricingRefusal) as caught:
            run_pure_trade_pvs_in_ccy(forward, self._market(), "EUR")
        self.assertEqual(caught.exception.code, "MISSING_FX_TODAY")
        self.assertTrue(str(caught.exception).startswith("MISSING_FX_TODAY: "), str(caught.exception))
        self.assertIsNotNone(caught.exception.__cause__)
        # a refusal of the cashflow pricer beneath arrives the same way
        with self.assertRaises(PricingRefusal) as caught:
            run_pure_trade_pvs_in_ccy(self._fra("FRA_SEAS", dt.date(2026, 1, 5), dt.date(2026, 4, 5)), self._market(fx_todays=spot), "EUR")
        self.assertEqual(caught.exception.code, "MISSING_FIXING")
        # a currency's value loaded twice, on a table declared without keys
        with mock.patch.object(pure_runner, "_require_unique", lambda *args, **kwargs: None):
            with self.assertRaises(PricingRefusal) as caught:
                run_pure_trade_pvs_in_ccy(forward, self._market(fx_todays=spot + (FxTodayRow("EUR", 1.0 / 0.91, "BASE", "M1"),)), "EUR")
            self.assertEqual(str(caught.exception), "DUPLICATE_KEY: MM_FX_TODAY USD to EUR in scenario BASE")

    def test_the_manifest_lists_the_fx_today_class_and_the_reporting_function(self) -> None:
        from pricing.engines.pure_runner import resolve_pricing_dir

        manifest = (resolve_pricing_dir() / "MANIFEST.md").read_text(encoding="utf-8")
        for element in ("pricing::MmFxToday", "pricing::tradePvsInCcy"):
            self.assertIn(f"| `{element}` |", manifest)


if __name__ == "__main__":
    unittest.main()
