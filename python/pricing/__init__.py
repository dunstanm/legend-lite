"""Linear interest-rate pricing facade built on Pure relational plans."""

from __future__ import annotations

from pricing.dates.calendars import (
    BDConvention,
    Calendar,
    JointCalendar,
    TableCalendar,
    calendars_from_cc_tables,
    load_calendars_from_pure,
    resolve_calendar,
)
from pricing.dates.schedule import (
    SchedulePeriod,
    add_months,
    add_tenor,
    build_leg_schedule,
    build_unadjusted_dates,
    default_day_counts_for_ccy,
    year_fraction,
)
from pricing.engines.pure_runner import PricingRefusal, run_pure_cashflow_pvs, run_pure_discount_factors
from pricing.instruments.rates import (
    OisSwapSpec,
    SwapSpec,
    expand_ois_swap_to_cashflows,
    expand_swap_to_cashflows,
)
from pricing.instruments.rows import CashflowRow, OisObsRow
from pricing.market.data import (
    CurveKnot,
    DfTarget,
    DiscountBinding,
    FixingRow,
    IndexBinding,
    MarketData,
    ScenarioRow,
)
from pricing.market.names import Name, market_name, param_name, parse_name, pillar_labels, sensitivity_name, tenor_label
from pricing.market.symbols import (
    DEFAULT_MODEL_ID,
    RATE_INDEX_CONVENTIONS,
    RateIndexConvention,
    default_ois_index,
    default_swap_freqs,
    default_term_index,
    discount_curve_symbol,
    get_index_convention,
    normalize_csa,
    proj_curve_symbol,
    resolve_swap_freqs,
)
from pricing.market.param_maps import CurveZeroRateMap
from pricing.market.params import MarketPatch, ParamShifter
from pricing.risk.curve_report import CrossPair, RiskReport, TradeRisk, cashflow_pv_values, run_risk_report
from pricing.risk.sensitivities import (
    Direction,
    Sensitivities,
    chain_to_inputs,
    parallel_direction,
    run_sensitivities,
    unit_directions,
)

__all__ = [
    "CurveZeroRateMap",
    "Direction",
    "MarketPatch",
    "ParamShifter",
    "Sensitivities",
    "chain_to_inputs",
    "default_swap_freqs",
    "normalize_csa",
    "parallel_direction",
    "resolve_swap_freqs",
    "run_sensitivities",
    "unit_directions",
    "Name",
    "market_name",
    "param_name",
    "parse_name",
    "pillar_labels",
    "sensitivity_name",
    "tenor_label",
    "BDConvention",
    "Calendar",
    "CashflowRow",
    "CrossPair",
    "CurveKnot",
    "DEFAULT_MODEL_ID",
    "DfTarget",
    "DiscountBinding",
    "FixingRow",
    "IndexBinding",
    "JointCalendar",
    "MarketData",
    "OisObsRow",
    "OisSwapSpec",
    "PricingRefusal",
    "RATE_INDEX_CONVENTIONS",
    "RateIndexConvention",
    "RiskReport",
    "ScenarioRow",
    "SchedulePeriod",
    "SwapSpec",
    "TableCalendar",
    "TradeRisk",
    "add_months",
    "add_tenor",
    "build_leg_schedule",
    "build_unadjusted_dates",
    "calendars_from_cc_tables",
    "default_day_counts_for_ccy",
    "default_ois_index",
    "default_term_index",
    "discount_curve_symbol",
    "expand_ois_swap_to_cashflows",
    "expand_swap_to_cashflows",
    "get_index_convention",
    "load_calendars_from_pure",
    "proj_curve_symbol",
    "resolve_calendar",
    "run_pure_cashflow_pvs",
    "run_pure_discount_factors",
    "cashflow_pv_values",
    "run_risk_report",
    "year_fraction",
]
