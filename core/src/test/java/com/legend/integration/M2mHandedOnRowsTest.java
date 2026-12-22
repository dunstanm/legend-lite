// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rows of a value an M2M line hands on to another set: that set's, by the id the line writes or its class's default
 * id, read from the value's own table. Each answer is legend-engine 4.145.0's for the same mapping over JSON
 * (docs/records/m2m-one-pass-2026-12-21.md).
 */
@DisplayName("a value handed on to another set is read through that set, from its own table")
@ExtendWith(LaneFloor.class)
class M2mHandedOnRowsTest {

    /** {@code t::SrcE}, a subclass of {@code t::SrcP}, in a table of its own whose keys are {@code P}'s too. */
    private static final String MODEL = """
            ###Pure
            Class t::SrcP { name: String[1]; }
            Class t::SrcE extends t::SrcP { rank: Integer[1]; }
            Class t::Src { p: t::SrcP[1]; q: t::SrcE[1]; }
            Class t::E { id: String[1]; }
            Class t::T { e: t::E[1]; }

            ###Relational
            Database t::DB
            (
              Table S (K INTEGER PRIMARY KEY, PID INTEGER, QID INTEGER)
              Table P (ID INTEGER PRIMARY KEY, NAME VARCHAR(20) NOT NULL)
              Table Q (ID INTEGER PRIMARY KEY, TITLE VARCHAR(20) NOT NULL, RANK INTEGER NOT NULL)
              Join SP (S.PID = P.ID)
              Join SQ (S.QID = Q.ID)
            )

            ###Connection
            RelationalDatabaseConnection t::C { store: t::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }

            ###Runtime
            Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ c: t::C ] ]; }

            ###Mapping
            Mapping t::M
            (
              *t::Src: Relational { ~mainTable [t::DB]S p: [t::DB]@SP, q: [t::DB]@SQ }
              *t::SrcP: Relational { ~mainTable [t::DB]P name: [t::DB]P.NAME }
              *t::SrcE: Relational { ~mainTable [t::DB]Q name: [t::DB]Q.TITLE, rank: [t::DB]Q.RANK }
              *t::T: Pure { ~src t::Src e: $src.p }
              // the sets of t::E
            )
            """;

    private Sessions.Session conn;

    @BeforeEach
    void setUp() {
        conn = LaneFloor.backend().openSession();
        try (Fixture s = Fixture.on(conn)) {
            s.execute("CREATE TABLE S (K INT, PID INT, QID INT)");
            s.execute("CREATE TABLE P (ID INT, NAME VARCHAR(20))");
            s.execute("CREATE TABLE Q (ID INT, TITLE VARCHAR(20), RANK INT)");
            s.execute("INSERT INTO S VALUES (1, 1, 1)");
            s.execute("INSERT INTO P VALUES (1, 'a')");
            s.execute("INSERT INTO Q VALUES (1, 'b', 7)");
        }
    }

    @AfterEach
    void tearDown() {
        if (conn != null && !Sessions.closed(conn)) {
            conn.close();
        }
    }

    /** {@code t::T}'s one {@code e.id}, projected and fetched, where {@code line} maps {@code e} and {@code sets} map
     *  {@code t::E}. */
    private void answers(String expected, String line, String sets) {
        String model = MODEL.replace("e: $src.p }", line + " }").replace("  // the sets of t::E\n", sets);
        assertEquals(List.of(expected), Lean.run(model, "t::T.all()->project(~[id: x|$x.e.id])", "t::RT", conn).rows()
                .stream().map(r -> String.valueOf(r.get(0))).toList(), "projected: " + line + "\n" + sets);
        assertEquals("[{\"e\":{\"id\":\"" + expected + "\"}}]", String.valueOf(Lean.run(model,
                "t::T.all()->graphFetch(#{t::T{e{id}}}#)->serialize(#{t::T{e{id}}}#)", "t::RT", conn).rows().stream()
                .map(r -> r.get(0)).toList()).replace(" ", ""), "fetched: " + line + "\n" + sets);
    }

    private static final String OVER_P = "~src t::SrcP id: ";
    private static final String OVER_E = "~src t::SrcE id: ";

    @Test
    @DisplayName("a line that names no set reads the set of the class's default id, starred or not")
    void theDefaultIdsSet() {
        answers("default:a", "e: $src.p", "  t::E[sub]: Pure { " + OVER_E + "'sub:' + $src.name }\n"
                + "  *t::E: Pure { " + OVER_P + "'default:' + $src.name }\n");
        answers("default:a", "e: $src.p", "  t::E: Pure { " + OVER_P + "'default:' + $src.name }\n"
                + "  *t::E[starred]: Pure { " + OVER_E + "'starred:' + $src.name }\n");
        answers("default:b", "e: $src.q", "  t::E: Pure { " + OVER_E + "'default:' + $src.name }\n"
                + "  *t::E[starred]: Pure { " + OVER_P + "'starred:' + $src.name }\n");
    }

    @Test
    @DisplayName("a line that names a set reads that set, starred or not")
    void theNamedSet() {
        String sets = "  t::E[named]: Pure { " + OVER_P + "'named:' + $src.name }\n"
                + "  *t::E[starred]: Pure { " + OVER_P + "'starred:' + $src.name }\n";
        answers("named:a", "e[named]: $src.p", sets);
        answers("starred:a", "e[starred]: $src.p", sets);
    }

    @Test
    @DisplayName("a subclass's value handed to a set of its superclass is read from its own table")
    void aSubclassesValueIsItsOwnRow() {
        answers("default:b", "e: $src.q", "  *t::E: Pure { " + OVER_P + "'default:' + $src.name }\n");
    }

    /** Two levels of classes, each line routed: {@code // sets} is each case's mappings of {@code t::T}, {@code t::E}
     *  and {@code t::G}. */
    private static final String DEEP = """
            ###Pure
            Class t::SrcG { label: String[1]; }
            Class t::SrcP { name: String[1]; g: t::SrcG[1]; }
            Class t::Src { k: Integer[1]; p: t::SrcP[1]; ps: t::SrcP[*]; }
            Class t::G { label: String[1]; }
            Class t::E { id: String[1]; g: t::G[1]; }
            Class t::T { k: Integer[1]; e: t::E[1]; es: t::E[*]; }

            ###Relational
            Database t::DB
            (
              Table S (K INTEGER PRIMARY KEY, PID INTEGER)
              Table P (ID INTEGER PRIMARY KEY, NAME VARCHAR(20) NOT NULL, SK INTEGER, GID INTEGER)
              Table Q (ID INTEGER PRIMARY KEY, TITLE VARCHAR(20) NOT NULL, RANK INTEGER NOT NULL)
              Join SP (S.PID = P.ID)
              Join SPS (S.K = P.SK)
              Join PQ (P.GID = Q.ID)
            )

            ###Connection
            RelationalDatabaseConnection t::C { store: t::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }

            ###Runtime
            Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ c: t::C ] ]; }

            ###Mapping
            Mapping t::M
            (
              *t::Src: Relational { ~mainTable [t::DB]S k: [t::DB]S.K, p: [t::DB]@SP, ps: [t::DB]@SPS }
              *t::SrcP: Relational { ~mainTable [t::DB]P name: [t::DB]P.NAME, g: [t::DB]@PQ }
              *t::SrcG: Relational { ~mainTable [t::DB]Q label: [t::DB]Q.TITLE }
              // sets
            )
            """;

    /** Each line sent to the set that is not starred. */
    private static final String ROUTED = DEEP.replace("  // sets\n", """
              *t::T: Pure { ~src t::Src k: $src.k, e[eNamed]: $src.p, es[eNamed]: $src.ps }
              t::E[eNamed]: Pure { ~src t::SrcP id: 'named:' + $src.name, g[gNamed]: $src.g }
              *t::E[eStarred]: Pure { ~src t::SrcP id: 'starred:' + $src.name, g[gStarred]: $src.g }
              t::G[gNamed]: Pure { ~src t::SrcG label: 'named:' + $src.label }
              *t::G[gStarred]: Pure { ~src t::SrcG label: 'starred:' + $src.label }
            """);

    /** The same sets, each its class's only one. */
    private static final String ALONE = DEEP.replace("  // sets\n", """
              *t::T: Pure { ~src t::Src k: $src.k, e: $src.p, es: $src.ps }
              *t::E: Pure { ~src t::SrcP id: 'named:' + $src.name, g: $src.g }
              *t::G: Pure { ~src t::SrcG label: 'named:' + $src.label }
            """);

    private String rows(String model, String query) {
        return String.valueOf(Lean.run(model, query, "t::RT", conn).rows());
    }

    @Test
    @DisplayName("a query answers a routed line as it answers the same mapping with that set alone")
    void aRoutedLineAnswersAsItsSetAlone() {
        try (Fixture s = Fixture.on(conn)) {
            s.execute("DROP TABLE S");
            s.execute("DROP TABLE P");
            s.execute("CREATE TABLE S (K INT, PID INT)");
            s.execute("CREATE TABLE P (ID INT, NAME VARCHAR(20), SK INT, GID INT)");
            s.execute("INSERT INTO S VALUES (1, 1), (2, 2), (3, 2)");
            s.execute("INSERT INTO P VALUES (1, 'a', 1, 1), (2, 'c', 1, 1), (3, 'd', 2, 1)");
        }
        StringBuilder wrong = new StringBuilder();
        for (String query : List.of(
                "t::T.all()->project(~[k: x|$x.k, id: x|$x.e.id])->sort(~k->ascending())",
                "t::T.all()->project(~[k: x|$x.k, l: x|$x.e.g.label])->sort(~k->ascending())",
                "t::T.all()->filter(x|$x.e.id == 'named:a')->project(~[k: x|$x.k])",
                "t::T.all()->filter(x|$x.e.g.label == 'named:b')->project(~[k: x|$x.k])->sort(~k->ascending())",
                "t::T.all()->project(~[k: x|$x.k, id: x|$x.es.id])->sort([~k->ascending(), ~id->ascending()])",
                "t::T.all()->project(~[k: x|$x.k, l: x|$x.es.g.label])->sort([~k->ascending(), ~l->ascending()])",
                "t::T.all()->groupBy([x|$x.e.id], [agg(x|$x.k, y|$y->sum())], ['id', 'n'])->sort('id')",
                "t::T.all()->sortBy(x|$x.e.id)->project(~[id: x|$x.e.id])",
                "t::T.all()->filter(x|$x.k == 1)->graphFetch(#{t::T{k,e{id,g{label}}}}#)->serialize(#{t::T{k,e{id,g{label}}}}#)",
                "t::T.all()->filter(x|$x.k == 2)->graphFetch(#{t::T{k,es{id,g{label}}}}#)->serialize(#{t::T{k,es{id,g{label}}}}#)",
                "t::T.all()->filter(x|$x.e.id == 'named:a')->graphFetch(#{t::T{e{id}}}#)->serialize(#{t::T{e{id}}}#)")) {
            String routed = rows(ROUTED, query);
            String alone = rows(ALONE, query);
            if (!routed.equals(alone)) {
                wrong.append(query).append("\n  routed: ").append(routed).append("\n  alone:  ").append(alone).append('\n');
            }
        }
        assertEquals("", wrong.toString());
    }

    @Test
    @DisplayName("a union whose members send their values to different sets is refused where the value is read, as any "
            + "M2M union's object is, never read through one of them")
    void aUnionsMembersRouteApart() {
        String model = MODEL.replace("  *t::T: Pure { ~src t::Src e: $src.p }\n", """
                  *t::T: Operation { meta::pure::router::operations::union_OperationSetImplementation_1__SetImplementation_MANY_(t1, t2) }
                  t::T[t1]: Pure { ~src t::Src e[one]: $src.p }
                  t::T[t2]: Pure { ~src t::Src e[two]: $src.p }
                """).replace("  // the sets of t::E\n", "  t::E[one]: Pure { " + OVER_P + "'one:' + $src.name }\n"
                + "  *t::E[two]: Pure { " + OVER_P + "'two:' + $src.name }\n");
        for (String query : List.of("t::T.all()->project(~[id: x|$x.e.id])",
                "t::T.all()->graphFetch(#{t::T{e{id}}}#)->serialize(#{t::T{e{id}}}#)")) {
            String refusal = assertThrows(RuntimeException.class, () -> rows(model, query)).getMessage();
            assertTrue(refusal.contains("property 'e' of class 't::T' is not mapped"), refusal);
        }
    }
}
