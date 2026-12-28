// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.edition.Edition;
import com.legend.model.MappingExpansion;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A MODEL JOIN'S CONDITION IS TYPED ONCE, over the two ends' rows, by the function its association is written as: the
 * compile check takes that typing where the rows give what the ends' classes declare. Where they give anything else it
 * types the condition over the classes, and refuses what is wrong of them alone ({@link ModelJoinChecks}).
 */
class ModelJoinChecksTest {

    private static final String CONDITION = "$staff.firmId == $firm.id";

    /** {@code key} is the mapping's own, declared one over a column that may hold none; {@code code} and {@code sure}
     *  are declared otherwise than their columns. */
    private static final String MODEL = """
            Class m::Firm { id: Integer[1]; region: String[0..1]; rate: Decimal[0..1]; }
            Class m::Person { name: String[0..1]; firmId: Integer[0..1]; code: String[1]; sure: Boolean[0..1]; maybe: Boolean[0..1]; }
            Association m::PF { firm: m::Firm[0..1]; staff: m::Person[*]; }
            function m::same(a: Integer[1], b: Integer[1]): Boolean[1] { $a == $b }
            function m::people(): meta::pure::metamodel::relation::Relation<Any>[1] { #>{m::DB.PERSON}# }
            ###Relational
            Database m::DB
            (
              Table FIRM (ID INTEGER PRIMARY KEY, REGION VARCHAR(10), RATE DECIMAL(10, 2))
              Table PERSON (ID INTEGER PRIMARY KEY, NAME VARCHAR(10), FIRM_ID INTEGER, CODE INTEGER NOT NULL, SURE BIT NOT NULL, MAYBE BIT)
            )
            ###Mapping
            Mapping m::M
            (
              *m::Firm[f]: Relational
              {
                ~mainTable [m::DB] FIRM
                id: [m::DB] FIRM.ID,
                region: [m::DB] FIRM.REGION,
                rate: [m::DB] FIRM.RATE
              }
              *m::Person[p]: Relation
              {
                ~func m::people():Relation<Any>[1]
                name: NAME,
                firmId: FIRM_ID,
                code: CODE,
                sure: SURE,
                maybe: MAYBE,
                +key: Integer[1]: FIRM_ID
              }
              m::PF: ModelJoin
              {
                {firm: m::Firm[1], staff: m::Person[1] | $staff.firmId == $firm.id}
              }
            )
            """;

    @Test
    void theRowsAnswerWhereTheyGiveWhatTheClassesDeclare() {
        for (String condition : List.of(CONDITION,
                "$staff.key == $firm.id",
                "$staff.code == $firm.region && $firm.rate == $firm.rate",
                "$staff.firmId == $firm.id && $staff.name == $firm.region",
                "$staff.firmId > $firm.id",
                "$staff.firmId->in([1, 2]) || $staff.name == 'x'",
                "m::same($firm.id, $firm.id)")) {
            assertTrue(typedOnce(condition), condition);
            assertFalse(refused(condition), condition);
        }
    }

    @Test
    void theClassesAreAskedWhereTheRowsGiveAnythingElse() {
        // of what is no equality: a column that may hold none, and one with a precision; and a name bound inside
        for (String condition : List.of("$staff.key > $firm.id", "$firm.rate > 1", "[1, 2]->exists(x|$x == $firm.id)")) {
            assertFalse(typedOnce(condition), condition);
            assertFalse(refused(condition), condition);
        }
        // what the rows allow and the classes do not
        for (Map.Entry<String, String> refusal : Map.of(
                "m::same($staff.code, $firm.id)", "in call to 'm::same', argument 1: expected Integer, got String",
                "$staff.sure", "ModelJoin property mapping function should return 'Boolean[1]'",
                "$staff.maybe", "ModelJoin property mapping function should return 'Boolean[1]'",
                // the function of the association names its own parameters a and b
                "$a.id == $firm.id", "unbound variable '$a'").entrySet()) {
            assertFalse(typedOnce(refusal.getKey()), refusal.getKey());
            assertEquals(refusal.getValue(), failures(refusal.getKey()).get(0), refusal.getKey());
        }
    }

    @Test
    void theSetsAConditionReadsAlikeAreAskedOnce() {
        assertEquals(1, join(Compiler.compileModel(MODEL)).programs().size());
        assertEquals(1, join(Compiler.compileModel(withAnotherSet("+key: Integer[1]: FIRM_ID"))).programs().size());
        assertEquals(2, join(Compiler.compileModel(withAnotherSet("+key: Integer[0..1]: FIRM_ID"))).programs().size());
    }

    /** The model with a second set of {@code m::Person}, of the one line {@code line}. */
    private static String withAnotherSet(String line) {
        String set = "*m::Person[p]: Relation\n";
        assertTrue(MODEL.contains(set));
        return MODEL.replace(set, "m::Person[q]: Relation { ~func m::people():Relation<Any>[1] " + line + " }\n  " + set);
    }

    private static boolean typedOnce(String condition) {
        ModelContext ctx = Compiler.compileModel(MODEL.replace(CONDITION, condition));
        SpecCompiler specs = new SpecCompiler(ctx);
        MappingExpansion.ModelJoinTyping join = join(ctx);
        ConditionReads rows = specs.conditionOf(join.function(), Map.of(), new HashMap<>());
        assertFalse(join.programs().isEmpty());
        return rows != null && join.programs().stream()
                .allMatch(program -> ModelJoinChecks.typedAs(rows, program, specs));
    }

    private static MappingExpansion.ModelJoinTyping join(ModelContext ctx) {
        return ctx.index().orElseThrow().records().stream().filter(record -> record.mappingFqn().equals("m::M"))
                .findFirst().orElseThrow().modelJoins().get(0);
    }

    /** Whether the compile check refuses more than the line of {@code code}, which its column does not fit. */
    private static boolean refused(String condition) {
        return failures(condition).stream().anyMatch(message -> !message.contains("'code'"));
    }

    private static List<String> failures(String condition) {
        return Compiler.compileFailures(MODEL.replace(CONDITION, condition), Edition.LITE).stream()
                .map(RuntimeException::getMessage).toList();
    }
}
