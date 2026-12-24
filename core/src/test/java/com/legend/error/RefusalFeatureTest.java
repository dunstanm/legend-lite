// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.error;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.legend.Compiler;
import org.junit.jupiter.api.Test;

/** The feature a refusal names reaches whoever asks for it by its type, however far from the throw: a class's mapping
 *  withheld when it was normalized, a property refused where a query reads it. */
class RefusalFeatureTest {

    private static final String MODEL = """
            ###Pure
            Class f::Src { id: Integer[1]; names: String[*]; }
            Class f::View { id: Integer[1]; loud: String[*]; }
            Class f::Row { id: Integer[1]; best: Integer[0..1]; }
            ###Relational
            Database f::DB ( Table T (ID INTEGER PRIMARY KEY, NAME VARCHAR(20)) Table N (ID INTEGER, NAME VARCHAR(20)) Join J(T.ID = N.ID) )
            ###Mapping
            Mapping f::M
            (
              *f::Src: Relational { ~mainTable [f::DB] T id: [f::DB] T.ID, names: [f::DB] @J | N.NAME }
              *f::View: Pure { ~src f::Src id: $src.id, loud: $src.names->map(n|$n->toUpper()) }
              *f::Row: Relational { ~mainTable [f::DB] T id: [f::DB] T.ID, best: array_max([f::DB] T.NAME) }
            )
            ###Connection
            RelationalDatabaseConnection f::C { store: f::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime f::R { mappings: [ f::M ]; connections: [ f::DB: [ c: f::C ] ]; }
            """;

    private static @com.legend.base.Nullable CatalogFeature of(String query) {
        var ctx = Compiler.compileModel(MODEL);
        return NotImplementedException.featureOf(assertThrows(RuntimeException.class,
                () -> Compiler.query(ctx, query).executionPlan("f::R"), query));
    }

    @Test
    void aWithheldMappingsRefusalNamesIt() {
        assertEquals(CatalogFeature.DYNAFUNCTION, of("|f::Row.all()->project(~[id: x|$x.id])"));
    }

    @Test
    void aPropertyRefusedAtUseNamesIt() {
        assertEquals(CatalogFeature.M2M_TRANSFORM_OVER_TO_MANY, of("|f::View.all()->project(~[l: x|$x.loud])"));
    }

    @Test
    void aRefusalOfNoneNamesNone() {
        assertNull(NotImplementedException.featureOf(new NotImplementedException("a gap")));
        assertNull(of("|f::Src.all()->project(~[n: x|$x.nowhere])"));
        assertEquals(CatalogFeature.GROUP_BY, NotImplementedException.featureOf(new IllegalStateException("around",
                new NotImplementedException("outer", new NotImplementedException(CatalogFeature.GROUP_BY, "inner")))));
    }
}
