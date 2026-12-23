// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.DateFmt;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * WHAT ONLY ITS DATABASE CAN SAY OF A BATCH that lands in tables keeping their history
 * (docs/designs/2026-12-22-lakehouse-end-to-end.md, step 2): how two loads are kept apart, what its catalog holds of a
 * table, and how it reads a delivered file. Every other statement of a batch is a typed tree
 * ({@code planner.HistoryPlanner}). One for each use, as its dialect is.
 */
public abstract class BatchLanding {

    final AnsiSqlRenderer dialect;

    BatchLanding(AnsiSqlRenderer dialect) {
        this.dialect = dialect;
    }

    /** The statements a batch sends first: a second load of {@code ingest} waits there for the first to end, and two
     *  loads that each find one of {@code tables} missing make it one after the other. None where the database itself
     *  refuses the second load. */
    public abstract List<String> locks(String ingest, List<SqlDdl.CreateTable> tables);

    /** The statements that put the session in {@code schema}, made just before, or in {@link #defaultSchema} where that is
     *  null: where a table of the session's own is in one too. None where it is in none. */
    public List<String> enters(SqlDdl.@Nullable CreateSchema schema) {
        return List.of();
    }

    /** Whether dropping a table ends the transaction the drop is in, and with it the batch: its own tables then go when its
     *  session does. */
    public boolean dropEndsTransaction() {
        return false;
    }

    /** The statements that make {@code table} where it is missing, and {@code made}, an empty one of the session's own
     *  with its columns, for {@link #asDeclared}. {@code open}: how a table that keeps a key's every version tells the
     *  current ones, or null. */
    public List<String> making(SqlDdl.CreateTable table, SqlDdl.CreateTable made, @Nullable OpenRows open) {
        return List.of(dialect.render(table), dialect.render(made));
    }

    /** Whether {@link #making} makes {@code made}. It need not where the database's names for the types are known:
     *  {@link #asDeclared} then says the model's columns itself. */
    public boolean comparesTwoTables() {
        return true;
    }

    /** The current rows among the versions a table keeps: one for each {@code key}, whose {@code closedBy} is
     *  {@code never}. */
    public record OpenRows(List<SqlDdl.Column> key, SqlDdl.Column closedBy, long never) {
        public OpenRows {
            key = List.copyOf(key);
        }
    }

    /** How {@code staged}, a table of the session's own, is made and filled from a CSV file: a header of its columns'
     *  names in their order, each value converted to its column's type, an empty cell NULL. {@code dates}: how the file
     *  writes each date and time column, by its name; one written otherwise is refused, and so is a text longer than its
     *  column. {@code digest}: one more column, after the file's, or null. */
    public abstract Staging staging(SqlDdl.CreateTable staged, @Nullable Digest digest, char delimiter, char quote,
            Map<String, Written> dates);

    /** {@code column}, which holds the {@link #md5} of each row's columns {@code of}. */
    public record Digest(SqlDdl.Column column, List<SqlDdl.Column> of) {
        public Digest {
            of = List.copyOf(of);
        }
    }

    /** The schema of a table whose name says none. */
    public abstract String defaultSchema();

    /** The most bytes of UTF-8 the database keeps of a name: a longer one is cut, so two can become one. */
    public abstract int longestName();

    /** The query of {@code table}'s columns as the catalog holds them: each one's {@code name}, its {@code type} as
     *  the database writes it, and its {@code place} from 1. */
    abstract String columnsOf(SqlDdl.CreateTable table);

    /** The statement that raises where {@code table}'s columns are not {@code made}'s, in name or in type, sent right after
     *  {@link #making}'s: {@code made} is a temporary table of the model's own columns, so the database compares two tables
     *  of its own, and no type's spelling is read back, unless {@link #comparesTwoTables} says otherwise. */
    public final RenderedStatement asDeclared(SqlDdl.CreateTable table, SqlDdl.CreateTable made) {
        String name = table.schema() == null ? table.table() : table.schema() + "." + table.table();
        return dialect.collectingRaises(() -> {
            int past = made.columns().size() + 1;
            StringBuilder sql = new StringBuilder("SELECT CASE min(CASE WHEN t.name IS NULL THEN m.place WHEN m.name IS NULL"
                    + " THEN ").append(past).append(" END)");
            for (int i = 1; i < past; i++) {
                SqlDdl.Column c = made.columns().get(i - 1);
                sql.append(" WHEN ").append(i).append(" THEN ").append(raise(RaiseKind.TABLE_NOT_AS_DECLARED, name, c.name(),
                        dialect.ddlType(c.type())));
            }
            return new RenderedStatement(sql.append(" WHEN ").append(past).append(" THEN ")
                    .append(raise(RaiseKind.TABLE_NOT_AS_DECLARED, name)).append(" ELSE NULL END FROM (")
                    .append(columnsOf(made)).append(") m FULL JOIN (").append(columnsOf(table))
                    .append(") t ON m.name = t.name AND m.type = t.type").toString(), List.of());
        });
    }

    /** The statement that raises where the database's own list has no time zone by a name in {@code zones}. A conversion
     *  does not ask it: Postgres makes a zone of its own of any letters with a number after them. */
    public RenderedStatement known(List<String> zones) {
        return dialect.collectingRaises(() -> new RenderedStatement("SELECT CASE" + zones.stream().map(z ->
                " WHEN count(*) FILTER (WHERE name = " + literal(z) + ") = 0 THEN "
                        + raise(RaiseKind.TIME_ZONE_NOT_KNOWN, z)).collect(Collectors.joining())
                + " ELSE NULL END FROM pg_timezone_names()", List.of()));
    }

    /** A raise of {@code kind}, its {@code facts} the model's own words. */
    final String raise(RaiseKind kind, String... facts) {
        return dialect.newWriter().expr(SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(kind,
                Arrays.stream(facts).<SqlExpr>map(SqlExpr.StringLit::new).toList())), 0).text();
    }

    /** {@code table}'s name as its statements write it. */
    final String named(SqlDdl.CreateTable table) {
        return dialect.ddlQualified(table.schema(), table.table(), table.quoting());
    }

    final String literal(String text) {
        return dialect.stringLit(text);
    }

    final String name(SqlDdl.Column c) {
        return dialect.delimited(c.name());
    }

    /** How a file writes a column's dates or times, said in {@code words}: by {@code format}, or as ISO 8601 has them
     *  where that is null, a time to the microsecond, which is what a column keeps. A time is {@code zone}'s, or UTC where
     *  that is null, when a time in ISO's form may say an offset of its own. */
    public record Written(String words, @Nullable List<Field> format, @Nullable String zone) {
        public Written {
            format = format == null ? null : List.copyOf(format);
        }
    }

    /** A field of a file's own format, or the text between two; {@code bare}: a number with no leading zero. */
    public record Field(DateFmt part, boolean bare) {
    }

    private static final String ISO_DAY = "[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])";
    private static final String ISO_TIME = "[ T]([01][0-9]|2[0-3]):[0-5][0-9](:[0-5][0-9]([.][0-9]{1,6}0*)?)?";
    private static final String ISO_OFFSET = "(Z|[+-](0[0-9]|1[0-4])(:?[0-5][0-9])?)?";

    /** {@code c}'s value from its text in a file, where the database's own reader would take a text the file should not
     *  hold: a date, a time, and a text longer than its column, which one keeps whole and another cuts. Null for any other
     *  column: its reader converts it, or refuses it. */
    final @Nullable String fromText(SqlDdl.Column c, Map<String, Written> dates) {
        return switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> either(name(c) + " IS NULL OR length(" + name(c) + ") <= " + s.size(), name(c),
                    c, RaiseKind.FILE_TEXT_TOO_LONG, String.valueOf(s.size()));
            case SqlDdl.ColumnType.Scaled s -> null;
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case DATE -> dated(c, true, Objects.requireNonNull(dates.get(c.name())));
                case TIMESTAMP -> dated(c, false, Objects.requireNonNull(dates.get(c.name())));
                case BIGINT, INTEGER, SMALLINT, TINYINT, FLOAT, DOUBLE, REAL, BIT, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST,
                        JSON, VARCHAR, OTHER, DISTINCT, ARRAY, OBJECT -> null;
            };
        };
    }

    /** A date's or a time's value where its text is exactly as the file writes one. A database's own conversion takes many
     *  more, and each its own way, so the text is asked first: against ISO's pattern, or, where the file has a format of
     *  its own, against the value written back by it. */
    private String dated(SqlDdl.Column c, boolean day, Written written) {
        String text = name(c);
        String zone = written.zone();
        String asWritten;
        String value;
        if (written.format() == null) {
            asWritten = matches(text, "^" + ISO_DAY + (day ? "" : "(" + ISO_TIME + (zone == null ? ISO_OFFSET : "") + ")?")
                    + "$");
            value = iso(text, day, zone == null);
        } else {
            String read = read(text, written.format());
            String back = write(read, written.format());
            // a month's name, or the half of the day, in capitals or not
            boolean named = written.format().stream().anyMatch(f -> f.part() == DateFmt.Part.MONTH_ABBREV
                    || f.part() == DateFmt.Part.MONTH_NAME || f.part() == DateFmt.Part.AMPM);
            asWritten = named ? "lower(" + back + ") = lower(" + text + ")" : back + " = " + text;
            value = day ? "CAST(" + read + " AS DATE)" : read;
        }
        if (zone != null) {
            value = inUtc(value, literal(zone));
        }
        String within = value + (day ? " BETWEEN DATE '0001-01-01' AND DATE '9999-12-31'"
                : " BETWEEN TIMESTAMP '0001-01-01 00:00:00' AND TIMESTAMP '9999-12-31 23:59:59.999999'");
        return either("CASE WHEN " + text + " IS NULL THEN true WHEN " + asWritten + " THEN " + within + " ELSE false END",
                value, c, RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, written.words());
    }

    /** The MD5 of a row's {@code columns}, the same on every database and in whatever order the model has them: of one
     *  line of CSV, the columns by name, a null as nothing, each text in quotes, and each number with a fraction in the
     *  seventeen digits that tell it from any other. */
    final String md5(List<SqlDdl.Column> columns) {
        return "md5(" + line(columns.stream().sorted(Comparator.comparing(SqlDdl.Column::name)).map(c -> switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> quoted(c);
            case SqlDdl.ColumnType.Scaled s -> asText(c);
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case VARCHAR -> quoted(c);
                case FLOAT, DOUBLE, REAL -> digits(name(c));
                case BIGINT, INTEGER, SMALLINT, TINYINT, BIT, DATE, TIMESTAMP -> asText(c);
                case TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, JSON, OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("no dataset has a column of the type " + p.kind());
            };
        }).toList()) + ")";
    }

    /** {@code c}'s value, which is no text and no double, as {@link #md5} writes it: a time with no zero at its end past
     *  the seconds. */
    String asText(SqlDdl.Column c) {
        return "CAST(" + name(c) + " AS VARCHAR)";
    }

    private String quoted(SqlDdl.Column c) {
        return "'\"' || replace(" + name(c) + ", '\"', '\"\"') || '\"'";
    }

    /** {@code texts} joined by commas, one that is null as nothing: a call of any number of them, since a chain of
     *  {@code ||} is slow for a wide row and deeper than a database reads for a wider one. */
    abstract String line(List<String> texts);

    /** The double {@code x} as a text no other has, zero without its sign: in seventeen digits,
     *  {@code 1.5000000000000000e+00}, and {@code nan}, {@code inf} and {@code -inf}, where the database can write them. */
    abstract String digits(String x);

    /** {@code value} where {@code holds}, else {@code c}'s refusal by {@code kind}. */
    final String either(String holds, String value, SqlDdl.Column c, RaiseKind kind, String... facts) {
        String[] all = new String[facts.length + 1];
        all[0] = c.name();
        System.arraycopy(facts, 0, all, 1, facts.length);
        return "CASE WHEN " + holds + " THEN " + value + " ELSE CAST(" + raise(kind, all) + " AS "
                + dialect.ddlType(c.type()) + ") END";
    }

    /** Whether {@code text} matches {@code pattern}, one every database here reads alike. */
    abstract String matches(String text, String pattern);

    /** {@code text}, a date or a time in ISO 8601's form, as one of its column's type; where it {@code tells} an offset, or
     *  may, in UTC. */
    String iso(String text, boolean day, boolean tells) {
        return "CAST(" + text + (day ? " AS DATE)" : tells ? " AS TIMESTAMPTZ) AT TIME ZONE 'UTC'" : " AS TIMESTAMP)");
    }

    /** The time {@code value} by the clock of {@code zone}, a literal, in UTC: of an hour that clock shows twice, the
     *  second. */
    String inUtc(String value, String zone) {
        return value + " AT TIME ZONE " + zone + " AT TIME ZONE 'UTC'";
    }

    /** {@code text} read by a file's own {@code format}, a time of no zone: NULL or an error where it cannot be. */
    abstract String read(String text, List<Field> format);

    /** {@code value} written by a file's own {@code format}. */
    abstract String write(String value, List<Field> format);

    /** {@code format} in the database's own words, as a literal. */
    final String words(List<Field> format) {
        return literal(format.stream().map(f -> {
            String word = dialect.formatText(new SqlExpr.FormatLit(List.of(f.part())));
            return f.bare() ? bare(word) : word;
        }).collect(Collectors.joining()));
    }

    /** The database's {@code word} for a number, with no leading zero. */
    abstract String bare(String word);

    /** A staged table's making and its filling. */
    public record Staging(List<String> make, Reading reading) {
        public Staging {
            make = List.copyOf(make);
        }
    }

    /** How the database reads the file. */
    public sealed interface Reading {

        /** By its own reader: each statement's one {@code ?} the path of a copy the runner keeps. */
        record AtItsPath(SqlDialect.CsvLoad load) implements Reading {
        }

        /** From its session: {@code statement}, the one that reads the file's bytes or, where the driver sends a file by
         *  itself, the place it goes to; then the bytes; then what makes of them what the table keeps, its raises
         *  {@code sites}. */
        record FromTheSession(String statement, List<String> then, List<RaiseSite> sites) implements Reading {
            public FromTheSession {
                then = List.copyOf(then);
                sites = List.copyOf(sites);
            }
        }
    }
}
