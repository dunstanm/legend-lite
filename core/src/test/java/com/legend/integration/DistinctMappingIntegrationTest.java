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

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A {@code ~distinct} set is distinct by the values its lines compute (legend-engine 4.145.0's answers). */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class DistinctMappingIntegrationTest {

    private static final String MODEL = """
            ###Pure
            Enum d::Kind { STAFF, OTHER }
            Class d::Person { id: Integer[1]; name: String[0..1]; }
            Class d::Coded { id: Integer[1]; kind: d::Kind[0..1]; }
            Class d::Joined { name: String[0..1]; firm: String[0..1]; }
            Class d::Host { id: Integer[1]; inner: d::Inner[0..1]; }
            Class d::Inner { name: String[0..1]; }
            Class d::Firm { fid: Integer[1]; firmName: String[0..1]; }
            Class d::Worker { name: String[0..1]; firm: d::Firm[0..1]; }
            Class <<temporal.businesstemporal>> d::Dated { kind: String[0..1]; total: Integer[0..1]; }
            Association d::Employs { boss: d::Firm[0..1]; staff: d::Person[*]; }

            ###Relational
            Database d::DB
            (
              Table PERSON (ID INTEGER PRIMARY KEY, GRP INTEGER, KIND VARCHAR(5), FIRM INTEGER)
              Table FIRM (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))
              Table DATED ( milestoning( business(BUS_FROM = FROM_Z, BUS_THRU = THRU_Z) )
                ID INTEGER PRIMARY KEY, KIND VARCHAR(5), V INTEGER, FROM_Z DATE, THRU_Z DATE )
              Join PF(PERSON.FIRM = FIRM.ID)
              Filter Low(PERSON.ID < 3)
            )

            ###Mapping
            Mapping d::M
            (
              *d::Person: Relational { ~distinct ~mainTable [d::DB]PERSON id: [d::DB]PERSON.GRP,
                name: case(equal([d::DB]PERSON.KIND, 'E'), 'staff', 'other') }
              *d::Coded: Relational { ~distinct ~mainTable [d::DB]PERSON id: [d::DB]PERSON.GRP,
                kind: EnumerationMapping K: [d::DB]PERSON.KIND }
              *d::Joined: Relational { ~distinct ~mainTable [d::DB]PERSON
                name: case(equal([d::DB]PERSON.KIND, 'E'), 'staff', 'other'), firm: [d::DB]@PF | [d::DB]FIRM.NAME }
              *d::Host: Relational { ~distinct ~mainTable [d::DB]PERSON id: [d::DB]PERSON.GRP,
                inner ( name: case(equal([d::DB]PERSON.KIND, 'E'), 'staff', 'other') ) }
              *d::Firm: Relational { ~mainTable [d::DB]FIRM fid: [d::DB]FIRM.ID, firmName: [d::DB]FIRM.NAME }
              *d::Worker: Relational { ~distinct ~mainTable [d::DB]PERSON
                name: case(equal([d::DB]PERSON.KIND, 'E'), 'staff', 'other'), firm: [d::DB]@PF }
              *d::Dated: Relational { ~distinct ~mainTable [d::DB]DATED
                kind: case(equal([d::DB]DATED.KIND, 'E'), 'staff', 'other'), total: [d::DB]DATED.V }
              d::Kind: EnumerationMapping K { STAFF: ['E', 'EX'], OTHER: ['C', 'D'] }
              d::Employs: Relational { AssociationMapping ( boss: [d::DB]@PF, staff: [d::DB]@PF ) }
            )

            ###Connection
            RelationalDatabaseConnection d::Conn { store: d::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }

            ###Runtime
            Runtime d::RT { mappings: [ d::M ]; connections: [ d::DB: [ c: d::Conn ] ]; }
            """;

    private static final Map<String, List<List<String>>> ROWS = Map.of(
            "PERSON", List.of(List.of("1", "100", "E", "1"), List.of("2", "100", "EX", "1"),
                    Arrays.asList("3", "300", null, "2"), List.of("4", "300", "C", "2"),
                    Arrays.asList("5", "300", "D", null), List.of("6", "300", "C", "3")),
            "FIRM", List.of(List.of("1", "Acme"), List.of("2", "Bolt"), List.of("3", "Bolt")),
            "DATED", List.of(List.of("1", "E", "1", "2024-01-01", "2024-02-01"),
                    List.of("2", "E", "1", "2024-01-01", "9999-12-31"),
                    List.of("3", "C", "4", "2024-02-01", "9999-12-31"),
                    List.of("4", "D", "4", "2024-03-01", "9999-12-31")));

    private Sessions.Session connection;

    @BeforeEach
    void setUp() {
        connection = LaneFloor.backend().openSession();
        try (Fixture s = Fixture.on(connection)) {
            s.seed(com.legend.Compiler.parseModel(MODEL).elements(), ROWS);
        }
    }

    @AfterEach
    void tearDown() {
        if (connection != null && !Sessions.closed(connection)) {
            connection.close();
        }
    }

    /** The rows {@code query} answers, in no order. */
    private String answer(String filter, String query) {
        return Lean.run(MODEL.replace("*d::Person: Relational {", "*d::Person: Relational { " + filter), query, "d::RT", connection).rows().stream()
                .map(String::valueOf).sorted().toList().toString();
    }

    private String answer(String query) {
        return answer("", query);
    }

    @Test
    @DisplayName("two rows that compute one value are one row, a query that reads one property of it notwithstanding")
    void byTheComputedValue() {
        assertEquals("[[100, other], [100, staff], [300, other]]",
                answer("d::Person.all()->project(~[id: x|$x.id, name: x|$x.name])"));
        assertEquals("[[other], [other], [staff]]", answer("d::Person.all()->project(~[name: x|$x.name])"));
        assertEquals("[[100], [100], [300]]", answer("d::Person.all()->project(~[id: x|$x.id])"));
        assertEquals("[[300]]", answer("d::Person.all()->filter(x|$x.id == 300)->project(~[id: x|$x.id])"));
        assertEquals("[[100, other], [100, staff]]", answer("~filter [d::DB]Low",
                "d::Person.all()->project(~[id: x|$x.id, name: x|$x.name])"));
        assertEquals("[[100, other], [100, staff], [300, other]]",
                answer("d::Host.all()->project(~[id: x|$x.id, name: x|$x.inner.name])"));
    }

    @Test
    @DisplayName("an enumeration is distinct by its code: two codes of one value are two rows")
    void byAnEnumerationsCode() {
        assertEquals("[[100, STAFF], [100, STAFF], [300, OTHER], [300, OTHER], [300, null]]",
                answer("d::Coded.all()->project(~[id: x|$x.id, kind: x|$x.kind])"));
    }

    @Test
    @DisplayName("a joined property is distinct by the column its join starts from, whatever the query reads")
    void byAJoinsKey() {
        for (String type : List.of("Joined", "Worker")) {
            String firm = type.equals("Joined") ? "firm" : "firm.firmName";
            assertEquals("[[other, Acme], [other, Bolt], [other, Bolt], [other, null], [staff, Acme]]",
                    answer("d::" + type + ".all()->project(~[name: x|$x.name, firm: x|$x." + firm + "])"), type);
            assertEquals("[[other], [other], [other], [other], [staff]]",
                    answer("d::" + type + ".all()->project(~[name: x|$x.name])"), type);
        }
    }

    @Test
    @DisplayName("a grouped set is distinct by its groups' values")
    void byAGroupsValues() {
        String grouped = MODEL.replace("*d::Person: Relational { ~distinct ~mainTable [d::DB]PERSON"
                + " id: [d::DB]PERSON.GRP,\n    name: case(equal([d::DB]PERSON.KIND, 'E'), 'staff', 'other') }",
                "*d::Person: Relational { ~distinct ~groupBy([d::DB]PERSON.KIND) ~mainTable [d::DB]PERSON"
                + " id: count([d::DB]PERSON.ID), name: max([d::DB]PERSON.KIND) }");
        org.junit.jupiter.api.Assertions.assertTrue(grouped.contains("~groupBy"));
        assertEquals("[[1, D], [1, EX], [1, E], [1, null], [2, C]]", Lean.run(grouped,
                "d::Person.all()->project(~[id: x|$x.id, name: x|$x.name])", "d::RT", connection).rows().stream()
                .map(String::valueOf).sorted().toList().toString());
    }

    @Test
    @DisplayName("an association read from either end is distinct by its key too")
    void byAnAssociationsKey() {
        assertEquals("[[other, Acme], [other, Bolt], [other, Bolt], [other, null], [staff, Acme]]",
                answer("d::Person.all()->project(~[name: x|$x.name, boss: x|$x.boss.firmName])"));
        assertEquals("[[1, other], [1, staff], [2, other], [3, other]]",
                answer("d::Firm.all()->project(~[firm: x|$x.fid, staff: x|$x.staff.name])"));
        assertEquals("[[1]]", answer("d::Firm.all()->filter(f|$f.staff->exists(s|$s.name == 'staff'))"
                + "->project(~[firm: x|$x.fid])"));
    }

    @Test
    @DisplayName("over a milestoned table, the versions the date selects are what is distinct")
    void byTheComputedValueOfAVersion() {
        assertEquals("[[staff, 1]]", answer("d::Dated.all(%2024-01-15)->project(~[k: x|$x.kind, t: x|$x.total])"));
        assertEquals("[[other, 4], [staff, 1]]",
                answer("d::Dated.all(%2024-03-15)->project(~[k: x|$x.kind, t: x|$x.total])"));
    }

    @Test
    @DisplayName("a fetch through an association is refused by name: the fetched rows do not carry its key")
    void aFetchThroughAnAssociation() {
        String tree = "#{d::Person{name,boss{firmName}}}#";
        RuntimeException refused = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                () -> answer("d::Person.all()->graphFetch(" + tree + ")->serialize(" + tree + ")"));
        org.junit.jupiter.api.Assertions.assertTrue(String.valueOf(refused.getMessage()).contains("a ~distinct set"),
                String.valueOf(refused.getMessage()));
    }
}
