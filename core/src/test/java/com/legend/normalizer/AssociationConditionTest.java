// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.Compiler;
import com.legend.compiler.spec.edition.Edition;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * THE CONDITION OF AN ASSOCIATION, written over two instances and read over two rows ({@link RelationReads},
 * {@link XStorePureEnds}): a property is what its set binds it to, never a column that has its name; an instance is
 * its row only where the condition is typed over the instances; and the two lines of a cross-store association state
 * one condition or are refused.
 */
class AssociationConditionTest {

    /** Two sets over tables, where {@code id} of {@code m::F} is bound to {@code OTHER} and the table has an
     *  {@code id} of its own. {@code name}: how {@code m::P}'s name is bound. */
    private static String model(String name, String association) {
        return """
                ###Pure
                Class m::P { name: String[0..1]; fk: Integer[0..1]; }
                Class m::F { legal: String[0..1]; id: Integer[0..1]; }
                Association m::A { firm: m::F[0..1]; staff: m::P[*]; }
                function m::ps(): meta::pure::metamodel::relation::Relation<Any>[1] { #>{m::DB.P}# }
                function m::fs(): meta::pure::metamodel::relation::Relation<Any>[1] { #>{m::DB.F}# }
                ###Relational
                Database m::DB
                (
                  Table P (ID INTEGER PRIMARY KEY, NAME VARCHAR(10), FK INTEGER)
                  Table F (id INTEGER PRIMARY KEY, LEGAL VARCHAR(10), OTHER INTEGER)
                )
                ###Mapping
                Mapping m::M
                (
                  *m::P[p]: Relational { ~mainTable [m::DB] P  name: [m::DB] P.NAME, fk: [m::DB] P.FK }
                  *m::F[f]: Relational { ~mainTable [m::DB] F  legal: [m::DB] F.LEGAL, id: [m::DB] F.OTHER }
                  m::A: XStore { firm[p, f]: $this.fk == $that.id }
                )
                ###Connection
                RelationalDatabaseConnection m::Conn { store: m::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
                ###Runtime
                Runtime m::RT { mappings: [m::M]; connections: [ m::DB: [ c0: m::Conn ] ]; }
                """.replace("[m::DB] P.NAME", name).replace("XStore { firm[p, f]: $this.fk == $that.id }", association);
    }

    private static List<String> refusals(String name, String association) {
        return Compiler.compileFailures(model(name, association), Edition.LITE).stream()
                .map(RuntimeException::getMessage).toList();
    }

    private static final String COLUMN = "[m::DB] P.NAME";

    /** A line that no column view holds: the condition is typed over the instances. */
    private static final String EXPRESSION = "concat([m::DB] P.NAME, 'x')";

    private static final List<String> OVER_AN_INSTANCE = List.of("$this.fk == $that->map(x|$x.id)",
            "$this.fk == $that->toOne().id", "$that->isNotEmpty() && $this.fk == $that.id");

    @Test
    void anInstanceIsNoRowWhereItsConditionReadsColumns() {
        for (String condition : OVER_AN_INSTANCE) {
            List<String> refusals = refusals(COLUMN, "XStore { firm[p, f]: " + condition + " }");
            assertEquals(1, refusals.size(), condition + " -> " + refusals);
            assertTrue(refusals.get(0).contains("unbound variable '$that'"), condition + " -> " + refusals);
        }
        List<String> join = refusals(COLUMN,
                "ModelJoin { {firm: m::F[1], staff: m::P[1] | $staff.fk == $firm->map(x|$x.id)} }");
        assertEquals(1, join.size(), String.valueOf(join));
        assertTrue(join.get(0).contains("unbound variable '$firm'"), String.valueOf(join));
    }

    @Test
    void anInstanceIsItselfWhereItsConditionIsTypedOverInstances() {
        for (String condition : OVER_AN_INSTANCE) {
            assertEquals(List.of(), refusals(EXPRESSION, "XStore { firm[p, f]: " + condition + " }"), condition);
        }
    }

    @Test
    void aNameTheConditionBindsIsNeverOneOfItsRows() {
        for (String own : List.of("srcRow", "tgtRow", "x")) {
            String condition = "$this.name->toOne()->map(" + own + "|$" + own + " == $that.legal)";
            assertEquals(List.of(), refusals(COLUMN, "XStore { firm[p, f]: " + condition + " }"), condition);
            assertEquals(List.of(), refusals(EXPRESSION, "XStore { firm[p, f]: " + condition + " }"), condition);
        }
    }

    @Test
    void aLetOfTheConditionIsItsOwnWhateverItsName() {
        for (String condition : List.of(
                "XStore { firm[p, f]: if($this.fk == 1, |let k = 2; $k == $this.fk && $k == $that.id;, "
                        + "|$this.fk == $that.id) }",
                "ModelJoin { {firm: m::F[1], staff: m::P[1] | if($staff.fk == 1, "
                        + "|let k = 2; $k == $staff.fk && $k == $firm.id;, |$staff.fk == $firm.id)} }")) {
            for (String line : List.of(COLUMN, EXPRESSION)) {
                String plan = plan(line, condition);
                assertTrue(plan.replaceAll("\\s+", " ").contains("CASE WHEN t0.FK = 1 THEN 2 = t0.FK AND 2 = t1.OTHER "
                        + "ELSE t0.FK = t1.OTHER END"), plan);
                for (String own : List.of("srcRow", "tgtRow", "a", "b", "row")) {
                    assertEquals(plan, plan(line, condition.replace("let k", "let " + own).replace("$k", "$" + own)),
                            condition + " " + own);
                }
            }
        }
    }

    @Test
    void twoLinesOfOneConditionAgree() {
        String first = "$this.fk == $that.id && $this.name == $that.legal";
        String alone = plan("XStore { firm[p, f]: " + first + " }");
        for (String second : List.of("$this.id == $that.fk && $this.legal == $that.name",
                "$that.fk == $this.id && $that.name == $this.legal",
                "$this.legal == $that.name && $that.fk == $this.id")) {
            assertEquals(alone, plan("XStore { firm[p, f]: " + first + ", staff[f, p]: " + second + " }"), second);
        }
    }

    @Test
    void twoLinesOfTwoConditionsAreRefused() {
        for (String second : List.of("$this.id < $that.fk", "$this.id == $that.fk + 1",
                "$this.id == $that.fk || $this.legal == $that.name", "$this.legal == $that.name")) {
            String association = "XStore { firm[p, f]: $this.fk == $that.id, staff[f, p]: " + second + " }";
            RuntimeException refused = assertThrows(RuntimeException.class, () -> plan(association), second);
            assertTrue(String.valueOf(refused.getMessage()).contains("has direction-specific conditions"),
                    second + " -> " + refused);
        }
    }

    /** The plan of a query that crosses the association, whose condition reads columns. */
    private static String plan(String association) {
        return plan(COLUMN, association);
    }

    private static String plan(String name, String association) {
        return String.valueOf(Compiler.query(Compiler.compileModel(model(name, association)),
                "|m::P.all()->project(~[l: p|$p.firm.legal])->from(m::M, m::RT)").plan("m::RT").sql());
    }
}
