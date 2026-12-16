// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.executionplan.DatabaseType;
import com.legend.executionplan.ConnectionSpecification;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** DuckDB's sessions: a file or an in-memory database, which lives exactly as long as its one connection
 *  ({@link Sessions.Opening.Held}). */
final class DuckDbConnector implements DatabaseConnector {

    static final DuckDbConnector INSTANCE = new DuckDbConnector();

    private DuckDbConnector() {
    }

    @Override
    public DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    /** DuckDB's four timestamp types, each its own unit (its driver names a result column's type as the engine does). */
    @Override
    public com.legend.result.Batch.@com.legend.base.Nullable Unit timestampUnit(String typeName) {
        return switch (typeName) {
            case "TIMESTAMP" -> com.legend.result.Batch.Unit.MICROSECOND;
            case "TIMESTAMP_NS" -> com.legend.result.Batch.Unit.NANOSECOND;
            case "TIMESTAMP_MS" -> com.legend.result.Batch.Unit.MILLISECOND;
            case "TIMESTAMP_S" -> com.legend.result.Batch.Unit.SECOND;
            default -> null;
        };
    }

    @Override
    public String jdbcProduct() {
        return "DuckDB";
    }

    @Override
    public Sessions.Opening opening(com.legend.executionplan.Connection def) {
        if (def.specification() instanceof ConnectionSpecification.LocalFile(String path)) {
            return new Sessions.Opening.Url("jdbc:duckdb:" + path);
        }
        if (def.specification() instanceof ConnectionSpecification.InMemory) {
            return new Sessions.Opening.Held(this);
        }
        return DatabaseConnector.refused(def);
    }

    /** {@inheritDoc} Yes (the serving path's D27, ruled 2026-12-13): a DuckDB file opened and closed once a request
     *  could refuse a short query where requests overlapped ("Unique file handle conflict", HOMEWORK.md 15 (c)); held,
     *  it never did. */
    @Override
    public boolean keepsFiles() {
        return true;
    }

    /** {@inheritDoc} DuckDB's {@code access_mode}: {@code READ_ONLY} lets another program read the file while it is
     *  kept, and none write it; {@code READ_WRITE} lets no other program open it. The driver refuses a connection whose
     *  mode is not its database's (HOMEWORK.md 23). */
    @Override
    public java.util.Properties keptFileAccess(boolean writable) {
        java.util.Properties access = new java.util.Properties();
        access.setProperty("access_mode", writable ? "READ_WRITE" : "READ_ONLY");
        return access;
    }

    @Override
    public boolean inProcess() {
        return true;
    }

    @Override
    public Connection openPrivate(com.legend.executionplan.ExecutionPlan.@com.legend.base.Nullable DatabaseSettings settings) throws SQLException {
        DatabaseConnector.noSettings(type(), settings);
        // a budget per engine (the serving path's step 6): its share of the machine's memory where the server shares
        // it, and a folder of its own to spill to past it; its threads the database's own (the machine's cores:
        // measured 2026-12-13, a heavy query 1.4 to 3.4 times faster on 4 than on 1, and 64 idle engines' threads 33 MB)
        java.util.Properties budget = new java.util.Properties();
        budget.setProperty("temp_directory", Keeper.spillFolder());
        long memory = Keeper.engineMemory();
        if (memory > 0) {
            budget.setProperty("memory_limit", memory + "B");
        }
        return DriverManager.getConnection("jdbc:duckdb:", budget);
    }

    @Override
    public String storelessDeclaration() {
        return "specification: DuckDB { };\n  auth: Test";
    }

    /** {@inheritDoc} Yes: DuckDB aborts the whole transaction on a failed statement and refuses every statement after it until a rollback (measured: "Current transaction is aborted (please ROLLBACK)"). */
    @Override
    public boolean abortsTransactionOnError() {
        return true;
    }

    /** {@inheritDoc} Yes: its driver takes autocommit off, a commit and a rollback. */
    @Override
    public boolean takesTransactions() {
        return true;
    }

    /** {@inheritDoc} The dialect's {@code jsonSpellsNonFiniteNumbers} until D72 (2026-10-30), carried: Yes: DuckDB's JSON writes a double that is not finite as {@code NaN}, {@code Infinity} or
     *  {@code -Infinity} (a float divided by a zero inside a list; the Cypher TCK's ordered values of every type). */
    @Override
    public DatabaseConnector.Decoding decoding() {
        return new DatabaseConnector.Decoding(true, false, false, true, false, true);
    }

    /** {@inheritDoc} 0: its JDBC driver builds the answer whole in native memory whatever fetch size is asked; its cursor is the
     *  serving path's step 8, the read through DuckDB's C library (D28 of docs/records/serving-path-2026-12-11/PLAN.md;
     *  HOMEWORK.md 6, 17). */
    @Override
    public int fetchRows() {
        return 0;
    }

    /** {@inheritDoc} No: it asks no fetch size ({@link #fetchRows}): DuckDB's cursor is step 8's. */
    @Override
    public boolean fetchesInTransaction() {
        return false;
    }
}
