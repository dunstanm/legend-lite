// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.base;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * HOW MANY CONNECTIONS TO ONE SERVER DATABASE THIS PROCESS OPENS AT ONCE: set once where a server starts
 * ({@code --max-connections}), and read once, as the process's connection pool is made for its first session
 * ({@code exec.ConnectionPool}). A setting of the process, as its heap is: it changes no value an answer holds, only how
 * many requests are at the database together and how many wait.
 */
public final class ServerConnections {

    private ServerConnections() {
    }

    private static final AtomicInteger MOST = new AtomicInteger(100);

    /** The most connections to one server database from now on, and the most it replaces. */
    public static int set(int most) {
        if (most < 1) {
            throw new IllegalArgumentException("a server database is reached by at least 1 connection: " + most);
        }
        return MOST.getAndSet(most);
    }

    /** The most connections to one server database at once. */
    public static int most() {
        return MOST.get();
    }
}
