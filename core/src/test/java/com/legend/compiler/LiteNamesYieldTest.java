// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler;

import com.legend.exec.Sessions;
import com.legend.testbackend.TestBackends;
import com.legend.testing.Lean;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A name lite invented yields to a function the caller's scope already sees
 * (docs/designs/2026-12-18-lite-names-yield.md; the user, 2026-12-18: "6 - fix"). Upstream has no
 * {@code hasSameElements}, so there a bare call is the user's own function, always; each case here is one where lite's
 * native took the call before (the review of PR #337). The user's function answers {@code false} for two lists lite's
 * answers {@code true} for, so the answer says which function ran.
 */
class LiteNamesYieldTest {

    private static final String MODEL = """
            ###Relational
            Database local::DB ( Table t ( id INTEGER PRIMARY KEY ) )
            ###Connection
            RelationalDatabaseConnection local::Conn
            { type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime local::RT
            { mappings: []; connections: [ local::DB: [ c1: local::Conn ] ]; }
            """;

    private static List<List<Object>> run(String pure, String query) throws Exception {
        try (Sessions.Session c = TestBackends.platform().openSession()) {
            return Lean.run(pure + MODEL, query, "local::RT", c).rows();
        }
    }

    private static final List<List<Object>> THE_USERS = List.of(List.of(false));
    private static final List<List<Object>> LITES = List.of(List.of(true));

    @Test
    void aBareCallIsLitesWhereTheScopeHoldsNoFunctionOfTheName() throws Exception {
        String pure = """
                ###Pure
                function app::caller():Boolean[1] { hasSameElements([1, 2], [2, 1]) }
                """;
        assertEquals(LITES, run(pure, "|app::caller()"));
    }

    @Test
    void aBareCallIsTheUsersFunctionOfItsOwnPackageWhateverItsSignature() throws Exception {
        for (String signature : List.of(
                // wider than the call, as lite's own is
                "a:Any[*], b:Any[*]",
                // the call's own types
                "a:Integer[*], b:Integer[*]",
                // another multiplicity
                "a:Number[1..*], b:Number[1..*]")) {
            String pure = "###Pure\nfunction app::hasSameElements(" + signature + "):Boolean[1] { false }\n"
                    + "function app::caller():Boolean[1] { hasSameElements([1, 2], [2, 1]) }\n";
            assertEquals(THE_USERS, run(pure, "|app::caller()"), signature);
        }
    }

    @Test
    void aBareCallIsTheUsersFunctionThroughAnImport() throws Exception {
        String pure = """
                ###Pure
                import app::*;
                function app::hasSameElements(a:Any[*], b:Any[*]):Boolean[1] { false }
                function other::caller():Boolean[1] { hasSameElements([1, 2], [2, 1]) }
                """;
        assertEquals(THE_USERS, run(pure, "|other::caller()"));
    }

    @Test
    void aUsersFunctionThatDoesNotFitTheCallIsATypeErrorNeverLites() {
        String pure = """
                ###Pure
                function app::hasSameElements(a:String[1]):Boolean[1] { false }
                function app::caller():Boolean[1] { hasSameElements([1, 2], [2, 1]) }
                """;
        assertThrows(com.legend.error.LegendCompileException.class, () -> run(pure, "|app::caller()"));
    }

    @Test
    void litesFunctionIsCalledByItsFullNameFromSuchAScope() throws Exception {
        String pure = """
                ###Pure
                function app::hasSameElements(a:Any[*], b:Any[*]):Boolean[1] { false }
                function app::caller():Boolean[1] { meta::legend::lite::hasSameElements([1, 2], [2, 1]) }
                """;
        assertEquals(LITES, run(pure, "|app::caller()"));
    }
}
