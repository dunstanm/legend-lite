// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server.pool;

import com.legend.base.Nullable;
import com.legend.base.RunControl;
import com.legend.exec.ConnectionPool;

import org.apache.commons.pool2.BaseKeyedPooledObjectFactory;
import org.apache.commons.pool2.PooledObject;
import org.apache.commons.pool2.impl.DefaultPooledObject;
import org.apache.commons.pool2.impl.EvictionConfig;
import org.apache.commons.pool2.impl.EvictionPolicy;
import org.apache.commons.pool2.impl.GenericKeyedObjectPool;
import org.apache.commons.pool2.impl.GenericKeyedObjectPoolConfig;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * THE SHIPPED SERVER'S CONNECTION POOL (SPIKE, 2026-12-20: docs/designs/2026-12-20-commons-pool.md, proposed by the
 * contributor, awaiting the owner's ruling): Apache Commons Pool's {@link GenericKeyedObjectPool}, one pool of
 * connections per {@link ConnectionPool.Key}, installed by the server's main ({@link ConnectionPool#use}). The library
 * keeps the counts, the idle connections (the most recently given back lent first), the waiting borrowers (in the order
 * they asked) and the evictor thread; this class says how a connection is opened, checked and closed
 * ({@link Connections}), which is the per-connector contract a pool needs.
 *
 * <p>Its rules are those the keeper's pool had (docs/designs/2026-12-13-server-database-pool.md): at most
 * {@link Settings#connections} a key, lent and idle together; one idle past {@link Settings#idle} closed by the evictor;
 * one past {@link Settings#lifetime} closed when it comes back or found idle; one idle longer than
 * {@link #ALIVE_WITHOUT_CHECK} asked whether it is alive before it is lent, a dead one closed and the next one lent or
 * opened in its place; no bound across keys ({@code maxTotal} -1: at a bound the library closes others' idle
 * connections for a borrower whose own key is full).
 */
public final class CommonsConnectionPool implements ConnectionPool {

    /** How many connections a key holds, how long one stays idle, how long one serves, and how often the evictor runs. */
    public record Settings(int connections, Duration idle, Duration lifetime, Duration evictEvery) {

        /** The keeper's limits: 8 connections a key, 10 minutes idle, 30 minutes a connection, evicted every minute. */
        public static final Settings DEFAULT = new Settings(8, Duration.ofMinutes(10), Duration.ofMinutes(30),
                Duration.ofMinutes(1));

        public Settings {
            if (connections < 1 || idle.isNegative() || lifetime.isNegative() || evictEvery.isNegative()) {
                throw new IllegalArgumentException("a pool's settings: one connection a key at least, and no duration"
                        + " less than none; not " + connections + ", " + idle + ", " + lifetime + ", " + evictEvery);
            }
        }
    }

    /** How long a connection given back is lent again without asking whether it is alive (HikariCP's 500 ms). */
    static final Duration ALIVE_WITHOUT_CHECK = Duration.ofMillis(500);

    /** How long the ask whether a connection is alive waits, in JDBC's whole seconds. */
    private static final int ALIVE_CHECK_SECONDS = 1;

    private final Settings settings;
    private final GenericKeyedObjectPool<Opening, Opened> pool;

    public CommonsConnectionPool(Settings settings) {
        this.settings = settings;
        GenericKeyedObjectPoolConfig<Opened> config = new GenericKeyedObjectPoolConfig<>();
        config.setMaxTotalPerKey(settings.connections());
        config.setMaxIdlePerKey(settings.connections());
        config.setMinIdlePerKey(0);
        config.setMaxTotal(-1);
        config.setBlockWhenExhausted(true);
        config.setFairness(true);
        config.setLifo(true);
        config.setTestOnBorrow(true);
        config.setTestOnCreate(false);
        config.setTestOnReturn(false);
        config.setTestWhileIdle(false);
        config.setMinEvictableIdleDuration(settings.idle());
        config.setNumTestsPerEvictionRun(-1);
        config.setEvictionPolicy(new Expired(settings.lifetime()));
        config.setTimeBetweenEvictionRuns(settings.evictEvery().isZero() ? Duration.ofMillis(-1)
                : settings.evictEvery());
        config.setJmxEnabled(false);
        this.pool = new GenericKeyedObjectPool<>(new Connections(settings.lifetime()), config);
    }

    /** A pool with {@code settings} installed as the one exec borrows from ({@link ConnectionPool#use}): the server's
     *  main, before its first request. */
    public static CommonsConnectionPool install(Settings settings) {
        CommonsConnectionPool pool = new CommonsConnectionPool(settings);
        ConnectionPool.use(pool);
        return pool;
    }

    @Override
    public Lent borrow(Key key, Opener opener, @Nullable RunControl control) throws SQLException {
        Opening opening = new Opening(key, opener, new Waiter(control));
        Duration busy = control == null ? null : control.busy();
        Opened opened = borrowed(opening, busy, control);
        AtomicBoolean out = new AtomicBoolean(true);
        return new Lent() {
            @Override
            public Connection connection() {
                return opened.connection();
            }

            @Override
            public void giveBack(boolean reusable) {
                if (out.compareAndSet(true, false)) {
                    givenBack(opening, opened, reusable && !opened.expired(Instant.now(), settings.lifetime()));
                }
            }
        };
    }

    /**
     * The borrow, waiting at most {@code busy} (none: until one comes back) and stopped with {@code control}: the
     * library's wait ends only when a connection comes back, at its timeout or by an interrupt, so the control's stop
     * interrupts this thread while it waits in the library, and never while it is in a driver ({@link Waiter}: a
     * driver's NIO channel closes on an interrupt); its watch is closed under the control's lock before the interrupt
     * is cleared, so none reaches the thread after the borrow. An interrupt from elsewhere does not end the wait; it
     * is kept.
     */
    private Opened borrowed(Opening opening, @Nullable Duration busy, @Nullable RunControl control)
            throws SQLException {
        boolean interruptedBefore = Thread.interrupted();
        long until = busy == null ? 0L : System.nanoTime() + busy.toNanos();
        try {
            while (true) {
                Duration wait = busy == null ? Duration.ofMillis(-1)
                        : Duration.ofNanos(Math.max(0L, until - System.nanoTime()));
                RunControl.Watch stops = control == null ? null : control.watch(opening.waiter());
                try {
                    return pool.borrowObject(opening, wait);
                } catch (InterruptedException e) {
                    // the control's stop, or an interrupt from elsewhere: told apart below, the watch closed
                } catch (NoSuchElementException e) {
                    throw new com.legend.error.Busy("every connection of the database this request reads is in"
                            + " other requests' use (" + settings.connections() + "), and was not free within "
                            + (busy == null ? 0 : busy.toMillis()) + " ms: ask again", busy == null ? Duration.ZERO
                            : busy);
                } catch (SQLException | RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException("the pool's borrow failed", e);
                } finally {
                    // no interrupt arrives once the watch is closed (under the control's lock): one that arrived after
                    // the borrow is cleared here, before the thread reaches a driver
                    if (stops != null) {
                        stops.close();
                    }
                    if (Thread.interrupted()) {
                        interruptedBefore |= control == null || !control.stopDue();
                    }
                }
                if (control != null && control.stopDue()) {
                    control.check();
                }
                interruptedBefore = true;
            }
        } finally {
            if (interruptedBefore) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** {@code opened} kept for the key's next borrower where {@code keeps}, else closed and its count freed; any
     *  failure dropped: a give-back never fails the request, whose answer is produced by now. */
    private void givenBack(Opening opening, Opened opened, boolean keeps) {
        try {
            if (keeps) {
                pool.returnObject(opening, opened);
            } else {
                pool.invalidateObject(opening, opened);
            }
        } catch (Exception e) {
            // dropped: the library frees the connection's count in its own finally; the connection is forgotten
        }
    }

    @Override
    public int open(String url) {
        int open = 0;
        for (Opening key : pool.getKeys()) {
            if (key.key().url().equals(url)) {
                open += pool.getNumActive(key) + pool.getNumIdle(key);
            }
        }
        return open;
    }

    /** The URLs of the server databases with a connection open: a test's. */
    public java.util.Set<String> urls() {
        java.util.Set<String> urls = new java.util.TreeSet<>();
        for (Opening key : pool.getKeys()) {
            if (pool.getNumActive(key) + pool.getNumIdle(key) > 0) {
                urls.add(key.key().url());
            }
        }
        return urls;
    }

    /** The evictor's run, now: a test's. */
    public void evict() throws Exception {
        pool.evict();
    }

    /** Every connection closed, and no more lent: the server's stop, and a test's. */
    public void close() {
        pool.close();
    }

    /** A key as the library holds it: equal by its {@link Key} alone, carrying the opener and the waiter of the borrow
     *  that made it (the library calls the factory with the borrow's own key; with another borrow's only where it
     *  opens a connection for a waiter on the thread giving one back, where {@link Waiter} does nothing). */
    record Opening(Key key, Opener opener, Waiter waiter) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Opening o && o.key.equals(key);
        }

        @Override
        public int hashCode() {
            return key.hashCode();
        }
    }

    /**
     * A borrow's thread as its run's stop sees it: interrupted by the stop ({@link #cancel}) only while it is not in a
     * driver. The factory marks the thread in a driver around each open, alive check and close it makes on the
     * borrow's thread ({@link #inDriver}), under this object's lock, so a stop's check and the thread's entry never
     * cross. Once the stop came the borrow waits no more: a stop's interrupt that came just before an entry is cleared
     * there, a stop that came while the thread was in a driver interrupts it as it leaves (so the library's next wait
     * ends at once), an open the stop came before is refused (the run's {@link RunControl.Stopped}), and an idle
     * connection is lent without its alive check (the run stops at its next statement and gives it back).
     */
    static final class Waiter implements RunControl.Cancel {
        private final Thread thread = Thread.currentThread();
        private final @Nullable RunControl control;
        private boolean inDriver;
        private boolean stopped;

        Waiter(@Nullable RunControl control) {
            this.control = control;
        }

        @Override
        public synchronized void cancel() {
            stopped = true;
            if (!inDriver) {
                thread.interrupt();
            }
        }

        /** Whether the run's stop has come to this borrow. */
        synchronized boolean stopped() {
            return stopped;
        }

        /** {@code call} run as a driver's work: on the borrow's own thread, no stop's interrupt reaches it. */
        <T> T inDriver(DriverCall<T> call) throws SQLException {
            if (Thread.currentThread() != thread) {
                return call.run();
            }
            synchronized (this) {
                if (stopped) {
                    Thread.interrupted();   // the stop's, made before the thread came here: cleared before the driver
                }
                inDriver = true;
            }
            try {
                return call.run();
            } finally {
                synchronized (this) {
                    inDriver = false;
                    if (stopped) {
                        thread.interrupt();   // the stop came: the library's next wait, if any, ends at once
                    }
                }
            }
        }

        /** Refuses an open on the borrow's thread once the run's stop came: its {@link RunControl.Stopped}. */
        void refuseOpenAfterStop() {
            if (Thread.currentThread() == thread && stopped() && control != null) {
                Thread.interrupted();   // the stop's: not carried into the run's stop
                control.check();
            }
        }
    }

    /** One call into a driver. */
    @FunctionalInterface
    interface DriverCall<T> {
        T run() throws SQLException;
    }

    /** A pooled connection and when it was opened. */
    record Opened(Connection connection, Instant born) {
        boolean expired(Instant now, Duration lifetime) {
            return Duration.between(born, now).compareTo(lifetime) >= 0;
        }
    }

    /**
     * How a connection is opened, checked and closed: the factory the library calls. Opened by the borrow's
     * {@link Opener}; lent where it is within its lifetime and, idle longer than {@link #ALIVE_WITHOUT_CHECK}, answers
     * that it is alive; closed with a close's failure dropped.
     */
    private static final class Connections extends BaseKeyedPooledObjectFactory<Opening, Opened> {
        private final Duration lifetime;

        Connections(Duration lifetime) {
            this.lifetime = lifetime;
        }

        @Override
        public Opened create(Opening key) throws SQLException {
            key.waiter().refuseOpenAfterStop();
            return key.waiter().inDriver(() -> new Opened(key.opener().open(), Instant.now()));
        }

        @Override
        public PooledObject<Opened> wrap(Opened opened) {
            return new DefaultPooledObject<>(opened);
        }

        @Override
        public boolean validateObject(Opening key, PooledObject<Opened> p) {
            if (p.getLastReturnInstant().equals(p.getCreateInstant())) {
                return true;   // opened for this borrow, never given back: lent as it is
            }
            Opened opened = p.getObject();
            if (opened.expired(Instant.now(), lifetime)) {
                return false;
            }
            if (p.getIdleDuration().compareTo(ALIVE_WITHOUT_CHECK) < 0 || key.waiter().stopped()) {
                return true;   // just given back; or the run's stop came: lent unchecked, the run gives it back
            }
            try {
                return key.waiter().inDriver(() -> opened.connection().isValid(ALIVE_CHECK_SECONDS));
            } catch (SQLException e) {
                return false;
            }
        }

        @Override
        public void destroyObject(Opening key, PooledObject<Opened> p) {
            try {
                key.waiter().inDriver(() -> {
                    p.getObject().connection().close();
                    return Boolean.TRUE;
                });
            } catch (SQLException e) {
                // dropped: the connection is forgotten either way
            }
        }
    }

    /** The evictor's rule: a connection idle past the idle close, or past its lifetime, is closed. */
    private static final class Expired implements EvictionPolicy<Opened> {
        private final Duration lifetime;

        Expired(Duration lifetime) {
            this.lifetime = lifetime;
        }

        @Override
        public boolean evict(EvictionConfig config, PooledObject<Opened> underTest, int idleCount) {
            return underTest.getIdleDuration().compareTo(config.getIdleEvictDuration()) > 0
                    || underTest.getObject().expired(Instant.now(), lifetime);
        }
    }
}
