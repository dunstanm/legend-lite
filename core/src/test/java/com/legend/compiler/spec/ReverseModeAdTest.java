// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.testbackend.TestBackends;
import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compiler &amp; execution tests for Phase G&frac12; {@link ReverseModeAd}
 * ({@code meta::legend::lite::diff} and {@code meta::legend::lite::vjp}).
 */
class ReverseModeAdTest {

    private static final String MODEL = """
            ###Relational
            Database s::DB (
                Table NULLABLE_X (
                    ID VARCHAR(20),
                    X DOUBLE,
                    K INT
                )
            )
            ###Connection
            RelationalDatabaseConnection s::DBDuck { store: s::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime m::RT { mappings: []; connections: [ s::DB: [ c0: s::DBDuck ] ]; }

            ###Pure
            function m::poly(x: Float[1]): Float[1] {
                3.0 * $x * $x * $x - 2.0 * $x * $x + 5.0 * $x - 7.0
            }

            function m::cnd(x: Float[1]): Float[1] {
                0.5 * (1.0 + erf($x / sqrt(2.0)))
            }

            function m::bsCall(s: Float[1], k: Float[1], v: Float[1], r: Float[1], t: Float[1]): Float[1] {
                let volSqrtT = $v * sqrt($t);
                let d1 = (log($s / $k) + ($r + 0.5 * $v * $v) * $t) / $volSqrtT;
                let d2 = $d1 - $volSqrtT;
                $s * m::cnd($d1) - $k * exp(-$r * $t) * m::cnd($d2);
            }
            """;

    private static Connection conn;

    @BeforeAll
    static void setUp() throws SQLException {
        conn = TestBackends.platform().open();
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE NULLABLE_X (ID VARCHAR, X DOUBLE, K INT)");
            st.execute("INSERT INTO NULLABLE_X VALUES ('R1', 2.0, 3), ('R2', 3.5, 4)");
        }
    }

    @AfterAll
    static void tearDown() throws SQLException {
        if (conn != null) {
            conn.close();
        }
    }

    private double evalDouble(String expr) {
        Object v = Lean.run(MODEL, "|" + expr, "m::RT", conn).one();
        return ((Number) v).doubleValue();
    }

    @Test
    void scalarDiffCoversArithmeticTranscendentalsTrigIfLetAndNestedUserFns() {
        // Polynomial: d/dx (3x^3 - 2x^2 + 5x - 7) at x=2 => 36 - 8 + 5 = 33
        assertEquals(33.0, evalDouble("diff({x | m::poly($x)}, 2.0)"), 1e-12);

        // Division, sqrt, cbrt, pow(const), pow(var, var), exp, log, log10, erf
        assertEquals(-0.25, evalDouble("diff({x | 1.0 / $x}, 2.0)"), 1e-12);
        assertEquals(0.25, evalDouble("diff({x | sqrt($x)}, 4.0)"), 1e-12);
        assertEquals(1.0 / 12.0, evalDouble("diff({x | cbrt($x)}, 8.0)"), 1e-12);
        assertEquals(32.0, evalDouble("diff({x | pow($x, 4.0)}, 2.0)"), 1e-12);
        // d/dx x^x at x=2 => 4 * (log(2) + 1)
        assertEquals(4.0 * (Math.log(2.0) + 1.0), evalDouble("diff({x | pow($x, $x)}, 2.0)"), 1e-12);
        assertEquals(Math.exp(1.2), evalDouble("diff({x | exp($x)}, 1.2)"), 1e-12);
        assertEquals(0.4, evalDouble("diff({x | log($x)}, 2.5)"), 1e-12);
        assertEquals(1.0 / (2.5 * Math.log(10.0)), evalDouble("diff({x | log10($x)}, 2.5)"), 1e-12);
        assertEquals(2.0 / Math.sqrt(Math.PI) * Math.exp(-0.25), evalDouble("diff({x | erf($x)}, 0.5)"), 1e-12);

        // Trig + Hyperbolic
        double z = 0.4;
        assertEquals(Math.cos(z), evalDouble("diff({x | sin($x)}, 0.4)"), 1e-12);
        assertEquals(-Math.sin(z), evalDouble("diff({x | cos($x)}, 0.4)"), 1e-12);
        assertEquals(1.0 / (Math.cos(z) * Math.cos(z)), evalDouble("diff({x | tan($x)}, 0.4)"), 1e-12);
        assertEquals(1.0 / Math.sqrt(1.0 - z * z), evalDouble("diff({x | asin($x)}, 0.4)"), 1e-12);
        assertEquals(-1.0 / Math.sqrt(1.0 - z * z), evalDouble("diff({x | acos($x)}, 0.4)"), 1e-12);
        assertEquals(1.0 / (1.0 + z * z), evalDouble("diff({x | atan($x)}, 0.4)"), 1e-12);
        // atan2(x, 2) wrt x => 2 / (4 + x^2)
        assertEquals(2.0 / (4.0 + z * z), evalDouble("diff({x | atan2($x, 2.0)}, 0.4)"), 1e-12);
        assertEquals(Math.cosh(z), evalDouble("diff({x | sinh($x)}, 0.4)"), 1e-12);
        assertEquals(Math.sinh(z), evalDouble("diff({x | cosh($x)}, 0.4)"), 1e-12);
        double th = Math.tanh(z);
        assertEquals(1.0 - th * th, evalDouble("diff({x | tanh($x)}, 0.4)"), 1e-12);

        // Non-smooth / piecewise / zero-deriv
        assertEquals(-1.0, evalDouble("diff({x | abs($x)}, -3.0)"), 1e-12);
        assertEquals(1.0, evalDouble("diff({x | abs($x)}, 3.0)"), 1e-12);
        assertEquals(2.0, evalDouble("diff({x | max($x * 2.0, 3.0)}, 2.0)"), 1e-12);
        assertEquals(0.0, evalDouble("diff({x | min($x * 2.0, 3.0)}, 2.0)"), 1e-12);
        assertEquals(0.0, evalDouble("diff({x | floor($x) + ceiling($x) + round($x) + sign($x)}, 1.7)"), 1e-12);
        assertEquals(0.5, evalDouble("diff({x | if($x > 0.0, |log($x), |0.0)}, 2.0)"), 1e-12);
        assertEquals(0.0, evalDouble("diff({x | if($x > 0.0, |log($x), |0.0)}, -1.0)"), 1e-12);
        assertEquals(6.0, evalDouble("let f = {x: Float[1] | $x * $x}; diff($f, 3.0);"), 1e-12);

        // Nested higher-order Black-Scholes Gamma via diff-of-diff
        double d1 = (Math.log(100.0 / 100.0) + (0.05 + 0.5 * 0.04) * 1.0) / 0.2;
        double expectedGamma = (Math.exp(-0.5 * d1 * d1) / Math.sqrt(2.0 * Math.PI)) / (100.0 * 0.2 * 1.0);
        double actualGamma = evalDouble(
                "diff({s | diff({s2 | m::bsCall($s2, 100.0, 0.20, 0.05, 1.0)}, $s)}, 100.0)");
        assertEquals(expectedGamma, actualGamma, 1e-12);
    }

    @Test
    void relationalVjp3ArgAnd4ArgMatchCentralFiniteDifferencesWithoutScratchColumnLeaks() {
        String q = "#TDS\nid, x, y, z, w\n1, 1.4, -0.7, 2.5, 3.0\n2, -0.5, 1.8, 0.9, -1.5\n#"
                + "->vjp(~val: r | ($r.x * $r.x + sin($r.y)) * exp(0.2 * $r.z) - $r.z / (1.0 + $r.x * $r.x), ~[x, y, z], ~w)"
                + "->sort(ascending(~id))";
        var res = Lean.run(MODEL, q, "m::RT", conn);
        for (Lean.Column col : res.columns()) {
            assertFalse(col.name().startsWith("__ad"), "Scratch AD column leaked into schema: " + col.name());
        }
        assertEquals(List.of("id", "x", "y", "z", "w", "val", "d_x", "d_y", "d_z"),
                res.columns().stream().map(Lean.Column::name).toList());

        double h = 1e-6;
        double[][] pts = {{1.4, -0.7, 2.5, 3.0}, {-0.5, 1.8, 0.9, -1.5}};
        for (int i = 0; i < pts.length; i++) {
            double x = pts[i][0];
            double y = pts[i][1];
            double z = pts[i][2];
            double w = pts[i][3];
            double f0 = evalFn(x, y, z);
            double dx = w * (evalFn(x + h, y, z) - evalFn(x - h, y, z)) / (2.0 * h);
            double dy = w * (evalFn(x, y + h, z) - evalFn(x, y - h, z)) / (2.0 * h);
            double dz = w * (evalFn(x, y, z + h) - evalFn(x, y, z - h)) / (2.0 * h);

            List<Object> row = res.rows().get(i);
            assertEquals(f0, ((Number) row.get(5)).doubleValue(), 1e-10);
            assertEquals(dx, ((Number) row.get(6)).doubleValue(), 1e-7);
            assertEquals(dy, ((Number) row.get(7)).doubleValue(), 1e-7);
            assertEquals(dz, ((Number) row.get(8)).doubleValue(), 1e-7);
        }

        // Single-column 3-arg vjp + constant expression -> 0.0 derivative
        var single = Lean.run(MODEL, "#TDS\nx\n2.5\n#->vjp(~v: r | $r.x * $r.x * $r.x, ~x)", "m::RT", conn);
        assertEquals(15.625, ((Number) single.rows().get(0).get(1)).doubleValue(), 1e-12);
        assertEquals(18.75, ((Number) single.rows().get(0).get(2)).doubleValue(), 1e-12);

        var constGrad = Lean.run(MODEL, "#TDS\nx\n2.5\n#->vjp(~v: r | 42.0, ~x)", "m::RT", conn);
        assertEquals(42.0, ((Number) constGrad.rows().get(0).get(1)).doubleValue(), 1e-12);
        assertEquals(0.0, ((Number) constGrad.rows().get(0).get(2)).doubleValue(), 1e-12);
    }

    @Test
    void relationalVjpOverNullableTableColumnsWithToOne() {
        String q = "#>{s::DB.NULLABLE_X}#->vjp(~y: r | $r.K->toOne() * $r.X->toOne() * $r.X->toOne(), ~X)->sort(ascending(~ID))";
        var res = Lean.run(MODEL, q, "m::RT", conn);
        assertEquals(12.0, ((Number) res.rows().get(0).get(3)).doubleValue(), 1e-12);
        assertEquals(12.0, ((Number) res.rows().get(0).get(4)).doubleValue(), 1e-12);
        assertEquals(49.0, ((Number) res.rows().get(1).get(3)).doubleValue(), 1e-12);
        assertEquals(28.0, ((Number) res.rows().get(1).get(4)).doubleValue(), 1e-12);
    }

    @Test
    void vjpCheckerRefusesInvalidShapesAndCollisionsWithClearDiagnostics() {
        var nonRel = assertThrows(Exception.class,
                () -> Lean.run(MODEL, "|1->vjp(~v: x | $x, ~x)", "m::RT", conn));
        assertTrue(nonRel.getMessage().contains("Relation"), nonRel.getMessage());

        var dupWrt = assertThrows(Exception.class,
                () -> Lean.run(MODEL, "|#TDS\nx\n1.0\n#->vjp(~v: r | $r.x, ~[x, x])", "m::RT", conn));
        assertTrue(dupWrt.getMessage().contains("duplicate"), dupWrt.getMessage());

        var missingWrt = assertThrows(Exception.class,
                () -> Lean.run(MODEL, "|#TDS\nx\n1.0\n#->vjp(~v: r | $r.x, ~y)", "m::RT", conn));
        assertTrue(missingWrt.getMessage().contains("not found"), missingWrt.getMessage());

        var strWrt = assertThrows(Exception.class,
                () -> Lean.run(MODEL, "|#TDS\ns\n'a'\n#->vjp(~v: r | 1.0, ~s)", "m::RT", conn));
        assertTrue(strWrt.getMessage().contains("numeric"), strWrt.getMessage());

        var collision = assertThrows(Exception.class,
                () -> Lean.run(MODEL, "|#TDS\nx, d_x\n1.0, 2.0\n#->vjp(~v: r | $r.x, ~x)", "m::RT", conn));
        assertTrue(collision.getMessage().contains("collides"), collision.getMessage());

        var badSeed = assertThrows(Exception.class,
                () -> Lean.run(MODEL, "|#TDS\nx, s\n1.0, 'a'\n#->vjp(~v: r | $r.x, ~x, ~s)", "m::RT", conn));
        assertTrue(badSeed.getMessage().contains("numeric"), badSeed.getMessage());
    }

    private static double evalFn(double x, double y, double z) {
        return (x * x + Math.sin(y)) * Math.exp(0.2 * z) - z / (1.0 + x * x);
    }
}
