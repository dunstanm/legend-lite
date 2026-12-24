// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

/** A property mapped through a chain of three joins: a value, one object, and the objects of the other way. A row a later
 *  link does not carry on reaches nothing, as one the first link does not. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class JoinChainTest {

    private static final String MODEL = """
            ###Pure
            Class m::Trade { id: Integer[1]; side: String[1]; place: String[0..1]; region: m::Region[0..1]; desk: m::Desk[0..1]; }
            Class m::Desk { id: Integer[1]; trades: m::Trade[*]; }
            Class m::Region { id: Integer[1]; name: String[1]; trades: m::Trade[*]; }
            ###Relational
            Database m::DB
            (
                Table TRADE (ID INTEGER PRIMARY KEY, SIDE VARCHAR(4), BOOK INTEGER)
                Table BOOK (ID INTEGER PRIMARY KEY, DESK INTEGER)
                Table DESK (ID INTEGER PRIMARY KEY, REGION INTEGER)
                Table REGION (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))
                Join InBook(TRADE.BOOK = BOOK.ID)
                Join OfDesk(BOOK.DESK = DESK.ID)
                Join InRegion(DESK.REGION = REGION.ID)
            )
            ###Mapping
            Mapping m::M
            (
                *m::Trade: Relational
                {
                    ~mainTable [m::DB] TRADE
                    id: [m::DB] TRADE.ID, side: [m::DB] TRADE.SIDE,
                    place: [m::DB] @InBook > [m::DB] @OfDesk > [m::DB] @InRegion | REGION.NAME,
                    region: [m::DB] @InBook > [m::DB] @OfDesk > [m::DB] @InRegion,
                    desk: [m::DB] @InBook > [m::DB] @OfDesk
                }
                *m::Desk: Relational
                { ~mainTable [m::DB] DESK id: [m::DB] DESK.ID, trades: [m::DB] @OfDesk > [m::DB] @InBook }
                *m::Region: Relational
                {
                    ~mainTable [m::DB] REGION
                    id: [m::DB] REGION.ID, name: [m::DB] REGION.NAME,
                    trades: [m::DB] @InRegion > [m::DB] @OfDesk > [m::DB] @InBook
                }
            )
            ###Connection
            RelationalDatabaseConnection m::Connection
            { store: m::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime m::R { mappings: [ m::M ]; connections: [ m::DB: [ c: m::Connection ] ]; }
            """;

    private Sessions.Session session;

    @BeforeEach
    void setUp() {
        session = LaneFloor.backend().openSession();
        // trade 4's desk has no region, trade 5 no book; region 3 has a desk without a book, region 4 no desk
        for (String sql : List.of("DROP TABLE IF EXISTS TRADE", "DROP TABLE IF EXISTS BOOK", "DROP TABLE IF EXISTS DESK",
                "DROP TABLE IF EXISTS REGION", "CREATE TABLE TRADE (ID INTEGER, SIDE VARCHAR(4), BOOK INTEGER)",
                "INSERT INTO TRADE VALUES (1, 'BUY', 1), (2, 'SELL', 1), (3, 'BUY', 2), (4, 'SELL', 3), (5, 'BUY', NULL)",
                "CREATE TABLE BOOK (ID INTEGER, DESK INTEGER)", "INSERT INTO BOOK VALUES (1, 1), (2, 2), (3, 3)",
                "CREATE TABLE DESK (ID INTEGER, REGION INTEGER)",
                "INSERT INTO DESK VALUES (1, 1), (2, 2), (3, NULL), (4, 3)",
                "CREATE TABLE REGION (ID INTEGER, NAME VARCHAR(20))",
                "INSERT INTO REGION VALUES (1, 'EU'), (2, 'US'), (3, 'APAC'), (4, 'MEA')")) {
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
            "$t.place => EU; EU; US; null; null",
            "$t.region.name => EU; EU; US; null; null",
            "$t.region->isEmpty() => false; false; false; true; true",
            "$t.desk.id => 1; 1; 2; 3; null",
            "$t.region.trades->count() => 2; 2; 1; 0; 0",
            "$t.region.trades->filter(o|$o.side == 'SELL').id->max() => 2; 2; null; null; null"})
    void aTradeReadsItsRegion(String read, String answers) {
        assertEquals(answers, String.join("; ", Lean.run(MODEL, "m::Trade.all()->project(~[id: t|$t.id, v: t|" + read
                + "])->sort(~id->ascending())", "m::R", session).rows().stream()
                .map(r -> String.valueOf(r.get(1))).toList()));
    }

    @ParameterizedTest
    @CsvSource(delimiterString = " => ", value = {
            "$t.region->isEmpty() => [4, 5]",
            "$t.region->isNotEmpty() => [1, 2, 3]",
            "$t.region.name == 'EU' => [1, 2]",
            "$t.region.trades->exists(o|$o.side == 'SELL') => [1, 2]",
            "$t.desk.trades->exists(o|$o.region.name == 'US') => [3]"})
    void aFilterOnTheRegionKeepsATradeOnce(String condition, String kept) {
        assertEquals(kept, ids("m::Trade.all()->filter(t|" + condition + ")->project(~[id: t|$t.id])"));
    }

    @ParameterizedTest
    @CsvSource(delimiterString = " => ", value = {
            "$r.trades->isEmpty() => [3, 4]",
            "$r.trades->exists(t|$t.side == 'SELL') => [1]",
            "$r.trades->exists(t|$t.desk.trades->exists(o|$o.id == 2)) => [1]",
            "$r.trades->size() > 1 => [1]"})
    void aRegionReadsItsTrades(String condition, String kept) {
        assertEquals(kept, ids("m::Region.all()->filter(r|" + condition + ")->project(~[id: r|$r.id])"));
    }

    @Test
    void aFetchFollowsTheChainBothWays() {
        assertEquals("[{\"id\":3,\"region\":{\"name\":\"US\"}},{\"id\":4,\"region\":null},{\"id\":5,\"region\":null}]",
                fetched("m::Trade.all()->filter(t|$t.id > 2)", "m::Trade", "id, region{name}"));
        assertEquals("[{\"name\":\"US\",\"trades\":[{\"id\":3}]},{\"name\":\"APAC\",\"trades\":[]},"
                + "{\"name\":\"MEA\",\"trades\":[]}]",
                fetched("m::Region.all()->filter(r|$r.id > 1)", "m::Region", "name, trades{id}"));
    }

    private String ids(String query) {
        return Lean.run(MODEL, query, "m::R", session).rows().stream().map(r -> r.get(0)).sorted().toList().toString();
    }

    private String fetched(String objects, String type, String tree) {
        String of = "(#{" + type + "{" + tree + "}}#)";
        return Lean.run(MODEL, objects + "->graphFetch" + of + "->serialize" + of, "m::R", session).json();
    }
}
