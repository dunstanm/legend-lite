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
import java.util.stream.Stream;

/**
 * WHAT ONLY ITS DATABASE CAN SAY OF A BATCH that lands in tables keeping their history
 * (docs/designs/2026-12-22-lakehouse-end-to-end.md, step 2): how it reads a delivered file's values, what its catalog holds
 * of a table, and how the batch is sent to it, a statement at a time ({@link LandingInSteps}) or as one text
 * ({@link LandingInOneText}). Every other statement of a batch is a typed tree ({@code planner.HistoryPlanner}). One for
 * each use, as its dialect is.
 */
public abstract sealed class BatchLanding permits LandingInSteps, LandingInOneText {

    final AnsiSqlRenderer dialect;

    BatchLanding(AnsiSqlRenderer dialect) {
        this.dialect = dialect;
    }

    /** What makes {@code what}, a table or a schema a deploy leaves, where it is missing: here by {@code IF NOT EXISTS}. A
     *  database that refuses even that to whoever may make none asks for nothing where it is there. */
    public String whereMissing(SqlDdl what) {
        return dialect.render(what);
    }

    /** A table that a deploy makes where it is missing, and a load and a refresh only ask for. */
    public sealed interface Deployed {

        SqlDdl.CreateTable table();

        /** A dataset's or a view's, refused where it is there with other columns. {@code sorted}: what it is kept sorted by,
         *  or none. {@code open}: how one that keeps a key's every version tells the current ones, or null. */
        record Rows(SqlDdl.CreateTable table, List<Part> sorted, @Nullable OpenRows open) implements Deployed {
            public Rows {
                sorted = List.copyOf(sorted);
            }
        }

        /** Lite's own. */
        record Own(SqlDdl.CreateTable table) implements Deployed {
        }

        /** Lite's own, of one row that begins at 0: what an ingest's batches take their turns at. */
        record Turns(SqlDdl.CreateTable table) implements Deployed {
        }
    }

    /** A table that a load or a refresh needs: {@code ingest}'s, which a deploy of {@code deployment} makes. */
    public record Needed(Deployed what, String ingest, String deployment) {
    }

    /** The raise that tells that no deploy has made {@code needed}. */
    final String undeployed(Needed needed) {
        return raise(RaiseKind.TABLE_NOT_DEPLOYED, needed.ingest(), told(needed.what().table()), needed.deployment());
    }

    /** {@code table} as a person is told of it. */
    static String told(SqlDdl.CreateTable table) {
        return table.schema() == null ? table.table() : table.schema() + "." + table.table();
    }

    /** The catalog the tables it keeps are in, where that is not its connection's own database; or null. What is in one is
     *  made before a deploy's transaction, each table in a commit of its own, since the catalog takes no table's making beside
     *  another change; a commit that changes any row of a table refuses every other of that table, so each ingest has lite's own
     *  tables to itself; and a table keeps no key there, so an ingest's record says it. */
    public com.legend.sql.NameQuoting.@Nullable Catalog catalog() {
        return null;
    }

    /** The statement that asks {@code number} ahead of a question, whose statement reads the answer as the {@code n}th it
     *  asked ({@link com.legend.sql.SqlFn#ASKED_BEFORE}). Only for tables in a {@link #catalog}, which a statement looks up
     *  one by one as it comes to each: elsewhere one statement reads them all as they are at one moment. */
    public String asking(int n, com.legend.sql.SqlQuery number) {
        throw new IllegalStateException("one statement reads every table as it is at one moment here");
    }

    /** The statement that joins the small files of {@code table}, which a batch has changed, where enough have gathered: sent
     *  once the batch has landed. Null where its database keeps its tables in good order by itself. */
    public @Nullable String joining(SqlDdl.CreateTable table) {
        return null;
    }

    /** Which whitespace a file's texts are read without: what stands before a text's first other character, and what
     *  stands after its last. */
    public record Trim(boolean leading, boolean trailing) {

        /** Neither. */
        public static final Trim NONE = new Trim(false, false);
    }

    /** A delivered file, by its name, and the whitespace its texts are read without. */
    public sealed interface Delivered {

        String name();

        Trim trim();

        /** A CSV file: how it is laid out, and how it writes each date and time column, by the column's name. */
        record Csv(String name, Layout layout, Map<String, Written> dates, Trim trim) implements Delivered {
        }

        /** A Parquet file: its dataset's columns are among its own by their names, in any order, each holding values
         *  of its column's own kind; a column of any other name is not read. Its ingest may say which of a database's
         *  two readers of such files reads it ({@code vectorized}; null where it does not): a database with one reader
         *  has nothing to choose. */
        record Parquet(String name, @Nullable Boolean vectorized, Trim trim) implements Delivered {
        }

        /** A JSON file: one object a line. A member of a column's name is that column's value, in any order, and a
         *  member of any other name is not read. Each value is of its column's kind, or, in a column of numbers or of
         *  booleans, a text that writes one; a date and a time is a text, written as {@code dates} says of its column. */
        record Json(String name, Map<String, Written> dates, Trim trim) implements Delivered {
        }
    }

    /** How a JSON file's lines are read where the database's reader of text reads them: each whole, as one value. A
     *  JSON text holds the character that parts them only where it is no JSON. */
    static final Layout LINES = new Layout('\u0001', null, null, 0, false);

    /** What a JSON file's value is refused for not being, in a column of numbers, of booleans and of texts. */
    static final String NUMBER = "a number the column holds";
    static final String TRUTH = "true or false";
    static final String QUOTED = "a text in quotes";

    /** A number as JSON writes one, the whole of a text. */
    static final String JSON_NUMBER = "^-?(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?$";

    /** What a Parquet file's column holds for a dataset's: what a refusal says, and the types of its that are of the
     *  kind. A file's whole number, floating point number and text are no such values of one another: none is converted
     *  into another's column. */
    enum Held {
        WHOLE("a whole number"),
        FLOATING("a floating point number"),
        DECIMAL("a decimal or a whole number"),
        TRUTH("a boolean"),
        DAY("a date"),
        TIME("a date and time"),
        TEXT("a text");

        final String words;

        Held(String words) {
            this.words = words;
        }

        /** What a file's column holds for {@code c}; a document's is the text of one. */
        static Held of(SqlDdl.Column c) {
            return switch (c.type()) {
                case SqlDdl.ColumnType.Sized s -> TEXT;
                case SqlDdl.ColumnType.Scaled s -> DECIMAL;
                case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                    case BIGINT, INTEGER, SMALLINT, TINYINT -> WHOLE;
                    case FLOAT, DOUBLE, REAL -> FLOATING;
                    case BIT -> TRUTH;
                    case DATE -> DAY;
                    case TIMESTAMP, TIMESTAMP_NS -> TIME;
                    case VARCHAR, JSON -> TEXT;
                    case TIME, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                            throw new IllegalStateException("no dataset has a column of the type " + p.kind());
                };
            };
        }
    }

    /** What a Parquet file's text in a column of documents is refused for not being. */
    static final String DOCUMENT = "a JSON document";

    /** Whether a class over what is landed here is asked as known on a date: not where nothing of it is tried. */
    public boolean readsAtADate() {
        return true;
    }

    /** Why no Parquet file lands on the database, as the end of a sentence that says an ingest's files are such; or null
     *  where its own reader is handed one. */
    public abstract @Nullable String noParquet();

    /** Why no load is done on the database for whoever asks for one, as the end of a sentence that says it keeps no history
     *  there: a load that breaks halfway would leave some of what it did. Null where it leaves nothing. */
    public @Nullable String notWhole() {
        return null;
    }

    /** Whether a file that was sent there for one load is taken away by that load's own text as it ends: on none until its
     *  landing says that it is, so such a file is refused by name there. */
    public boolean takesAway() {
        return false;
    }

    /** Whether a dataset whose rows say the dates they hold for lands on the database. */
    public boolean keepsBusinessDates() {
        return false;
    }

    /** Whether a JSON file lands on the database: on none until its landing says that it does, so an ingest of such
     *  files is refused by name there. */
    public boolean readsJson() {
        return false;
    }

    /** Why the database does not read a file at {@code address} by itself in a load, as the end of a sentence that names
     *  the database; or null where it does. None does until its landing says so. */
    public @Nullable String notRead(String address) {
        return "a load reads no file by its address yet: it is given the file";
    }

    /** Whether a delivery is cleaned as its dataset's preprocessors say where it lands on the database: on none until
     *  its landing says that it is, so a dataset that asks for it is refused by name there. */
    public boolean cleansADelivery() {
        return false;
    }

    /** A space, a tab, a line feed and a carriage return, as a text of the database's own: what a trimmed text is read
     *  without at its ends. A landing that cleans a delivery writes it. */
    String whitespace() {
        throw new IllegalStateException("a landing that cleans no delivery is asked what it trims off a text: "
                + getClass().getSimpleName());
    }

    /** {@code text}, the value of {@code c} in {@code file}, without the whitespace its ingest trims off a text: what is
     *  left of it empty is no value, as an empty cell is none. A column that holds no text, and a file that is not
     *  trimmed, has its value as it is. */
    final String trimmed(SqlDdl.Column c, String text, Delivered file) {
        Trim trim = file.trim();
        boolean holdsText = c.type() instanceof SqlDdl.ColumnType.Sized
                || c.type() instanceof SqlDdl.ColumnType.Plain p && p.kind() == SqlDdl.ColumnType.Kind.VARCHAR;
        if (!holdsText || !trim.leading() && !trim.trailing()) {
            return text;
        }
        String rest = trim.leading() ? "ltrim(" + text + ", " + whitespace() + ")" : text;
        return "NULLIF(" + (trim.trailing() ? "rtrim(" + rest + ", " + whitespace() + ")" : rest) + ", '')";
    }

    /** How a CSV file is laid out: what parts its values; what encloses one, or null where none is enclosed; what a value
     *  in quotes writes before a quote and before itself, or null where it writes the quote twice; how many lines at its
     *  top are no rows; and whether the one such line must be its columns' names in their order. Each character is ASCII's:
     *  one byte to every database. */
    public record Layout(char delimiter, @Nullable Character quote, @Nullable Character escape, int header, boolean named) {
    }

    /** The most lines at a file's top that the database's reader leaves out. */
    public abstract int mostHeaderLines();

    /** Whether the database's reader reads an escape character before a quote inside a value: where not, it reads a
     *  quote written twice alone, and a format that names an escape character is refused. */
    public boolean readsAnEscape() {
        return true;
    }

    /** The current rows among the versions a table keeps: one for each {@code key}, whose {@code closedBy} is
     *  {@code never}. {@code until}: where one says the day it holds up to, a key's current rows are one for each of its
     *  periods, and a batch looks for those that end after a day; or null. */
    public record OpenRows(List<SqlDdl.Column> key, SqlDdl.Column closedBy, long never, SqlDdl.@Nullable Column until) {
        public OpenRows {
            key = List.copyOf(key);
        }
    }

    /** What the rows of a large table lie together by: the values of {@code column}, or, of a time, their {@code day}. */
    public record Part(SqlDdl.Column column, boolean day) {
    }

    /** {@code column}, which holds the {@link #md5} of each row's columns {@code of}. */
    public record Digest(SqlDdl.Column column, List<SqlDdl.Column> of) {
        public Digest {
            of = List.copyOf(of);
        }
    }

    /** The schema of a table whose name says none; null where that is its connection's to say. */
    public abstract @Nullable String defaultSchema();

    /** The most bytes of UTF-8 the database keeps of a name: a longer one is cut, so two can become one. */
    public abstract int longestName();

    /** The query of {@code table}'s columns as the catalog holds them: each one's {@code name}, its {@code type} as
     *  the database writes it, with a mark where the column is of the table's key, and its {@code place} from 1. */
    abstract String columnsOf(SqlDdl.CreateTable table);

    /** The statement that raises where {@code table}'s columns are not {@code made}'s, in name, in type or in being of
     *  its key: {@code made} is a temporary table of the model's own columns. A table is made once, so one whose key the
     *  model has since changed is refused as one whose columns it has changed is. */
    public final RenderedStatement asDeclared(SqlDdl.CreateTable table, SqlDdl.CreateTable made) {
        String name = told(table);
        return dialect.collectingRaises(() -> {
            int past = made.columns().size() + 1;
            StringBuilder sql = new StringBuilder("SELECT CASE min(CASE WHEN t.name IS NULL THEN m.place WHEN m.name IS NULL"
                    + " THEN ").append(past).append(" END)");
            for (int i = 1; i < past; i++) {
                SqlDdl.Column c = made.columns().get(i - 1);
                sql.append(" WHEN ").append(i).append(" THEN ").append(raise(RaiseKind.TABLE_NOT_AS_DECLARED, name, c.name(),
                        dialect.ddlType(c.type()) + (c.primaryKey() ? " in its key" : "")));
            }
            return new RenderedStatement(sql.append(" WHEN ").append(past).append(" THEN ")
                    .append(raise(RaiseKind.TABLE_NOT_AS_DECLARED, name)).append(" ELSE NULL END FROM (")
                    .append(columnsOf(made)).append(") m FULL JOIN (").append(columnsOf(table))
                    .append(") t ON m.name = t.name AND m.type = t.type").toString(), List.of());
        });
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

    /** The type of {@code c} as its table's making writes it. */
    public final String typeOf(SqlDdl.Column c) {
        return dialect.ddlType(c.type());
    }

    final String literal(String text) {
        return dialect.stringLit(text);
    }

    final String name(SqlDdl.Column c) {
        return dialect.delimited(c.name());
    }

    /** How a file writes a column's dates or times, said in {@code words}: by {@code format}, or as ISO 8601 has them
     *  where that is null, a time with the digits of a second its column keeps. A time is {@code zone}'s, or UTC where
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
    private static final String ISO_OFFSET = "(Z|[+-](0[0-9]|1[0-4])(:?[0-5][0-9])?)?";

    /** {@code c}'s value from its {@code text} in {@code file}, where the database's own reader would take a text the file
     *  should not hold: a date, a time, and a text longer than its column, which one keeps whole and another cuts. Null for
     *  any other column: its reader converts it, or refuses it. */
    final @Nullable String fromText(SqlDdl.Column c, String text, Delivered.Csv file) {
        return switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> either(text + " IS NULL OR length(" + text + ") <= " + s.size(), text, c, file,
                    RaiseKind.FILE_TEXT_TOO_LONG, String.valueOf(s.size()));
            case SqlDdl.ColumnType.Scaled s -> null;
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case DATE, TIMESTAMP, TIMESTAMP_NS -> dated(c, text, file);
                case BIGINT, INTEGER, SMALLINT, TINYINT, FLOAT, DOUBLE, REAL, BIT, TIME, TIMESTAMP_FINEST,
                        JSON, VARCHAR, OTHER, DISTINCT, ARRAY, OBJECT -> null;
            };
        };
    }

    /** A time of day as ISO 8601 writes it, of no more digits of a second than a column keeps but for zeros. */
    private String isoTime() {
        return "[ T]([01][0-9]|2[0-3]):[0-5][0-9](:[0-5][0-9]([.][0-9]{1," + dialect.timestampColumnDigits() + "}0*)?)?";
    }

    /** A date's or a time's value where its text is exactly as the file writes one. A database's own conversion takes many
     *  more, and each its own way, so the text is asked first: against ISO's pattern, or, where the file has a format of
     *  its own, against the value written back by it. */
    final String dated(SqlDdl.Column c, String text, Delivered.Csv file) {
        return dated(c, text, file, Objects.requireNonNull(file.dates().get(c.name())));
    }

    /** {@link #dated(SqlDdl.Column, String, Delivered.Csv)}, of any file that writes a date or a time as a text, as
     *  {@code written} says. */
    final String dated(SqlDdl.Column c, String text, Delivered file, Written written) {
        boolean day = c.type() instanceof SqlDdl.ColumnType.Plain p && p.kind() == SqlDdl.ColumnType.Kind.DATE;
        String zone = written.zone();
        String asWritten;
        String value;
        if (written.format() == null) {
            asWritten = matches(text, "^" + ISO_DAY + (day ? "" : "(" + isoTime() + (zone == null ? ISO_OFFSET : "")
                    + ")?") + "$");
            value = iso(text, day, zone == null);
        } else {
            String read = read(text, written.format());
            String back = write(read, written.format());
            // a month's name, or the half of the day, in capitals or not
            boolean named = written.format().stream().anyMatch(f -> f.part() == DateFmt.Part.MONTH_ABBREV
                    || f.part() == DateFmt.Part.MONTH_NAME || f.part() == DateFmt.Part.AMPM);
            asWritten = named ? inAnyCase(text, back) : back + " = " + text;
            value = day ? "CAST(" + read + " AS DATE)" : read;
        }
        if (zone != null) {
            value = inUtc(value, literal(zone));
        }
        String within = day ? value + " BETWEEN DATE '0001-01-01' AND DATE '9999-12-31'" : holdsTime(c, value);
        return either("CASE WHEN " + text + " IS NULL THEN true WHEN " + asWritten + " THEN " + within + " ELSE false END",
                value, c, file, RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, written.words());
    }

    /** Whether {@code c}, a column of times, keeps the time {@code value} as it is: one of the years every database keeps. */
    String holdsTime(SqlDdl.Column c, String value) {
        return value + " BETWEEN " + time("0001-01-01 00:00:00") + " AND " + time("9999-12-31 23:59:59."
                + "9".repeat(dialect.timestampColumnDigits()));
    }

    /** The digits of a second that {@code c}, a column of times, keeps. */
    public int secondDigits(SqlDdl.Column c) {
        return dialect.timestampColumnDigits();
    }

    /** What a refusal of a time says beside how one is written or kept, where {@code c}, a column of times, keeps fewer years than
     *  1 to 9999. */
    public String yearsKept(SqlDdl.Column c) {
        return "";
    }

    /** Whether its tables keep some times finer than others. */
    public boolean keepsFinerTimes() {
        return false;
    }

    /** {@code table}, as the model declares it, each column of the type this landing's tables keep it in. {@code finest}:
     *  its columns written {@code Timestamp}, but those that say when a row holds; where a database keeps some times finer
     *  than others, those are. */
    public SqlDdl.CreateTable keeping(SqlDdl.CreateTable table, java.util.Set<String> finest) {
        return table;
    }

    /** A JSON file's member as {@code c}'s value: no value where its object has it not, or has it as {@code null}
     *  ({@code none}), refused where the column must have one; {@code value} where it is of its column's kind
     *  ({@code holds}); and else refused, by the file's name and the column's: a value of one kind is none of another. */
    final String member(SqlDdl.Column c, Delivered.Json file, String none, String holds, String value) {
        return member(c, file, none, holds, value, null, null);
    }

    /** {@link #member(SqlDdl.Column, Delivered.Json, String, String, String)}, and {@code written} where the member is a
     *  text that writes a value its column holds ({@code inQuotes}): a number in quotes is that number, held to its
     *  column as one out of them is. Asked last, so of no member that is of its column's kind. */
    final String member(SqlDdl.Column c, Delivered.Json file, String none, String holds, String value,
            @Nullable String inQuotes, @Nullable String written) {
        String raise = switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> otherwise(c, file, QUOTED);
            case SqlDdl.ColumnType.Scaled s -> otherwise(c, file, NUMBER);
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case VARCHAR -> otherwise(c, file, QUOTED);
                case FLOAT, DOUBLE, REAL -> otherwise(c, file, NUMBER);
                case BIT -> otherwise(c, file, TRUTH);
                case DATE, TIMESTAMP, TIMESTAMP_NS -> otherwise(c, file, Objects.requireNonNull(file.dates().get(c.name())).words());
                case BIGINT, INTEGER, SMALLINT, TINYINT -> raise(RaiseKind.FILE_NUMBER_NOT_WHOLE, file.name(), c.name());
                // a document is a value of any kind
                case JSON -> otherwise(c, file, DOCUMENT);
                case TIME, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("no dataset has a column of the type " + p.kind());
            };
        };
        // a database's own words for a value that is missing may name neither the file nor the column
        String missing = c.primaryKey() || c.notNull() ? typed(raise(RaiseKind.FILE_VALUE_MISSING, file.name(), c.name()), c)
                : "NULL";
        return "CASE WHEN " + none + " THEN " + missing + " WHEN " + holds + " THEN " + value + (inQuotes == null ? ""
                : " WHEN " + inQuotes + " THEN " + written) + " ELSE " + typed(raise, c) + " END";
    }

    private String otherwise(SqlDdl.Column c, Delivered.Json file, String words) {
        return raise(RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, file.name(), c.name(), words);
    }

    /** {@code text}, a JSON file's text, as the value of {@code c}, a column of texts, of dates or of times: a text
     *  without what its ingest trims off one and no longer than its column, a date or a time written as ISO 8601 has
     *  them. */
    final String ofText(SqlDdl.Column c, String text, Delivered.Json file) {
        String rest = trimmed(c, text, file);
        return switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> either(rest + " IS NULL OR length(" + rest + ") <= " + s.size(), rest, c, file,
                    RaiseKind.FILE_TEXT_TOO_LONG, String.valueOf(s.size()));
            case SqlDdl.ColumnType.Scaled s -> throw new IllegalStateException("a decimal is no text: " + c.name());
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case VARCHAR -> rest;
                case DATE, TIMESTAMP, TIMESTAMP_NS -> dated(c, text, file, Objects.requireNonNull(file.dates().get(c.name())));
                case BIGINT, INTEGER, SMALLINT, TINYINT, FLOAT, DOUBLE, REAL, BIT, JSON, TIME, TIMESTAMP_FINEST,
                        OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("a column of the type " + p.kind() + " holds no text: " + c.name());
            };
        };
    }

    /** Whether a JSON file's member in {@code c} is a text: a text column's, a date's and a time's. */
    static boolean writtenAsText(SqlDdl.Column c) {
        return c.type() instanceof SqlDdl.ColumnType.Sized || c.type() instanceof SqlDdl.ColumnType.Plain p
                && (p.kind() == SqlDdl.ColumnType.Kind.VARCHAR || p.kind() == SqlDdl.ColumnType.Kind.DATE
                        || p.kind() == SqlDdl.ColumnType.Kind.TIMESTAMP || p.kind() == SqlDdl.ColumnType.Kind.TIMESTAMP_NS);
    }

    /** The time {@code written}, of no zone, as a column of times holds one. */
    String time(String written) {
        return "TIMESTAMP '" + written + "'";
    }

    /** {@code a} and {@code b} are the same but for capitals. */
    String inAnyCase(String a, String b) {
        return "lower(" + a + ") = lower(" + b + ")";
    }

    /** The MD5 of a row's {@code columns}, the same on every database and in whatever order the model has them: of one
     *  line of CSV, the columns by name, a null as nothing, each text in quotes, and each number with a fraction in the
     *  seventeen digits that tell it from any other. */
    final String md5(List<SqlDdl.Column> columns) {
        return md5(line(columns.stream().sorted(Comparator.comparing(SqlDdl.Column::name)).map(c -> switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> quoted(c);
            case SqlDdl.ColumnType.Scaled s -> asText(c);
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case VARCHAR -> quoted(c);
                case FLOAT, DOUBLE, REAL -> digits(name(c));
                case BIGINT, INTEGER, SMALLINT, TINYINT, BIT, DATE, TIMESTAMP, TIMESTAMP_NS, JSON -> asText(c);
                case TIME, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("no dataset has a column of the type " + p.kind());
            };
        }).toList()));
    }

    /** The MD5 of {@code text}, in lower-case hexadecimal. */
    String md5(String text) {
        return "md5(" + text + ")";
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

    /** {@code value} where {@code holds}, else the refusal by {@code kind} of what {@code file} holds in {@code c}. */
    final String either(String holds, String value, SqlDdl.Column c, Delivered file, RaiseKind kind, String... facts) {
        return either(holds, value, c, raise(kind, Stream.concat(Stream.of(file.name(), c.name()), Arrays.stream(facts))
                .toArray(String[]::new)));
    }

    /** {@code value} where {@code holds}, else {@code raise}, typed as {@code c} is. */
    final String either(String holds, String value, SqlDdl.Column c, String raise) {
        return "CASE WHEN " + holds + " THEN " + value + " ELSE " + typed(raise, c) + " END";
    }

    /** A value of {@code view}'s function's rows, named as {@code c} is, as {@code c} keeps it. One its column would
     *  change is refused as the view's, as a file's value is that its column does not hold: the column's type is the
     *  plan's word for what the database computes, which the database may not keep to. A document is kept as it is
     *  written. */
    final String keptAs(SqlDdl.Column c, String view) {
        String type = dialect.ddlType(c.type());
        String kept = "CAST(" + name(c) + " AS " + type + ")";
        boolean document = c.type() instanceof SqlDdl.ColumnType.Plain p && p.kind() == SqlDdl.ColumnType.Kind.JSON;
        return document ? kept : either(keeps(kept, c), kept, c, raise(RaiseKind.VIEW_VALUE_CHANGED, view, c.name(),
                type + yearsKept(c)));
    }

    /** Whether {@code kept}, the value named as {@code c} is as its column's type has it, is that value as it was. */
    String keeps(String kept, SqlDdl.Column c) {
        return kept + " IS NOT DISTINCT FROM " + name(c);
    }

    /** {@code raise} where a value of {@code c}'s type is wanted. */
    String typed(String raise, SqlDdl.Column c) {
        return "CAST(" + raise + " AS " + dialect.ddlType(c.type()) + ")";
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
}
