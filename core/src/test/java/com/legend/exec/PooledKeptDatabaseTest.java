// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.RunControl;
import com.legend.base.RunScope;
import com.legend.executionplan.ExecutionPlan;
import com.legend.server.pool.CommonsConnectionPool;
import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A PROJECT'S IN-MEMORY DATABASE KEPT BY THE SHIPPED SERVER'S POOL (SPIKE, 2026-12-20, docs/designs/2026-12-20-commons-pool.md,
 * awaiting the owner's ruling): lite's own query run as the server runs it ({@code Lean.service}, the server's road,
 * {@link PlanSessions#PROJECT_DATABASES}), with Commons Pool installed as the server's main installs it. The database is
 * made once and answers every request after it; one idle past the idle close is closed by the library's evictor and
 * made again from the project's rows with the same answers; a setup's rows go with it; a request for it while another
 * holds it waits its turn and is refused busy past its door's wait. {@code KeptDatabaseIdleCloseTest} is the same on
 * the core's own keeper.
 */
class PooledKeptDatabaseTest {

    private ConnectionPool was;
    private CommonsConnectionPool pool;

    @BeforeEach
    void pooled() {
        pool = new CommonsConnectionPool(new CommonsConnectionPool.Settings(
                CommonsConnectionPool.Settings.DEFAULT.connections(), Duration.ofMillis(300),
                CommonsConnectionPool.Settings.DEFAULT.lifetime(), Duration.ZERO));
        was = ConnectionPool.use(pool);
    }

    @AfterEach
    void poolBack() {
        pool.close();
        ConnectionPool.use(was);
    }

    private static final String PARTY = """
            Class pooled::Party { id: Integer[1]; name: String[1]; }
            ###Relational
            Database pooled::PartyDB ( Schema PARTY ( Table PARTY (ID INTEGER PRIMARY KEY, NAME VARCHAR(200)) ) )
            ###Mapping
            Mapping pooled::PartyMapping
            (
              *pooled::Party: Relational
              {
                ~primaryKey ([pooled::PartyDB] PARTY.PARTY.ID)
                ~mainTable [pooled::PartyDB] PARTY.PARTY
                id: [pooled::PartyDB] PARTY.PARTY.ID,
                name: [pooled::PartyDB] PARTY.PARTY.NAME
              }
            )
            ###Connection
            RelationalDatabaseConnection pooled::Conn { store: pooled::PartyDB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime pooled::RT { mappings: [ pooled::PartyMapping ]; connections: [ pooled::PartyDB: [ db: pooled::Conn ] ]; }
            ###Data
            Data pooled::PartyData
            {
              Relational
              #{
                PARTY.PARTY:
                  'ID,NAME\\n1,Meridian Capital\\n2,Halberd Securities\\n';
              }#
            }
            """;

    private static final String QUERY = "|pooled::Party.all()->project(~[name: p|$p.name])->sort(~name->ascending())";

    private static List<Object> names() {
        return Lean.service(PARTY, QUERY, "pooled::RT").rows().stream().map(r -> r.get(0)).toList();
    }

    private static ExecutionPlan.Target target() {
        return com.legend.planner.PlanMaker.runtimeTarget(com.legend.Compiler.compileModel(PARTY), "pooled::RT");
    }

    /** The database the server's road lends for {@code target}, given back at once: what is returned names it. */
    private static Sessions.Session kept(ExecutionPlan.Target target) {
        try (Sessions.Session turn = PlanSessions.PROJECT_DATABASES.open(target)) {
            return Sessions.root(turn);
        }
    }

    private void evictIdle() throws Exception {
        Thread.sleep(400);   // past the 300 ms idle close
        pool.evict();
    }

    @Test
    void aDatabaseIsMadeOnce_closedWhenIdle_andMadeAgainWithTheSameAnswers() throws Exception {
        ExecutionPlan.Target target = target();
        List<Object> first = names();
        assertEquals(List.of("Halberd Securities", "Meridian Capital"), first);
        Sessions.Session made = kept(target);
        assertFalse(Sessions.closed(made), "kept after the request that made it");
        assertEquals(first, names(), "asked again");
        assertSame(made, kept(target), "the same database answered: it was not made again");
        evictIdle();
        assertTrue(Sessions.closed(made), "idle past the idle close: closed by the library's evictor");
        assertEquals(first, names(), "made again from the project's rows: the same answers");
        Sessions.Session again = kept(target);
        assertNotSame(made, again);
        assertFalse(Sessions.closed(again));
    }

    /** A setup that adds its rows again each time it runs on the same database. */
    private static final String ADDS = """
            Class pooled2::P { id: Integer[1]; }
            ###Relational
            Database pooled2::DB ( Table T (ID INTEGER PRIMARY KEY) )
            ###Mapping
            Mapping pooled2::M ( pooled2::P: Relational { ~mainTable [pooled2::DB]T id: [pooled2::DB]T.ID } )
            ###Connection
            RelationalDatabaseConnection pooled2::C { store: pooled2::DB; type: H2; specification: LocalH2 {
                testDataSetupSqls: ['CREATE TABLE IF NOT EXISTS T(ID INT)', 'INSERT INTO T VALUES (1)'];
            }; auth: DefaultH2; }
            ###Runtime
            Runtime pooled2::RT { mappings: [pooled2::M]; connections: [ pooled2::DB: [ c: pooled2::C ] ]; }
            """;

    private static List<List<Object>> added() {
        return Lean.service(ADDS, "|pooled2::P.all()->project(~[id: p|$p.id])", "pooled2::RT").rows();
    }

    @Test
    void whatASetupLeftIsGoneWithTheDatabaseClosedForBeingIdle() throws Exception {
        assertEquals(List.of(List.of(1L)), added());
        assertEquals(List.of(List.of(1L), List.of(1L)), added(), "the setup run again on the kept database");
        evictIdle();
        assertEquals(List.of(List.of(1L)), added(), "the database made again: the setup's rows once");
    }

    /** While one request holds the project's database, another waits its turn and is refused busy past its door's
     *  wait, in the keeper's words; once the first gives it back, the other is lent the same database. */
    @Test
    void aRequestForADatabaseAnotherHoldsIsRefusedBusyPastItsWait() throws Exception {
        ExecutionPlan.Target target = target();
        names();
        try (Sessions.Session held = PlanSessions.PROJECT_DATABASES.open(target)) {
            AtomicReference<Throwable> refused = new AtomicReference<>();
            Thread other = Thread.ofPlatform().start(() -> {
                try (var serving = RunScope.serving(new RunControl().busyAfter(Duration.ofMillis(200)));
                        Sessions.Session s = PlanSessions.PROJECT_DATABASES.open(target)) {
                    refused.set(new AssertionError("lent while another held it"));
                } catch (Throwable t) {
                    refused.set(t);
                }
            });
            other.join(10_000);
            assertTrue(refused.get() instanceof com.legend.error.Busy, String.valueOf(refused.get()));
            assertTrue(refused.get().getMessage().startsWith(
                    "the database this request reads is in another request's use"), refused.get().getMessage());
            Sessions.Session database = Sessions.root(held);
            held.close();
            assertSame(database, kept(target), "given back: lent to the next request");
        }
    }
}
