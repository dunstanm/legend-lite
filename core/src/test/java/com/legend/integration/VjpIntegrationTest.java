// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * End-to-end execution tests, on each database lane, for reverse-mode
 * {@code meta::legend::lite::vjp}: branch guard safety, Bachelier &amp; Hagan Normal SABR VJP,
 * chained two-stage cotangent seed propagation, cross-row relational gather/scatter-add curve loss,
 * and diamond DAG differentiation.
 */
public class VjpIntegrationTest extends AbstractDatabaseTest {

    private String baseModelWithQuantFns() {
        return getCompletePureModelWithRuntime() + """
                ###Pure
                function test::cnd(x: Float[1]): Float[1] {
                    0.5 * (1.0 + erf($x / sqrt(2.0)))
                }

                function test::npdf(x: Float[1]): Float[1] {
                    exp(-0.5 * $x * $x) / sqrt(2.0 * pi())
                }

                function test::bachelierCall(F: Float[1], K: Float[1], T: Float[1], sigma: Float[1]): Float[1] {
                    let s = $sigma * sqrt($T);
                    let d = ($F - $K) / $s;
                    ($F - $K) * test::cnd($d) + $s * test::npdf($d);
                }

                function test::sabrNormalVol(F: Float[1], K: Float[1], T: Float[1], alpha: Float[1], beta: Float[1], rho: Float[1], nu: Float[1]): Float[1] {
                    let fMid = 0.5 * ($F + $K);
                    let fkBeta = pow($fMid, $beta);
                    let df = $F - $K;
                    let z = ($nu / $alpha) * $df / $fkBeta;
                    let x = log((sqrt(1.0 - 2.0 * $rho * $z + $z * $z) + $z - $rho) / (1.0 - $rho));
                    let factor = 1.0 + (((2.0 - 3.0 * $rho * $rho) / 24.0) * $nu * $nu
                            + ($rho * $beta * $nu * $alpha) / (4.0 * $fkBeta)
                            + (($beta * ($beta - 1.0)) * $alpha * $alpha) / (24.0 * $fkBeta * $fkBeta)) * $T;
                    ($alpha * $fkBeta * ($z / $x) * $factor)->toFloat();
                }

                function test::step(u: Float[1]): Float[1] {
                    let t = 0.4 * $u + 0.3 * sin($u) + 0.5;
                    $t * $t + exp(0.2 * $t) - 0.1 * log(1.0 + $t * $t);
                }
                """;
    }

    @BeforeEach
    void setUp() throws SQLException {
        connection = backend().open();
        setupDatabase();
    }

    @AfterEach
    void tearDown() throws SQLException {
        if (connection != null) {
            connection.close();
        }
    }

    @Test
    void testBranchGuardSafetyDoesNotEvaluateLogOrReciprocalOnUntakenArms() throws SQLException {
        String q = "#TDS\nid, x\n1, -2.0\n2, 0.0\n3, 2.5\n#"
                + "->vjp(~y: r | if($r.x > 0.0, |log($r.x) + 1.0 / $r.x, |0.0), ~x)"
                + "->sort(ascending(~id))";
        var res = Lean.run(baseModelWithQuantFns(), q, "test::TestRuntime", connection);
        assertEquals(3, res.rowCount());
        // x = -2.0 -> 0, 0
        assertEquals(0.0, num(res, 0, 2), 1e-12);
        assertEquals(0.0, num(res, 0, 3), 1e-12);
        // x = 0.0 -> 0, 0
        assertEquals(0.0, num(res, 1, 2), 1e-12);
        assertEquals(0.0, num(res, 1, 3), 1e-12);
        // x = 2.5 -> log(2.5) + 0.4, 0.4 - 0.16
        assertEquals(Math.log(2.5) + 0.4, num(res, 2, 2), 1e-12);
        assertEquals(0.4 - 0.16, num(res, 2, 3), 1e-12);
    }

    @Test
    void testBachelierCallVjpMatchesAnalyticGreeksAcrossItmAtmOtm() throws SQLException {
        String q = "#TDS\nid, F, K, T, sigma\n"
                + "1, 0.035, 0.025, 2.0, 0.008\n"
                + "2, 0.030, 0.030, 1.5, 0.010\n"
                + "3, 0.020, 0.032, 3.0, 0.007\n#"
                + "->vjp(~pv: r | test::bachelierCall($r.F, $r.K, $r.T, $r.sigma), ~[F, K, T, sigma])"
                + "->sort(ascending(~id))";
        var res = Lean.run(baseModelWithQuantFns(), q, "test::TestRuntime", connection);
        double[][] cases = {
                {0.035, 0.025, 2.0, 0.008},
                {0.030, 0.030, 1.5, 0.010},
                {0.020, 0.032, 3.0, 0.007},
        };
        for (int i = 0; i < cases.length; i++) {
            double f = cases[i][0];
            double k = cases[i][1];
            double t = cases[i][2];
            double sig = cases[i][3];
            double s = sig * Math.sqrt(t);
            double d = (f - k) / s;
            double nd = 0.5 * (1.0 + erfApprox(d / Math.sqrt(2.0)));
            double pdf = Math.exp(-0.5 * d * d) / Math.sqrt(2.0 * Math.PI);
            double pv = (f - k) * nd + s * pdf;
            double dF = nd;
            double dK = -nd;
            double dSigma = Math.sqrt(t) * pdf;
            double dT = 0.5 * sig / Math.sqrt(t) * pdf;

            assertEquals(pv, num(res, i, 5), 1e-12);
            assertEquals(dF, num(res, i, 6), 1e-11);
            assertEquals(dK, num(res, i, 7), 1e-11);
            assertEquals(dT, num(res, i, 8), 1e-11);
            assertEquals(dSigma, num(res, i, 9), 1e-10);
        }
    }

    @Test
    void testSabrPlusBachelierSingleAndChainedVjpMatchCentralFdAndEachOther() throws SQLException {
        String model = baseModelWithQuantFns();
        double f = 0.032;
        double k = 0.042;
        double t = 2.0;
        double alpha = 0.0085;
        double beta = 0.55;
        double rho = -0.25;
        double nu = 0.42;

        String tds = "#TDS\nid, F, K, T, alpha, beta, rho, nu\n"
                + "1, " + f + ", " + k + ", " + t + ", " + alpha + ", " + beta + ", " + rho + ", " + nu + "\n#";

        String singleQ = tds
                + "->vjp(~pv: r | test::bachelierCall($r.F, $r.K, $r.T, "
                + "test::sabrNormalVol($r.F, $r.K, $r.T, $r.alpha, $r.beta, $r.rho, $r.nu)), "
                + "~[F, alpha, rho, nu])";
        var single = Lean.run(model, singleQ, "test::TestRuntime", connection);

        double h = 1e-6;
        double pv0 = sabrCall(f, k, t, alpha, beta, rho, nu);
        double fdF = (sabrCall(f + h, k, t, alpha, beta, rho, nu) - sabrCall(f - h, k, t, alpha, beta, rho, nu)) / (2 * h);
        double fdAlpha = (sabrCall(f, k, t, alpha + h * 1e-2, beta, rho, nu) - sabrCall(f, k, t, alpha - h * 1e-2, beta, rho, nu)) / (2 * h * 1e-2);
        double fdRho = (sabrCall(f, k, t, alpha, beta, rho + h, nu) - sabrCall(f, k, t, alpha, beta, rho - h, nu)) / (2 * h);
        double fdNu = (sabrCall(f, k, t, alpha, beta, rho, nu + h) - sabrCall(f, k, t, alpha, beta, rho, nu - h)) / (2 * h);

        assertEquals(pv0, num(single, 0, 8), 1e-12);
        assertEquals(fdF, num(single, 0, 9), 1e-6);
        assertEquals(fdAlpha, num(single, 0, 10), 1e-5);
        assertEquals(fdRho, num(single, 0, 11), 1e-6);
        assertEquals(fdNu, num(single, 0, 12), 1e-6);

        // Chained 2-stage VJP using cotangent seed (~d_sigma)
        String chainedQ = tds
                + "->extend(~sigma: r | test::sabrNormalVol($r.F, $r.K, $r.T, $r.alpha, $r.beta, $r.rho, $r.nu))"
                + "->vjp(~pv: r | test::bachelierCall($r.F, $r.K, $r.T, $r.sigma), ~[F, sigma])"
                + "->rename(~d_F, ~d_F_direct)"
                + "->vjp(~sigma_chk: r | test::sabrNormalVol($r.F, $r.K, $r.T, $r.alpha, $r.beta, $r.rho, $r.nu), "
                + "~[F, alpha, rho, nu], ~d_sigma)"
                + "->extend(~d_F_total: r | $r.d_F_direct + $r.d_F)"
                + "->select(~[pv, d_F_total, d_alpha, d_rho, d_nu])";
        var chained = Lean.run(model, chainedQ, "test::TestRuntime", connection);

        assertEquals(num(single, 0, 8), num(chained, 0, 0), 1e-12);
        assertEquals(num(single, 0, 9), num(chained, 0, 1), 1e-11);
        assertEquals(num(single, 0, 10), num(chained, 0, 2), 1e-11);
        assertEquals(num(single, 0, 11), num(chained, 0, 3), 1e-11);
        assertEquals(num(single, 0, 12), num(chained, 0, 4), 1e-11);
    }

    @Test
    void testCrossRowRelationalGatherScatterAddCurveLossGradient() throws SQLException {
        // 2 swaps, 4 cashflows mapped to 2 curve knots theta_1=0.03, theta_2=0.04
        // L(theta) = 0.5 * sum_swap (sum_cf(cf * exp(-theta * t)) - quote)^2
        String knots = "#TDS\nknot_id, theta\n1, 0.03\n2, 0.04\n#";
        String cfs = "#TDS\ncf_id, swap_id, knot_id, cf, t\n"
                + "1, 10, 1, 25.0, 1.0\n"
                + "2, 10, 2, 1025.0, 2.0\n"
                + "3, 20, 1, -15.0, 0.5\n"
                + "4, 20, 2, 500.0, 3.0\n#";
        String quotes = "#TDS\nswap_id, q\n10, 970.0\n20, 425.0\n#";

        String q = "|let ks = " + knots + "; "
                + "let fs = " + cfs + "->joinWithPrefix($ks, meta::pure::functions::relation::JoinKind.INNER, {c, k | $c.knot_id == $k.knot_id}, 'k_')"
                + "->select(~[cf_id, swap_id, knot_id, cf, t, k_theta])->rename(~k_theta, ~theta); "
                + "let swapVals = $fs->extend(~cf_pv: r | $r.cf * exp(-$r.theta * $r.t))"
                + "->groupBy(~swap_id, ~V: r | $r.cf_pv : x | $x->plus())"
                + "->joinWithPrefix(" + quotes + ", meta::pure::functions::relation::JoinKind.INNER, {s, q | $s.swap_id == $q.swap_id}, 'q_')"
                + "->extend(~bar_V: r | $r.V->toOne() - $r.q_q->toOne())"
                + "->select(~[swap_id, bar_V]); "
                + "$fs->joinWithPrefix($swapVals, meta::pure::functions::relation::JoinKind.INNER, {f, b | $f.swap_id == $b.swap_id}, 'b_')"
                + "->vjp(~cf_pv: r | $r.cf * exp(-$r.theta * $r.t), ~theta, ~b_bar_V)"
                + "->groupBy(~knot_id, ~grad_theta: r | $r.d_theta : x | $x->plus())"
                + "->sort(ascending(~knot_id));";
        var res = Lean.run(baseModelWithQuantFns(), q, "test::TestRuntime", connection);
        assertEquals(2, res.rowCount());

        double r10 = 25.0 * Math.exp(-0.03 * 1.0) + 1025.0 * Math.exp(-0.04 * 2.0) - 970.0;
        double r20 = -15.0 * Math.exp(-0.03 * 0.5) + 500.0 * Math.exp(-0.04 * 3.0) - 425.0;
        double exact1 = r10 * (-25.0 * 1.0 * Math.exp(-0.03 * 1.0)) + r20 * (15.0 * 0.5 * Math.exp(-0.03 * 0.5));
        double exact2 = r10 * (-1025.0 * 2.0 * Math.exp(-0.04 * 2.0)) + r20 * (-500.0 * 3.0 * Math.exp(-0.04 * 3.0));
        double g1 = ((Number) res.rows().get(0).get(1)).doubleValue();
        double g2 = ((Number) res.rows().get(1).get(1)).doubleValue();
        assertEquals(exact1, g1, 1e-12);
        assertEquals(exact2, g2, 1e-12);

        double h = 1e-6;
        double fd1 = (curveLoss(0.03 + h, 0.04) - curveLoss(0.03 - h, 0.04)) / (2 * h);
        double fd2 = (curveLoss(0.03, 0.04 + h) - curveLoss(0.03, 0.04 - h)) / (2 * h);
        assertEquals(fd1, g1, Math.max(1e-6, Math.abs(g1) * 1e-7));
        assertEquals(fd2, g2, Math.max(1e-6, Math.abs(g2) * 1e-7));
    }

    @Test
    void testDiamondDagExecutionMatchesFiniteDifferences() throws SQLException {
        // a 3-deep diamond graph on every lane: deeper, one lane's planner expands every derived table
        int depth = 3;
        String expr = "$r.x";
        for (int i = 0; i < depth; i++) {
            expr = "test::step(" + expr + ")";
        }
        String q = "#TDS\nx\n0.25\n#->vjp(~y: r | " + expr + ", ~x)";
        var res = Lean.run(baseModelWithQuantFns(), q, "test::TestRuntime", connection);
        double x = 0.25;
        double h = 1e-6;
        double y0 = stepN(x, depth);
        double dy = (stepN(x + h, depth) - stepN(x - h, depth)) / (2 * h);
        assertEquals(y0, num(res, 0, 1), Math.abs(y0) * 1e-12);
        assertEquals(dy, num(res, 0, 2), Math.abs(dy) * 1e-6);
    }

    private static double num(Lean.Result r, int row, int col) {
        return ((Number) r.rows().get(row).get(col)).doubleValue();
    }

    private static double sabrCall(double f, double k, double t, double alpha, double beta, double rho, double nu) {
        double fMid = 0.5 * (f + k);
        double fkBeta = Math.pow(fMid, beta);
        double z = (nu / alpha) * (f - k) / fkBeta;
        double x = Math.log((Math.sqrt(1.0 - 2.0 * rho * z + z * z) + z - rho) / (1.0 - rho));
        double factor = 1.0 + (((2.0 - 3.0 * rho * rho) / 24.0) * nu * nu
                + (rho * beta * nu * alpha) / (4.0 * fkBeta)
                + (beta * (beta - 1.0) * alpha * alpha) / (24.0 * fkBeta * fkBeta)) * t;
        double sigma = alpha * fkBeta * (z / x) * factor;
        double s = sigma * Math.sqrt(t);
        double d = (f - k) / s;
        return (f - k) * 0.5 * (1.0 + erfApprox(d / Math.sqrt(2.0))) + s * Math.exp(-0.5 * d * d) / Math.sqrt(2.0 * Math.PI);
    }

    private static double curveLoss(double th1, double th2) {
        double v10 = 25.0 * Math.exp(-th1 * 1.0) + 1025.0 * Math.exp(-th2 * 2.0);
        double v20 = -15.0 * Math.exp(-th1 * 0.5) + 500.0 * Math.exp(-th2 * 3.0);
        double r10 = v10 - 970.0;
        double r20 = v20 - 425.0;
        return 0.5 * (r10 * r10 + r20 * r20);
    }

    private static double stepN(double u, int n) {
        for (int i = 0; i < n; i++) {
            double t = 0.4 * u + 0.3 * Math.sin(u) + 0.5;
            u = t * t + Math.exp(0.2 * t) - 0.1 * Math.log(1.0 + t * t);
        }
        return u;
    }

    private static double erfApprox(double x) {
        // High-precision Simpson quadrature (~1e-15) matching ErfIntegrationTest reference
        int n = 4000;
        double h = x / n;
        double sum = 1.0 + Math.exp(-x * x);
        double comp = 0.0;
        for (int i = 1; i < n; i++) {
            double t = i * h;
            double term = (i % 2 == 0 ? 2.0 : 4.0) * Math.exp(-t * t) - comp;
            double next = sum + term;
            comp = (next - sum) - term;
            sum = next;
        }
        return (2.0 / Math.sqrt(Math.PI)) * (h / 3.0) * sum;
    }
}
