// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.Nullable;
import com.legend.base.RunScope;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.PlannedSql;
import net.snowflake.client.api.connection.SnowflakeConnection;
import net.snowflake.client.api.connection.UploadStreamConfig;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.Deflater;
import java.util.zip.DeflaterInputStream;

/** Snowflake's driver sends a file's bytes to a stage by a call of its own. Its cells are JDBC's, JSON among them as its
 *  text. */
public final class SnowflakeCells implements DriverCells {

    @Override
    public @Nullable String jsonText(Object cell) {
        return null;
    }

    /** {@inheritDoc} The driver is given by whoever runs on Snowflake: its classes are asked for on its sessions alone. */
    @Override
    public @Nullable Copying copying(Connection c) throws SQLException {
        return SnowflakeConnector.INSTANCE.jdbcProduct().equals(c.getMetaData().getDatabaseProductName())
                ? new Upload(c) : null;
    }

    /** A file sent in parts, several at a time: a warehouse reads as many files at once as it has processors. */
    private static final class Upload implements Copying {

        private static final long PART = 16_000_000;
        private static final int AT_ONCE = 8;

        private final Connection c;
        private volatile @Nullable Closeable sending;

        Upload(Connection c) {
            this.c = c;
        }

        /** {@inheritDoc} The statement is the stage. A file that is no CSV's is not cut, and is sent as it is: it is
         *  compressed in itself. */
        @Override
        public void send(PlannedSql statement, DataRef file, InputStream bytes) throws SQLException, IOException {
            if (!(file.format() instanceof DataRef.Csv csv)) {
                // the driver reads it on a thread that is no run's: from a copy, read whole on this one
                try (DataLoads.Staged copy = DataLoads.stage(bytes, null);
                        InputStream whole = Files.newInputStream(Path.of(copy.path()))) {
                    sending = whole;
                    RunScope.control().check();
                    c.unwrap(SnowflakeConnection.class).uploadStream(statement.text(), name(file, new CsvParts.Part(0, 0,
                            0)), whole, UploadStreamConfig.builder().setCompressData(false).build());
                }
                return;
            }
            // the parts are read on threads that are no run's: from a copy, read whole on this one
            try (DataLoads.Staged copy = DataLoads.stage(bytes, null); CsvParts parts = CsvParts.of(Path.of(copy.path()),
                    csv, PART); ExecutorService threads = Executors.newFixedThreadPool(AT_ONCE)) {
                sending = parts;
                RunScope.control().check();
                List<Future<Void>> sent = parts.all().stream().map(p -> threads.submit(() -> send(statement.text(), parts, p,
                        name(file, p)))).toList();
                try {
                    for (Future<Void> part : sent) {
                        part.get();
                    }
                } catch (ExecutionException e) {
                    throw failed(e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("the sending of a file was interrupted", e);
                } finally {
                    parts.close();   // the others end where one failed
                }
            }
        }

        /** Compressed as it is read: the driver's own compressing is slower than most lines are. */
        private @Nullable Void send(String stage, CsvParts parts, CsvParts.Part part, String name) throws SQLException,
                IOException {
            Deflater fast = new Deflater(Deflater.BEST_SPEED);
            try (InputStream sent = new DeflaterInputStream(parts.open(part), fast, 1 << 16)) {
                c.unwrap(SnowflakeConnection.class).uploadStream(stage, name, sent, UploadStreamConfig.builder()
                        .setCompressData(false).build());
            } finally {
                fast.end();
            }
            return null;
        }

        /** What the database calls a part of {@code file} where it refuses a line of it. */
        private static String name(DataRef file, CsvParts.Part part) {
            return file.name().replaceAll("[^A-Za-z0-9._-]", "_")
                    + (part.after() == 0 ? "" : "-after-line-" + part.after());
        }

        private static IOException failed(@Nullable Throwable cause) throws SQLException, IOException {
            if (cause instanceof SQLException e) {
                throw e;
            }
            return cause instanceof IOException e ? e : new IOException("a part of a file was not sent", cause);
        }

        /** {@inheritDoc} The driver has no call that ends an upload: its reading ends it. */
        @Override
        public void cancel() {
            Closeable read = sending;
            if (read != null) {
                try {
                    read.close();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }
    }
}
