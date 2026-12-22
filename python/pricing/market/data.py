"""Market-data row schemas matching PR_SCENARIO, MM_CURVE_KNOT, and binding tables.

Pure Python data containers only: zero curve evaluation or discount math belongs here.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime

from pricing.dates.vol_clock import VolClockKnotRow, to_utc_datetime
from pricing.dates.asof import resolve_as_of
from pricing.market.symbols import (
    DEFAULT_MODEL_ID,
    normalize_ccy,
    normalize_csa,
    normalize_rate_index,
    require_finite,
)

BASIC_INTERP_METHODS = frozenset(
    {
        "LOG_LINEAR_DF",
        "LINEAR_ZERO",
        "LINEAR_DF",
    }
)

# The curve rule: interpolation is left-only. A discount factor between two knots depends on those two knots and on
# knots to their left, never on a knot to the right of its segment's end, so a benchmark's risk stays at and before
# the benchmarks that bracket it and no global fit is ever solved. QUAD_LOCAL reads the knot before its segment; the
# basic methods read the segment's own two. A symmetric spline (a natural cubic, a centred local cubic) breaks the
# rule and is not offered.
LAYER_INTERP_METHODS = BASIC_INTERP_METHODS | frozenset({"QUAD_LOCAL"})

VALID_VOL_MODELS = frozenset({"NORMAL", "SHIFTED_BLACK", "SABR"})


@dataclass(frozen=True, slots=True)
class ScenarioRow:
    """One row of ``PR_SCENARIO`` (shared across models for scenario comparison): an as-of time and its valuation date.

    The run has one rule tying the two (:mod:`pricing.dates.asof`): given only a date, the as-of time is that date at
    the run's cut; given a time too, its local date in the run's zone must be ``valuation_date`` (else refused).

    ``market_id`` names the market state the scenario reads (curves, FX, vols, clocks): its own id unless given, so
    several as-of times can share one market. A market row's ``scenario_id`` is the id of the market it belongs to.
    """

    scenario_id: str
    valuation_date: date
    valuation_ts: datetime | None = None
    market_id: str | None = None

    def __post_init__(self) -> None:
        if not self.scenario_id.strip():
            raise ValueError("scenario_id must not be empty")
        object.__setattr__(self, "valuation_ts", resolve_as_of(self.valuation_date, self.valuation_ts))
        if self.market_id is None:
            object.__setattr__(self, "market_id", self.scenario_id)
        elif not self.market_id.strip():
            raise ValueError("market_id must not be empty")

    def to_record(self) -> dict[str, object]:
        return {
            "SCENARIO_ID": self.scenario_id,
            "VALUATION_DATE": self.valuation_date,
            "VALUATION_TS": self.valuation_ts,
            "MARKET_ID": self.market_id,
        }


@dataclass(frozen=True, slots=True)
class CurveKnot:
    """One row of ``MM_CURVE_KNOT`` (additive layer knot)."""

    curve_id: str
    knot_idx: int
    knot_date: date
    zero_rate: float
    interp_method: str = "LOG_LINEAR_DF"
    scenario_id: str = "BASE"
    model_id: str = DEFAULT_MODEL_ID
    layer_id: str = "BASE"

    def __post_init__(self) -> None:
        if not self.curve_id.strip():
            raise ValueError("curve_id must not be empty")
        if not self.scenario_id.strip():
            raise ValueError("scenario_id must not be empty")
        if not self.model_id.strip():
            raise ValueError("model_id must not be empty")
        if not self.layer_id.strip():
            raise ValueError("layer_id must not be empty")
        if self.knot_idx < 0:
            raise ValueError(f"knot_idx must be >= 0, got {self.knot_idx}")
        require_finite("zero_rate", self.zero_rate)
        if self.interp_method not in LAYER_INTERP_METHODS:
            raise ValueError(
                f"Unknown interp_method {self.interp_method!r}; expected one of {sorted(LAYER_INTERP_METHODS)}"
            )

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "MARKET_ID": self.scenario_id,  # the market the row belongs to: its scenario's own unless PR_SCENARIO.MARKET_ID says otherwise
            "CURVE_ID": self.curve_id,
            "LAYER_ID": self.layer_id,
            "KNOT_IDX": self.knot_idx,
            "KNOT_DATE": self.knot_date,
            "ZERO_RATE": self.zero_rate,
            "INTERP_METHOD": self.interp_method,
        }


@dataclass(frozen=True, slots=True)
class DiscountBinding:
    """One row of ``MM_DISCOUNT_BINDING``."""

    ccy: str
    discount_curve_id: str
    csa: str | None = None
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        object.__setattr__(self, "ccy", normalize_ccy(self.ccy))
        if not self.discount_curve_id.strip():
            raise ValueError("discount_curve_id must not be empty")
        # no CSA given means the currency's own collateral, as SwapSpec reads it; never another currency
        # (review S2, 2026-12-01: a "USD" default made a EUR binding the USD-collateral one)
        csa_val = self.ccy if self.csa is None else normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if not self.model_id.strip():
            raise ValueError("model_id must not be empty")

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "CCY": self.ccy,
            "CSA": self.csa,
            "DISCOUNT_CURVE_ID": self.discount_curve_id,
        }


@dataclass(frozen=True, slots=True)
class IndexBinding:
    """One row of ``MM_INDEX_BINDING``."""

    rate_index: str
    proj_curve_id: str
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))
        if not self.proj_curve_id.strip():
            raise ValueError("proj_curve_id must not be empty")
        if not self.model_id.strip():
            raise ValueError("model_id must not be empty")

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "RATE_INDEX": self.rate_index,
            "PROJ_CURVE_ID": self.proj_curve_id,
        }


@dataclass(frozen=True, slots=True)
class DfTarget:
    """One row of ``PR_DF_TARGET``."""

    curve_id: str
    target_date: date
    scenario_id: str = "BASE"
    model_id: str = DEFAULT_MODEL_ID

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "SCENARIO_ID": self.scenario_id,
            "CURVE_ID": self.curve_id,
            "TARGET_DATE": self.target_date,
        }


@dataclass(frozen=True, slots=True)
class FixingRow:
    """One historical rate fixing row matching ``MD_FIXING``."""

    rate_index: str
    fixing_date: date
    fixing_rate: float

    def __post_init__(self) -> None:
        object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))
        require_finite("fixing_rate", self.fixing_rate)

    def to_record(self) -> dict[str, object]:
        return {
            "RATE_INDEX": self.rate_index,
            "FIXING_DATE": self.fixing_date,
            "FIXING_RATE": self.fixing_rate,
        }


@dataclass(frozen=True, slots=True)
class FixingTimeRow:
    """One row of ``MD_FIXING_TIME``: when an index's fixing for a fixing date is published, and from when its absence
    is refused (naive UTC; see :mod:`pricing.market.fixing_times`)."""

    rate_index: str
    fixing_date: date
    fixing_ts: datetime
    fixing_required_ts: datetime

    def __post_init__(self) -> None:
        object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))
        if self.fixing_required_ts < self.fixing_ts:
            raise ValueError(f"fixing_required_ts ({self.fixing_required_ts}) must be >= fixing_ts ({self.fixing_ts})")

    def to_record(self) -> dict[str, object]:
        return {
            "RATE_INDEX": self.rate_index,
            "FIXING_DATE": self.fixing_date,
            "FIXING_TS": self.fixing_ts,
            "FIXING_REQUIRED_TS": self.fixing_required_ts,
        }


@dataclass(frozen=True, slots=True)
class QuoteRow:
    """One market quote of one market, matching ``MD_QUOTE``: the value a fit reads, by its market-data name.

    A snapped market and a shocked one are two ``market_id`` s holding the same names; a fit of either reads its
    own rows (:func:`pricing.market.curve_builder.quotes_from_rows`).
    """

    market_id: str
    name: str
    value: float

    def __post_init__(self) -> None:
        from pricing.market.names import parse_name

        if not self.market_id.strip():
            raise ValueError("market_id must not be empty")
        if not parse_name(self.name).is_market_data:
            raise ValueError(f"{self.name!r} is a market-model name; MD_QUOTE holds market data, MD~...")
        require_finite("value", self.value)

    def to_record(self) -> dict[str, object]:
        return {"MARKET_ID": self.market_id, "QUOTE_NAME": self.name, "QUOTE_VALUE": self.value}


@dataclass(frozen=True, slots=True)
class FxTodayRow:
    """One row of ``MM_FX_TODAY``: what one unit of ``ccy`` is worth for exchange today, in the model's numeraire (USD).

    A model value, not a market quote: the market quotes spot (``MD~FX~<PAIR>~SPOT`` in ``MD_QUOTE``), which settles on
    the spot date, and :func:`pricing.market.fx.fx_today_rows` carries it to today over the two discount curves. One
    row per currency, the numeraire's own included (its value is 1); a rate between two currencies is the ratio of
    their rows (:func:`fx_today_rate`), so no pair is held in two directions.
    """

    ccy: str
    today_value: float
    scenario_id: str = "BASE"
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        object.__setattr__(self, "ccy", normalize_ccy(self.ccy))
        if not self.scenario_id.strip():
            raise ValueError("scenario_id must not be empty")
        if not self.model_id.strip():
            raise ValueError("model_id must not be empty")
        if require_finite("today_value", self.today_value) <= 0.0:
            raise ValueError(f"today_value must be > 0, got {self.today_value}")

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "MARKET_ID": self.scenario_id,  # the market the row belongs to: its scenario's own unless PR_SCENARIO.MARKET_ID says otherwise
            "CCY": self.ccy,
            "TODAY_VALUE": self.today_value,
        }


@dataclass(frozen=True, slots=True)
class ConvexityAdjustmentRow:
    """Model-scoped additive futures convexity spread matching ``MM_CONVEXITY_ADJ``."""

    rate_index: str
    start_date: date
    end_date: date
    adj: float
    scenario_id: str = "BASE"
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        if not self.model_id.strip():
            raise ValueError("model_id must not be empty")
        if not self.scenario_id.strip():
            raise ValueError("scenario_id must not be empty")
        object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))
        if self.end_date <= self.start_date:
            raise ValueError(f"end_date ({self.end_date}) must be > start_date ({self.start_date})")
        require_finite("adj", self.adj)

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "MARKET_ID": self.scenario_id,  # the market the row belongs to: its scenario's own unless PR_SCENARIO.MARKET_ID says otherwise
            "RATE_INDEX": self.rate_index,
            "START_DATE": self.start_date,
            "END_DATE": self.end_date,
            "ADJ": self.adj,
        }


@dataclass(frozen=True, slots=True)
class VolBinding:
    """One row of ``MM_VOL_BINDING`` binding ``(model_id, ccy, rate_index)`` to a vol model & surface."""

    ccy: str
    rate_index: str
    vol_model: str
    vol_surface_id: str
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        if not self.model_id.strip():
            raise ValueError("model_id must not be empty")
        object.__setattr__(self, "ccy", normalize_ccy(self.ccy))
        object.__setattr__(self, "rate_index", normalize_rate_index(self.rate_index))
        vm = self.vol_model.strip().upper()
        if vm not in VALID_VOL_MODELS:
            raise ValueError(f"Unsupported vol_model {self.vol_model!r}; expected one of {sorted(VALID_VOL_MODELS)}")
        object.__setattr__(self, "vol_model", vm)
        if not self.vol_surface_id.strip():
            raise ValueError("vol_surface_id must not be empty")

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "CCY": self.ccy,
            "RATE_INDEX": self.rate_index,
            "VOL_MODEL": self.vol_model,
            "VOL_SURFACE_ID": self.vol_surface_id,
        }


@dataclass(frozen=True, slots=True)
class VolPointRow:
    """One row of ``MM_VOL_POINT`` on a ``NORMAL`` or ``SHIFTED_BLACK`` rate-option volatility surface, over expiry
    and the underlying's tenor in months (a swaption's swap tenor, a caplet's index tenor, a futures contract's)."""

    vol_surface_id: str
    point_idx: int
    expiry_ts: datetime
    tenor_months: int
    vol: float
    shift: float = 0.0
    scenario_id: str = "BASE"
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        if not self.model_id.strip() or not self.scenario_id.strip():
            raise ValueError("model_id and scenario_id must not be empty")
        if not self.vol_surface_id.strip():
            raise ValueError("vol_surface_id must not be empty")
        if self.point_idx < 0:
            raise ValueError(f"point_idx must be >= 0, got {self.point_idx}")
        if self.tenor_months < 1:
            raise ValueError(f"tenor_months must be >= 1, got {self.tenor_months}")
        object.__setattr__(self, "expiry_ts", to_utc_datetime(self.expiry_ts))
        v = require_finite("VolPointRow.vol", self.vol)
        s = require_finite("VolPointRow.shift", self.shift)
        if v < 0.0 or s < 0.0:
            raise ValueError(f"VolPointRow vol ({v}) and shift ({s}) must be >= 0")
        object.__setattr__(self, "vol", v)
        object.__setattr__(self, "shift", s)

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "MARKET_ID": self.scenario_id,  # the market the row belongs to: its scenario's own unless PR_SCENARIO.MARKET_ID says otherwise
            "VOL_SURFACE_ID": self.vol_surface_id,
            "POINT_IDX": self.point_idx,
            "EXPIRY_TS": self.expiry_ts,
            "TENOR_MONTHS": self.tenor_months,
            "VOL": self.vol,
            "SHIFT": self.shift,
        }


@dataclass(frozen=True, slots=True)
class SabrPointRow:
    """One row of ``MM_SABR_POINT`` holding calibrated ``(alpha, beta, rho, nu)`` cube knots, over expiry and the
    underlying's tenor in months."""

    vol_surface_id: str
    point_idx: int
    expiry_ts: datetime
    tenor_months: int
    alpha: float
    beta: float
    rho: float
    nu: float
    scenario_id: str = "BASE"
    model_id: str = DEFAULT_MODEL_ID

    def __post_init__(self) -> None:
        if not self.model_id.strip() or not self.scenario_id.strip():
            raise ValueError("model_id and scenario_id must not be empty")
        if not self.vol_surface_id.strip():
            raise ValueError("vol_surface_id must not be empty")
        if self.point_idx < 0:
            raise ValueError(f"point_idx must be >= 0, got {self.point_idx}")
        if self.tenor_months < 1:
            raise ValueError(f"tenor_months must be >= 1, got {self.tenor_months}")
        object.__setattr__(self, "expiry_ts", to_utc_datetime(self.expiry_ts))
        al = require_finite("SabrPointRow.alpha", self.alpha)
        be = require_finite("SabrPointRow.beta", self.beta)
        rh = require_finite("SabrPointRow.rho", self.rho)
        nv = require_finite("SabrPointRow.nu", self.nu)
        if al <= 1.0e-12:
            raise ValueError(f"SabrPointRow.alpha must be > 1e-12, got {al}")
        if not (0.0 <= be <= 1.0):
            raise ValueError(f"SabrPointRow.beta must be in [0, 1], got {be}")
        if not (-1.0 < rh < 1.0):
            raise ValueError(f"SabrPointRow.rho must be in (-1, 1), got {rh}")
        if nv < 0.0:
            raise ValueError(f"SabrPointRow.nu must be >= 0, got {nv}")
        object.__setattr__(self, "alpha", al)
        object.__setattr__(self, "beta", be)
        object.__setattr__(self, "rho", rh)
        object.__setattr__(self, "nu", nv)

    def to_record(self) -> dict[str, object]:
        return {
            "MODEL_ID": self.model_id,
            "MARKET_ID": self.scenario_id,  # the market the row belongs to: its scenario's own unless PR_SCENARIO.MARKET_ID says otherwise
            "VOL_SURFACE_ID": self.vol_surface_id,
            "POINT_IDX": self.point_idx,
            "EXPIRY_TS": self.expiry_ts,
            "TENOR_MONTHS": self.tenor_months,
            "ALPHA": self.alpha,
            "BETA": self.beta,
            "RHO": self.rho,
            "NU": self.nu,
        }


@dataclass(frozen=True, slots=True)
class SabrQuoteRow:
    """One row of ``PR_SABR_QUOTE``: a forward, a strike, a variance time and the SABR parameters to price it with."""

    quote_id: str
    fwd_rate: float
    strike: float
    eff_expiry_t: float
    alpha: float
    beta: float
    rho: float
    nu: float
    scenario_id: str = "BASE"

    def __post_init__(self) -> None:
        if not self.quote_id.strip() or not self.scenario_id.strip():
            raise ValueError("quote_id and scenario_id must not be empty")
        for nm in ("fwd_rate", "strike", "eff_expiry_t", "alpha", "beta", "rho", "nu"):
            require_finite(f"SabrQuoteRow.{nm}", getattr(self, nm))

    def to_record(self) -> dict[str, object]:
        return {
            "SCENARIO_ID": self.scenario_id,
            "QUOTE_ID": self.quote_id,
            "FWD_RATE": self.fwd_rate,
            "STRIKE": self.strike,
            "EFF_EXPIRY_T": self.eff_expiry_t,
            "ALPHA": self.alpha,
            "BETA": self.beta,
            "RHO": self.rho,
            "NU": self.nu,
        }


@dataclass(frozen=True, slots=True)
class MarketData:
    """Immutable market snapshot passed to the Pure pricing runner."""

    scenarios: tuple[ScenarioRow, ...]
    curve_knots: tuple[CurveKnot, ...]
    discount_bindings: tuple[DiscountBinding, ...]
    index_bindings: tuple[IndexBinding, ...] = ()
    fixings: tuple[FixingRow, ...] = ()
    fixing_times: tuple[FixingTimeRow, ...] = ()
    quotes: tuple[QuoteRow, ...] = ()
    fx_todays: tuple[FxTodayRow, ...] = ()
    convexity_adjustments: tuple[ConvexityAdjustmentRow, ...] = ()
    vol_bindings: tuple[VolBinding, ...] = ()
    vol_points: tuple[VolPointRow, ...] = ()
    vol_clock_knots: tuple[VolClockKnotRow, ...] = ()
    sabr_points: tuple[SabrPointRow, ...] = ()
    sabr_quotes: tuple[SabrQuoteRow, ...] = ()


def fx_today_rate(market: MarketData, from_ccy: str, to_ccy: str, *, scenario_id: str = "BASE", model_id: str = DEFAULT_MODEL_ID) -> float:
    """What one unit of ``from_ccy`` is worth in ``to_ccy`` for exchange today: the ratio of the two currencies' rows of
    ``MM_FX_TODAY`` for that model and scenario. A currency with no row, or with two, is refused."""

    def value(ccy: str) -> float:
        held = [f.today_value for f in market.fx_todays if (f.model_id, f.scenario_id, f.ccy) == (model_id, scenario_id, ccy)]
        if not held:
            raise KeyError(f"MISSING_FX_TODAY: {ccy} in scenario {scenario_id}, model {model_id}")
        if len(held) > 1:
            raise ValueError(f"DUPLICATE_KEY: MM_FX_TODAY {ccy} in scenario {scenario_id}, model {model_id}")
        return held[0]

    a, b = normalize_ccy(from_ccy), normalize_ccy(to_ccy)
    return 1.0 if a == b else value(a) / value(b)


def fx_spot_quote(market: MarketData, under_ccy: str, over_ccy: str, *, market_id: str = "BASE") -> float:
    """The market's spot rate OVER/UNDER of a pair, the amount of ``over_ccy`` for one ``under_ccy``, read from the
    market's quotes (``MD_QUOTE``): ``MD~FX~<UNDER><OVER>~SPOT``, or one over ``MD~FX~<OVER><UNDER>~SPOT`` when the market
    quotes the pair the other way. It is the rate a trade's notional is set at, settling on the spot date; a PV is
    converted at the model's rate today (:func:`fx_today_rate`), never at this. No quote, or both, is refused."""
    from pricing.market.names import market_name

    a, b = normalize_ccy(under_ccy), normalize_ccy(over_ccy)
    held = {q.name: q.value for q in market.quotes if q.market_id == market_id}
    direct, inverse = market_name("FX", f"{a}{b}", "SPOT"), market_name("FX", f"{b}{a}", "SPOT")
    if direct in held and inverse in held:
        raise ValueError(f"market {market_id!r} quotes both {direct} and {inverse}; a pair is quoted one way")
    if direct in held:
        return held[direct]
    if inverse in held:
        return 1.0 / held[inverse]
    raise KeyError(f"MD_QUOTE holds no {direct} (or {inverse}) in market {market_id!r}")
