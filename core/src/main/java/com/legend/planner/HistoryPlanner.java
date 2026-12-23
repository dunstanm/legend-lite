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
import com.legend.json.Json;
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
import java.util.Arrays;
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

    /** How the model had a milestoned dataset's file read ({@link Landing#read}), beside its digest: read another way, the
     *  same file says other rows. */
    private static final String FILE_READ = "file_read";

    /** The tables of the session's own that the datasets' files are read into, each by its number after this. */
    private static final String STAGED = "__landed_";

    private HistoryPlanner() {
    }

    /** The plan that lands {@code files} -- one for each dataset {@code deployment} lands of {@code ingest}, by its
     *  name -- as the ingest's next batch. {@code mayBeEmpty}: the datasets whose snapshot may have no rows, which is
     *  refused of any other. {@code request}: the caller's id for this delivery, or null for the SHA-256 of its files'
     *  digests; one that has landed lands nothing, and one that landed with other files is refused. With none of the
     *  caller's, so is a milestoned dataset's file that landed before and whose rows, or whose reading, have changed since.
     *  Refused by name where the deployment cannot land it or a file is missing. */
    public static ExecutionPlan load(ModelContext ctx, String deployment, String ingest, Map<String, DataRef> files,
            Set<String> mayBeEmpty, @Nullable String request) {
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
        if (!datasets.containsAll(mayBeEmpty)) {
            throw new IllegalArgumentException("a load of " + ingest + " lands " + datasets + ", and was told that "
                    + mayBeEmpty + " may be empty");
        }
        if (request != null && (request.strip().isEmpty() || request.length() > REQUEST_ID)) {
            throw new IllegalArgumentException("a load's request id is 1 to " + REQUEST_ID + " characters: '" + request
                    + "'");
        }
        IngestDefinition declared = ctx.findIngest(ingest).orElseThrow();
        String group = declared.ingest().datasetGroup();
        List<Landing> landings = new ArrayList<>();
        for (Protocol.PIngestDataset d : declared.ingest().datasets()) {
            if (datasets.contains(d.name())) {
                SqlDdl.CreateTable table = Ddl.createTable(ctx.findOwnTableDefinition(ingest, d.name()).orElseThrow(), group);
                landings.add(new Landing(table, tableOf(declared, d, connection.databaseType()), STAGED + (landings.size() + 1),
                        WrittenTimes.of(declared, table), Objects.requireNonNull(files.get(d.name())), change(declared, d,
                                mayBeEmpty.contains(d.name()))));
            }
        }
        // each file with its table, sorted: the order the model writes its datasets in is no part of a delivery
        String id = request != null ? request : Hash.ofUtf8(String.join("\n", landings.stream().map(l ->
                l.file().digest() + " " + l.name()).sorted().toList())).hex();
        SqlDialect dialect = Databases.dialect(connection.databaseType());
        return new Batch(ingest, landings, WrittenTimes.zones(declared), id, request != null, dialect, Targets.of(
                new ExecutionPlan.Database.Declared(ConnectionPlans.of(connection), null), dialect)).plan();
    }

    /** A dataset's table as the model declares it, the name {@link #METADATA} records it by ({@link #tableOf}), the table
     *  its file is read into, how its files write each date and time, the file its rows of this batch are in, and what they
     *  do to the rows it keeps. */
    private record Landing(SqlDdl.CreateTable table, String name, String staged, Map<String, BatchLanding.Written> dates,
            DataRef file, Change change) {

        /** The dataset's own columns. */
        List<SqlDdl.Column> own() {
            return table.columns().stream().filter(c -> change instanceof Change.Append
                    || !IngestWords.MILESTONES.contains(c.name())).toList();
        }

        /** What its files bring: its own columns, and last the field that marks a row deleted, where that is none of them.
         *  A row it marks may bring its key alone: what another lacks is refused as it is added. */
        List<SqlDdl.Column> brought() {
            if (!(change instanceof Change.Milestoned m) || m.deletes() == null) {
                return own();
            }
            String field = m.deletes().deleteField();
            Stream<SqlDdl.Column> its = own().stream().map(c -> new SqlDdl.Column(c.name(), c.declaredQuoted(), c.type(),
                    c.primaryKey(), c.primaryKey()));
            return (own().stream().anyMatch(c -> c.name().equals(field)) ? its : Stream.concat(its, Stream.of(
                    new SqlDdl.Column(field, true, new SqlDdl.ColumnType.Plain(SqlDdl.ColumnType.Kind.VARCHAR), false,
                            false)))).toList();
        }

        List<SqlDdl.Column> key() {
            return own().stream().filter(SqlDdl.Column::primaryKey).toList();
        }

        /** How the model has its file read, as one text: within which columns the file is all there is, what marks a row of
         *  it deleted, and how each date and time is written. Its columns are its table's: other ones are refused. */
        String read(Change.Milestoned m) {
            List<Object> read = new ArrayList<>(List.of(m.scope()));
            if (m.deletes() != null) {
                read.add(List.of(m.deletes().deleteField(), m.deletes().deleteValues()));
            }
            dates.forEach((column, its) -> read.add(Arrays.asList(column, its.format() == null ? null : its.words(),
                    its.zone())));
            return Json.toCompact(read);
        }

        /** A column that being milestoned adds, by its name. */
        SqlDdl.Column milestone(String name) {
            return table.columns().stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
        }
    }

    /** What a batch does to the rows its table keeps. */
    private sealed interface Change {

        /** Whether it compares its rows with those kept, by a digest of each. */
        boolean compares();

        /** It adds its own and changes none. */
        record Append() implements Change {
            @Override
            public boolean compares() {
                return false;
            }
        }

        /** It is all there is within its {@code scope}: a snapshot's, each of its partitions it has a row in, or the whole
         *  table where it has none; a delta's, each key it has a row of. The open rows there that it does not hold just as
         *  they are are closed, and what it holds beside the others is added. {@code overwrite}: every open row there is
         *  closed and every one of its own added, none compared. {@code deletes}: what marks a row as one it does not
         *  hold, or null. */
        record Milestoned(List<String> scope, boolean overwrite, Protocol.@Nullable PIngestDeleteIndicator deletes,
                boolean mayBeEmpty) implements Change {
            @Override
            public boolean compares() {
                return !overwrite;
            }
        }
    }

    private static Change change(IngestDefinition ingest, Protocol.PIngestDataset d, boolean mayBeEmpty) {
        if (appended(ingest, d)) {
            return new Change.Append();
        }
        Protocol.PIngestReadMode read = Objects.requireNonNull(ingest.ingest().readMode());
        return snapshot(read) ? new Change.Milestoned(d.ingestPartitionColumns(), d.preprocessors().stream().anyMatch(
                Protocol.PIngestOverwriteOnSnapshot.class::isInstance), null, mayBeEmpty)
                : new Change.Milestoned(d.primaryKey(), false, read.deleteIndicator(), true);
    }

    private static boolean appended(IngestDefinition ingest, Protocol.PIngestDataset d) {
        return "append_only".equals(ingest.writeModeOf(d));
    }

    private static boolean snapshot(Protocol.PIngestReadMode read) {
        return read.kind().equals("Snapshot");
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
        boolean appended = appended(ingest, d);
        if (appended && read != null && snapshot(read)) {
            return "is appended from snapshots, each the whole set: a snapshot keeps its history in a dataset declared"
                    + " BatchMilestoned (writeMode=BatchMilestoned)";
        }
        if (!appended && !"batch_milestoned".equals(ingest.writeModeOf(d)) || read == null
                || !"CSV".equals(read.formatType()) || ingest.ingest().schedule() != null
                || !(d.source() instanceof Protocol.PIngestColumns columns)) {
            return "is not one a history target lands so far: CSV files (Delta<CSV>, Snapshot<CSV>), appended or milestoned"
                    + " (writeMode=AppendOnly, writeMode=BatchMilestoned), with its columns written out";
        }
        List<String> own = columns.columns().stream().map(com.legend.protocol.TypeExpression.Column::name).toList();
        String field = read.deleteIndicator() == null ? null : read.deleteIndicator().deleteField();
        for (String column : own) {
            if (field != null && !own.contains(field) && column.equalsIgnoreCase(field)) {
                return "has no column '" + field + "', the field its ingest's delete indicator reads, but " + column
                        + ", the same name to a database: write the field as the column is";
            }
        }
        List<String> names = Stream.concat(own.stream(), field == null ? Stream.of() : Stream.of(field)).toList();
        List<String> added = appended ? IngestWords.BATCHES : IngestWords.MILESTONES;
        for (String name : names) {
            if (added.stream().anyMatch(name::equalsIgnoreCase)) {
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
        if (d.name().equalsIgnoreCase(LOCK) || d.name().equalsIgnoreCase(METADATA)) {
            return "is named as a table of lite's own on a history target";
        }
        return IngestPlanner.unlanded(ingest, d, d.primaryKey());
    }

    /** One batch's steps, in order: every table is made before the first row is changed, since where making one ends the
     *  transaction it is in, what a batch changes must all come after. */
    private static final class Batch {

        /** This batch's number, in a table of the session's own: one row, or none where its request has landed. Every
         *  row a batch writes takes its number from here, so a request that comes again writes none. */
        private static final String NUMBER = "__batch";

        private final String ingest;
        private final List<Landing> landings;
        private final List<String> zones;
        private final String request;
        private final boolean callersId;
        private final SqlDialect dialect;
        private final BatchLanding landing;
        private final ExecutionPlan.Target target;
        private final SqlDdl.CreateTable lock;
        private final SqlDdl.CreateTable metadata;
        private final List<ExecutionPlan.Node> steps = new ArrayList<>();

        Batch(String ingest, List<Landing> landings, List<String> zones, String request, boolean callersId,
                SqlDialect dialect, ExecutionPlan.Target target) {
            this.ingest = ingest;
            this.landings = landings;
            this.zones = zones;
            this.request = request;
            this.callersId = callersId;
            this.dialect = dialect;
            this.landing = Objects.requireNonNull(dialect.batchLanding());
            this.target = target;
            SqlDdl.CreateTable beside = landings.getFirst().table();
            this.lock = lock(beside);
            this.metadata = metadata(beside);
        }

        ExecutionPlan plan() {
            landing.locks(ingest, Stream.concat(Stream.of(lock, metadata), landings.stream().map(Batch::kept)).toList())
                    .forEach(s -> effect("a lock", s));
            SqlDdl.CreateSchema schema = lock.schema() == null ? null : new SqlDdl.CreateSchema(lock.schema(),
                    lock.quoting().schema());
            if (schema != null) {
                ddl(schema);
            }
            landing.enters(schema).forEach(s -> effect("a schema's use", s));
            if (!zones.isEmpty()) {
                steps.add(new ExecutionPlan.Check(PlanMaker.sql(landing.known(zones), dialect, target)));
            }
            landings.forEach(this::stage);
            makeTables();
            takeNumber();
            landings.forEach(this::land);
            steps.add(answer());
            dropped(NUMBER);
            return ExecutionPlan.writing(List.of(), new ExecutionPlan.Sequence(steps));
        }

        /** {@code l}'s file read into a table of the session's own. */
        private void stage(Landing l) {
            DataRef.Csv csv = csv(l.file());
            BatchLanding.Digest digest = l.change().compares() ? new BatchLanding.Digest(l.milestone(
                    IngestWords.LAKE_DIGEST), l.own()) : null;
            steps.add(LoadPlanner.load(ExecutionPlan.Load.Cadence.AT_STEP, LoadSteps.delivered(l.file(), landing.staging(
                    temporary(l.staged(), l.brought()), digest, csv.delimiter(), csv.quote(), l.dates())), target));
        }

        /** Each table that is missing, lite's own two and the datasets', one whose columns are another's refused; the
         *  ingest's row in {@link #LOCK}; and {@link #NUMBER}, empty. */
        private void makeTables() {
            ddl(lock);
            ddl(metadata);
            write(new SqlDml.InsertSelect(lock.schema(), LOCK, lock.quoting(), List.of("ingest", "batch_id"), Set.of(),
                    select(new SqlSource.Dual(), not(new SqlExpr.Exists(select(read(lock, "l"), ofIngest(),
                            List.of(one())))), List.of(value("ingest", SqlType.Scalar.VARCHAR, text(ingest)),
                                    value("batch_id", SqlType.Scalar.BIGINT, new SqlExpr.IntLit(0))))));
            for (Landing l : landings) {
                SqlDdl.CreateTable kept = kept(l);
                SqlDdl.CreateTable model = temporary("__made", kept.columns());
                landing.making(kept, model, l.change() instanceof Change.Append ? null : new BatchLanding.OpenRows(l.key(),
                        l.milestone(IngestWords.LAKE_OUT_ID), IngestWords.OPEN_BATCH_ID)).forEach(s ->
                                effect("a table's making", s));
                steps.add(new ExecutionPlan.Check(PlanMaker.sql(landing.asDeclared(kept, model), dialect, target)));
                if (landing.comparesTwoTables()) {
                    drop(model.table());
                }
            }
            ddl(temporary(NUMBER, List.of(new SqlDdl.Column("batch_id", false, plain(SqlDdl.ColumnType.Kind.BIGINT), true,
                    false))));
        }

        /** The ingest's next number, taken in its row and held in {@link #NUMBER}, where this request has not landed. The row
         *  is changed before anything is read, so a second load of the ingest, waiting for it, reads what the first has done;
         *  the last number is the greatest, as two first loads may each have made the row where no key keeps them from it. */
        private void takeNumber() {
            write(new SqlDml.Update(lock.schema(), LOCK, lock.quoting(), "l", Map.of(), List.of(new SqlDml.Update.Assignment(
                    "batch_id", false, column("l", "batch_id"))), ofIngest()));
            refuse(Stream.concat(landings.stream().flatMap(this::notItsOwn), Stream.of(landedOtherwise())).toList());
            SqlSource last = new SqlSource.Subselect(select(read(lock, "l"), ofIngest(), List.of(value("batch_id",
                    SqlType.Scalar.BIGINT, new SqlAgg.Reducer(SqlAgg.Fn.MAX, List.of(column("l", "batch_id")), false,
                            List.of())))), "n", null);
            write(new SqlDml.InsertSelect(null, NUMBER, NameQuoting.BARE, List.of("batch_id"), Set.of(), select(last,
                    not(landed(named())), List.of(value("batch_id", SqlType.Scalar.BIGINT, SqlExpr.Call.of(SqlFn.PLUS,
                            inner("n", "batch_id"), new SqlExpr.IntLit(1)))))));
            write(new SqlDml.Update(lock.schema(), LOCK, lock.quoting(), "l", Map.of(), List.of(new SqlDml.Update.Assignment(
                    "batch_id", false, new SqlExpr.ScalarSubquery(select(number(), null, List.of(value("batch_id",
                            SqlType.Scalar.BIGINT, column("b", "batch_id"))))))), and(ofIngest(), numbered())));
        }

        /** Nothing lands where one of {@code why} holds. */
        private void refuse(List<SqlExpr.Case.When> why) {
            steps.add(new ExecutionPlan.Check(PlanMaker.sql(select(new SqlSource.Dual(), null, List.of(value("refused",
                    SqlType.Scalar.VARCHAR, new SqlExpr.Case(why, null, SqlExpr.Reason.RAISE)))), dialect, target)));
        }

        /** {@link #METADATA} says that {@code l}'s table holds another ingest's rows, or does not say whose; or the table
         *  holds rows of which it says nothing: numbered from the first, this ingest's batches would be taken for theirs. */
        private Stream<SqlExpr.Case.When> notItsOwn(Landing l) {
            SqlExpr whose = SqlExpr.Call.of(SqlFn.COALESCE, member("additional_metadata", INGEST), text(""));
            SqlExpr anothers = new SqlExpr.Exists(select(read(metadata, "m"), and(is("table_name", l.name()),
                    not(EqSame.ofThePlansOwn(whose, text(ingest)))), List.of(one())));
            SqlExpr nobodys = and(new SqlExpr.Exists(select(read(kept(l), "t"), null, List.of(one()))), not(
                    new SqlExpr.Exists(select(read(metadata, "m"), is("table_name", l.name()), List.of(one())))));
            String recorded = metadata.schema() == null ? METADATA : metadata.schema() + "." + METADATA;
            return Stream.of(new SqlExpr.Case.When(anothers, SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                    RaiseKind.TABLE_OF_ANOTHER_INGEST, List.of(text(l.name()))))), new SqlExpr.Case.When(nobodys,
                            SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(RaiseKind.TABLE_OF_ANOTHER_INGEST, List.of(
                                    text(l.name()), text(recorded))))));
        }

        /** This request has landed, and not with these files: one of another dataset, or another file of one of these. */
        private SqlExpr.Case.When landedOtherwise() {
            SqlExpr these = landings.stream().map(l -> landed(itsFile(l))).reduce(Batch::and).orElseThrow();
            return new SqlExpr.Case.When(and(landed(named()), not(these)), SqlExpr.Call.of(SqlFn.ERROR,
                    new SqlExpr.RaiseText(RaiseKind.REQUEST_LANDED_OTHERWISE, List.of(text(request)))));
        }

        /** The row {@code m} of {@link #METADATA} says that {@code l}'s file landed in its table. */
        private static SqlExpr itsFile(Landing l) {
            return and(is("table_name", l.name()), EqSame.ofThePlansOwn(member("batch_source_info", FILE_DIGEST),
                    text(l.file().digest())));
        }

        /** Whether a batch of this request has a row in {@link #METADATA} where {@code also}. */
        private SqlExpr landed(SqlExpr also) {
            return new SqlExpr.Exists(select(read(metadata, "m"), and(is("ingest_request_id", request), also),
                    List.of(one())));
        }

        /** The rows of {@link #METADATA} of this batch's datasets: a request's id is another batch's too where it lands
         *  other datasets. */
        private SqlExpr named() {
            return landings.stream().map(l -> is("table_name", l.name())).reduce(Batch::or).orElseThrow();
        }

        /** {@code l}'s staged rows put with those its table keeps. */
        private void land(Landing l) {
            if (l.change() instanceof Change.Milestoned m) {
                List<SqlExpr.Case.When> why = Stream.concat(m.mayBeEmpty() ? Stream.of() : Stream.of(empty(l)),
                        callersId ? Stream.of() : changedSince(l, m)).toList();
                if (!why.isEmpty()) {
                    refuse(why);
                }
            }
            recorded(l);
            switch (l.change()) {
                case Change.Append a -> add(l, null);
                case Change.Milestoned m -> {
                    close(l, m);
                    add(l, !m.compares() ? null : held(m, not(new SqlExpr.Exists(select(read(kept(l), "t"), and(open(),
                            same(l.key())), List.of(one()))))));
                }
            }
            dropped(l.staged());
        }

        /** The staged rows added to {@code l}'s table where {@code where}, each this batch's and open. */
        private void add(Landing l, @Nullable SqlExpr where) {
            List<SqlSelect.Projection> values = new ArrayList<>(l.own().stream().map(c -> new SqlSelect.Projection(
                    staged(c.name()), c.name(), null)).toList());
            if (l.change() instanceof Change.Milestoned) {
                values.add(value(IngestWords.LAKE_DIGEST, SqlType.Scalar.VARCHAR, l.change().compares()
                        ? staged(IngestWords.LAKE_DIGEST) : text("")));
            }
            values.add(value(IngestWords.LAKE_IN_ID, SqlType.Scalar.BIGINT, column("b", "batch_id")));
            values.add(value(IngestWords.LAKE_OUT_ID, SqlType.Scalar.BIGINT, new SqlExpr.IntLit(
                    IngestWords.OPEN_BATCH_ID)));
            write(new SqlDml.InsertSelect(l.table().schema(), l.table().table(), l.table().quoting(), values.stream().map(
                    SqlSelect.Projection::outputName).toList(), new LinkedHashSet<>(l.own().stream().filter(
                            SqlDdl.Column::declaredQuoted).map(SqlDdl.Column::name).toList()),
                    select(beside(staged(l)), where, values)));
        }

        /** The open rows that the staged ones end, closed at the batch before this one: of those in its scope, each that the
         *  batch does not hold just as it is, or, where it overwrites, every one. */
        private void close(Landing l, Change.Milestoned m) {
            SqlExpr ended = inScope(l, m, open());
            if (m.compares()) {
                ended = and(ended, not(isStaged(l, held(m, same(Stream.concat(l.key().stream(), Stream.of(l.milestone(
                        IngestWords.LAKE_DIGEST))).toList())))));
            }
            write(new SqlDml.Update(l.table().schema(), l.table().table(), l.table().quoting(), "t", Map.of(), List.of(
                    new SqlDml.Update.Assignment(IngestWords.LAKE_OUT_ID, false, new SqlExpr.ScalarSubquery(select(number(),
                            null, List.of(value("batch_id", SqlType.Scalar.BIGINT, before())))))),
                    and(numbered(), ended)));
        }

        /** {@code row} is true of the kept row {@code t}, which is in the batch's scope. */
        private static SqlExpr inScope(Landing l, Change.Milestoned m, SqlExpr row) {
            return m.scope().isEmpty() ? row : and(row, isStaged(l, same(l.own().stream().filter(c -> m.scope().contains(
                    c.name())).toList())));
        }

        /** {@code row} is true of the staged row {@code s}, which is not marked deleted. */
        private static SqlExpr held(Change.Milestoned m, SqlExpr row) {
            return m.deletes() == null ? row : and(row, not(marked(m.deletes())));
        }

        /** The staged row {@code s} is marked deleted: its field is one of the values, each read as one of the field's
         *  type. */
        private static SqlExpr marked(Protocol.PIngestDeleteIndicator deletes) {
            return SqlExpr.Call.of(SqlFn.COALESCE, deletes.deleteValues().stream().map(v -> EqSame.ofThePlansOwn(staged(
                    deletes.deleteField()), text(v))).reduce(Batch::or).orElseThrow(), new SqlExpr.BoolLit(false));
        }

        /** {@code l}'s snapshot has no rows. */
        private static SqlExpr.Case.When empty(Landing l) {
            SqlExpr none = not(new SqlExpr.Exists(select(staged(l), null, List.of(one()))));
            return new SqlExpr.Case.When(and(numbered(), none), SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                    RaiseKind.SNAPSHOT_EMPTY, List.of(text(l.table().table())))));
        }

        /** {@code l}'s file landed before, and a batch since the last time has added or ended a row in its scope: it does not
         *  say whether it comes late or the data has gone back to it. Or its delivery would land nothing, and the model had
         *  it read another way that last time: its rows are not what it says now. Two questions, as not every database asks
         *  one of another table's rows under an "or". */
        private Stream<SqlExpr.Case.When> changedSince(Landing l, Change.Milestoned m) {
            SqlSource last = new SqlSource.Subselect(select(read(metadata, "m"), itsFile(l), List.of(value("batch",
                    SqlType.Scalar.BIGINT, column("m", "table_batch_id")), value(FILE_READ, SqlType.Scalar.VARCHAR,
                            member("batch_source_info", FILE_READ)))).withOrderBy(List.of(SqlSelect.SortKey.desc(
                                    column("m", "table_batch_id")))).withLimit(1L), "f", null);
            SqlExpr batch = inner("f", "batch");
            SqlExpr added = SqlExpr.Call.of(SqlFn.GREATER, column("t", IngestWords.LAKE_IN_ID), batch);
            SqlExpr ended = and(SqlExpr.Call.of(SqlFn.GREATER_EQUAL, column("t", IngestWords.LAKE_OUT_ID), batch),
                    not(open()));
            SqlExpr readOtherwise = and(not(numbered()), not(EqSame.ofThePlansOwn(inner("f", FILE_READ), text(l.read(m)))));
            return Stream.of(select(cross(last, read(kept(l), "t")), inScope(l, m, or(added, ended)), List.of(one())),
                    select(last, readOtherwise, List.of(one()))).map(q -> new SqlExpr.Case.When(new SqlExpr.Exists(q),
                            SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(RaiseKind.FILE_LANDED_BEFORE, List.of(text(
                                    l.table().table()))))));
        }

        /** The kept row {@code t} is one no batch has ended. */
        private static SqlExpr open() {
            return EqSame.ofThePlansOwn(column("t", IngestWords.LAKE_OUT_ID), new SqlExpr.IntLit(IngestWords.OPEN_BATCH_ID));
        }

        /** The kept row {@code t} of {@code l}'s table has a staged one {@code s} where {@code where}. */
        private static SqlExpr isStaged(Landing l, SqlExpr where) {
            return new SqlExpr.Exists(select(staged(l), where, List.of(one())));
        }

        /** The staged row {@code s} and the kept one {@code t} have the same {@code columns}, none ever null. */
        private static SqlExpr same(List<SqlDdl.Column> columns) {
            return columns.stream().map(c -> EqSame.ofThePlansOwn(staged(c.name()), SqlExpr.Column.physical("t", c.name(),
                    c.declaredQuoted()))).reduce(Batch::and).orElseThrow();
        }

        /** A staged row's column: every database's staging keeps the name's case. */
        private static SqlExpr staged(String name) {
            return SqlExpr.Column.physical("s", name, true);
        }

        /** The batch before this one. */
        private static SqlExpr before() {
            return SqlExpr.Call.of(SqlFn.MINUS, column("b", "batch_id"), new SqlExpr.IntLit(1));
        }

        /** This batch has a number: its request has not landed. */
        private static SqlExpr numbered() {
            return new SqlExpr.Exists(select(number(), null, List.of(one())));
        }

        private static DataRef.Csv csv(DataRef file) {
            if (file.format() instanceof DataRef.Csv csv) {
                return csv;
            }
            throw new IllegalArgumentException("the file " + file.name() + " is " + file.format().getClass()
                    .getSimpleName() + ": a history target lands CSV files");
        }

        /** The dataset's row of this batch, written before its rows land: what it will change is counted from the open rows in
         *  its scope and the staged ones, so a long history costs nothing. The counts are those legend-engine's loader reads
         *  back afterwards: a row whose key it holds again is updated, unless it is just as it was; any other is
         *  terminated; the rest of what it holds is inserted. An append ends none. */
        private void recorded(Landing l) {
            List<SqlSelect.Projection> brought = new ArrayList<>(List.of(counted("n")));
            SqlExpr inserted = inner("c", "n");
            SqlExpr none = new SqlExpr.IntLit(0);
            SqlExpr updated = none;
            SqlExpr terminated = none;
            SqlSource changes = null;
            if (l.change() instanceof Change.Milestoned m) {
                SqlExpr again = inner("k", "again");
                List<SqlSelect.Projection> kept = new ArrayList<>(List.of(counted("kept"), counted("again", staged(
                        l.key().getFirst().name()))));
                updated = again;
                if (m.compares()) {
                    kept.add(counted("same", oneWhere(same(List.of(l.milestone(IngestWords.LAKE_DIGEST))))));
                    updated = SqlExpr.Call.of(SqlFn.MINUS, again, inner("k", "same"));
                }
                if (m.deletes() != null) {
                    brought.add(counted("held", oneWhere(not(marked(m.deletes())))));
                    inserted = inner("c", "held");
                }
                changes = tally("k", new SqlSource.Join(read(kept(l), "t"), staged(l), SqlSource.Join.Kind.LEFT,
                        held(m, same(l.key()))), inScope(l, m, open()), kept);
                inserted = SqlExpr.Call.of(SqlFn.MINUS, inserted, again);
                terminated = SqlExpr.Call.of(SqlFn.MINUS, inner("k", "kept"), again);
            }
            List<SqlExpr> file = new ArrayList<>(List.of(text("file_paths"), new SqlExpr.JsonArray(List.of(text(
                    l.file().name()))), text(FILE_DIGEST), text(l.file().digest())));
            if (l.change() instanceof Change.Milestoned m) {
                file.addAll(List.of(text(FILE_READ), text(l.read(m))));
            }
            SqlSource counts = tally("c", staged(l), null, brought);
            List<SqlSelect.Projection> row = List.of(
                    value("table_name", SqlType.Scalar.VARCHAR, text(l.name())),
                    value("batch_start_ts_utc", SqlType.Scalar.TIMESTAMP, now()),
                    value("batch_end_ts_utc", SqlType.Scalar.TIMESTAMP, now()),
                    value("batch_status", SqlType.Scalar.VARCHAR, text("DONE")),
                    value("table_batch_id", SqlType.Scalar.BIGINT, column("b", "batch_id")),
                    value("ingest_request_id", SqlType.Scalar.VARCHAR, text(request)),
                    value("batch_source_info", SqlType.Scalar.JSON, new SqlExpr.JsonObject(file)),
                    value("additional_metadata", SqlType.Scalar.JSON, new SqlExpr.JsonObject(List.of(text(INGEST),
                            text(ingest), text(DATASET), text(l.table().table())))),
                    value("batch_statistics", SqlType.Scalar.JSON, new SqlExpr.JsonObject(List.of(
                            text("incomingRecordCount"), inner("c", "n"), text("rowsInserted"), inserted,
                            text("rowsUpdated"), updated, text("rowsDeleted"), none, text("rowsTerminated"),
                            terminated))));
            write(new SqlDml.InsertSelect(metadata.schema(), METADATA, metadata.quoting(), row.stream().map(
                    SqlSelect.Projection::outputName).toList(), Set.of(), select(beside(changes == null ? counts
                            : cross(counts, changes)), null, row)));
        }

        /** One where {@code where}, else null. */
        private static SqlExpr oneWhere(SqlExpr where) {
            return new SqlExpr.Case(List.of(new SqlExpr.Case.When(where, new SqlExpr.IntLit(1))), null,
                    SqlExpr.Reason.OPERATOR);
        }

        /** One row: {@code counts} of the rows of {@code from} where {@code where}. */
        private static SqlSource tally(String alias, SqlSource from, @Nullable SqlExpr where, List<SqlSelect.Projection> counts) {
            return new SqlSource.Subselect(select(from, where, counts), alias, null);
        }

        /** How many rows there are, or, of {@code what}, how many have one. */
        private static SqlSelect.Projection counted(String name, SqlExpr... what) {
            return value(name, SqlType.Scalar.BIGINT, new SqlAgg.Reducer(SqlAgg.Fn.COUNT, List.of(what), false, List.of()));
        }

        /** What this request's batch did, a row for each dataset, read back from {@link #METADATA}: this one, or the
         *  one that landed it before. */
        private ExecutionPlan.Node answer() {
            SqlSelect q = select(read(metadata, "m"), and(is("ingest_request_id", request), named()), List.of(
                            value("dataset", SqlType.Scalar.VARCHAR, member("additional_metadata", DATASET)),
                            value("batch", SqlType.Scalar.BIGINT, column("m", "table_batch_id")),
                            value("already_landed", SqlType.Scalar.BOOLEAN, not(numbered())),
                            statistic("incoming", "incomingRecordCount"),
                            statistic("inserted", "rowsInserted"),
                            statistic("updated", "rowsUpdated"),
                            statistic("terminated", "rowsTerminated")))
                    .withOrderBy(List.of(SqlSelect.SortKey.asc(column("m", "table_name"))));
            Type.RelationType schema = new Type.RelationType(q.outputs().stream().map(c -> new Type.Column(c.name(),
                    c.type() == SqlType.Scalar.VARCHAR ? Type.Primitive.STRING
                            : c.type() == SqlType.Scalar.BOOLEAN ? Type.Primitive.BOOLEAN : Type.Primitive.INTEGER,
                    Multiplicity.Bounded.ONE)).toList());
            ExecutionPlan.TdsResult.Shape rows = ExecutionPlan.TdsResult.Shape.RELATION;
            return new ExecutionPlan.TdsResult(rows, PlanColumns.of(schema, q, rows), PlanMaker.sql(q, dialect, target));
        }

        private static SqlSelect.Projection statistic(String name, String statistic) {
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

        private static SqlDdl.CreateTable lock(SqlDdl.CreateTable beside) {
            return own(beside, LOCK, List.of(declared("ingest", plain(SqlDdl.ColumnType.Kind.VARCHAR), true),
                    new SqlDdl.Column("batch_id", false, plain(SqlDdl.ColumnType.Kind.BIGINT), true, false)));
        }

        private static SqlDdl.CreateTable metadata(SqlDdl.CreateTable beside) {
            return own(beside, METADATA, List.of(declared("table_name", new SqlDdl.ColumnType.Sized("VARCHAR", 255), true),
                    declared("batch_start_ts_utc", plain(SqlDdl.ColumnType.Kind.TIMESTAMP), false),
                    declared("batch_end_ts_utc", plain(SqlDdl.ColumnType.Kind.TIMESTAMP), false),
                    declared("batch_status", new SqlDdl.ColumnType.Sized("VARCHAR", 32), false),
                    declared("table_batch_id", plain(SqlDdl.ColumnType.Kind.BIGINT), true),
                    declared("ingest_request_id", new SqlDdl.ColumnType.Sized("VARCHAR", REQUEST_ID), false),
                    declared("batch_source_info", plain(SqlDdl.ColumnType.Kind.JSON), false),
                    declared("additional_metadata", plain(SqlDdl.ColumnType.Kind.JSON), false),
                    declared("batch_statistics", plain(SqlDdl.ColumnType.Kind.JSON), false)));
        }

        /** A table of lite's own, in the schema of the ingest's tables, {@code beside} one of them: who may write there may
         *  load the ingest. */
        private static SqlDdl.CreateTable own(SqlDdl.CreateTable beside, String name, List<SqlDdl.Column> columns) {
            return new SqlDdl.CreateTable(beside.schema(), name, new NameQuoting(beside.quoting().schema(), false), columns,
                    false, true);
        }

        /** {@code l}'s table as its rows are kept: a milestoned one as the model declares it, every version of a key
         *  beside the others; an appended one with the batch each row came in and the one it went out in after its own
         *  columns, so that one rule reads any table as of a batch, and no key, since a later batch may bring one again. */
        private static SqlDdl.CreateTable kept(Landing l) {
            SqlDdl.CreateTable table = l.table();
            if (l.change() instanceof Change.Milestoned) {
                return new SqlDdl.CreateTable(table.schema(), table.table(), table.quoting(), table.columns(), false, true);
            }
            List<SqlDdl.Column> columns = new ArrayList<>(table.columns().stream().map(c -> new SqlDdl.Column(c.name(),
                    c.declaredQuoted(), c.type(), c.notNull() || c.primaryKey(), false)).toList());
            for (String batch : IngestWords.BATCHES) {
                columns.add(new SqlDdl.Column(batch, false, plain(SqlDdl.ColumnType.Kind.BIGINT), true, false));
            }
            return new SqlDdl.CreateTable(table.schema(), table.table(), table.quoting(), columns, false, true);
        }

        /** A table of the session's own, by a name of lite's: one made from the dataset's could be longer than a database
         *  keeps. */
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

        /** {@link #drop}, once the batch has changed rows: not where that would end the transaction they are in. The session
         *  is then the batch's alone, and the table goes with it. */
        private void dropped(String temporary) {
            if (!landing.dropEndsTransaction()) {
                drop(temporary);
            }
        }

        private void effect(String what, String statement) {
            steps.add(new ExecutionPlan.Effect(PlanMaker.text(what, statement, target), null));
        }

        private void write(SqlDml statement) {
            steps.add(new ExecutionPlan.Update(PlanMaker.sql(statement, dialect, target), null));
        }

        // ---- the trees

        private static SqlSource read(SqlDdl.CreateTable t, String alias) {
            return new SqlSource.Table(t.schema() == null ? t.table() : t.schema() + "." + t.table(), alias, List.of(), false,
                    Map.of(), t.quoting());
        }

        /** The rows {@code l}'s file brought, as {@code s}. */
        private static SqlSource staged(Landing l) {
            return read(temporary(l.staged(), List.of()), "s");
        }

        private static SqlSource number() {
            return read(temporary(NUMBER, List.of()), "b");
        }

        /** {@code rows}, each beside this batch's number {@code b}: none where its request has landed. */
        private static SqlSource beside(SqlSource rows) {
            return cross(rows, number());
        }

        private static SqlSource cross(SqlSource a, SqlSource b) {
            return new SqlSource.Join(a, b, SqlSource.Join.Kind.CROSS, null);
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

        /** A column of the inner query {@code alias}. */
        private static SqlExpr inner(String alias, String name) {
            return SqlExpr.Column.derived(alias, name);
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

        private static SqlExpr or(SqlExpr a, SqlExpr b) {
            return SqlExpr.Call.of(SqlFn.OR, a, b);
        }

        private static SqlSelect.Projection one() {
            return value("one", SqlType.Scalar.BIGINT, new SqlExpr.IntLit(1));
        }
    }
}
