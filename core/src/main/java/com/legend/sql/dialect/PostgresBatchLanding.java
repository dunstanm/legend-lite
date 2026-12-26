// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Postgres's {@link BatchLanding}: the file's bytes are sent to its reader ({@code COPY}), whose {@code HEADER match}
 *  is Postgres 15's. */
final class PostgresBatchLanding extends LandingInSteps {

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
                        .map(t -> there(t) + " IS NULL").collect(Collectors.joining(" OR ")));
    }

    /** {@inheritDoc} The current rows have an index of their own: among many versions they are few. It is made on
     *  {@code made}, which {@code table} is made like: a statement of its own would lock {@code table} at every batch,
     *  the index there already or not. */
    @Override
    public List<String> making(SqlDdl.CreateTable table, SqlDdl.CreateTable made, @Nullable OpenRows open) {
        List<String> all = new ArrayList<>(List.of(dialect.render(made)));
        if (open != null) {
            SqlDdl.Column until = open.until();
            all.add("CREATE INDEX ON " + named(made) + " ("
                    + Stream.concat(until == null ? Stream.<SqlDdl.Column>empty() : Stream.of(until), open.key().stream())
                    .map(this::declared).collect(Collectors.joining(", ")) + ") WHERE " + declared(open.closedBy()) + " = "
                    + open.never());
            if (until != null) {
                // few of the rows with no end are current, which it takes for as many as in any others otherwise
                all.add("CREATE STATISTICS (mcv) ON " + declared(open.closedBy()) + ", " + declared(until) + " FROM "
                        + named(made));
            }
        }
        all.add(unless(there(table), "CREATE TABLE " + named(table) + " (LIKE " + named(made) + " INCLUDING ALL);"));
        return List.copyOf(all);
    }

    /** {@inheritDoc} It guesses how many rows a new table of the session's own has until it is told to count them. */
    @Override
    public List<String> counted(SqlDdl.CreateTable temporary) {
        return List.of("ANALYZE " + named(temporary));
    }

    @Override
    public String whereMissing(SqlDdl what) {
        return unless(what instanceof SqlDdl.CreateSchema s ? "to_regnamespace(" + literal(dialect.storedName(s.schema(),
                s.quoted())) + ")" : there((SqlDdl.CreateTable) what), dialect.render(what));
    }

    private String there(SqlDdl.CreateTable table) {
        return "to_regclass(" + literal(named(table)) + ")";
    }

    private String unless(String there, String making) {
        return "DO " + literal("BEGIN IF " + there + " IS NULL THEN " + making + " END IF; END");
    }

    /** {@inheritDoc} Its key is added once it is filled, as a file's is. */
    @Override
    public List<RenderedStatement> staged(SqlDdl.CreateTable staged, @Nullable Digest digest, SqlDdl.CreateTable rows,
            String view) {
        List<SqlDdl.Column> columns = staged.columns();
        List<RenderedStatement> all = new ArrayList<>(List.of(plain("CREATE TEMPORARY TABLE " + named(staged) + " ("
                + (digest == null ? columns.stream() : Stream.concat(columns.stream(), Stream.of(digest.column()))).map(c ->
                        name(c) + " " + dialect.ddlType(c.type())).collect(Collectors.joining(", ")) + ")"),
                dialect.collectingRaises(() -> plain("INSERT INTO " + named(staged) + " SELECT v.*" + (digest == null ? ""
                        : ", " + md5(digest.of())) + " FROM (" + typed(staged, rows, view) + " OFFSET 0) v"))));
        String key = columns.stream().filter(SqlDdl.Column::primaryKey).map(this::name).collect(Collectors.joining(", "));
        if (!key.isEmpty()) {
            all.add(plain("ALTER TABLE " + named(staged) + " ADD PRIMARY KEY (" + key + ")"));
        }
        return List.copyOf(all);
    }

    private String declared(SqlDdl.Column c) {
        return dialect.ddlIdentifier(c.name(), c.declaredQuoted());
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
        return "SELECT CAST(attname AS TEXT) AS name, format_type(atttypid, atttypmod) || CASE WHEN EXISTS (SELECT 1 FROM"
                + " pg_index k WHERE k.indrelid = attrelid AND k.indisprimary AND attnum = ANY (k.indkey)) THEN ' key' ELSE ''"
                + " END AS type, attnum AS place FROM pg_attribute WHERE attrelid = to_regclass(" + literal(named(table))
                + ") AND attnum > 0 AND NOT attisdropped";
    }

    @Override
    public @Nullable String noParquet() {
        return "which a Postgres database's own reader does not read";
    }

    @Override
    public boolean keepsBusinessDates() {
        return true;
    }

    @Override
    public boolean readsJson() {
        return true;
    }

    @Override
    public boolean cleansADelivery() {
        return true;
    }

    @Override
    String whitespace() {
        return "E' \\t\\n\\r'";
    }

    /** {@inheritDoc} Its {@code COPY} leaves out one, until version 18. */
    @Override
    public int mostHeaderLines() {
        return 1;
    }

    /** The file as it is written: each value that is not yet its column's type, a text. */
    private static final String READ = "__read";

    /** What its {@code COPY}, which always has a quote, is told the quote is where a file has none: a character no text
     *  file holds but as the one that parts its values, and a file that does hold it is refused as its bytes are sent
     *  ({@code exec.PostgresCells}, which works it out the same way). */
    private static char noQuote(char delimiter) {
        return delimiter == '\u0001' ? '\u0002' : '\u0001';
    }

    /** {@inheritDoc} The file is copied into a table of its own, its columns written as the header must write them, and
     *  its rows are converted into {@code staged} from there, whose key is made last: a key is of what the table keeps,
     *  and one pass is quicker than a row at a time. {@code OFFSET 0} keeps Postgres from working a conversion out again for
     *  the digest. A decimal column would keep {@code NaN}, which no reader of it can answer: refused. */
    @Override
    public Staging staging(SqlDdl.CreateTable staged, @Nullable Digest digest, Delivered delivered) {
        if (delivered instanceof Delivered.Json json) {
            return json(staged, digest, json);
        }
        if (!(delivered instanceof Delivered.Csv file)) {
            throw new IllegalStateException("its reader reads no file but a CSV one and a JSON one: " + delivered);
        }
        List<SqlDdl.Column> columns = staged.columns();
        List<String> read = new ArrayList<>();
        Reading.FromTheSession reading = dialect.collectingSites(() -> {
            List<String> values = new ArrayList<>();
            for (SqlDdl.Column c : columns) {
                String cell = trimmed(c, name(c), file);
                String value = fromText(c, cell, file);
                read.add(name(c) + " " + (value != null ? "TEXT" : dialect.ddlType(c.type()))
                        + (c.type() instanceof SqlDdl.ColumnType.Scaled ? " CHECK (" + name(c) + " <> 'NaN')" : "")
                        + dialect.ddlNullability(c.primaryKey() || c.notNull()));
                values.add((value == null ? cell : value) + " AS " + name(c));
            }
            List<String> then = new ArrayList<>(List.of("INSERT INTO " + named(staged) + " SELECT v.*"
                    + (digest == null ? "" : ", " + md5(digest.of())) + " FROM (SELECT " + String.join(", ", values)
                    + " FROM " + READ + " OFFSET 0) v"));
            String key = columns.stream().filter(SqlDdl.Column::primaryKey).map(this::name)
                    .collect(Collectors.joining(", "));
            if (!key.isEmpty()) {
                then.add("ALTER TABLE " + named(staged) + " ADD PRIMARY KEY (" + key + ")");
            }
            then.add("DROP TABLE " + READ);
            Layout layout = file.layout();
            return new Reading.FromTheSession("COPY " + READ + " FROM STDIN WITH (FORMAT csv, HEADER " + (layout.named()
                    ? "match" : layout.header() == 1 ? "true" : "false") + ", DELIMITER "
                    + literal(String.valueOf(layout.delimiter())) + ", QUOTE " + literal(String.valueOf(layout.quote() == null
                            ? noQuote(layout.delimiter()) : layout.quote())) + (layout.escape() == null ? "" : ", ESCAPE "
                                    + literal(String.valueOf(layout.escape()))) + ", FORCE_NULL ("
                    + columns.stream().map(this::name).collect(Collectors.joining(", ")) + "))", then, List.of());
        }, (made, sites) -> new Reading.FromTheSession(made.statement(), made.then(), sites));
        return new Staging(List.of("CREATE TEMPORARY TABLE " + READ + " (" + String.join(", ", read) + ")",
                "CREATE TEMPORARY TABLE " + named(staged) + " (" + (digest == null ? columns.stream()
                        : Stream.concat(columns.stream(), Stream.of(digest.column()))).map(c -> name(c) + " "
                                + dialect.ddlType(c.type())).collect(Collectors.joining(", ")) + ")"), reading);
    }

    /** A JSON file's lines are copied whole into a table of their own, and its rows are made from there by its JSON
     *  functions: of a line that is no JSON nothing is asked but that. A member is read as its text, a number's as it
     *  is written and a text's as what it holds, so a text that writes a number is converted as that number is. Its
     *  document keeps the last of two members of one name, so a line with an object that has one is refused: the text
     *  is asked, in one more reading of it. */
    private Staging json(SqlDdl.CreateTable staged, @Nullable Digest digest, Delivered.Json file) {
        List<SqlDdl.Column> columns = staged.columns();
        Reading.FromTheSession reading = dialect.collectingSites(() -> {
            List<String> values = new ArrayList<>();
            for (SqlDdl.Column c : columns) {
                String member = "j -> " + literal(c.name());
                String kind = "jsonb_typeof(" + member + ")";
                String text = "j ->> " + literal(c.name());
                String none = kind + " IS NULL OR " + kind + " = 'null'";
                String type = dialect.ddlType(c.type());
                String number = "CASE " + kind + " WHEN 'number' THEN true WHEN 'string' THEN " + matches(text, JSON_NUMBER)
                        + " ELSE false END";
                String value;
                if (writtenAsText(c)) {
                    value = member(c, file, none, kind + " = 'string'", ofText(c, text, file));
                } else if (c.type() instanceof SqlDdl.ColumnType.Scaled) {
                    value = member(c, file, none, number, "CAST(" + text + " AS " + type + ")");
                } else {
                    value = switch (((SqlDdl.ColumnType.Plain) c.type()).kind()) {
                        case BIGINT -> whole(c, file, none, number, text, Long.MIN_VALUE, Long.MAX_VALUE);
                        case INTEGER -> whole(c, file, none, number, text, Integer.MIN_VALUE, Integer.MAX_VALUE);
                        case SMALLINT -> whole(c, file, none, number, text, Short.MIN_VALUE, Short.MAX_VALUE);
                        case TINYINT -> whole(c, file, none, number, text, Byte.MIN_VALUE, Byte.MAX_VALUE);
                        case FLOAT, DOUBLE, REAL -> member(c, file, none, number, "CAST(" + text + " AS " + type + ")");
                        case BIT -> member(c, file, none, "CASE " + kind + " WHEN 'boolean' THEN true WHEN 'string' THEN "
                                + text + " IN ('true', 'false') ELSE false END", "CAST(" + text + " AS " + type + ")");
                        case JSON -> member(c, file, none, "true", "CAST(" + member + " AS " + type + ")");
                        case DATE, TIMESTAMP, VARCHAR, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                                throw new IllegalStateException("no member is read as " + type);
                    };
                }
                if (values.isEmpty()) {
                    value = "CASE WHEN j IS NULL OR line IS NOT JSON OBJECT WITH UNIQUE KEYS THEN " + typed(raise(
                            RaiseKind.FILE_LINE_NOT_AN_OBJECT, file.name()), c) + " ELSE " + value + " END";
                }
                values.add(value + " AS " + name(c));
            }
            List<String> then = new ArrayList<>(List.of("INSERT INTO " + named(staged) + " SELECT v.*"
                    + (digest == null ? "" : ", " + md5(digest.of())) + " FROM (SELECT " + String.join(", ", values)
                    + " FROM (SELECT line, CASE WHEN pg_input_is_valid(line, 'jsonb') THEN CAST(line AS JSONB) END AS j FROM "
                    + READ + " WHERE line ~ '[^ \\t\\r\\n]' OFFSET 0) r OFFSET 0) v"));
            String key = columns.stream().filter(SqlDdl.Column::primaryKey).map(this::name)
                    .collect(Collectors.joining(", "));
            if (!key.isEmpty()) {
                then.add("ALTER TABLE " + named(staged) + " ADD PRIMARY KEY (" + key + ")");
            }
            then.add("DROP TABLE " + READ);
            return new Reading.FromTheSession("COPY " + READ + " FROM STDIN WITH (FORMAT csv, HEADER false, DELIMITER "
                    + literal(String.valueOf(LINES.delimiter())) + ", QUOTE " + literal(String.valueOf(noQuote(
                            LINES.delimiter()))) + ")", then, List.of());
        }, (made, sites) -> new Reading.FromTheSession(made.statement(), made.then(), sites));
        return new Staging(List.of("CREATE TEMPORARY TABLE " + READ + " (line TEXT)",
                "CREATE TEMPORARY TABLE " + named(staged) + " (" + Stream.concat(columns.stream().map(c -> name(c) + " "
                        + dialect.ddlType(c.type()) + dialect.ddlNullability(c.primaryKey() || c.notNull())),
                        digest == null ? Stream.of() : Stream.of(name(digest.column()) + " " + dialect.ddlType(
                                digest.column().type()))).collect(Collectors.joining(", ")) + ")"), reading);
    }

    /** A JSON file's number as {@code c}'s whole one, where its {@code text} {@code writes} one: its value whole, however
     *  it is written, and of the column's size. */
    private String whole(SqlDdl.Column c, Delivered.Json file, String none, String writes, String text, long least,
            long most) {
        String number = "CAST(" + text + " AS NUMERIC)";
        return member(c, file, none, "CASE WHEN " + writes + " THEN " + number + " = trunc(" + number + ") AND " + number
                + " BETWEEN " + least + " AND " + most + " ELSE false END", "CAST(" + number + " AS "
                        + dialect.ddlType(c.type()) + ")");
    }

    @Override
    String line(List<String> texts) {
        return "array_to_string(ARRAY[" + String.join(", ", texts) + "], ',', '')";
    }

    /** {@inheritDoc} Its {@code to_char} writes a sign or a space first, and the three that are no number all alike. */
    @Override
    String digits(String x) {
        return "CASE " + x + " WHEN 'NaN' THEN 'nan' WHEN 'Infinity' THEN 'inf' WHEN '-Infinity' THEN '-inf' ELSE"
                + " ltrim(to_char(" + x + " + 0, '9.9999999999999999EEEE')) END";
    }

    @Override
    String matches(String text, String pattern) {
        return text + " ~ '" + pattern + "'";
    }

    @Override
    String read(String text, List<Field> format) {
        return "(to_timestamp(" + text + ", " + words(format) + ") AT TIME ZONE 'UTC')";
    }

    @Override
    String write(String value, List<Field> format) {
        return "to_char(" + value + ", " + words(format) + ")";
    }

    @Override
    String bare(String word) {
        return "FM" + word;
    }
}
