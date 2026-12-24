// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** A list of plain values gathered through joins (a person's tags): a query that reads it whole answers once for each
 *  object, one that reaches no row included, and a fetch writes the list. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class GatheredListTest {

    private static final String MODEL = """
            ###Pure
            Class m::Person { id: Integer[1]; name: String[0..1]; tags: String[*]; loud: String[*]; box: m::Box[0..1]; firm: m::Firm[0..1]; }
            Class m::Box { tags: String[*]; }
            Class m::Firm { id: Integer[1]; tags: String[*]; people: m::Person[*]; }
            Class m::Card { id: Integer[1]; text: String[1]; tags: String[*]; }
            Class <<temporal.businesstemporal>> m::Offer { id: Integer[1]; tags: String[*]; loud: String[*]; own: String[*]; }
            ###Relational
            Database m::DB
            (
                Table PERSON (ID INTEGER PRIMARY KEY, NAME VARCHAR(20), FIRM INTEGER)
                Table TAG (PERSON INTEGER, NAME VARCHAR(20))
                Table FIRM (ID INTEGER PRIMARY KEY)
                Table OFFER
                (
                    milestoning( business(BUS_FROM = SINCE, BUS_THRU = UNTIL) )
                    ID INTEGER PRIMARY KEY, SINCE DATE, UNTIL DATE
                )
                Table OFFER_TAG
                ( milestoning( business(BUS_FROM = SINCE, BUS_THRU = UNTIL) ) OFFER INTEGER, NAME VARCHAR(20), SINCE DATE, UNTIL DATE )
                Join Of(TAG.PERSON = PERSON.ID)
                Join At(PERSON.FIRM = FIRM.ID)
                Join With(OFFER_TAG.OFFER = OFFER.ID)
            )
            ###Mapping
            Mapping m::M
            (
                *m::Person: Relational
                {
                    ~mainTable [m::DB] PERSON
                    id: [m::DB] PERSON.ID, name: [m::DB] PERSON.NAME, tags: [m::DB] @Of | TAG.NAME,
                    loud: concat([m::DB] PERSON.NAME, ':', [m::DB] @Of | TAG.NAME),
                    box ( tags: [m::DB] @Of | TAG.NAME ), firm: [m::DB] @At
                }
                *m::Firm: Relational
                { ~mainTable [m::DB] FIRM id: [m::DB] FIRM.ID, tags: [m::DB] @At > [m::DB] @Of | TAG.NAME, people: [m::DB] @At }
                *m::Offer: Relational
                {
                    ~mainTable [m::DB] OFFER
                    id: [m::DB] OFFER.ID, tags: [m::DB] @With | OFFER_TAG.NAME,
                    loud: toUpper([m::DB] @With | OFFER_TAG.NAME),
                    own: concat([m::DB] OFFER.ID, [m::DB] @With | OFFER_TAG.NAME)
                }
            )
            Mapping m::Cards
            ( *m::Card: Pure { ~src m::Person id: $src.id, text: $src.tags->joinStrings(','), tags: $src.tags } )
            ###Connection
            RelationalDatabaseConnection m::Connection
            { store: m::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime m::R { mappings: [ m::M ]; connections: [ m::DB: [ c: m::Connection ] ]; }
            Runtime m::OfCards
            {
                mappings: [ m::Cards ];
                connections:
                [
                    m::DB: [ c: m::Connection ],
                    ModelStore: [ s: #{ ModelChainConnection { mappings: [ m::M ]; } }# ]
                ];
            }
            """;

    private Sessions.Session session;

    @BeforeEach
    void setUp() {
        session = LaneFloor.backend().openSession();
        for (String sql : List.of("DROP TABLE IF EXISTS PERSON", "DROP TABLE IF EXISTS TAG", "DROP TABLE IF EXISTS FIRM",
                "DROP TABLE IF EXISTS OFFER", "DROP TABLE IF EXISTS OFFER_TAG",
                "CREATE TABLE OFFER (ID INTEGER, SINCE DATE, UNTIL DATE)",
                "INSERT INTO OFFER VALUES (1, '2025-01-01', '9999-12-31'), (2, '2025-01-01', '2025-06-01')",
                "CREATE TABLE OFFER_TAG (OFFER INTEGER, NAME VARCHAR(20), SINCE DATE, UNTIL DATE)",
                "INSERT INTO OFFER_TAG VALUES (1, 'old', '2025-01-01', '2025-03-01'), (1, 'new', '2025-03-01', '9999-12-31')",
                "CREATE TABLE PERSON (ID INTEGER, NAME VARCHAR(20), FIRM INTEGER)",
                "INSERT INTO PERSON VALUES (1, 'Ann', 1), (2, 'Bob', 1), (3, 'Cy', 2), (4, NULL, NULL)",
                "CREATE TABLE TAG (PERSON INTEGER, NAME VARCHAR(20))",
                "INSERT INTO TAG VALUES (1, 'a'), (1, 'a'), (2, 'b'), (2, NULL)",
                "CREATE TABLE FIRM (ID INTEGER)", "INSERT INTO FIRM VALUES (1), (2), (3)")) {
            try (Fixture f = Fixture.on(session)) {
                f.execute(sql);
            }
        }
    }

    @AfterEach
    void tearDown() {
        session.close();
    }

    @ParameterizedTest
    @CsvSource(delimiterString = " => ", value = {
            "$p.tags->joinStrings(',') => a,a; b; null; null",
            "$p.tags->count() => 2; 1; 0; 0",
            "$p.tags->size() => 2; 1; 0; 0",
            "$p.tags->isEmpty() => false; false; true; true",
            "$p.tags->isNotEmpty() => true; true; false; false",
            "$p.tags->contains('a') => true; false; false; false",
            "('a')->in($p.tags) => true; false; false; false",
            "$p.tags->exists(t|$t == 'b') => false; true; false; false",
            "$p.tags->forAll(t|$t == 'a') => true; false; true; true",
            "$p.tags->map(t|$t + '!')->joinStrings(',') => a!,a!; b!; null; null",
            "$p.tags->filter(t|$t != 'b')->count() => 2; 0; 0; 0",
            "$p.tags->map(t|$t->length())->sum() => 2; 1; null; null",
            "$p.box.tags->count() => 2; 1; 0; 0",
            "$p.loud->filter(t|$t->endsWith('a'))->count() => 2; 0; 0; 0",
            "[$p.tags->joinStrings(','), 'x']->joinStrings('-') => a,a-x; b-x; -x; -x",
            "[$p.tags->joinStrings('<', ',', '>'), 'x']->joinStrings('-') => <a,a>-x; <b>-x; <>-x; <>-x",
            "if($p.tags->contains('a'), |'yes', |'no') => yes; no; no; no",
            "$p.firm.tags->count() => 3; 3; 0; 0",
            "$p.firm.tags->contains('b') => true; true; false; false",
            "$p.firm.people.name->count() => 2; 2; 1; 0",
            "$p.firm.people.name->contains('Bob') => true; true; false; false"})
    void aColumnReadsTheListOnceForEachObject(String read, String answers) {
        assertEquals(answers, String.join("; ", Lean.run(MODEL, "m::Person.all()->project(~[id: p|$p.id, v: p|" + read
                + "])->sort(~id->ascending())", "m::R", session).rows().stream()
                .map(r -> String.valueOf(r.get(1))).toList()));
    }

    @ParameterizedTest
    @CsvSource(delimiterString = " => ", value = {
            "$p.tags->isEmpty() => [3, 4]",
            "$p.tags->isNotEmpty() => [1, 2]",
            "$p.tags->size() > 1 => [1]",
            "$p.tags->contains('a') => [1]",
            "!$p.tags->contains('a') => [2, 3, 4]",
            "$p.tags->exists(t|$t == 'a') && $p.tags->exists(t|$t != 'b') => [1]",
            "$p.tags->isEmpty() || $p.tags->contains('b') => [2, 3, 4]",
            "$p.tags->map(t|$t->toUpper())->contains('B') => [2]",
            "$p.firm.tags->contains('b') => [1, 2]",
            "$p.firm.tags->forAll(t|$t == 'a') => [3, 4]",
            "$p.firm.people.name->exists(n|$n == 'Bob') => [1, 2]",
            "$p.firm.people.name->size() > 1 => [1, 2]"})
    void aFilterKeepsAnObjectOnce(String condition, String kept) {
        assertEquals(kept, ids("m::Person.all()->filter(p|" + condition + ")->project(~[id: p|$p.id])"));
    }

    @ParameterizedTest
    @CsvSource(delimiterString = " => ", value = {
            "$f.tags->count() => 3; 0; 0",
            "$f.tags->contains('b') => true; false; false",
            "$f.people.name->exists(n|$n == 'Cy') => false; true; false",
            "$f.people.name->forAll(n|$n != 'Cy') => true; false; true",
            "$f.people.name->filter(n|$n != 'Ann')->joinStrings(',') => Bob; Cy; null",
            "$f.people.name->map(n|$n->toUpper())->filter(n|$n != 'BOB')->joinStrings(',') => ANN; CY; null"})
    void aListThroughSeveralJoinsOrObjectsIsReadTheSameWay(String read, String answers) {
        assertEquals(answers, String.join("; ", Lean.run(MODEL, "m::Firm.all()->project(~[id: f|$f.id, v: f|" + read
                + "])->sort(~id->ascending())", "m::R", session).rows().stream()
                .map(r -> String.valueOf(r.get(1))).toList()));
    }

    @Test
    void aSortAndAGroupReadIt() {
        assertEquals("[1, 2]", ids("m::Person.all()->filter(p|$p.id < 4)->sortByReversed(p|$p.tags->size())->take(2)"
                + "->project(~[id: p|$p.id])"));
        assertEquals("[[0, 2], [1, 1], [2, 1]]", Lean.run(MODEL, "m::Person.all()->groupBy([p|$p.tags->count()],"
                + " [agg(p|$p.id, i|$i->count())], ['tags', 'people'])->sort('tags', SortDirection.ASC)", "m::R",
                session).rows().toString());
    }

    @Test
    void aFetchWritesTheList() {
        assertEquals("[{\"id\":1,\"tags\":[\"a\",\"a\"],\"box\":{\"tags\":[\"a\",\"a\"]}},{\"id\":2,\"tags\":[\"b\"],"
                + "\"box\":{\"tags\":[\"b\"]}},{\"id\":3,\"tags\":[],\"box\":{\"tags\":[]}},{\"id\":4,\"tags\":[],"
                + "\"box\":{\"tags\":[]}}]", fetched("m::Person", "id, tags, box{tags}", "m::R"));
        assertEquals("[{\"id\":1,\"loud\":[\"Ann:a\",\"Ann:a\"],\"firm\":{\"id\":1}},{\"id\":3,\"loud\":[\"Cy:\"],"
                + "\"firm\":{\"id\":2}}]", fetched("m::Person.all()->filter(p|$p.id != 2 && $p.id != 4)", "m::Person",
                "id, loud, firm{id}", "m::R"));
    }

    @Test
    void aFetchedChildWritesIt() {
        assertEquals("[{\"id\":2,\"people\":[{\"id\":3,\"tags\":[]}],\"tags\":[]},"
                + "{\"id\":3,\"people\":[],\"tags\":[]}]",
                fetched("m::Firm.all()->filter(f|$f.id > 1)", "m::Firm", "id, people{id, tags}, tags", "m::R"));
        assertEquals("[{\"id\":1,\"tags\":[\"a\",\"a\"]},{\"id\":2,\"tags\":[\"b\"]},{\"id\":3,\"tags\":[]},"
                + "{\"id\":4,\"tags\":[]}]", fetched("m::Card", "id, tags", "m::OfCards"));
    }

    @Test
    void aDatedObjectsListIsGatheredOnItsDate() {
        assertEquals("[{\"id\":1,\"tags\":[\"old\"],\"loud\":[\"OLD\"]},{\"id\":2,\"tags\":[],\"loud\":[]}]",
                fetched("m::Offer.all(%2025-02-01)", "m::Offer", "id, tags, loud", "m::R"));
        assertEquals("[{\"id\":1,\"tags\":[\"new\"],\"loud\":[\"NEW\"]}]",
                fetched("m::Offer.all(%2025-07-01)", "m::Offer", "id, tags, loud", "m::R"));
        RuntimeException refused = assertThrows(RuntimeException.class,
                () -> fetched("m::Offer.all(%2025-07-01)", "m::Offer", "id, own", "m::R"));
        assertTrue(refused.getMessage().contains("not supported yet for a dated object"), refused.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"$p.tags->distinct()->size()", "$p.tags->removeDuplicates()->joinStrings(',')",
            "$p.tags->sort()->joinStrings(',')", "$p.tags->at(0)", "$p.tags->concatenate('x')->joinStrings(',')"})
    void anotherReadOfTheWholeListIsRefusedByName(String read) {
        RuntimeException refused = assertThrows(RuntimeException.class, () -> Lean.run(MODEL,
                "m::Person.all()->project(~[id: p|$p.id, v: p|" + read + "])", "m::R", session));
        assertTrue(refused.getMessage().contains(" of a list of values that is gathered through joins is not supported"
                + " yet"), refused.getMessage());
    }

    @Test
    void aModelToModelPropertyThatReadsItWholeIsRefusedByName() {
        RuntimeException refused = assertThrows(RuntimeException.class,
                () -> fetched("m::Card", "id, text", "m::OfCards"));
        assertTrue(refused.getMessage().contains("a list of values its source gathers through joins"),
                refused.getMessage());
    }

    private String ids(String query) {
        return Lean.run(MODEL, query, "m::R", session).rows().stream().map(r -> r.get(0)).sorted().toList().toString();
    }

    private String fetched(String type, String tree, String runtime) {
        return fetched(type + ".all()", type, tree, runtime);
    }

    private String fetched(String objects, String type, String tree, String runtime) {
        String of = "(#{" + type + "{" + tree + "}}#)";
        return Lean.run(MODEL, objects + "->graphFetch" + of + "->serialize" + of, runtime, session).json();
    }
}
