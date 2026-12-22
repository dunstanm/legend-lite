// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.RunControl;
import com.legend.error.DataError;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;
import com.legend.testing.EmbeddedPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link HistoryLoads} on a Postgres server, which is sent each file's bytes. */
class HistoryLoadsPostgresTest extends HistoryLoads {

    private final List<Sessions.Session> databases = new ArrayList<>();

    @Override
    DatabaseType type() {
        return DatabaseType.Postgres;
    }

    /** The connection names no user, so its driver signs in as the account this test runs as: the server's own, which
     *  the target's {@code user.name} says. */
    @Override
    String database() {
        databases.add(TestBackends.of(DatabaseType.Postgres).openWorkspaceSession());
        return "type: Postgres; specification: Static { name: '" + server().texts("SELECT current_database()").getFirst()
                .getFirst() + "'; host: '127.0.0.1'; port: " + EmbeddedPostgres.shared().port() + "; }; auth: Test;";
    }

    private Fixture server() {
        return Fixture.on(databases.getLast());
    }

    @AfterEach
    void drop() {
        databases.forEach(Sessions.Session::close);
    }

    @Override
    void landed(int loads) {
        assertEquals(6, loads, "each waited for the one before it");
    }

    @Test
    void itsReaderRefusesTheReadersOwn() {
        for (String file : READERS_OWN.keySet()) {
            String said = String.valueOf(assertThrows(DataError.class, () -> readersOwn(file), file).getMessage());
            assertTrue(said.startsWith("the file 'T-"), said);
        }
        String said = String.valueOf(assertThrows(DataError.class, () -> readersOwn("ID\na\nb\n\\.\nc\n")).getMessage());
        assertTrue(said.contains("line 4 is only \\."), said);
    }

    /** A decimal that is no number, which a Postgres column would keep and no query could answer. */
    @Test
    void aDecimalThatIsNoNumberIsRefused() {
        Project p = new Project(database(), "t::One", "[ T( PX: Decimal(10,2) ); ]");
        assertTrue(String.valueOf(assertThrows(DataError.class, () -> p.load(null, "T", "PX\n1.5\nNaN\n")).getMessage())
                .startsWith("the file 'T-"));
        assertEquals(List.of(), p.everything());
    }

    /** A run stopped while the server is reading its file's bytes: the copy is cancelled, nothing is left, and the
     *  connection is lent again with nothing of the load's on it. */
    @Test
    void aLoadStoppedWhileItsFileIsSentLeavesNothing() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt, NAME: String ); ]");
        StringBuilder rows = new StringBuilder("ID,NAME\n");
        for (int i = 0; i < 1_000_000; i++) {
            rows.append(i).append(",a name long enough to take a while\n");
        }
        Planned load = p.planned(null, "T", rows.toString());
        RunControl control = new RunControl();
        CompletableFuture<List<String>> running = CompletableFuture.supplyAsync(() -> {
            try {
                return load.run(control);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        while (!running.isDone() && server().texts("SELECT datname FROM pg_stat_progress_copy WHERE bytes_processed > 0")
                .isEmpty()) {
            Thread.onSpinWait();
        }
        control.stop(RunControl.Reason.GONE);
        assertInstanceOf(RunControl.Stopped.class, assertThrows(ExecutionException.class, () -> running.get(20,
                TimeUnit.SECONDS)).getCause());
        assertEquals(List.of(), p.everything());
        assertEquals(List.of("0,ISO, MDY"), p.rows("SELECT count(*), current_setting('datestyle') FROM pg_class WHERE"
                + " relnamespace = pg_my_temp_schema()"));
        assertEquals(List.of("T,1,false,1,1"), p.load(null, "T", "ID,NAME\n1,\n"));
    }
}
