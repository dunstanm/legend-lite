"""Tests for the solvers and the calibration engine's own mechanics (no database)."""

from __future__ import annotations

import datetime as dt
import unittest

from pricing import (
    CurveKnot,
    DiscountBinding,
    MarketData,
    MarketFitter,
    ScenarioRow,
    UniformCurveParamMap,
    each_scenario,
)
from pricing.maths.solvers import (
    LinearConstraint,
    QuadraticPenalty,
    kkt_active_set_jacobian,
    lu_factor,
    lu_solve,
    solve_qp_alm_ssn,
    solve_regularized_ls,
)


class SolversUnitTest(unittest.TestCase):
    """Verify LU, regularized least squares, ALM-SSN QP, and implicit KKT sensitivities."""

    def test_lu_and_regularized_ls(self) -> None:
        a = [[3.0, 1.0, -1.0], [1.0, 4.0, 2.0], [-1.0, 2.0, 5.0]]
        b = [2.0, 12.0, 14.5]
        lu, piv = lu_factor(a)
        x = lu_solve(lu, piv, b)
        self.assertAlmostEqual(x[0], 1.0, places=12)
        self.assertAlmostEqual(x[1], 1.5, places=12)
        self.assertAlmostEqual(x[2], 2.5, places=12)

        # Over-determined least squares with Tikhonov penalty
        jac = [[1.0, 0.0], [0.0, 1.0], [1.0, 1.0]]
        rhs = [1.0, 2.0, 3.0]
        dx = solve_regularized_ls(jac, rhs, damping=1e-12)
        self.assertAlmostEqual(dx[0], -1.0, places=10)
        self.assertAlmostEqual(dx[1], -2.0, places=10)

        pen = QuadraticPenalty(((1.0, -1.0),), (0.0,), weight=1.0)
        dx_pen = solve_regularized_ls(jac, rhs, penalties=(pen,), damping=0.0)
        self.assertGreater(abs(dx_pen[0] - dx[0]), 1e-3)

    def test_alm_ssn_qp_and_kkt_active_set_jacobian(self) -> None:
        # Minimize 0.5*(x0^2 + x1^2) + (-2*x0 - 3*x1) s.t. x0 + x1 <= 4, x0 >= 0, x1 >= 0
        # Unconstrained opt=(2, 3), sum=5 > 4 -> constraint x0 + x1 = 4 active -> opt=(1.5, 2.5)
        h = [[1.0, 0.0], [0.0, 1.0]]
        q = [-2.0, -3.0]
        lc = LinearConstraint(
            A_ineq=((1.0, 1.0), (-1.0, 0.0), (0.0, -1.0)),
            u_ineq=(4.0, 0.0, 0.0),
        )
        sol = solve_qp_alm_ssn(h, q, A_ineq=lc.A_ineq, u_ineq=lc.u_ineq)
        self.assertAlmostEqual(sol.x[0], 1.5, places=8)
        self.assertAlmostEqual(sol.x[1], 2.5, places=8)
        self.assertTrue(sol.active_mask[0])
        self.assertFalse(sol.active_mask[1])

        # KKT sensitivity d(x*)/d(q_0)
        sens = kkt_active_set_jacobian(h, [[1.0, 1.0]], [[-1.0], [0.0]])
        self.assertAlmostEqual(sens[0][0], -0.5, places=10)
        self.assertAlmostEqual(sens[1][0], 0.5, places=10)

        # Finite-difference check on solve_qp_alm_ssn
        eps = 1e-6
        sol_up = solve_qp_alm_ssn(h, [-2.0 + eps, -3.0], A_ineq=lc.A_ineq, u_ineq=lc.u_ineq)
        self.assertAlmostEqual((sol_up.x[0] - sol.x[0]) / eps, sens[0][0], places=5)
        self.assertAlmostEqual((sol_up.x[1] - sol.x[1]) / eps, sens[1][0], places=5)


class MarketFitterTest(unittest.TestCase):
    """The engine: one pricing run per iteration, bumps as scenarios, other scenarios untouched."""

    def test_one_run_per_iteration_and_other_scenarios_untouched(self) -> None:
        val = dt.date(2026, 1, 2)
        pillars = (dt.date(2027, 1, 2), dt.date(2028, 1, 2))
        other = CurveKnot("USD_OIS", 0, pillars[0], 0.09, "LOG_LINEAR_DF", "DAY2", "M1")
        base = MarketData(
            scenarios=(ScenarioRow("BASE", val), ScenarioRow("DAY2", val)),
            curve_knots=(other,),
            discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),),
        )
        targets = (0.031, 0.047)
        seen: list[list[str]] = []

        def residuals(market: MarketData, scenario_ids):
            seen.append(list(scenario_ids))
            self.assertEqual({s.scenario_id for s in market.scenarios}, set(scenario_ids))  # DAY2 is not priced
            out = {}
            for sid in scenario_ids:
                rates = {k.knot_idx: k.zero_rate for k in market.curve_knots if k.scenario_id == sid}
                out[sid] = [rates[0] ** 2 - targets[0] ** 2, rates[0] * rates[1] - targets[0] * targets[1]]
            return out

        pm = UniformCurveParamMap("USD_OIS", val, pillars, initial_rates=(0.02, 0.02))
        fit = MarketFitter(pm).fit(base, residuals, model_id="M1")
        self.assertAlmostEqual(fit.params[0], targets[0], places=9)
        self.assertAlmostEqual(fit.params[1], targets[1], places=9)
        self.assertEqual(fit.param_ids, ("MM~IR~USD-OIS~ZERO~1Y", "MM~IR~USD-OIS~ZERO~2Y"))
        self.assertEqual(fit.pricing_runs, fit.iterations)
        self.assertEqual(len(seen), fit.iterations)
        self.assertTrue(all(len(ids) == 3 for ids in seen))  # the base point and one bump per parameter
        self.assertIn(other, fit.market_data.curve_knots)
        self.assertEqual({k.scenario_id for k in fit.market_data.curve_knots}, {"BASE", "DAY2"})
        # a one-scenario residual adapts to the same engine
        single = MarketFitter(pm).fit(
            base,
            each_scenario(lambda m: [k.zero_rate - 0.05 for k in sorted(m.curve_knots, key=lambda k: k.knot_idx)]),
            model_id="M1",
        )
        self.assertAlmostEqual(single.params[0], 0.05, places=10)

        # quotes that cannot all be met: the fit stops at the least-squares point and says it converged, although
        # with residual left over and a bumped Jacobian its step never reaches the step tolerance
        from pricing.market.calibration import ConstrainedAlmSsnSolver, RegularizedGaussNewtonSolver

        def torn(m: MarketData):
            z = [k.zero_rate for k in sorted(m.curve_knots, key=lambda k: k.knot_idx)]
            return [z[0] - 0.03, z[0] - 0.05, z[1] - 0.04, 10.0 * z[0] * z[1] - 0.02]

        for solver in (ConstrainedAlmSsnSolver(tol=1e-11, max_iter=60), RegularizedGaussNewtonSolver(tol=1e-13, max_iter=60)):
            over = MarketFitter(pm, solver=solver).fit(base, each_scenario(torn), model_id="M1")
            self.assertTrue(over.converged, type(solver).__name__)
            self.assertLess(over.iterations, 20, type(solver).__name__)
            self.assertGreater(over.max_abs_residual, 1e-3)  # residual is left over: the quotes disagree
            self.assertAlmostEqual(over.params[0], 0.04066, places=4)  # the least-squares point, the same for both

        # what the fit leaves for risk. Level one: its parameters, shifted by name from their fitted values
        shifter = fit.shifter()
        self.assertEqual(shifter.param_ids, fit.param_ids)
        patch = shifter.shift_patch(scenario_id="UP", shifts={fit.param_ids[1]: 0.001})
        self.assertEqual([k.scenario_id for k in patch.curve_knots], ["UP", "UP"])
        self.assertAlmostEqual(patch.curve_knots[0].zero_rate, targets[0], places=9)
        self.assertAlmostEqual(patch.curve_knots[1].zero_rate, targets[1] + 0.001, places=9)
        with self.assertRaises(KeyError):
            shifter.shift_patch(scenario_id="UP", shifts={"MM~IR~USD-OIS~ZERO~50Y": 0.001})
        # level two: d(parameter) / d(input). The parameters solve to the targets, so it is the identity
        inputs = ("MD~IR~USD~DEPO~1Y", "MD~IR~USD~DEPO~2Y")
        d_residual = [[-2.0 * targets[0], 0.0], [-targets[1], -targets[0]]]
        jac = fit.input_jacobian(inputs, d_residual)
        for i, pid in enumerate(fit.param_ids):
            for j, name in enumerate(inputs):
                self.assertAlmostEqual(jac[pid][name], 1.0 if i == j else 0.0, places=4)  # a forward-difference Jacobian
        with self.assertRaises(ValueError):
            fit.input_jacobian(fit.param_ids, d_residual)  # a model parameter is not an input


class CalibrationErrorAndLuScaleTest(unittest.TestCase):
    """A fit that leaves the region the pricer accepts says so as a CalibrationError; LU's singularity test is
    relative to the matrix; the normal equations are public."""

    VAL = dt.date(2026, 1, 2)
    PILLARS = (dt.date(2027, 1, 2), dt.date(2028, 1, 2))

    def _base(self) -> MarketData:
        return MarketData(scenarios=(ScenarioRow("BASE", self.VAL),), curve_knots=(), discount_bindings=(DiscountBinding("USD", "USD_OIS", "USD", "M1"),))

    def test_a_refused_trial_point_is_a_calibration_error_naming_the_point_and_the_refusal(self) -> None:
        import math

        from pricing import CalibrationError

        def pricer(market: MarketData, scenario_ids):
            # Newton on a cube root doubles its distance from the root each step and changes side: it diverges from
            # any start. The pricer refuses a zero rate past 100%, as the model refuses a curve it cannot price.
            out = {}
            for sid in scenario_ids:
                z = {k.knot_idx: k.zero_rate for k in market.curve_knots if k.scenario_id == sid}
                if abs(z[0]) > 1.0:
                    raise ValueError(f"CURVE_KNOT_INVALID: model M1, scenario {sid}, curve USD_OIS")
                out[sid] = [math.copysign(abs(z[0] - 0.03) ** (1.0 / 3.0), z[0] - 0.03), z[1] - 0.04]
            return out

        pm = UniformCurveParamMap("USD_OIS", self.VAL, self.PILLARS, initial_rates=(0.05, 0.02))
        with self.assertRaises(CalibrationError) as caught:
            MarketFitter(pm).fit(self._base(), pricer, model_id="M1")
        e = caught.exception
        self.assertIsInstance(e, RuntimeError)
        self.assertGreater(e.pricing_run, 3)
        self.assertEqual(tuple(e.params), pm.param_ids)  # the trial point, by parameter id
        self.assertGreater(abs(e.params["MM~IR~USD-OIS~ZERO~1Y"]), 0.9)
        self.assertRegex(str(e), rf"^the fit diverged: the trial point of pricing run {e.pricing_run} \(MM~IR~USD-OIS~ZERO~1Y=-?\d")
        self.assertIn("MM~IR~USD-OIS~ZERO~2Y=", str(e))
        self.assertRegex(str(e), r"\), or a bump of it, was refused: CURVE_KNOT_INVALID: model M1, scenario BASE(__FIT_0)?, curve USD_OIS$")
        self.assertIsInstance(e.__cause__, ValueError)  # the pricer's own refusal
        self.assertIn("CURVE_KNOT_INVALID", str(e.__cause__))

        # a starting point the pricer refuses is not a divergence, and says so
        with self.assertRaises(CalibrationError) as caught:
            MarketFitter(pm).fit(self._base(), pricer, model_id="M1", initial_params=(5.0, 0.02))
        self.assertEqual(caught.exception.pricing_run, 1)
        self.assertRegex(str(caught.exception), r"^the fit could not start: the starting point \(MM~IR~USD-OIS~ZERO~1Y=5, ")
        self.assertEqual(caught.exception.params, {"MM~IR~USD-OIS~ZERO~1Y": 5.0, "MM~IR~USD-OIS~ZERO~2Y": 0.02})

        # a residual that is not a number is refused the same way, at the point that gave it
        def nan_pricer(market: MarketData, scenario_ids):
            return {sid: [float("nan"), 0.0] for sid in scenario_ids}

        with self.assertRaises(CalibrationError) as caught:
            MarketFitter(pm).fit(self._base(), nan_pricer, model_id="M1")
        self.assertIn("residual[0] must be finite", str(caught.exception))

        # ... and so is one that is a number at the point and not at a bump of it (it would be a Jacobian of NaN)
        def nan_at_a_bump(market: MarketData, scenario_ids):
            return {sid: [float("nan") if sid.endswith("__FIT_1") else 0.5, 0.25] for sid in scenario_ids}

        with self.assertRaises(CalibrationError) as caught:
            MarketFitter(pm).fit(self._base(), nan_at_a_bump, model_id="M1")
        self.assertIn("residual at the bump of MM~IR~USD-OIS~ZERO~2Y[0] must be finite", str(caught.exception))
        self.assertEqual(caught.exception.pricing_run, 1)

        # and a fit that stays where the pricer prices is untouched
        def fine(market: MarketData, scenario_ids):
            return {sid: [k.zero_rate - 0.03 - 0.01 * k.knot_idx for k in sorted((k for k in market.curve_knots if k.scenario_id == sid), key=lambda k: k.knot_idx)]
                    for sid in scenario_ids}

        fit = MarketFitter(pm).fit(self._base(), fine, model_id="M1")
        self.assertAlmostEqual(fit.params[1], 0.04, places=9)
        self.assertEqual(fit.pricing_runs, fit.iterations)

    def test_lu_singularity_is_relative_to_the_pivots_row_and_column(self) -> None:
        from pricing.maths.solvers import solve_linear_system

        # a well-conditioned matrix of tiny entries (a Jacobian in other units) is solved: 2x + y = 3, x + 3y = 4
        tiny = [[2e-18, 1e-18], [1e-18, 3e-18]]
        x = lu_solve(*lu_factor(tiny), [3e-18, 4e-18])
        self.assertAlmostEqual(x[0], 1.0, places=12)
        self.assertAlmostEqual(x[1], 1.0, places=12)
        # a matrix of large entries, rank one but for a last-place difference: what elimination leaves is rounding,
        # far above any absolute floor and far below the matrix's own precision
        large = [[1e11, 3e11], [3e11, 9e11 + 1e-4]]
        with self.assertRaisesRegex(RuntimeError, r"Singular matrix while factoring 'large' at column 1: pivot .* against entries up to 3\.000e\+11 in its row and column"):
            lu_factor(large, label="large")
        # the same shape at unit scale has a real second pivot and is solved
        unit = [[1.0, 3.0], [3.0, 9.0 + 1e-4]]
        y = lu_solve(*lu_factor(unit), [4.0, 12.0 + 1e-4])
        self.assertAlmostEqual(y[0], 1.0, places=6)
        self.assertAlmostEqual(y[1], 1.0, places=6)
        # exactly singular, and all zero
        for label, mat in (("rank_one", [[1.0, 2.0], [2.0, 4.0]]), ("zero", [[0.0, 0.0], [0.0, 0.0]])):
            with self.assertRaisesRegex(RuntimeError, f"Singular matrix while factoring '{label}'"):
                lu_factor(mat, label=label)
        # rows and columns of very different scale are regular systems, and are solved at every scale: one residual
        # in other units (a scaled row), and a KKT matrix [[H, A'], [A, 0]] whose H is large (weights of 1/bp^2),
        # where the last pivot is near A H^-1 A': small against H, not against A
        z = solve_linear_system([[1e8, 5e7], [1e-9, 2e-9]], [1.5e8, 3e-9])
        self.assertAlmostEqual(z[0], 1.0, places=9)
        self.assertAlmostEqual(z[1], 1.0, places=9)
        for s in (1.0, 1e4, 1e8, 1e12, 1e14):
            h_mat = [[s * 1.0, s * 0.1], [s * 0.1, s * 2.0]]
            sens = kkt_active_set_jacobian(h_mat, [[1.0, 1.0]], [[s, 0.0], [0.0, s]])
            # on x0 + x1 fixed, the solution moves along (1, -1): dx/drhs is the same at every scale of H
            self.assertAlmostEqual(sens[0][0], -sens[1][0], places=9, msg=str(s))
            self.assertAlmostEqual(sens[0][0], kkt_active_set_jacobian([[1.0, 0.1], [0.1, 2.0]], [[1.0, 1.0]], [[1.0, 0.0], [0.0, 1.0]])[0][0], places=9, msg=str(s))

    def test_a_constrained_fit_with_large_weights_still_solves(self) -> None:
        from pricing.maths.solvers import LinearConstraint as LC
        from pricing.market.calibration import ConstrainedAlmSsnSolver

        def pricer(market: MarketData, scenario_ids):
            return {sid: [k.zero_rate - 0.03 - 0.01 * k.knot_idx for k in sorted((k for k in market.curve_knots if k.scenario_id == sid), key=lambda k: k.knot_idx)]
                    for sid in scenario_ids}

        pm = UniformCurveParamMap("USD_OIS", self.VAL, self.PILLARS, initial_rates=(0.05, 0.02))
        cap = LC(A_ineq=[[1.0, 0.0]], u_ineq=[0.02])  # the first rate held at or below 2%
        fit = MarketFitter(pm, solver=ConstrainedAlmSsnSolver(), extra_constraints=[cap]).fit(self._base(), pricer, model_id="M1", weights=[1e8, 1e8])
        self.assertAlmostEqual(fit.params[0], 0.02, places=8)
        self.assertAlmostEqual(fit.params[1], 0.04, places=8)

    def test_the_normal_equations_are_public(self) -> None:
        import pricing.maths
        from pricing.maths import accumulate_normal_equations, solvers

        self.assertIn("accumulate_normal_equations", pricing.maths.__all__)
        self.assertIn("accumulate_normal_equations", solvers.__all__)
        self.assertFalse(hasattr(solvers, "_accumulate_normal_equations"))  # one name, no private alias
        # H = J'WJ + damping, g = J'Wr: three residuals in two parameters, the third weighted twice
        h_mat, g_vec = accumulate_normal_equations([[1.0, 0.0], [0.0, 1.0], [1.0, 1.0]], [1.0, 2.0, 3.0], weights=[1.0, 1.0, 2.0], damping=0.5)
        self.assertEqual(h_mat, [[3.5, 2.0], [2.0, 3.5]])
        self.assertEqual(g_vec, [7.0, 8.0])


if __name__ == "__main__":
    unittest.main()
