// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.Nullable;
import com.legend.base.RunScope;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.PlannedSql;
import net.snowflake.client.api.connection.SnowflakeConnection;
import net.snowflake.client.api.connection.UploadStreamConfig;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;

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

    private static final class Upload implements Copying {

        private final Connection c;
        private volatile @Nullable InputStream sending;

        Upload(Connection c) {
            this.c = c;
        }

        /** {@inheritDoc} The statement is the stage. */
        @Override
        public void send(PlannedSql statement, DataRef file, InputStream bytes) throws SQLException, IOException {
            // the driver reads on a thread of its own, which is no run's: it is given a copy, read whole on this one
            try (DataLoads.Staged copy = DataLoads.stage(bytes, null); InputStream upload = Files.newInputStream(
                    Path.of(copy.path()))) {
                sending = upload;
                RunScope.control().check();
                c.unwrap(SnowflakeConnection.class).uploadStream(statement.text(), "file.csv", upload,
                        UploadStreamConfig.builder().setCompressData(true).build());
            }
        }

        /** {@inheritDoc} The driver has no call that ends an upload: its reading ends it. */
        @Override
        public void cancel() throws IOException {
            InputStream upload = sending;
            if (upload != null) {
                upload.close();
            }
        }
    }
}
