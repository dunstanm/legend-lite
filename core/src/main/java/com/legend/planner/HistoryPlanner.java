// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.cache.Hash;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.database.Databases;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.ExecutionPlan;
import com.legend.lowering.EqSame;
import com.legend.model.ConnectionDefinition;
import com.legend.model.IngestDefinition;
import com.legend.plan.PlanColumns;
import com.legend.protocol.IngestWords;
import com.legend.protocol.Protocol;
import com.legend.setup.Ddl;
import com.legend.setup.LoadSteps;
import com.legend.sql.NameQuoting;
import com.legend.sql.OutputCol;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlAgg;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlDml;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.dialect.BatchLanding;
import com.legend.sql.dialect.SqlDialect;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * THE PLAN THAT LANDS ONE BATCH OF AN INGEST on its deployment's history target
 * (docs/designs/2026-12-22-lakehouse-end-to-end.md, step 2): each dataset's file into its table, in one transaction, so
 * the batch lands whole or not at all. Its number is one past the ingest's last, which {@link #LOCK} keeps; a row for
 * each dataset in {@link #METADATA} records it, and the plan answers what they say. A request that has landed lands
 * nothing again, and is answered with the batch it was. SQL and data only: each file is named by its digest, and the
 * runner is handed the files beside the plan ({@code exec.ProductRun#run}).
 */
public final class HistoryPlanner {

    /** Lite's own two tables on a history target: each ingest's last batch number, and a row for each dataset in each
     *  batch, with the columns legend-engine's loader records one by. */
    static final String LOCK = "batch_lock";
    static final String METADATA = "batch_metadata";

    /** What lite adds to a batch's row: whose rows its table holds, and the dataset by its own name. */
    private static final String INGEST = "ingest";
    private static final String DATASET = "dataset";

    /** The longest request id {@link #METADATA} keeps: a SHA-256 in hex, as legend-engine's. */
    private static final int REQUEST_ID = 64;

    /** A dataset's file in its row of {@link #METADATA}, beside the names legend-engine's loader writes there: its
     *  SHA-256. */
    private static final String FILE_DIGEST = "file_digest";

    private HistoryPlanner() {
    }

    /** The plan that lands {@code files} -- one for each dataset {@code deployment} lands of {@code ingest}, by its
     *  name -- as the ingest's next batch. {@code request}: the caller's id for this delivery, or null for the SHA-256
     *  of its files' digests; one that has landed lands nothing, and one that landed with other files is refused.
     *  Refused by name where the deployment cannot land it or a file is missing. */
    public static ExecutionPlan load(ModelContext ctx, String deployment, String ingest, Map<String, DataRef> files,
            @Nullable String request) {
        ConnectionDefinition connection = DeploymentPlanner.history(ctx, deployment);
        List<String> datasets = DeploymentPlanner.landed(ctx, deployment).datasets().stream()
                .filter(d -> d.ingest().equals(ingest)).map(DataProducts.Dataset::name).toList();
        if (datasets.isEmpty()) {
            throw new IllegalArgumentException("the deployment " + deployment + " lands no dataset of " + ingest);
        }
        if (!files.keySet().equals(new LinkedHashSet<>(datasets))) {
            throw new IllegalArgumentException("a load of " + ingest + " takes one file for each dataset the deployment "
                    + deployment + " lands of it, " + datasets + ", and was given " + files.keySet());
        }
        if (request != null && (request.strip().isEmpty() || request.length() > REQUEST_ID)) {
            throw new IllegalArgumentException("a load's request id is 1 to " + REQUEST_ID + " characters: '" + request
                    + "'");
        }
        IngestDefinition declared = ctx.findIngest(ingest).orElseThrow();
        String group = declared.ingest().datasetGroup();
        List<Landing> landings = datasets.stream().map(d -> {
            SqlDdl.CreateTable table = Ddl.createTable(ctx.findOwnTableDefinition(ingest, d).orElseThrow(), group);
            return new Landing(table, tableOf(group, d, connection.databaseType()), WrittenTimes.of(declared, table),
                    Objects.requireNonNull(files.get(d)));
        }).toList();
        // each file with its table, sorted: the order the model writes its datasets in is no part of a delivery
        String id = request != null ? request : Hash.ofUtf8(String.join("\n", landings.stream().map(l ->
                l.file().digest() + " " + l.name()).sorted().toList())).hex();
        SqlDialect dialect = Databases.dialect(connection.databaseType());
        return new Batch(ingest, landings, WrittenTimes.zones(declared), id, dialect, Targets.of(new ExecutionPlan.Database.Declared(
                ConnectionPlans.of(connection), null), dialect)).plan();
    }

    /** A dataset's table, its own columns alone, the name {@link #METADATA} records it by ({@link #tableOf}), how its
     *  files write each date and time, and the file its rows of this batch are in. */
    private record Landing(SqlDdl.CreateTable table, String name, Map<String, BatchLanding.Written> dates,
            DataRef file) {
    }

    /** Whether lite lands batches on a database of {@code type}. */
    static boolean landsOn(ConnectionDefinition.DatabaseType type) {
        return Databases.implemented().contains(type) && Databases.dialect(type).batchLanding() != null;
    }

    /** The one name of the table {@code d} of {@code ingest} is kept in on a database of {@code type}, which
     *  {@link #METADATA} records it by: after its dataset group's, unless that is the schema a bare name is in anyway;
     *  in lower case, since a database reads a bare name in any. */
    static String tableOf(IngestDefinition ingest, Protocol.PIngestDataset d, ConnectionDefinition.DatabaseType type) {
        return tableOf(ingest.ingest().datasetGroup(), d.name(), type);
    }

    private static String tableOf(@Nullable String group, String name, ConnectionDefinition.DatabaseType type) {
        return (group == null || group.equalsIgnoreCase(landingOn(type).defaultSchema()) ? name : group + "." + name)
                .toLowerCase(Locale.ROOT);
    }

    private static BatchLanding landingOn(ConnectionDefinition.DatabaseType type) {
        return Objects.requireNonNull(Databases.dialect(type).batchLanding());
    }

    /** Why {@code d} of {@code ingest} cannot be kept on a history target of {@code type} yet, or null. */
    static @Nullable String unkept(IngestDefinition ingest, Protocol.PIngestDataset d,
            ConnectionDefinition.DatabaseType type) {
        Protocol.PIngestReadMode read = ingest.ingest().readMode();
        boolean appended = "append_only".equals(ingest.writeModeOf(d));
        if (appended && read != null && read.kind().equals("Snapshot")) {
            return "is appended from snapshots, each the whole set: a snapshot keeps its history in a dataset declared"
                    + " BatchMilestoned (writeMode=BatchMilestoned)";
        }
        if (!appended || read == null || !"CSV".equals(read.formatType()) || ingest.ingest().schedule() != null
                || !(d.source() instanceof Protocol.PIngestColumns columns)) {
            return "is no appended delta of CSV files with its columns written out (Delta<CSV>, writeMode=AppendOnly),"
                    + " which is all a history target lands so far";
        }
        List<String> names = columns.columns().stream().map(com.legend.protocol.TypeExpression.Column::name).toList();
        for (String name : names) {
            if (name.equalsIgnoreCase(IngestWords.LAKE_IN_ID) || name.equalsIgnoreCase(IngestWords.LAKE_OUT_ID)) {
                return "declares the column " + name + ", which its history adds";
            }
        }
        int longest = landingOn(type).longestName();
        for (String name : Stream.concat(Stream.of(Objects.requireNonNullElse(ingest.ingest().datasetGroup(), ""),
                d.name()), names.stream()).toList()) {
            if (name.getBytes(StandardCharsets.UTF_8).length > longest) {
                return "has the name " + name + ", of which a " + type + " database keeps the first " + longest
                        + " bytes: two such names could be one there";
            }
        }
        String table = tableOf(ingest, d, type);
        if (table.equals(tableOf(null, LOCK, type)) || table.equals(tableOf(null, METADATA, type))) {
            return "is named as a table of lite's own on a history target";
        }
        return IngestPlanner.unlanded(d);
    }

    /** One batch's steps, in order. */
    private static final class Batch {

        /** This batch's number, in a table of the session's own: one row, or none where its request has landed. Every
         *  row a batch writes takes its number from here, so a request that comes again writes none. */
        private static final String NUMBER = "__batch";
        private static final String STAGED = "s";

        private final String ingest;
        private final List<Landing> landings;
        private final List<String> zones;
        private final String request;
        private final SqlDialect dialect;
        private final BatchLanding landing;
        private final ExecutionPlan.Target target;
        private final List<ExecutionPlan.Node> steps = new ArrayList<>();

        Batch(String ingest, List<Landing> landings, List<String> zones, String request, SqlDialect dialect,
                ExecutionPlan.Target target) {
            this.ingest = ingest;
            this.landings = landings;
            this.zones = zones;
            this.request = request;
            this.dialect = dialect;
            this.landing = Objects.requireNonNull(dialect.batchLanding());
            this.target = target;
        }

        ExecutionPlan plan() {
            landing.locks(ingest, Stream.concat(Stream.of(lock(), metadata()), landings.stream()
                    .map(l -> kept(l.table()))).toList()).forEach(s -> effect("a lock", s));
            if (!zones.isEmpty()) {
                steps.add(new ExecutionPlan.Check(PlanMaker.sql(landing.known(zones), dialect, target)));
            }
            takeNumber();
            landings.forEach(this::land);
            steps.add(answer());
            drop(NUMBER);
            return ExecutionPlan.writing(List.of(), new ExecutionPlan.Sequence(steps));
        }

        /** Lite's two tables where they are missing, and the ingest's next number, taken in its row and held in
         *  {@link #NUMBER}, where this request has not landed. */
        private void takeNumber() {
            ddl(lock());
            ddl(metadata());
            write(new SqlDml.InsertSelect(null, LOCK, NameQuoting.BARE, List.of("ingest", "batch_id"), Set.of(),
                    select(new SqlSource.Dual(), not(new SqlExpr.Exists(select(read(LOCK, "l"), ofIngest(),
                            List.of(one())))), List.of(value("ingest", SqlType.Scalar.VARCHAR, text(ingest)),
                                    value("batch_id", SqlType.Scalar.BIGINT, new SqlExpr.IntLit(0))))));
            steps.add(new ExecutionPlan.Check(PlanMaker.sql(refused(), dialect, target)));
            SqlExpr next = SqlExpr.Call.of(SqlFn.PLUS, column("l", "batch_id"), new SqlExpr.IntLit(1));
            write(new SqlDml.CreateTempTableAs(NUMBER, select(read(LOCK, "l"), and(ofIngest(), not(landed(named()))),
                    List.of(value("batch_id", SqlType.Scalar.BIGINT, next)))));
            write(new SqlDml.Update(null, LOCK, NameQuoting.BARE, "l", Map.of(), List.of(new SqlDml.Update.Assignment(
                    "batch_id", false, next)), and(ofIngest(), new SqlExpr.Exists(select(number(), null,
                            List.of(one()))))));
        }

        /** Why nothing lands: a table of this batch's holds another ingest's rows, or this request has landed and not with
         *  these files. */
        private SqlSelect refused() {
            return select(new SqlSource.Dual(), null, List.of(value("refused", SqlType.Scalar.VARCHAR, new SqlExpr.Case(
                    Stream.concat(landings.stream().map(this::ofAnotherIngest), Stream.of(landedOtherwise())).toList(),
                    null, SqlExpr.Reason.RAISE))));
        }

        /** {@link #METADATA} says that {@code l}'s table holds another ingest's rows, or does not say whose. */
        private SqlExpr.Case.When ofAnotherIngest(Landing l) {
            SqlExpr whose = SqlExpr.Call.of(SqlFn.COALESCE, member("additional_metadata", INGEST), text(""));
            SqlExpr anothers = new SqlExpr.Exists(select(read(METADATA, "m"), and(is("table_name", l.name()),
                    not(EqSame.ofThePlansOwn(whose, text(ingest)))), List.of(one())));
            return new SqlExpr.Case.When(anothers, SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                    RaiseKind.TABLE_OF_ANOTHER_INGEST, List.of(text(l.name())))));
        }

        /** This request has landed, and not with these files: one of another dataset, or another file of one of these. */
        private SqlExpr.Case.When landedOtherwise() {
            SqlExpr these = landings.stream().map(l -> landed(and(is("table_name", l.name()), EqSame.ofThePlansOwn(
                    member("batch_source_info", FILE_DIGEST), text(l.file().digest()))))).reduce(Batch::and)
                    .orElseThrow();
            return new SqlExpr.Case.When(and(landed(named()), not(these)), SqlExpr.Call.of(SqlFn.ERROR,
                    new SqlExpr.RaiseText(RaiseKind.REQUEST_LANDED_OTHERWISE, List.of(text(request)))));
        }

        /** Whether a batch of this request has a row in {@link #METADATA} where {@code also}. */
        private SqlExpr landed(SqlExpr also) {
            return new SqlExpr.Exists(select(read(METADATA, "m"), and(is("ingest_request_id", request), also),
                    List.of(one())));
        }

        /** The rows of {@link #METADATA} of this batch's datasets: a request's id is another batch's too where it lands
         *  other datasets. */
        private SqlExpr named() {
            return landings.stream().map(l -> is("table_name", l.name())).reduce((a, b) -> SqlExpr.Call.of(SqlFn.OR, a,
                    b)).orElseThrow();
        }

        /** {@code l}'s file landed: its table made where it is missing and refused where its columns are another's,
         *  the file read into a table of the session's own, and its rows added as this batch's, each open. */
        private void land(Landing l) {
            SqlDdl.CreateTable kept = kept(l.table());
            if (kept.schema() != null) {
                ddl(new SqlDdl.CreateSchema(kept.schema(), kept.quoting().schema()));
            }
            ddl(kept);
            SqlDdl.CreateTable model = temporary("__made", kept.columns());
            ddl(model);
            steps.add(new ExecutionPlan.Check(PlanMaker.sql(landing.asDeclared(kept, model), dialect, target)));
            drop(model.table());

            List<SqlDdl.Column> own = l.table().columns();
            SqlDdl.CreateTable staged = temporary("__landed", own);
            DataRef.Csv csv = csv(l.file());
            steps.add(LoadPlanner.load(ExecutionPlan.Load.Cadence.AT_STEP,
                    LoadSteps.delivered(l.file(), landing.staging(staged, csv.delimiter(), csv.quote(), l.dates())),
                    target));
            List<String> columns = new ArrayList<>(own.stream().map(SqlDdl.Column::name).toList());
            Set<String> quoted = new LinkedHashSet<>(own.stream().filter(SqlDdl.Column::declaredQuoted)
                    .map(SqlDdl.Column::name).toList());
            List<SqlSelect.Projection> values = new ArrayList<>(own.stream().map(c -> new SqlSelect.Projection(
                    SqlExpr.Column.physical(STAGED, c.name(), true), c.name(), null)).toList());
            columns.addAll(List.of(IngestWords.LAKE_IN_ID, IngestWords.LAKE_OUT_ID));
            values.add(value(IngestWords.LAKE_IN_ID, SqlType.Scalar.BIGINT, column("b", "batch_id")));
            values.add(value(IngestWords.LAKE_OUT_ID, SqlType.Scalar.BIGINT, new SqlExpr.IntLit(
                    IngestWords.OPEN_BATCH_ID)));
            SqlSource rows = new SqlSource.Table(staged.table(), STAGED, List.of(), false, Map.of(), staged.quoting());
            write(new SqlDml.InsertSelect(l.table().schema(), l.table().table(), l.table().quoting(), columns, quoted,
                    select(beside(rows), null, values)));
            recorded(l, rows);
            drop(staged.table());
        }

        private static DataRef.Csv csv(DataRef file) {
            if (file.format() instanceof DataRef.Csv csv) {
                return csv;
            }
            throw new IllegalArgumentException("the file " + file.name() + " is " + file.format().getClass()
                    .getSimpleName() + ": a history target lands CSV files");
        }

        /** The dataset's row of this batch: its counts are the staged {@code rows}', which are all added and change
         *  none. */
        private void recorded(Landing l, SqlSource rows) {
            SqlSource counts = new SqlSource.Subselect(select(rows, null, List.of(value("n", SqlType.Scalar.BIGINT,
                    new SqlAgg.Reducer(SqlAgg.Fn.COUNT, List.of(), false, List.of())))), "c", null);
            SqlExpr count = column("c", "n");
            SqlExpr none = new SqlExpr.IntLit(0);
            List<SqlSelect.Projection> row = List.of(
                    value("table_name", SqlType.Scalar.VARCHAR, text(l.name())),
                    value("batch_start_ts_utc", SqlType.Scalar.TIMESTAMP, now()),
                    value("batch_end_ts_utc", SqlType.Scalar.TIMESTAMP, now()),
                    value("batch_status", SqlType.Scalar.VARCHAR, text("DONE")),
                    value("table_batch_id", SqlType.Scalar.BIGINT, column("b", "batch_id")),
                    value("ingest_request_id", SqlType.Scalar.VARCHAR, text(request)),
                    value("batch_source_info", SqlType.Scalar.JSON, new SqlExpr.JsonObject(List.of(text("file_paths"),
                            new SqlExpr.JsonArray(List.of(text(l.file().name()))), text(FILE_DIGEST),
                            text(l.file().digest())))),
                    value("additional_metadata", SqlType.Scalar.JSON, new SqlExpr.JsonObject(List.of(text(INGEST),
                            text(ingest), text(DATASET), text(l.table().table())))),
                    value("batch_statistics", SqlType.Scalar.JSON, new SqlExpr.JsonObject(List.of(
                            text("incomingRecordCount"), count, text("rowsInserted"), count,
                            text("rowsUpdated"), none, text("rowsDeleted"), none, text("rowsTerminated"), none))));
            write(new SqlDml.InsertSelect(null, METADATA, NameQuoting.BARE, row.stream().map(
                    SqlSelect.Projection::outputName).toList(), Set.of(), select(beside(counts), null, row)));
        }

        /** What this request's batch did, a row for each dataset, read back from {@link #METADATA}: this one, or the
         *  one that landed it before. */
        private ExecutionPlan.Node answer() {
            SqlSelect q = select(read(METADATA, "m"), and(is("ingest_request_id", request), named()), List.of(
                            value("dataset", SqlType.Scalar.VARCHAR, member("additional_metadata", DATASET)),
                            value("batch", SqlType.Scalar.BIGINT, column("m", "table_batch_id")),
                            value("already_landed", SqlType.Scalar.BOOLEAN, not(new SqlExpr.Exists(select(number(), null,
                                    List.of(one()))))),
                            counted("incoming", "incomingRecordCount"),
                            counted("inserted", "rowsInserted"),
                            counted("updated", "rowsUpdated"),
                            counted("terminated", "rowsTerminated")))
                    .withOrderBy(List.of(SqlSelect.SortKey.asc(column("m", "table_name"))));
            Type.RelationType schema = new Type.RelationType(q.outputs().stream().map(c -> new Type.Column(c.name(),
                    c.type() == SqlType.Scalar.VARCHAR ? Type.Primitive.STRING
                            : c.type() == SqlType.Scalar.BOOLEAN ? Type.Primitive.BOOLEAN : Type.Primitive.INTEGER,
                    Multiplicity.Bounded.ONE)).toList());
            ExecutionPlan.TdsResult.Shape rows = ExecutionPlan.TdsResult.Shape.RELATION;
            return new ExecutionPlan.TdsResult(rows, PlanColumns.of(schema, q, rows), PlanMaker.sql(q, dialect, target));
        }

        private static SqlSelect.Projection counted(String name, String statistic) {
            return value(name, SqlType.Scalar.BIGINT, member("batch_statistics", statistic, SqlType.Scalar.BIGINT));
        }

        private static SqlExpr member(String column, String name) {
            return member(column, name, SqlType.Scalar.VARCHAR);
        }

        /** The member {@code name} of a JSON column of {@link #METADATA}. */
        private static SqlExpr member(String column, String name, SqlType type) {
            return new SqlExpr.Cast(SqlExpr.Call.of(SqlFn.VARIANT_GET, SqlExpr.Column.of("m", column,
                    SqlType.Scalar.JSON, false, OutputCol.Origin.PHYSICAL), text(name)), type, SqlExpr.Reason.CARRIER);
        }

        // ---- the tables

        private static SqlDdl.CreateTable lock() {
            return own(LOCK, List.of(declared("ingest", plain(SqlDdl.ColumnType.Kind.VARCHAR), true),
                    new SqlDdl.Column("batch_id", false, plain(SqlDdl.ColumnType.Kind.BIGINT), true, false)));
        }

        private static SqlDdl.CreateTable metadata() {
            return own(METADATA, List.of(declared("table_name", new SqlDdl.ColumnType.Sized("VARCHAR", 255), true),
                    declared("batch_start_ts_utc", plain(SqlDdl.ColumnType.Kind.TIMESTAMP), false),
                    declared("batch_end_ts_utc", plain(SqlDdl.ColumnType.Kind.TIMESTAMP), false),
                    declared("batch_status", new SqlDdl.ColumnType.Sized("VARCHAR", 32), false),
                    declared("table_batch_id", plain(SqlDdl.ColumnType.Kind.BIGINT), true),
                    declared("ingest_request_id", new SqlDdl.ColumnType.Sized("VARCHAR", REQUEST_ID), false),
                    declared("batch_source_info", plain(SqlDdl.ColumnType.Kind.JSON), false),
                    declared("additional_metadata", plain(SqlDdl.ColumnType.Kind.JSON), false),
                    declared("batch_statistics", plain(SqlDdl.ColumnType.Kind.JSON), false)));
        }

        private static SqlDdl.CreateTable own(String name, List<SqlDdl.Column> columns) {
            return new SqlDdl.CreateTable(null, name, NameQuoting.BARE, columns, false, true);
        }

        /** {@code table} as its rows are kept: after its own columns, the batch each came in and the batch it went out
         *  in, as a milestoned dataset's, so that one rule reads any table as of a batch; and no key, since a later
         *  batch may bring one again. */
        private static SqlDdl.CreateTable kept(SqlDdl.CreateTable table) {
            List<SqlDdl.Column> columns = new ArrayList<>(table.columns().stream().map(c -> new SqlDdl.Column(c.name(),
                    c.declaredQuoted(), c.type(), c.notNull() || c.primaryKey(), false)).toList());
            for (String batch : List.of(IngestWords.LAKE_IN_ID, IngestWords.LAKE_OUT_ID)) {
                columns.add(new SqlDdl.Column(batch, false, plain(SqlDdl.ColumnType.Kind.BIGINT), true, false));
            }
            return new SqlDdl.CreateTable(table.schema(), table.table(), table.quoting(), columns, false, true);
        }

        /** A table of the session's own, dropped before the next dataset makes its own by the same name: one made from
         *  the dataset's could be longer than a database keeps. */
        private static SqlDdl.CreateTable temporary(String name, List<SqlDdl.Column> columns) {
            return new SqlDdl.CreateTable(null, name, NameQuoting.BARE, columns, true);
        }

        private static SqlDdl.Column declared(String name, SqlDdl.ColumnType type, boolean key) {
            return new SqlDdl.Column(name, false, type, key, key);
        }

        private static SqlDdl.ColumnType plain(SqlDdl.ColumnType.Kind kind) {
            return new SqlDdl.ColumnType.Plain(kind);
        }

        // ---- the statements

        private void ddl(SqlDdl statement) {
            effect("a table's making", dialect.render(statement));
        }

        private void drop(String temporary) {
            steps.add(new ExecutionPlan.Effect(PlanMaker.dropping(dialect, temporary, target), null));
        }

        private void effect(String what, String statement) {
            steps.add(new ExecutionPlan.Effect(PlanMaker.text(what, statement, target), null));
        }

        private void write(SqlDml statement) {
            steps.add(new ExecutionPlan.Update(PlanMaker.sql(statement, dialect, target), null));
        }

        // ---- the trees

        private static SqlSource read(String table, String alias) {
            return new SqlSource.Table(table, alias, List.of(), false, Map.of(), NameQuoting.BARE);
        }

        private static SqlSource number() {
            return read(NUMBER, "b");
        }

        /** {@code rows}, each beside this batch's number {@code b}: none where its request has landed. */
        private static SqlSource beside(SqlSource rows) {
            return new SqlSource.Join(rows, number(), SqlSource.Join.Kind.CROSS, null);
        }

        private SqlExpr ofIngest() {
            return EqSame.ofThePlansOwn(column("l", "ingest"), text(ingest));
        }

        private static SqlExpr is(String column, String text) {
            return EqSame.ofThePlansOwn(column("m", column), text(text));
        }

        private static SqlSelect select(SqlSource from, @Nullable SqlExpr where, List<SqlSelect.Projection> values) {
            return new SqlSelect(values, false, from, where, List.of(), null, null, List.of(), null, null,
                    values.stream().map(SqlSelect.Projection::out).filter(Objects::nonNull).toList());
        }

        private static SqlSelect.Projection value(String name, SqlType type, SqlExpr value) {
            return new SqlSelect.Projection(value, name, new OutputCol(name, type, false));
        }

        private static SqlExpr column(String alias, String name) {
            return SqlExpr.Column.physical(alias, name);
        }

        private static SqlExpr text(String text) {
            return new SqlExpr.StringLit(text);
        }

        private static SqlExpr now() {
            return SqlExpr.Call.of(SqlFn.NOW);
        }

        private static SqlExpr not(SqlExpr e) {
            return SqlExpr.Call.of(SqlFn.NOT, e);
        }

        private static SqlExpr and(SqlExpr a, SqlExpr b) {
            return SqlExpr.Call.of(SqlFn.AND, a, b);
        }

        private static SqlSelect.Projection one() {
            return value("one", SqlType.Scalar.BIGINT, new SqlExpr.IntLit(1));
        }
    }
}
