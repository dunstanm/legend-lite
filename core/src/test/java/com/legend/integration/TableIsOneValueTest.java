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

    /** A generic function, apart from the model: legend-engine's grammar reads no type parameter on a function. */
    private static final String PICK = """
            ###Pure
            function nd::pick<T>(x: T[*]): T[0..1] { $x->first() }
            """;

    private String rows(String query) {
        return rows(MODEL, query);
    }

    private String rows(String model, String query) {
        return Lean.run(model, query, "nd::RT", connection).rows().toString();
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

    /** The call reads the same wherever its table and its place become known: written in a generic function, or with
     *  the place held in a let. */
    @Test
    void itIsTheTableHoweverTheCallIsReached() {
        for (String table : TABLES) {
            assertEquals("[[a], [b], [c]]", rows(MODEL + PICK, table + "->nd::pick()"), table);
            assertEquals("[[a], [b], [c]]", rows("{|let i = 0; " + table + "->at($i);}"), table);
            assertEquals("[[a], [b], [c]]", rows("{|let t = " + table + "; $t->first();}"), table);
        }
        // and its rows' first is one row, reached the same ways
        assertEquals("[[a]]", rows(MODEL + PICK, TABLES.get(0) + ".rows->nd::pick()"));
        assertEquals("[[a]]", rows("{|let r = " + TABLES.get(0) + ".rows; $r->first();}"));
        assertEquals("[[b]]", rows("{|let i = 1; " + TABLES.get(0) + ".rows->at($i);}"));
    }

    /** One value has one place: any other is out of range, as legend-pure raises and legend-engine refuses. */
    @Test
    void noOtherPlaceOfItIsInRange() {
        for (String table : TABLES) {
            for (String query : List.of(table + "->at(1)", "{|let i = 2; " + table + "->at($i);}")) {
                RuntimeException refused = assertThrows(RuntimeException.class, () -> rows(query), query);
                assertTrue(refused.getMessage().contains("a table is one value"), refused.getMessage());
            }
            assertEquals("[[b]]", rows(table + "->slice(1, 2)"));
        }
    }
}
