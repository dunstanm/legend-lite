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

    @Test
    @DisplayName("a list of values in the JSON is a list, an empty, absent or null one the empty list")
    void aListOfValuesIsAList() {
        assertEquals("[{\"p\":[\"x\",\"yy\"]},{\"p\":[]},{\"p\":[]}]", mapped("String[*]", "$src.tags"));
        assertEquals("[{\"p\":[1,2]},{\"p\":[]},{\"p\":[]}]", mapped("Integer[*]", "$src.counts"));
        assertEquals("[{\"p\":[1.0,2.5]},{\"p\":[]},{\"p\":[]}]", mapped("Float[*]", "$src.prices"));
        assertEquals("[{\"p\":[true,false]},{\"p\":[]},{\"p\":[]}]", mapped("Boolean[*]", "$src.flags"));
        assertEquals("[{\"p\":[\"2020-01-02\"]},{\"p\":[]},{\"p\":[]}]", mapped("StrictDate[*]", "$src.days"));
        assertEquals("[{\"p\":[\"RED\",\"BLUE\"]},{\"p\":[]},{\"p\":[]}]", mapped("m::Color[*]", "$src.colors"));
        assertEquals("[{\"p\":[\"m\"]},{\"p\":[]},{\"p\":[]}]", mapped("String[*]", "$src.main.tags"));
    }

    @Test
    @DisplayName("a list of the JSON is asked and transformed like any other")
    void aListIsAskedLikeAnyOther() {
        assertEquals("[{\"p\":2},{\"p\":0},{\"p\":0}]", mapped("Integer[1]", "$src.tags->size()"));
        assertEquals("[{\"p\":false},{\"p\":true},{\"p\":true}]", mapped("Boolean[1]", "$src.tags->isEmpty()"));
        assertEquals("[{\"p\":true},{\"p\":false},{\"p\":false}]", mapped("Boolean[1]", "$src.tags->contains('x')"));
        assertEquals("[{\"p\":\"x\"},{\"p\":null},{\"p\":null}]", mapped("String[0..1]", "$src.tags->first()"));
        assertEquals("[{\"p\":2},{\"p\":null},{\"p\":null}]", mapped("Integer[0..1]", "$src.counts->max()"));
        assertEquals("[{\"p\":[2,3]},{\"p\":[]},{\"p\":[]}]", mapped("Integer[*]", "$src.counts->map(n|$n + 1)"));
        assertEquals("[{\"p\":[\"x\",\"yy\",\"a\"]},{\"p\":[\"b\"]},{\"p\":[\"c\"]}]",
                mapped("String[*]", "$src.tags->concatenate($src.key)"));
        assertEquals("[{\"p\":[2020]},{\"p\":[]},{\"p\":[]}]", mapped("Integer[*]", "$src.days->map(d|$d->year())"));
    }

    @Test
    @DisplayName("a property read through a list of objects is every object's, one without it giving none")
    void aPropertyIsReadThroughAListOfObjects() {
        // inherited, optional, a list itself, and below an optional object
        assertEquals("[{\"p\":[\"F\",\"G\"]},{\"p\":[]},{\"p\":[]}]", mapped("String[*]", "$src.firms.code"));
        assertEquals("[{\"p\":[\"f\"]},{\"p\":[]},{\"p\":[]}]", mapped("String[*]", "$src.firms.nick"));
        assertEquals("[{\"p\":[\"m\",\"n\",\"n\"]},{\"p\":[]},{\"p\":[]}]", mapped("String[*]", "$src.firms.tags"));
        assertEquals("[{\"p\":[\"Paris\"]},{\"p\":[]},{\"p\":[]}]", mapped("String[*]", "$src.firms.address.city"));
        assertEquals("[{\"p\":[\"1\",\"2\"]},{\"p\":[]},{\"p\":[]}]",
                mapped("String[*]", "$src.firms.address.lines"));
        assertEquals("[{\"p\":3},{\"p\":0},{\"p\":0}]", mapped("Integer[1]", "$src.firms.size->sum()"));
        assertEquals("[{\"p\":[\"m\",\"n\"]},{\"p\":[]},{\"p\":[]}]",
                mapped("String[*]", "$src.firms.tags->distinct()"));
    }

    @Test
    @DisplayName("whether the JSON gives an object, or a list of them, is asked of its document")
    void whetherThereAreObjects() {
        assertEquals("[{\"p\":false},{\"p\":true},{\"p\":true}]", mapped("Boolean[1]", "$src.firms->isEmpty()"));
        assertEquals("[{\"p\":true},{\"p\":false},{\"p\":false}]", mapped("Boolean[1]", "$src.firms->isNotEmpty()"));
        assertEquals("[{\"p\":true},{\"p\":true},{\"p\":true}]", mapped("Boolean[1]", "$src.main->isNotEmpty()"));
        assertEquals("[{\"p\":\"M\"},{\"p\":\"N\"},{\"p\":\"O\"}]", mapped("String[1]", "$src.main.code"));
    }

    @Test
    @DisplayName("one value in the JSON where the class declares a list is the list of it")
    void oneValueOfAListIsAListOfOne() {
        String one = "[{\"key\":\"a\",\"tags\":\"x\",\"counts\":1,\"days\":\"2020-01-02\","
                + "\"main\":{\"code\":\"M\",\"size\":1},\"firms\":{\"code\":\"F\",\"size\":3,\"tags\":\"m\"}}]";
        assertEquals("[{\"p\":[\"x\"]}]", mapped("String[*]", "$src.tags", one));
        assertEquals("[{\"p\":\"x\"}]", mapped("String[1]", "$src.tags->toOne()", one));
        assertEquals("[{\"p\":2}]", mapped("Integer[1]", "$src.tags->concatenate('y')->size()", one));
        assertEquals("[{\"p\":[2]}]", mapped("Integer[*]", "$src.counts->map(n|$n + 1)", one));
        assertEquals("[{\"p\":[\"2020-01-02\"]}]", mapped("StrictDate[*]", "$src.days", one));
        assertEquals("[{\"p\":false}]", mapped("Boolean[1]", "$src.firms->isEmpty()", one));
        assertEquals("[{\"p\":[\"F\"]}]", mapped("String[*]", "$src.firms.code", one));
        assertEquals("[{\"p\":[\"m\"]}]", mapped("String[*]", "$src.firms.tags", one));
    }

    @Test
    @DisplayName("a query filters on a list of the JSON")
    void aQueryFiltersOnAList() {
        String model = orders("String[*]", "$src.tags", ORDERS);
        for (String kept : List.of("$x.p->size() == 2", "$x.p->isNotEmpty()", "$x.p->contains('yy')",
                "$x.p->exists(t|$t == 'x')")) {
            assertEquals("[{\"p\":[\"x\",\"yy\"]}]", Lean.run(model, "m::Out.all()->filter(x|" + kept
                    + ")->graphFetch(#{m::Out{p}}#)->serialize(#{m::Out{p}}#)", "m::R", connection).json(), kept);
        }
    }

    @Test
    @DisplayName("a list of objects as a value, and an association's end read through one, are refused by name")
    void aListOfObjectsAsAValueIsRefused() {
        assertEquals("The type m::Firm is not supported yet!", assertThrows(com.legend.error.ModelException.class,
                () -> mapped("Integer[1]", "$src.firms->size()")).getMessage());
        assertEquals("'staff' of 'm::Firm', an association's end, read through a list of a JSON document is not"
                + " supported yet", assertThrows(com.legend.error.NotImplementedException.class,
                () -> mapped("String[*]", "$src.firms.staff.name")).getMessage());
    }

    private static final String ORDERS = """
            [{"key":"a","tags":["x","yy"],"counts":[1,2],"prices":[1,2.5],"flags":[true,false],"days":["2020-01-02"],
            "colors":["RED","BLUE"],"main":{"code":"M","size":1,"tags":["m"]},
            "firms":[{"code":"F","nick":"f","size":1,"tags":["m","n"],"address":{"city":"Paris","lines":["1","2"]}},
            {"code":"G","size":2,"tags":["n"]}]},
            {"key":"b","tags":[],"counts":[],"prices":[],"flags":[],"days":[],"colors":[],
            "main":{"code":"N","size":1,"tags":[]},"firms":[]},
            {"key":"c","tags":null,"main":{"code":"O","size":1}}]""".replace("\n", "");

    /** What a fetch of every {@code m::Out} answers, its property {@code p} of {@code type} mapped to
     *  {@code transform} over each of the runtime's three orders. */
    private String mapped(String type, String transform) {
        return mapped(type, transform, ORDERS);
    }

    private String mapped(String type, String transform, String json) {
        return Lean.run(orders(type, transform, json), "m::Out.all()->graphFetch(#{m::Out{p}}#)->serialize(#{m::Out{p}}#)",
                "m::R", connection).json();
    }

    private static String orders(String type, String transform, String json) {
        return """
                ###Pure
                Enum m::Color { RED, BLUE }
                Class m::Keyed { key: String[1]; }
                Class m::Coded { code: String[1]; }
                Class m::Address { city: String[1]; lines: String[*]; }
                Class m::Firm extends m::Coded
                { nick: String[0..1]; size: Integer[1]; tags: String[*]; address: m::Address[0..1]; }
                Class m::Staff { name: String[1]; }
                Association m::FirmStaff { firm: m::Firm[0..1]; staff: m::Staff[*]; }
                Class m::Order extends m::Keyed
                { tags: String[*]; counts: Integer[*]; prices: Float[*]; flags: Boolean[*]; days: StrictDate[*];
                  colors: m::Color[*]; firms: m::Firm[*]; main: m::Firm[1]; }
                Class m::Out { p: %s; }
                ###Mapping
                Mapping m::Outs ( m::Out: Pure { ~src m::Order p: %s } )
                """.formatted(type, transform) + runtime("R", "m::Outs", "m::Order", json);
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
