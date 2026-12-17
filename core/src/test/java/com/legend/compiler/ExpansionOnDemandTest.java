// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler;

import com.legend.Compiler;
import com.legend.TypedQuery;
import com.legend.compiler.element.PureModelContext;
import com.legend.database.Databases;
import com.legend.model.MappingDefinition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The normalizer on demand, step 1 (docs/designs/2026-12-16-normalizer-on-demand.md): a legacy mapping's record is
 * checked when the model is built, and its expansion (its compiled binding table and realizing functions) runs at the
 * first lookup that needs it, once. Typing a query expands no mapping (the type routes: lambdaReturnType,
 * lambdaRelationType); planning one expands the mappings it reads; the compile check of every body expands them all.
 */
class ExpansionOnDemandTest {

    private static final String MODEL = """
            ###Pure
            Class w::Person { name: String[1]; }
            Class w::Firm { legalName: String[1]; }
            ###Relational
            Database w::DB (
              Table PERSON (ID INTEGER PRIMARY KEY, NAME VARCHAR(100))
              Table FIRM (ID INTEGER PRIMARY KEY, LEGAL_NAME VARCHAR(100))
            )
            ###Mapping
            Mapping w::PersonMapping ( w::Person: Relational { ~mainTable [w::DB] PERSON name: PERSON.NAME } )
            Mapping w::FirmMapping ( w::Firm: Relational { ~mainTable [w::DB] FIRM legalName: FIRM.LEGAL_NAME } )
            ###Connection
            RelationalDatabaseConnection w::Conn
            {
                store: w::DB;
                type: %s;
                specification: LocalH2 { };
                auth: DefaultH2;
            }
            ###Runtime
            Runtime w::PersonRT { mappings: [w::PersonMapping]; connections: [ w::DB: [ c1: w::Conn ] ]; }
            Runtime w::FirmRT { mappings: [w::FirmMapping]; connections: [ w::DB: [ c1: w::Conn ] ]; }
            """.formatted(Databases.PLATFORM.name());

    private static PureModelContext compiled() {
        return (PureModelContext) Compiler.compileModel(MODEL);
    }

    @Test
    @DisplayName("building the model expands no mapping, and typing a query expands none")
    void typingAQueryExpandsNoMapping() {
        PureModelContext ctx = compiled();
        assertEquals(Set.of(), ctx.expandedMappings(), "building the model expanded a mapping");
        // a query's type, as lambdaReturnType and lambdaRelationType read it
        TypedQuery q = Compiler.query(ctx, "|w::Person.all()->project(~[name: p|$p.name])");
        q.resultType();
        // a query naming its mapping: the typer asks that the name is a mapping, which needs no binding table
        Compiler.query(ctx, "|w::Person.all()->project(~[name: p|$p.name])->from(w::PersonMapping, w::PersonRT)")
                .resultType();
        assertEquals(Set.of(), ctx.expandedMappings(), "typing a query expanded a mapping");
        assertTrue(ctx.hasMapping("w::FirmMapping"));
        assertEquals(Set.of(), ctx.expandedMappings(), "asking that a name is a mapping expanded it");
    }

    @Test
    @DisplayName("planning a query expands the mapping it reads, once, and no other")
    void planningAQueryExpandsOnlyTheMappingItReads() {
        PureModelContext ctx = compiled();
        Compiler.query(ctx, "|w::Person.all()->project(~[name: p|$p.name])").plan("w::PersonRT");
        assertEquals(List.of("w::PersonMapping"), List.copyOf(ctx.expandedMappings()));
        MappingDefinition first = ctx.findMapping("w::PersonMapping").orElseThrow();
        Compiler.query(ctx, "|w::Person.all()->project(~[name: p|$p.name])").plan("w::PersonRT");
        assertSame(first, ctx.findMapping("w::PersonMapping").orElseThrow(), "the expansion ran again");
        assertEquals(List.of("w::PersonMapping"), List.copyOf(ctx.expandedMappings()));
    }

    @Test
    @DisplayName("the compile check of every body expands every mapping")
    void theCompileCheckExpandsEveryMapping() {
        PureModelContext ctx = compiled();
        assertEquals(java.util.Map.of(), Compiler.compileAllBodies(ctx));
        assertEquals(Set.of("w::PersonMapping", "w::FirmMapping"), ctx.expandedMappings());
    }
}
