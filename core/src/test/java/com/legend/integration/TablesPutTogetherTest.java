// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.legend.Compiler;
import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackend;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Two stored tables put together as they are: a column of the one meets the column of the other that stands in its place in
 *  the model, in whatever order each table keeps them and whatever else it has. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class TablesPutTogetherTest {

    private static final String MODEL = """
            ###Relational
            Database store::DB
            (
                Table ONE (ID INTEGER PRIMARY KEY, N DECIMAL(10,2), X DECIMAL(38,2))
                Table OTHER (ID INTEGER PRIMARY KEY, N DECIMAL(10,2), X DECIMAL(10,4))
            )

            ###Connection
            RelationalDatabaseConnection store::Conn { store: store::DB; type: DuckDB; specification: DuckDB { path: ''; }; auth: Test; }

            ###Runtime
            Runtime store::RT { mappings: []; connections: [ store::DB: [ environment: store::Conn ] ]; }
            """;

    /** The tables as their database keeps them. */
    private static final String KEPT = """
            ###Relational
            Database store::Kept
            (
                Table ONE (X DECIMAL(38,2), MORE INTEGER, ID INTEGER, N DECIMAL(10,2))
                Table OTHER (ID INTEGER, X DECIMAL(10,4), N DECIMAL(10,2))
            )
            """;

    @Test
    void aColumnMeetsTheOneInItsPlaceInTheModel() {
        assertPutTogether(LaneFloor.backend());
    }

    static void assertPutTogether(TestBackend backend) {
        String both = "|#>{store::DB.ONE}#->concatenate(#>{store::DB.OTHER}#)";
        Map<String, List<List<String>>> asked = new LinkedHashMap<>();
        asked.put("", List.of(List.of("1", "100", "1.5"), List.of("1", "100", "1.5"), List.of("2", "200", "2.25")));
        asked.put("->groupBy(~[], ~[x: r|$r.X : v|$v->sum(), n: r|$r.N : v|$v->sum()])", List.of(List.of("5.25", "400")));
        asked.put("->sort(~ID->descending())->select(~[X, N, ID])", List.of(List.of("2.25", "200", "2"), List.of("1.5", "100",
                "1"), List.of("1.5", "100", "1")));
        asked.put("->filter(r|$r.X > 2D)->select(~[ID, X])", List.of(List.of("2", "2.25")));
        asked.put("->extend(~more: r|$r.ID->toOne() + 1)->groupBy(~[], ~[m: r|$r.more : v|$v->max(), n: r|$r.N : v|$v->max()])",
                List.of(List.of("3", "200")));
        asked.put("->groupBy(~[], ~[c: r|$r.ID : v|$v->count()])", List.of(List.of("3")));
        asked.put("->distinct()->groupBy(~[], ~[x: r|$r.X : v|$v->sum()])", List.of(List.of("3.75")));
        asked.put("->concatenate(#>{store::DB.OTHER}#->filter(r|$r.ID > 1))->groupBy(~[], ~[n: r|$r.N : v|$v->sum()])",
                List.of(List.of("600")));
        String model = MODEL.replace("type: DuckDB; specification: DuckDB { path: ''; }; auth: Test;", backend.connectionBody());
        try (Sessions.Session session = backend.openSession(); Fixture tables = Fixture.on(session)) {
            tables.seed(Compiler.parseModel(KEPT).elements(), Map.of("ONE", List.of(Fixture.cells("1.50", 7, 1, "100"),
                    Fixture.cells("1.50", 8, 1, "100")), "OTHER", List.of(Fixture.cells(2, "2.25", "200"))));
            asked.forEach((what, rows) -> assertEquals(rows, Lean.run(model, both + what + "->from(store::RT)", "store::RT",
                    session).rows().stream().map(r -> r.stream().map(TablesPutTogetherTest::plain).toList()).toList(), what));
        }
    }

    private static String plain(Object number) {
        return new BigDecimal(String.valueOf(number)).stripTrailingZeros().toPlainString();
    }
}
