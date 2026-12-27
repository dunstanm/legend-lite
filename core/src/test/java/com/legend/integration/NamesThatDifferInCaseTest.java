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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Two columns whose names differ only in case are two, on a database that takes such names for one too: each read gives its own
 *  column's values, wherever the query holds both in a select of its own. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class NamesThatDifferInCaseTest {

    private static final String CONNECTION = "type: DuckDB; specification: DuckDB { path: ''; }; auth: Test;";

    private static final String MODEL = """
            ###Relational
            Database store::DB
            (
                Table T (ID INTEGER PRIMARY KEY, A INTEGER, B INTEGER)
                Table U (ID INTEGER PRIMARY KEY, qty INTEGER)
                Table V (VID INTEGER PRIMARY KEY, QTY INTEGER)
            )
            ###Mapping
            Mapping store::M ( )
            ###Connection
            RelationalDatabaseConnection store::Conn { store: store::DB; type: DuckDB; specification: DuckDB { path: ''; }; auth: Test; }
            ###Runtime
            Runtime store::RT { mappings: [ store::M ]; connections: [ store::DB: [ environment: store::Conn ] ]; }
            """;

    /** 1 5 7 and 2 0 9: the ID, qty and QTY. */
    private static final String BOTH = "#>{store::DB.T}#->project(~[ID: x|$x.ID, qty: x|$x.A, QTY: x|$x.B])";
    private static final String JOINED = "#>{store::DB.U}#->join(#>{store::DB.V}#, JoinKind.INNER, {a, b|$a.ID == $b.VID})->limit(5)";

    @Test
    void eachIsReadByItsOwnName() {
        assertApart(LaneFloor.backend());
    }

    static void assertApart(TestBackend backend) {
        String model = MODEL.replace(CONNECTION, backend.connectionBody());
        try (Sessions.Session session = backend.inProcess() ? backend.openSession() : backend.openWorkspaceSession();
                Fixture tables = Fixture.on(session)) {
            tables.seed(Compiler.parseModel(model).elements(), Map.of("T", List.of(Fixture.cells(1, 5, 7), Fixture.cells(2, 0, 9)),
                    "U", List.of(Fixture.cells(1, 5)), "V", List.of(Fixture.cells(1, 7))));
            for (String[] asked : new String[][] {
                    {BOTH + "->limit(5)->filter(x|$x.QTY > 1)", "[1, 5, 7]", "[2, 0, 9]"},
                    {BOTH + "->distinct()->filter(x|$x.QTY > 8)", "[2, 0, 9]"},
                    {BOTH + "->limit(5)->select(~[QTY])", "[7]", "[9]"},
                    {BOTH + "->limit(5)->select(~[QTY])->distinct()->filter(x|$x.QTY > 8)", "[9]"},
                    {BOTH + "->limit(5)->rename(~QTY, ~b)->filter(x|$x.b > 8)", "[2, 0, 9]"},
                    {BOTH + "->limit(5)->sort(~QTY->descending())->limit(1)", "[2, 0, 9]"},
                    {BOTH + "->sort(~QTY->descending())->limit(1)->filter(x|$x.QTY > 1)", "[2, 0, 9]"},
                    {BOTH + "->limit(5)->groupBy(~[qty], ~[most: x|$x.QTY : y|$y->max()])", "[0, 9]", "[5, 7]"},
                    {BOTH + "->limit(5)->groupBy(~[QTY], ~[qty: x|$x.qty : y|$y->sum()])->filter(x|$x.qty > 1)", "[7, 5]"},
                    {BOTH + "->limit(5)->extend(over(~[ID]), ~sum: {p,w,r|$r.QTY} : y|$y->sum())->filter(x|$x.sum == $x.QTY)",
                            "[1, 5, 7, 7]", "[2, 0, 9, 9]"},
                    {BOTH + "->concatenate(" + BOTH + ")->filter(x|$x.QTY > 8)", "[2, 0, 9]", "[2, 0, 9]"},
                    {BOTH + "->limit(5)->concatenate(" + BOTH + ")->distinct()->filter(x|$x.QTY > 8)", "[2, 0, 9]"},
                    {JOINED + "->filter(x|$x.QTY > 6)", "[1, 5, 1, 7]"},
                    {JOINED + "->select(~[QTY])", "[7]"},
                    {JOINED + "->filter(x|$x.qty < $x.QTY)->limit(5)->select(~[QTY, qty])", "[7, 5]"},
                    // a third, and one that has the name the second would be given
                    {"#>{store::DB.T}#->project(~[qty: x|$x.A, QTY: x|$x.B, Qty: x|$x.ID])->limit(5)->filter(x|$x.Qty == 2)", "[0, 9, 2]"},
                    {"#>{store::DB.T}#->project(~[qty: x|$x.A, QTY: x|$x.B, qty_2: x|$x.ID])->limit(5)->filter(x|$x.QTY > 8)", "[0, 9, 2]"},
                    {"#TDS\nqty, QTY\n5, 7\n0, 9\n#->filter(x|$x.QTY > 8)", "[0, 9]"},
                    {"#TDS\nqty, QTY\n5, 7\n0, 9\n#->limit(5)->filter(x|$x.QTY > 8)", "[0, 9]"}}) {
                List<String> expected = List.of(asked).subList(1, asked.length);
                assertEquals(expected, answered(model, "|" + asked[0] + "->from(store::RT)", session), asked[0]);
            }
            assertEquals(List.of("[1, 5, 7]", "[2, 0, 9]"), answered(model, "{|let both = " + BOTH + "->limit(5)->from(store::RT);"
                    + " $both->filter(x|$x.QTY > 8)->concatenate($both->filter(x|$x.QTY < 8));}", session));
        }
    }

    private static List<String> answered(String model, String query, Sessions.Session session) {
        return Lean.run(model, query, "store::RT", session).rows().stream().map(List::toString).sorted().toList();
    }
}
