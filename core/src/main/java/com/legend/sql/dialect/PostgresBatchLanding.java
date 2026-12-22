// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlDdl;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Postgres's {@link BatchLanding}: the file's bytes are sent to its reader ({@code COPY}), whose {@code HEADER match}
 *  is Postgres 15's. */
final class PostgresBatchLanding extends BatchLanding {

    /** What sets lite's locks apart from any other program's in the database. */
    private static final long LOCKS = 7417001;
    /** The staged table's check of its dates, which its reader's refusal names. */
    private static final String DATES = "\"a date starts with its year in four digits, as 2026-12-22\"";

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

    /** {@inheritDoc} Its columns are written as the header must write them. A date or a time is read as its text, which
     *  the reader checks as it reads it, so that a wrong one is refused with its line, and is converted once the file is
     *  in, when the table's key is made too: checked on what the table keeps, and quicker than row by row. Whatever the
     *  database's own setting, a date is read year first. */
    @Override
    public Staging staging(SqlDdl.CreateTable staged, char delimiter, char quote) {
        List<SqlDdl.Column> columns = staged.columns();
        List<SqlDdl.Column> dated = dated(staged);
        List<SqlDdl.Column> key = columns.stream().filter(SqlDdl.Column::primaryKey).toList();
        List<String> then = new ArrayList<>();
        if (!dated.isEmpty()) {
            then.add("DROP CONSTRAINT " + DATES);
            dated.forEach(c -> then.add("ALTER COLUMN " + name(c) + " TYPE " + dialect.ddlType(c.type()) + " USING "
                    + kept(c)));
        }
        if (!key.isEmpty()) {
            then.add("ADD PRIMARY KEY (" + each(key, this::name) + ")");
        }
        return new Staging(List.of("SET LOCAL datestyle TO 'ISO, YMD'", "CREATE TEMPORARY TABLE " + named(staged) + " ("
                + each(columns, c -> name(c) + " " + readAs(c) + dialect.ddlNullability(c.primaryKey() || c.notNull()))
                + (dated.isEmpty() ? "" : ", CONSTRAINT " + DATES + " CHECK (" + dated.stream().map(c -> name(c)
                        + " ~ '" + YEAR_FIRST + "' AND isfinite(" + converted(c, name(c)) + ")")
                        .collect(Collectors.joining(" AND ")) + ")") + ")"),
                new Reading.FromTheSession("COPY " + named(staged) + " FROM STDIN WITH (FORMAT csv, HEADER match,"
                        + " DELIMITER " + literal(String.valueOf(delimiter)) + ", QUOTE "
                        + literal(String.valueOf(quote)) + ", FORCE_NULL (" + each(columns, this::name) + "))",
                        then.isEmpty() ? List.of() : List.of("ALTER TABLE " + named(staged) + " "
                                + String.join(", ", then))));
    }

    private String name(SqlDdl.Column c) {
        return dialect.delimited(c.name());
    }

    /** What the reader converts {@code c}'s text to. A decimal column would keep {@code NaN}, which no reader of it can
     *  answer: refused. */
    private String readAs(SqlDdl.Column c) {
        return switch (holds(c)) {
            case DAY, INSTANT -> "TEXT";
            case DECIMAL -> dialect.ddlType(c.type()) + " CHECK (" + name(c) + " <> 'NaN')";
            case WHOLE_NUMBER, OTHER -> dialect.ddlType(c.type());
        };
    }

    /** A date's or a time's text as its table keeps it: a time in UTC, its digits past the microsecond cut first, since
     *  the conversion rounds them, which can make it the next day. */
    private String kept(SqlDdl.Column c) {
        return holds(c) == Holds.INSTANT ? converted(c, "regexp_replace(" + name(c)
                + ", '([.][0-9]{6})[0-9]+', '\\1')") + " AT TIME ZONE 'UTC'" : converted(c, name(c));
    }

    private static String converted(SqlDdl.Column c, String text) {
        return "CAST(" + text + " AS " + (holds(c) == Holds.INSTANT ? "TIMESTAMPTZ" : "DATE") + ")";
    }
}
