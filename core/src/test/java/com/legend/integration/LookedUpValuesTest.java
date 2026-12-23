// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A Float one query reads for another is the Float it read, to its last digit. It makes no table, so the warehouses run it too. */
class LookedUpValuesTest extends AbstractDatabaseTest {

    /** Seventeen digits, a third, a large, a small and a negative one, and the ends of a double's range. */
    private static final List<Double> VALUES = List.of(0.1 + 0.2, 1.0 / 3.0, 1918.6466666666665, 185.46332835263038, 1948878528.8944077,
            -0.1, 1.0e300, 1.0e-300, Double.MAX_VALUE, Double.MIN_NORMAL);

    private static final String TABLE = "#TDS{k:Integer[1], x:Float[1]\n" + IntStream.range(0, VALUES.size())
            .mapToObj(k -> k + ", " + VALUES.get(k)).collect(Collectors.joining("\n")) + "}#";

    @BeforeEach
    void setUp() {
        connection = backend().openSession();
    }

    @AfterEach
    void tearDown() {
        if (connection != null) {
            connection.close();
        }
    }

    private static String lookup(String rows) {
        return TABLE + "->filter(q|" + rows + ")->map(q|$q.x)->toOne()";
    }

    /** The one value of the one row that {@code query} answers. */
    private Object one(String query) {
        var rows = executeRelation(query).rows();
        assertEquals(1, rows.size(), query);
        return rows.getFirst().getFirst();
    }

    @Test
    void aValueBesideARowIsTheOneItWasReadFrom() {
        for (int k = 0; k < VALUES.size(); k++) {
            String value = lookup("$q.k == " + k);
            assertEquals(VALUES.get(k), one("|#TDS{id\n1}#->extend(~v: r|" + value + ")->select(~v)"));
            assertEquals(VALUES.get(k), one("{|let v = " + value + "; #TDS{id\n1}#->extend(~v: r|$v)->select(~v);}"));
        }
    }

    @Test
    void aFilterFindsTheRowOfAValueLookedUp() {
        for (int k = 0; k < VALUES.size(); k++) {
            assertEquals((long) k, one("|" + TABLE + "->filter(r|$r.x == " + lookup("$q.k == " + k) + ")->select(~k)"));
        }
        assertEquals((long) VALUES.indexOf(Double.MAX_VALUE),
                one("|" + TABLE + "->filter(r|$r.x == " + TABLE + "->map(q|$q.x)->max()->toOne())->select(~k)"));
    }

    @Test
    void noRowIsNoValue() {
        assertNull(one("|#TDS{id\n1}#->extend(~v: r|" + lookup("$q.k == 99") + ")->select(~v)"));
    }

    @Test
    void twoRowsAreRefused() {
        assertThrows(RuntimeException.class, () -> one("|#TDS{id\n1}#->extend(~v: r|" + lookup("$q.k < 2") + ")->select(~v)"),
                "two rows for one value");
    }
}
