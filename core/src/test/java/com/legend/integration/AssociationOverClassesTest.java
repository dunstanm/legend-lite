// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.error.MappingResolutionException;
import com.legend.exec.Sessions;
import com.legend.json.Json;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * AN ASSOCIATION WHOSE CONDITION IS PURE pairs the objects its condition holds of, however each class is mapped: a
 * model join, and a cross-store association for the sets its lines name. Every mapping here is asked for both ends, in
 * the four ways a query can: the end read, filtered on, counted, and fetched as a tree.
 */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class AssociationOverClassesTest {

    private static final String ASSOCIATION =
            "m::A: ModelJoin { {firm: m::F[1], staff: m::P[1] | $staff.fk == $firm.id} }";

    private static final String PEOPLE = """
            *m::P[p1]: Relational { ~mainTable [m::DB] P1  n: [m::DB] P1.N1, fk: [m::DB] P1.K1 }
            """;

    private static final String FIRMS = """
            *m::F[f1]: Relational { ~mainTable [m::DB] F1  n: [m::DB] F1.N1, id: [m::DB] F1.K1 }
            """;

    private static final String MODEL = """
            ###Pure
            Class m::P { n: String[1]; fk: Integer[0..1]; area: Integer[0..1]; }
            Class m::F { n: String[1]; id: Integer[0..1]; area: Integer[0..1]; next() { $this.id->toOne() + 10 }: Integer[1]; }
            Class m::Big extends m::F { }
            Class m::Z { n: String[1]; area: Integer[1]; code: Integer[1]; }
            Class m::Row { n: String[1]; k: Integer[0..1]; }
            Association m::A { firm: m::F[0..1]; staff: m::P[*]; }
            Association m::FZ { zone: m::Z[0..1]; firms: m::F[*]; }
            Association m::PZ { home: m::Z[0..1]; people: m::P[*]; }
            function m::p1(): meta::pure::metamodel::relation::Relation<Any>[1] { #>{m::DB.P1}# }
            function m::f1(): meta::pure::metamodel::relation::Relation<Any>[1] { #>{m::DB.F1}# }
            function m::f2(): meta::pure::metamodel::relation::Relation<Any>[1] { #>{m::DB.F2}# }
            ###Relational
            Database m::DB
            (
              Table P1 (ID INTEGER PRIMARY KEY, N1 VARCHAR(10), K1 INTEGER, Z1 INTEGER)
              Table P2 (ID INTEGER PRIMARY KEY, N2 VARCHAR(10), K2 INTEGER, Z2 INTEGER)
              Table F1 (ID INTEGER PRIMARY KEY, N1 VARCHAR(10), K1 INTEGER, Z1 INTEGER)
              Table F2 (ID INTEGER PRIMARY KEY, N2 VARCHAR(10), K2 INTEGER, Z2 INTEGER)
              Table F3 (ID INTEGER PRIMARY KEY, N3 VARCHAR(10), K1 INTEGER)
              Table ZONE (ID INTEGER PRIMARY KEY, NAME VARCHAR(10), CODE INTEGER)
            )
            ###Mapping
            Mapping m::M
            (
              *m::P[p1]: Relational { ~mainTable [m::DB] P1  n: [m::DB] P1.N1, fk: [m::DB] P1.K1 }
              *m::F[f1]: Relational { ~mainTable [m::DB] F1  n: [m::DB] F1.N1, id: [m::DB] F1.K1 }
              m::A: ModelJoin { {firm: m::F[1], staff: m::P[1] | $staff.fk == $firm.id} }
            )
            ###Connection
            RelationalDatabaseConnection m::Conn { store: m::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime m::RT { mappings: [m::M]; connections: [ m::DB: [ c: m::Conn ] ]; }
            """;

    /** What each table's rows are named: a name says its table and its row. */
    private static final Map<String, List<String>> ROWS = Map.of(
            "P1", List.of("P1a", "P1b", "P1c", "P1d", "P1e"), "P2", List.of("P2a", "P2b"),
            "F1", List.of("F1a", "F1b", "F1c", "F1d"), "F2", List.of("F2a", "F2b"), "F3", List.of("F3a", "F3b"));

    private Sessions.Session c;

    @BeforeEach
    void rows() throws Exception {
        c = LaneFloor.backend().openSession();
        try (Fixture st = Fixture.on(c)) {
            st.execute("CREATE TABLE P1 (ID INTEGER PRIMARY KEY, N1 VARCHAR(10), K1 INTEGER, Z1 INTEGER)");
            st.execute("INSERT INTO P1 VALUES (1, 'P1a', 10, 1), (2, 'P1b', 20, 2), (3, 'P1c', 20, 2),"
                    + " (4, 'P1d', 99, 9), (5, 'P1e', NULL, NULL)");
            st.execute("CREATE TABLE P2 (ID INTEGER PRIMARY KEY, N2 VARCHAR(10), K2 INTEGER, Z2 INTEGER)");
            st.execute("INSERT INTO P2 VALUES (1, 'P2a', 11, 1), (2, 'P2b', 20, 2)");
            st.execute("CREATE TABLE F1 (ID INTEGER PRIMARY KEY, N1 VARCHAR(10), K1 INTEGER, Z1 INTEGER)");
            st.execute("INSERT INTO F1 VALUES (1, 'F1a', 10, 1), (2, 'F1b', 20, 2), (3, 'F1c', 30, 3),"
                    + " (4, 'F1d', NULL, NULL)");
            st.execute("CREATE TABLE F2 (ID INTEGER PRIMARY KEY, N2 VARCHAR(10), K2 INTEGER, Z2 INTEGER)");
            st.execute("INSERT INTO F2 VALUES (1, 'F2a', 11, 1), (2, 'F2b', 99, 9)");
            st.execute("CREATE TABLE F3 (ID INTEGER PRIMARY KEY, N3 VARCHAR(10), K1 INTEGER)");
            st.execute("INSERT INTO F3 VALUES (1, 'F3a', 10), (2, 'F3b', 40)");
            st.execute("CREATE TABLE ZONE (ID INTEGER PRIMARY KEY, NAME VARCHAR(10), CODE INTEGER)");
            st.execute("INSERT INTO ZONE VALUES (1, 'Z1', 10), (2, 'Z2', 20), (3, 'Z3', 77)");
        }
    }

    @AfterEach
    void close() {
        c.close();
    }

    @Test
    void ofTwoTablesTheRowsWhoseKeysAreEqual() throws Exception {
        List<String> pairs = List.of("P1a F1a", "P1b F1b", "P1c F1b");
        pairs("", "P1", "F1", pairs);
        pairs(crossStore("fk", "id", "p1 f1"), "P1", "F1", pairs);
        pairs("m::A: ModelJoin { {firm, staff | $staff.fk->in([10, 20]) && $firm.id == $staff.fk && ($firm.id > 10)} }",
                "P1", "F1", List.of("P1b F1b", "P1c F1b"));
        pairs("m::A: ModelJoin { {firm: m::F[1], staff: m::P[1] | $firm.next() == $staff.fk} }", "P1", "F1",
                List.of("P1b F1a", "P1c F1a"));
    }

    /** The sets of a class read one property from columns of their own names. */
    @Test
    void ofASetTheColumnsItMapsThePropertyTo() throws Exception {
        String second = "*m::F[f2]: Relational { ~mainTable [m::DB] F2  n: [m::DB] F2.N2, id: [m::DB] F2.K2 }\n";
        String both = PEOPLE + FIRMS.replace("*", "") + second;
        pairs(both + ASSOCIATION, "P1", "F2", List.of("P1d F2b"));
        String union = both.replace("*m::F", "m::F") + union("m::F", "f1", "f2");
        List<String> pairs = List.of("P1a F1a", "P1b F1b", "P1c F1b", "P1d F2b");
        pairs(union + ASSOCIATION, "P1", "F1 F2", pairs);
        pairs(union + crossStore("fk", "id", "p1 f1", "p1 f2"), "P1", "F1 F2", pairs);
        String owners = PEOPLE.replace("*", "")
                + "m::P[p2]: Relational { ~mainTable [m::DB] P2  n: [m::DB] P2.N2, fk: [m::DB] P2.K2 }\n"
                + union("m::P", "p1", "p2");
        pairs(owners + FIRMS + ASSOCIATION, "P1 P2", "F1", List.of("P1a F1a", "P1b F1b", "P1c F1b", "P2b F1b"));
        pairs(owners + union.substring(PEOPLE.length()) + ASSOCIATION, "P1 P2", "F1 F2",
                List.of("P1a F1a", "P1b F1b", "P1c F1b", "P1d F2b", "P2a F2a", "P2b F1b"));
    }

    /** An object of a set that no line of a cross-store association names goes with none. */
    @Test
    void ofAUnionTheSetsTheLinesName() throws Exception {
        String union = PEOPLE + FIRMS.replace("*", "") + """
                m::F[f2]: Relational { ~mainTable [m::DB] F2  n: [m::DB] F2.N2, id: [m::DB] F2.K2 }
                m::F[f3]: Relational { ~mainTable [m::DB] F3  n: [m::DB] F3.N3, id: [m::DB] F3.K1 }
                """;
        List<String> pairs = List.of("P1a F1a", "P1b F1b", "P1c F1b");
        pairs(union + union("m::F", "f1", "f2") + crossStore("fk", "id", "p1 f1"), "P1", "F1 F2", pairs);
        pairs(union + union("m::F", "f1", "f3") + crossStore("fk", "id", "p1 f1"), "P1", "F1 F3", pairs);
    }

    @Test
    void ofAClassMappedFromAnotherWhatItsLinesGive() throws Exception {
        pairs(PEOPLE + """
                *m::Row[r]: Relational { ~mainTable [m::DB] F1  n: [m::DB] F1.N1, k: [m::DB] F1.K1 }
                *m::F[f]: Pure { ~src m::Row  n: $src.n, id: $src.k }
                """ + ASSOCIATION, "P1", "F1", List.of("P1a F1a", "P1b F1b", "P1c F1b"));
    }

    /** A property that a set maps for itself alone is one of its objects' for the condition. */
    @Test
    void ofASetsOwnPropertyWhatItMapsItTo() throws Exception {
        String functions = """
                *m::P[p1]: Relation { ~func m::p1():Relation<Any>[1] n: N1, +k: Integer[0..1]: K1 }
                m::F[f1]: Relation { ~func m::f1():Relation<Any>[1] n: N1, +k: Integer[0..1]: K1 }
                m::F[f2]: Relation { ~func m::f2():Relation<Any>[1] n: N2, +k: Integer[0..1]: K2 }
                """;
        List<String> pairs = List.of("P1a F1a", "P1b F1b", "P1c F1b");
        String join = "m::A: ModelJoin { {firm: m::F[1], staff: m::P[1] | $staff.k == $firm.k} }";
        pairs(functions.replace("m::F[f1]", "*m::F[f1]") + join, "P1", "F1", pairs);
        pairs(functions + union("m::F", "f1", "f2") + join, "P1", "F1 F2",
                List.of("P1a F1a", "P1b F1b", "P1c F1b", "P1d F2b"));
        pairs(functions + union("m::F", "f1", "f2") + crossStore("k", "k", "p1 f1"), "P1", "F1 F2", pairs);
        pairs((PEOPLE + FIRMS).replace("fk:", "+k: Integer[0..1]:").replace("id:", "+k: Integer[0..1]:")
                + "m::A: ModelJoin { {firm: m::F[1], staff: m::P[1] | $staff.k == $firm.k && ($firm.k > 10)} }",
                "P1", "F1", List.of("P1b F1b", "P1c F1b"));
    }

    /** A condition that reads on through an end of its own is answered on either side of it. */
    @Test
    void ofWhatIsReadThroughAnotherAssociation() throws Exception {
        String zones = (PEOPLE + FIRMS).replace("fk: [m::DB] P1.K1", "fk: [m::DB] P1.K1, area: [m::DB] P1.Z1")
                .replace("id: [m::DB] F1.K1", "id: [m::DB] F1.K1, area: [m::DB] F1.Z1") + """
                *m::Z[z]: Relational { ~mainTable [m::DB] ZONE  n: [m::DB] ZONE.NAME, area: [m::DB] ZONE.ID, code: [m::DB] ZONE.CODE }
                m::FZ: ModelJoin { {zone: m::Z[1], firms: m::F[1] | $firms.area == $zone.area} }
                m::PZ: ModelJoin { {home: m::Z[1], people: m::P[1] | $people.area == $home.area} }
                """;
        List<String> pairs = List.of("P1a F1a", "P1b F1b", "P1c F1b");
        for (String condition : List.of("$staff.fk == $firm.zone.code", "$staff.home.code == $firm.id",
                "$staff.home.code == $firm.zone.code")) {
            String mapping = zones + "m::A: ModelJoin { {firm: m::F[1], staff: m::P[1] | " + condition + "} }";
            assertEquals(read("P1", pairs, true), asked(mapping, "m::P.all()->project(~[n: x|$x.n, to: x|$x.firm.n])",
                    AssociationOverClassesTest::cells), condition);
            assertEquals(read("F1", pairs, false), asked(mapping,
                    "m::F.all()->project(~[n: x|$x.n, to: x|$x.staff.n])", AssociationOverClassesTest::cells), condition);
            assertEquals(fetched("P1", pairs, true), asked(mapping, fetch("m::P", "firm"), row -> tree(row, "firm")),
                    condition);
            assertEquals(fetched("F1", pairs, false), asked(mapping, fetch("m::F", "staff"), row -> tree(row, "staff")),
                    condition);
        }
    }

    @Test
    void aLineOfASetThatIsNotTheEndsIsRefusedByName() {
        String big = "*m::Big[big]: Relational { ~mainTable [m::DB] F2  n: [m::DB] F2.N2, id: [m::DB] F2.K2 }\n";
        String refused = String.valueOf(assertThrows(MappingResolutionException.class, () -> asked(
                PEOPLE + FIRMS + big + crossStore("fk", "id", "p1 big"), "m::P.all()->project(~[to: x|$x.firm.n])",
                AssociationOverClassesTest::cells)).getMessage());
        assertTrue(refused.contains("names the set 'big' for its end of class 'm::F', which is no set of that class"),
                refused);
    }

    // ---- what a mapping is asked, and what the pairs say of it --------------------------------------------------

    private static String union(String cls, String... sets) {
        return "*" + cls + "[u" + cls.substring(3) + "]: Operation { meta::pure::router::operations::"
                + "union_OperationSetImplementation_1__SetImplementation_MANY_(" + String.join(", ", sets) + ") }\n";
    }

    /** The lines of a cross-store association between each two {@code sets}, a person's and a firm's. */
    private static String crossStore(String ofPerson, String ofFirm, String... sets) {
        List<String> lines = new ArrayList<>();
        for (String two : sets) {
            String[] set = two.split(" ");
            lines.add("firm[" + set[0] + ", " + set[1] + "]: $this." + ofPerson + " == $that." + ofFirm);
            lines.add("staff[" + set[1] + ", " + set[0] + "]: $this." + ofFirm + " == $that." + ofPerson);
        }
        return "m::A: XStore { " + String.join(", ", lines) + " }";
    }

    /** That {@code mapping}, over the {@code people} and the {@code firms} of these tables, gives {@code pairs}: each a
     *  person and a firm. */
    private void pairs(String mapping, String people, String firms, List<String> pairs) throws Exception {
        for (boolean ofPeople : List.of(true, false)) {
            String cls = ofPeople ? "m::P" : "m::F";
            String end = ofPeople ? "firm" : "staff";
            String tables = ofPeople ? people : firms;
            String all = cls + ".all()";
            List<String> with = names(tables).stream().filter(n -> !of(n, pairs, ofPeople).isEmpty()).toList();
            assertEquals(read(tables, pairs, ofPeople), asked(mapping,
                    all + "->project(~[n: x|$x.n, to: x|$x." + end + ".n])", AssociationOverClassesTest::cells), mapping);
            assertEquals(new ArrayList<>(with), asked(mapping, all + "->filter(x|$x." + end
                    + "->exists(y|$y.n != ''))->project(~[n: x|$x.n])", AssociationOverClassesTest::cells), mapping);
            assertEquals(names(tables).stream().map(n -> n + " " + of(n, pairs, ofPeople).size()).toList(), asked(mapping,
                    all + "->project(~[n: x|$x.n, to: x|$x." + end + "->count()])", AssociationOverClassesTest::cells),
                    mapping);
            assertEquals(fetched(tables, pairs, ofPeople), asked(mapping, fetch(cls, end), row -> tree(row, end)),
                    mapping);
        }
    }

    private static List<String> names(String tables) {
        return List.of(tables.split(" ")).stream().flatMap(table -> ROWS.get(table).stream()).toList();
    }

    private static List<String> of(String name, List<String> pairs, boolean person) {
        return pairs.stream().map(pair -> pair.split(" ")).filter(pair -> pair[person ? 0 : 1].equals(name))
                .map(pair -> pair[person ? 1 : 0]).toList();
    }

    /** Each object beside each one it goes with, once with none where there is none. */
    private static List<String> read(String tables, List<String> pairs, boolean ofPeople) {
        return names(tables).stream().flatMap(n -> of(n, pairs, ofPeople).isEmpty() ? java.util.stream.Stream.of(
                n + " null") : of(n, pairs, ofPeople).stream().map(to -> n + " " + to)).toList();
    }

    private static List<String> fetched(String tables, List<String> pairs, boolean ofPeople) {
        return names(tables).stream().map(n -> n + " " + of(n, pairs, ofPeople)).toList();
    }

    private static String fetch(String cls, String end) {
        String tree = "#{" + cls + "{n, " + end + "{n}}}#";
        return cls + ".all()->graphFetch(" + tree + ")->serialize(" + tree + ")";
    }

    /** What {@code query} answers over {@code mapping}, the model's own where it is empty, each row as {@code said}. */
    private List<String> asked(String mapping, String query, Function<List<Object>, String> said) throws Exception {
        String own = PEOPLE.strip() + "\n  " + FIRMS.strip() + "\n  " + ASSOCIATION;
        assertTrue(MODEL.contains(own));
        String model = mapping.isEmpty() ? MODEL : MODEL.replace(mapping.startsWith("m::A") ? ASSOCIATION : own, mapping);
        return new ArrayList<>(new TreeSet<>(Lean.run(model, "|" + query, "m::RT", c).rows().stream().map(said).toList()));
    }

    private static String cells(List<Object> row) {
        return String.join(" ", row.stream().map(String::valueOf).toList());
    }

    private static String tree(List<Object> row, String end) {
        Json.Obj object = Json.parseObject(String.valueOf(row.get(0)));
        Json.Node to = object.fields().get(end);
        List<Json.Node> each = to instanceof Json.Arr many ? many.items() : to instanceof Json.Obj ? List.of(to) : List.of();
        return object.getString("n") + " " + new TreeSet<>(each.stream().map(o -> ((Json.Obj) o).getString("n")).toList());
    }
}
