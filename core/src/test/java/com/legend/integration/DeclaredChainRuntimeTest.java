// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A runtime the model declares whose model store is a {@code ModelChainConnection}: a model-to-model set reads its
 *  source in the chain's next mapping, as legend-engine reads it, also where the set's own mapping binds that class,
 *  and what the source navigates to is read where the source is. One mapping that includes them all answers the same.
 *  Each source class has two tables here: the chain's, and another only a mapping beside the chain reads. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class DeclaredChainRuntimeTest {

    private static final String MODEL = """
            ###Pure
            Class raw::Person { first: String[1]; last: String[1]; age: Integer[1]; home: raw::City[0..1]; }
            Class raw::Team { name: String[1]; }
            Class raw::City { name: String[1]; folk: raw::Person[*]; }
            Association raw::PersonTeam { members: raw::Person[*]; team: raw::Team[0..1]; }

            Class model::Person
            {
                name: String[1];
                age: Integer[1];
                team: model::Team[0..1];
                home: model::City[0..1];
            }
            Class model::Team { name: String[1]; members: model::Person[*]; }
            Class model::City { name: String[1]; folk: model::Person[*]; }

            Class top::Person { title: String[1]; team: top::Team[0..1]; home: top::City[0..1]; }
            Class top::Team { title: String[1]; members: top::Person[*]; }
            Class top::City { title: String[1]; folk: top::Person[*]; }

            ###Relational
            Database store::DB
            (
                Table PERSON (ID INT PRIMARY KEY, FIRST VARCHAR(20), LAST VARCHAR(20), AGE INT, TEAM INT, CITY INT)
                Table TEAM (ID INT PRIMARY KEY, NAME VARCHAR(20))
                Table CITY (ID INT PRIMARY KEY, NAME VARCHAR(20))
                Join PersonTeam(PERSON.TEAM = TEAM.ID)
                Join PersonCity(PERSON.CITY = CITY.ID)

                Table OTHER_PERSON (ID INT PRIMARY KEY, FIRST VARCHAR(20), LAST VARCHAR(20), AGE INT, TEAM INT, CITY INT)
                Table OTHER_TEAM (ID INT PRIMARY KEY, NAME VARCHAR(20))
                Table OTHER_CITY (ID INT PRIMARY KEY, NAME VARCHAR(20))
                Join OtherPersonTeam(OTHER_PERSON.TEAM = OTHER_TEAM.ID)
                Join OtherPersonCity(OTHER_PERSON.CITY = OTHER_CITY.ID)
            )

            ###Mapping
            Mapping raw::Mapping
            (
                raw::Person: Relational
                {
                    first: [store::DB] PERSON.FIRST,
                    last: [store::DB] PERSON.LAST,
                    age: [store::DB] PERSON.AGE,
                    home: [store::DB] @PersonCity
                }
                raw::Team: Relational { name: [store::DB] TEAM.NAME }
                raw::City: Relational { name: [store::DB] CITY.NAME, folk: [store::DB] @PersonCity }
                raw::PersonTeam: Relational
                {
                    AssociationMapping (members: [store::DB] @PersonTeam, team: [store::DB] @PersonTeam)
                }
            )
            Mapping raw::Other
            (
                raw::Person: Relational
                {
                    first: [store::DB] OTHER_PERSON.FIRST,
                    last: [store::DB] OTHER_PERSON.LAST,
                    age: [store::DB] OTHER_PERSON.AGE,
                    home: [store::DB] @OtherPersonCity
                }
                raw::Team: Relational { name: [store::DB] OTHER_TEAM.NAME }
                raw::City: Relational { name: [store::DB] OTHER_CITY.NAME, folk: [store::DB] @OtherPersonCity }
                raw::PersonTeam: Relational
                {
                    AssociationMapping (members: [store::DB] @OtherPersonTeam, team: [store::DB] @OtherPersonTeam)
                }
            )

            Mapping model::Mapping
            (
                model::Person: Pure
                {
                    ~src raw::Person
                    name: $src.first + ' ' + $src.last,
                    age: $src.age,
                    team: $src.team,
                    home: $src.home
                }
                model::Team: Pure { ~src raw::Team name: $src.name, members: $src.members }
                model::City: Pure { ~src raw::City name: $src.name, folk: $src.folk }
            )
            Mapping model::Other
            (
                include raw::Other
                model::Person: Pure
                {
                    ~src raw::Person
                    name: 'Other ' + $src.first,
                    age: $src.age,
                    team: $src.team,
                    home: $src.home
                }
                model::Team: Pure { ~src raw::Team name: 'Other ' + $src.name, members: $src.members }
                model::City: Pure { ~src raw::City name: 'Other ' + $src.name, folk: $src.folk }
            )
            Mapping model::InOne ( include model::Mapping include raw::Mapping )
            Mapping model::BesideOther ( include model::Mapping include raw::Other )

            Mapping top::Mapping
            (
                top::Person: Pure { ~src model::Person title: 'M ' + $src.name, team: $src.team, home: $src.home }
                top::Team: Pure { ~src model::Team title: 'T ' + $src.name, members: $src.members }
                top::City: Pure { ~src model::City title: 'C ' + $src.name, folk: $src.folk }
            )
            Mapping top::InOne ( include top::Mapping include model::InOne )
            Mapping top::BesideOther ( include top::Mapping include model::Other )

            Mapping json::Alone
            (
                model::Person: Pure { ~src raw::Person name: $src.first + ' ' + $src.last }
            )
            Mapping json::BesideOther
            (
                model::Person: Pure { ~src raw::Person name: $src.first + ' ' + $src.last }
                raw::Person: Relational
                {
                    first: [store::DB] OTHER_PERSON.FIRST,
                    last: [store::DB] OTHER_PERSON.LAST,
                    age: [store::DB] OTHER_PERSON.AGE
                }
            )

            ###Connection
            RelationalDatabaseConnection store::Connection
            {
                type: DuckDB;
                specification: DuckDB { };
                auth: Test;
            }
            ModelChainConnection raw::Chain { mappings: [ raw::Mapping ]; }
            ModelChainConnection model::Chain { mappings: [ model::Mapping, raw::Mapping ]; }
            ModelChainConnection top::Chain { mappings: [ top::Mapping ]; }

            ###Runtime
            Runtime model::InOneRT { mappings: [ model::InOne ]; connections: [ store::DB: [ c: store::Connection ] ]; }
            Runtime model::ChainRT
            {
                mappings: [ model::Mapping ];
                connections: [ ModelStore: [ chain: raw::Chain ], store::DB: [ c: store::Connection ] ];
            }
            Runtime model::BesideOtherRT
            {
                mappings: [ model::BesideOther ];
                connections: [ ModelStore: [ chain: raw::Chain ], store::DB: [ c: store::Connection ] ];
            }
            Runtime model::WrongChainRT
            {
                mappings: [ model::Mapping ];
                connections: [ ModelStore: [ chain: top::Chain ], store::DB: [ c: store::Connection ] ];
            }
            Runtime model::TwoChainsRT
            {
                mappings: [ model::Mapping, raw::Mapping ];
                connections: [ ModelStore: [ a: raw::Chain, b: top::Chain ], store::DB: [ c: store::Connection ] ];
            }
            Runtime json::RT
            {
                mappings: [ json::Alone, json::BesideOther ];
                connections:
                [
                    ModelStore:
                    [
                        chain: raw::Chain,
                        json: #{
                            JsonModelConnection
                            {
                                class: raw::Person;
                                url: 'data:application/json,[{"first":"Jay","last":"Son","age":7}]';
                            }
                        }#
                    ],
                    store::DB: [ c: store::Connection ]
                ];
            }
            Runtime top::InOneRT { mappings: [ top::InOne ]; connections: [ store::DB: [ c: store::Connection ] ]; }
            Runtime top::ChainRT
            {
                mappings: [ top::Mapping ];
                connections: [ ModelStore: [ chain: model::Chain ], store::DB: [ c: store::Connection ] ];
            }
            Runtime top::BesideOtherRT
            {
                mappings: [ top::BesideOther ];
                connections: [ ModelStore: [ chain: model::Chain ], store::DB: [ c: store::Connection ] ];
            }
            """;

    private static final String NAMES = "model::Person.all()->project(~[n: x | $x.name])";

    private Sessions.Session connection;

    @BeforeEach
    void setUp() {
        connection = LaneFloor.backend().openSession();
        try (Fixture stmt = Fixture.on(connection)) {
            for (String t : List.of("", "OTHER_")) {
                stmt.execute("CREATE TABLE " + t + "PERSON (ID INTEGER PRIMARY KEY, FIRST VARCHAR(20), LAST VARCHAR(20),"
                        + " AGE INTEGER, TEAM INTEGER, CITY INTEGER)");
                stmt.execute("CREATE TABLE " + t + "TEAM (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
                stmt.execute("CREATE TABLE " + t + "CITY (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
            }
            stmt.execute("INSERT INTO PERSON VALUES (1, 'John', 'Smith', 30, 1, 1), (2, 'Jane', 'Doe', 40, 1, 2),"
                    + " (3, 'Jim', 'Poe', 50, 2, NULL)");
            stmt.execute("INSERT INTO TEAM VALUES (1, 'Red'), (2, 'Blue')");
            stmt.execute("INSERT INTO CITY VALUES (1, 'Rome'), (2, 'Oslo'), (3, 'Void')");
            stmt.execute("INSERT INTO OTHER_PERSON VALUES (4, 'Omar', 'Other', 98, 3, 3), (5, 'Olga', 'Other', 99, 1, 3)");
            stmt.execute("INSERT INTO OTHER_TEAM VALUES (1, 'Other red'), (3, 'Other blue')");
            stmt.execute("INSERT INTO OTHER_CITY VALUES (1, 'Other rome'), (3, 'Other void')");
        }
    }

    @AfterEach
    void tearDown() {
        if (connection != null) {
            connection.close();
        }
    }

    private String answer(String query, String runtime) {
        Lean.Result result = Lean.run(MODEL, query, runtime, connection);
        return query.contains("->serialize(") ? result.json()
                : result.rows().stream().map(String::valueOf).sorted().toList().toString();
    }

    private static String fetch(String cls, String tree) {
        return cls + ".all()->graphFetch(#{ " + cls + " { " + tree + " } }#)->serialize(#{ " + cls + " { " + tree
                + " } }#)";
    }

    private void theSame(List<String> queries, String inOne, String... chains) {
        for (String query : queries) {
            String expected = answer(query, inOne);
            assertFalse(expected.equals("[]") || expected.contains("Other"), query + ": " + expected);
            for (String chain : chains) {
                assertEquals(expected, answer(query, chain), chain + ": " + query);
            }
        }
    }

    @Test
    void aSetsSourceIsReadInTheChainsNextMapping() {
        assertEquals("[[Jane Doe], [Jim Poe], [John Smith]]", answer(NAMES, "model::ChainRT"));
        assertEquals("[[Jane Doe], [Jim Poe], [John Smith]]", answer(NAMES, "model::BesideOtherRT"));
    }

    @Test
    void underAnExplicitMappingToo() {
        for (String of : List.of("model::Mapping, model::ChainRT", "model::BesideOther, model::BesideOtherRT")) {
            assertEquals("[[Jane Doe], [Jim Poe], [John Smith]]", answer(NAMES + "->from(" + of + ")", "model::ChainRT"),
                    of);
        }
    }

    /** The chain a query names itself, on a runtime that binds none. */
    @Test
    void aQuerysOwnChainIsReadTheSame() {
        String chained = NAMES + "->meta::pure::mapping::withChainedMappings([raw::Mapping])->from(";
        assertEquals("[[Olga Other], [Omar Other]]", answer(NAMES + "->from(model::BesideOther, model::InOneRT)",
                "model::InOneRT"));
        for (String mapping : List.of("model::Mapping", "model::BesideOther")) {
            assertEquals("[[Jane Doe], [Jim Poe], [John Smith]]",
                    answer(chained + mapping + ", model::InOneRT)", "model::InOneRT"), mapping);
        }
    }

    @Test
    void whatTheSourceNavigatesToIsReadWhereTheSourceIs() {
        theSame(List.of(
                "model::Person.all()->project(~[n: x | $x.name, c: x | $x.home.name])",
                "model::Person.all()->filter(x | $x.home.name == 'Rome')->project(~[n: x | $x.name])",
                "model::Person.all()->filter(x | $x.home->isEmpty())->project(~[n: x | $x.name])",
                "model::Person.all()->groupBy([x | $x.home.name], [agg(x | $x.age, y | $y->sum())], ['c', 'a'])",
                "model::City.all()->project(~[c: x | $x.name, n: x | $x.folk.name])",
                "model::City.all()->filter(x | $x.folk->isEmpty())->project(~[c: x | $x.name])",
                "model::City.all()->filter(x | $x.folk->exists(f | $f.home->isNotEmpty()))->project(~[c: x | $x.name])",
                fetch("model::Person", "name, team { name, members { name } }, home { name, folk { name } }"),
                fetch("model::Team", "name, members { name, home { name } }"),
                fetch("model::City", "name, folk { name, team { name } }")),
                "model::InOneRT", "model::ChainRT", "model::BesideOtherRT");
    }

    @Test
    void soAreThoseOfAChainOfTwoMappings() {
        theSame(List.of(
                "top::Person.all()->project(~[t: x | $x.title])",
                fetch("top::Person", "title, team { title, members { title } }, home { title, folk { title } }"),
                fetch("top::Team", "title, members { title, home { title } }"),
                fetch("top::City", "title, folk { title, team { title } }")),
                "top::InOneRT", "top::ChainRT", "top::BesideOtherRT");
    }

    /** A JSON connection of the source class comes before the chain, and before a set of the class beside the set. */
    @Test
    void theSourcesJsonConnectionComesFirst() {
        for (String mapping : List.of("json::Alone", "json::BesideOther")) {
            assertEquals("[[Jay Son]]", answer(NAMES + "->from(" + mapping + ", json::RT)", "json::RT"), mapping);
        }
    }

    /** Each part of a query reads its own runtime's: the JSON connection of one is no source of the other's. */
    @Test
    void twoRuntimesOfOneQueryAreReadApart() {
        String json = NAMES + "->from(model::Mapping, ^meta::core::runtime::Runtime(connectionStores ="
                + " ^meta::core::runtime::ConnectionStore(element = 'ModelStore',"
                + " connection = ^meta::external::store::model::JsonModelConnection("
                + "class = raw::Person,"
                + " url = 'data:application/json,[{\"first\":\"Jay\",\"last\":\"Son\",\"age\":7}]'))))";
        String chain = NAMES + "->from(model::Mapping, model::ChainRT)";
        for (String query : List.of(json + "->concatenate(" + chain + ")", chain + "->concatenate(" + json + ")")) {
            assertEquals("[[Jane Doe], [Jay Son], [Jim Poe], [John Smith]]", answer(query, "model::ChainRT"), query);
        }
    }

    /** A chain is for a set's source: a class the query itself asks for is read in the query's own mapping alone. */
    @Test
    void aClassOnlyTheChainMapsIsNotTheQuerysToRead() {
        assertEquals("runtime 'model::ChainRT' has 0 mappings binding class 'raw::Person' (of 1 candidates);"
                + " class-query dispatch needs exactly one", refusal("raw::Person.all()->project(~[n: x | $x.first])",
                "model::ChainRT"));
    }

    @Test
    void aSourceTheChainsNextMappingDoesNotMapIsRefused_namingIt() {
        assertEquals("class 'raw::Person', which a set of mapping 'model::Mapping' maps from, is not mapped in"
                + " 'top::Mapping', the next mapping of the chain runtime 'model::WrongChainRT' binds",
                refusal(NAMES, "model::WrongChainRT"));
    }

    /** As legend-engine: more than one is refused, by the query that reads a source through them. */
    @Test
    void twoChainsOfOneRuntimeAreRefusedWhereOneIsRead() {
        assertEquals("runtime 'model::TwoChainsRT' binds 2 ModelChainConnections, and a runtime has one: merge their"
                + " mappings into one", refusal(NAMES, "model::TwoChainsRT"));
        assertEquals("[[Blue], [Red]]", answer("raw::Team.all()->project(~[n: x | $x.name])", "model::TwoChainsRT"));
    }

    private String refusal(String query, String runtime) {
        String message = assertThrows(RuntimeException.class, () -> answer(query, runtime)).getMessage();
        return message.substring(message.indexOf("] ") + 1).strip();
    }
}
