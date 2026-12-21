// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.Nullable;
import com.legend.base.RunControl;

import org.apache.commons.pool2.BaseKeyedPooledObjectFactory;
import org.apache.commons.pool2.PooledObject;
import org.apache.commons.pool2.impl.DefaultPooledObject;
import org.apache.commons.pool2.impl.EvictionConfig;
import org.apache.commons.pool2.impl.EvictionPolicy;
import org.apache.commons.pool2.impl.GenericKeyedObjectPool;
import org.apache.commons.pool2.impl.GenericKeyedObjectPoolConfig;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * WHAT EXEC KEEPS OPEN ACROSS REQUESTS (SPIKE, 2026-12-20: docs/designs/2026-12-20-commons-pool.md, proposed by the
 * contributor, awaiting the owner's ruling): Apache Commons Pool's {@link GenericKeyedObjectPool}, one for each
 * {@link Kind} exec borrows, in every process that runs exec (the server, the library, the test runner). Exec borrows
 * a thing for a session and gives it back when the session closes. What is kept, and how it is opened, checked and
 * closed, is the caller's ({@link Kind}, {@link Opener}): a connector's for its connections, exec's for its in-memory
 * databases; this class knows no JDBC. The library keeps the counts, the idle things (the most recently given back
 * lent first), the waiting borrowers (in the order they asked) and the evictor. Exec sends no statement here: the
 * opener sets a thing up as it opens it, and the session ends its transaction before giving it back.
 *
 * <p><b>What the library pools is a place, not the thing</b> ({@link Slot}): the library makes an empty place, cheaply,
 * and the borrower opens the thing into it on its own thread, after the library's wait, inside its run (an in-memory
 * database's make runs its loads, which need the run). So the library never opens a thing itself, on any thread: where
 * it makes a place for a waiter on the thread that freed one ({@code reuseCapacity}, after an {@code invalidateObject},
 * a return or an eviction), the place is empty, and the waiter opens into it. A thing given back not to be kept is
 * closed and its place dropped ({@code invalidateObject}), so no empty place waits idle ahead of live ones.
 *
 * <p>The rules, by the kind's shape: a {@link Shape#DATABASE} one a key, lent one request at a time (the borrow is the
 * request's turn), alive where it answers so, never closed for its age; a {@link Shape#CONNECTIONS} up to
 * {@link Settings#connections} a key, each closed past {@link Settings#lifetime} when it comes back or is found idle,
 * and asked whether it is alive only when idle longer than {@link #ALIVE_WITHOUT_CHECK}. Either: one idle past
 * {@link Settings#idle} closed by the evictor (the library's daemon thread); a dead one closed and opened again by its
 * borrower; no bound across keys ({@code maxTotal} -1: at a bound the library closes others' idle things for a
 * borrower whose own key is full).
 */
public final class ConnectionPool {

    /** How a kind of thing is kept. */
    public enum Shape {
        /** One a key, lent one request at a time (an in-memory database: the borrow is the request's turn on it),
         *  never closed for its age. */
        DATABASE,
        /** Up to {@link Settings#connections} a key, each serving at most {@link Settings#lifetime} (a server
         *  database's connections). */
        CONNECTIONS
    }

    /**
     * One kind of thing kept: its name (in a busy refusal), its shape, how it is asked whether it is alive, and how it
     * is closed. Declared once (a constant) by the code that opens it: a connector for its connections
     * (a server database's, {@link Sessions#SERVER_CONNECTIONS}), exec for its in-memory databases.
     */
    public record Kind<T>(String name, Shape shape, Alive<T> alive, Closer<T> closer) {
        public Kind {
            java.util.Objects.requireNonNull(name, "name");
            java.util.Objects.requireNonNull(shape, "shape");
            java.util.Objects.requireNonNull(alive, "alive");
            java.util.Objects.requireNonNull(closer, "closer");
        }
    }

    /** Whether a kept thing is alive; a check that fails answers no. */
    @FunctionalInterface
    public interface Alive<T> {
        boolean alive(T kept);
    }

    /** A kept thing closed; a failure is dropped by the pool. */
    @FunctionalInterface
    public interface Closer<T> {
        void close(T kept) throws Exception;
    }

    /** How a thing of a key is opened and set up: the borrowing session's, run on the borrowing thread. A failure
     *  leaves nothing open. */
    @FunctionalInterface
    public interface Opener<T, X extends Exception> {
        T open() throws X;
    }

    /**
     * What a kept thing reaches and how it was set up (a connection's URL, its identity and the statements it ran as it
     * was opened; an in-memory database's keeping key). Two things of one kind with one key are interchangeable; a pool
     * lends a key's things to that key's borrowers only. The first part names the thing in a test's count
     * ({@link #open}).
     */
    public record Key(List<String> parts) {
        public Key {
            parts = List.copyOf(parts);
            if (parts.isEmpty()) {
                throw new IllegalArgumentException("a key of no parts");
            }
        }

        public static Key of(String first, List<String> rest) {
            List<String> parts = new java.util.ArrayList<>();
            parts.add(first);
            parts.addAll(rest);
            return new Key(parts);
        }
    }

    /** A borrowed thing, given back once. */
    public interface Lent<T> {

        T held();

        /**
         * The thing given back: kept for the key's next borrower where {@code reusable} (its transaction ended, and
         * nothing of the request's own left on it), else closed. Never fails: by now the request's answer is produced,
         * and a thing that will not close is dropped. Only the first give-back counts.
         */
        void giveBack(boolean reusable);
    }

    /** How many connections a key holds, how long a thing stays idle, how long a connection serves, and how often the
     *  evictor runs (none: zero). */
    public record Settings(int connections, Duration idle, Duration lifetime, Duration evictEvery) {

        /** 8 connections a key, 10 minutes idle, 30 minutes a connection (the keeper's limits on main, D12; HikariCP's
         *  lifetime), evicted every minute. */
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

    private final Settings settings;
    private final ConcurrentHashMap<Kind<?>, Pooled<?>> pools = new ConcurrentHashMap<>();

    /** The process's one pool, with {@link Settings#DEFAULT}: what every session exec opens borrows from. */
    private static final AtomicReference<ConnectionPool> PROCESS =
            new AtomicReference<>(new ConnectionPool(Settings.DEFAULT));

    /** A pool of its own with {@code settings}: a test's, used alone or put in the process's place ({@link #use}). */
    ConnectionPool(Settings settings) {
        this.settings = settings;
    }

    /** The pool exec borrows from: the process's one. */
    static ConnectionPool inUse() {
        return PROCESS.get();
    }

    /** {@code pool} borrowed from in the process's pool's place, from now on, and the one it replaces given back: a
     *  test's, to borrow with settings of its own. */
    static ConnectionPool use(ConnectionPool pool) {
        return PROCESS.getAndSet(java.util.Objects.requireNonNull(pool, "pool"));
    }

    /**
     * A thing of {@code kind} and {@code key}: one kept, or one {@code opener} opens on this thread. Where the key's
     * things are all lent, the borrow waits, in the order borrowers asked: until one comes back, at most
     * {@code control}'s busy wait ({@link RunControl#busy}; then {@link com.legend.error.Busy}), and never past
     * {@code control}'s stop or bound (then its {@link RunControl.Stopped}). With no control, until one comes back.
     */
    <T, X extends Exception> Lent<T> borrow(Kind<T> kind, Key key, Opener<T, X> opener, @Nullable RunControl control)
            throws X {
        return pooled(kind).borrow(key, opener, kept -> true, control);
    }

    /**
     * {@link #borrow(Kind, Key, Opener, RunControl)}, where a kept thing that does not {@code fit} this borrower (a
     * database file opened in the other access mode) is closed and {@code opener} opens one in its place, on this
     * thread, within the borrow: no other borrower of the key comes between. For a {@link Shape#DATABASE} kind, whose
     * one thing a key is lent to one borrower at a time.
     */
    <T, X extends Exception> Lent<T> borrow(Kind<T> kind, Key key, Opener<T, X> opener,
            java.util.function.Predicate<T> fits, @Nullable RunControl control) throws X {
        return pooled(kind).borrow(key, opener, fits, control);
    }

    /** Every idle thing of {@code kind} closed now, and none lent closed: for a caller that must have them closed
     *  before they would be idle (a test that deletes the database file it read). */
    void closeIdle(Kind<?> kind) {
        Pooled<?> pooled = pools.get(kind);
        if (pooled != null) {
            pooled.pool.clear();
        }
    }

    /** How many things of {@code kind} whose key's first part is {@code first} are open, lent and kept together: a
     *  test's. */
    int open(Kind<?> kind, String first) {
        Pooled<?> pooled = pools.get(kind);
        return pooled == null ? 0 : pooled.open(first);
    }

    /** The first parts of the keys of {@code kind} with a thing open: a test's. */
    java.util.Set<String> firsts(Kind<?> kind) {
        Pooled<?> pooled = pools.get(kind);
        return pooled == null ? java.util.Set.of() : pooled.firsts();
    }

    /** Every evictor's run, now: a test's. */
    void evict() throws Exception {
        for (Pooled<?> pooled : pools.values()) {
            pooled.pool.evict();
        }
    }

    /** Everything closed, and no more lent: a test's. */
    void close() {
        pools.values().forEach(Pooled::closed);
    }

    @SuppressWarnings("unchecked")
    private <T> Pooled<T> pooled(Kind<T> kind) {
        return (Pooled<T>) pools.computeIfAbsent(kind, k -> new Pooled<>(kind, settings));
    }

    /** One kind's library pool, and how many of its things each key has open. */
    private static final class Pooled<T> {
        private final Kind<T> kind;
        private final Settings settings;
        private final @Nullable Duration lifetime;
        private final GenericKeyedObjectPool<Borrowing, Slot<T>> pool;
        private final ConcurrentHashMap<Key, Integer> open = new ConcurrentHashMap<>();

        Pooled(Kind<T> kind, Settings settings) {
            this.kind = kind;
            this.settings = settings;
            boolean connections = kind.shape() == Shape.CONNECTIONS;
            this.lifetime = connections ? settings.lifetime() : null;
            int perKey = connections ? settings.connections() : 1;
            GenericKeyedObjectPoolConfig<Slot<T>> config = new GenericKeyedObjectPoolConfig<>();
            config.setMaxTotalPerKey(perKey);
            config.setMaxIdlePerKey(perKey);
            config.setMinIdlePerKey(0);
            config.setMaxTotal(-1);
            config.setBlockWhenExhausted(true);
            config.setFairness(true);
            config.setLifo(true);
            config.setTestOnBorrow(true);
            config.setTestOnCreate(false);
            config.setTestOnReturn(false);
            config.setTestWhileIdle(false);
            // a place freed is made again, empty, for a waiter of its key on the thread that freed it (the library's
            // reuseCapacity): on a give-back, and after the evictor's run, which can drop a place a borrower had just
            // polled and then parked for (its allocate refused while the place was under test)
            config.setReuseCapacityOnReturn(true);
            config.setReuseCapacityOnMaintenance(true);
            config.setMinEvictableIdleDuration(settings.idle());
            config.setNumTestsPerEvictionRun(-1);
            config.setEvictionPolicy(new Expired<>(lifetime));
            config.setTimeBetweenEvictionRuns(settings.evictEvery().isZero() ? Duration.ofMillis(-1)
                    : settings.evictEvery());
            config.setJmxEnabled(false);
            this.pool = new GenericKeyedObjectPool<>(new Places(), config);
        }

        <X extends Exception> Lent<T> borrow(Key key, Opener<T, X> opener, java.util.function.Predicate<T> fits,
                @Nullable RunControl control) throws X {
            Borrowing borrowing = new Borrowing(key, new Waiter());
            Duration busy = control == null ? null : control.busy();
            Slot<T> slot = borrowed(borrowing, busy, control);
            boolean lent = false;
            try {
                if (borrowing.waiter().stopped() && control != null) {
                    control.check();   // the stop came as the wait ended: the place goes back as it is
                }
                Opened<T> opened = slot.opened();
                if (opened != null && !fits.test(opened.held())) {
                    // kept as another borrower needed it: closed here, its place this borrow's to open into
                    emptied(key, slot, null);
                    opened = null;
                }
                if (opened == null) {
                    // opened here, on the borrower's thread, inside its run, after the library's wait
                    opened = new Opened<>(opener.open(), Instant.now());
                    slot.fill(opened);
                    open.merge(key, 1, Integer::sum);
                }
                T held = opened.held();
                lent = true;
                AtomicBoolean out = new AtomicBoolean(true);
                return new Lent<>() {
                    @Override
                    public T held() {
                        return held;
                    }

                    @Override
                    public void giveBack(boolean reusable) {
                        if (out.compareAndSet(true, false)) {
                            givenBack(borrowing, slot, reusable);
                        }
                    }
                };
            } finally {
                if (!lent) {
                    givenBack(borrowing, slot, true);   // a failed open's place is empty: dropped
                }
            }
        }

        /**
         * The borrow of a place, waiting at most {@code busy} (none: until one comes back) and stopped with
         * {@code control}: the library's wait ends only when a place comes back, at its timeout or by an interrupt, so
         * the control's stop interrupts this thread while it waits in the library, and never while it is in an alive
         * check or a close ({@link Waiter}: a driver's NIO channel closes on an interrupt); its watch is closed under
         * the control's lock before the interrupt is cleared, so none reaches the thread after the borrow. An interrupt
         * from elsewhere does not end the wait; it is kept.
         */
        private Slot<T> borrowed(Borrowing borrowing, @Nullable Duration busy, @Nullable RunControl control) {
            boolean interruptedBefore = Thread.interrupted();
            long until = busy == null ? 0L : System.nanoTime() + busy.toNanos();
            try {
                while (true) {
                    Duration wait = busy == null ? Duration.ofMillis(-1)
                            : Duration.ofNanos(Math.max(0L, until - System.nanoTime()));
                    // a control no timer stops is stopped at its bound by its own thread's reading of the clock: the
                    // one wait ends there too (a stop already made, or a bound passed, refuses the watch at once)
                    Duration bound = control == null ? null : control.untilBound();
                    if (bound != null && (wait.isNegative() || bound.compareTo(wait) < 0)) {
                        wait = bound;
                    }
                    RunControl.Watch stops = control == null ? null : control.watch(borrowing.waiter());
                    try {
                        return pool.borrowObject(borrowing, wait);
                    } catch (InterruptedException e) {
                        // the control's stop, or an interrupt from elsewhere: told apart below, the watch closed
                    } catch (NoSuchElementException e) {
                        if (control != null && control.stopDue()) {
                            control.check();   // the bound came first: the run's stop, for its deadline
                        }
                        throw busy(busy);
                    } catch (Exception e) {
                        // the library's signature: nothing else checked comes from it (the factory throws nothing)
                        if (e instanceof RuntimeException unchecked) {
                            throw unchecked;
                        }
                        throw new IllegalStateException("the pool's borrow failed", e);
                    } finally {
                        // no interrupt arrives once the watch is closed (under the control's lock): one that arrived
                        // after the borrow is cleared here, before the thread reaches a driver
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

        private com.legend.error.Busy busy(@Nullable Duration busy) {
            // the keeper's words for a database, and the keeper pool's for connections (on main until 2026-12-20)
            String what = kind.shape() == Shape.DATABASE ? "the database this request reads is in another request's use"
                    : "every " + kind.name() + " is in other requests' use (" + settings.connections() + ")";
            return new com.legend.error.Busy(what + ", and was not free within " + (busy == null ? 0 : busy.toMillis())
                    + " ms: ask again", busy == null ? Duration.ZERO : busy);
        }

        /** {@code slot} given back: what it holds kept for the key's next borrower where {@code keeps} and within its
         *  lifetime; else closed (on this thread, no stop's interrupt can reach it now) and its place dropped, as is an
         *  empty one (a failed open's): the library makes a waiter of the key a place of its own, empty, to open into.
         *  Any failure dropped: a give-back never fails the request, whose answer is produced by now. */
        private void givenBack(Borrowing borrowing, Slot<T> slot, boolean keeps) {
            Opened<T> opened = slot.opened();
            boolean kept = opened != null && keeps && !opened.expired(Instant.now(), lifetime);
            if (!kept) {
                emptied(borrowing.key(), slot, null);
            }
            try {
                if (kept) {
                    pool.returnObject(borrowing, slot);
                } else {
                    pool.invalidateObject(borrowing, slot);
                }
            } catch (Exception e) {
                // dropped: the library frees the place's count in its own finally
            }
        }

        /** {@code slot}'s thing closed, its close's failure dropped, and its key's count taken down; in an alive check
         *  or an evictor's close, marked as a driver's work for {@code waiter} (none: off any borrow's wait). */
        private void emptied(Key key, Slot<T> slot, @Nullable Waiter waiter) {
            Opened<T> opened = slot.empty();
            if (opened == null) {
                return;
            }
            open.computeIfPresent(key, (k, n) -> n > 1 ? n - 1 : null);
            Waiter.inDriver(waiter, () -> {
                try {
                    kind.closer().close(opened.held());
                } catch (Exception e) {
                    // dropped: the thing is forgotten either way
                }
            });
        }

        int open(String first) {
            int sum = 0;
            for (var entry : open.entrySet()) {
                if (entry.getKey().parts().get(0).equals(first)) {
                    sum += entry.getValue();
                }
            }
            return sum;
        }

        java.util.Set<String> firsts() {
            java.util.Set<String> firsts = new java.util.TreeSet<>();
            for (var entry : open.keySet()) {
                firsts.add(entry.parts().get(0));
            }
            return firsts;
        }

        void closed() {
            pool.close();
        }

        /**
         * The library's factory: a place made empty (no I/O, no thread's run needed); lent where empty, or where what
         * it holds is within its lifetime and alive (asked, for a connection, only when idle longer than
         * {@link #ALIVE_WITHOUT_CHECK}; not asked once the borrower's run was stopped, which gives it back at its next
         * statement); emptied, and lent empty for its borrower to open again, where it is not; its thing closed when
         * the library drops the place (the evictor's).
         */
        private final class Places extends BaseKeyedPooledObjectFactory<Borrowing, Slot<T>> {

            @Override
            public Slot<T> create(Borrowing key) {
                return new Slot<>();
            }

            @Override
            public PooledObject<Slot<T>> wrap(Slot<T> slot) {
                return new DefaultPooledObject<>(slot);
            }

            @Override
            public boolean validateObject(Borrowing key, PooledObject<Slot<T>> p) {
                Slot<T> slot = p.getObject();
                Opened<T> opened = slot.opened();
                if (opened == null) {
                    return true;
                }
                if (opened.expired(Instant.now(), lifetime)) {
                    emptied(key.key(), slot, key.waiter());
                    return true;
                }
                if (key.waiter().stopped()) {
                    return true;
                }
                if (kind.shape() == Shape.CONNECTIONS && p.getIdleDuration().compareTo(ALIVE_WITHOUT_CHECK) < 0) {
                    return true;
                }
                AtomicBoolean alive = new AtomicBoolean();
                Waiter.inDriver(key.waiter(), () -> alive.set(kind.alive().alive(opened.held())));
                if (!alive.get()) {
                    emptied(key.key(), slot, key.waiter());
                }
                return true;
            }

            @Override
            public void destroyObject(Borrowing key, PooledObject<Slot<T>> p) {
                emptied(key.key(), p.getObject(), key.waiter());
            }
        }
    }

    /** A key as the library holds it: equal by its {@link Key} alone, carrying the waiter of the borrow that passed it
     *  (the library calls the factory with the borrow's own key; the evictor with the one the library stored, off
     *  that borrow's thread, where {@link Waiter} does nothing). */
    record Borrowing(Key key, Waiter waiter) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Borrowing b && b.key.equals(key);
        }

        @Override
        public int hashCode() {
            return key.hashCode();
        }
    }

    /** A place in the library's pool: empty, or holding a thing and when it was opened. Read and changed by the one
     *  thread the library lends it to, or by the evictor while the library holds it for eviction. */
    static final class Slot<T> {
        private final AtomicReference<@Nullable Opened<T>> opened = new AtomicReference<>();

        @Nullable Opened<T> opened() {
            return opened.get();
        }

        void fill(Opened<T> thing) {
            opened.set(thing);
        }

        @Nullable Opened<T> empty() {
            return opened.getAndSet(null);
        }
    }

    /** A thing and when it was opened. */
    record Opened<T>(T held, Instant born) {
        /** Whether it served {@code lifetime} by {@code now} (none: never). */
        boolean expired(Instant now, @Nullable Duration lifetime) {
            return lifetime != null && Duration.between(born, now).compareTo(lifetime) >= 0;
        }
    }

    /**
     * A borrow's thread as its run's stop sees it: interrupted by the stop ({@link #cancel}) only while it is not in a
     * driver. The factory marks the thread in a driver around each alive check and close it makes on the borrow's
     * thread ({@link #inDriver}), under this object's lock, so a stop's check and the thread's entry never cross. Once
     * the stop came the borrow waits no more: a stop's interrupt that came just before an entry is cleared there, a
     * stop that came while the thread was in a driver interrupts it as it leaves (so the library's next wait ends at
     * once), and an idle thing is lent without its alive check (the borrow then gives it back and stops).
     */
    static final class Waiter implements RunControl.Cancel {
        private final Thread thread = Thread.currentThread();
        /** Whether the thread is in a driver's work, and whether the run's stop came: set and read under this lock. */
        private final AtomicBoolean inDriver = new AtomicBoolean();
        private final AtomicBoolean stopped = new AtomicBoolean();

        @Override
        public synchronized void cancel() {
            stopped.set(true);
            if (!inDriver.get()) {
                thread.interrupt();
            }
        }

        /** Whether the run's stop has come to this borrow. */
        synchronized boolean stopped() {
            return stopped.get();
        }

        /** {@code call} run as a driver's work: on {@code waiter}'s borrowing thread, no stop's interrupt reaches it;
         *  elsewhere (no waiter, another thread) run as it is. */
        static void inDriver(@Nullable Waiter waiter, Runnable call) {
            if (waiter == null || Thread.currentThread() != waiter.thread) {
                call.run();
                return;
            }
            synchronized (waiter) {
                if (waiter.stopped.get()) {
                    Thread.interrupted();   // the stop's, made before the thread came here: cleared before the driver
                }
                waiter.inDriver.set(true);
            }
            try {
                call.run();
            } finally {
                synchronized (waiter) {
                    waiter.inDriver.set(false);
                    if (waiter.stopped.get()) {
                        waiter.thread.interrupt();   // the stop came: the library's next wait, if any, ends at once
                    }
                }
            }
        }
    }

    /** The evictor's rule: a thing idle past the idle close, or past its lifetime (none: never), is closed. */
    private static final class Expired<T> implements EvictionPolicy<Slot<T>> {
        private final @Nullable Duration lifetime;

        Expired(@Nullable Duration lifetime) {
            this.lifetime = lifetime;
        }

        @Override
        public boolean evict(EvictionConfig config, PooledObject<Slot<T>> underTest, int idleCount) {
            Opened<T> opened = underTest.getObject().opened();
            return underTest.getIdleDuration().compareTo(config.getIdleEvictDuration()) > 0
                    || opened != null && opened.expired(Instant.now(), lifetime);
        }
    }
}
