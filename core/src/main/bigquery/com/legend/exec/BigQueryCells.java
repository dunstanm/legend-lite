// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.google.cloud.bigquery.BigQuery;
import com.google.cloud.bigquery.BigQueryError;
import com.google.cloud.bigquery.BigQueryException;
import com.google.cloud.bigquery.BigQueryOptions;
import com.google.cloud.bigquery.CsvOptions;
import com.google.cloud.bigquery.Dataset;
import com.google.cloud.bigquery.DatasetId;
import com.google.cloud.bigquery.Job;
import com.google.cloud.bigquery.JobId;
import com.google.cloud.bigquery.TableDataWriteChannel;
import com.google.cloud.bigquery.TableId;
import com.google.cloud.bigquery.WriteChannelConfiguration;
import com.google.cloud.bigquery.jdbc.BigQueryConnection;
import com.legend.base.Nullable;
import com.legend.base.RunScope;
import com.legend.error.DataError;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.PlannedSql;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** BigQuery's driver sends no file: the client it is built on does, as a load job of the driver's session. Its cells are
 *  JDBC's, JSON among them as its text. */
public final class BigQueryCells implements DriverCells {

    @Override
    public @Nullable String jsonText(Object cell) {
        return null;
    }

    /** {@inheritDoc} The driver is given by whoever runs on BigQuery: its classes are asked for on its sessions alone. */
    @Override
    public @Nullable Copying copying(Connection c) throws SQLException {
        return BigQueryConnector.INSTANCE.jdbcProduct().equals(c.getMetaData().getDatabaseProductName())
                ? new Upload(c.unwrap(BigQueryConnection.class)) : null;
    }

    private static final class Upload implements Copying {

        private final BigQueryConnection c;
        private final BigQuery client;
        private volatile @Nullable JobId loading;

        Upload(BigQueryConnection c) {
            this.c = c;
            this.client = BigQueryOptions.newBuilder().setProjectId(c.getCatalog()).build().getService();
        }

        /** {@inheritDoc} The statement is the name of a table of the session's own, whose columns are texts: a load
         *  converts none. */
        @Override
        public void send(PlannedSql statement, DataRef file, InputStream bytes) throws SQLException, IOException {
            DataRef.Csv csv = (DataRef.Csv) file.format();
            WriteChannelConfiguration into = WriteChannelConfiguration.newBuilder(TableId.of("_SESSION", statement.text()))
                    .setFormatOptions(CsvOptions.newBuilder().setFieldDelimiter(String.valueOf(csv.delimiter()))
                            .setQuote(String.valueOf(csv.quote())).setAllowQuotedNewLines(true)
                            .setPreserveAsciiControlCharacters(true).setEncoding(StandardCharsets.UTF_8).build())
                    .setConnectionProperties(List.of(c.getSessionInfoConnectionProperty())).build();
            try {
                TableDataWriteChannel job = client.writer(JobId.newBuilder().setRandomJob().setLocation(place()).build(), into);
                write(bytes, job, file.name());
                // its bytes all sent, the job begins: one that failed before leaves none
                job.close();
                Job load = job.getJob();
                if (load != null) {
                    await(load);
                }
            } catch (BigQueryException e) {
                throw new SQLException(e.getMessage(), e);
            }
        }

        /** Where the session runs, which its load says too: its dataset's part of the world. */
        private @Nullable String place() {
            Dataset dataset = client.getDataset(DatasetId.of(c.getDefaultDataset().getDataset()));
            return dataset == null ? null : dataset.getLocation();
        }

        private void await(Job load) throws SQLException {
            loading = load.getJobId();
            RunScope.control().check();
            try {
                Job done = load.waitFor();
                if (done == null) {
                    throw new SQLException("the load job is gone");
                }
                BigQueryError refused = done.getStatus().getError();
                if (refused != null) {
                    throw new SQLException(refused.getMessage());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SQLException("interrupted while the file was loaded", e);
            }
        }

        @Override
        public void cancel() {
            JobId job = loading;
            if (job != null) {
                client.cancel(job);
            }
        }
    }

    /** {@code bytes}, to their end, to {@code job}; the file {@code name} refused where they are not UTF-8: BigQuery writes
     *  another letter where it cannot read one. */
    private static void write(InputStream bytes, TableDataWriteChannel job, String name) throws IOException {
        InputStream sent = new FilterInputStream(bytes) {
            @Override
            public int read(byte[] into, int from, int length) throws IOException {
                RunScope.control().check();
                int read = super.read(into, from, length);
                for (ByteBuffer b = ByteBuffer.wrap(into, from, Math.max(read, 0)); b.hasRemaining();) {
                    job.write(b);
                }
                return read;
            }
        };
        try (Reader letters = new InputStreamReader(sent, StandardCharsets.UTF_8.newDecoder())) {
            letters.transferTo(Writer.nullWriter());
        } catch (CharacterCodingException e) {
            throw new DataError("the file '" + name + "' is not written in UTF-8");
        }
    }
}
