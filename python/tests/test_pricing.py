"""Integration and invariant tests for ``pricing``."""

from __future__ import annotations

import ast
import datetime as dt
import math
import unittest
from pathlib import Path

from pricing import (
    CurveZeroRateMap,
    Direction,
    chain_to_inputs,
    param_name,
    tenor_label,
    run_sensitivities,
    unit_directions,
    BDConvention,
    CashflowRow,
    CurveKnot,
    DEFAULT_MODEL_ID,
    DfTarget,
    DiscountBinding,
    IndexBinding,
    JointCalendar,
    MarketData,
    ScenarioRow,
    SwapSpec,
    add_months,
    build_leg_schedule,
    calendars_from_cc_tables,
    discount_curve_symbol,
    expand_swap_to_cashflows,
    get_index_convention,
    load_calendars_from_pure,
    proj_curve_symbol,
    resolve_calendar,
    run_pure_cashflow_pvs,
    run_pure_discount_factors,
    run_risk_report,
    year_fraction,
    cashflow_pv_values,
    parallel_direction,
)
from pricing.engines.pure_runner import compile_pricing_sql
from pricing.instruments.rows import CashflowRow
from pricing.tools.holiday_rules import generate_cc_tables


class PricingBoundaryGuardsTest(unittest.TestCase):
    """Verify Python runtime pricing contains no raw SQL engines or tools imports."""

    def test_no_raw_sql_or_tools_imports_in_runtime_pricing(self) -> None:
        pricing_root = Path(__file__).resolve().parent.parent / "pricing"
        py_files = sorted(p for p in pricing_root.rglob("*.py") if p.is_file())
        self.assertGreater(len(py_files), 5)

        banned_modules = {"duckdb", "sqlite3"}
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
            self.assertEqual(str(caught.exception), "DUPLICATE_KEY: a scenario, binding or market row repeats, for T/FIXED/0")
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

    def test_names_split_into_role_subject_measure_and_index(self) -> None:
        from pricing import market_name, param_name, parse_name, pillar_labels, sensitivity_name, tenor_label

        quote = market_name("USD_OIS", "QUOTE", "5Y")
        knot = param_name("usd_ois", "zero", tenor_label(dt.date(2026, 1, 2), dt.date(2031, 1, 6)))
        self.assertEqual(quote, "MD_USD_OIS_QUOTE.5Y")
        self.assertEqual(knot, "MP_USD_OIS_ZERO.5Y")
        parsed = parse_name(param_name("USD_SABR", "ALPHA", "6M", "12M"))
        self.assertEqual(
            (parsed.role, parsed.subject, parsed.measure, parsed.index),
            ("MP", "USD_SABR", "ALPHA", ("6M", "12M")),
        )
        self.assertTrue(parse_name(quote).is_market_data and parse_name(knot).is_model_param)
        self.assertEqual(sensitivity_name(knot, quote), "MP_USD_OIS_ZERO.5Y|MD_USD_OIS_QUOTE.5Y")
        for bad in ("USD_OIS.5Y", "XX_USD_OIS_QUOTE.5Y", "MD_QUOTE", "MD_USD_OIS_QUOTE..5Y"):
            with self.assertRaises(ValueError):
                parse_name(bad)
        with self.assertRaises(ValueError):
            market_name("USD_OIS", "QUOTE", 0.5)  # a float is not a coordinate: use a tenor or a date
        with self.assertRaises(ValueError):
            param_name("USD_OIS", "ZERO_RATE", "5Y")  # the measure is one word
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

        # Verify seasoned swap (fixingDate == val_date) triggers MISSING_FIXING when fixing is absent
        seasoned_cfs = expand_swap_to_cashflows(
            SwapSpec("SW_SEASONED", "USD", dt.date(2026, 1, 6), mat, 10_000_000.0, fixed_rate=0.04, csa="USD", rate_index="USD-TERM-3M"),
            calendars=self.calendars,
            valuation_date=val_date,
        )
        with self.assertRaisesRegex(Exception, "MISSING_FIXING"):
            run_pure_cashflow_pvs(seasoned_cfs, market)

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

    def test_multi_dialect_sql_compilation_and_sizes(self) -> None:
        dialects = ("DuckDB", "H2", "SQLite", "Postgres", "Snowflake", "BigQuery", "Databricks", "ClickHouse", "Trino")
        sizes: dict[str, int] = {}
        for d in dialects:
            sql = compile_pricing_sql("pricing::cashflowPvs()", d)
            self.assertIn("pr_cashflow", sql.lower(), f"Missing PR_CASHFLOW scan for dialect {d}")
            sizes[d] = len(sql.encode("utf-8"))
        self.assertLess(sizes["DuckDB"], 40_000, f"DuckDB SQL grew unexpectedly: {sizes}")
        self.assertLess(sizes["SQLite"], 41_000, f"SQLite SQL grew unexpectedly: {sizes}")
        self.assertLess(sizes["H2"], 49_000, f"H2 SQL grew unexpectedly: {sizes}")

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
                frames.register("PR_CURVE_KNOT", _rows_to_table((k.to_record() for k in base_knots), schemas["PR_CURVE_KNOT"]))
                frames.register("PR_DISCOUNT_BINDING", _rows_to_table((b.to_record() for b in (*base_mkt.discount_bindings, DiscountBinding("USD", "USD_OIS", "EUR", "M1"))), schemas["PR_DISCOUNT_BINDING"]))
                frames.register("PR_INDEX_BINDING", _rows_to_table((b.to_record() for b in base_mkt.index_bindings), schemas["PR_INDEX_BINDING"]))
                frames.register("PR_CASHFLOW", _rows_to_table((c.to_record() for c in dup_rows), schemas["PR_CASHFLOW"]))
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

        k0_name, k1_name, k2_name = (param_name("USD_OIS", "ZERO", tenor_label(val_date, k)) for k in (k0, k1, k2))
        self.assertEqual(k0_name, "MP_USD_OIS_ZERO.1Y")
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
            {k0_name: {"MD_USD_OIS_QUOTE.1Y": 1.0}, k1_name: {"MD_USD_OIS_QUOTE.1Y": 0.5, "MD_USD_OIS_QUOTE.2Y": 2.0}},
        )
        self.assertAlmostEqual(quote_risk["MD_USD_OIS_QUOTE.1Y"], d[k0_name] + 0.5 * d[k1_name], delta=1e-6)
        self.assertAlmostEqual(quote_risk["MD_USD_OIS_QUOTE.2Y"], 2.0 * d[k1_name], delta=1e-6)
        with self.assertRaisesRegex(KeyError, "no calibration Jacobian row"):
            chain_to_inputs({k2_name: 1.0}, {k0_name: {}})
        with self.assertRaisesRegex(KeyError, "NO_SUCH_MODEL"):
            run_risk_report(zc_cf, market, model_ids=["NO_SUCH_MODEL"], include_kr01=False)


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
        name = lambda curve, d: param_name(curve, "ZERO", tenor_label(self.D, d))  # noqa: E731
        want = {
            name("USD_3M", self.START): scale * (-t_s) * ratio,
            name("USD_3M", self.END): scale * t_e * ratio,
            name("USD_OIS", self.START): 0.0,
            name("USD_OIS", self.PAY): -t_p * expected,
        }
        self.assertEqual(set(delta), set(want))
        for pid, d in want.items():
            self.assertAlmostEqual(delta[pid], d, delta=max(1e-3, 1e-6 * abs(d)), msg=pid)


if __name__ == "__main__":
    unittest.main()
