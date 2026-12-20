// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.RunScope;
import com.legend.server.pool.CommonsConnectionPool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * THE SHIPPED SERVER'S CONNECTION POOL (SPIKE, 2026-12-20, docs/designs/2026-12-20-commons-pool.md, awaiting the
 * owner's ruling): Commons Pool's keyed pool ({@link CommonsConnectionPool}) on the in-process database its JDBC driver
 * reads ({@code TestBackends.byDriver}): the keeper's pool's cases, moved from KeeperTest with the pool they test. A
 * pool is its key's (URL, identity, setup); a dead idle connection is replaced; waiters are served in the order they
 * asked, and one past its busy wait is refused. Its cases on PostgreSQL: ServerPoolPostgresTest.
 */
class CommonsConnectionPoolTest {

    private ConnectionPool was;
    private CommonsConnectionPool pool;

    @BeforeEach
    void pooled() {
        pool = new CommonsConnectionPool(new CommonsConnectionPool.Settings(
                CommonsConnectionPool.Settings.DEFAULT.connections(), CommonsConnectionPool.Settings.DEFAULT.idle(),
                CommonsConnectionPool.Settings.DEFAULT.lifetime(), Duration.ZERO));
        was = ConnectionPool.use(pool);
    }

    @AfterEach
    void poolBack() {
        pool.close();
        ConnectionPool.use(was);
    }

    /** A pool's name no other test's pool has: the pool reads a URL only as a key (the opener opens). */
    private static String poolUrl(String name) {
        return "CommonsConnectionPoolTest's pool " + name + " " + System.nanoTime();
    }

    /** A pool is its database's URL, the identity its connections open as and their setup: a connection opened as
     *  one identity is never lent to another (the end-to-end design's database contract, "who is asking"), each is
     *  lent its own again, and a different setup is a different pool too. */
    @Test
    void aConnectionOfOneIdentityIsNeverLentToAnother() throws Exception {
        String url = poolUrl("identity");
        ConnectionPool.Opener opener = () -> com.legend.testbackend.TestBackends.byDriver().open();
        ConnectionPool.Lent alice = pool.borrow(new ConnectionPool.Key(url, "alice", List.of()), opener, RunScope.waitControl());
        java.sql.Connection alices = alice.connection();
        alice.giveBack(true);
        ConnectionPool.Lent bob = pool.borrow(new ConnectionPool.Key(url, "bob", List.of()), opener, RunScope.waitControl());
        try {
            assertNotSame(alices, bob.connection(), "bob is not lent the connection alice's request opened");
            assertEquals(2, pool.open(url), "a pool an identity");
            ConnectionPool.Lent again = pool.borrow(new ConnectionPool.Key(url, "alice", List.of()), opener, RunScope.waitControl());
            try {
                assertSame(alices, again.connection(), "alice is lent her own again");
                // (a setup any database takes: the pool's stand-in is whichever in-process database is read by its
                // JDBC driver, TestBackends.byDriver, since the serving path's phase 6, 2026-12-15)
                ConnectionPool.Lent other = pool.borrow(new ConnectionPool.Key(url, "alice", List.of("SELECT 1")), opener, RunScope.waitControl());
                try {
                    assertNotSame(alices, other.connection());
                    assertEquals(3, pool.open(url), "and a pool a setup");
                } finally {
                    other.giveBack(false);
                }
            } finally {
                again.giveBack(false);
            }
        } finally {
            bob.giveBack(false);
        }
        assertEquals(0, pool.open(url), "each given back to be closed: no place taken");
        assertTrue(alices.isClosed());
    }

    /** An idle connection found dead is closed, and the request opens one in its place: the place stays the
     *  request's, so it waits for no other and the pool holds one connection still. */
    @Test
    void aDeadIdleConnectionIsReplacedInItsPlace() throws Exception {
        String url = poolUrl("dead");
        ConnectionPool.Opener opener = () -> com.legend.testbackend.TestBackends.byDriver().open();
        ConnectionPool.Lent first = pool.borrow(new ConnectionPool.Key(url, "", List.of()), opener, RunScope.waitControl());
        java.sql.Connection dead = first.connection();
        first.giveBack(true);
        dead.close();              // behind the pool's back: a database restarted, a connection killed
        Thread.sleep(600);         // past the half second a connection just given back is lent unasked
        ConnectionPool.Lent next = pool.borrow(new ConnectionPool.Key(url, "", List.of()), opener, RunScope.waitControl());
        try {
            assertNotSame(dead, next.connection());
            assertFalse(next.connection().isClosed());
            assertEquals(1, pool.open(url), "the dead one's place is the new one's");
        } finally {
            next.giveBack(false);
        }
        assertEquals(0, pool.open(url));
    }

    /** While every place of a pool is taken, the requests that wait are served in the order they asked, each as a
     *  connection comes back (none names a wait before busy, so each waits its turn); one whose door named such a
     *  wait is refused past it and gives its place up. */
    @Test
    void aFullPoolServesItsWaitersInTheOrderTheyAsked_andRefusesOnePastTheBusyWait() throws Exception {
        String url = poolUrl("full");
        ConnectionPool.Opener opener = () -> com.legend.testbackend.TestBackends.byDriver().open();
        pool.close();
        pool = new CommonsConnectionPool(new CommonsConnectionPool.Settings(1,
                CommonsConnectionPool.Settings.DEFAULT.idle(), CommonsConnectionPool.Settings.DEFAULT.lifetime(),
                Duration.ZERO));
        ConnectionPool.use(pool);
        {
            ConnectionPool.Lent held = pool.borrow(new ConnectionPool.Key(url, "", List.of()), opener, RunScope.waitControl());
            List<Integer> served = java.util.Collections.synchronizedList(new ArrayList<>());
            List<Thread> waiters = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                int n = i;
                Thread t = Thread.ofPlatform().start(() -> {
                    try {
                        ConnectionPool.Lent b = pool.borrow(new ConnectionPool.Key(url, "", List.of()), opener, RunScope.waitControl());
                        served.add(n);
                        Thread.sleep(50);
                        b.giveBack(true);
                    } catch (Exception e) {
                        served.add(-1);
                    }
                });
                waiters.add(t);
                // each asks once the one before it waits, so the order asked is 0, 1, 2, 3 on any runner (the
                // audit of layer 4, 2026-12-15: a sleep between them ordered nothing a loaded runner kept)
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
                // (the library's wait with no busy wait is untimed: WAITING)
                while (t.getState() != Thread.State.WAITING && t.getState() != Thread.State.TIMED_WAITING) {
                    assertTrue(System.nanoTime() < deadline, "waiter " + n + " never waited: " + t.getState());
                    Thread.sleep(1);
                }
            }
            assertTrue(served.isEmpty(), "none is served while the one connection is lent: " + served);
            held.giveBack(true);
            for (Thread t : waiters) {
                t.join(10_000);
            }
            assertEquals(List.of(0, 1, 2, 3), served, "served in the order they asked");
            // one place, lent: a request whose door named a wait before busy is refused once it has waited it
            ConnectionPool.Lent lent = pool.borrow(new ConnectionPool.Key(url, "", List.of()), opener, RunScope.waitControl());
            try (var serving = com.legend.base.RunScope.serving(
                    new com.legend.base.RunControl().busyAfter(Duration.ofMillis(200)))) {
                com.legend.error.Busy busy = assertThrows(com.legend.error.Busy.class,
                        () -> pool.borrow(new ConnectionPool.Key(url, "", List.of()), opener, RunScope.waitControl()));
                assertEquals(Duration.ofMillis(200), busy.retryAfter());
                assertTrue(busy.getMessage().contains("in other requests' use (1)"), busy.getMessage());
            } finally {
                lent.giveBack(false);
            }
            assertEquals(0, pool.open(url));
        }
    }

    /** A run's stop that comes while the borrow is in a driver's alive check (which then finds the idle connection
     *  dead) ends the borrow with the run's stop: no connection is opened after the stop, and the thread carries no
     *  interrupt out (SPIKE, 2026-12-20: the stop's interrupt is held off while the thread is in a driver, and sent as
     *  it leaves, so the borrow waits no more). */
    @Test
    void aStopDuringAnAliveCheckEndsTheBorrowWithoutOpeningAnother() throws Exception {
        String url = poolUrl("stop-in-check");
        java.util.concurrent.atomic.AtomicInteger opens = new java.util.concurrent.atomic.AtomicInteger();
        ConnectionPool.Opener opener = () -> {
            opens.incrementAndGet();
            return slowDeadCheck(com.legend.testbackend.TestBackends.byDriver().open());
        };
        ConnectionPool.Key key = new ConnectionPool.Key(url, "", List.of());
        pool.borrow(key, opener, null).giveBack(true);
        Thread.sleep(600);   // past the half second a connection given back is lent unasked
        com.legend.base.RunControl control = new com.legend.base.RunControl();
        Thread stopper = Thread.ofPlatform().start(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
            control.stop(com.legend.base.RunControl.Reason.GONE);
        });
        assertThrows(com.legend.base.RunControl.Stopped.class, () -> pool.borrow(key, opener, control));
        stopper.join();
        assertEquals(1, opens.get(), "no connection opened after the stop");
        assertFalse(Thread.currentThread().isInterrupted(), "no interrupt carried out of the borrow");
        assertEquals(0, pool.open(url), "the dead one closed");
    }

    /** A connection closed as it is given back while another request waits for the key is replaced for the waiter by
     *  the library ({@code reuseCapacity}), opened on the thread giving one back (the design's departure (e)). */
    @Test
    void aConnectionClosedWhileAnotherWaitsIsReplacedOnTheGivingThread() throws Exception {
        pool.close();
        pool = new CommonsConnectionPool(new CommonsConnectionPool.Settings(1,
                CommonsConnectionPool.Settings.DEFAULT.idle(), CommonsConnectionPool.Settings.DEFAULT.lifetime(),
                Duration.ZERO));
        ConnectionPool.use(pool);
        String url = poolUrl("replaced");
        List<Thread> openedOn = java.util.Collections.synchronizedList(new ArrayList<>());
        ConnectionPool.Opener opener = () -> {
            openedOn.add(Thread.currentThread());
            return com.legend.testbackend.TestBackends.byDriver().open();
        };
        ConnectionPool.Key key = new ConnectionPool.Key(url, "", List.of());
        ConnectionPool.Lent held = pool.borrow(key, opener, null);
        java.util.concurrent.atomic.AtomicBoolean served = new java.util.concurrent.atomic.AtomicBoolean();
        Thread waiter = Thread.ofPlatform().start(() -> {
            try {
                ConnectionPool.Lent b = pool.borrow(key, opener, null);
                served.set(!b.connection().isClosed());
                b.giveBack(false);
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
        });
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (waiter.getState() != Thread.State.WAITING) {
            assertTrue(System.nanoTime() < deadline, "the waiter never waited: " + waiter.getState());
            Thread.sleep(1);
        }
        held.giveBack(false);
        waiter.join(10_000);
        assertTrue(served.get(), "the waiter was lent an open connection");
        assertEquals(2, openedOn.size());
        assertSame(Thread.currentThread(), openedOn.get(1), "its replacement opened on the thread giving one back");
        assertEquals(0, pool.open(url));
    }

    /** {@code real}, whose alive check takes 300 ms and answers dead: a connection gone quiet. */
    private static java.sql.Connection slowDeadCheck(java.sql.Connection real) {
        return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                CommonsConnectionPoolTest.class.getClassLoader(), new Class<?>[] {java.sql.Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("isValid")) {
                        Thread.sleep(300);   // fails on an interrupt: none may reach it
                        return false;
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
