// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.RunControl;
import com.legend.base.RunScope;
import com.legend.cache.Hash;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one keeper's in-memory half ({@link Keeper.Databases}; the serving path's step 6, D12 and D35): one make a key,
 * however many requests need it at once (the properties D5 pinned on the handle store it replaced, HandleStoreTest's
 * until 2026-12-13); a make that fails forgotten; a dead database made again; a wait for another's make stopped with
 * the waiting request's run; and what is new: one idle past the keeper's idle close is closed and made again, one lent
 * never is, and past the most kept the one unused longest is closed first.
 */
class KeeperTest {

    /** A kept thing of the test's own: its number, whether its connection is gone, whether it was closed. */
    private static final class Thing {
        final int id;
        final boolean dead;
        volatile boolean closed;

        Thing(int id, boolean dead) {
            this.id = id;
            this.dead = dead;
        }
    }

    private static Keeper.Databases<Thing> kind() {
        return new Keeper.Databases<>(t -> t.dead || t.closed, t -> t.closed = true);
    }

    private static Hash key(String name) {
        return Hash.ofUtf8("KeeperTest " + name + " " + System.nanoTime());
    }

    @Test
    void aKeyIsMadeOnce_andDistinctKeysAreDistinct() {
        Keeper.Databases<Thing> kind = kind();
        Hash a = key("a");
        Thing first;
        try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(1, false))) {
            first = loan.held();
        }
        try (Keeper.Loan<Thing> again = kind.lend(a, () -> new Thing(2, false));
                Keeper.Loan<Thing> b = kind.lend(key("b"), () -> new Thing(3, false))) {
            assertSame(first, again.held(), "a kept database is lent again, not made again");
            assertNotSame(first, b.held(), "a key is a database's identity: no two keys share one");
        }
    }

    @Test
    void aFailedMakeIsForgotten_andADeadOneIsMadeAgain() {
        Keeper.Databases<Thing> kind = kind();
        Hash a = key("a");
        IllegalStateException boom = assertThrows(IllegalStateException.class, () -> kind.lend(a, () -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals("boom", boom.getMessage(), "the make's failure, as it was thrown");
        try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(7, true))) {
            assertEquals(7, loan.held().id, "a failed make leaves nothing kept");
        }
        try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(8, false))) {
            assertEquals(8, loan.held().id, "a dead database is made again");
        }
    }

    /** A make that fails while another request waits for it is the failing request's: it is forgotten, and the one
     *  that waited makes the database in its turn (the counterpart of the deleted
     *  {@code HandleStoreTest.aFailedSlowOpenIsForgotten_andAWaiterOpensInItsTurn}; the audit of layer 4,
     *  2026-12-15). */
    @Test
    void aMakeThatFailsIsItsMakers_andARequestThatWaitedMakesInItsTurn() throws Exception {
        Keeper.Databases<Thing> kind = kind();
        Hash a = key("a");
        AtomicInteger makes = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Throwable[] failure = new Throwable[1];
        Thread maker = new Thread(() -> {
            try (Keeper.Loan<Thing> loan = kind.lend(a, () -> {
                entered.countDown();
                awaitQuietly(release);
                throw new IllegalStateException("boom");
            })) {
                failure[0] = new AssertionError("a failed make lent " + loan.held().id);
            } catch (Throwable t) {
                failure[0] = t;
            }
        }, "maker");
        maker.start();
        entered.await();
        Thing[] got = new Thing[1];
        Thread waiter = new Thread(() -> {
            try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(makes.incrementAndGet(), false))) {
                got[0] = loan.held();
            }
        }, "waiter");
        waiter.start();
        awaitParked(waiter);
        release.countDown();
        maker.join();
        waiter.join();
        assertTrue(failure[0] instanceof IllegalStateException e && "boom".equals(e.getMessage()),
                "the failure is the maker's, as it was thrown: " + failure[0]);
        assertEquals(1, makes.get(), "the request that waited made it in its turn, once");
        assertEquals(1, got[0].id);
    }

    /** One make for a key, however many need it while it runs: every later request waits for it, and a request for
     *  another key is not held up meanwhile. */
    @Test
    void aMakeRunsOnce_itsKeysRequestsWait_andAnotherKeyIsNotHeldUp() throws Exception {
        Keeper.Databases<Thing> kind = kind();
        Hash a = key("a");
        AtomicInteger makes = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thing[] first = new Thing[1];
        Thread maker = new Thread(() -> {
            try (Keeper.Loan<Thing> loan = kind.lend(a, () -> {
                entered.countDown();
                awaitQuietly(release);
                return new Thing(makes.incrementAndGet(), false);
            })) {
                first[0] = loan.held();
            }
        });
        maker.start();
        entered.await();
        int waiters = 7;
        Thing[] got = new Thing[waiters];
        Thread[] pool = new Thread[waiters];
        for (int i = 0; i < waiters; i++) {
            int slot = i;
            pool[i] = new Thread(() -> {
                try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(makes.incrementAndGet(), false))) {
                    got[slot] = loan.held();
                }
            }, "waiter-" + i);
            pool[i].start();
        }
        awaitParked(pool);
        try (Keeper.Loan<Thing> b = kind.lend(key("b"), () -> new Thing(100, false))) {
            assertEquals(100, b.held().id, "another key's make is not held up by this one's");
        }
        release.countDown();
        maker.join();
        for (Thread t : pool) {
            t.join();
        }
        assertEquals(1, makes.get(), "one make of the key, however many needed it");
        for (Thing t : got) {
            assertSame(first[0], t, "every waiter is lent the one made");
        }
    }

    /** A request waiting for another's make is stopped with its run (its deadline, its client gone, the server's
     *  stop), the make going on; the next request is lent what it made. */
    @Test
    void aWaiterIsStoppedWithItsRun_andTheMakeGoesOn() throws Exception {
        Keeper.Databases<Thing> kind = kind();
        Hash a = key("a");
        AtomicInteger makes = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thing[] first = new Thing[1];
        Thread maker = new Thread(() -> {
            try (Keeper.Loan<Thing> loan = kind.lend(a, () -> {
                entered.countDown();
                awaitQuietly(release);
                return new Thing(makes.incrementAndGet(), false);
            })) {
                first[0] = loan.held();
            }
        });
        maker.start();
        entered.await();
        RunControl control = new RunControl();
        Throwable[] met = new Throwable[1];
        Thread waiter = new Thread(() -> {
            try (var serving = RunScope.serving(control);
                    Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(makes.incrementAndGet(), false))) {
                met[0] = new AssertionError("lent " + loan.held().id);
            } catch (Throwable t) {
                met[0] = t;
            }
        }, "waiter");
        waiter.start();
        awaitParked(waiter);
        control.stop(RunControl.Reason.DEADLINE);
        waiter.join(10_000);
        assertFalse(waiter.isAlive(), "the waiter's wait ended, the make still going");
        RunControl.Stopped stopped = assertInstanceOf(RunControl.Stopped.class, met[0]);
        assertSame(RunControl.Reason.DEADLINE, stopped.reason());
        release.countDown();
        maker.join();
        try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(99, false))) {
            assertSame(first[0], loan.held(), "the make went on: the next request is lent it");
        }
        assertEquals(1, makes.get(), "one make of the key");
    }

    /** One no request has used for the idle close is closed, and made again by the next request; one lent is never
     *  closed, however long it is lent (D12, ruled: "close those idle for 10 minutes"). */
    @Test
    void anIdleOneIsClosedAndMadeAgain_aLentOneNever() {
        Keeper.Databases<Thing> kind = kind();
        Hash a = key("a");
        Hash b = key("b");
        Thing idle;
        try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(1, false))) {
            idle = loan.held();
        }
        Keeper.Limits was = Keeper.limits(new Keeper.Limits(Duration.ZERO, Keeper.Limits.DEFAULT.most(),
                Keeper.Limits.DEFAULT.connections(), Keeper.Limits.DEFAULT.lifetime()));
        try (Keeper.Loan<Thing> lent = kind.lend(b, () -> new Thing(2, false))) {
            Keeper.sweep();
            assertTrue(idle.closed, "idle past the idle close: closed");
            assertFalse(lent.held().closed, "lent: never closed");
        } finally {
            Keeper.limits(was);
        }
        try (Keeper.Loan<Thing> loan = kind.lend(a, () -> new Thing(3, false))) {
            assertEquals(3, loan.held().id, "the next request makes it again");
        }
    }

    /** Past the most kept, the one unused longest is closed to keep another, and one lent is never closed: the count
     *  runs over until one is free. */
    @Test
    void pastTheMostKept_theOneUnusedLongestIsClosed() {
        Keeper.Databases<Thing> kind = kind();
        Keeper.Limits was = Keeper.limits(new Keeper.Limits(Duration.ZERO, Keeper.Limits.DEFAULT.most(),
                Keeper.Limits.DEFAULT.connections(), Keeper.Limits.DEFAULT.lifetime()));
        try {
            // everything idle in this JVM closed first (what other tests kept), so the count is this test's
            Keeper.sweep();
            int base = Keeper.kept();
            Keeper.limits(new Keeper.Limits(Duration.ofHours(1), base + 2, Keeper.Limits.DEFAULT.connections(), Keeper.Limits.DEFAULT.lifetime()));
            List<Thing> made = new ArrayList<>();
            for (String name : List.of("a", "b")) {
                try (Keeper.Loan<Thing> loan = kind.lend(key(name), () -> new Thing(made.size(), false))) {
                    made.add(loan.held());
                }
                sleepAMoment();
            }
            try (Keeper.Loan<Thing> c = kind.lend(key("c"), () -> new Thing(2, false))) {
                assertTrue(made.get(0).closed, "past the most kept: the one unused longest closed");
                assertFalse(made.get(1).closed, "only as many as the count is over");
                try (Keeper.Loan<Thing> d = kind.lend(key("d"), () -> new Thing(3, false))) {
                    assertTrue(made.get(1).closed, "the next unused one closed for the next kept");
                    try (Keeper.Loan<Thing> e = kind.lend(key("e"), () -> new Thing(4, false))) {
                        assertFalse(c.held().closed || d.held().closed || e.held().closed,
                                "every one lent: none closed, the count over the most until one is free");
                    }
                }
            }
        } finally {
            Keeper.limits(was);
        }
    }

    private static void sleepAMoment() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** Waits until each of {@code threads} is parked: here, only a request waiting for a make in progress. */
    private static void awaitParked(Thread... threads) {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        for (Thread t : threads) {
            while (t.getState() != Thread.State.WAITING && t.getState() != Thread.State.TIMED_WAITING) {
                if (System.nanoTime() > deadline) {
                    throw new AssertionError(t.getName() + " never waited: " + t.getState());
                }
                Thread.onSpinWait();
            }
        }
    }

    /** A database a request's load left part-way (stopped, or refused) is spoiled: never lent again, closed when its last
     *  loan comes back, and made anew from its loads by the next request (step 3's deferral, fixed in step 6). */
    @Test
    void aSpoiledOneIsNotLentAgain_andClosesWithItsLastLoan() {
        Keeper.Databases<Thing> kind = kind();
        Hash a = key("a");
        Keeper.Loan<Thing> first = kind.lend(a, () -> new Thing(1, false));
        Keeper.Loan<Thing> second = kind.lend(a, () -> new Thing(2, false));
        Thing spoiled = first.held();
        assertSame(spoiled, second.held(), "lent to both before it was spoiled");
        first.spoil();
        try (Keeper.Loan<Thing> third = kind.lend(a, () -> new Thing(3, false))) {
            assertEquals(3, third.held().id, "a spoiled database is made anew for the next request");
            first.close();
            assertFalse(spoiled.closed, "a spoiled database stays open while a loan holds it");
            second.close();
            assertTrue(spoiled.closed, "a spoiled database closes with its last loan");
        }
        try (Keeper.Loan<Thing> again = kind.lend(a, () -> new Thing(4, false))) {
            assertEquals(3, again.held().id, "the one made anew is kept");
            assertFalse(again.held().closed);
        }
    }
}
