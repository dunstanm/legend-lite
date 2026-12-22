// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.error.DataError;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.PlannedSql;
import org.postgresql.PGConnection;
import org.postgresql.util.PGobject;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Postgres's driver hands a {@code json} or {@code jsonb} cell back as a {@link PGobject} whose value is the JSON
 * text (a struct, a map's entry, a variant); every other PGobject (an interval, a geometry) is not JSON and is left
 * to the decode's own arms. Found by channel B on Postgres (the plan path program's step 9, 2026-10-19): the typed
 * rows refused every instance, pair and map cell, "the driver's value, a org.postgresql.util.PGobject {...}, is not
 * of that kind". And its {@code COPY}, which takes a file's bytes after its statement.
 */
public final class PostgresCells implements DriverCells {

    @Override
    public @com.legend.base.Nullable String jsonText(Object cell) {
        if (cell instanceof PGobject p && ("jsonb".equals(p.getType()) || "json".equals(p.getType()))) {
            return p.getValue();
        }
        return null;
    }

    @Override
    public @com.legend.base.Nullable Copying copying(Connection c) throws SQLException {
        return c.isWrapperFor(PGConnection.class) ? new Copy(c.unwrap(PGConnection.class)) : null;
    }

    /** The driver's copy: where reading the bytes fails, the driver tells the server to give the copy up. */
    private record Copy(PGConnection c) implements Copying {
        /** Bytes sent at a time. */
        private static final int BUFFER = 1 << 16;

        @Override
        public void send(PlannedSql statement, DataRef file, InputStream bytes) throws SQLException, IOException {
            c.getCopyAPI().copyIn(statement.text(), file.format() instanceof DataRef.Csv csv
                    ? new AsWritten(file.name(), csv, bytes) : bytes, BUFFER);
        }

        @Override
        public void cancel() throws SQLException {
            c.cancelQuery();
        }
    }

    /**
     * A CSV file's bytes, unchanged, refused at a line Postgres reads as another without an error: one that is only
     * {@code \.}, where it stops reading (until version 18), and one with a quote that neither opens nor closes a value,
     * which it drops, and with it the line's end where the next such quote is on a later line.
     */
    private static final class AsWritten extends FilterInputStream {

        /** Where a byte is: at a value's start, in a value written bare, in one in quotes, or past a quote in one, which
         *  closes it or is the first of two. */
        private enum In { START, BARE, QUOTES, CLOSED }

        private final String name;
        private final DataRef.Csv csv;
        private In in = In.START;
        private long line = 1;
        /** How much of {@code \.} this line is so far; -1 where it is something else. */
        private int end;

        AsWritten(String name, DataRef.Csv csv, InputStream bytes) {
            super(bytes);
            this.name = name;
            this.csv = csv;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] into, int from, int length) throws IOException {
            int read = super.read(into, from, length);
            for (int i = from; i < from + read; i++) {
                pass(into[i]);
            }
            return read;
        }

        private void pass(byte b) {
            if (b == csv.quote()) {
                if (in == In.BARE) {
                    throw refused("has a quote inside a value that is not in quotes: the value is written in quotes, and"
                            + " the quote twice");
                }
                in = in == In.QUOTES ? In.CLOSED : In.QUOTES;
                end = -1;
            } else if (in != In.QUOTES) {
                boolean ends = b == '\n' || b == '\r';
                if (ends && end == 2) {
                    throw refused("is only \\., which would end the file there: it is written in quotes");
                }
                if (in == In.CLOSED && !ends && b != csv.delimiter()) {
                    throw refused("has text after a value's closing quote: the whole value is written in quotes, and a"
                            + " quote in it twice");
                }
                in = ends || b == csv.delimiter() ? In.START : In.BARE;
                end = ends ? 0 : end == 0 && b == '\\' ? 1 : end == 1 && b == '.' ? 2 : -1;
            }
            if (b == '\n') {
                line++;
            }
        }

        private DataError refused(String why) {
            return new DataError("the file '" + name + "': line " + line + " " + why);
        }
    }
}
