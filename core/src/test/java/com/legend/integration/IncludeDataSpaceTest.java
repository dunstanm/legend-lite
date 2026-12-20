// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code include dataspace} in a mapping: the mapping of the data space's default execution context is included
 * (legend-engine's DataSpaceIncludedMappingHandler). A mapping composes other models through what they publish -- their
 * data spaces -- and relates their classes by model joins, never naming the mappings behind them. The model below is
 * the one run on the engine runner at the pin (2026-12-20), where the composed query answered these rows.
 */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class IncludeDataSpaceTest {

    private static final String MODEL = """
            ###Pure
            Class probe::Person
            {
              name: String[1];
              firmId: Integer[1];
            }
            Class probe::Firm
            {
              id: Integer[1];
              legalName: String[1];
            }
            Association probe::Person_Firm
            {
              firm: probe::Firm[0..1];
              employees: probe::Person[*];
            }

            ###Relational
            Database probe::DB
            (
              Table PERSON (NAME VARCHAR(100) PRIMARY KEY, FIRM_ID INTEGER)
              Table FIRM (ID INTEGER PRIMARY KEY, LEGAL_NAME VARCHAR(100))
            )

            ###Mapping
            Mapping probe::PersonMapping
            (
              *probe::Person: Relational
              {
                ~mainTable [probe::DB] PERSON
                name: [probe::DB] PERSON.NAME,
                firmId: [probe::DB] PERSON.FIRM_ID
              }
            )
            Mapping probe::FirmMapping
            (
              *probe::Firm: Relational
              {
                ~mainTable [probe::DB] FIRM
                id: [probe::DB] FIRM.ID,
                legalName: [probe::DB] FIRM.LEGAL_NAME
              }
            )

            ###DataSpace
            DataSpace probe::PersonSpace
            {
              executionContexts: [ { name: 'default'; mapping: probe::PersonMapping; defaultRuntime: probe::PersonRT; } ];
              defaultExecutionContext: 'default';
            }
            DataSpace probe::FirmSpace
            {
              executionContexts: [ { name: 'default'; mapping: probe::FirmMapping; defaultRuntime: probe::FirmRT; } ];
              defaultExecutionContext: 'default';
            }

            ###Connection
            RelationalDatabaseConnection probe::Conn { type: DuckDB; specification: DuckDB { }; auth: Test; }

            ###Runtime
            Runtime probe::PersonRT { mappings: [ probe::PersonMapping ]; connections: [ probe::DB: [ c: probe::Conn ] ]; }
            Runtime probe::FirmRT { mappings: [ probe::FirmMapping ]; connections: [ probe::DB: [ c: probe::Conn ] ]; }
            """;

    private Sessions.Session conn;

    @BeforeEach
    void setUp() {
        conn = LaneFloor.backend().openSession();
        try (Fixture s = Fixture.on(conn)) {
            s.execute("CREATE TABLE PERSON (NAME VARCHAR(100), FIRM_ID INT)");
            s.execute("INSERT INTO PERSON VALUES ('Ann', 1), ('Bob', 2)");
            s.execute("CREATE TABLE FIRM (ID INT, LEGAL_NAME VARCHAR(100))");
            s.execute("INSERT INTO FIRM VALUES (1, 'Acme'), (2, 'Beta')");
        }
    }

    @AfterEach
    void tearDown() {
        if (conn != null && !Sessions.closed(conn)) {
            conn.close();
        }
    }

    /** {@code MODEL}, then {@code more}, then a runtime {@code probe::RT} over {@code mapping}. */
    private static String model(String more, String mapping) {
        return MODEL + more + """

                ###Runtime
                Runtime probe::RT { mappings: [ %s ]; connections: [ probe::DB: [ c: probe::Conn ] ]; }
                """.formatted(mapping);
    }

    /** Each row's cells joined by a comma, in the rows' order. */
    private List<String> rows(String model, String query) {
        return rows(Lean.run(model, query, "probe::RT", conn));
    }

    private static List<String> rows(Lean.Result result) {
        return result.rows().stream().map(row -> String.join(",", row.stream().map(String::valueOf).toList())).toList();
    }

    @Test
    void aMappingIncludesTheMappingOfADataSpacesDefaultContext() {
        String model = model("""
                ###Mapping
                Mapping probe::ViaSpace
                (
                  include dataspace probe::PersonSpace
                )
                """, "probe::ViaSpace");
        assertEquals(List.of("Ann", "Bob"),
                rows(model, "probe::Person.all()->project([p|$p.name], ['name'])->sort('name')"));
    }

    @Test
    void twoDataSpacesRelatedByAModelJoin() {
        // the classes of two models, each included through its data space, related by their own properties
        String model = model("""
                ###Mapping
                Mapping probe::Composed
                (
                  include dataspace probe::PersonSpace
                  include dataspace probe::FirmSpace

                  probe::Person_Firm: ModelJoin
                  {
                    {employees: probe::Person[1], firm: probe::Firm[1]|$employees.firmId == $firm.id}
                  }
                )
                """, "probe::Composed");
        assertEquals(List.of("Ann,Acme", "Bob,Beta"), rows(model,
                "probe::Person.all()->project([p|$p.name, p|$p.firm.legalName], ['name', 'firm'])->sort('name')"));
    }

    @Test
    void aDataSpaceWhoseDefaultContextNamesADataProductsModelGroup() {
        // lite's data product (register row data-product-shape): the provider's mapping is its model access group's
        String product = """
                ###DataProduct
                DataProduct probe::People
                {
                  accessPoints: [
                    model Model { mapping: probe::PersonMapping; } [
                      everyone: LH(|#>{probe::DB.PERSON}#)
                    ]
                  ]
                }

                ###DataSpace
                DataSpace probe::PeopleSpace
                {
                  executionContexts: [ { name: 'one'; mappingProvider: probe::People.%s; defaultRuntime: probe::PersonRT; } ];
                  defaultExecutionContext: 'one';
                }

                ###Mapping
                Mapping probe::ViaProduct
                (
                  include dataspace probe::PeopleSpace
                )
                """;
        assertEquals(List.of("Ann", "Bob"), rows(model(product.formatted("model"), "probe::ViaProduct"),
                "probe::Person.all()->project([p|$p.name], ['name'])->sort('name')"));
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> com.legend.Compiler.compileModel(model(product.formatted("nope"), "probe::ViaProduct")));
        assertTrue(e.getMessage().contains("has no model access group 'nope'"), e.getMessage());
    }

    @Test
    void aLibrarysDataSpaceIsIncludedAsTheMappingItNamesWouldBe() {
        // a library's elements are a layer of their own (Compiler.compileModel(model, library)): its data space is
        // found there, and the include answers as an include of the mapping it names, written directly, answers
        assertEquals(overLibrary("include probe::PersonMapping"), overLibrary("include dataspace probe::PersonSpace"));
    }

    /** A mapping of the one include {@code include}, compiled over {@code MODEL} as a library: its query's rows, or the
     *  refusal's message. */
    private String overLibrary(String include) {
        String own = model("""
                ###Mapping
                Mapping probe::ViaLibrary
                (
                  %s
                )
                """.formatted(include), "probe::ViaLibrary").substring(MODEL.length());
        try {
            com.legend.compiler.element.ModelContext context = com.legend.Compiler.compileModel(own, MODEL);
            return rows(Lean.run(com.legend.Compiler.query(context,
                    "probe::Person.all()->project([p|$p.name], ['name'])->sort('name')"), "probe::RT", conn)).toString();
        } catch (RuntimeException e) {
            return e.getMessage();
        }
    }

    @Test
    void aDataSpaceAndTheMappingBehindItIncludedTogetherAreOneIncludeTwice() {
        // legend-engine's words: it reads the include of the data space as the mapping it names (run 2026-12-20)
        RuntimeException e = assertThrows(RuntimeException.class, () -> com.legend.Compiler.compileModel(model("""
                ###Mapping
                Mapping probe::Twice
                (
                  include probe::PersonMapping
                  include dataspace probe::PersonSpace
                )
                """, "probe::Twice")));
        assertTrue(e.getMessage().contains("Duplicated mapping include 'probe::PersonMapping' in mapping 'probe::Twice'"),
                e.getMessage());
    }
}
