// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.Compiler;
import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A class mapping's {@code ~filter} through joins: an {@code (INNER)} join drops a row it finds no match for, an
 *  {@code (OUTER)} or untyped one keeps it, its columns null for the filter to judge. The answers are legend-engine's. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class FilterThroughJoinsTest {

    private static final String MODEL = """
            ###Pure
            Class model::Order { id: Integer[1]; }

            ###Relational
            Database store::DB
            (
                Table ORDERS (ID INTEGER PRIMARY KEY, ALLOC INTEGER, SPARE INTEGER)
                Table ALLOC (ID INTEGER, ACCOUNT INTEGER, STATE VARCHAR(10), ONE INTEGER NOT NULL, TWO INTEGER NOT NULL)
                Table ACCOUNT (ID INTEGER, LABEL VARCHAR(20), OTHER VARCHAR(20))
                Join Alloc(ORDERS.ALLOC = ALLOC.ID)
                Join Account(ALLOC.ACCOUNT = ACCOUNT.ID)
                Join Either(ORDERS.ALLOC = ALLOC.ID or ORDERS.SPARE = ALLOC.ID)
                Filter NoAccount(ALLOC.ACCOUNT is null)
                Filter NoLabel(ACCOUNT.LABEL is null)
                Filter Labelled(ACCOUNT.LABEL is not null)
                Filter Shut(ALLOC.STATE <> 'open')
                Filter NotOpen(notEqual(ALLOC.STATE, 'open'))
                Filter NotLong(coalesce(length(ALLOC.STATE), 0) < 5)
                Filter NotIsOpen(not(ALLOC.STATE = 'open'))
                Filter Alike(ACCOUNT.LABEL = ACCOUNT.OTHER)
                Filter Numbered(ALLOC.ONE = ALLOC.TWO)
            )

            ###Mapping
            Mapping model::Orders
            (
                *model::Order: Relational
                {
                    ~filter [store::DB] NoAccount
                    ~mainTable [store::DB] ORDERS
                    id: [store::DB] ORDERS.ID
                }
            )

            ###Connection
            RelationalDatabaseConnection store::Connection
            {
                type: DuckDB;
                specification: DuckDB { };
                auth: Test;
            }

            ###Runtime
            Runtime test::RT { mappings: [ model::Orders ]; connections: [ store::DB: [ c: store::Connection ] ]; }
            """;

    private Sessions.Session connection;

    @BeforeEach
    void setUp() {
        connection = LaneFloor.backend().openSession();
        try (Fixture stmt = Fixture.on(connection)) {
            stmt.seed(Compiler.parseModel(MODEL).elements(), Map.of(
                    "ORDERS", List.of(Fixture.cells(1, 10, null), Fixture.cells(2, 20, null), Fixture.cells(3, 30, null),
                            Fixture.cells(4, null, null), Fixture.cells(5, 50, null), Fixture.cells(6, 60, null)),
                    "ALLOC", List.of(Fixture.cells(10, 100, "open", 1, 2), Fixture.cells(20, null, "shut", 1, 2),
                            Fixture.cells(50, 500, null, 1, 2), Fixture.cells(60, 600, "shut", 1, 2),
                            Fixture.cells(null, null, null, 1, 2)),
                    "ACCOUNT", List.of(Fixture.cells(100, "Prime", "Main"), Fixture.cells(500, null, null),
                            Fixture.cells(null, null, null))));
        }
    }

    @AfterEach
    void tearDown() {
        connection.close();
    }

    /** The orders the class has under {@code filter}. */
    private String orders(String filter) {
        return Lean.run(MODEL.replace("~filter [store::DB] NoAccount", "~filter " + filter),
                "model::Order.all()->project(~[id: o | $o.id])", "test::RT", connection)
                .rows().stream().map(String::valueOf).sorted().toList().toString();
    }

    private static String through(String first, String second, String filter) {
        return "[store::DB] " + first + " @Alloc" + (second == null ? "" : " > " + second + " [store::DB] @Account")
                + " | [store::DB] " + filter;
    }

    @Test
    void aFilterANullPassesIsHeldToTheRowsAnInnerJoinFinds() {
        assertEquals("[[2]]", orders(through("(INNER)", null, "NoAccount")));
        assertEquals("[[2], [3], [4]]", orders(through("(OUTER)", null, "NoAccount")));
        assertEquals("[[2], [3], [4]]", orders(through("", null, "NoAccount")));
    }

    @Test
    void eachJoinOfAChainKeepsToItsOwnType() {
        assertEquals("[[5]]", orders(through("(INNER)", "(INNER)", "NoLabel")));
        for (String last : List.of("(OUTER)", "")) {
            assertEquals("[[2], [5], [6]]", orders(through("(INNER)", last, "NoLabel")));
            assertEquals("[[2], [3], [4], [5], [6]]", orders(through("(OUTER)", last, "NoLabel")));
            assertEquals("[[2], [3], [4], [5], [6]]", orders(through("", last, "NoLabel")));
        }
        for (String first : List.of("(INNER)", "(OUTER)", "")) {
            for (String last : List.of("(INNER)", "(OUTER)", "")) {
                assertEquals("[[1]]", orders(through(first, last, "Labelled")));
            }
        }
    }

    /** legend-engine nests such a join under the outer one: an order with two allocations, one of them with an account,
     *  has that one's row alone. */
    @Test
    void anInnerJoinAfterAnOuterOneIsRefusedWhereANullPasses() {
        for (String first : List.of("(OUTER)", "")) {
            RuntimeException e = assertThrows(RuntimeException.class,
                    () -> orders(through(first, "(INNER)", "NoLabel")));
            assertTrue(e.getMessage().contains("~filter 'NoLabel', which a null passes, through (INNER) join 'Account',"
                    + " after an outer one, is not supported yet"), e.getMessage());
        }
    }

    /** A store's comparison matches nothing of a null, but its {@code =} of two columns is true of two. */
    @Test
    void twoNullColumnsAreEqualToAFilter() {
        for (String type : List.of("(INNER)", "(OUTER)", "")) {
            assertEquals("[[2], [6]]", orders(through(type, null, "Shut")));
            assertEquals("[[2], [6]]", orders(through(type, null, "NotOpen")));
            assertEquals("[]", orders(through(type, null, "Numbered")));
        }
        assertEquals("[[5]]", orders(through("(INNER)", "(INNER)", "Alike")));
        assertEquals("[[2], [5], [6]]", orders(through("(INNER)", "", "Alike")));
        assertEquals("[[2], [3], [4], [5], [6]]", orders(through("(OUTER)", "", "Alike")));
    }

    @Test
    void aFunctionMayAnswerOfANull() {
        assertEquals("[[1], [2], [5], [6]]", orders(through("(INNER)", null, "NotLong")));
        assertEquals("[[1], [2], [3], [4], [5], [6]]", orders(through("(OUTER)", null, "NotLong")));
        assertEquals("[[2], [5], [6]]", orders(through("(INNER)", null, "NotIsOpen")));
        assertEquals("[[2], [3], [4], [5], [6]]", orders(through("(OUTER)", null, "NotIsOpen")));
    }

    /** A join on either of two columns, neither of them the other row's where it is null. */
    @Test
    void aNullIsNoMatchOfAJoinsOwnCondition() {
        assertEquals("[[2]]", orders("[store::DB] (INNER) @Either | [store::DB] NoAccount"));
        assertEquals("[[2], [3], [4]]", orders("[store::DB] (OUTER) @Either | [store::DB] NoAccount"));
    }
}
