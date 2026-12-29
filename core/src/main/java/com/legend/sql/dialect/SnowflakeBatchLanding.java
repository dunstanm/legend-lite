// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.DateFmt;
import com.legend.sql.NameQuoting;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlType;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Snowflake's {@link BatchLanding}: each file is sent to a stage of the session's own, and one {@code COPY} reads it from
 *  there, checks each of its values and writes it. A {@code COPY} takes only some functions, and no query but over its
 *  file: what a value's checks are written with. */
class SnowflakeBatchLanding extends LandingInOneText {

    private static final String DIGITS = "\"lite_digits\"";

    private static final String MAKE_DIGITS = "CREATE OR REPLACE TEMPORARY FUNCTION " + DIGITS + "(X DOUBLE) RETURNS VARCHAR"
            + " LANGUAGE JAVASCRIPT STRICT IMMUTABLE AS $$ " + DIGITS_IN_JAVASCRIPT + " $$; ";

    SnowflakeBatchLanding() {
        super(new Snowflake() {
            /** A batch's number is a variable of its text ({@link LandingInOneText#NUMBER}). */
            @Override
            protected SqlWriter placeholder(SqlWriter writer, SqlExpr.PlanParam p) {
                return writer.append(":" + p.name());
            }
        });
    }

    @Override
    public String defaultSchema() {
        return SCHEMA;
    }

    /** The schema of a table whose name says none. */
    static final String SCHEMA = "PUBLIC";

    @Override
    public boolean readsIntoATable() {
        return true;
    }

    @Override
    public boolean countsBefore() {
        return false;
    }

    @Override
    public boolean changesATableAtOnce() {
        return false;
    }

    @Override
    public boolean keepsBusinessDates() {
        return true;
    }

    @Override
    public boolean landsViews() {
        return true;
    }

    /** {@inheritDoc} None: its text names the batch's number as no column can be named. */
    @Override
    public boolean namesItsOwn(String column) {
        return false;
    }

    /** {@inheritDoc} It refuses a name of more characters. */
    @Override
    public int longestName() {
        return 255;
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
    public boolean takesAway() {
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
        return "' \\t\\n\\r'";
    }

    /** The session's name for a Parquet file's format, where a format is asked for by a name. */
    private static final String PARQUET_NAMED = "\"lite_parquet\"";

    /** How a Parquet file is read: a time by what its file says it is, not as the number it is kept as; bytes its file
     *  does not say are a text as bytes, never taken for one; and by the reader its ingest names, where it names one. */
    private static String parquet(Delivered.Parquet file) {
        return "TYPE = PARQUET USE_LOGICAL_TYPE = TRUE BINARY_AS_TEXT = FALSE" + (file.vectorized() == null ? ""
                : " USE_VECTORIZED_SCANNER = " + (file.vectorized() ? "TRUE" : "FALSE"));
    }

    /** The stage each table has of its own, by the name of its table and of that one's schema. */
    private static final String STAGE_OF_A_TABLE = "@((\"[^\"]*\"|[^\"./]+)\\.)*%.*";

    /** {@inheritDoc} A path on a stage, which somebody with the rights made once and granted, or an address of S3's, of
     *  which the session reads a public one alone; and a file's, no folder's. */
    @Override
    public @Nullable String notRead(String address) {
        String named = "a file is named by its path on a stage (@LANDING/2026-12-22/fills.csv) or by a public address of S3's"
                + " (s3://bucket/2026-12-22/fills.csv)";
        return address.matches(STAGE_OF_A_TABLE) ? "a table's own stage is read into that table alone: " + named
                : address.matches("(@|s3://)[^/]+/(.*/)?[^/]+") ? null : named;
    }

    /** {@inheritDoc} A table that is there describes itself, and a schema that is there is entered: the session is in it after
     *  this. */
    @Override
    public String whereMissing(SqlDdl what) {
        if (what instanceof SqlDdl.CreateSchema s) {
            String name = dialect.storedName(s.schema(), s.quoted());
            return unless("USE SCHEMA " + name, "CREATE SCHEMA IF NOT EXISTS " + name + "; USE SCHEMA " + name + "; ");
        }
        return laid((SqlDdl.CreateTable) what, "");
    }

    /** The statement that describes {@code table}, one a load keeps: it fails where the table is not there. */
    String describes(SqlDdl.CreateTable table) {
        return described(table);
    }

    /** {@code table}, one a load keeps, described, or, where it is missing, {@code otherwise} done. */
    String described(SqlDdl.CreateTable table, String otherwise) {
        return unless(describes(table), otherwise);
    }

    /** The statement that makes {@code table}, one a load keeps, laid as {@code sorted} says, a clause of its making. */
    String making(SqlDdl.CreateTable table, String sorted) {
        return statement(dialect.render(table)) + sorted + "; ";
    }

    private String described(SqlDdl.CreateTable table) {
        return "DESC TABLE " + named(table);
    }

    /** {@code making}, where {@code there} fails: it asks for what is made, which is not there yet. */
    private static String unless(String there, String making) {
        return "BEGIN " + there + "; EXCEPTION WHEN OTHER THEN " + making + "END; ";
    }

    /** Lite's own folder in the storage that each user has and nobody else reads. */
    private static final String OWN_FOLDER = "legend-lite";

    /** The most bytes that one value may have. A request with one more is not refused: it runs until its time is up. */
    private static final long LONGEST_TEXT = 134_217_728;

    /** The fewest that a value is written as a file with: of fewer it says that it wrote them, and there is no file. */
    private static final int SHORTEST_TEXT = 2;

    @Override
    public @Nullable String notPut(long size) {
        return size > LONGEST_TEXT ? "has " + size + " bytes, and Snowflake takes " + LONGEST_TEXT + " (128 MB) at most as a text"
                : size < SHORTEST_TEXT ? "has " + size + (size == 1 ? " byte" : " bytes") + ", and Snowflake writes no file of"
                        + " a text of fewer than " + SHORTEST_TEXT : null;
    }

    /** {@inheritDoc} Written with nothing put before it, in it or after it; and called nearly as its person calls it, since
     *  the server's own refusals name it. */
    @Override
    public Put put(String folder, String named) {
        String its = "@~/" + OWN_FOLDER + "/" + folder + "/";
        String at = its + named.substring(named.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9 ._()-]", "_");
        return new Put(new HostOperation.Location.Url(at), "COPY INTO " + literal(at) + " FROM (SELECT ?)"
                + " FILE_FORMAT = (TYPE = CSV COMPRESSION = NONE FIELD_DELIMITER = NONE RECORD_DELIMITER = NONE ESCAPE = NONE"
                + " ESCAPE_UNENCLOSED_FIELD = NONE FIELD_OPTIONALLY_ENCLOSED_BY = NONE NULL_IF = () EMPTY_FIELD_AS_NULL ="
                + " FALSE) SINGLE = TRUE OVERWRITE = TRUE MAX_FILE_SIZE = 1073741824", "REMOVE " + literal(its));
    }

    /** What earlier loads left in lite's own folder, taken away once it is a day old: a page that is closed as it sends a
     *  file takes nothing away. What else its user keeps in that storage is not listed. */
    private String cleared() {
        return "BEGIN LIST " + literal("@~/" + OWN_FOLDER + "/") + "; LET old CURSOR FOR SELECT \"name\" AS name FROM TABLE("
                + "RESULT_SCAN(LAST_QUERY_ID())) WHERE TO_TIMESTAMP_TZ(\"last_modified\", 'DY, DD MON YYYY HH24:MI:SS TZD') <"
                + " DATEADD(DAY, -1, CURRENT_TIMESTAMP()); FOR f IN old DO LET away VARCHAR := " + literal("REMOVE '@~/")
                + " || REPLACE(f.name, " + literal("'") + ", " + literal("\\'") + ") || " + literal("'")
                + "; EXECUTE IMMEDIATE :away; END FOR; EXCEPTION WHEN OTHER THEN NULL; END";
    }

    @Override
    public List<RenderedStatement> enters(@Nullable Needed in, List<Sent> files) {
        String made = files.stream().map(Sent::file).filter(Delivered.Parquet.class::isInstance).findFirst().map(f ->
                "CREATE OR REPLACE TEMPORARY FILE FORMAT " + PARQUET_NAMED + " " + parquet((Delivered.Parquet) f) + "; ")
                .orElse("") + files.stream().map(this::made).collect(Collectors.joining());
        RenderedStatement enters = dialect.collectingRaises(() -> new RenderedStatement("BEGIN " + (in == null ? usesTheDefault()
                : unless(uses(in.what().table()), "SELECT " + undeployed(in) + "; ")) + made + "END", List.of()));
        return files.stream().anyMatch(f -> f.at() != null && f.at().url().startsWith("@~/" + OWN_FOLDER + "/"))
                ? List.of(new RenderedStatement(cleared(), List.of()), enters) : List.of(enters);
    }

    private String usesTheDefault() {
        return "USE SCHEMA " + dialect.storedName(defaultSchema(), true) + "; ";
    }

    private String uses(SqlDdl.CreateTable table) {
        return "USE SCHEMA " + dialect.storedName(Objects.requireNonNull(table.schema()), table.quoting().schema());
    }

    /** {@inheritDoc} A table whose name says no schema is made where the session is. */
    @Override
    public List<RenderedStatement> making(List<SqlDdl.CreateSchema> schemas, List<Deployed> tables) {
        String in = tables.stream().anyMatch(t -> t.table().schema() == null) ? usesTheDefault() : "";
        RenderedStatement asked = dialect.collectingRaises(() -> new RenderedStatement("BEGIN " + in + tables.stream().filter(
                Deployed.Rows.class::isInstance).map(t -> described(t.table(), asDescribed(t.table())) + asDeclared(t.table()))
                .collect(Collectors.joining()) + "END", List.of()));
        RenderedStatement made = dialect.collectingRaises(() -> new RenderedStatement("BEGIN " + schemas.stream().map(
                this::whereMissing).collect(Collectors.joining()) + in + tables.stream().map(t -> switch (t) {
                    case Deployed.Rows r -> laid(r.table(), clustered(r.sorted()));
                    case Deployed.Own o -> laid(o.table(), "");
                    case Deployed.Turns turns -> unless(described(turns.table()), made(statement(dialect.render(turns.table()))
                            + " AS SELECT 0"));
                }).collect(Collectors.joining()) + "END", List.of()));
        return List.of(asked, made);
    }

    /** {@inheritDoc} A block answers one row. */
    @Override
    public boolean answersAMaking() {
        return true;
    }

    private String laid(SqlDdl.CreateTable table, String sorted) {
        return described(table, making(table, sorted));
    }

    private String clustered(List<Part> sorted) {
        return sorted.isEmpty() ? "" : " CLUSTER BY (" + sorted.stream().map(p -> {
            String column = dialect.ddlIdentifier(p.column().name(), p.column().declaredQuoted());
            return p.day() ? "CAST(" + column + " AS DATE)" : column;
        }).collect(Collectors.joining(", ")) + ")";
    }

    /** The statement whose rows are what describing {@code table} would answer, were it there as its model declares it. */
    private String asDescribed(SqlDdl.CreateTable table) {
        return "SELECT column1 AS \"name\", column2 AS \"type\", column3 AS \"primary key\" FROM VALUES " + table.columns().stream()
                .map(c -> "(" + literal(held(c)) + ", " + literal(described(c.type())) + ", '" + (c.primaryKey() ? "Y" : "N")
                        + "')").collect(Collectors.joining(", ")) + "; ";
    }

    /** {@code table}, just described, asked for its model's columns. */
    private String asDeclared(SqlDdl.CreateTable table) {
        return asDeclared(table, new SqlDdl.CreateTable(null, table.table(), NameQuoting.BARE, table.columns(), true)).sql()
                + "; ";
    }

    /** {@code needed}'s table described, the batch refused where it is not there or has another's columns. */
    private String there(Needed needed) {
        SqlDdl.CreateTable table = needed.what().table();
        String refused = "SELECT " + undeployed(needed) + "; ";
        return switch (needed.what()) {
            case Deployed.Rows r -> described(table, refused) + asDeclared(table);
            case Deployed.Own o -> described(table, refused);
            case Deployed.Turns t -> unless(described(table), refused);
        };
    }

    /** What the session makes for {@code sent}, by its name there: the stage its bytes are sent to; or, for a file that is
     *  read where it is, a stage over its folder where its address names none, and the format its header is asked in, which
     *  a question of a stage takes by a name alone. */
    private String made(Sent sent) {
        HostOperation.Location.Url at = sent.at();
        if (at == null) {
            return "CREATE TEMPORARY STAGE " + stage(sent) + " FILE_FORMAT = (" + format(sent, 0) + "); ";
        }
        return (onAStage(at) ? "" : "CREATE TEMPORARY STAGE " + stage(sent) + " URL = " + literal(at.url().substring(0,
                nameAt(at))) + "; ") + (sent.file() instanceof Delivered.Csv csv && csv.layout().named()
                        ? "CREATE TEMPORARY FILE FORMAT " + stage(sent) + " " + format(sent, 0) + "; " : "");
    }

    private static boolean onAStage(HostOperation.Location.Url at) {
        return at.url().startsWith("@");
    }

    /** Where the file's own name begins in its address. */
    private static int nameAt(HostOperation.Location.Url at) {
        return at.url().lastIndexOf('/') + 1;
    }

    /** {@inheritDoc} A file that is read where it is lies in a stage's folder. */
    @Override
    public String place(Sent file) {
        HostOperation.Location.Url at = file.at();
        return at == null ? "@" + stage(file) : onAStage(at) ? at.url().substring(0, nameAt(at)) : "@" + stage(file) + "/";
    }

    private String stage(Sent file) {
        return dialect.storedName(file.as(), false);
    }

    /** The name in its {@link #place} of a file that is read where it is. A path is to the database the start of a name, so
     *  that {@code trades.csv} is {@code trades.csv_old} too: every read of the file says which it is, by this or by its
     *  checksum. */
    private static String name(HostOperation.Location.Url at) {
        return at.url().substring(nameAt(at));
    }

    /** How the file is written, its first {@code header} lines left out: an empty cell is an empty text, so that a value
     *  its line does not have is told from it, as NULL. */
    private String format(Sent sent, int header) {
        // what lite sends is sent in parts of its own, each deflated; what another sent for it, as the bytes it has read
        String compressed = " COMPRESSION = " + (sent.at() == null ? "DEFLATE" : sent.own() ? "NONE" : "AUTO");
        if (sent.file() instanceof Delivered.Parquet parquet) {
            return parquet(parquet);
        }
        if (sent.file() instanceof Delivered.Json) {
            return "TYPE = JSON" + compressed;
        }
        Layout layout = ((Delivered.Csv) sent.file()).layout();
        return "TYPE = CSV" + compressed + " FIELD_DELIMITER = " + literal(String.valueOf(layout.delimiter()))
                + " FIELD_OPTIONALLY_ENCLOSED_BY = " + (layout.quote() == null ? "NONE" : literal(String.valueOf(
                        layout.quote()))) + (layout.escape() == null ? "" : " ESCAPE = " + literal(String.valueOf(
                                layout.escape()))) + " ESCAPE_UNENCLOSED_FIELD = NONE"
                + " EMPTY_FIELD_AS_NULL = FALSE NULL_IF = () SKIP_BLANK_LINES = FALSE SKIP_HEADER = " + header;
    }

    /** {@inheritDoc} Whatever in it fails, its one handler undoes the transaction and lets the refusal through. */
    @Override
    public RenderedStatement whole(Batch batch) {
        List<Sent> found = batch.before().stream().filter(Act.Found.class::isInstance).map(f -> ((Act.Found) f).sent()).toList();
        String gone = found.stream().filter(Sent::own).map(this::gone).collect(Collectors.joining());
        return dialect.collectingRaises(() -> new RenderedStatement("DECLARE n INTEGER; " + batch.held().stream().map(h ->
                h.as().name() + (h.as().type() instanceof TypeFact.Typed t && t.type() == SqlType.Scalar.TIMESTAMP
                        ? " TIMESTAMP_NTZ; " : " INTEGER; ")).collect(Collectors.joining()) + found.stream().map(s -> s.checksum().name()
                        + " VARCHAR; ").collect(Collectors.joining()) + "answer RESULTSET; BEGIN "
                + acts(batch.before())
                + "BEGIN TRANSACTION; "
                + dialect.render(batch.turn()) + " " + batch.held().stream().map(this::held).collect(
                        Collectors.joining())
                + "n := (" + dialect.renderInline(batch.number()) + "); "
                + acts(batch.asked())
                + "IF (n IS NOT NULL) THEN " + acts(batch.landed()) + "COMMIT; ELSE ROLLBACK; END IF; " + gone
                + "answer := (" + dialect.renderInline(batch.answer()) + "); RETURN TABLE(answer);"
                + " EXCEPTION WHEN OTHER THEN ROLLBACK; " + gone + "RAISE; END", List.of()));
    }

    /** {@code sent} taken away: it, and no other whose name begins as its own does. Where the session may not delete there
     *  it stays, and what was landed stands. */
    private String gone(Sent sent) {
        String name = name(Objects.requireNonNull(sent.at()));
        return "BEGIN REMOVE " + literal(place(sent) + name) + " PATTERN = " + literal(".*" + name.replaceAll("[^A-Za-z0-9_-]",
                ".")) + "; EXCEPTION WHEN OTHER THEN NULL; END; ";
    }

    private String held(Act.Held h) {
        String reads = h.as().name() + " := (" + dialect.renderInline(h.read()) + "); ";
        return h.where() == null ? reads : "IF (" + h.where().name() + " = 1) THEN " + reads + "ELSE " + h.as().name()
                + " := 0; END IF; ";
    }

    /** {@code making} a table, where another deploy may be making it too: that one's is as good, and the server
     *  tells of it by an error (90015, "already exists, statement succeeded"). */
    static String made(String making) {
        return "BEGIN " + making + "; EXCEPTION WHEN OTHER THEN IF (SQLCODE <> 90015) THEN RAISE; END IF; END; ";
    }

    private String acts(List<Act> acts) {
        return acts.stream().map(this::act).collect(Collectors.joining());
    }

    private String act(Act act) {
        return switch (act) {
            case Act.Zones z -> z.zones().stream().map(this::known).collect(Collectors.joining());
            case Act.Found f -> found(f.sent());
            case Act.Header h -> header(h.sent());
            case Act.Staged s -> staged(s);
            case Act.Copied c -> copy(c.sent(), named(c.table()), c.sent().columns(), c.beside());
            case Act.There t -> there(t.needed());
            case Act.Own o -> dialect.render(o.table()) + " ";
            case Act.Changed c -> dialect.render(c.rows()) + " ";
            case Act.Asked a -> dialect.renderInline(a.query()) + "; ";
            case Act.Held h -> throw new IllegalStateException("what a batch holds is read as its turn begins");
            case Act.Waiting w -> waiting(w);
            case Act.Computed c -> computed(c);
        };
    }

    /** The table a view's rows wait in, with its digest's column, which is worked out as the rows are put there. */
    private String waiting(Act.Waiting w) {
        Digest compared = w.digest();
        return (compared != null && md5(compared.of()).contains(DIGITS) ? MAKE_DIGITS : "") + dialect.render(
                compared == null ? w.staged() : w.staged().with(new SqlDdl.Column(compared.column().name(), true,
                        compared.column().type(), false, false))) + " ";
    }

    /** {@inheritDoc} And one its column holds: every size of whole number is the same column there, which keeps one
     *  of any. */
    @Override
    String keeps(String kept, SqlDdl.Column c) {
        String same = super.keeps(kept, c);
        if (!(c.type() instanceof SqlDdl.ColumnType.Plain p)) {
            return same;
        }
        return switch (p.kind()) {
            case BIGINT -> same + inSize(kept, Long.MIN_VALUE, Long.MAX_VALUE);
            case INTEGER -> same + inSize(kept, Integer.MIN_VALUE, Integer.MAX_VALUE);
            case SMALLINT -> same + inSize(kept, Short.MIN_VALUE, Short.MAX_VALUE);
            case TINYINT -> same + inSize(kept, Byte.MIN_VALUE, Byte.MAX_VALUE);
            case VARCHAR, FLOAT, DOUBLE, REAL, BIT, DATE, TIMESTAMP, JSON, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, OTHER,
                    DISTINCT, ARRAY, OBJECT -> same;
        };
    }

    private static String inSize(String number, long least, long most) {
        return " AND (" + number + " IS NULL OR " + number + " BETWEEN " + least + " AND " + most + ")";
    }

    /** A view's rows, each column by its place in its function's statement. */
    private String computed(Act.Computed c) {
        List<String> into = new ArrayList<>(c.columns().stream().map(col -> dialect.ddlIdentifier(col.name(),
                col.declaredQuoted())).toList());
        String rows = "SELECT " + c.columns().stream().map(col -> keptAs(col, c.view()) + " AS " + name(col)).collect(
                Collectors.joining(", ")) + " FROM (" + dialect.renderInline(c.rows()) + ") AS f (" + c.columns().stream()
                        .map(this::name).collect(Collectors.joining(", ")) + ")";
        List<String> more = new ArrayList<>();
        Digest compared = c.digest();
        if (compared != null) {
            into.add(name(compared.column()));
            more.add(md5(compared.of()));
        }
        for (SqlSelect.Projection b : c.beside()) {
            into.add(dialect.ddlIdentifier(Objects.requireNonNull(b.outputName()), false));
            more.add(dialect.newWriter().expr(b.expr(), 0).text());
        }
        return "INSERT INTO " + named(c.into()) + " (" + String.join(", ", into) + ") " + (more.isEmpty() ? rows
                : "SELECT r.*, " + String.join(", ", more) + " FROM (" + rows + ") r") + "; ";
    }

    /** A statement's text as it is written, without its end. */
    static String statement(String text) {
        return text.substring(0, text.length() - 1);
    }

    /** It has no list to ask: a conversion by a zone it has not is refused. */
    private String known(String zone) {
        return "BEGIN SELECT CONVERT_TIMEZONE(" + literal(zone) + ", 'UTC', TIMESTAMP '2000-01-01 00:00:00'); EXCEPTION WHEN"
                + " OTHER THEN SELECT " + raise(RaiseKind.TIME_ZONE_NOT_KNOWN, zone) + "; END; ";
    }

    /** The types its reader finds a Parquet file's column of this kind to have, as a pattern. */
    private static String types(Held held) {
        return switch (held) {
            case WHOLE -> "NUMBER\\([0-9]+, 0\\)";
            case FLOATING -> "REAL";
            case DECIMAL -> "NUMBER\\([0-9]+, [0-9]+\\)";
            case TRUTH -> "BOOLEAN";
            case DAY -> "DATE";
            case TIME -> "TIMESTAMP_(NTZ|LTZ|TZ)";
            case TEXT -> "TEXT";
        };
    }

    /** The files at {@code sent}'s address listed: it, and any other whose name begins as its own does. */
    private String listed(Sent sent) {
        return "LIST " + literal(place(sent) + name(Objects.requireNonNull(sent.at()))) + "; ";
    }

    /** The checksum of the one file at {@code sent}'s address, of those {@link #listed} just before: where it is there, its
     *  name is the shortest of them, and has nothing before it where it lies at the root of the user's own stage. */
    private String itsChecksum(Sent sent) {
        String name = name(Objects.requireNonNull(sent.at()));
        return "(SELECT \"md5\" FROM TABLE(RESULT_SCAN(LAST_QUERY_ID())) WHERE \"name\" = " + literal(name)
                + " OR ENDSWITH(\"name\", " + literal("/" + name) + ") ORDER BY LENGTH(\"name\") LIMIT 1)";
    }

    private String found(Sent sent) {
        String held = sent.checksum().name();
        return listed(sent) + held + " := " + itsChecksum(sent) + "; SELECT CASE WHEN :" + held + " IS NULL THEN "
                + raise(RaiseKind.FILE_NOT_THERE, sent.file().name()) + " END; ";
    }

    /** {@code sent}, its rows read, refused where another file is at its address by now, which may have no rows. */
    private String stillFound(Sent sent) {
        return listed(sent) + "SELECT CASE WHEN " + itsChecksum(sent) + " IS DISTINCT FROM :" + sent.checksum().name()
                + " THEN " + raise(RaiseKind.FILE_REPLACED, sent.file().name()) + " END; ";
    }

    /** A CSV file's first line is its columns' names in their order: one sent in parts has its header in each. A
     *  Parquet file has its dataset's columns by their names, in any order, each of what its column holds. */
    private String header(Sent sent) {
        HostOperation.Location.Url at = sent.at();
        if (sent.file() instanceof Delivered.Parquet) {
            StringBuilder check = new StringBuilder("SELECT CASE");
            for (SqlDdl.Column c : sent.columns()) {
                Held held = Held.of(c);
                check.append(" WHEN COUNT(CASE WHEN COLUMN_NAME = ").append(literal(c.name())).append(" AND REGEXP_LIKE(TYPE, ")
                        .append(literal(types(held))).append(") THEN 1 END) = 0 THEN ")
                        .append(raise(RaiseKind.FILE_NOT_AS_DECLARED, sent.file().name(), c.name(), held.words));
            }
            return check.append(" ELSE NULL END FROM TABLE(INFER_SCHEMA(LOCATION => ").append(literal(place(sent)))
                    .append(at == null ? "" : ", FILES => (" + literal(name(at)) + ")")
                    .append(", FILE_FORMAT => ").append(literal(PARQUET_NAMED)).append(")); ").toString();
        }
        List<String> names = sent.columns().stream().map(SqlDdl.Column::name).toList();
        return "SELECT CASE WHEN COUNT(CASE WHEN " + IntStream.range(0, names.size()).mapToObj(i -> "$" + (i + 1) + " = "
                + literal(names.get(i))).collect(Collectors.joining(" AND ")) + " AND $" + (names.size() + 1)
                + " IS NULL THEN 1 END) = 1 THEN NULL ELSE " + raise(RaiseKind.FILE_HEADER_DIFFERS, sent.file().name(),
                        String.join(", ", names)) + " END FROM (SELECT " + IntStream.rangeClosed(1, names.size() + 1)
                                .mapToObj(i -> "$" + i).collect(Collectors.joining(", ")) + " FROM " + (at == null
                                        ? place(sent) : literal(place(sent) + name(at)) + " (FILE_FORMAT => " + literal(
                                                stage(sent)) + ")") + " WHERE METADATA$FILE_ROW_NUMBER = 1"
                + (at == null ? "" : " AND METADATA$FILE_CONTENT_KEY = :" + sent.checksum().name()) + " LIMIT 1); ";
    }

    /** A {@code COPY} runs no function of the session's own, so the digest is worked out where the rows are read. */
    private String staged(Act.Staged s) {
        Digest compared = s.digest();
        SqlDdl.CreateTable rows = new SqlDdl.CreateTable(null, s.sent().as() + (compared == null ? "" : "_rows"),
                NameQuoting.BARE, s.sent().columns().stream().map(c -> new SqlDdl.Column(c.name(), true, c.type(),
                        c.primaryKey() || c.notNull(), false)).toList(), true);
        String read = dialect.render(rows) + " " + copy(s.sent(), named(rows), rows.columns(), List.of());
        if (compared == null) {
            return read;
        }
        String digest = md5(compared.of());
        return (digest.contains(DIGITS) ? MAKE_DIGITS : "") + read + "CREATE TEMPORARY VIEW "
                + dialect.storedName(s.sent().as(), false) + " AS SELECT r.*, " + digest + " AS "
                + name(compared.column()) + " FROM " + named(rows) + " r; ";
    }

    /** The rows of {@code sent} into {@code table}'s {@code columns}, each value converted as its column holds it, and
     *  {@code beside}. A row with a value too many or too few is refused as its first value is read. {@code FORCE}: it leaves
     *  out a file it has read into the table before, which may be sent again on purpose. */
    private String copy(Sent sent, String table, List<SqlDdl.Column> columns, List<SqlSelect.Projection> beside) {
        List<String> into = new ArrayList<>();
        List<String> values = new ArrayList<>();
        for (int i = 1; i <= columns.size(); i++) {
            SqlDdl.Column c = columns.get(i - 1);
            into.add(dialect.ddlIdentifier(c.name(), c.declaredQuoted()));
            switch (sent.file()) {
                case Delivered.Parquet file -> values.add(held(c, "$1:" + dialect.delimited(c.name()), file));
                case Delivered.Json file -> {
                    String value = member(c, "$1:" + dialect.delimited(c.name()), file);
                    values.add(i > 1 ? value : "CASE WHEN TYPEOF($1) <> 'OBJECT' THEN " + typed(raise(
                            RaiseKind.FILE_LINE_NOT_AN_OBJECT, file.name()), c) + " ELSE " + value + " END");
                }
                case Delivered.Csv file -> {
                    String value = value(c, trimmed(c, "NULLIF($" + i + ", '')", file), file);
                    values.add(i > 1 ? value : either("$" + columns.size() + " IS NOT NULL AND $" + (columns.size() + 1)
                            + " IS NULL", value, c, raise(RaiseKind.FILE_ROW_WIDTH_DIFFERS, file.name())));
                }
            }
        }
        for (SqlSelect.Projection b : beside) {
            into.add(dialect.ddlIdentifier(Objects.requireNonNull(b.outputName()), false));
            values.add(dialect.newWriter().expr(b.expr(), 0).text());
        }
        HostOperation.Location.Url at = sent.at();
        return "COPY INTO " + table + " (" + String.join(", ", into) + ") FROM (SELECT " + String.join(", ", values) + " FROM "
                + (at == null ? place(sent) + ")" : literal(place(sent)) + ") FILES = (" + literal(name(at)) + ")")
                + " FILE_FORMAT = (" + format(sent, sent.file() instanceof Delivered.Csv csv ? csv.layout().header() : 0)
                + ") ON_ERROR = ABORT_STATEMENT FORCE = TRUE; " + (at == null ? "" : stillFound(sent));
    }

    /** {@code cell}, a Parquet file's value, as {@code c}'s: a text no longer than its column, a whole number within its
     *  column's size, a date and a time within the years every database keeps, a time that says its zone in UTC, and any
     *  other as UTC's. A text that is empty is no document: its own conversion would take it for none. A value its row
     *  has not is asked of what it converts to: in a row read whole, one reader leaves it out and the other writes it
     *  there as a null that is no NULL. */
    private String held(SqlDdl.Column c, String cell, Delivered.Parquet file) {
        String text = trimmed(c, "CAST(" + cell + " AS VARCHAR)", file);
        return switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> holding(text, "LENGTH(" + text + ") <= " + s.size(), c, file,
                    RaiseKind.FILE_TEXT_TOO_LONG, String.valueOf(s.size()));
            case SqlDdl.ColumnType.Scaled s -> converted(c, cell);
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case VARCHAR -> text;
                case FLOAT, DOUBLE, REAL, BIT -> converted(c, cell);
                case JSON -> either(text + " IS NULL OR CHECK_JSON(" + text + ") IS NULL AND LTRIM(" + text + ", "
                        + whitespace() + ") <> ''", "PARSE_JSON(" + text + ")", c, file,
                        RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, DOCUMENT);
                case BIGINT -> within(c, cell, file, Long.MIN_VALUE, Long.MAX_VALUE);
                case INTEGER -> within(c, cell, file, Integer.MIN_VALUE, Integer.MAX_VALUE);
                case SMALLINT -> within(c, cell, file, Short.MIN_VALUE, Short.MAX_VALUE);
                case TINYINT -> within(c, cell, file, Byte.MIN_VALUE, Byte.MAX_VALUE);
                case DATE -> holding(converted(c, cell), converted(c, cell) + " BETWEEN DATE '0001-01-01' AND DATE"
                        + " '9999-12-31'", c, file, RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, "a date of the years 1 to 9999");
                case TIMESTAMP, TIMESTAMP_NS -> {
                    String time = "CASE WHEN TYPEOF(" + cell + ") = 'TIMESTAMP_NTZ' THEN CAST(" + cell + " AS TIMESTAMP_NTZ)"
                            + " ELSE CAST(CONVERT_TIMEZONE('UTC', CAST(" + cell + " AS TIMESTAMP_TZ)) AS TIMESTAMP_NTZ) END";
                    yield holding(time, holdsTime(c, time), c, file, RaiseKind.FILE_DATE_WRITTEN_OTHERWISE, times(c));
                }
                case TIME, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("no dataset has a column of the type " + p.kind());
            };
        };
    }

    /** The times {@code c} keeps, in words. */
    String times(SqlDdl.Column c) {
        return "a time of the years 1 to 9999";
    }

    /** The kinds its reader finds a JSON file's number to be: a whole one, one with digits past its point, and one
     *  written with an exponent or of more digits than it keeps. */
    private static final String NUMBERS = " IN ('INTEGER', 'DECIMAL', 'DOUBLE')";

    /** {@code cell}, a JSON file's member, as {@code c}'s value. Its reader keeps a number with digits past its point by
     *  those digits; one written with an exponent, or of more digits than it keeps, is a double to it, its digits gone.
     *  So a decimal is a number the reader kept by its digits, and a double is refused; a whole number is one too where
     *  the double is whole and holds it exactly; and a number no double holds is one that has no end, refused. A text
     *  that writes a number is read as its reader reads that number out of quotes, and then is held as one; a
     *  decimal's is converted of the text itself, which has every digit. */
    private String member(SqlDdl.Column c, String cell, Delivered.Json file) {
        String kind = "TYPEOF(" + cell + ")";
        String none = cell + " IS NULL OR IS_NULL_VALUE(" + cell + ")";
        String text = "CAST(" + cell + " AS VARCHAR)";
        if (writtenAsText(c)) {
            return member(c, file, none, kind + " = 'VARCHAR'", ofText(c, text, file));
        }
        String quoted = kind + " = 'VARCHAR' AND " + matches(text, JSON_NUMBER);
        if (c.type() instanceof SqlDdl.ColumnType.Scaled) {
            return member(c, file, none, kind + " IN ('INTEGER', 'DECIMAL')", converted(c, cell), quoted, converted(c, text));
        }
        String inQuotes = quoted + " AND ";
        // it asks both sides of a condition, so a text that is no JSON must be read as nothing
        String read = "TRY_PARSE_JSON(" + text + ")";
        return switch (((SqlDdl.ColumnType.Plain) c.type()).kind()) {
            case BIGINT -> whole(c, cell, read, inQuotes, file, none, Long.MIN_VALUE, Long.MAX_VALUE);
            case INTEGER -> whole(c, cell, read, inQuotes, file, none, Integer.MIN_VALUE, Integer.MAX_VALUE);
            case SMALLINT -> whole(c, cell, read, inQuotes, file, none, Short.MIN_VALUE, Short.MAX_VALUE);
            case TINYINT -> whole(c, cell, read, inQuotes, file, none, Byte.MIN_VALUE, Byte.MAX_VALUE);
            case FLOAT, DOUBLE, REAL -> member(c, file, none, finite(cell), converted(c, cell), inQuotes + finite(read),
                    converted(c, read));
            case BIT -> member(c, file, none, kind + " = 'BOOLEAN'", converted(c, cell), kind + " = 'VARCHAR' AND " + text
                    + " IN ('true', 'false')", text + " = 'true'");
            case JSON -> member(c, file, none, "TRUE", cell);
            case DATE, TIMESTAMP, VARCHAR, TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                    throw new IllegalStateException("no member is read as " + ((SqlDdl.ColumnType.Plain) c.type()).kind());
        };
    }

    /** Whether {@code number}, of a JSON file, is one a double holds. */
    private static String finite(String number) {
        return "CASE WHEN TYPEOF(" + number + ")" + NUMBERS + " THEN ABS(CAST(" + number
                + " AS DOUBLE)) <= 1.7976931348623157e308 ELSE FALSE END";
    }

    /** {@code cell}, a JSON file's member, as {@code c}'s whole number: itself, or what it writes where it is a text
     *  ({@code read}, {@code inQuotes}). */
    private String whole(SqlDdl.Column c, String cell, String read, String inQuotes, Delivered.Json file, String none,
            long least, long most) {
        return member(c, file, none, wholeWithin(cell, least, most), wholeOf(c, cell), inQuotes + wholeWithin(read, least,
                most), wholeOf(c, read));
    }

    private static String wholeWithin(String number, long least, long most) {
        String floating = "CAST(" + number + " AS DOUBLE)";
        return "CASE TYPEOF(" + number + ") WHEN 'INTEGER' THEN CAST(" + number + " AS NUMBER(38, 0)) BETWEEN " + least
                + " AND " + most + " WHEN 'DOUBLE' THEN " + floating + " = TRUNC(" + floating + ") AND ABS(" + floating
                + ") < 9007199254740992 AND " + floating + " BETWEEN " + least + " AND " + most + " ELSE FALSE END";
    }

    private String wholeOf(SqlDdl.Column c, String number) {
        return "CASE TYPEOF(" + number + ") WHEN 'DOUBLE' THEN CAST(CAST(" + number + " AS DOUBLE) AS "
                + dialect.ddlType(c.type()) + ") ELSE " + converted(c, number) + " END";
    }

    private String within(SqlDdl.Column c, String cell, Delivered file, long least, long most) {
        String number = converted(c, cell);
        return holding(number, number + " BETWEEN " + least + " AND " + most, c, file, RaiseKind.FILE_NUMBER_NOT_WHOLE);
    }

    /** {@code value} where it is none or {@code holds}, else the refusal by {@code kind}. */
    private String holding(String value, String holds, SqlDdl.Column c, Delivered file, RaiseKind kind, String... facts) {
        return either(value + " IS NULL OR " + holds, value, c, file, kind, facts);
    }

    /** {@code text} as {@code c}'s value: what its conversion takes that the file should not hold is refused first. */
    private String value(SqlDdl.Column c, String text, Delivered.Csv file) {
        return switch (c.type()) {
            case SqlDdl.ColumnType.Sized s -> text;
            case SqlDdl.ColumnType.Scaled s -> converted(c, text);
            case SqlDdl.ColumnType.Plain p -> switch (p.kind()) {
                case VARCHAR -> text;
                case FLOAT, DOUBLE, REAL, BIT -> converted(c, text);
                case DATE, TIMESTAMP, TIMESTAMP_NS -> dated(c, text, file);
                case BIGINT -> whole(c, text, file, Long.MIN_VALUE, Long.MAX_VALUE);
                case INTEGER -> whole(c, text, file, Integer.MIN_VALUE, Integer.MAX_VALUE);
                case SMALLINT -> whole(c, text, file, Short.MIN_VALUE, Short.MAX_VALUE);
                case TINYINT -> whole(c, text, file, Byte.MIN_VALUE, Byte.MAX_VALUE);
                case JSON -> "PARSE_JSON(" + text + ")";
                case TIME, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("no dataset has a column of the type " + p.kind());
            };
        };
    }

    private String converted(SqlDdl.Column c, String text) {
        return "CAST(" + text + " AS " + dialect.ddlType(c.type()) + ")";
    }

    /** A number with a fraction would be rounded, and every size of whole number is the same column there. */
    private String whole(SqlDdl.Column c, String text, Delivered.Csv file, long least, long most) {
        String number = converted(c, text);
        String empty = text + " IS NULL OR ";
        // one inside the other: in one condition they end a COPY into a table with a cluster key in the server's internal error
        return either(empty + matches(text, "^ *[+-]?[0-9]+ *$"), either(empty + number + " BETWEEN " + least + " AND " + most,
                number, c, file, RaiseKind.FILE_NUMBER_NOT_WHOLE), c, file, RaiseKind.FILE_NUMBER_NOT_WHOLE);
    }

    /** {@code c}'s name as the database holds it. */
    private static String held(SqlDdl.Column c) {
        return c.declaredQuoted() ? c.name() : c.name().toUpperCase(Locale.ROOT);
    }

    /** {@inheritDoc} A table it keeps is the one the statement before described: its catalog's view takes seconds to
     *  answer. */
    @Override
    String columnsOf(SqlDdl.CreateTable table) {
        if (!table.temporary()) {
            return "SELECT \"name\" AS name, " + describedType() + " AS type FROM TABLE(RESULT_SCAN(LAST_QUERY_ID()))";
        }
        return "SELECT column1 AS name, column2 AS type, column3 AS place FROM VALUES " + IntStream.range(0,
                table.columns().size()).mapToObj(i -> {
                    SqlDdl.Column c = table.columns().get(i);
                    return "(" + literal(held(c)) + ", " + literal(described(c)) + ", " + (i + 1) + ")";
                }).collect(Collectors.joining(", "));
    }

    /** A column's type, of a table's description. Its key is not read from there, so a table is held to its columns alone. */
    String describedType() {
        return "\"type\"";
    }

    /** {@code c} as {@link #describedType} gives one like it. */
    String described(SqlDdl.Column c) {
        return described(c.type());
    }

    /** {@code type} as the database describes a column of it. */
    String described(SqlDdl.ColumnType type) {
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
                case JSON -> "VARIANT";
                case TIME, TIMESTAMP_NS, TIMESTAMP_FINEST, OTHER, DISTINCT, ARRAY, OBJECT ->
                        throw new IllegalStateException("no dataset has a column of the type " + p.kind());
            };
        };
    }

    @Override
    String line(List<String> texts) {
        return "CONCAT(" + texts.stream().map(t -> "NVL(" + t + ", '')").collect(Collectors.joining(", ',', ")) + ")";
    }

    @Override
    String asText(SqlDdl.Column c) {
        return switch (c.type()) {
            case SqlDdl.ColumnType.Plain p when p.kind() == SqlDdl.ColumnType.Kind.DATE ->
                    "TO_CHAR(" + name(c) + ", 'YYYY-MM-DD')";
            case SqlDdl.ColumnType.Plain p when p.kind() == SqlDdl.ColumnType.Kind.TIMESTAMP
                    || p.kind() == SqlDdl.ColumnType.Kind.TIMESTAMP_NS ->
                    "RTRIM(RTRIM(TO_CHAR(" + name(c) + ", 'YYYY-MM-DD HH24:MI:SS.FF9'), '0'), '.')";
            case SqlDdl.ColumnType.Plain p when p.kind() == SqlDdl.ColumnType.Kind.JSON -> "TO_JSON(" + name(c) + ")";
            case SqlDdl.ColumnType.Plain p -> super.asText(c);
            case SqlDdl.ColumnType.Sized s -> super.asText(c);
            case SqlDdl.ColumnType.Scaled s -> super.asText(c);
        };
    }

    /** {@inheritDoc} By a function of the session's own: its own formats write a double in fewer digits, or round one already
     *  rounded. */
    @Override
    String digits(String x) {
        return DIGITS + "(" + x + ")";
    }

    /** {@inheritDoc} A {@code COPY} takes no {@code REGEXP_LIKE}. */
    @Override
    String matches(String text, String pattern) {
        return "REGEXP_SUBSTR(" + text + ", " + literal(pattern) + ") = " + text;
    }

    /** {@inheritDoc} A {@code COPY} takes no {@code LOWER}. */
    @Override
    String inAnyCase(String a, String b) {
        return a + " ILIKE REPLACE(" + b + ", '_', " + literal("\\_") + ") ESCAPE " + literal("\\");
    }

    /** {@inheritDoc} It reads an offset's minutes after a colon alone, and an offset of hours alone after some times only. */
    @Override
    String iso(String text, boolean day, boolean tells) {
        if (day) {
            return "TO_DATE(" + text + ", 'YYYY-MM-DD')";
        }
        if (!tells) {
            return "TO_TIMESTAMP_NTZ(" + text + ", 'AUTO')";
        }
        String hours = "REGEXP_REPLACE(" + text + ", '(:[0-9.]+[+-][0-9]{2})$', " + literal("\\1:00") + ")";
        String offset = "REGEXP_REPLACE(" + hours + ", '(:[0-9.]+[+-][0-9]{2})([0-9]{2})$', " + literal("\\1:\\2") + ")";
        return "CAST(CONVERT_TIMEZONE('UTC', TO_TIMESTAMP_TZ(" + offset + ", 'AUTO')) AS TIMESTAMP_NTZ)";
    }

    /** {@inheritDoc} It takes the first. Fourteen hours on, any change of the clock near this time is past: the time with the
     *  offset the zone has then is the second, where the clock does show this time at it. */
    @Override
    String inUtc(String value, String zone) {
        String digits = "YYYY-MM-DD HH24:MI:SS.FF9";
        String first = "CONVERT_TIMEZONE(" + zone + ", 'UTC', " + value + ")";
        String on = "TO_TIMESTAMP_TZ(TO_CHAR(" + first + ", '" + digits + "') || ' -14:00', '" + digits + " TZH:TZM')";
        String then = "CAST(CONVERT_TIMEZONE('UTC', TO_TIMESTAMP_TZ(TO_CHAR(" + value + ", '" + digits + "') || TO_CHAR("
                + "CONVERT_TIMEZONE(" + zone + ", " + on + "), ' TZH:TZM'), '" + digits + " TZH:TZM')) AS TIMESTAMP_NTZ)";
        return "CASE WHEN CONVERT_TIMEZONE('UTC', " + zone + ", " + then + ") = " + value + " THEN " + then + " ELSE " + first
                + " END";
    }

    @Override
    String read(String text, List<Field> format) {
        return "TO_TIMESTAMP_NTZ(" + text + ", " + words(format) + ")";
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
