// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.model.ParsedModel;
import com.legend.protocol.PureComposer;
import com.legend.testing.ResolvedAgain;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WHAT A MAPPING'S EXPANSION WRITES IS BORN RESOLVED, site by site: a function its relational text names takes the
 * names its section gives it, a platform function the platform's, a type its full name; and the resolver, run again,
 * changes none of it ({@link ResolvedAgain}).
 */
class WrittenNamesTest {

    private static final String STORE = """
            ###Relational
            Database m::DB ( Table T (ID INT PRIMARY KEY, N INT, AMOUNT DECIMAL(18, 4), PAYLOAD JSON) )
            """;

    /** The one statement of {@code function} as Pure text, with the resolver's second run proven to change nothing. */
    private static String written(String model, String function) {
        ParsedModel parsed = com.legend.testing.Own.model(model);
        ModelContext ctx = Compiler.buildModel(parsed);
        ResolvedAgain.Found found = ResolvedAgain.over(parsed, ctx);
        assertEquals(List.of(), found.changed());
        assertEquals(1, ctx.findFunction(function).size(), function);
        return statement(ctx, function);
    }

    @Test
    void aFunctionTheMappingsTextNamesIsTheOneItsSectionImports() {
        String text = written("""
                ###Pure
                Class m::P { n: Integer[1]; }
                function f::twice(x: Integer[1]): Integer[1] { $x * 2 }
                """ + STORE + """
                ###Mapping
                import f::*;
                Mapping m::M ( m::P: Relational { ~mainTable [m::DB] T  n: twice([m::DB] T.N) } )
                """, "m::M$class$m::P");

        assertTrue(text.contains("f::twice("), text);
    }

    @Test
    void aFunctionNoSectionImportsStaysThePlatformsOrNobodys() {
        String text = written("""
                ###Pure
                Class m::P { n: Integer[1]; }
                function f::twice(x: Integer[1]): Integer[1] { $x * 2 }
                """ + STORE + """
                ###Mapping
                Mapping m::M ( m::P: Relational { ~mainTable [m::DB] T  n: twice([m::DB] T.N) } )
                """, "m::M$class$m::P");

        assertTrue(text.contains("twice(") && !text.contains("f::twice("), text);
    }

    @Test
    void aPlatformFunctionTheMappingsTextNamesCarriesThePlatformsNames() {
        String text = written("""
                ###Pure
                Class m::P { n: Integer[1]; }
                """ + STORE + """
                ###Mapping
                Mapping m::M ( m::P: Relational { ~mainTable [m::DB] T  n: get([m::DB] T.PAYLOAD, 'n') } )
                """, "m::M$class$m::P");

        assertTrue(text.contains("get("), text);
    }

    private static final String READS_THE_VIEW = """
            ###Pure
            Class m::P { n: Integer[1]; }
            function f::twice(x: Integer[1]): Integer[1] { $x * 2 }
            ###Mapping
            import f::*;
            Mapping m::M ( m::P: Relational { ~mainTable [m::DB] V  n: [m::DB] V.n } )
            """;

    private static final String VIEW_OVER_A_PLATFORM_FUNCTION = """
            ###Relational
            Database m::DB
            (
              Table T (ID INT PRIMARY KEY, N INT, PAYLOAD JSON)
              View V ( id: T.ID PRIMARY KEY, n: get(T.PAYLOAD, 'n') )
            )
            """;

    private static final String VIEW_OVER_A_FUNCTION_OF_THE_MODEL = """
            ###Relational
            Database m::DB
            (
              Table T (ID INT PRIMARY KEY, N INT, PAYLOAD JSON)
              View V ( id: T.ID PRIMARY KEY, n: twice(T.N) )
            )
            """;

    private static String statement(ModelContext ctx, String function) {
        return PureComposer.valueSpecification(ctx.findFunction(function).get(0).body().orElseThrow().get(0),
                PureComposer.Style.PRETTY);
    }

    @Test
    void aPlatformFunctionAViewsTextNamesCarriesThePlatformsNames() {
        String text = written(READS_THE_VIEW + VIEW_OVER_A_PLATFORM_FUNCTION, "m::DB$view$V");

        assertTrue(text.contains("get("), text);
    }

    /** A database's section imports nothing, so a view's text is one text whichever mapping reads it. */
    @Test
    void aViewsTextIsResolvedInItsDatabasesSection_neverInTheReadingMappings() {
        String model = READS_THE_VIEW + VIEW_OVER_A_FUNCTION_OF_THE_MODEL;
        ModelContext ctx = Compiler.buildModel(com.legend.testing.Own.model(model));

        for (String function : List.of("m::DB$view$V", "m::M$class$m::P")) {
            String text = statement(ctx, function);
            assertTrue(text.contains("twice(") && !text.contains("f::twice("), text);
        }
        List<String> refused = Compiler.compileFailures(model, com.legend.compiler.spec.edition.Edition.LITE).stream()
                .map(e -> String.valueOf(e.getMessage())).toList();
        assertTrue(refused.stream().anyMatch(m -> m.startsWith("in function 'm::DB$view$V': unknown function 'twice'")),
                refused::toString);
    }

    /** Two faults in one line: the function is named first, so its refusal is the one reported. */
    @Test
    void anUnsupportedDatabaseFunctionIsRefusedBeforeItsArgumentsAreRead() {
        ModelContext ctx = Compiler.compileModel("""
                ###Pure
                Class m::P { n: String[1]; }
                """ + STORE + """
                ###Mapping
                Mapping m::M
                (
                  m::P: Relational
                  {
                    ~mainTable [m::DB] T
                    n: array_to_string(extractFromSemiStructured([m::DB] T.PAYLOAD, 'legs[*].hop', 'VARCHAR[]'), ',')
                  }
                )
                ###Connection
                RelationalDatabaseConnection m::Conn
                {
                  store: m::DB;
                  type: DuckDB;
                  specification: DuckDB { };
                  auth: Test;
                }
                ###Runtime
                Runtime m::RT
                {
                  mappings: [m::M];
                  connections: [ m::DB: [ c0: m::Conn ] ];
                }
                """);

        RuntimeException refused = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                () -> Compiler.query(ctx, "|m::P.all()->project(~[n: p|$p.n])->from(m::M, m::RT)").plan("m::RT"));
        assertTrue(String.valueOf(refused.getMessage()).contains("engine dynafunction 'array_to_string' is not supported"),
                refused::toString);
    }

    @Test
    void aDeclaredTypeIsWrittenByItsFullName() {
        String text = written("""
                ###Pure
                Class m::P { amount: Float[1]; }
                """ + STORE + """
                ###Mapping
                Mapping m::M ( m::P: Relational { ~mainTable [m::DB] T  amount: [m::DB] T.AMOUNT } )
                """, "m::M$class$m::P");

        assertTrue(text.contains("meta::pure::metamodel::type::Float"), text);
    }
}
