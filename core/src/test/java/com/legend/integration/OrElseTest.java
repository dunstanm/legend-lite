// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.Compiler;
import com.legend.compiler.spec.edition.Edition;
import com.legend.testbackend.Fixture;
import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code orElse(maybe, dflt)}: legend-engine's
 * {@code meta::pure::functions::lang::orElse<T>(maybe:T[0..1], dflt:T[1]):T[1]}
 * ({@code core/pure/corefunctions/langExtension.pure:25}, whose body is {@code coalesce($maybe, $dflt)}), on the
 * engine's registry by bare name. It is how a model discharges an optional value before arithmetic, so a model's
 * derived properties call it; until 2026-12-19 lite declared no such function and a model that used it anywhere did
 * not compile ({@code docs/UPSTREAM_FINDINGS.md}, F7).
 */
class OrElseTest extends AbstractDatabaseTest {

    /** F7's model: a derived property over two optional values, each discharged by {@code orElse}. Its runtime binds
     *  the lane's connection ({@link #getConnectionDefinition()}). */
    private static final String TRADE_MODEL = """
            Class demo::Trade
            {
              id: Integer[1];
              commission: Float[0..1];
              fees: Float[0..1];
              netCost() { $this.commission->orElse(0.0) + $this.fees->orElse(0.0) } : Float[1];
            }
            ###Relational
            Database demo::DB ( Table T_TRADE (ID INTEGER PRIMARY KEY, COMMISSION FLOAT, FEES FLOAT) )
            ###Mapping
            Mapping demo::M
            (
              *demo::Trade: Relational
              {
                ~mainTable [demo::DB] T_TRADE
                id: [demo::DB] T_TRADE.ID,
                commission: [demo::DB] T_TRADE.COMMISSION,
                fees: [demo::DB] T_TRADE.FEES
              }
            )
            ###Runtime
            Runtime demo::RT { mappings: [demo::M]; connections: [ demo::DB: [ c0: store::TestConnection ] ]; }
            """;

    private String tradeModel() {
        return TRADE_MODEL + getConnectionDefinition();
    }

    @BeforeEach
    void setUp() {
        connection = backend().openSession();
        try (var stmt = Fixture.on(connection)) {
            for (String sql : backend().sessionSetUp()) {
                stmt.execute(sql);
            }
        }
        setupDatabase();
    }

    @AfterEach
    void tearDown() {
        if (connection != null) {
            connection.close();
        }
    }

    // upstream's own test, core/pure/corefunctions/tests/langExtension.pure:16-21, one assert a test

    @Test
    @DisplayName("['A']->orElse('B') is 'A'")
    void aValueIsItself() {
        var result = Lean.run(getCompletePureModelWithRuntime(), "|['A']->orElse('B')", "test::TestRuntime",
                connection);
        assertEquals("A", result.rows().get(0).get(0).toString());
    }

    @Test
    @DisplayName("[]->cast(@String)->orElse('B') is 'B'")
    void anEmptyStringIsTheDefault() {
        var result = Lean.run(getCompletePureModelWithRuntime(), "|[]->cast(@String)->orElse('B')",
                "test::TestRuntime", connection);
        assertEquals("B", result.rows().get(0).get(0).toString());
    }

    @Test
    @DisplayName("[]->cast(@Integer)->orElse(1) is 1")
    void anEmptyIntegerIsTheDefault() {
        var result = Lean.run(getCompletePureModelWithRuntime(), "|[]->cast(@Integer)->orElse(1)",
                "test::TestRuntime", connection);
        assertEquals(1L, ((Number) result.rows().get(0).get(0)).longValue());
    }

    @Test
    @DisplayName("a model whose derived property calls orElse compiles: the check of every body finds no failure")
    void aDerivedPropertyThatCallsItCompiles() {
        assertEquals(List.of(), Compiler.compileFailures(tradeModel(), Edition.LITE).stream()
                .map(RuntimeException::getMessage).toList());
    }

    @Test
    @DisplayName("a derived property over nullable columns: each empty value reads as its default, row by row")
    void aDerivedPropertyReadsEachEmptyValueAsItsDefault() {
        try (Fixture st = Fixture.on(connection)) {
            st.execute("CREATE TABLE T_TRADE (ID INTEGER PRIMARY KEY, COMMISSION DOUBLE, FEES DOUBLE)");
            st.execute("INSERT INTO T_TRADE VALUES (1, 1.5, 0.25), (2, NULL, 0.5), (3, NULL, NULL)");
        }
        var result = Lean.run(tradeModel(),
                "|demo::Trade.all()->project(~[id: t|$t.id, net: t|$t.netCost()])->sort(~id->ascending())",
                "demo::RT", connection);
        assertEquals(List.of("1|1.75", "2|0.5", "3|0.0"), result.rows().stream()
                .map(row -> ((Number) row.get(0)).longValue() + "|" + ((Number) row.get(1)).doubleValue()).toList());
    }
}
