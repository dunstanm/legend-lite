// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.Nullable;
import com.legend.base.RunControl;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * WHAT EXEC KEEPS OPEN ACROSS REQUESTS, AS EXEC TAKES IT (SPIKE, 2026-12-20: docs/designs/2026-12-20-commons-pool.md,
 * proposed by the contributor, awaiting the owner's ruling): a server database's connections, and in-memory databases
 * (an in-memory database is its one connection). Exec borrows one for a session and gives it back when the session
 * closes. What is kept, and how it is opened, checked and closed, is the caller's ({@link Kind}, {@link Opener}): a
 * connector's for its connections, exec's for its in-memory databases; this interface knows no JDBC.
 *
 * <p>How things are kept between requests is not exec's: the core's own is {@link #own} (a server database's connection
 * opened for each session and closed with it, what the core did before the serving path's step 6; an in-memory
 * database kept by the core's keeper, as it was), and the shipped server installs a pooling library's ({@link #use}, at
 * its start, before its first request). Exec sends no statement here: the opener sets a thing up as it opens it, and
 * the session ends its transaction before giving it back.
 */
public interface ConnectionPool {

    /** How a kind of thing is kept. */
    enum Shape {
        /** One a key, lent one request at a time (an in-memory database: the borrow is the request's turn on it),
         *  never closed for its age; the core's own keeps it in its keeper ({@link Keeper.Databases}). */
        DATABASE,
        /** Up to the pool's limit a key, each serving at most the pool's lifetime (a server database's connections);
         *  the core's own keeps none: one opened for each borrow. */
        CONNECTIONS
    }

    /**
     * One kind of thing kept: its name (in a busy refusal), its shape, how it is asked whether it is alive, and how it
     * is closed. Declared once (a constant) by the code that opens it: a connector for its connections
     * (a server database's, {@link Sessions#SERVER_CONNECTIONS}), exec for its in-memory databases.
     */
    record Kind<T>(String name, Shape shape, Alive<T> alive, Closer<T> closer) {
        public Kind {
            java.util.Objects.requireNonNull(name, "name");
            java.util.Objects.requireNonNull(shape, "shape");
            java.util.Objects.requireNonNull(alive, "alive");
            java.util.Objects.requireNonNull(closer, "closer");
        }
    }

    /** Whether a kept thing is alive; a check that fails answers no. */
    @FunctionalInterface
    interface Alive<T> {
        boolean alive(T kept);
    }

    /** A kept thing closed; a failure is dropped by the pool. */
    @FunctionalInterface
    interface Closer<T> {
        void close(T kept) throws Exception;
    }

    /** How a thing of a key is opened and set up: the borrowing session's, run on the borrowing thread. A failure
     *  leaves nothing open. */
    @FunctionalInterface
    interface Opener<T, X extends Exception> {
        T open() throws X;
    }

    /**
     * What a kept thing reaches and how it was set up (a connection's URL, its identity and the statements it ran as it
     * was opened; an in-memory database's keeping key). Two things of one kind with one key are interchangeable; a pool
     * lends a key's things to that key's borrowers only. The first part names the thing in a test's count
     * ({@link #open}).
     */
    record Key(List<String> parts) {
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
    interface Lent<T> {

        T held();

        /**
         * The thing given back: kept for the key's next borrower where {@code reusable} (its transaction ended, and
         * nothing of the request's own left on it), else closed. Never fails: by now the request's answer is produced,
         * and a thing that will not close is dropped. Only the first give-back counts.
         */
        void giveBack(boolean reusable);
    }

    /**
     * A thing of {@code kind} and {@code key}: one kept, or one {@code opener} opens on this thread. Where the key's
     * things are all lent, the borrow waits, in the order borrowers asked: until one comes back, at most
     * {@code control}'s busy wait ({@link RunControl#busy}; then {@link com.legend.error.Busy}), and never past
     * {@code control}'s stop (then its {@link RunControl.Stopped}). With no control, until one comes back.
     */
    <T, X extends Exception> Lent<T> borrow(Kind<T> kind, Key key, Opener<T, X> opener, @Nullable RunControl control)
            throws X;

    /** How many things of {@code kind} whose key's first part is {@code first} are open, lent and kept together: a
     *  test's. */
    int open(Kind<?> kind, String first);

    /** The pool exec borrows from: {@link #own} until a server installs its own. */
    static ConnectionPool inUse() {
        return Installed.inUse();
    }

    /** Installs {@code pool} as the one exec borrows from, from now on, and gives back the one it replaces. */
    static ConnectionPool use(ConnectionPool pool) {
        return Installed.use(pool);
    }

    /** The core's own: a connection a borrow; an in-memory database kept by the keeper. */
    static ConnectionPool own() {
        return Installed.OWN;
    }

    /**
     * {@link #own}: a {@link Shape#CONNECTIONS} thing opened for each borrow and closed when given back, counted while
     * it is lent; a {@link Shape#DATABASE} kept by the keeper ({@link Keeper.Databases}, one a kind: made once by the
     * first request, closed when idle past the keeper's limits or past its most kept), each borrow taking its turn on
     * it ({@link Wait.Turn}, served in the order asked, busy after the run's wait, reentrant for one thread).
     */
    final class Own implements ConnectionPool {
        private final ConcurrentHashMap<List<Object>, AtomicInteger> lent = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<Kind<?>, Keeper.Databases<?>> databases = new ConcurrentHashMap<>();

        private Own() {
        }

        @Override
        public <T, X extends Exception> Lent<T> borrow(Kind<T> kind, Key key, Opener<T, X> opener,
                @Nullable RunControl control) throws X {
            return switch (kind.shape()) {
                case CONNECTIONS -> opened(kind, key, opener);
                case DATABASE -> kept(kind, key, opener, control);
            };
        }

        private <T, X extends Exception> Lent<T> opened(Kind<T> kind, Key key, Opener<T, X> opener) throws X {
            T opened = opener.open();
            AtomicInteger count = lent.computeIfAbsent(List.of(kind, key.parts().get(0)), k -> new AtomicInteger());
            count.incrementAndGet();
            AtomicBoolean out = new AtomicBoolean(true);
            return new Lent<>() {
                @Override
                public T held() {
                    return opened;
                }

                @Override
                public void giveBack(boolean reusable) {
                    if (out.compareAndSet(true, false)) {
                        count.decrementAndGet();
                        Installed.closeQuietly(kind, opened);
                    }
                }
            };
        }

        private <T, X extends Exception> Lent<T> kept(Kind<T> kind, Key key, Opener<T, X> opener,
                @Nullable RunControl control) {
            Keeper.Loan<T> loan = databasesOf(kind).lend(String.join("\n", key.parts()), () -> made(opener));
            boolean taken = false;
            try {
                loan.turn().take(control, control == null ? null : control.busy());
                taken = true;
            } finally {
                if (!taken) {
                    loan.close();
                }
            }
            AtomicBoolean out = new AtomicBoolean(true);
            return new Lent<>() {
                @Override
                public T held() {
                    return loan.held();
                }

                @Override
                public void giveBack(boolean reusable) {
                    if (out.compareAndSet(true, false)) {
                        if (!reusable) {
                            loan.spoil();
                        }
                        try {
                            loan.turn().give();
                        } finally {
                            loan.close();
                        }
                    }
                }
            };
        }

        /** {@code opener}'s thing: a database's make throws nothing checked (its loads' failures are unchecked). */
        private static <T, X extends Exception> T made(Opener<T, X> opener) {
            try {
                return opener.open();
            } catch (Exception e) {
                if (e instanceof RuntimeException unchecked) {
                    throw unchecked;
                }
                throw new IllegalStateException("an in-memory database's make failed", e);
            }
        }

        @SuppressWarnings("unchecked")
        private <T> Keeper.Databases<T> databasesOf(Kind<T> kind) {
            return (Keeper.Databases<T>) databases.computeIfAbsent(kind, k -> new Keeper.Databases<T>(
                    held -> !kind.alive().alive(held), held -> Installed.closeQuietly(kind, held)));
        }

        @Override
        public int open(Kind<?> kind, String first) {
            AtomicInteger count = lent.get(List.of(kind, first));
            return count == null ? 0 : count.get();
        }
    }

    /** The pool in use, and the close a give-back makes. */
    final class Installed {
        private static final ConnectionPool OWN = new Own();
        private static final AtomicReference<ConnectionPool> POOL = new AtomicReference<>(OWN);

        private Installed() {
        }

        private static ConnectionPool inUse() {
            return POOL.get();
        }

        private static ConnectionPool use(ConnectionPool pool) {
            return POOL.getAndSet(java.util.Objects.requireNonNull(pool, "pool"));
        }

        /** {@code kept} closed by its kind; a close's failure dropped, whatever it is: the request's answer is
         *  produced, and the thing is forgotten either way. */
        static <T> void closeQuietly(Kind<T> kind, T kept) {
            try {
                kind.closer().close(kept);
            } catch (Exception e) {
                // dropped: see above
            }
        }
    }
}
