"""Curve risk for cashflow trades: PV, parallel DV01 and gamma, key-rate DV01, cross gamma.

A report in the units a rates desk reads (per basis point), produced by the generic engine
(:mod:`pricing.risk.sensitivities`) over the zero rates of the curves in the market
(:class:`~pricing.market.param_maps.CurveZeroRateMap`). Every bumped curve is a scenario and the whole report is
ONE ``pricing::cashflowPvs()`` run. Key rates are keyed by parameter name (``MM~IR~USD-OIS~ZERO~1Y``).
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from pricing.engines.pure_runner import run_pure_cashflow_pvs
from pricing.instruments.rows import CashflowRow, OisObsRow
from pricing.market.data import MarketData
from pricing.market.param_maps import CurveZeroRateMap
from pricing.market.params import ScenarioValues, restrict_to_models
from pricing.market.symbols import require_finite
from pricing.risk.sensitivities import parallel_direction, run_sensitivities, unit_directions

CrossPair = tuple[str, str]
_BP = 1e-4


def cashflow_pv_values(
    cashflows: Sequence[CashflowRow], *, ois_obs: Sequence[OisObsRow] = (), pricing_dir: Path | None = None
) -> ScenarioValues:
    """The values :func:`~pricing.risk.sensitivities.run_sensitivities` moves, for cashflow trades: each scenario's
    PVs from one ``pricing::cashflowPvs()`` run, keyed ``(model_id, trade_id, ccy, csa)``."""

    def values(market: MarketData, scenario_ids: Sequence[str]) -> dict[str, dict[Any, float]]:
        pvs = run_pure_cashflow_pvs(cashflows, market, ois_obs=ois_obs, pricing_dir=pricing_dir)
        out: dict[str, dict[Any, float]] = {sid: {} for sid in scenario_ids}
        for (model, sid, trade, ccy, csa), pv in pvs.items():
            if sid in out:
                out[sid][(model, trade, ccy, csa)] = pv
        return out

    return values


@dataclass(frozen=True, slots=True)
class TradeRisk:
    """Curve sensitivities of one ``(model_id, trade_id, ccy, csa)``, per basis point (gammas per bp squared)."""

    model_id: str
    trade_id: str
    ccy: str
    csa: str
    pv: float
    parallel_dv01: float
    parallel_gamma: float
    kr01: dict[str, float]
    kr01_gamma: dict[str, float]
    cross_gamma: dict[CrossPair, float]


@dataclass(frozen=True, slots=True)
class RiskReport:
    """Curve risk keyed by ``(model_id, trade_id, ccy, csa)``."""

    bump_bp: float
    base_scenario_id: str
    scenario_count: int
    trades: dict[tuple[str, str, str, str], TradeRisk]


def run_risk_report(
    cashflows: Sequence[CashflowRow],
    base_market: MarketData,
    *,
    bump_bp: float = 1.0,
    include_kr01: bool = True,
    include_kr01_gamma: bool = False,
    cross_gamma_pairs: Sequence[CrossPair] = (),
    base_scenario_id: str = "BASE",
    curve_ids: Sequence[str] | None = None,
    model_ids: Sequence[str] | None = None,
    ois_obs: Sequence[OisObsRow] = (),
    pricing_dir: Path | None = None,
) -> RiskReport:
    """PV, parallel DV01 and gamma, key-rate DV01 (and gamma) and cross gamma, in one batched Pure run.

    The shocks are shared by every selected model, so models are compared over identical moves.
    ``cross_gamma_pairs`` are pairs of parameter names. An unknown curve or model is refused.
    """
    b = require_finite("bump_bp", bump_bp)
    if b <= 0.0:
        raise ValueError(f"bump_bp must be > 0, got {bump_bp}")
    market = restrict_to_models(base_market, model_ids) if model_ids is not None else base_market
    knots = CurveZeroRateMap(market, scenario_id=base_scenario_id, curve_ids=curve_ids)
    parallel = parallel_direction(knots)
    # the parallel move, then one direction per knot: all of them for key rates, else only those a cross pair names
    needed = {n for pair in cross_gamma_pairs for n in pair}
    directions = [parallel, *(d for d in unit_directions(knots) if include_kr01 or d.name in needed)]
    risk = run_sensitivities(
        knots,
        market,
        cashflow_pv_values(cashflows, ois_obs=ois_obs, pricing_dir=pricing_dir),
        directions=directions,
        scenario_id=base_scenario_id,
        bump=b * _BP,
        cross_pairs=cross_gamma_pairs,
    )
    trades: dict[tuple[str, str, str, str], TradeRisk] = {}
    for key, pv in sorted(risk.base.items()):
        model, trade, ccy, csa = key
        kr = {n: v * _BP for n, v in risk.delta[key].items() if n != parallel.name} if include_kr01 else {}
        trades[key] = TradeRisk(
            model_id=model,
            trade_id=trade,
            ccy=ccy,
            csa=csa,
            pv=pv,
            parallel_dv01=risk.delta[key][parallel.name] * _BP,
            parallel_gamma=risk.gamma[key][parallel.name] * _BP * _BP,
            kr01=kr,
            kr01_gamma=(
                {n: v * _BP * _BP for n, v in risk.gamma[key].items() if n != parallel.name}
                if include_kr01 and include_kr01_gamma
                else {}
            ),
            cross_gamma={pair: v * _BP * _BP for pair, v in risk.cross_gamma[key].items()},
        )
    return RiskReport(b, base_scenario_id, risk.scenario_count, trades)

