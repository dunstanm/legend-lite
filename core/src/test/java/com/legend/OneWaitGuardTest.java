// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend;

import com.legend.testing.SourceFiles;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ONE PLACE THAT WAITS, HELD (the serving path's end-to-end design, docs/designs/2026-12-14-serving-path-end-to-end.md,
 * "One place that waits"; its plan's phase 2.2): a request's wait for a thing it shares with other requests is a call of
 * {@code exec.Wait}, which reads the run's control while it waits and ends one of four ways. Until this guard a wait
 * was found one at a time, by an audit, after it had hung a request no deadline stopped (the first plan's section 3:
 * the kept session's {@code lock()}, the catalog's, a kept file's holder, the keyed store's build).
 *
 * <p>The measure: every source file of exec, the server and its transport, comments stripped, read for the spellings
 * of a blocking primitive ({@link #PRIMITIVES}: a synchronizer's type, a call that parks the thread, a monitor). A file
 * that spells one has a row of {@link #REGISTER} naming exactly which, with what bounds it: {@code exec/Wait.java} is
 * the one that waits for a shared thing; every other row is a critical section that calls nothing that blocks, or a
 * thread of the server's own (never a request's) idling. A spelling in a file with no row, a row's file spelling
 * another primitive, and a row whose file no longer spells what it names each fail.
 *
 * <p>Its limits, said: it reads spellings, not bytecode, so a blocking call it does not name is not seen (a
 * {@code Future.get()} is caught by the type's name in the file, a queue's {@code put} likewise); and it does not
 * prove a critical section short, which its row's reason says and its reviewer reads. A statement the database is
 * working on is not a wait of this kind: the run's cancel bounds it ({@code base.RunControl}), and an open is bounded
 * by its connector's timeout.
 */
@Tag("census")
class OneWaitGuardTest {

    /** The source roots read: core's product sources (declared to this test as the census's are). */
    private static final String ROOT = "core/src";

    /** Which of the root's files are measured: exec, the server and its transport (the server's packages hold the
     *  transport's module too), in every source set that carries one. */
    private static boolean measured(String path) {
        return path.startsWith("core/src/main/") && path.endsWith(".java")
                && (path.contains("/com/legend/exec/") || path.contains("/com/legend/server/"));
    }

    /** The spellings of a blocking primitive, each with the name a row calls it by. */
    private static final Map<String, Pattern> PRIMITIVES = primitives();

    private static Map<String, Pattern> primitives() {
        Map<String, Pattern> p = new LinkedHashMap<>();
        // a monitor: entered by waiting for whoever holds it, with no bound
        p.put("synchronized", Pattern.compile("\\bsynchronized\\b"));
        // the synchronizers, by type: a file that names one can wait on it (a lock's lock(), a condition's await, a
        // future's get(), a queue's take() or put(), a latch's await)
        for (String type : List.of("ReentrantLock", "ReentrantReadWriteLock", "StampedLock", "Condition", "LockSupport",
                "Semaphore", "CountDownLatch", "CyclicBarrier", "Phaser", "Exchanger", "BlockingQueue", "BlockingDeque",
                "LinkedBlockingQueue", "LinkedBlockingDeque", "ArrayBlockingQueue", "SynchronousQueue",
                "LinkedTransferQueue", "PriorityBlockingQueue", "DelayQueue", "Future", "CompletableFuture",
                "FutureTask", "ForkJoinTask")) {
            p.put(type, Pattern.compile("\\b" + type + "\\b"));
        }
        // the calls that park the calling thread whatever they are called on
        p.put("Thread.sleep", Pattern.compile("\\bThread\\s*\\.\\s*sleep\\s*\\("));
        p.put("wait()", Pattern.compile("\\.\\s*wait\\s*\\("));
        p.put("join()", Pattern.compile("(?<!String)\\s*\\.\\s*join\\s*\\("));
        p.put("await", Pattern.compile("\\.\\s*await\\w*\\s*\\("));
        p.put("lock()", Pattern.compile("\\.\\s*(lock|lockInterruptibly|tryLock)\\s*\\("));
        p.put("acquire()", Pattern.compile("\\.\\s*(acquire|acquireUninterruptibly|tryAcquire)\\s*\\("));
        p.put("invokeAll()", Pattern.compile("\\.\\s*(invokeAll|invokeAny)\\s*\\("));
        return p;
    }

    /** A file's row: the primitives it spells, and what bounds each. */
    private record Row(Set<String> primitives, String why) {
    }

    private static Row row(String why, String... primitives) {
        return new Row(new TreeSet<>(List.of(primitives)), why);
    }

    /**
     * THE REGISTER, exact: every measured file that spells a blocking primitive, the primitives it spells, and what
     * bounds them. A row is added, or gains a primitive, only with a dated note saying why the wait is not a request's
     * wait for a shared thing (which is {@code exec.Wait}'s alone) and what bounds it.
     */
    static final Map<String, Row> REGISTER = register();

    private static Map<String, Row> register() {
        Map<String, Row> r = new TreeMap<>();
        // 2026-12-15, the serving path's phase 2.2: THE ONE PLACE THAT WAITS. Its guard and condition are its own;
        // a waiter reads its run's control every 100 ms and ends got, busy, stopped or with the server's stop.
        r.put("core/src/main/java/com/legend/exec/Wait.java", row("the one place that waits",
                "ReentrantLock", "Condition", "await", "lock()"));
        // 2026-12-15, the serving path's phase 3 (keeping on the one wait): the keeper's own sweep thread sleeps a
        // minute between sweeps. It is the server's thread and serves no request; a request's every wait for a kept
        // file's holder, another request's make of a database or a pooled connection is exec.Wait's (the keeper names
        // no lock, no condition and no future).
        r.put("core/src/main/java/com/legend/exec/Keeper.java", row("the keeper's sweep thread, idle between sweeps:"
                + " the server's own, no request's", "Thread.sleep"));
        // The rows below are 2026-12-15's too, the guard's first measure: what stood in exec, the server and the
        // transport when the kept session's and the catalog's turns moved onto exec.Wait. None is a request waiting
        // for a thing another request holds through a statement, but the two that say so.
        r.put("core/src/main/java/com/legend/exec/PlanSessions.java", row("a run's own session's loads, once: the"
                + " object is made for one run (ProductRun, PlanSessions.acquired) and no other request reaches it",
                "synchronized"));
        r.put("core/src/main/java/com/legend/exec/SessionState.java", row("a session's notes, read and written: field"
                + " reads and writes, nothing called that blocks", "synchronized"));
        r.put("core/src/main/java/com/legend/exec/Sessions.java", row("a session's first open and its close: entered"
                + " by the run that holds the session (the kept session's by its turn's holder, which waited in"
                + " exec.Wait); the open beneath is bounded by its connector's timeout", "synchronized"));
        r.put("core/src/main/java/com/legend/exec/SystemDatabase.java", row("the process's catalog, registered: a"
                + " map read and written, the session made lazily and opened outside it, in the catalog's turn"
                + " (exec.Wait)", "synchronized"));
        // A KNOWN WAIT WITH NO BOUND, named: an IDE's message waits for the one before it, and a message can compile.
        // It is the language server's door, no query's run; the plan's phase 3 (keeping) gives it a turn of exec.Wait
        // or its own page says why not.
        r.put("core/src/main/java/com/legend/server/LegendHttpServer.java", row("the language server, one message at"
                + " a time: UNBOUNDED, the IDE door's, no run's control reaches it", "synchronized"));
        r.put("core/src/main/java/com/legend/server/QueryLog.java", row("the log's own writer thread takes lines from"
                + " its queue (no request's thread); sync() is a test's and the capture's, bounded at a minute; close()"
                + " joins the writer at the server's stop", "LinkedBlockingQueue", "CountDownLatch", "await", "join()"));
        r.put("core/src/main/jetty/com/legend/server/jetty/Runs.java", row("a run's stop: the scheduled stop's own"
                + " fields under a monitor that calls nothing blocking; a virtual thread of the server's that asks the"
                + " database to cancel again, at most four times; the scheduler's thread joined for 5 s at the"
                + " server's stop", "synchronized", "Thread.sleep", "join()"));
        return r;
    }

    @Test
    void everyBlockingPrimitiveOfExecAndTheServerIsARowOfTheRegister() throws IOException {
        Map<String, Set<String>> measured = new TreeMap<>();
        int files = 0;
        for (Path p : SourceFiles.underWithMoved(ROOT)) {
            String path = SourceFiles.path(p);
            if (!measured(path)) {
                continue;
            }
            files++;
            String source = Files.readString(p).replaceAll("//.*", "").replaceAll("(?s)/\\*.*?\\*/", "");
            Set<String> spelled = new TreeSet<>();
            for (Map.Entry<String, Pattern> e : PRIMITIVES.entrySet()) {
                Matcher m = e.getValue().matcher(source);
                if (m.find()) {
                    spelled.add(e.getKey());
                }
            }
            if (!spelled.isEmpty()) {
                measured.put(path, spelled);
            }
        }
        assertTrue(files >= 50, "the guard read " + files + " files of exec and the server: a source root moved, and it"
                + " guards nothing until it is pointed at them again");
        Map<String, Set<String>> registered = new TreeMap<>();
        REGISTER.forEach((file, row) -> registered.put(file, row.primitives()));
        StringBuilder said = new StringBuilder();
        measured.forEach((file, spelled) -> said.append("\n        r.put(\"").append(file).append("\", row(\"\", ")
                .append(String.join(", ", spelled.stream().map(s -> '"' + s + '"').toList())).append("));"));
        assertEquals(registered, measured, "a blocking primitive of exec, the server or the transport outside its row:"
                + " a request's wait for a shared thing is exec.Wait's (it reads the run's control and ends one of four"
                + " ways); any other use is a row here, with what bounds it. Measured:" + said);
    }
}
