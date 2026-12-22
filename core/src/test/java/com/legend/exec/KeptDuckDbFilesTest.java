// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A DATABASE FILE KEPT OPEN ACROSS REQUESTS (the serving path's D27, ruled 2026-12-13: "a file kept open across
 * requests, closed when idle"), through the sessions the product opens on a declared DuckDB file by its URL
 * ({@code Sessions.open}): one session on the file, read-write, kept in the process's pool as a kept database is, lent
 * to one request at a time (SPIKE, 2026-12-20, docs/designs/2026-12-20-commons-pool.md: proposed by the contributor,
 * awaiting the owner's ruling; on the keeper until then, reads shared the file read-only and a write waited for them to
 * drain). Each test lets the kept files go at its end ({@code Sessions.releaseKeptFiles}), so its folder
 * can be deleted (a file held open cannot be, on Windows).
 */
class KeptDuckDbFilesTest {

    @TempDir
    Path dir;

    @AfterEach
    void letGo() {
        Sessions.releaseKeptFiles();
    }

    /** A DuckDB file of {@code T(N)}, 1,000 rows, made and closed before any session opens it. */
    private Path file(String name) {
        Path f = dir.resolve(name);
        try (Sessions.Session c = com.legend.testbackend.TestBackends.platformFileSession(f)) {
            Fixture.on(c).execute("CREATE TABLE T AS SELECT range AS N FROM range(1000)");
        }
        return f;
    }

    /** The file by its path: DuckDB is read through its C library, by no JDBC URL (the serving path's phase 6). */
    private static Sessions.Opening.Url url(Path f) {
        return new Sessions.Opening.Url(f.toString());
    }

    /** The test's own statements on {@code s}, sent through the session's statements. */
    private static Fixture on(Sessions.Session s) {
        return Fixture.on(s, DatabaseType.DuckDB);
    }

    /** A request's session on the file {@code f}. */
    private static Sessions.Session open(Path f) {
        return open(f, java.util.List.of());
    }

    /** A request's session on the file {@code f}, its target's session statements {@code session}. */
    private static Sessions.Session open(Path f, List<String> session) {
        return Sessions.open(url(f), DuckDbConnector.INSTANCE, null, false,
                com.legend.executionplan.PlannedSql.allFromPlan(session));
    }

    private static long count(Sessions.Session s) {
        return Long.parseLong(on(s).texts("SELECT count(*) FROM T").get(0).get(0));
    }

    /** The mode the session's database was opened in, as DuckDB says it: {@code automatic} (its default, which opens
     *  read-write), {@code read_only} or {@code read_write}. */
    private static String mode(Sessions.Session s) {
        return on(s).texts("SELECT current_setting('access_mode')").get(0).get(0);
    }

    /** How many sessions on the file {@code f} the pool holds, lent and kept together. */
    private static int kept(Path f) {
        return ConnectionPool.inUse().open(Sessions.KEPT_FILES, f.toString());
    }

    /** A program's own SQL on the file's session (an effect's script, {@code executeInDb}'s) may leave anything on it
     *  (a variable, a temporary table, a transaction it opened): the session is closed as its request ends, never lent
     *  again, and the next request opens the file afresh, none of it there; what was committed is (the Fable review of
     *  2026-12-21, should-fix 5: the next request read the program's variable, its temporary table and its uncommitted
     *  delete). */
    @Test
    void aSessionAProgramSentItsOwnSqlOnIsNotLentAgain() {
        Path f = file("own.duckdb");
        try (Sessions.Session first = open(f)) {
            first.state().programsOwnSqlSent();
            on(first).execute("SET VARIABLE v = 7");
            assertEquals("7", on(first).texts("SELECT getvariable('v')").get(0).get(0));
        }
        assertEquals(0, kept(f), "closed as its request ended");
        try (Sessions.Session next = open(f)) {
            assertNull(on(next).texts("SELECT getvariable('v')").get(0).get(0), "the program's variable is gone");
            assertEquals(1000, count(next));
        }
        assertEquals(1, kept(f), "the next request's session is kept");
    }

    @Test
    void aFileIsKeptOpenReadWriteAfterItsRequestEnds_andLetGoWhenReleased() {
        Path f = file("kept.duckdb");
        try (Sessions.Session session = open(f)) {
            assertEquals(1000, count(session));
            assertEquals("automatic", mode(session),
                    "opened in DuckDB's default mode, read-write: never read-only (a write in it: the next test)");
        }
        assertEquals(1, kept(f), "the file's session is kept after its request ended: kept for the next");
        try (Sessions.Session again = open(f)) {
            assertEquals(1000, count(again));
        }
        assertEquals(1, kept(f), "one session a file");
        Sessions.releaseKeptFiles();
        assertEquals(0, kept(f), "released: the file is free");
    }

    /** One request a file at a time: a second waits while the first holds the file, then is lent it, the first's
     *  write in it. */
    @Test
    void aSecondRequestOnAFileWaitsForTheFirst_thenSeesItsWrite() throws Exception {
        Path f = file("written.duckdb");
        ExecutorService others = Executors.newSingleThreadExecutor();
        try {
            Future<Long> second;
            try (Sessions.Session first = open(f)) {
                second = others.submit(() -> {
                    try (Sessions.Session s = open(f)) {
                        return count(s);
                    }
                });
                assertThrows(TimeoutException.class, () -> second.get(300, TimeUnit.MILLISECONDS),
                        "the second waits while the first holds the file");
                on(first).execute("INSERT INTO T VALUES (1000)");
            }
            assertEquals(1001L, second.get(10, TimeUnit.SECONDS), "the first's row in it");
        } finally {
            others.shutdownNow();
        }
        Sessions.releaseKeptFiles();
        try (Sessions.Session s = open(f)) {
            assertEquals(1001, count(s), "written to the file: there when it is opened again");
        }
    }

    /** One session a file, whatever the target's session statements (the key is the file alone): a request whose
     *  target names others waits for the one that holds the file, then is lent the same session. */
    @Test
    void oneSessionAFile_whateverTheTargetsSessionStatements() throws Exception {
        Path f = file("one.duckdb");
        ExecutorService others = Executors.newSingleThreadExecutor();
        try {
            Future<Long> other;
            try (Sessions.Session first = open(f, List.of("SET threads = 2"))) {
                other = others.submit(() -> {
                    try (Sessions.Session s = open(f, List.of("SET threads = 3"))) {
                        return count(s);
                    }
                });
                assertThrows(TimeoutException.class, () -> other.get(300, TimeUnit.MILLISECONDS),
                        "another target's request waits for the file's one session");
                assertEquals(1, kept(f));
            }
            assertEquals(1000L, other.get(10, TimeUnit.SECONDS));
        } finally {
            others.shutdownNow();
        }
        assertEquals(1, kept(f), "one session a file");
    }

    /** The requests on a file take their turns in the order they asked (the pool's fair wait). */
    @Test
    void requestsOnAFileAreServedInTheOrderTheyAsked() throws Exception {
        Path f = file("ordered.duckdb");
        ExecutorService others = Executors.newFixedThreadPool(2);
        try {
            Sessions.Session first = open(f);
            Future<Sessions.Session> second = others.submit(() -> open(f));
            assertThrows(TimeoutException.class, () -> second.get(300, TimeUnit.MILLISECONDS),
                    "the second waits for the first");
            Future<Sessions.Session> third = others.submit(() -> open(f));
            assertThrows(TimeoutException.class, () -> third.get(300, TimeUnit.MILLISECONDS),
                    "the third waits for the first");
            first.close();
            try (Sessions.Session s = second.get(10, TimeUnit.SECONDS)) {
                assertThrows(TimeoutException.class, () -> third.get(300, TimeUnit.MILLISECONDS),
                        "the second is served first; the third waits for it");
            }
            try (Sessions.Session s = third.get(10, TimeUnit.SECONDS)) {
                assertEquals(1000, count(s));
            }
        } finally {
            others.shutdownNow();
        }
    }

    /** A request waiting behind another waiting one, its control set before its run enters (ProductRun opens the
     *  answer's session so: {@code RunScope.serving}), is stopped with its request (the round 9 audit's must-fix 1). */
    @Test
    void aRequestWaitingBeforeItsRunEntersIsStoppedWithItsRequest() throws Exception {
        Path f = file("served.duckdb");
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        CompletableFuture<Throwable> second;
        try (Sessions.Session first = open(f)) {
            second = CompletableFuture.supplyAsync(() -> {
                try (Sessions.Session s = open(f)) {
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            Thread.sleep(200);
            assertFalse(second.isDone(), "the second waits for the first");
            CompletableFuture<Throwable> waiting = CompletableFuture.supplyAsync(() -> {
                try (var serving = com.legend.base.RunScope.serving(control); Sessions.Session s = open(f)) {
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            Thread.sleep(200);
            assertFalse(waiting.isDone(), "the third waits behind the second");
            control.stop(com.legend.base.RunControl.Reason.DEADLINE);
            Throwable stopped = waiting.get(10, TimeUnit.SECONDS);
            assertTrue(stopped instanceof com.legend.base.RunControl.Stopped s
                    && s.reason() == com.legend.base.RunControl.Reason.DEADLINE, String.valueOf(stopped));
            assertFalse(second.isDone(), "the second still waits for the first");
        }
        assertNull(second.get(10, TimeUnit.SECONDS), "the second takes the file once the first closed");
    }

    @Test
    void aRequestWaitingForTheFileIsStoppedWithItsRun() throws Exception {
        Path f = file("stopped.duckdb");
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        try (Sessions.Session first = open(f)) {
            CompletableFuture<Throwable> waiting = CompletableFuture.supplyAsync(() -> {
                try (var run = com.legend.base.RunScope.enter(java.util.UUID.randomUUID(), control);
                        Sessions.Session s = open(f)) {
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            Thread.sleep(200);
            assertFalse(waiting.isDone(), "the second waits for the first");
            control.stop(com.legend.base.RunControl.Reason.DEADLINE);
            Throwable stopped = waiting.get(10, TimeUnit.SECONDS);
            assertTrue(stopped instanceof com.legend.base.RunControl.Stopped s
                    && s.reason() == com.legend.base.RunControl.Reason.DEADLINE, String.valueOf(stopped));
            assertEquals(1000, count(first), "the first goes on");
        }
    }

    /** A file this process may not write is opened read-only, as it is opened, and read (opened read-write, DuckDB
     *  refuses it: "Permission denied"). */
    @Test
    void aFileThatMayNotBeWrittenIsOpenedReadOnly_andRead() {
        Path f = file("read-only.duckdb");
        assertTrue(f.toFile().setReadOnly());
        try {
            try (Sessions.Session s = open(f)) {
                assertEquals(1000, count(s));
                assertEquals("read_only", mode(s));
            }
            assertEquals(1, kept(f));
        } finally {
            Sessions.releaseKeptFiles();
            assertTrue(f.toFile().setWritable(true));
        }
    }

    @Test
    void aFileThatIsNotThereIsRefused_andMakesNone() {
        Path missing = dir.resolve("missing.duckdb");
        RuntimeException refused = assertThrows(RuntimeException.class, () -> open(missing).close());
        assertTrue(String.valueOf(refused.getMessage()).contains("does not exist"), refused.getMessage());
        assertFalse(Files.exists(missing), "no file made (read-write, DuckDB would make one)");
        assertEquals(0, kept(missing));
    }

    /** Overlapping short requests on one file each answer, in their turns, the file held throughout. HOMEWORK.md 15 (c)
     *  saw about 1 to 5 in 100 refused through the server when the file was opened once a request; the driver alone
     *  never refused (probes/AttachRace.java), so this asks the pool's own turns under overlap, not that refusal. */
    @Test
    void overlappingShortRequestsEachAnswer() throws Exception {
        Path f = file("overlap.duckdb");
        ExecutorService readers = Executors.newFixedThreadPool(4);
        try {
            List<Future<Long>> answers = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                answers.add(readers.submit(() -> {
                    try (Sessions.Session s = open(f)) {
                        return count(s);
                    }
                }));
            }
            for (Future<Long> a : answers) {
                assertEquals(1000L, a.get(30, TimeUnit.SECONDS));
            }
        } finally {
            readers.shutdownNow();
        }
        assertEquals(1, kept(f), "one session, kept after the last request");
    }
}
