// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.DateFmt;
import com.legend.sql.NameQuoting;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Snowflake's {@link BatchLanding}: the file is sent to a stage of the session's own and copied from there. It keeps a
 *  column's NOT NULL and nothing of a key, and rounds a number with a fraction into a column of whole ones: both are asked
 *  of the file's rows. */
final class SnowflakeBatchLanding extends BatchLanding {

    private static final List<SqlDdl.ColumnType.Kind> FLOATING = List.of(SqlDdl.ColumnType.Kind.FLOAT,
            SqlDdl.ColumnType.Kind.DOUBLE, SqlDdl.ColumnType.Kind.REAL);

    private static final String DIGITS = "\"lite_digits\"";

    /** JavaScript rounds a tie away from zero, where the other databases round it to the even digit. */
    private static final String MAKE_DIGITS = "CREATE OR REPLACE TEMPORARY FUNCTION " + DIGITS + "(X DOUBLE) RETURNS VARCHAR"
            + " LANGUAGE JAVASCRIPT STRICT IMMUTABLE AS $$"
            + " var x = X + 0; if (!isFinite(x)) return isNaN(x) ? 'nan' : x > 0 ? 'inf' : '-inf';"
            + " var s = x.toExponential(16), all = x.toExponential(100), n = s.indexOf('e') - 1, e = s.slice(n + 2);"
            + " if (/^50*e/.test(all.slice(n + 1)) && '02468'.includes(all[n])) s = all.slice(0, n + 1) + 'e' + e;"
            + " return e.length < 3 ? s.slice(0, n + 3) + '0' + e[1] : s; $$";

    SnowflakeBatchLanding(Snowflake dialect) {
        super(dialect);
    }

    /** {@inheritDoc} None: a transaction that changes a table waits for another that has changed it to end. */
    @Override
    public List<String> locks(String ingest, List<SqlDdl.CreateTable> tables) {
        return List.of();
    }

    @Override
    public List<String> enters(SqlDdl.@Nullable CreateSchema schema) {
        return List.of("USE SCHEMA " + (schema == null ? dialect.storedName(defaultSchema(), true)
                : dialect.storedName(schema.schema(), schema.quoted())));
    }

    /** {@inheritDoc} Yes, a session's own table too. */
    @Override
    public boolean dropEndsTransaction() {
        return true;
    }

    @Override
    public String defaultSchema() {
        return "PUBLIC";
    }

    /** {@inheritDoc} It refuses a name of more characters. */
    @Override
    public int longestName() {
        return 255;
    }

    /** {@inheritDoc} The table is described last, for {@link #columnsOf}: its catalog's view takes seconds to answer. */
    @Override
    public List<String> making(SqlDdl.CreateTable table, SqlDdl.CreateTable made, @Nullable OpenRows open) {
        return List.of(dialect.render(table), "DESC TABLE " + named(table));
    }

    @Override
    public boolean comparesTwoTables() {
        return false;
    }

    /** {@inheritDoc} A table it keeps is the one the statement before described. */
    @Override
    String columnsOf(SqlDdl.CreateTable table) {
        if (!table.temporary()) {
            return "SELECT \"name\" AS name, \"type\" AS type FROM TABLE(RESULT_SCAN(LAST_QUERY_ID()))";
        }
        return "SELECT column1 AS name, column2 AS type, column3 AS place FROM VALUES " + IntStream.range(0,
                table.columns().size()).mapToObj(i -> {
                    SqlDdl.Column c = table.columns().get(i);
                    String name = c.declaredQuoted() ? c.name() : c.name().toUpperCase(Locale.ROOT);
                    return "(" + literal(name) + ", " + literal(described(c.type())) + ", " + (i + 1) + ")";
                }).collect(Collectors.joining(", "));
    }

    /** {@code type} as the database describes a column of it. */
    private static String described(SqlDdl.ColumnType type) {
        return switch (type) {
            case SqlDdl.ColumnType.Sized s -> "VARCHAR(" + s.size() + ")";
            case SqlDdl.ColumnType.Scaled s -> "NUMBER(" + s.precision() + "," + s.scale() + ")";
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case VARCHAR -> "VARCHAR(16777216)";
                case BIGINT, INTEGER, SMALLINT, TINYINT -> "NUMBER(38,0)";
                case FLOAT, DOUBLE, REAL -> "FLOAT";
                case BIT -> "BOOLEAN";
                case DATE -> "DATE";
                case TIMESTAMP -> "TIMESTAMP_NTZ(9)";
                case TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, JSON, OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("no dataset has a column of the type " + p.kind());
            };
        };
    }

    /** {@inheritDoc} It has no list to ask: a conversion by a zone it has not is refused. */
    @Override
    public RenderedStatement known(List<String> zones) {
        return dialect.collectingRaises(() -> new RenderedStatement("EXECUTE IMMEDIATE " + literal("BEGIN " + zones.stream()
                .map(z -> "BEGIN SELECT " + inUtc("TIMESTAMP '2000-01-01 00:00:00'", literal(z)) + "; EXCEPTION WHEN OTHER"
                        + " THEN SELECT " + raise(RaiseKind.TIME_ZONE_NOT_KNOWN, z) + "; END; ").collect(Collectors.joining())
                + "RETURN NULL; END"), List.of()));
    }

    /** {@inheritDoc} The header is asked of the file's first line, and its rows are copied as texts: a copy that converts them
     *  would not count a line's values. */
    @Override
    public Staging staging(SqlDdl.CreateTable staged, @Nullable Digest digest, char delimiter, char quote,
            Map<String, Written> dates) {
        List<SqlDdl.Column> columns = staged.columns();
        String file = dialect.storedName(staged.table() + "_file", false);
        SqlDdl.CreateTable read = new SqlDdl.CreateTable(null, staged.table() + "_read", NameQuoting.BARE, columns.stream().map(
                c -> column(c, new SqlDdl.ColumnType.Plain(SqlDdl.ColumnType.Kind.VARCHAR), false)).toList(), true);
        String format = "(TYPE = CSV COMPRESSION = GZIP FIELD_DELIMITER = " + literal(String.valueOf(delimiter))
                + " FIELD_OPTIONALLY_ENCLOSED_BY = " + literal(String.valueOf(quote)) + " ESCAPE_UNENCLOSED_FIELD = NONE"
                + " EMPTY_FIELD_AS_NULL = TRUE NULL_IF = ('') SKIP_BLANK_LINES = FALSE ERROR_ON_COLUMN_COUNT_MISMATCH = TRUE"
                + " SKIP_HEADER = ";
        Reading.FromTheSession reading = dialect.collectingSites(() -> {
            List<String> then = new ArrayList<>();
            then.add("SELECT CASE WHEN COUNT(CASE WHEN " + IntStream.range(0, columns.size()).mapToObj(i -> "$" + (i + 1)
                    + " = " + literal(columns.get(i).name())).collect(Collectors.joining(" AND ")) + " AND $"
                    + (columns.size() + 1) + " IS NULL THEN 1 END) = 1 THEN NULL ELSE " + raise(RaiseKind.FILE_HEADER_DIFFERS,
                            columns.stream().map(SqlDdl.Column::name).collect(Collectors.joining(", ")))
                    + " END FROM @" + file + " WHERE METADATA$FILE_ROW_NUMBER = 1");
            then.add("COPY INTO " + named(read) + " FROM @" + file + " FILE_FORMAT = " + format + "1) ON_ERROR = ABORT_STATEMENT");
            then.add("INSERT INTO " + named(staged) + " SELECT v.*" + (digest == null ? "" : ", " + md5(digest.of()))
                    + " FROM (SELECT " + columns.stream().map(c -> value(c, dates) + " AS " + name(c))
                            .collect(Collectors.joining(", ")) + " FROM " + named(read) + ") v");
            List<SqlDdl.Column> key = columns.stream().filter(SqlDdl.Column::primaryKey).toList();
            if (!key.isEmpty()) {
                then.add("SELECT CASE WHEN COUNT(*) > COUNT(DISTINCT " + key.stream().map(this::name).collect(
                        Collectors.joining(", ")) + ") THEN " + raise(RaiseKind.FILE_KEY_TWICE, key.stream().map(
                                SqlDdl.Column::name).collect(Collectors.joining(", "))) + " END FROM " + named(staged));
            }
            return new Reading.FromTheSession("@" + file, then, List.of());
        }, (made, sites) -> new Reading.FromTheSession(made.statement(), made.then(), sites));
        List<String> make = new ArrayList<>(List.of("CREATE TEMPORARY STAGE " + file + " FILE_FORMAT = " + format + "0)",
                dialect.render(read), dialect.render(new SqlDdl.CreateTable(null, staged.table(), staged.quoting(),
                        Stream.concat(columns.stream(), digest == null ? Stream.of() : Stream.of(digest.column())).map(c ->
                                column(c, c.type(), c.primaryKey() || c.notNull())).toList(), true))));
        if (digest != null && digest.of().stream().anyMatch(c -> c.type() instanceof SqlDdl.ColumnType.Plain p
                && FLOATING.contains(p.kind()))) {
            make.add(MAKE_DIGITS);
        }
        return new Staging(make, reading);
    }

    /** A column of the session's own, its name's case kept. */
    private static SqlDdl.Column column(SqlDdl.Column c, SqlDdl.ColumnType type, boolean notNull) {
        return new SqlDdl.Column(c.name(), true, type, notNull, false);
    }

    /** A staged column's value. Of one that has none and must, the database does not always say which column it is. */
    private String value(SqlDdl.Column c, Map<String, Written> dates) {
        String value = typed(c, dates);
        return c.primaryKey() || c.notNull() ? either(name(c) + " IS NOT NULL", value, c, RaiseKind.FILE_VALUE_MISSING)
                : value;
    }

    private String typed(SqlDdl.Column c, Map<String, Written> dates) {
        String value = fromText(c, dates);
        if (value != null) {
            return value;
        }
        return switch (c.type()) {
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case BIGINT -> whole(c, Long.MIN_VALUE, Long.MAX_VALUE);
                case INTEGER -> whole(c, Integer.MIN_VALUE, Integer.MAX_VALUE);
                case SMALLINT -> whole(c, Short.MIN_VALUE, Short.MAX_VALUE);
                case TINYINT -> whole(c, Byte.MIN_VALUE, Byte.MAX_VALUE);
                case VARCHAR -> name(c);
                case FLOAT, DOUBLE, REAL, BIT, DATE, TIMESTAMP, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, JSON, OTHER, DISTINCT,
                        ARRAY, OBJECT -> converted(c);
            };
            case SqlDdl.ColumnType.Sized s -> converted(c);
            case SqlDdl.ColumnType.Scaled s -> converted(c);
        };
    }

    private String converted(SqlDdl.Column c) {
        return "CAST(" + name(c) + " AS " + dialect.ddlType(c.type()) + ")";
    }

    private String whole(SqlDdl.Column c, long least, long most) {
        String number = "TRY_TO_NUMBER(" + name(c) + ", 38, 0)";
        return either(name(c) + " IS NULL OR " + matches(name(c), "^[+-]?[0-9]+$") + " AND " + number + " BETWEEN " + least
                + " AND " + most, number, c, RaiseKind.FILE_NUMBER_NOT_WHOLE);
    }

    @Override
    String line(List<String> texts) {
        return "ARRAY_TO_STRING(ARRAY_CONSTRUCT(" + String.join(", ", texts) + "), ',')";
    }

    @Override
    String asText(SqlDdl.Column c) {
        return switch (c.type()) {
            case SqlDdl.ColumnType.Plain p when p.kind() == SqlDdl.ColumnType.Kind.DATE ->
                    "TO_CHAR(" + name(c) + ", 'YYYY-MM-DD')";
            case SqlDdl.ColumnType.Plain p when p.kind() == SqlDdl.ColumnType.Kind.TIMESTAMP ->
                    "RTRIM(RTRIM(TO_CHAR(" + name(c) + ", 'YYYY-MM-DD HH24:MI:SS.FF6'), '0'), '.')";
            case SqlDdl.ColumnType.Plain p -> super.asText(c);
            case SqlDdl.ColumnType.Sized s -> super.asText(c);
            case SqlDdl.ColumnType.Scaled s -> super.asText(c);
        };
    }

    /** {@inheritDoc} By a function of the session's own ({@link #DIGITS}): its own formats write a double in fewer digits, or
     *  round one already rounded. */
    @Override
    String digits(String x) {
        return DIGITS + "(" + x + ")";
    }

    @Override
    String matches(String text, String pattern) {
        return "REGEXP_LIKE(" + text + ", " + literal(pattern) + ")";
    }

    /** {@inheritDoc} It reads an offset's minutes after a colon alone, and an offset of hours alone after some times only. */
    @Override
    String iso(String text, boolean day, boolean tells) {
        if (day) {
            return "TRY_TO_DATE(" + text + ", 'YYYY-MM-DD')";
        }
        if (!tells) {
            return "TRY_TO_TIMESTAMP_NTZ(" + text + ", 'AUTO')";
        }
        String hours = "REGEXP_REPLACE(" + text + ", '(:[0-9.]+[+-][0-9]{2})$', " + literal("\\1:00") + ")";
        String offset = "REGEXP_REPLACE(" + hours + ", '(:[0-9.]+[+-][0-9]{2})([0-9]{2})$', " + literal("\\1:\\2") + ")";
        return "CAST(CONVERT_TIMEZONE('UTC', TRY_TO_TIMESTAMP_TZ(" + offset + ", 'AUTO')) AS TIMESTAMP_NTZ)";
    }

    /** {@inheritDoc} It takes the first: the offset of a day later, where the clock then shows this time, tells the
     *  second. */
    @Override
    String inUtc(String value, String zone) {
        String first = "CONVERT_TIMEZONE(" + zone + ", 'UTC', " + value + ")";
        String later = "DATEADD(day, -1, CONVERT_TIMEZONE(" + zone + ", 'UTC', DATEADD(day, 1, " + value + ")))";
        return "CASE WHEN CONVERT_TIMEZONE('UTC', " + zone + ", " + later + ") = " + value + " THEN GREATEST(" + first + ", "
                + later + ") ELSE " + first + " END";
    }

    @Override
    String read(String text, List<Field> format) {
        return "TRY_TO_TIMESTAMP_NTZ(" + text + ", " + words(format) + ")";
    }

    /** {@inheritDoc} It writes every number with its leading zeros: one without is written by itself. */
    @Override
    String write(String value, List<Field> format) {
        List<String> parts = new ArrayList<>();
        List<Field> run = new ArrayList<>();
        for (Field f : format) {
            if (f.bare()) {
                write(value, run, parts);
                parts.add("CAST(CAST(TO_CHAR(" + value + ", " + words(List.of(f)) + ") AS INTEGER) AS VARCHAR)");
            } else {
                run.add(f);
            }
        }
        write(value, run, parts);
        return "(" + String.join(" || ", parts) + ")";
    }

    private void write(String value, List<Field> run, List<String> parts) {
        if (!run.isEmpty()) {
            parts.add(run.stream().allMatch(f -> f.part() instanceof DateFmt.Text) ? literal(run.stream().map(f ->
                    ((DateFmt.Text) f.part()).s()).collect(Collectors.joining()))
                    : "TO_CHAR(" + value + ", " + words(run) + ")");
            run.clear();
        }
    }

    /** {@inheritDoc} The same: it reads one with or without them. */
    @Override
    String bare(String word) {
        return word;
    }
}
