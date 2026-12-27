// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.Compiler;
import com.legend.database.Databases;
import com.legend.sql.DialectCapability;
import com.legend.sql.OutputCol;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.SqlUnion;
import com.legend.sql.SqlWith;
import com.legend.testbackend.StorelessRuntime;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** {@link NamesApart}: the statements of queries that hold two columns whose names differ only in case. What such queries answer
 *  on each database, {@code integration.NamesThatDifferInCaseTest} holds. */
class NamesApartTest {

    private static final String ROWS = "#TDS\n qty:Integer, QTY:Integer\n 5, 7\n 0, 9\n#";

    private static String statement(String query) {
        return Compiler.query(Compiler.compileModel(StorelessRuntime.with("", Databases.PLATFORM)), query)
                .executionPlan(StorelessRuntime.RUNTIME).answerSql().statement().replaceAll("\\s+", " ");
    }

    @Test
    void theSecondHasAnotherNameInsideTheStatementAndItsOwnInTheAnswer() {
        assertEquals("SELECT t0.qty AS qty, t0.QTY_2 AS QTY FROM ( SELECT _tds0.qty AS qty, _tds0.QTY_2 AS QTY_2 FROM (VALUES (5, 7),"
                + " (0, 9)) AS _tds0(qty, QTY_2) LIMIT 5 ) AS t0 WHERE t0.QTY_2 > 8", statement("|" + ROWS
                        + "->limit(5)->filter(x|$x.QTY > 8)"));
    }

    @Test
    void onADatabaseThatTellsThemApartTheyKeepTheirNames() {
        OutputCol read = new OutputCol("QTY", SqlType.Scalar.INTEGER, false);
        SqlQuery second = SqlSelect.starOf(new SqlSource.Subselect(columns("qty", "QTY").withLimit(5L), "t0", null)).withProjections(
                List.of(new SqlSelect.Projection(SqlExpr.Column.of("t0", read), "QTY", read)));
        for (SqlDialect one : List.of(new DuckDb(), new SQLite(), new H2(), new MariaDb(), new MySql(), new Trino())) {
            assertTrue(one.render(second).contains("QTY_2"), one.render(second));
        }
        for (SqlDialect two : List.of(new Postgres(), new Snowflake(), new ClickHouse())) {
            assertFalse(two.render(second).contains("QTY_2"), two.render(second));
        }
    }

    @Test
    void namesThatAreApartAreLeftAsTheyAre() {
        SqlQuery q = columns("qty", "other");
        assertSame(q, new NamesApart(NamesApart.ANY_CASE).rewriteRoot(q));
    }

    /** The names of a pivot's answer are the database's to give, and a recursion reads itself: neither is written with other
     *  names, and neither is answered wrong. */
    @Test
    void aPivotAndARecursionAreRefusedByName() {
        assertTrue(assertThrows(DialectCapability.class, () -> statement("|" + ROWS + "->pivot(~qty, ~most: x|$x.QTY : y|$y->sum())"
                + "->cast(@meta::pure::metamodel::relation::Relation<('5__|__most':Integer, '0__|__most':Integer)>)")).getMessage().startsWith("a pivot of columns whose names differ only in case (QTY)"));
        SqlQuery one = columns("qty", "QTY");
        SqlQuery itself = new SqlWith(List.of(new SqlWith.Cte("r", new SqlUnion(List.of(one, SqlSelect.starOf(new SqlSource.Cte("r",
                "r0", one.outputs()))), true, one.outputs()))), SqlSelect.starOf(new SqlSource.Cte("r", "r1", one.outputs())), true);
        assertTrue(assertThrows(DialectCapability.class, () -> new NamesApart(NamesApart.ANY_CASE).rewriteRoot(itself)).getMessage().startsWith(
                "a recursion of columns whose names differ only in case (QTY)"));
    }

    /** {@code SELECT 1 AS a, 1 AS b} */
    private static SqlSelect columns(String... names) {
        return SqlSelect.starOf(new SqlSource.Dual()).withProjections(Stream.of(names).map(n -> new SqlSelect.Projection(
                new SqlExpr.IntLit(1), n, new OutputCol(n, SqlType.Scalar.INTEGER, false))).toList());
    }
}
