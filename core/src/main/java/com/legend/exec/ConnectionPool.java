// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.Nullable;
import com.legend.base.RunControl;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A SERVER DATABASE'S CONNECTIONS, AS EXEC TAKES THEM (SPIKE, 2026-12-20: docs/designs/2026-12-20-commons-pool.md,
 * proposed by the contributor, awaiting the owner's ruling). Exec borrows a connection for a session and gives it back
 * when the session closes; how connections are kept between requests is not exec's: the core's own is
 * {@link #unpooled} (a connection opened for each session and closed with it, what the core did before the serving
 * path's step 6), and the shipped server installs a pooling library's ({@link #use}, at its start, before its first
 * request). Exec sends no statement here: the session sets up a connection as it opens it ({@link Opener}) and ends its
 * transaction before giving it back.
 */
public interface ConnectionPool {

    /**
     * What a connection reaches and how it was set up: the server database's URL, the identity it opens as, and the
     * statements it ran as it was opened. Two connections with one key are interchangeable; a pool lends a key's
     * connection to that key's borrowers only.
     */
    record Key(String url, String identity, List<String> opening) {
        public Key {
            java.util.Objects.requireNonNull(url, "url");
            java.util.Objects.requireNonNull(identity, "identity");
            opening = List.copyOf(opening);
        }
    }

    /** How a connection of a key is opened and set up: the borrowing session's. A failure leaves no connection open. */
    @FunctionalInterface
    interface Opener {
        Connection open() throws SQLException;
    }

    /** A borrowed connection, given back once. */
    interface Lent {

        Connection connection();

        /**
         * The connection given back: kept for the key's next borrower where {@code reusable} (its transaction ended,
         * and no SQL of the request's own sent on it), else closed. Never fails: by now the request's answer is
         * produced, and a connection that will not close is the driver's to drop. Only the first give-back counts.
         */
        void giveBack(boolean reusable);
    }

    /**
     * A connection of {@code key}: one kept, or one opened by {@code opener}. Where the pool's connections of the key
     * are all lent, the borrow waits, in the order borrowers asked: until one comes back, at most {@code control}'s
     * busy wait ({@link RunControl#busy}; then {@link com.legend.error.Busy}), and never past {@code control}'s stop
     * (then its {@link RunControl.Stopped}). With no control, until one comes back.
     */
    Lent borrow(Key key, Opener opener, @Nullable RunControl control) throws SQLException;

    /** How many connections of {@code url} are open, lent and kept together, for any key: a test's. */
    int open(String url);

    /** The pool exec borrows from: {@link #unpooled} until a server installs its own. */
    static ConnectionPool inUse() {
        return Installed.inUse();
    }

    /** Installs {@code pool} as the one exec borrows from, from now on, and gives back the one it replaces. */
    static ConnectionPool use(ConnectionPool pool) {
        return Installed.use(pool);
    }

    /** The core's own: no connection kept between sessions. Each borrow opens one; each give-back closes it. */
    static ConnectionPool unpooled() {
        return Installed.UNPOOLED;
    }

    /** {@link #unpooled}: a connection per session, counted by URL while it is lent. */
    final class Unpooled implements ConnectionPool {
        private final ConcurrentHashMap<String, AtomicInteger> lent = new ConcurrentHashMap<>();

        private Unpooled() {
        }

        @Override
        public Lent borrow(Key key, Opener opener, @Nullable RunControl control) throws SQLException {
            Connection opened = opener.open();
            AtomicInteger count = lent.computeIfAbsent(key.url(), u -> new AtomicInteger());
            count.incrementAndGet();
            AtomicBoolean out = new AtomicBoolean(true);
            return new Lent() {
                @Override
                public Connection connection() {
                    return opened;
                }

                @Override
                public void giveBack(boolean reusable) {
                    if (out.compareAndSet(true, false)) {
                        count.decrementAndGet();
                        Installed.closeQuietly(opened);
                    }
                }
            };
        }

        @Override
        public int open(String url) {
            AtomicInteger count = lent.get(url);
            return count == null ? 0 : count.get();
        }
    }

    /** The pool in use, and the close a give-back makes. */
    final class Installed {
        private static final ConnectionPool UNPOOLED = new Unpooled();
        private static final AtomicReference<ConnectionPool> POOL = new AtomicReference<>(UNPOOLED);

        private Installed() {
        }

        private static ConnectionPool inUse() {
            return POOL.get();
        }

        private static ConnectionPool use(ConnectionPool pool) {
            return POOL.getAndSet(java.util.Objects.requireNonNull(pool, "pool"));
        }

        /** {@code c} closed; a close's failure dropped, whatever it is: the request's answer is produced, and the
         *  connection is forgotten either way. */
        static void closeQuietly(Connection c) {
            try {
                c.close();
            } catch (SQLException | RuntimeException e) {
                // dropped: see above
            }
        }
    }
}
