// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.RunControl;
import com.legend.error.DataError;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;
import com.legend.testing.EmbeddedPostgres;
import com.legend.testing.SilentNetwork;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
    Db database() {
        databases.add(TestBackends.of(DatabaseType.Postgres).openWorkspaceSession());
        return new Db("type: Postgres; specification: Static { name: '" + server().texts("SELECT current_database()")
                .getFirst().getFirst() + "'; host: '127.0.0.1'; port: " + EmbeddedPostgres.shared().port()
                + "; }; auth: Test;", null);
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

    /** A table that keeps every version has an index of its current rows alone, made with it and once; an appended one's
     *  rows are all current, and it has none. */
    @Test
    void currentRowsHaveAnIndexOfTheirOwn() throws Exception {
        Db database = database();
        Project p = new Project(database, "t::Snap", "Snapshot<CSV> writeMode=BatchMilestoned",
                "[ T( ID: BigInt[1], 'Free Text': Varchar(9)[1] ) pk=[ ID, 'Free Text' ]; ]", "");
        p.load(null, "T", "ID,Free Text\n1,a\n");
        p.load(null, "T", "ID,Free Text\n2,a\n");
        new Project(database, "t::One", "[ APPENDED( ID: BigInt ); ]").load(null, "APPENDED", "ID\n1\n");
        assertEquals(List.of("CREATE INDEX \"t_id_free text_idx\" ON public.t USING btree (id, \"free text\") WHERE"
                + " (lake_out_id = 999999999)", "CREATE UNIQUE INDEX t_pkey ON public.t USING btree (id, \"free text\","
                + " lake_in_id)"), p.rows("SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' AND tablename IN"
                        + " ('t', 'appended') ORDER BY 1"));
    }

    /** The load signs in as the user, and with the password, its environment holds by the names the connection gives them:
     *  a server that asks for a password refuses another one, and what lands is that user's. */
    @Test
    void aLoadSignsInAsItsEnvironmentSays() throws Exception {
        Db open = database();
        for (String made : List.of("CREATE ROLE loader LOGIN PASSWORD 'its secret'",
                "GRANT CREATE ON SCHEMA public TO loader")) {
            server().execute(made);
        }
        Path rules = Path.of(server().texts("SHOW hba_file").getFirst().getFirst());
        Files.writeString(rules, "host all loader 127.0.0.1/32 scram-sha-256\n" + Files.readString(rules));
        List<List<String>> read = server().texts("SELECT pg_conf_load_time()");
        server().texts("SELECT pg_reload_conf()");
        while (server().texts("SELECT pg_conf_load_time()").equals(read)) {
            Thread.onSpinWait();
        }
        Planned load = new Project(signingIn(open), "t::One",
                "[ T( ID: BigInt ); ]").planned(null, "T", "ID\n1\n");
        Project p = new Project(open, "t::One", "[ T( ID: BigInt ); ]");
        String said = String.valueOf(assertThrows(DataError.class, () -> load.run(new RunControl(), Map.of("LAKE_USER",
                "loader", "LAKE_PASSWORD", "another"))).getMessage());
        assertTrue(said.contains("password authentication failed for user \"loader\""), said);
        assertEquals(List.of(), p.everything());
        assertEquals(List.of("T,1,false,1,1,0,0"), load.run(new RunControl(), Map.of("LAKE_USER", "loader", "LAKE_PASSWORD",
                "its secret")));
        assertEquals(List.of("batch_lock,loader", "batch_metadata,loader", "t,loader"), p.rows("SELECT tablename, tableowner"
                + " FROM pg_tables WHERE schemaname = 'public' ORDER BY 1"));
    }

    /** A run stopped while the server is reading its file's bytes: the copy is cancelled, nothing is left, and the
     *  connection is lent again with nothing of the load's on it. */
    @Test
    void aLoadStoppedWhileItsFileIsSentLeavesNothing() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt, NAME: String ); ]");
        RunControl control = new RunControl();
        CompletableFuture<List<String>> running = whileItsFileIsSent(p, control, Map.of());
        control.stop(RunControl.Reason.GONE);
        assertInstanceOf(RunControl.Stopped.class, assertThrows(ExecutionException.class, () -> running.get(20,
                TimeUnit.SECONDS)).getCause());
        assertEquals(List.of(), p.everything());
        assertEquals(List.of("0,ISO, MDY"), p.rows("SELECT count(*), current_setting('datestyle') FROM pg_class WHERE"
                + " relnamespace = pg_my_temp_schema()"));
        assertEquals(List.of("T,1,false,1,1,0,0"), p.load(null, "T", "ID,NAME\n1,\n"));
    }

    /** The network goes silent while the server is reading a file's bytes, where no cancel arrives: the load ends when
     *  its connection is cut, and nothing is left. */
    @Test
    void aLoadOnASilentNetworkEndsWhenItsConnectionIsCut() throws Exception {
        Db open = database();
        endsOnceCut(open, open, Map.of());
    }

    /** The same of a load that signs in, whose connection is its own and no pool's. */
    @Test
    void aSignedInLoadOnASilentNetworkEndsWhenItsConnectionIsCut() throws Exception {
        Db open = database();
        String user = server().texts("SELECT current_user").getFirst().getFirst();
        endsOnceCut(open, signingIn(open), Map.of("LAKE_USER", user, "LAKE_PASSWORD", "not asked for"));
    }

    /** {@code open}, signed in to as the environment says. */
    private static Db signingIn(Db open) {
        return new Db(open.body().replace("auth: Test;", "auth: UserNamePassword { baseVaultReference: 'LAKE_';"
                + " userNameVaultReference: 'USER'; passwordVaultReference: 'PASSWORD'; };"), null);
    }

    /** A load into {@code database}, reached as {@code loaded} says, ends once cut; what it left is read as
     *  {@code database} says. */
    private void endsOnceCut(Db database, Db loaded, Map<String, String> environment) throws Exception {
        int port = EmbeddedPostgres.shared().port();
        try (SilentNetwork network = new SilentNetwork(port)) {
            Project p = new Project(new Db(loaded.body().replace("port: " + port, "port: " + network.port()), null),
                    "t::One", "[ T( ID: BigInt, NAME: String ); ]");
            Project read = new Project(database, "t::One", "[ T( ID: BigInt, NAME: String ); ]");
            RunControl control = new RunControl();
            CompletableFuture<List<String>> running = whileItsFileIsSent(p, control, environment);
            network.silence();
            assertThrows(TimeoutException.class, () -> running.get(500, TimeUnit.MILLISECONDS));
            control.mark(RunControl.Reason.GONE);
            control.cutHeld();
            assertInstanceOf(RunControl.Stopped.class, assertThrows(ExecutionException.class, () -> running.get(20,
                    TimeUnit.SECONDS)).getCause());
            network.restore();
            assertEquals(List.of(), read.everything());
            assertEquals(List.of("T,1,false,1,1,0,0"), p.planned(null, "T", "ID,NAME\n1,\n").run(new RunControl(),
                    environment));
        }
    }

    /** A load of {@code p}'s, its run {@code control}'s, once the server is reading its file's bytes. */
    private CompletableFuture<List<String>> whileItsFileIsSent(Project p, RunControl control,
            Map<String, String> environment) throws Exception {
        StringBuilder rows = new StringBuilder("ID,NAME\n");
        for (int i = 0; i < 1_000_000; i++) {
            rows.append(i).append(",a name long enough to take a while\n");
        }
        Planned load = p.planned(null, "T", rows.toString());
        CompletableFuture<List<String>> running = CompletableFuture.supplyAsync(() -> {
            try {
                return load.run(control, environment);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        while (!running.isDone() && server().texts("SELECT datname FROM pg_stat_progress_copy WHERE bytes_processed > 0")
                .isEmpty()) {
            Thread.onSpinWait();
        }
        return running;
    }
}
