// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One DuckDB file and many requests, through the process's one pool: reads at once, writes one at a time, a file in use
 *  closed by nothing, and nothing one request leaves on its connection reaching the next. */
class SharedDuckDbFilesTest {

    @TempDir
    Path dir;

    private ConnectionPool was;
    private ConnectionPool pool;
    private final ExecutorService others = Executors.newCachedThreadPool();

    /** Idle after a millisecond; its evictor runs only where the test runs it. */
    @BeforeEach
    void pooled() {
        pool = new ConnectionPool(new ConnectionPool.Settings(100, Duration.ofMillis(1), Duration.ofMinutes(30),
                Duration.ZERO, 64));
        was = ConnectionPool.use(pool);
    }

    @AfterEach
    void poolBack() {
        others.shutdownNow();
        Sessions.releaseKeptFiles();
        pool.close();
        ConnectionPool.use(was);
    }

    private Path file(String name) {
        Path f = dir.resolve(name);
        try (Sessions.Session c = com.legend.testbackend.TestBackends.platformFileSession(f)) {
            on(c).execute("CREATE TABLE T AS SELECT range AS N FROM range(1000)");
        }
        return f;
    }

    private static Fixture on(Sessions.Session s) {
        return Fixture.on(s, DatabaseType.DuckDB);
    }

    private static Sessions.Session open(Path f, boolean writes) {
        return Sessions.open(new Sessions.Opening.Url(f.toString()), DuckDbConnector.INSTANCE, null, writes, List.of());
    }

    private static String one(Sessions.Session s, String sql) {
        return on(s).texts(sql).get(0).get(0);
    }

    private int open(Path f) {
        return pool.open(Sessions.KEPT_FILES, f.toString());
    }

    private static void waits(Future<?> f, String why) {
        assertThrows(TimeoutException.class, () -> f.get(200, TimeUnit.MILLISECONDS), why);
    }

    @Test
    void readsOfOneFileRunAtOnce_onOneOpenFile() throws Exception {
        Path f = file("shared.duckdb");
        CyclicBarrier allIn = new CyclicBarrier(8);
        List<Future<String>> reads = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            reads.add(others.submit(() -> {
                try (Sessions.Session s = open(f, false)) {
                    allIn.await(10, TimeUnit.SECONDS);   // passed only once all eight hold a session on the file
                    return one(s, "SELECT count(*) FROM T");
                }
            }));
        }
        for (Future<String> r : reads) {
            assertEquals("1000", r.get(20, TimeUnit.SECONDS));
        }
        assertEquals(1, open(f), "the file is open once");
    }

    @Test
    void aReadRunsBesideAWrite_andReadsWhatIsCommitted() {
        Path f = file("beside.duckdb");
        try (Sessions.Session write = open(f, true); Sessions.Session read = open(f, false)) {
            on(write).execute("BEGIN");
            on(write).execute("DELETE FROM T");
            assertEquals("1000", one(read, "SELECT count(*) FROM T"), "not the write's own rows before it commits");
            on(write).execute("COMMIT");
            assertEquals("0", one(read, "SELECT count(*) FROM T"));
        }
    }

    @Test
    void aFileInUseIsClosedByNothing_andOneLeftIsClosedWhenIdle() throws Exception {
        Path f = file("used.duckdb");
        try (Sessions.Session s = open(f, false)) {
            Thread.sleep(10);
            pool.evict();
            Sessions.releaseKeptFiles();
            assertEquals(1, open(f), "neither for being idle nor on demand while a request is on it");
            assertEquals("1000", one(s, "SELECT count(*) FROM T"));
        }
        Thread.sleep(10);
        pool.evict();
        assertEquals(0, open(f), "idle: closed");
    }

    /** Past the most kept, an idle file is closed and one in use never is, however many are in use. */
    @Test
    void theMostKeptClosesNoFileInUse() throws Exception {
        Sessions.releaseKeptFiles();
        ConnectionPool two = new ConnectionPool(new ConnectionPool.Settings(100, Duration.ofMinutes(10),
                Duration.ofMillis(1), Duration.ZERO, 2));
        ConnectionPool.use(two);
        List<Sessions.Session> used = new ArrayList<>();
        try {
            List<Path> files = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                files.add(file("many" + i + ".duckdb"));
                used.add(open(files.get(i), false));
                Thread.sleep(5);   // past a connection's lifetime, which is no database's
            }
            for (int i = 0; i < 4; i++) {
                assertEquals(1, two.open(Sessions.KEPT_FILES, files.get(i).toString()), "in use: kept");
                assertEquals("1000", one(used.get(i), "SELECT count(*) FROM T"));
                try (Sessions.Session again = open(files.get(i), false)) {
                    assertEquals("1000", one(again, "SELECT count(*) FROM T"));
                }
            }
            used.forEach(Sessions.Session::close);
            Path last = file("last.duckdb");
            open(last, false).close();
            int kept = 0;
            for (Path f : files) {
                kept += two.open(Sessions.KEPT_FILES, f.toString());
            }
            assertEquals(1, kept, "of those left, all but the most kept are closed");
            assertEquals(1, two.open(Sessions.KEPT_FILES, last.toString()));
        } finally {
            Sessions.releaseKeptFiles();
            ConnectionPool.use(pool);
            two.close();
        }
    }

    @Test
    void aFileThatMayNotBeWrittenIsRead() {
        Path f = file("read-only.duckdb");
        assertTrue(f.toFile().setReadOnly());
        try (Sessions.Session s = open(f, false)) {
            assertEquals("1000", one(s, "SELECT count(*) FROM T"));
        } finally {
            Sessions.releaseKeptFiles();
            assertTrue(f.toFile().setWritable(true));
        }
        assertFalse(Files.exists(Path.of(f + ".wal")));
    }

    @Test
    void twoWritesTakeTurns_soNeitherMeetsTheOthersConflict() throws Exception {
        Path f = file("writes.duckdb");
        Future<Sessions.Session> second;
        try (Sessions.Session first = open(f, true)) {
            on(first).execute("UPDATE T SET N = N + 1");
            second = others.submit(() -> open(f, true));
            waits(second, "a second write waits for the first");
        }
        try (Sessions.Session s = second.get(10, TimeUnit.SECONDS)) {
            on(s).execute("UPDATE T SET N = N + 1");
            assertEquals("2", one(s, "SELECT min(N) FROM T"));
        }
    }

    @Test
    void nothingOnOneRequestsConnectionReachesTheNext() {
        Path f = file("own.duckdb");
        try (Sessions.Session s = open(f, false)) {
            on(s).execute("SET VARIABLE v = 7");
            on(s).execute("CREATE TEMP TABLE mine AS SELECT 1 AS X");
            assertEquals("7", one(s, "SELECT getvariable('v')"));
        }
        try (Sessions.Session s = open(f, false)) {
            assertNull(one(s, "SELECT getvariable('v')"));
            assertThrows(RuntimeException.class, () -> one(s, "SELECT X FROM mine"));
        }
    }

    /** Reads and writes on two files from sixteen threads, the evictor closing whatever is idle for a
     *  millisecond all the while: no request is refused, no write is lost, and no read sees half of one. */
    @Test
    void readsWritesAndTheEvictorAtOnce() throws Exception {
        Path[] files = {file("a.duckdb"), file("b.duckdb")};
        for (Path f : files) {
            try (Sessions.Session s = open(f, true)) {
                on(s).execute("CREATE TABLE L AS SELECT 0 AS N");
                on(s).execute("CREATE TABLE R AS SELECT 0 AS N");
            }
        }
        AtomicLong[] written = {new AtomicLong(), new AtomicLong()};
        AtomicLong reads = new AtomicLong();
        ConcurrentLinkedQueue<Throwable> failed = new ConcurrentLinkedQueue<>();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        List<Future<?>> all = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            all.add(others.submit(() -> {
                while (System.nanoTime() < end) {
                    int which = ThreadLocalRandom.current().nextInt(2);
                    boolean writes = ThreadLocalRandom.current().nextInt(10) == 0;
                    try (Sessions.Session s = open(files[which], writes)) {
                        if (writes) {
                            on(s).execute("BEGIN");
                            on(s).execute("UPDATE L SET N = N + 1");
                            on(s).execute("UPDATE R SET N = N + 1");
                            on(s).execute("COMMIT");
                            written[which].incrementAndGet();
                        } else {
                            assertEquals("0", one(s, "SELECT (SELECT N FROM L) - (SELECT N FROM R)"));
                            reads.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        failed.add(t);
                    }
                }
            }));
        }
        while (System.nanoTime() < end) {
            pool.evict();
            Thread.sleep(2);
        }
        for (Future<?> f : all) {
            f.get(30, TimeUnit.SECONDS);
        }
        assertEquals(List.of(), failed.stream().map(String::valueOf).distinct().toList());
        for (int i = 0; i < 2; i++) {
            try (Sessions.Session s = open(files[i], false)) {
                assertEquals(String.valueOf(written[i].get()), one(s, "SELECT N FROM L"), "every write is there");
            }
        }
        assertTrue(reads.get() > 100 && written[0].get() > 10, reads + " reads, " + written[0] + " writes");
    }
}
