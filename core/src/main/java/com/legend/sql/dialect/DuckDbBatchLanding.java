// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** DuckDB's {@link BatchLanding}: it reads the file itself. */
class DuckDbBatchLanding extends LandingInSteps {

    DuckDbBatchLanding(DuckDb dialect) {
        super(dialect);
    }

    /** {@inheritDoc} None: a transaction that changes what another has changed is refused, and another program that
     *  has the file open refuses the whole session. */
    @Override
    public List<String> locks(String ingest) {
        return List.of();
    }

    @Override
    public List<String> locksADeploy() {
        return List.of();
    }

    @Override
    String isThere(SqlDdl.CreateTable table) {
        return isListed("current_database()", table.schema() == null ? "current_schema()" : literal(table.schema()), table);
    }

    /** Whether {@code database} has a table of {@code table}'s name in {@code schema}, each of those two written as SQL. */
    final String isListed(String database, String schema, SqlDdl.CreateTable table) {
        return "EXISTS (SELECT 1 FROM duckdb_tables() WHERE database_name = " + database + " AND lower(schema_name) = lower("
                + schema + ") AND lower(table_name) = lower(" + literal(table.table()) + "))";
    }

    /** {@inheritDoc} It would read the whole index of a table into memory to add a row, and write every new row's key into
     *  it: more work than all the rest of a batch. */
    @Override
    public boolean indexesAKey() {
        return false;
    }

    /** {@inheritDoc} The key is written as a check of its columns, which no row is looked up for and the catalog lists: a
     *  table keeps one where it keeps versions, by the batch each came in, so a check that names it is the key's. */
    @Override
    public List<String> making(SqlDdl.CreateTable table, SqlDdl.CreateTable model, @Nullable OpenRows open) {
        return List.of(withoutAnIndex(table), modelled(model));
    }

    @Override
    public String modelled(SqlDdl.CreateTable model) {
        return withoutAnIndex(model);
    }

    private String withoutAnIndex(SqlDdl.CreateTable table) {
        String key = table.columns().stream().filter(SqlDdl.Column::primaryKey).map(c -> declared(c) + " IS NOT NULL").collect(
                Collectors.joining(" AND "));
        return "CREATE " + (table.temporary() ? "TEMPORARY " : "") + "TABLE " + (table.ifNotExists() ? "IF NOT EXISTS " : "")
                + named(table) + "(" + table.columns().stream().map(c -> declared(c) + " " + dialect.ddlType(c.type())
                        + (c.primaryKey() || c.notNull() ? " NOT NULL" : " NULL")).collect(Collectors.joining(", "))
                + (key.isEmpty() ? "" : ", CHECK(" + key + ")") + ");";
    }

    private String declared(SqlDdl.Column c) {
        return dialect.ddlIdentifier(c.name(), c.declaredQuoted());
    }

    @Override
    public String defaultSchema() {
        return SCHEMA;
    }

    /** The schema of a table whose name says none. */
    static final String SCHEMA = "main";

    @Override
    public int longestName() {
        return Integer.MAX_VALUE;
    }

    @Override
    String columnsOf(SqlDdl.CreateTable table) {
        String where = table.temporary() ? "database_name = 'temp'"
                : "database_name = current_database() AND lower(schema_name) = lower("
                        + (table.schema() == null ? "current_schema()" : literal(table.schema())) + ")";
        return "SELECT lower(column_name) AS name, data_type || CASE WHEN EXISTS (SELECT 1 FROM duckdb_constraints() k WHERE"
                + " k.database_name = c.database_name AND k.schema_name = c.schema_name AND k.table_name = c.table_name AND"
                + " (k.constraint_type = 'PRIMARY KEY' OR k.constraint_type = 'CHECK' AND list_contains(["
                + "lower(n) FOR n IN k.constraint_column_names], 'lake_in_id')) AND list_contains(k.constraint_column_names, c.column_name)) THEN"
                + " ' key' ELSE '' END AS type, column_index AS place FROM duckdb_columns() c WHERE " + where
                + " AND lower(table_name) = lower(" + literal(table.table()) + ")";
    }

    @Override
    public int mostHeaderLines() {
        return Integer.MAX_VALUE;
    }

    @Override
    public @Nullable String noParquet() {
        return null;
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

    @Override
    public Staging staging(SqlDdl.CreateTable staged, @Nullable Digest digest, Delivered file) {
        SqlDialect.CsvLoad load = dialect.collectingSites(() -> {
            List<String> statements = switch (file) {
                case Delivered.Csv csv -> csv(staged, csv);
                case Delivered.Parquet parquet -> parquet(staged, parquet);
                case Delivered.Json json -> json(staged, json);
            };
            String rows = statements.removeLast();
            statements.add("INSERT INTO " + named(staged) + " " + (digest == null ? rows
                    : "SELECT *, " + md5(digest.of()) + " FROM (" + rows + ")"));
            return new SqlDialect.CsvLoad(statements, List.of());
        }, SqlDialect.CsvLoad::withSites);
        return new Staging(List.of(dialect.render(digest == null ? staged : staged.with(digest.column()))),
                new Reading.AtItsPath(load));
    }

    /** The types of its own by which a Parquet file's time says its zone, as a pattern: an instant, where any other is a
     *  day and an hour. */
    private static final String ZONED = "TIMESTAMP WITH TIME ZONE|TIMESTAMPTZ_NS";

    /** The types of its own that a Parquet file's column of this kind can have, as a pattern. */
    private static String types(Held held) {
        return switch (held) {
            // a decimal of no digits past the point is a whole number; a column its file gives no type, which holds no
            // value, is one of whole numbers to the other database that reads such a file, so it is one here
            case WHOLE -> "U?(TINY|SMALL|BIG|HUGE)INT|U?INTEGER|DECIMAL\\([0-9]+,0\\)|\"NULL\"";
            case FLOATING -> "FLOAT|DOUBLE";
            case DECIMAL -> "DECIMAL\\(.*|" + types(Held.WHOLE);
            case TRUTH -> "BOOLEAN";
            case DAY -> "DATE";
            case TIME -> "TIMESTAMP(_S|_MS|_NS)?|" + ZONED;
            // a column that says its text is a document's is a text
            case TEXT -> "VARCHAR|JSON";
        };
    }

    /** What checks that a Parquet {@code file} has each of {@code staged}'s columns, by its name and by what it holds,
     *  and has it once, and then the query of those columns' rows, each value as its column holds it. Its reader gives
     *  the second of two columns of one name another name, and takes names that differ only in their case for one: so
     *  the columns are asked of the reader, which says what a name reads, and then of the file's own schema, whose
     *  elements have each its name whole. A time's digits past those a column keeps are refused,
     *  never cut; one the file does not say the zone of is UTC's. What a time's column is in the file is known only as
     *  the file is read, so each conversion is written for every kind and asked of its own. */
    private List<String> parquet(SqlDdl.CreateTable staged, Delivered.Parquet file) {
        List<SqlDdl.Column> columns = staged.columns();
        StringBuilder check = new StringBuilder("WITH f AS (SELECT column_name AS name, column_type AS type FROM (DESCRIBE"
                + " SELECT * FROM read_parquet(?))) SELECT CASE");
        for (SqlDdl.Column c : columns) {
            Held held = Held.of(c);
            check.append(" WHEN NOT EXISTS (SELECT 1 FROM f WHERE name = ").append(literal(c.name()))
                    .append(" AND regexp_full_match(type, ").append(literal(types(held))).append(")) THEN ")
                    .append(raise(RaiseKind.FILE_NOT_AS_DECLARED, file.name(), c.name(), held.words));
        }
        check.append(" ELSE NULL END");
        // the schema's elements come each before what it holds, with how many it holds: a column of the file itself is
        // one that nothing before it is still waiting for, so the count of those waited for is lower than it ever was
        StringBuilder own = new StringBuilder("WITH s AS (SELECT name, column_id AS i, coalesce(num_children, 0) - 1 AS d FROM"
                + " parquet_schema(?) WHERE column_id > 0), p AS (SELECT name, i, coalesce(sum(d) OVER (ORDER BY i ROWS BETWEEN"
                + " UNBOUNDED PRECEDING AND 1 PRECEDING), 0) AS waited FROM s), f AS (SELECT name, count(*) AS n FROM (SELECT"
                + " name, waited, min(waited) OVER (ORDER BY i ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS least FROM"
                + " p) WHERE least IS NULL OR waited < least GROUP BY name) SELECT CASE");
        for (SqlDdl.Column c : columns) {
            String named = "(SELECT n FROM f WHERE name = " + literal(c.name()) + ")";
            own.append(" WHEN ").append(named).append(" > 1 THEN ")
                    .append(raise(RaiseKind.FILE_COLUMN_TWICE, file.name(), c.name()))
                    .append(" WHEN ").append(named).append(" IS NULL THEN ")
                    .append(raise(RaiseKind.FILE_NOT_AS_DECLARED, file.name(), c.name(), Held.of(c).words));
        }
        own.append(" ELSE NULL END");
        List<String> values = new ArrayList<>();
        for (SqlDdl.Column c : columns) {
            String whole = "CAST(" + name(c) + " AS VARCHAR)";
            String text = trimmed(c, whole, file);
            String value = c.type() instanceof SqlDdl.ColumnType.Plain p && p.kind() == SqlDdl.ColumnType.Kind.VARCHAR ? text
                    : "CAST(" + name(c) + " AS " + dialect.ddlType(c.type()) + ")";
            if (Held.of(c) == Held.TIME) {
                String time = "CASE WHEN regexp_full_match(typeof(" + name(c) + "), " + literal(ZONED) + ") THEN CAST("
                        + name(c) + " AS TIMESTAMPTZ) AT TIME ZONE 'UTC' ELSE CAST(" + name(c) + " AS TIMESTAMP) END";
                String empty = name(c) + " IS NULL OR ";
                // the digits are asked of the value as its file holds it: a time of other years has no nanoseconds to count
                value = either(empty + "nanosecond(" + name(c) + ") % 1000 = 0", either(empty + time
                        + " BETWEEN TIMESTAMP '0001-01-01 00:00:00' AND TIMESTAMP '9999-12-31 23:59:59.999999'", time, c,
                        file, RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, "a time of the years 1 to 9999"), c, file,
                        RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, "a time of at most six digits of a second");
            } else if (Held.of(c) == Held.WHOLE) {
                value = either(name(c) + " IS NULL OR " + name(c) + " BETWEEN " + (-most(c) - 1) + " AND " + most(c), value, c,
                        file, RaiseKind.FILE_NUMBER_NOT_WHOLE);
            } else if (Held.of(c) == Held.DAY) {
                value = either(name(c) + " IS NULL OR " + name(c) + " BETWEEN DATE '0001-01-01' AND DATE '9999-12-31'", value,
                        c, file, RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, "a date of the years 1 to 9999");
            } else if (c.type() instanceof SqlDdl.ColumnType.Sized s) {
                // a text trimmed to nothing is no value: it is asked of what is left of it
                value = either((text.equals(whole) ? name(c) : text) + " IS NULL OR length(" + text + ") <= " + s.size(), text,
                        c, file, RaiseKind.FILE_TEXT_TOO_LONG, String.valueOf(s.size()));
            } else if (c.type() instanceof SqlDdl.ColumnType.Plain p && p.kind() == SqlDdl.ColumnType.Kind.JSON) {
                value = either(name(c) + " IS NULL OR json_valid(CAST(" + name(c) + " AS VARCHAR))", value, c, file,
                        RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, DOCUMENT);
            }
            values.add(value + " AS " + name(c));
        }
        return new ArrayList<>(List.of(check.toString(), own.toString(), "SELECT " + String.join(", ", values)
                + " FROM read_parquet(?)"));
    }

    /** The kinds its JSON functions find a number to be: a whole one that 64 bits hold, and any other. */
    private static final String NUMBERS = "('UBIGINT', 'BIGINT', 'DOUBLE')";

    /** What a JSON text holds between its quotes, as a pattern: any character but a quote and a backslash, or a
     *  backslash and the character after it. */
    private static final String WITHIN = "(?:[^\"\\\\]|\\\\.)*";

    /** A JSON number, as a pattern. */
    private static final String NUMBER = "-?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?";

    /** Three characters no line of JSON holds, which stand where a text or a number begins and ends until each is
     *  written out: a pattern's replacement cannot say which of the two it found. */
    private static final String BEGIN = "\u0002";
    private static final String BETWEEN = "\u0003";
    private static final String END = "\u0004";

    /** {@code line} with every text and every number tagged: a text begins {@code s} after its quote, a member's name
     *  too, and a number is a text that begins {@code n}. Its JSON functions read a number with digits past its point
     *  as a double and write it again as one, where a text is kept as it is written; and since every text of the file
     *  begins {@code s}, none can be taken for a number. */
    private String tagged(String line) {
        String found = "regexp_replace(" + line + ", " + literal("\"(" + WITHIN + "\")|(" + NUMBER + ")") + ", "
                + literal(BEGIN + "\\1" + BETWEEN + "\\2" + END) + ", 'g')";
        // a text is BEGIN, itself, BETWEEN and END; a number is BEGIN, BETWEEN, itself and END
        return "replace(replace(replace(replace(" + found + ", " + literal(BETWEEN + END) + ", ''), " + literal(BEGIN
                + BETWEEN) + ", '\"n'), " + literal(END) + ", '\"'), " + literal(BEGIN) + ", '\"s')";
    }

    /** {@code document}, read of a {@link #tagged} line, as its file writes it: each text without its tag, and each
     *  number out of its quotes. */
    private String untagged(String document) {
        String found = "regexp_replace(CAST(" + document + " AS VARCHAR), " + literal("\"s(" + WITHIN + ")\"|\"n(" + WITHIN
                + ")\"") + ", " + literal(BEGIN + "\\1" + BETWEEN + "\\2" + END) + ", 'g')";
        // a text is BEGIN, itself, BETWEEN and END; a number is BEGIN, BETWEEN, itself and END, and is never empty
        return "CAST(replace(replace(replace(replace(" + found + ", " + literal(BETWEEN + END) + ", '\"'), " + literal(BEGIN
                + BETWEEN) + ", ''), " + literal(END) + ", ''), " + literal(BEGIN) + ", '\"') AS JSON)";
    }

    /** The query of a JSON {@code file}'s rows, each line read whole and its members by its own JSON functions: what
     *  each is ({@code __t}), and each as its column's type ({@code __v}), a decimal by the digits its file writes, a
     *  text that writes a number as that number. A whole number written with digits past its point or with an exponent
     *  is asked as a double too ({@code __w}): its nineteen digits past the point do not hold a smaller fraction. A
     *  document is read of the line with its texts and numbers tagged ({@code __d}), so each number is as its file
     *  writes it. A line that is no JSON is no document, so none of them is asked of it. Its JSON functions read the
     *  first of two members of one name, so a line that has one is refused; and a comma after an object's last member,
     *  which is its own. */
    private List<String> json(SqlDdl.CreateTable staged, Delivered.Json file) {
        List<SqlDdl.Column> columns = staged.columns();
        List<String> values = new ArrayList<>();
        List<String> shape = new ArrayList<>();
        List<String> whole = new ArrayList<>();
        List<String> documents = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            SqlDdl.Column c = columns.get(i);
            String kind = "__t[" + (i + 1) + "]";
            String member = "__v." + name(c);
            String none = kind + " IS NULL OR " + kind + " = 'NULL'";
            String number = kind + " IN " + NUMBERS + " AND " + member + " IS NOT NULL";
            String path = literal("$." + quoted(c.name()));
            String type = dialect.ddlType(c.type());
            String text = "json_extract_string(__line, " + path + ")";
            String inQuotes = kind + " = 'VARCHAR' AND " + matches(text, JSON_NUMBER) + " AND " + member + " IS NOT NULL";
            String value;
            if (writtenAsText(c)) {
                type = "VARCHAR";
                value = member(c, file, none, kind + " = 'VARCHAR'", ofText(c, member, file));
            } else if (wholeNumber(c)) {
                // nineteen digits before the point hold every 64-bit number
                type = "DECIMAL(38,19)";
                whole.add(path);
                String written = "__w[" + whole.size() + "]";
                // a text that is no number is no double, whichever part of a condition is asked first
                String floating = "TRY_CAST(" + written + " AS DOUBLE)";
                String sized = member + " = trunc(" + member + ") AND " + member + " BETWEEN " + (-most(c) - 1) + " AND "
                        + most(c);
                String cast = "CAST(" + member + " AS " + dialect.ddlType(c.type()) + ")";
                value = member(c, file, none, number + " AND (" + kind + " <> 'DOUBLE' OR " + floating + " = trunc("
                        + floating + ")) AND " + sized, cast, kind + " = 'VARCHAR' AND " + matches(written, JSON_NUMBER)
                                + " AND " + member + " IS NOT NULL AND " + floating + " = trunc(" + floating + ") AND "
                                + sized, cast);
            } else if (c.type() instanceof SqlDdl.ColumnType.Scaled) {
                value = member(c, file, none, number, member, inQuotes, member);
            } else {
                value = switch (((SqlDdl.ColumnType.Plain) c.type()).kind()) {
                    // a number no double holds is read as one that has no end
                    case FLOAT, DOUBLE, REAL -> member(c, file, none, number + " AND isfinite(" + member + ")", member,
                            inQuotes + " AND isfinite(" + member + ")", member);
                    case BIT -> member(c, file, none, kind + " = 'BOOLEAN'", member, kind + " = 'VARCHAR' AND " + text
                            + " IN ('true', 'false')", member);
                    case JSON -> {
                        documents.add(literal("$." + quoted("s" + c.name())));
                        yield member(c, file, none, "true", untagged("__d[" + documents.size() + "]"));
                    }
                    case BIGINT, INTEGER, SMALLINT, TINYINT, DATE, TIMESTAMP, VARCHAR, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST,
                            OTHER, DISTINCT, ARRAY, OBJECT -> throw new IllegalStateException("no member is read as " + type);
                };
            }
            if (i == 0) {
                value = "CASE WHEN __kind IS DISTINCT FROM 'OBJECT' OR __twice THEN " + typed(raise(
                        RaiseKind.FILE_LINE_NOT_AN_OBJECT, file.name()), c) + " ELSE " + value + " END";
            }
            values.add(value + " AS " + name(c));
            shape.add(quoted(c.name()) + ":" + quoted(type));
        }
        String paths = columns.stream().map(c -> literal("$." + quoted(c.name()))).collect(Collectors.joining(", "));
        return new ArrayList<>(List.of("SELECT " + String.join(", ", values) + " FROM (SELECT __line, json_type(__line) AS"
                + " __kind, json_type(__line, [" + paths + "]) AS __t, json_transform(__line, " + literal("{"
                        + String.join(",", shape) + "}") + ") AS __v, len(json_keys(__line)) <> list_unique(json_keys("
                + "__line)) AS __twice"
                + (whole.isEmpty() ? "" : ", json_extract_string(__line, [" + String.join(", ", whole) + "]) AS __w")
                + (documents.isEmpty() ? "" : ", json_extract(" + tagged("__line") + ", [" + String.join(", ", documents)
                        + "]) AS __d")
                + " FROM (SELECT CASE WHEN json_valid(line) THEN line END AS __line FROM read_csv(?, header = false"
                + options(LINES) + "'line': 'VARCHAR'}) WHERE regexp_matches(line, '[^ \\t\\r\\n]')))"));
    }

    /** {@code text} as JSON writes a text. */
    private static String quoted(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /** How its reader of text is told a file is laid out, up to its columns. */
    private String options(Layout layout) {
        Character quote = layout.quote();
        return ", delim = " + literal(String.valueOf(layout.delimiter())) + ", quote = "
                + (quote == null ? "''" : literal(String.valueOf(quote))) + ", escape = " + (quote == null ? "''"
                        : literal(String.valueOf(layout.escape() == null ? quote : layout.escape())))
                + ", auto_detect = false, strict_mode = true, nullstr = '', columns = {";
    }

    /** What checks the header of a CSV {@code file}, where it has one that is read, and then the query of its rows. Its
     *  reader names the columns as it is told, whatever the header says, so the header is read as a row first; and it
     *  rounds a number read into a column of whole ones, so such a number is read with its fraction and refused for it. */
    private List<String> csv(SqlDdl.CreateTable staged, Delivered.Csv file) {
        List<SqlDdl.Column> columns = staged.columns();
        Layout layout = file.layout();
        String options = options(layout);
        List<String> statements = new ArrayList<>();
        if (layout.named()) {
            statements.add("SELECT CASE WHEN bool_and(" + IntStream.range(0, columns.size())
                    .mapToObj(i -> "c" + i + " IS NOT DISTINCT FROM " + literal(columns.get(i).name()))
                    .collect(Collectors.joining(" AND ")) + ") THEN NULL ELSE "
                    + raise(RaiseKind.FILE_HEADER_DIFFERS, file.name(), columns.stream().map(SqlDdl.Column::name)
                            .collect(Collectors.joining(", ")))
                    + " END FROM (SELECT * FROM read_csv(?, header = false" + options + IntStream.range(0, columns.size())
                            .mapToObj(i -> "'c" + i + "': 'VARCHAR'").collect(Collectors.joining(", ")) + "}) LIMIT 1)");
        }
        List<String> values = new ArrayList<>();
        List<String> types = new ArrayList<>();
        for (SqlDdl.Column c : columns) {
            String cell = trimmed(c, name(c), file);
            String value = fromText(c, cell, file);
            String type = "VARCHAR";
            if (value == null && wholeNumber(c)) {
                // nineteen digits before the point hold every 64-bit number
                type = "DECIMAL(38,19)";
                value = either(name(c) + " IS NULL OR " + name(c) + " = trunc(" + name(c) + ")", "CAST(" + name(c)
                        + " AS " + dialect.ddlType(c.type()) + ")", c, file, RaiseKind.FILE_NUMBER_NOT_WHOLE);
            } else if (value == null) {
                type = dialect.ddlType(c.type());
                value = cell;
            }
            values.add(value + " AS " + name(c));
            types.add(literal(c.name()) + ": " + literal(type));
        }
        statements.add("SELECT " + String.join(", ", values) + " FROM read_csv(?, " + (layout.named() ? "header = true"
                : "header = false, skip = " + layout.header()) + options + String.join(", ", types) + "})");
        return statements;
    }

    /** The most {@code c}, a column of whole numbers, holds: the least is one less than that below zero. */
    private static long most(SqlDdl.Column c) {
        return switch (((SqlDdl.ColumnType.Plain) c.type()).kind()) {
            case BIGINT -> Long.MAX_VALUE;
            case INTEGER -> Integer.MAX_VALUE;
            case SMALLINT -> Short.MAX_VALUE;
            case TINYINT -> Byte.MAX_VALUE;
            case FLOAT, DOUBLE, REAL, BIT, DATE, TIMESTAMP, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, JSON, VARCHAR, OTHER,
                    DISTINCT, ARRAY, OBJECT -> throw new IllegalStateException("no whole number is of the type " + c.type());
        };
    }

    @Override
    public List<RenderedStatement> staged(SqlDdl.CreateTable staged, @Nullable Digest digest, SqlDdl.CreateTable rows,
            String view) {
        return List.of(plain(dialect.render(digest == null ? staged : staged.with(digest.column()))),
                dialect.collectingRaises(() -> {
                    String typed = typed(staged, rows, view);
                    return plain("INSERT INTO " + named(staged) + " " + (digest == null ? typed : "SELECT *, "
                            + md5(digest.of()) + " FROM (" + typed + ")"));
                }));
    }

    private static boolean wholeNumber(SqlDdl.Column c) {
        return c.type() instanceof SqlDdl.ColumnType.Plain p && switch (p.kind()) {
            case BIGINT, INTEGER, SMALLINT, TINYINT -> true;
            case FLOAT, DOUBLE, REAL, BIT, DATE, TIMESTAMP, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, JSON, VARCHAR, OTHER,
                    DISTINCT, ARRAY, OBJECT -> false;
        };
    }

    /** {@inheritDoc} Its {@code concat_ws} leaves a null out with its comma. */
    @Override
    String line(List<String> texts) {
        return "concat_ws(','" + texts.stream().map(t -> ", coalesce(" + t + ", '')").collect(Collectors.joining()) + ")";
    }

    @Override
    String digits(String x) {
        return "printf('%.16e', " + x + " + 0)";
    }

    @Override
    String matches(String text, String pattern) {
        return "regexp_matches(" + text + ", '" + pattern + "')";
    }

    @Override
    String read(String text, List<Field> format) {
        return "try_strptime(" + text + ", " + words(format) + ")";
    }

    @Override
    String write(String value, List<Field> format) {
        return "strftime(" + value + ", " + words(format) + ")";
    }

    @Override
    String bare(String word) {
        return "%-" + word.substring(1);
    }
}
