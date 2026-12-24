package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testing.LaneFloor;

import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A model-to-model mapping whose source class a runtime's {@code JsonModelConnection} gives, with no database table:
 * the data is the runtime's own JSON.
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

    @Test
    @DisplayName("two runtimes that bind one mapping each read their own JSON, the source class itself too")
    void eachRuntimeReadsItsOwnJson() {
        String model = CLASSES + BASE + runtime("One", "m::Base") + runtime("Two", "m::Base");
        assertEquals("[{\"fullName\":\"One X\",\"age\":30}]", people(model, "m::One"));
        assertEquals("[{\"fullName\":\"Two X\",\"age\":30}]", people(model, "m::Two"));
        assertEquals(List.of(List.of("One")), firstNames(model, "m::One"));
        assertEquals(List.of(List.of("Two")), firstNames(model, "m::Two"));
    }

    @Test
    @DisplayName("a runtime may bind a mapping, and another one that includes it")
    void aMappingAndOneThatIncludesItAreEachBound() {
        String model = CLASSES + BASE + "Mapping m::Top ( include mapping m::Base )\n"
                + runtime("One", "m::Base") + runtime("Two", "m::Top");
        assertEquals("[{\"fullName\":\"One X\",\"age\":30}]", people(model, "m::One"));
        assertEquals("[{\"fullName\":\"Two X\",\"age\":30}]", people(model, "m::Two"));
        assertEquals(List.of(List.of("Two")), firstNames(model, "m::Two"));
    }

    @Test
    @DisplayName("a set of the source class answers a query of that class; the set that names it as its source reads the"
            + " JSON")
    void aSetOfTheSourceClassIsReadOnlyWhereItIsAskedFor() {
        for (String mappings : List.of(
                // the mapping's own, and an included mapping's
                "Mapping m::Uses (" + SOURCE_SET + PERSON_SET + ")\n",
                "Mapping m::Source (" + SOURCE_SET + ")\nMapping m::Uses ( include mapping m::Source" + PERSON_SET
                        + ")\n")) {
            String model = CLASSES + "###Mapping\n" + mappings + runtime("One", "m::Uses");
            assertEquals("[{\"fullName\":\"One X\",\"age\":30}]", people(model, "m::One"), mappings);
            assertEquals(List.of(List.of("mapped One")), firstNames(model, "m::One"), mappings);
        }
    }

    @Test
    @DisplayName("a transform reads through an object nested in the JSON, absent or not")
    void aTransformReadsThroughANestedObject() {
        String model = CLASSES + """
                Class m::Address { street: String[1]; }
                Class m::Firm { name: String[1]; address: m::Address[0..1]; }
                Class m::Order { id: Integer[1]; firm: m::Firm[0..1]; }
                Class m::Line { id: Integer[1]; firm: String[0..1]; street: String[0..1]; }
                ###Mapping
                Mapping m::Lines ( m::Line: Pure { ~src m::Order
                  id: $src.id, firm: $src.firm.name, street: $src.firm.address.street } )
                """ + runtime("R", "m::Lines", "m::Order", "[{\"id\":1,\"firm\":{\"name\":\"F\",\"address\":"
                + "{\"street\":\"S\"}}},{\"id\":2,\"firm\":{\"name\":\"G\"}},{\"id\":3}]");
        assertEquals(List.of(java.util.Arrays.asList(1L, "F", "S"), java.util.Arrays.asList(2L, "G", null),
                java.util.Arrays.asList(3L, null, null)), Lean.run(model,
                "m::Line.all()->project(~[id: x|$x.id, firm: x|$x.firm, street: x|$x.street])", "m::R", connection)
                .rows());
    }

    private static final String CLASSES = """
            ###Pure
            Class m::RawPerson { firstName: String[1]; lastName: String[1]; age: Integer[1]; }
            Class m::Person { fullName: String[1]; age: Integer[1]; }
            """;

    private static final String SOURCE_SET = """
             m::RawPerson: Pure { ~src m::RawPerson
              firstName: 'mapped ' + $src.firstName, lastName: $src.lastName, age: $src.age }
            """;

    private static final String PERSON_SET = """
             m::Person: Pure { ~src m::RawPerson
              fullName: $src.firstName + ' ' + $src.lastName, age: $src.age }
            """;

    private static final String BASE = "###Mapping\nMapping m::Base (" + PERSON_SET + ")\n";

    /** The runtime {@code m::<name>}, which gives one person whose first name is its own name. */
    private static String runtime(String name, String mapping) {
        return runtime(name, mapping, "m::RawPerson",
                "[{\"firstName\":\"" + name + "\",\"lastName\":\"X\",\"age\":30}]");
    }

    private static String runtime(String name, String mapping, String sourceClass, String json) {
        return """
                ###Relational
                Database m::%1$sDb ()
                ###Connection
                RelationalDatabaseConnection m::%1$sConnection
                { store: m::%1$sDb; type: DuckDB; specification: DuckDB { }; auth: Test; }
                ###Runtime
                Runtime m::%1$s { mappings: [ %2$s ]; connections: [ m::%1$sDb: [ env: m::%1$sConnection ],
                  ModelStore: [ json: #{ JsonModelConnection { class: %3$s; url: 'data:application/json,%4$s'; } }# ] ]; }
                """.formatted(name, mapping, sourceClass, json);
    }

    private String people(String model, String runtime) {
        return Lean.run(model, "m::Person.all()->graphFetch(#{m::Person{fullName, age}}#)"
                + "->serialize(#{m::Person{fullName, age}}#)", runtime, connection).json();
    }

    private java.util.List<java.util.List<Object>> firstNames(String model, String runtime) {
        return Lean.run(model, "m::RawPerson.all()->project(~[n: x|$x.firstName])", runtime, connection).rows();
    }
}
