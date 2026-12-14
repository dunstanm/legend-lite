package com.legend.duckdb;

import static java.lang.foreign.ValueLayout.ADDRESS;

import com.legend.base.Nullable;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A connection to a DuckDB database ({@code duckdb_connection}): one caller's at a time, as DuckDB's connection is,
 * except {@link #interrupt}, which any thread may call to stop the statement it runs. A statement's text may hold
 * several: every one but the last runs as it is prepared, and the last is the statement (as DuckDB's JDBC driver ran
 * a script). A streamed result holds the connection until it is closed: a statement sent while one is open is refused
 * by name, never let close the open one silently.
 */
public final class DuckConnection implements AutoCloseable {

    private final MemorySegment handle;
    private final String name;
    private final AtomicBoolean closed = new AtomicBoolean();
    /** The streamed result open on it, or null. */
    private final AtomicReference<@Nullable DuckResult> streaming = new AtomicReference<>();

    DuckConnection(MemorySegment handle, String name) {
        this.handle = handle;
        this.name = name;
    }

    /** Its database's name: its file, or {@code :memory:}. */
    public String database() {
        return name;
    }

    /** Whether it is closed. */
    public boolean closed() {
        return closed.get();
    }

    /** {@code sql} prepared: a script's statements before its last run first, each as it is prepared, the last the
     *  statement returned, the caller's to close. */
    public DuckStatement prepare(String sql) throws DuckException {
        open();
        Duck d = Duck.api();
        try (Arena a = Arena.ofConfined()) {
            MemorySegment text = a.allocateFrom(sql);
            MemorySegment extractedOut = a.allocate(ADDRESS);
            long count = (long) d.extract.invokeExact(handle, text, extractedOut);
            MemorySegment extracted = extractedOut.get(ADDRESS, 0);
            try {
                if (count == 0) {
                    String error = Duck.text((MemorySegment) d.extractError.invokeExact(extracted));
                    throw new DuckException(Duck.ERROR_PARSER, error == null ? "DuckDB found no statement" : error);
                }
                for (long i = 0; i < count; i++) {
                    MemorySegment statementOut = a.allocate(ADDRESS);
                    int state = (int) d.prepareExtracted.invokeExact(handle, extracted, i, statementOut);
                    MemorySegment prepared = statementOut.get(ADDRESS, 0);
                    if (state != 0) {
                        String error = Duck.text((MemorySegment) d.prepareError.invokeExact(prepared));
                        DuckStatement.destroy(prepared);
                        throw new DuckException(0, error == null ? "DuckDB could not prepare the statement" : error);
                    }
                    DuckStatement statement = new DuckStatement(this, prepared);
                    if (i == count - 1) {
                        return statement;
                    }
                    // a script's statement before its last: run, its answer let go
                    try (statement; DuckResult ran = statement.execute()) {
                        ran.rowsChanged();
                    }
                }
                throw new IllegalStateException("not reached: the last statement is returned");
            } finally {
                d.destroyExtracted.invokeExact(extractedOut);
            }
        } catch (DuckException | RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw Duck.fail(t);
        }
    }

    /** {@code sql} run for its effect, its answer let go: whether it answered rows. */
    public boolean run(String sql) throws DuckException {
        try (DuckStatement statement = prepare(sql); DuckResult result = statement.execute()) {
            return result.answersRows();
        }
    }

    /** Stops the statement running on it, from any thread: it fails as interrupted, and the connection stays usable.
     *  Nothing on a closed connection. */
    public void interrupt() {
        if (closed.get()) {
            return;
        }
        try {
            Duck.api().interrupt.invokeExact(handle);
        } catch (Throwable t) {
            throw Duck.fail(t);
        }
    }

    /** The connection closed ({@code duckdb_disconnect}): a streamed result still open on it closed first. Once. */
    @Override
    public void close() {
        DuckResult open = streaming.getAndSet(null);
        if (open != null) {
            open.close();
        }
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try (Arena a = Arena.ofConfined()) {
            MemorySegment p = a.allocate(ADDRESS);
            p.set(ADDRESS, 0, handle);
            Duck.api().disconnect.invokeExact(p);
        } catch (Throwable t) {
            throw Duck.fail(t);
        }
    }

    MemorySegment handle() {
        return handle;
    }

    /** Refused by name when closed, or while a streamed result holds it. */
    void open() throws DuckException {
        if (closed.get()) {
            throw new DuckException(0, "the connection to " + name + " is closed");
        }
        if (streaming.get() != null) {
            throw new IllegalStateException("a statement sent on a DuckDB connection whose streamed result is still"
                    + " open: one result at a time on a connection");
        }
    }

    void streamOpened(DuckResult result) {
        streaming.set(result);
    }

    void streamClosed(DuckResult result) {
        streaming.compareAndSet(result, null);
    }
}
