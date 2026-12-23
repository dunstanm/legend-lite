// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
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
        List<TypedFunction> functions = ctx.findFunction(function);
        assertEquals(1, functions.size(), function);
        return PureComposer.valueSpecification(functions.get(0).body().orElseThrow().get(0), PureComposer.Style.PRETTY);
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
