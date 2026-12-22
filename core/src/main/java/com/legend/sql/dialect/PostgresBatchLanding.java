// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlDdl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    /** {@inheritDoc} Postgres's own limit, {@code NAMEDATALEN} less its end mark. */
    @Override
    public int longestName() {
        return 63;
    }

    @Override
    String columnsOf(SqlDdl.CreateTable table) {
        return "SELECT CAST(attname AS TEXT) AS name, format_type(atttypid, atttypmod) AS type, attnum AS place"
                + " FROM pg_attribute WHERE attrelid = to_regclass(" + literal(named(table))
                + ") AND attnum > 0 AND NOT attisdropped";
    }

    /** {@inheritDoc} Its columns are written as the header must write them. What is read as a text is converted once the
     *  file is in, when the table's key is made too: a key is of what the table keeps, and one pass is quicker than a
     *  conversion row by row. A decimal column would keep {@code NaN}, which no reader of it can answer: refused. */
    @Override
    public Staging staging(SqlDdl.CreateTable staged, char delimiter, char quote, Map<String, Written> dates) {
        List<String> made = new ArrayList<>();
        Reading.FromTheSession reading = dialect.collectingSites(() -> {
            List<String> then = new ArrayList<>();
            for (SqlDdl.Column c : staged.columns()) {
                String value = fromText(c, dates);
                String type = dialect.ddlType(c.type());
                made.add(name(c) + " " + (value != null ? "TEXT" : type) + (c.type() instanceof SqlDdl.ColumnType.Scaled
                        ? " CHECK (" + name(c) + " <> 'NaN')" : "") + dialect.ddlNullability(c.primaryKey() || c.notNull()));
                if (value != null) {
                    then.add("ALTER COLUMN " + name(c) + " TYPE " + type + " USING " + value);
                }
            }
            String key = staged.columns().stream().filter(SqlDdl.Column::primaryKey).map(this::name)
                    .collect(Collectors.joining(", "));
            if (!key.isEmpty()) {
                then.add("ADD PRIMARY KEY (" + key + ")");
            }
            return new Reading.FromTheSession("COPY " + named(staged) + " FROM STDIN WITH (FORMAT csv, HEADER match,"
                    + " DELIMITER " + literal(String.valueOf(delimiter)) + ", QUOTE " + literal(String.valueOf(quote))
                    + ", FORCE_NULL (" + staged.columns().stream().map(this::name).collect(Collectors.joining(", ")) + "))",
                    then.isEmpty() ? List.of() : List.of("ALTER TABLE " + named(staged) + " " + String.join(", ", then)),
                    List.of());
        }, (read, sites) -> new Reading.FromTheSession(read.statement(), read.then(), sites));
        return new Staging(List.of("CREATE TEMPORARY TABLE " + named(staged) + " (" + String.join(", ", made) + ")"),
                reading);
    }

    @Override
    String matches(String text, String pattern) {
        return text + " ~ '" + pattern + "'";
    }

    @Override
    String read(String text, String format) {
        return "(to_timestamp(" + text + ", " + format + ") AT TIME ZONE 'UTC')";
    }

    @Override
    String write(String value, String format) {
        return "to_char(" + value + ", " + format + ")";
    }

    @Override
    String bare(String word) {
        return "FM" + word;
    }
}
