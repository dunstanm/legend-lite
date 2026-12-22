// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlDdl;

import java.util.List;
import java.util.stream.Collectors;

/** Postgres's {@link BatchLanding}: the file's bytes are sent to its reader ({@code COPY}), whose {@code HEADER match}
 *  is Postgres 15's. */
final class PostgresBatchLanding extends BatchLanding {

    /** What sets lite's locks apart from any other program's in the database. */
    private static final long LOCKS = 7417001;

    PostgresBatchLanding(Postgres dialect) {
        super(dialect);
    }

    /** {@inheritDoc} The first is the ingest's, held to the transaction's end. The second is one for the whole
     *  database, taken only where a table is missing: Postgres refuses one of two transactions that make the same
     *  table at once, {@code IF NOT EXISTS} or not. */
    @Override
    public List<String> locks(String ingest, List<SqlDdl.CreateTable> tables) {
        return List.of("SELECT pg_advisory_xact_lock(hashtextextended(" + literal(ingest) + ", " + LOCKS + "))",
                "SELECT pg_advisory_xact_lock(" + LOCKS + ") WHERE " + tables.stream()
                        .map(t -> "to_regclass(" + literal(named(t)) + ") IS NULL").collect(Collectors.joining(" OR ")));
    }

    @Override
    public String defaultSchema() {
        return "public";
    }

    @Override
    String columnsOf(SqlDdl.CreateTable table) {
        return "SELECT CAST(attname AS TEXT) AS name, format_type(atttypid, atttypmod) AS type, attnum AS place"
                + " FROM pg_attribute WHERE attrelid = to_regclass(" + literal(named(table))
                + ") AND attnum > 0 AND NOT attisdropped";
    }

    /** {@inheritDoc} Its columns are written as the header must write them. A time is held with its offset until it is
     *  inserted, when the session, whose time zone is UTC, takes it to UTC; a date or a time is read year first,
     *  whatever the database's own setting. */
    @Override
    public Staging staging(SqlDdl.CreateTable staged, char delimiter, char quote) {
        String columns = staged.columns().stream().map(c -> dialect.delimited(c.name()) + " "
                + (holds(c) == Holds.INSTANT ? "TIMESTAMPTZ" : dialect.ddlType(c.type()))
                + dialect.ddlNullability(c.primaryKey() || c.notNull())).collect(Collectors.joining(", "));
        String key = names(staged.columns().stream().filter(SqlDdl.Column::primaryKey).toList());
        return new Staging(List.of("SET LOCAL datestyle TO 'ISO, YMD'", "CREATE TEMPORARY TABLE " + named(staged) + " ("
                + columns + (key.isEmpty() ? "" : ", PRIMARY KEY (" + key + ")") + ")"),
                new Reading.FromTheSession("COPY " + named(staged) + " FROM STDIN WITH (FORMAT csv, HEADER match,"
                        + " DELIMITER " + literal(String.valueOf(delimiter)) + ", QUOTE "
                        + literal(String.valueOf(quote)) + ", FORCE_NULL (" + names(staged.columns()) + "))"));
    }

    private String names(List<SqlDdl.Column> columns) {
        return columns.stream().map(c -> dialect.delimited(c.name())).collect(Collectors.joining(", "));
    }
}
