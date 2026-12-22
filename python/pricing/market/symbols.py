"""Canonical currency, rate-index, and curve-symbol conventions for linear rates pricing."""

from __future__ import annotations

import math
from dataclasses import dataclass

# the model a row belongs to when the caller names none; "BASE" is the default scenario's name, so it is not reused here
DEFAULT_MODEL_ID = "DEFAULT"
# the one currency every FX rate today is held against: MM_FX_TODAY holds USD/CCY, the amount of USD for one unit of CCY
NUMERAIRE_CCY = "USD"
# the curve layer whose knots are the zero-rate pillars: what the solver writes and the risk bumps move
BUMP_LAYER_ID = "BASE"


@dataclass(frozen=True)
class RateIndexConvention:
    """Contractual market conventions for an explicitly registered interest-rate index."""

    rate_index: str
    ccy: str
    kind: str  # "OIS" or "TERM"
    tenor: str
    day_count: str
    fixing_calendar: str
    payment_calendar: str
    fixing_lag_days: int
    spot_lag_days: int = 2
    default_payment_lag_days: int = 0


RATE_INDEX_CONVENTIONS: dict[str, RateIndexConvention] = {
    # Active G10 overnight RFR indices
    "USD-SOFR": RateIndexConvention("USD-SOFR", "USD", "OIS", "1D", "ACT/360", "US_SOFR", "USNY", 0, 2, 2),
    "EUR-ESTR": RateIndexConvention("EUR-ESTR", "EUR", "OIS", "1D", "ACT/360", "TARGET", "TARGET", 0, 2, 1),
    "GBP-SONIA": RateIndexConvention("GBP-SONIA", "GBP", "OIS", "1D", "ACT/365F", "GBLO", "GBLO", 0, 0, 0),
    "JPY-TONAR": RateIndexConvention("JPY-TONAR", "JPY", "OIS", "1D", "ACT/365F", "JPTO", "JPTO", 0, 2, 2),
    "CHF-SARON": RateIndexConvention("CHF-SARON", "CHF", "OIS", "1D", "ACT/360", "CHZU", "CHZU", 0, 2, 2),
    "AUD-AONIA": RateIndexConvention("AUD-AONIA", "AUD", "OIS", "1D", "ACT/365F", "AUSY", "AUSY", 0, 1, 0),
    "CAD-CORRA": RateIndexConvention("CAD-CORRA", "CAD", "OIS", "1D", "ACT/365F", "CATO", "CATO", 0, 1, 0),
    # Active G10 term benchmarks
    "USD-TERM-3M": RateIndexConvention("USD-TERM-3M", "USD", "TERM", "3M", "ACT/360", "US_SOFR", "USNY", -2, 2, 0),
    "USD-TERM-6M": RateIndexConvention("USD-TERM-6M", "USD", "TERM", "6M", "ACT/360", "US_SOFR", "USNY", -2, 2, 0),
    "EUR-EURIBOR-1M": RateIndexConvention("EUR-EURIBOR-1M", "EUR", "TERM", "1M", "ACT/360", "TARGET", "TARGET", -2, 2, 0),
    "EUR-EURIBOR-3M": RateIndexConvention("EUR-EURIBOR-3M", "EUR", "TERM", "3M", "ACT/360", "TARGET", "TARGET", -2, 2, 0),
    "EUR-EURIBOR-6M": RateIndexConvention("EUR-EURIBOR-6M", "EUR", "TERM", "6M", "ACT/360", "TARGET", "TARGET", -2, 2, 0),
    "EUR-EURIBOR-12M": RateIndexConvention(
        "EUR-EURIBOR-12M", "EUR", "TERM", "12M", "ACT/360", "TARGET", "TARGET", -2, 2, 0
    ),
    "JPY-TIBOR-1M": RateIndexConvention("JPY-TIBOR-1M", "JPY", "TERM", "1M", "ACT/365F", "JPTO", "JPTO", -2, 2, 0),
    "JPY-TIBOR-3M": RateIndexConvention("JPY-TIBOR-3M", "JPY", "TERM", "3M", "ACT/365F", "JPTO", "JPTO", -2, 2, 0),
    "JPY-TIBOR-6M": RateIndexConvention("JPY-TIBOR-6M", "JPY", "TERM", "6M", "ACT/365F", "JPTO", "JPTO", -2, 2, 0),
    "AUD-BBSW-3M": RateIndexConvention("AUD-BBSW-3M", "AUD", "TERM", "3M", "ACT/365F", "AUSY", "AUSY", 0, 1, 0),
    "AUD-BBSW-6M": RateIndexConvention("AUD-BBSW-6M", "AUD", "TERM", "6M", "ACT/365F", "AUSY", "AUSY", 0, 1, 0),
}

DEFAULT_OIS_BY_CCY: dict[str, str] = {
    "USD": "USD-SOFR",
    "EUR": "EUR-ESTR",
    "GBP": "GBP-SONIA",
    "JPY": "JPY-TONAR",
    "CHF": "CHF-SARON",
    "AUD": "AUD-AONIA",
    "CAD": "CAD-CORRA",
}

DEFAULT_TERM_BY_CCY_MONTHS: dict[tuple[str, int], str] = {
    ("USD", 3): "USD-TERM-3M",
    ("USD", 6): "USD-TERM-6M",
    ("EUR", 1): "EUR-EURIBOR-1M",
    ("EUR", 3): "EUR-EURIBOR-3M",
    ("EUR", 6): "EUR-EURIBOR-6M",
    ("EUR", 12): "EUR-EURIBOR-12M",
    ("JPY", 1): "JPY-TIBOR-1M",
    ("JPY", 3): "JPY-TIBOR-3M",
    ("JPY", 6): "JPY-TIBOR-6M",
    ("AUD", 3): "AUD-BBSW-3M",
    ("AUD", 6): "AUD-BBSW-6M",
}

DEFAULT_PAYMENT_CALENDAR_BY_CCY: dict[str, str] = {
    "USD": "USNY",
    "EUR": "TARGET",
    "GBP": "GBLO",
    "JPY": "JPTO",
    "CHF": "CHZU",
    "AUD": "AUSY",
    "CAD": "CATO",
}


def normalize_ccy(ccy: str) -> str:
    c = ccy.strip().upper()
    if len(c) != 3 or not c.isalpha():
        raise ValueError(f"Expected 3-letter ISO currency code, got {ccy!r}")
    return c


def normalize_rate_index(rate_index: str) -> str:
    idx = rate_index.strip().upper().replace("_", "-")
    if not idx:
        raise ValueError("rate_index must be non-empty")
    return idx


def get_index_convention(rate_index: str) -> RateIndexConvention:
    """Return the registered :class:`RateIndexConvention`; refuses unregistered indices."""
    norm = normalize_rate_index(rate_index)
    if norm not in RATE_INDEX_CONVENTIONS:
        raise KeyError(
            f"Unregistered rate_index {rate_index!r}; register it in RATE_INDEX_CONVENTIONS "
            "instead of relying on name heuristics"
        )
    return RATE_INDEX_CONVENTIONS[norm]


# A CSA names the collateral a trade is discounted under. It is written into curve and parameter names and into keys
# joined by '|', so it is one upper-case code: no space, '.', ',', '|' or '-' (which those names and keys use).
_CSA_FORBIDDEN = (" ", ".", ",", "|", "-")


def normalize_csa(csa: str) -> str:
    """``csa`` trimmed and upper-cased; an empty code, or one with a space, ``.``, ``,``, ``|`` or ``-``, is refused."""
    c = csa.strip().upper()
    if not c:
        raise ValueError("csa must not be empty")
    bad = sorted({ch for ch in c if ch in _CSA_FORBIDDEN or ch.isspace()})
    if bad:
        raise ValueError(f"csa must be one code with no space, '.', ',', '|' or '-', got {csa!r}")
    return c


# A vanilla fixed-float swap's (fixed, float) payment frequencies by currency, for a spec or a quote that names none.
# Only a currency with one convention at every tenor has an entry (AUD's is quarterly to 3Y and semi-annual beyond,
# so it has none); another currency's spec must give both.
DEFAULT_SWAP_FREQS_BY_CCY: dict[str, tuple[str, str]] = {
    "USD": ("1Y", "3M"),
    "EUR": ("1Y", "6M"),
    "JPY": ("6M", "6M"),
}


def default_swap_freqs(ccy: str) -> tuple[str, str]:
    """The currency's default ``(fixed_freq, float_freq)``; a currency with none registered is refused."""
    c = normalize_ccy(ccy)
    if c not in DEFAULT_SWAP_FREQS_BY_CCY:
        raise KeyError(f"No default swap frequencies registered for currency {ccy!r}; give fixed_freq and float_freq")
    return DEFAULT_SWAP_FREQS_BY_CCY[c]


def resolve_swap_freqs(ccy: str, fixed_freq: str | None, float_freq: str | None, rate_index: str | None) -> tuple[str, str]:
    """A swap's ``(fixed_freq, float_freq)`` with what was not given filled in: the fixed side from the currency's
    default; the floating side from the named term index's tenor, else from the currency's default. A trade and a
    quote resolve through this one rule, so a curve fitted to default quotes prices a default trade on the same index.
    The answer is fixed when the spec is made: naming another index afterwards does not move it."""
    if fixed_freq is None:
        fixed_freq = default_swap_freqs(ccy)[0]
    if float_freq is None:
        named = get_index_convention(rate_index) if rate_index is not None else None
        float_freq = named.tenor if named is not None and named.kind == "TERM" else default_swap_freqs(ccy)[1]
    return fixed_freq, float_freq


def default_ois_index(ccy: str) -> str:
    c = normalize_ccy(ccy)
    if c not in DEFAULT_OIS_BY_CCY:
        raise KeyError(f"No default OIS index registered for currency {ccy!r}")
    return DEFAULT_OIS_BY_CCY[c]


def default_term_index(ccy: str, freq_months: int = 3) -> str:
    c = normalize_ccy(ccy)
    key = (c, int(freq_months))
    if key not in DEFAULT_TERM_BY_CCY_MONTHS:
        raise KeyError(f"No default {freq_months}M term index registered for currency {ccy!r}")
    return DEFAULT_TERM_BY_CCY_MONTHS[key]


def discount_curve_symbol(ccy: str, csa: str | None = None) -> str:
    """Canonical discount curve ID matching ``projects/pricing/MANIFEST.md``."""
    c = normalize_ccy(ccy)
    if csa is None or not csa.strip() or csa.strip().upper() == c:
        return f"{c}_OIS"
    return f"{c}_DISC_{normalize_ccy(csa)}"


def proj_curve_symbol(rate_index: str, *, single_curve_ois: bool = True) -> str:
    """Canonical projection curve ID for an explicitly registered ``rate_index``."""
    conv = get_index_convention(rate_index)
    if conv.kind == "OIS" and single_curve_ois:
        return discount_curve_symbol(conv.ccy)
    parts = conv.rate_index.split("-")
    suffix = parts[-1] if len(parts) >= 2 else conv.rate_index
    return f"{conv.ccy}_{suffix}"


def require_finite(name: str, val: float) -> float:
    f = float(val)
    if not math.isfinite(f):
        raise ValueError(f"{name} must be finite, got {val!r}")
    return f
