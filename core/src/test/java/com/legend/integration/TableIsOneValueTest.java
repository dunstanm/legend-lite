// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A table is one value, in Pure and on legend-engine: what picks one value of it picks the table. What reads its rows,
 *  or cuts them, reads and cuts rows. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class TableIsOneValueTest {

    private static final String MODEL = """
            ###Pure
            Class nd::Deal { k: String[1]; }
            ###Relational
            Database nd::DB ( Table T ( K VARCHAR(8) PRIMARY KEY ) )
            ###Mapping
            Mapping nd::M ( nd::Deal: Relational { ~mainTable [nd::DB]T k: [nd::DB]T.K } )
            ###Connection
            RelationalDatabaseConnection nd::Conn { store: nd::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime nd::RT { mappings: [ nd::M ]; connections: [ nd::DB: [ env: nd::Conn ] ]; }
            """;

    /** The legacy table and the relation. */
    private static final List<String> TABLES = List.of("nd::Deal.all()->project([d|$d.k], ['k'])",
            "nd::Deal.all()->project(~[k: d|$d.k])");

    private Sessions.Session connection;

    @BeforeEach
    void setUp() {
        connection = LaneFloor.backend().openSession();
        try (Fixture s = Fixture.on(connection)) {
            s.seed(com.legend.Compiler.parseModel(MODEL).elements(),
                    Map.of("T", List.of(List.of("a"), List.of("b"), List.of("c"))));
        }
    }

    @AfterEach
    void tearDown() {
        if (connection != null) {
            connection.close();
        }
    }

    private String rows(String query) {
        return Lean.run(MODEL, query, "nd::RT", connection).rows().toString();
    }

    @Test
    void itsFirstIsTheTable() {
        for (String table : TABLES) {
            for (String pick : List.of("first()", "head()", "last()", "at(0)", "first()->first()")) {
                assertEquals("[[a], [b], [c]]", rows(table + "->" + pick), table + "->" + pick);
            }
            assertEquals("[[b], [c]]", rows(table.replace("all()", "all()->filter(d|$d.k != 'a')") + "->first()"));
        }
    }

    @Test
    void itsRowsAreManyAndTheirFirstIsOne() {
        assertEquals("[[a]]", rows(TABLES.get(0) + ".rows->first()"));
        for (String table : TABLES) {
            assertEquals("[[a]]", rows(table + "->take(1)"));
            assertEquals("[[3]]", rows(table + "->size()"));
        }
        assertEquals("[[a]]", rows("nd::Deal.all()->sortBy(d|$d.k)->first()->project([d|$d.k], ['k'])"));
    }

    /** {@code toOne()} at a query's end checks for exactly one row, so over the table {@code first()} answers it
     *  raises where the table has several. */
    @Test
    void toOneAtTheEndStillChecksForOneRow() {
        for (String table : TABLES) {
            RuntimeException raised = assertThrows(RuntimeException.class, () -> rows(table + "->first()->toOne()"));
            assertTrue(raised.getMessage().contains("to multiplicity [1]"), raised.getMessage());
            assertEquals("[[a]]", rows(table.replace("all()", "all()->filter(d|$d.k == 'a')") + "->first()->toOne()"));
        }
    }
}
