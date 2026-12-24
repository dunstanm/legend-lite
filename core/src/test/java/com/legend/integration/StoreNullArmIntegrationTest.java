package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.Lean;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The store's {@code sqlNull()} chosen by a mapped {@code case} or {@code if}: absent there, as any absent value is.
 *  The answers are legend-engine 4.145.0's. */
class StoreNullArmIntegrationTest extends AbstractDatabaseTest {

    private static final String MODEL = """
            Enum t::Kind { X, Y }
            Class t::R { id: Integer[1]; n: Integer[0..1]; nThen: Integer[0..1]; s: String[0..1]; sThen: String[0..1];
              d: StrictDate[0..1]; f: Float[0..1]; nested: Integer[0..1]; many: Integer[0..1]; iff: Integer[0..1];
              first: Integer[0..1]; none: String[0..1]; k: String[0..1];
              kind: t::Kind[0..1]; }
            ###Relational
            Database t::DB ( Table T ( ID INTEGER PRIMARY KEY, K VARCHAR(20), N INTEGER, D DATE ) )
            ###Mapping
            Mapping t::M (
              *t::R: Relational { ~mainTable [t::DB]T
                id: [t::DB]T.ID,
                n: case(equal([t::DB]T.K, 'A'), [t::DB]T.N, sqlNull()),
                nThen: case(equal([t::DB]T.K, 'A'), sqlNull(), [t::DB]T.N),
                s: case(equal([t::DB]T.K, 'A'), 'yes', sqlNull()),
                sThen: case(equal([t::DB]T.K, 'A'), sqlNull(), 'no'),
                d: case(equal([t::DB]T.K, 'A'), [t::DB]T.D, sqlNull()),
                f: case(equal([t::DB]T.K, 'A'), 1.5, sqlNull()),
                nested: case(equal([t::DB]T.K, 'A'), 1, case(equal([t::DB]T.K, 'B'), 2, sqlNull())),
                many: case(equal([t::DB]T.K, 'A'), 1, equal([t::DB]T.K, 'B'), sqlNull(), 3),
                iff: if(equal([t::DB]T.K, 'A'), 1, sqlNull()),
                first: coalesce(case(equal([t::DB]T.K, 'A'), 1, sqlNull()), 9),
                none: sqlNull(),
                k: [t::DB]T.K,
                kind: EnumerationMapping KM: case(equal([t::DB]T.K, 'A'), 'a', sqlNull()) }
              t::Kind: EnumerationMapping KM { X: ['a'], Y: ['b'] }
            )
            ###Connection
            RelationalDatabaseConnection t::C { store: t::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ c: t::C ] ]; }
            """;

    @BeforeEach
    void setUp() {
        connection = backend().openSession();
        try (Fixture f = Fixture.on(connection)) {
            f.seed(com.legend.Compiler.parseModel(MODEL).elements(), Map.of("T", List.of(
                    List.of("1", "A", "10", "2024-01-02"), List.of("2", "B", "20", "2024-01-03"),
                    Arrays.asList("3", "C", null, null), Arrays.asList("4", null, "5", "2024-01-05"))));
        }
    }

    @AfterEach
    void tearDown() {
        if (connection != null && !Sessions.closed(connection)) {
            connection.close();
        }
    }

    private String rows(String query) {
        return Lean.run(MODEL, query, "t::RT", connection).rows().toString();
    }

    /** The property on each of the four rows, and whether it is absent there. */
    private String read(String property) {
        return rows("t::R.all()->project(~[id: x|$x.id, v: x|$x." + property + ", e: x|$x." + property
                + "->isEmpty()])->sort(~id->ascending())->select(~[v, e])");
    }

    private static final String FIRST_ROW_ONLY = "[[%s, false], [null, true], [null, true], [null, true]]";

    @Test
    void theLastArm() {
        assertEquals(FIRST_ROW_ONLY.formatted("10"), read("n"));
        assertEquals(FIRST_ROW_ONLY.formatted("yes"), read("s"));
        assertEquals(FIRST_ROW_ONLY.formatted("2024-01-02"), read("d"));
        assertEquals(FIRST_ROW_ONLY.formatted("1.5"), read("f"));
        assertEquals(FIRST_ROW_ONLY.formatted("1"), read("iff"));
        assertEquals(FIRST_ROW_ONLY.formatted("X"), read("kind"));
    }

    @Test
    void theFirstArm_andAnArmAmongSeveral() {
        assertEquals("[[null, true], [20, false], [null, true], [5, false]]", read("nThen"));
        assertEquals("[[null, true], [no, false], [no, false], [no, false]]", read("sThen"));
        assertEquals("[[1, false], [2, false], [null, true], [null, true]]", read("nested"));
        assertEquals("[[1, false], [null, true], [3, false], [3, false]]", read("many"));
    }

    @Test
    void underCoalesce_andAlone() {
        assertEquals("[[1, false], [9, false], [9, false], [9, false]]", read("first"));
        assertEquals("[[null, true], [null, true], [null, true], [null, true]]", read("none"));
    }

    @Test
    void filteredSortedAndGrouped() {
        assertEquals("[[2], [3], [4]]", rows("t::R.all()->filter(x|$x.n->isEmpty())->project(~[id: x|$x.id])"
                + "->sort(~id->ascending())"));
        assertEquals("[[1]]", rows("t::R.all()->filter(x|$x.sThen->isEmpty())->project(~[id: x|$x.id])"));
        assertEquals("[[1]]", rows("t::R.all()->filter(x|$x.n == 10)->project(~[id: x|$x.id])"));
        assertEquals("[[2], [3], [4]]", rows("t::R.all()->filter(x|$x.n != 10)->project(~[id: x|$x.id])"
                + "->sort(~id->ascending())"));
        assertEquals("[[1, 1], [null, 3]]", rows("t::R.all()->project(~[id: x|$x.id, v: x|$x.iff])"
                + "->groupBy(~[v], ~[c: x|$x.id: y|$y->count()])->sort(~c->ascending())"));
    }

    /** A String its own CASE answers, compared with a String: by what the CASE answers, not by the column it reads. */
    @Test
    void aStringsCaseIsNotAnEnumerationsDecode() {
        assertEquals("[[1]]", rows("t::R.all()->filter(x|$x.s == 'yes')->project(~[id: x|$x.id])"));
        assertEquals("[]", rows("t::R.all()->filter(x|$x.s == 'A')->project(~[id: x|$x.id])"));
        assertEquals("[[1]]", rows("t::R.all()->filter(x|$x.kind == t::Kind.X)->project(~[id: x|$x.id])"));
        for (String[] each : new String[][] {{"yes", "[[1]]"}, {"A", "[]"}}) {
            assertEquals(each[1], rows("t::R.all()->filter(x|if($x.k == 'A', |'yes', |[]) == '" + each[0]
                    + "')->project(~[id: x|$x.id])"), each[0]);
        }
    }
}
