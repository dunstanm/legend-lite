"""Table row schemas mirroring PR_CASHFLOW for pricing."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date

from pricing.market.symbols import require_finite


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
