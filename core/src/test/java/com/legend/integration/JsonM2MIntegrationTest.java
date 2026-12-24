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

    /** What {@code query} answers of the document under each of two runtimes over one mapping, the other's document
     *  empty, which agree; its error's text where it raises. */
    private String bounded(String multiplicity, String type, String document, String query) {
        String model = """
                ###Pure
                Class m::S { v: Number[3]; }
                Class m::P { v: Number[*]; size: Integer[1]; }
                ###Mapping
                Mapping m::M ( *m::P: Pure { ~src m::S v: $src.v, size: $src.v->size() } )
                ###Relational
                Database m::DB ( )
                ###Connection
                RelationalDatabaseConnection m::C { store: m::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
                JsonModelConnection m::First { class: m::S; url: 'data:application/json,[1]'; }
                JsonModelConnection m::Second { class: m::S; url: 'data:application/json,[2]'; }
                ###Runtime
                Runtime m::RT { mappings: [ m::M ]; connections: [ m::DB: [ env: m::C ], ModelStore: [ json: m::First ] ]; }
                Runtime m::Beside { mappings: [ m::M ]; connections: [ m::DB: [ env: m::C ], ModelStore: [ json: m::Second ] ]; }
                """.replace("Number[3]", type + "[" + multiplicity + "]").replace("Number[*]", type + "[*]");
        String first = answer(model.replace("[1]'", document + "'").replace("[2]'", "[]'"), query, "m::RT");
        assertEquals(first, answer(model.replace("[2]'", document + "'").replace("[1]'", "[]'"), query, "m::Beside"));
        return first;
    }

    private String answer(String model, String query, String runtime) {
        try {
            return Lean.run(model, query, runtime, connection).rows().toString();
        } catch (com.legend.sql.DialectCapability refused) {
            throw refused;
        } catch (RuntimeException raised) {
            return raised.getMessage();
        }
    }

    @Test
    @DisplayName("a list of Booleans is read as its elements")
    void testListOfBooleans() {
        assertEquals("[[1], [2]]", bounded("*", "Boolean", "[{\"v\":[true,false]},{\"v\":true}]",
                "m::P.all()->project(~[n: p|$p.size])->sort(~n->ascending())"));
        assertEquals("[[1]]", bounded("*", "Boolean", "[{\"v\":[true,false]},{\"v\":true}]",
                "m::P.all()->filter(p|!$p.v->contains(false))->project(~[n: p|$p.size])"));
    }

    @Test
    @DisplayName("two lists of plain values, and a list and a value, are concatenated element by element")
    void testListsConcatenated() {
        String model = """
                ###Pure
                Class m::S { a: String[*]; b: String[*]; c: String[1]; }
                Class m::P { both: String[1]; one: String[1]; size: Integer[1]; at: Integer[1]; }
                ###Mapping
                Mapping m::M ( *m::P: Pure { ~src m::S both: $src.a->concatenate($src.b)->joinStrings(','),
                  one: $src.a->concatenate($src.c)->joinStrings(','), size: $src.a->concatenate($src.b)->size(),
                  at: $src.a->concatenate($src.b)->indexOf('u') } )
                ###Relational
                Database m::DB ( )
                ###Connection
                RelationalDatabaseConnection m::C { store: m::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
                JsonModelConnection m::J { class: m::S; url: 'data:application/json,[{"a":["x","y"],"b":["u","w"],"c":"k"},{"a":[],"b":["u"],"c":"l"}]'; }
                ###Runtime
                Runtime m::RT { mappings: [ m::M ]; connections: [ m::DB: [ env: m::C ], ModelStore: [ json: m::J ] ]; }
                """;
        assertEquals("[[u, l, 1, 0], [x,y,u,w, x,y,k, 4, 2]]", Lean.run(model, "m::P.all()->project(~[both: p|$p.both,"
                + " one: p|$p.one, size: p|$p.size, at: p|$p.at])->sort(~size->ascending())", "m::RT", connection)
                .rows().toString());
    }

    @Test
    @DisplayName("a list of plain values holds as many as its property's multiplicity says, and no null")
    void testListOfPlainValuesInItsBounds() {
        String sizes = "m::P.all()->project(~[n: p|$p.size])->sort(~n->ascending())";
        assertEquals("[[0], [1], [2]]", bounded("0..3", "String", "[{\"v\":[\"x\",\"y\"]},{\"v\":\"z\"},{}]", sizes));
        assertEquals("[[1], [2]]", bounded("1..*", "String", "[{\"v\":[\"x\",\"y\"]},{\"v\":\"z\"}]", sizes));
        assertEquals("[[2]]", bounded("2", "Integer", "[{\"v\":[1,2]}]", sizes));
        assertRaises("to multiplicity [0..3]", bounded("0..3", "String", "[{\"v\":[\"a\",\"b\",\"c\",\"d\"]}]", sizes));
        assertRaises("to multiplicity [1..*]", bounded("1..*", "String", "[{\"v\":[]}]", sizes));
        assertRaises("to multiplicity [1..*]", bounded("1..*", "String", "[{}]", sizes));
        assertRaises("null cannot be cast to Integer", bounded("*", "Integer", "[{\"v\":[1,null,2]}]", sizes));
        assertRaises("null cannot be cast to String", bounded("*", "String", "[{\"v\":[null]}]", sizes));
    }

    private static void assertRaises(String words, String answer) {
        assertTrue(answer.contains(words), answer);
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
        String model = CLASSES + BASE + "###Mapping\nMapping m::Top ( include mapping m::Base )\n"
                + runtime("One", "m::Base") + runtime("Two", "m::Top");
        assertEquals("[{\"fullName\":\"One X\",\"age\":30}]", people(model, "m::One"));
        assertEquals("[{\"fullName\":\"Two X\",\"age\":30}]", people(model, "m::Two"));
        assertEquals(List.of(List.of("Two")), firstNames(model, "m::Two"));
    }

    @Test
    @DisplayName("a set of the source class answers a query of that class; the set that names it as its source reads the"
            + " JSON")
    void aSetOfTheSourceClassIsReadOnlyWhereItIsAskedFor() {
        for (String mappings : List.of(OWN_SET, INCLUDED_SET)) {
            String model = CLASSES + mappings + runtime("One", "m::Uses");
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

    private static final String BASE = """
            ###Mapping
            Mapping m::Base (
              m::Person: Pure { ~src m::RawPerson
                fullName: $src.firstName + ' ' + $src.lastName, age: $src.age }
            )
            """;

    /** The mapping has a set of the source class itself. */
    private static final String OWN_SET = """
            ###Mapping
            Mapping m::Uses (
              m::RawPerson: Pure { ~src m::RawPerson
                firstName: 'mapped ' + $src.firstName, lastName: $src.lastName, age: $src.age }
              m::Person: Pure { ~src m::RawPerson
                fullName: $src.firstName + ' ' + $src.lastName, age: $src.age }
            )
            """;

    /** An included mapping has the set of the source class. */
    private static final String INCLUDED_SET = """
            ###Mapping
            Mapping m::Source (
              m::RawPerson: Pure { ~src m::RawPerson
                firstName: 'mapped ' + $src.firstName, lastName: $src.lastName, age: $src.age }
            )
            Mapping m::Uses (
              include mapping m::Source
              m::Person: Pure { ~src m::RawPerson
                fullName: $src.firstName + ' ' + $src.lastName, age: $src.age }
            )
            """;

    /** The runtime {@code m::<name>}, which gives one person whose first name is its own name. */
    private static String runtime(String name, String mapping) {
        return runtime(name, mapping, "m::RawPerson",
                "[{\"firstName\":\"" + name + "\",\"lastName\":\"X\",\"age\":30}]");
    }

    private static String runtime(String name, String mapping, String sourceClass, String json) {
        return """
                ###Relational
                Database m::NamedDb ()
                ###Connection
                RelationalDatabaseConnection m::NamedConnection
                { store: m::NamedDb; type: DuckDB; specification: DuckDB { }; auth: Test; }
                ###Runtime
                Runtime m::Named { mappings: [ m::Bound ]; connections: [ m::NamedDb: [ env: m::NamedConnection ],
                  ModelStore: [ json: #{ JsonModelConnection { class: m::Given; url: 'data:application/json,[]'; } }# ] ]; }
                """.replace("m::Named", "m::" + name).replace("m::Bound", mapping).replace("m::Given", sourceClass)
                .replace("json,[]", "json," + json);
    }

    private String people(String model, String runtime) {
        return Lean.run(model, "m::Person.all()->graphFetch(#{m::Person{fullName, age}}#)"
                + "->serialize(#{m::Person{fullName, age}}#)", runtime, connection).json();
    }

    private java.util.List<java.util.List<Object>> firstNames(String model, String runtime) {
        return Lean.run(model, "m::RawPerson.all()->project(~[n: x|$x.firstName])", runtime, connection).rows();
    }
}
