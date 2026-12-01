// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.Compiler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Multi-dialect compilation &amp; SQL-linearity checks for {@code meta::legend::lite::vjp}.
 */
class VjpSqlTest {

    private static final List<String> DIALECTS = List.of(
            "DuckDB", "Postgres", "H2", "SQLite", "Trino", "ClickHouse", "Snowflake", "Databricks", "BigQuery");

    private static final String MODEL = buildModel();

    private static String buildModel() {
        StringBuilder sb = new StringBuilder();
        sb.append("###Relational\nDatabase s::DB ( Table T ( ID INT PRIMARY KEY ) )\n");
        sb.append("###Connection\n");
        for (String d : DIALECTS) {
            sb.append("RelationalDatabaseConnection s::C_").append(d)
                    .append(" { store: s::DB; type: ").append(d)
                    .append("; specification: DuckDB { }; auth: Test; }\n");
        }
        sb.append("###Runtime\n");
        for (String d : DIALECTS) {
            sb.append("Runtime m::RT_").append(d)
                    .append(" { mappings: []; connections: [ s::DB: [ c0: s::C_").append(d).append(" ] ]; }\n");
        }
        sb.append("""
                ###Pure
                function m::cnd(x: Float[1]): Float[1] {
                    0.5 * (1.0 + erf($x / sqrt(2.0)))
                }

                function m::npdf(x: Float[1]): Float[1] {
                    exp(-0.5 * $x * $x) / sqrt(2.0 * pi())
                }

                function m::bachelierCall(F: Float[1], K: Float[1], T: Float[1], sigma: Float[1]): Float[1] {
                    let s = $sigma * sqrt($T);
                    let d = ($F - $K) / $s;
                    ($F - $K) * m::cnd($d) + $s * m::npdf($d);
                }

                function m::sabrNormalVol(F: Float[1], K: Float[1], T: Float[1], alpha: Float[1], beta: Float[1], rho: Float[1], nu: Float[1]): Float[1] {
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

                function m::step(u: Float[1]): Float[1] {
                    let t = $u * $u + 1.0;
                    $t * $t + exp($t);
                }
                """);
        return sb.toString();
    }

    @Test
    void sabrPlusBachelierVjpCompilesCleanlyAcrossAllNineDialects() {
        var ctx = Compiler.compileModel(MODEL);
        String query = "#TDS\nF, K, T, alpha, beta, rho, nu\n0.03, 0.035, 2.0, 0.008, 0.5, -0.2, 0.45\n#"
                + "->vjp(~pv: r | m::bachelierCall($r.F, $r.K, $r.T, "
                + "m::sabrNormalVol($r.F, $r.K, $r.T, $r.alpha, $r.beta, $r.rho, $r.nu)), "
                + "~[F, alpha, rho, nu])";
        var tq = Compiler.query(ctx, query);
        for (String d : DIALECTS) {
            String sql = tq.plan("m::RT_" + d).sql();
            assertTrue(sql.toUpperCase(Locale.ROOT).contains("SELECT"), "Expected SELECT on " + d);
            assertTrue(sql.length() < 45_000,
                    "Expected compact SABR+Bachelier VJP SQL on " + d + " (< 45 KB), got " + sql.length());
        }
    }

    @Test
    void diamondDagSixDeepRemainsStrictlyLinearInSqlSize() {
        var ctx = Compiler.compileModel(MODEL);
        // Naive AST tree of 6 nested step()s has O(3^6) = 729 copies; staged tape keeps SQL compact.
        String query = "#TDS\nx\n0.25\n#"
                + "->vjp(~y: r | m::step(m::step(m::step(m::step(m::step(m::step($r.x)))))), ~x)";
        var tq = Compiler.query(ctx, query);
        for (String d : List.of("DuckDB", "Postgres", "H2", "SQLite")) {
            String sql = tq.plan("m::RT_" + d).sql();
            assertTrue(sql.length() < 15_000,
                    "Expected O(|G|) linear diamond DAG SQL on " + d + " (< 15 KB), got " + sql.length() + ":\n" + sql);
        }
    }
}
