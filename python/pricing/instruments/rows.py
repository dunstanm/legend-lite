"""Table row schemas mirroring PR_CASHFLOW for pricing."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date, datetime

from pricing.dates.vol_clock import to_utc_datetime
from pricing.market.symbols import normalize_ccy, normalize_csa, require_finite


@dataclass(frozen=True, slots=True)
class CashflowRow:
    """One contractual coupon row matching ``pricing::PrStore``'s ``PR_CASHFLOW`` table."""

    trade_id: str
    leg_id: str
    cf_idx: int
    ccy: str
    csa: str
    coupon_type: str
    rate_index: str | None
    accrual_start_date: date
    accrual_end_date: date
    fixing_date: date | None
    obs_start_date: date | None
    obs_end_date: date | None
    pay_date: date
    dcf: float
    obs_dcf: float | None
    notional: float
    fixed_rate: float
    spread: float
    pay_receive: float

    def __post_init__(self) -> None:
        if self.pay_receive not in (-1.0, 1.0):
            raise ValueError(f"pay_receive must be +1.0 or -1.0, got {self.pay_receive}")
        require_finite("dcf", self.dcf)
        require_finite("notional", self.notional)
        require_finite("fixed_rate", self.fixed_rate)
        require_finite("spread", self.spread)
        if self.obs_dcf is not None:
            require_finite("obs_dcf", self.obs_dcf)

    def to_record(self) -> dict[str, object]:
        """Serialize to PR_CASHFLOW uppercase column mapping."""
        return {
            "TRADE_ID": self.trade_id,
            "LEG_ID": self.leg_id,
            "CF_IDX": self.cf_idx,
            "CCY": self.ccy,
            "CSA": self.csa,
            "COUPON_TYPE": self.coupon_type,
            "RATE_INDEX": self.rate_index,
            "ACCRUAL_START_DATE": self.accrual_start_date,
            "ACCRUAL_END_DATE": self.accrual_end_date,
            "FIXING_DATE": self.fixing_date,
            "OBS_START_DATE": self.obs_start_date,
            "OBS_END_DATE": self.obs_end_date,
            "PAY_DATE": self.pay_date,
            "DCF": self.dcf,
            "OBS_DCF": self.obs_dcf,
            "NOTIONAL": self.notional,
            "FIXED_RATE": self.fixed_rate,
            "SPREAD": self.spread,
            "PAY_RECEIVE": self.pay_receive,
        }


@dataclass(frozen=True, slots=True)
class OisObsRow:
    """One daily compounding weight/observation row matching ``PR_OIS_OBS``."""

    trade_id: str
    leg_id: str
    cf_idx: int
    obs_idx: int
    accrual_start_date: date
    accrual_end_date: date
    fixing_date: date
    weight_dcf: float

    def __post_init__(self) -> None:
        if self.accrual_end_date <= self.accrual_start_date:
            raise ValueError(
                f"accrual_end_date ({self.accrual_end_date}) must be > accrual_start_date ({self.accrual_start_date})"
            )
        if self.fixing_date > self.accrual_start_date:
            raise ValueError(
                f"fixing_date ({self.fixing_date}) must be <= accrual_start_date ({self.accrual_start_date})"
            )
        if require_finite("weight_dcf", self.weight_dcf) <= 0.0:
            raise ValueError(f"weight_dcf must be > 0, got {self.weight_dcf}")

    def to_record(self) -> dict[str, object]:
        return {
            "TRADE_ID": self.trade_id,
            "LEG_ID": self.leg_id,
            "CF_IDX": self.cf_idx,
            "OBS_IDX": self.obs_idx,
            "ACCRUAL_START_DATE": self.accrual_start_date,
            "ACCRUAL_END_DATE": self.accrual_end_date,
            "FIXING_DATE": self.fixing_date,
            "WEIGHT_DCF": self.weight_dcf,
        }


@dataclass(frozen=True, slots=True)
class SwaptionRow:
    """One European swaption: its ``PR_SWAPTION`` row and, once decided, its ``PR_EXERCISE_EVENT`` row.

    ``exercise_decision`` is what was decided at expiry, ``exercise_ts`` when (the expiry time unless given), and
    ``settlement_rate`` the rate a cash settlement was fixed at. The decision is read as of a valuation time: a
    scenario before ``exercise_ts`` prices the option as live, one from it on sees the decision.
    """

    trade_id: str
    ccy: str
    csa: str
    rate_index: str
    expiry_ts: datetime
    settle_date: date
    swap_tenor_months: int
    cash_freq: int
    n_periods: int
    settlement_type: str
    strike: float
    notional: float
    is_payer: bool
    pay_receive: float = 1.0
    exercise_decision: str | None = None
    exercise_ts: datetime | None = None
    settlement_rate: float | None = None

    def __post_init__(self) -> None:
        if not self.trade_id.strip():
            raise ValueError("trade_id must not be empty")
        object.__setattr__(self, "ccy", normalize_ccy(self.ccy))
        csa_val = normalize_csa(self.csa)
        object.__setattr__(self, "csa", csa_val)
        if not self.rate_index.strip():
            raise ValueError("rate_index must not be empty")
        object.__setattr__(self, "expiry_ts", to_utc_datetime(self.expiry_ts))
        if self.swap_tenor_months < 1 or self.cash_freq < 1 or self.n_periods < 1:
            raise ValueError("swap_tenor_months, cash_freq, and n_periods must be >= 1")
        st = self.settlement_type.strip().upper()
        if st not in ("PHYSICAL", "CASH"):
            raise ValueError(f"Unsupported settlement_type {self.settlement_type!r}; expected PHYSICAL or CASH")
        object.__setattr__(self, "settlement_type", st)
        require_finite("strike", self.strike)
        if require_finite("notional", self.notional) <= 0.0:
            raise ValueError(f"notional must be > 0, got {self.notional}")
        if self.pay_receive not in (-1.0, 1.0):
            raise ValueError(f"pay_receive must be +1.0 or -1.0, got {self.pay_receive}")
        if self.exercise_decision is not None:
            dec = self.exercise_decision.strip().upper()
            if dec not in ("EXERCISED", "EXPIRED"):
                raise ValueError(f"Unsupported exercise_decision {self.exercise_decision!r}")
            object.__setattr__(self, "exercise_decision", dec)
            object.__setattr__(self, "exercise_ts", to_utc_datetime(self.exercise_ts) if self.exercise_ts is not None else self.expiry_ts)
        elif self.exercise_ts is not None or self.settlement_rate is not None:
            raise ValueError("exercise_ts and settlement_rate belong to an exercise_decision; none is given")
        if self.settlement_rate is not None:
            if self.exercise_decision != "EXERCISED" or self.settlement_type != "CASH":
                raise ValueError("settlement_rate is the rate an EXERCISED CASH swaption settled at")
            require_finite("settlement_rate", self.settlement_rate)

    def to_record(self) -> dict[str, object]:
        return {
            "TRADE_ID": self.trade_id,
            "CCY": self.ccy,
            "CSA": self.csa,
            "RATE_INDEX": self.rate_index,
            "EXPIRY_TS": self.expiry_ts,
            "SETTLE_DATE": self.settle_date,
            "SWAP_TENOR_MONTHS": self.swap_tenor_months,
            "CASH_FREQ": self.cash_freq,
            "N_PERIODS": self.n_periods,
            "SETTLEMENT_TYPE": self.settlement_type,
            "STRIKE": self.strike,
            "NOTIONAL": self.notional,
            "IS_PAYER": self.is_payer,
            "PAY_RECEIVE": self.pay_receive,
        }

    def to_event_record(self) -> dict[str, object] | None:
        """The swaption's ``PR_EXERCISE_EVENT`` row, or ``None`` while nothing is decided."""
        if self.exercise_decision is None:
            return None
        return {
            "TRADE_ID": self.trade_id,
            "EVENT_TS": self.exercise_ts,
            "DECISION": self.exercise_decision,
            "SETTLEMENT_RATE": self.settlement_rate,
        }


@dataclass(frozen=True, slots=True)
class SwaptionLegRow:
    """One underlying swap leg cashflow row matching ``PR_SWAPTION_LEG``."""

    trade_id: str
    leg_id: str
    cf_idx: int
    ccy: str
    csa: str
    coupon_type: str
    rate_index: str | None
    accrual_start_date: date
    accrual_end_date: date
    fixing_date: date | None
    obs_start_date: date | None
    obs_end_date: date | None
    pay_date: date
    dcf: float
    obs_dcf: float | None
    notional: float
    fixed_rate: float
    spread: float

    def __post_init__(self) -> None:
        require_finite("dcf", self.dcf)
        require_finite("notional", self.notional)
        require_finite("fixed_rate", self.fixed_rate)
        require_finite("spread", self.spread)
        if self.obs_dcf is not None:
            require_finite("obs_dcf", self.obs_dcf)

    def to_record(self) -> dict[str, object]:
        return {
            "TRADE_ID": self.trade_id,
            "LEG_ID": self.leg_id,
            "CF_IDX": self.cf_idx,
            "CCY": self.ccy,
            "CSA": self.csa,
            "COUPON_TYPE": self.coupon_type,
            "RATE_INDEX": self.rate_index,
            "ACCRUAL_START_DATE": self.accrual_start_date,
            "ACCRUAL_END_DATE": self.accrual_end_date,
            "FIXING_DATE": self.fixing_date,
            "OBS_START_DATE": self.obs_start_date,
            "OBS_END_DATE": self.obs_end_date,
            "PAY_DATE": self.pay_date,
            "DCF": self.dcf,
            "OBS_DCF": self.obs_dcf,
            "NOTIONAL": self.notional,
            "FIXED_RATE": self.fixed_rate,
            "SPREAD": self.spread,
        }
