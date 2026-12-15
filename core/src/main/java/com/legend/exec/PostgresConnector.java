// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.executionplan.DatabaseType;
import com.legend.executionplan.ConnectionSpecification;


/** Postgres's sessions: a server, reached by its coordinates. */
final class PostgresConnector implements DatabaseConnector {

    static final PostgresConnector INSTANCE = new PostgresConnector();

    private PostgresConnector() {
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.Postgres;
    }

    @Override
    public String jdbcProduct() {
        return "PostgreSQL";
    }

    @Override
    public Sessions.Opening opening(com.legend.executionplan.Connection def) {
        if (def.specification() instanceof ConnectionSpecification.StaticDatasource(String host, int port,
                String database)) {
            return new Sessions.Opening.Url("jdbc:postgresql://" + host + ":" + port + "/" + database);
        }
        return DatabaseConnector.refused(def);
    }

    @Override
    public String storelessDeclaration() {
        throw new IllegalArgumentException(type() + " is a server: its storeless runtime declares the session's"
                + " coordinates (onServer)");
    }

    /** {@inheritDoc} No: {@code Postgres} is a server. */
    @Override
    public boolean inProcess() {
        return false;
    }

    /** {@inheritDoc} Yes: Postgres aborts the transaction on a failed statement ("current transaction is aborted, commands ignored until end of transaction block"). */
    @Override
    public boolean abortsTransactionOnError() {
        return true;
    }

    /** {@inheritDoc} Yes: its driver takes autocommit off, a commit and a rollback. */
    @Override
    public boolean takesTransactions() {
        return true;
    }

    /** {@inheritDoc} 1,000: asked for a fetch size inside a transaction ({@link #fetchesInTransaction}), pgjdbc reads
     *  the answer as a cursor; 5,000,000 rows read under a heap of 96 MiB, where read whole they failed that heap and
     *  took 780 MiB of a larger one (the serving path's step 4,
     *  docs/records/serving-path-2026-12-11/HOMEWORK.md 19). */
    @Override
    public int fetchRows() {
        return 1_000;
    }

    /** {@inheritDoc} Yes: pgjdbc does not use a fetch size in autocommit (HOMEWORK.md 19), so a read of typed rows
     *  runs in a transaction of its own (the serving path's D10, ruled 2026-12-13). */
    @Override
    public boolean fetchesInTransaction() {
        return true;
    }
}
