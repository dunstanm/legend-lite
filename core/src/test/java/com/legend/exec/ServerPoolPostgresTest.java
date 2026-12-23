// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.executionplan.PlannedSql;
import com.legend.model.ConnectionDefinition;
import com.legend.testbackend.TestBackend;
import com.legend.testbackend.TestBackends;
import com.legend.testing.EmbeddedPostgres;
import com.legend.testing.SilentNetwork;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A SERVER DATABASE'S POOL (the serving path's step 6, pooling; PR #276; the user, 2026-12-13, "Yes": a connection set
 * up once as it is opened, and no reset): the keeper's connections to a PostgreSQL database a connection declares. A
 * connection is set up by its target's session statements (the time zone) once, as it is opened, and the setup holds
 * for its life, a rollback included; a request leaves nothing on it but what its transaction held, which its end takes
 * back, so lite's own query leaves the connection as it was lent; one a program sent its own SQL on is closed; the
 * driver's statements prepared on the server stay prepared for the next request; one the server killed is not lent; a
 * full pool answers busy after its wait; one past its lifetime or idle past the idle close is closed. Each test its own
 * database, so its own pool (a pool is the URL's and its setup's), but the one that runs lite's query.
 *
 * <p>SPIKE (2026-12-20, docs/designs/2026-12-20-commons-pool.md, awaiting the owner's ruling): the pool is the shipped
 * server's, Commons Pool's ({@link ConnectionPool}), installed for each test with the keeper's limits, its
 * evictor run by the test; the rules are the keeper's pool's, and these are its tests, plus a stop that ends a
 * borrow's wait and a close that fails as a connection is given back.
 */
class ServerPoolPostgresTest {

    private static final AtomicInteger DATABASES = new AtomicInteger();

    /** The session statements Postgres's dialect declares, as a plan's target carries them: a pooled connection's
     *  setup. */
    private static final List<PlannedSql> OPENING = PlannedSql.allFromPlan(
            com.legend.database.Databases.dialect(ConnectionDefinition.DatabaseType.Postgres).sessionSetup());

    /** A connection as it was opened: auto-commit, the setup's setting and the driver's own, no temporary table. */
    private static final String AS_OPENED = "autocommit true; settings set TimeZone,application_name; temporary tables 0";

    /** The keeper's limits, the evictor run by the test. */
    private static final ConnectionPool.Settings LIMITS = new ConnectionPool.Settings(
            ConnectionPool.Settings.DEFAULT.connections(), ConnectionPool.Settings.DEFAULT.idle(),
            ConnectionPool.Settings.DEFAULT.lifetime(), Duration.ZERO, ConnectionPool.Settings.DEFAULT.most());

    private ConnectionPool was;
    private ConnectionPool pool;

    @BeforeEach
    void pooled() {
        pooled(LIMITS);
    }

    /** A pool with {@code settings} installed, in place of the test's last. */
    private void pooled(ConnectionPool.Settings settings) {
        if (pool != null) {
            pool.close();
        }
        pool = new ConnectionPool(settings);
        ConnectionPool before = ConnectionPool.use(pool);
        if (was == null) {
            was = before;
        }
    }

    @AfterEach
    void poolBack() {
        pool.close();
        ConnectionPool.use(was);
    }

    /** A database of the test's own, and its URL as the platform's server reaches it. */
    private static String database() throws SQLException {
        String name = "pool_" + DATABASES.incrementAndGet() + "_" + ProcessHandle.current().pid();
        try (Connection admin = DriverManager.getConnection(EmbeddedPostgres.shared().jdbcUrl("postgres"));
                Statement st = admin.createStatement()) {
            st.execute("CREATE DATABASE " + name);
        }
        return EmbeddedPostgres.shared().jdbcUrl(name);
    }

    private static Sessions.Session borrow(String url) throws SQLException {
        return Sessions.pooled(url, PostgresConnector.INSTANCE, Sessions.SERVER_CONNECTIONS, OPENING);
    }

    private static int backend(Connection c) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT pg_backend_pid()")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private static String one(Connection c, String query) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(query)) {
            assertTrue(rs.next(), query);
            return rs.getString(1);
        }
    }

    private static void run(Connection c, String statement) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(statement);
        }
    }

    /** What a request may leave on a connection, read: auto-commit, the settings changed in the session (none but
     *  the setup's, and the driver's own name, which PgJDBC sets with a {@code SET} of its own as it connects, where it
     *  is not told the server is 9.0 or later), and the session's temporary tables. */
    private static String leftOn(Connection c) throws SQLException {
        return "autocommit " + c.getAutoCommit()
                + "; settings set " + one(c, "SELECT coalesce(string_agg(name, ',' ORDER BY name), '') FROM pg_settings"
                        + " WHERE source = 'session'")
                + "; temporary tables " + one(c, "SELECT count(*) FROM pg_class"
                        + " WHERE relnamespace = pg_my_temp_schema()");
    }

    @Test
    void aConnectionIsSetUpOnceAsItOpens_andTheSetupHoldsForItsLife() throws SQLException {
        assertEquals(List.of("SET TimeZone='UTC'"), OPENING.stream().map(PlannedSql::text).toList());
        String url = database();
        long setUps = StatementOrigin.counted(StatementOrigin.SESSION);
        int first;
        try (Sessions.Session b = borrow(url)) {
            Connection c = b.connection();
            first = backend(c);
            assertTrue(b.state().openedWith(List.of("SET TimeZone='UTC'")), "the runner sends it no more");
            assertEquals("UTC", one(c, "SHOW TimeZone"));
            // a rollback keeps it: it was set outside any transaction
            c.setAutoCommit(false);
            run(c, "SET LOCAL statement_timeout = 1234");
            c.rollback();
            c.setAutoCommit(true);
            assertEquals("UTC", one(c, "SHOW TimeZone"));
        }
        try (Sessions.Session b = borrow(url)) {
            Connection c = b.connection();
            assertEquals(first, backend(c), "the same connection, lent again");
            assertEquals("UTC", one(c, "SHOW TimeZone"));
            assertEquals(AS_OPENED, leftOn(c));
        }
        assertEquals(setUps + 1, StatementOrigin.counted(StatementOrigin.SESSION),
                "one setup for the connection, two requests on it");
    }

    @Test
    void aConnectionGivenBackHasItsTransactionEnded() throws SQLException {
        String url = database();
        try (Sessions.Session b = borrow(url)) {
            Connection c = b.connection();
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE kept_rows(x int)");
                c.setAutoCommit(false);
                st.execute("INSERT INTO kept_rows VALUES (1)");
            }
            // given back with its transaction open
        }
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url));
        try (Sessions.Session b = borrow(url)) {
            Connection c = b.connection();
            assertEquals("0", one(c, "SELECT count(*) FROM kept_rows"), "the open transaction rolled back");
            assertEquals(AS_OPENED, leftOn(c));
        }
    }

    /** A program's own SQL (executeInDb's script) may leave anything on its connection: it is closed, not lent again
     *  (the user, 2026-12-13: "it's okay if executeInDb is special case"). */
    @Test
    void aConnectionAProgramSentItsOwnSqlOnIsClosed() throws SQLException {
        String url = database();
        int first;
        try (Sessions.Session b = borrow(url)) {
            first = backend(b.connection());
            b.state().programsOwnSqlSent();
            run(b.connection(), "SET statement_timeout = 1234");
        }
        assertEquals(0, pool.open(Sessions.SERVER_CONNECTIONS, url));
        try (Sessions.Session b = borrow(url)) {
            assertNotEquals(first, backend(b.connection()));
            assertEquals("0", one(b.connection(), "SHOW statement_timeout"));
        }
    }

    /** Lite's own query, run as the server runs it (on the connection the runtime declares, from the pool), leaves its
     *  connection as it was lent: only the setup on it, no transaction, no temporary table; and a second query on it
     *  sends no setup. */
    @Test
    void litesOwnQueryLeavesNothingOnItsConnectionButItsSetup() throws Exception {
        TestBackend postgres = TestBackends.of(ConnectionDefinition.DatabaseType.Postgres);
        loginRole(postgres);
        String model = """
                ###Relational
                Database store::PgDB ( Table T ( ID INTEGER PRIMARY KEY ) )

                ###Connection
                RelationalDatabaseConnection store::PgConn {
                    %s
                }

                ###Runtime
                Runtime test::PgRuntime {
                    mappings: [ ];
                    connections: [ store::PgDB: [ environment: store::PgConn ] ];
                }
                """.formatted(postgres.connectionBody());
        Set<String> before = new HashSet<>(pool.firsts(Sessions.SERVER_CONNECTIONS));
        String answered = com.legend.testing.Lean.service(model, "#SQL{select 41 + 1 as answer}#", "test::PgRuntime")
                .rows().toString();
        assertEquals("[[42]]", answered);
        Set<String> urls = new HashSet<>(pool.firsts(Sessions.SERVER_CONNECTIONS));
        urls.removeAll(before);
        assertEquals(1, urls.size(), "the query's connection pooled: " + urls);
        String url = urls.iterator().next();
        long setUps = StatementOrigin.counted(StatementOrigin.SESSION);
        assertEquals("[[42]]", com.legend.testing.Lean.service(model, "#SQL{select 41 + 1 as answer}#",
                "test::PgRuntime").rows().toString());
        assertEquals(setUps, StatementOrigin.counted(StatementOrigin.SESSION), "no setup sent on a pooled connection");
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url));
        try (Sessions.Session b = borrow(url)) {
            assertEquals(AS_OPENED, leftOn(b.connection()));
        }
    }

    /** The arm's connection sends no user, so the driver logs in as the operating-system account: a login role for it
     *  on the test's own server (PostgresArmTest's). */
    private static void loginRole(TestBackend postgres) throws SQLException {
        String account = System.getProperty("user.name");
        try (Connection admin = postgres.open();
                PreparedStatement exists = admin.prepareStatement("SELECT 1 FROM pg_roles WHERE rolname = ?")) {
            exists.setString(1, account);
            try (ResultSet r = exists.executeQuery()) {
                if (!r.next()) {
                    try (Statement create = admin.createStatement()) {
                        create.execute("CREATE ROLE \"" + account.replace("\"", "\"\"") + "\" LOGIN");
                    }
                }
            }
        }
    }

    /** The driver's statements prepared on the server (past its threshold, five uses) stay prepared on the connection
     *  for the next request: nothing resets them. */
    @Test
    void aStatementPreparedOnTheServerStaysPreparedForTheNextRequest() throws SQLException {
        String url = database();
        for (int round = 0; round < 2; round++) {
            try (Sessions.Session b = borrow(url)) {
                if (round == 1) {
                    assertTrue(Integer.parseInt(one(b.connection(), "SELECT count(*) FROM pg_prepared_statements"
                            + " WHERE statement LIKE '%::int + 1%'")) > 0, "prepared by the request before");
                }
                for (int i = 0; i < 10; i++) {
                    try (PreparedStatement ps = b.connection().prepareStatement("SELECT ?::int + 1")) {
                        ps.setInt(1, i);
                        try (ResultSet rs = ps.executeQuery()) {
                            assertTrue(rs.next());
                            assertEquals(i + 1, rs.getInt(1));
                        }
                    }
                }
            }
        }
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url));
    }

    @Test
    void aConnectionTheServerKilledIsNotLent() throws Exception {
        String url = database();
        int killed;
        try (Sessions.Session b = borrow(url)) {
            killed = backend(b.connection());
        }
        try (Connection admin = DriverManager.getConnection(EmbeddedPostgres.shared().jdbcUrl("postgres"));
                Statement st = admin.createStatement()) {
            st.execute("SELECT pg_terminate_backend(" + killed + ")");
        }
        Thread.sleep(700);   // past the half second a connection given back is lent without asking
        try (Sessions.Session b = borrow(url)) {
            assertNotEquals(killed, backend(b.connection()));
            assertEquals("UTC", one(b.connection(), "SHOW TimeZone"), "the new one set up as it opened");
        }
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url), "the dead one closed, one open");
    }

    @Test
    void aFullPoolAnswersBusyAfterItsWait() throws SQLException {
        pooled(new ConnectionPool.Settings(1, LIMITS.idle(), LIMITS.lifetime(), Duration.ZERO, LIMITS.most()));
        String url = database();
        // the request's door names its wait before busy on its run's control (D13, ruled 2026-12-15)
        try (Sessions.Session held = borrow(url);
                var serving = com.legend.base.RunScope.serving(
                        new com.legend.base.RunControl().busyAfter(Duration.ofMillis(200)))) {
            long start = System.nanoTime();
            var busy = assertThrows(com.legend.error.Busy.class, () -> borrow(url));
            long waited = Duration.ofNanos(System.nanoTime() - start).toMillis();
            assertTrue(waited >= 190 && waited < 2_000, "waited " + waited + " ms");
            assertTrue(busy.getMessage().contains("in other requests' use (1)"), busy.getMessage());
            assertEquals("1", one(held.connection(), "SELECT 1"));
        }
        try (Sessions.Session b = borrow(url)) {
            assertEquals("1", one(b.connection(), "SELECT 1"));
        }
    }

    @Test
    void aConnectionPastItsLifetimeIsClosedWhenGivenBack() throws SQLException {
        pooled(new ConnectionPool.Settings(LIMITS.connections(), LIMITS.idle(), Duration.ZERO, Duration.ZERO,
                LIMITS.most()));
        String url = database();
        int first;
        try (Sessions.Session b = borrow(url)) {
            first = backend(b.connection());
        }
        assertEquals(0, pool.open(Sessions.SERVER_CONNECTIONS, url));
        try (Sessions.Session b = borrow(url)) {
            assertNotEquals(first, backend(b.connection()));
        }
    }

    @Test
    void theEvictorClosesAConnectionIdlePastTheIdleClose() throws Exception {
        pooled(new ConnectionPool.Settings(LIMITS.connections(), Duration.ofMillis(300), LIMITS.lifetime(),
                Duration.ZERO, LIMITS.most()));
        String url = database();
        try (Sessions.Session b = borrow(url)) {
            assertEquals("1", one(b.connection(), "SELECT 1"));
        }
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url));
        pool.evict();
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url), "not idle for the idle close");
        Thread.sleep(400);
        pool.evict();
        assertEquals(0, pool.open(Sessions.SERVER_CONNECTIONS, url));
    }

    /** A borrow waiting for a full pool, its run naming no busy wait (it waits its turn), ends when its run is
     *  stopped, at once and not at a timeout, and its thread carries no interrupt out of the wait (one would close a
     *  driver's NIO channel); the connection held is untouched. */
    @Test
    void aStopEndsABorrowsWaitAndLeavesNoInterrupt() throws Exception {
        pooled(new ConnectionPool.Settings(1, LIMITS.idle(), LIMITS.lifetime(), Duration.ZERO, LIMITS.most()));
        String url = database();
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        try (Sessions.Session held = borrow(url);
                var serving = com.legend.base.RunScope.serving(control)) {
            Thread stopper = Thread.ofPlatform().start(() -> {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    return;
                }
                control.stop(com.legend.base.RunControl.Reason.GONE);
            });
            long start = System.nanoTime();
            assertThrows(com.legend.base.RunControl.Stopped.class, () -> borrow(url));
            long waited = Duration.ofNanos(System.nanoTime() - start).toMillis();
            stopper.join();
            assertTrue(waited >= 190 && waited < 1_000, "ended " + waited + " ms in, at the stop");
            assertTrue(!Thread.currentThread().isInterrupted(), "no interrupt carried out of the wait");
            assertEquals("1", one(held.connection(), "SELECT 1"));
        }
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url));
    }

    /** A stop that comes while the borrow is in the driver, opening a connection, does not interrupt it (a driver's
     *  NIO channel closes on an interrupt): the open ends, the thread carries no interrupt, and the run stops at its
     *  next statement. */
    @Test
    void aStopWhileTheBorrowOpensDoesNotInterruptTheDriver() throws Exception {
        String url = database();
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        java.util.concurrent.atomic.AtomicBoolean interruptedInDriver = new java.util.concurrent.atomic.AtomicBoolean();
        ConnectionPool.Opener<Connection, SQLException> slow = () -> {
            try {
                Thread.sleep(300);   // stands for a connect's round trips; a sleep fails on an interrupt
            } catch (InterruptedException e) {
                interruptedInDriver.set(true);
                Thread.currentThread().interrupt();
            }
            return DriverManager.getConnection(url, PostgresConnector.INSTANCE.serverAccess());
        };
        Thread stopper = Thread.ofPlatform().start(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
            control.stop(com.legend.base.RunControl.Reason.GONE);
        });
        ConnectionPool.Lent<Connection> lent = pool.borrow(Sessions.SERVER_CONNECTIONS, ConnectionPool.Key.of(url, List.of("")), slow, control);
        stopper.join();
        try {
            assertTrue(!interruptedInDriver.get(), "the driver's open was not interrupted");
            assertTrue(!Thread.currentThread().isInterrupted(), "no interrupt carried out of the borrow");
            assertEquals("1", one(lent.held(), "SELECT 1"));
        } finally {
            lent.giveBack(true);
        }
    }

    /** Requests waiting for a full pool are served in the order they asked. */
    @Test
    void waitersAreServedInTheOrderTheyAsked() throws Exception {
        pooled(new ConnectionPool.Settings(1, LIMITS.idle(), LIMITS.lifetime(), Duration.ZERO, LIMITS.most()));
        String url = database();
        List<Integer> served = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        List<Thread> waiters = new java.util.ArrayList<>();
        try (Sessions.Session held = borrow(url)) {
            for (int i = 0; i < 4; i++) {
                int n = i;
                waiters.add(Thread.ofPlatform().start(() -> {
                    try (Sessions.Session b = borrow(url)) {
                        served.add(n);
                        Thread.sleep(20);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }));
                Thread.sleep(50);   // each asks after the one before
            }
        }
        for (Thread t : waiters) {
            t.join();
        }
        assertEquals(List.of(0, 1, 2, 3), served);
    }

    /** A connection whose close fails unchecked as it is given back (a driver's bug) fails nothing: the request's
     *  answer is produced by then; its count is freed, and the pool lends on. */
    @Test
    void aCloseThatFailsAsAConnectionIsGivenBackFailsNothing() throws SQLException {
        String url = database();
        java.util.concurrent.atomic.AtomicInteger closes = new java.util.concurrent.atomic.AtomicInteger();
        ConnectionPool.Key key = ConnectionPool.Key.of(url, List.of(""));
        ConnectionPool.Lent<Connection> lent = pool.<Connection, SQLException>borrow(Sessions.SERVER_CONNECTIONS, key, () -> closeFailing(DriverManager.getConnection(url,
                PostgresConnector.INSTANCE.serverAccess()), closes), null);
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url));
        lent.giveBack(false);
        assertEquals(1, closes.get(), "closed");
        assertEquals(0, pool.open(Sessions.SERVER_CONNECTIONS, url), "its count freed");
        ConnectionPool.Lent<Connection> next = pool.<Connection, SQLException>borrow(Sessions.SERVER_CONNECTIONS, key, () -> DriverManager.getConnection(url,
                PostgresConnector.INSTANCE.serverAccess()), null);
        assertEquals("1", one(next.held(), "SELECT 1"));
        next.giveBack(true);
    }

    /** {@code real}, whose close closes it and then fails unchecked, counted in {@code closes}. */
    private static Connection closeFailing(Connection real, java.util.concurrent.atomic.AtomicInteger closes) {
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(ServerPoolPostgresTest.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close")) {
                        real.close();
                        closes.incrementAndGet();
                        throw new IllegalStateException("a driver's close failing unchecked");
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** A session the platform opens on a declared PostgreSQL server takes its connection from the pool, set up by its
     *  target's session statements, and gives it back when it closes; two setups never share a pool. */
    @Test
    void aSessionOnADeclaredServerIsPooledAndSetUpByItsTarget() throws SQLException {
        assertTrue(PostgresConnector.INSTANCE.pooled());
        assertTrue(!PostgresConnector.INSTANCE.serverAccess().isEmpty(), "Postgres's login is bounded");
        String url = database();
        Sessions.Opening.Url opening = new Sessions.Opening.Url(url);
        int first;
        try (Sessions.Session s = Sessions.open(opening, PostgresConnector.INSTANCE, null, false, OPENING)) {
            first = backend(s.connection());
        }
        try (Sessions.Session s = Sessions.open(opening, PostgresConnector.INSTANCE, null, false, OPENING)) {
            assertEquals(first, backend(s.connection()));
        }
        assertEquals(1, pool.open(Sessions.SERVER_CONNECTIONS, url));
        try (Sessions.Session s = Sessions.open(opening, PostgresConnector.INSTANCE, null, false,
                PlannedSql.allFromPlan(List.of("SET TimeZone='Asia/Tokyo'")))) {
            assertNotEquals(first, backend(s.connection()), "another setup, another pool");
            assertEquals("Asia/Tokyo", one(s.connection(), "SHOW TimeZone"));
        }
        assertEquals(2, pool.open(Sessions.SERVER_CONNECTIONS, url));
    }

    /** A stopped run's thread waiting on a silent network, where no cancel arrives, for its rows. */
    @Test
    void aReadOnASilentNetworkEndsWhenItsConnectionIsCut() throws Exception {
        String url = database();
        cutOnASilentNetwork(url, OPENING, s -> assertThrows(SQLException.class, () -> one(s.connection(), "SELECT 1")));
    }

    /** The same for its transaction's end, as its connection is given back: no statement is open for a cancel. */
    @Test
    void aRollbackOnASilentNetworkEndsWhenItsConnectionIsCut() throws Exception {
        cutOnASilentNetwork(database(), OPENING, s -> { });
    }

    private interface Reads {
        void on(Sessions.Session s) throws Exception;
    }

    /** A session of a run on a connection to {@code url}'s database, its network silent before {@code reads} and the
     *  session's close: both wait until the run's connections are cut, and the connection is not lent again. */
    private void cutOnASilentNetwork(String url, List<PlannedSql> opening, Reads reads) throws Exception {
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        try (SilentNetwork network = new SilentNetwork(EmbeddedPostgres.shared().port())) {
            String through = through(network, url);
            Sessions.Session session;
            try (var serving = com.legend.base.RunScope.serving(control)) {
                session = Sessions.pooled(through, PostgresConnector.INSTANCE, Sessions.SERVER_CONNECTIONS, opening);
            }
            session.connection().setAutoCommit(false);
            int lost = backend(session.connection());
            network.silence();
            java.util.concurrent.FutureTask<Void> run = new java.util.concurrent.FutureTask<>(() -> {
                try (session) {
                    reads.on(session);
                }
                return null;
            });
            Thread.ofPlatform().daemon().start(run);
            assertThrows(java.util.concurrent.TimeoutException.class, () -> run.get(300,
                    java.util.concurrent.TimeUnit.MILLISECONDS), "nothing ends it while the network is silent");
            control.mark(com.legend.base.RunControl.Reason.GONE);
            control.cutHeld();
            run.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(0, pool.open(Sessions.SERVER_CONNECTIONS, through), "not kept");
            network.restore();
            try (Sessions.Session next = borrow(through)) {
                assertNotEquals(lost, backend(next.connection()));
            }
        }
    }

    /** {@code url}, its server reached by {@code network}. */
    private static String through(SilentNetwork network, String url) {
        return url.replace(":" + EmbeddedPostgres.shared().port() + "/", ":" + network.port() + "/");
    }

    /** The same for a connection being set up, which no run of the borrower's watches: the borrow fails, and none is
     *  kept. */
    @Test
    void aSetUpOnASilentNetworkEndsWhenItsConnectionIsCut() throws Exception {
        String url = database();
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        try (SilentNetwork network = new SilentNetwork(EmbeddedPostgres.shared().port());
                Connection admin = DriverManager.getConnection(url)) {
            String through = through(network, url);
            one(admin, "SELECT pg_advisory_lock(1)");
            java.util.concurrent.FutureTask<Void> run = new java.util.concurrent.FutureTask<>(() -> {
                try (var serving = com.legend.base.RunScope.serving(control);
                        Sessions.Session never = Sessions.pooled(through, PostgresConnector.INSTANCE,
                                Sessions.SERVER_CONNECTIONS, PlannedSql.allFromPlan(List.of(
                                        "SELECT pg_advisory_lock(1)")))) {
                    return null;
                }
            });
            Thread.ofPlatform().daemon().start(run);
            while (!run.isDone() && one(admin, "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT"
                    + " granted").equals("0")) {
                Thread.onSpinWait();
            }
            network.silence();
            control.mark(com.legend.base.RunControl.Reason.GONE);
            assertTrue(!control.cancelOpen(), "its statement is no run's of the borrower's");
            control.cutHeld();
            assertThrows(java.util.concurrent.ExecutionException.class, () -> run.get(10,
                    java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, pool.open(Sessions.SERVER_CONNECTIONS, through), "not kept");
        }
    }

    /** A run's stop closes no connection the run gave back: the next request may have it. */
    @Test
    void aConnectionGivenBackIsNotCut() throws Exception {
        String url = database();
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        int kept;
        try (var serving = com.legend.base.RunScope.serving(control); Sessions.Session s = borrow(url)) {
            kept = backend(s.connection());
        }
        try (Sessions.Session next = borrow(url)) {
            control.mark(com.legend.base.RunControl.Reason.GONE);
            control.cutHeld();
            assertEquals(kept, backend(next.connection()));
        }
    }
}
