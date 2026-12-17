// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.element;

import com.legend.Compiler;
import com.legend.error.ModelException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A join names one table or two, as legend-engine checks it when it compiles a database
 * (HelperRelationalBuilder.processDatabaseJoinSecondPass, 4.145.0), whether a mapping uses the join or not: none is
 * refused, more than two is refused, and one only as a directed self join written with {@code {target}} (the audit of
 * PR #323, M1, 2026-12-17; the user: "that is a user error so should be compile error"). A mapping's expansion, which
 * runs when a query first needs the mapping, then never meets one.
 */
class JoinShapeTest {

    private static String database(String join) {
        return """
                ###Relational
                Database w::DB (
                  Table PERSON (ID INTEGER PRIMARY KEY, MGR_ID INTEGER, FIRM_ID INTEGER)
                  Table FIRM (ID INTEGER PRIMARY KEY, CITY_ID INTEGER)
                  Table CITY (ID INTEGER PRIMARY KEY)
                  %s
                )
                """.formatted(join);
    }

    private static String refusal(String join) {
        ModelException e = assertThrows(ModelException.class, () -> Compiler.compileModel(database(join)), join);
        assertEquals("w::DB", e.element());
        return e.getMessage();
    }

    @Test
    @DisplayName("a self join with no {target}, used by no mapping, is refused in legend-engine's words")
    void anUndirectedSelfJoin() {
        assertTrue(refusal("Join PersonMgr(PERSON.MGR_ID = PERSON.ID)").contains(
                "The system can only find one table in the join. Please use the '{target}' notation in order to"
                        + " define a directed self join."));
    }

    @Test
    @DisplayName("a join of three tables is refused")
    void aJoinOfThreeTables() {
        assertTrue(refusal("Join Three(PERSON.FIRM_ID = FIRM.ID and FIRM.CITY_ID = CITY.ID)").contains(
                "A join can only contain 2 tables."));
    }

    @Test
    @DisplayName("a directed self join, and a join of two tables, compile")
    void theJoinsThatCompile() {
        assertDoesNotThrow(() -> Compiler.compileModel(database("Join PersonMgr(PERSON.MGR_ID = {target}.ID)")));
        assertDoesNotThrow(() -> Compiler.compileModel(database("Join PersonFirm(PERSON.FIRM_ID = FIRM.ID)")));
    }
}
