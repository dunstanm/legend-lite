package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testing.LaneFloor;

import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for JSON-source M2M (Model-to-Model) transforms.
 *
 * These tests verify the FULL JSON→M2M execution path:
 *   JsonModelConnection → variantIdentity mapping → TypeChecker → PlanGenerator
 *   → inline JSON subquery in FROM → PlanExecutor (single SELECT) → result
 *
 * Unlike standard M2M tests (which have a relational mapping for the source class),
 * these tests have NO database tables at all — data comes from inline JSON via
 * {@code data:application/json,...} URIs in the runtime's JsonModelConnection.
 */
@DisplayName("JSON Source M2M Integration Tests")
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class JsonM2MIntegrationTest {

    private Sessions.Session connection;

    // ==================== Pure Model ====================

    /**
     * Pure model:
     * - RawPerson: JSON source class (no relational mapping)
     * - Person: M2M target with computed fullName
     * - PersonM2MMapping: maps Person ← RawPerson via property expressions
     * - Runtime with JsonModelConnection providing inline JSON data
     */
    private static final String PURE_MODEL = """
            ###Pure
            import model::*;
            import store::*;

            Class model::RawPerson
            {
                firstName: String[1];
                lastName:  String[1];
                age:       Integer[1];
            }

            Class model::Person
            {
                fullName: String[1];
                age:      Integer[1];
            }

            ###Mapping
            Mapping model::PersonM2MMapping
            (
                Person: Pure
                {
                    ~src RawPerson
                    fullName: $src.firstName + ' ' + $src.lastName,
                    age: $src.age
                }
            )

            ###Relational
            Database store::TestDb
            (
            )

            ###Connection
            RelationalDatabaseConnection store::TestConnection
            {
                type: DuckDB;
                specification: DuckDB { };
                auth: Test;
            }

            ###Runtime
            Runtime test::TestRuntime
            {
                mappings:
                [
                    model::PersonM2MMapping
                ];
                connections:
                [
                    store::TestDb:
                    [
                        env: store::TestConnection
                    ],
                    ModelStore:
                    [
                        json: #{
                            JsonModelConnection
                            {
                                class: model::RawPerson;
                                url: 'data:application/json,[{"firstName":"John","lastName":"Smith","age":30},{"firstName":"Jane","lastName":"Doe","age":25},{"firstName":"Bob","lastName":"Jones","age":45}]';
                            }
                        }#
                    ]
                ];
            }
            """;

    // ==================== Setup / Teardown ====================

    @BeforeEach
    void setUp() {
        // In-memory DuckDB — no test data to set up!
        // All data comes from JsonModelConnection.
        connection = LaneFloor.backend().openSession();
    }

    @AfterEach
    void tearDown() {
        if (connection != null) connection.close();
    }

    // ==================== Helper ====================

    private String executeGraphFetch(String pureQuery) {
        var result = Lean.run(PURE_MODEL, pureQuery, "test::TestRuntime", connection);
        assertEquals(com.legend.executionplan.ExecutionPlan.TdsResult.Shape.OBJECTS, result.shape(),
                "graphFetch/serialize answers OBJECTS, got: " + result.shape());
        return result.json();
    }

    private Lean.Result executeProject(String pureQuery) {
        return Lean.run(PURE_MODEL, pureQuery, "test::TestRuntime", connection);
    }

    // ==================== Tests ====================

    @Test
    @DisplayName("project: model::Person.all()->project(~[fullName, age])")
    void testProjectFromJson() {
        var result = executeProject("""
                model::Person.all()->project(~[fullName:x|$x.fullName, age:x|$x.age])
                """);
        assertEquals(3, result.rows().size(), "Should have 3 persons from JSON");

        var colNames = result.columns().stream()
                .map(Lean.Column::name).toList();
        assertTrue(colNames.contains("fullName"), "Should have fullName column");
        assertTrue(colNames.contains("age"), "Should have age column");

        // some row is John Smith's (no sort: not "the first", P3-11)
        assertTrue(result.rows().stream().anyMatch(r -> "John Smith".equals(r.get(colNames.indexOf("fullName")))),
                "a row with fullName John Smith: " + result.rows());
    }

    @Test
    @DisplayName("graphFetch: Person with fullName + age")
    void testGraphFetchFromJson() {
        String json = executeGraphFetch("""
                model::Person.all()
                    ->graphFetch(#{ Person { fullName, age } }#)
                    ->serialize(#{ Person { fullName, age } }#)
                """);
        assertTrue(json.contains("John Smith"), "Should contain 'John Smith', got: " + json);
        assertTrue(json.contains("Jane Doe"), "Should contain 'Jane Doe', got: " + json);
        assertTrue(json.contains("Bob Jones"), "Should contain 'Bob Jones', got: " + json);
        // Age should be present as number
        assertTrue(json.contains("30"), "Should contain age 30, got: " + json);
    }

    @Test
    @DisplayName("project with filter: model::Person.all()->filter(x|$x.age > 26)->project(...)")
    void testProjectWithFilter() {
        var result = executeProject("""
                model::Person.all()->filter(x|$x.age > 26)->project(~[fullName:x|$x.fullName])
                """);
        assertEquals(2, result.rows().size(), "Should have 2 persons with age > 26");
    }

    @Test
    @DisplayName("a runtime that names its JSON connection reads it as one it writes in place")
    void testNamedJsonConnection() {
        int at = PURE_MODEL.indexOf("json: #{");
        int end = PURE_MODEL.indexOf("}#", at);
        String island = PURE_MODEL.substring(at + "json: #{".length(), end);
        String named = PURE_MODEL.substring(0, at) + "json: test::Json" + PURE_MODEL.substring(end + "}#".length())
                + "\n###Connection\n" + island.replace("JsonModelConnection", "JsonModelConnection test::Json");
        String query = "model::Person.all()->filter(x|$x.age > 26)->project(~[fullName:x|$x.fullName])"
                + "->sort(~fullName->ascending())";
        assertEquals(java.util.List.of(java.util.List.of("Bob Jones"), java.util.List.of("John Smith")),
                Lean.run(named, query, "test::TestRuntime", connection).rows());
    }

    @Test
    @DisplayName("a query of the source class reads its own runtime's document, not another's over the same mapping")
    void testSourceClassReadsItsRuntimesDocument() {
        String beside = PURE_MODEL + """
                ###Connection
                JsonModelConnection test::Other { class: model::RawPerson; url: 'data:application/json,[{"firstName":"Olga","lastName":"Other","age":5}]'; }
                ###Runtime
                Runtime test::Beside
                {
                    mappings: [ model::PersonM2MMapping ];
                    connections: [ store::TestDb: [ env: store::TestConnection ], ModelStore: [ json: test::Other ] ];
                }
                """;
        String query = "model::RawPerson.all()->project(~[n:x|$x.firstName])->sort(~n->ascending())";
        assertEquals(java.util.List.of(java.util.List.of("Olga")), Lean.run(beside, query, "test::Beside", connection).rows());
        assertEquals(3, Lean.run(beside, query, "test::TestRuntime", connection).rows().size());
    }

    private String listed(String query) {
        String model = """
                ###Pure
                Class m::S { n: String[1]; words: String[*]; counts: Integer[*]; rates: Float[*]; days: StrictDate[*]; }
                Class m::P { n: String[1]; words: String[*]; rates: Float[*]; days: StrictDate[*]; size: Integer[1];
                             first: String[0..1]; joined: String[1]; total: Integer[1]; }
                ###Mapping
                Mapping m::M ( *m::P: Pure { ~src m::S n: $src.n, words: $src.words, rates: $src.rates, days: $src.days,
                  size: $src.words->size(), first: $src.words->first(), joined: $src.words->joinStrings(','),
                  total: $src.counts->sum() } )
                ###Relational
                Database m::DB ( )
                ###Connection
                RelationalDatabaseConnection m::C { store: m::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
                ###Runtime
                Runtime m::RT { mappings: [ m::M ]; connections: [ m::DB: [ env: m::C ], ModelStore: [ json: #{ JsonModelConnection { class: m::S;
                  url: 'data:application/json,[{"n":"a","words":["x","y"],"counts":[1,2],"rates":[1.5,2.0],"days":["2020-01-02"]},{"n":"b"},{"n":"c","words":"z","counts":7,"rates":3,"days":"2020-01-03"}]'; } }# ] ]; }
                """;
        return Lean.run(model, query, "m::RT", connection).json().replace(" ", "");
    }

    @Test
    @DisplayName("a source's list of plain values is read as its elements, an absent one as none, one written without its array as that one")
    void testListOfPlainValues() {
        String tree = "#{ m::P { n, words, rates, days, size, first, joined, total } }#";
        assertEquals("[{\"n\":\"a\",\"words\":[\"x\",\"y\"],\"rates\":[1.5,2.0],\"days\":[\"2020-01-02\"],\"size\":2,"
                + "\"first\":\"x\",\"joined\":\"x,y\",\"total\":3},"
                + "{\"n\":\"b\",\"words\":[],\"rates\":[],\"days\":[],\"size\":0,\"first\":null,\"joined\":\"\",\"total\":0},"
                + "{\"n\":\"c\",\"words\":[\"z\"],\"rates\":[3.0],\"days\":[\"2020-01-03\"],\"size\":1,\"first\":\"z\",\"joined\":\"z\",\"total\":7}]",
                listed("m::P.all()->graphFetch(" + tree + ")->serialize(" + tree + ")"));
    }

    private void assertFilters(String where, String names) {
        String tree = "#{ m::P { n } }#";
        assertEquals(names, listed("m::P.all()->filter(p|" + where + ")->graphFetch(" + tree + ")->serialize(" + tree
                + ")"), where);
    }

    @Test
    @DisplayName("a filter reads the elements of a list of plain values")
    void testFilterOverTheElementsOfAList() {
        assertFilters("$p.words->contains('y')", "[{\"n\":\"a\"}]");
        assertFilters("$p.words->exists(w|$w == 'z')", "[{\"n\":\"c\"}]");
    }

    @Test
    @DisplayName("a filter counts a list of plain values")
    void testFilterOverTheSizeOfAList() {
        assertFilters("$p.words->size() > 1", "[{\"n\":\"a\"}]");
        assertFilters("$p.words->isEmpty()", "[{\"n\":\"b\"}]");
    }
}
