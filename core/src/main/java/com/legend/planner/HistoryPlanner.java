// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.cache.Hash;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.database.Databases;
import com.legend.executionplan.ConnectionSpecification;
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
import com.legend.sql.dialect.LandingInOneText;
import com.legend.sql.dialect.LandingInSteps;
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
import java.util.stream.Collectors;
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
    static final String METADATA = IngestDefinition.BATCH_RECORDS.name();

    /** What lite adds to a batch's row: whose rows its table holds, and the dataset by its own name. */
    private static final String INGEST = IngestDefinition.RECORDED_INGEST;
    private static final String DATASET = IngestDefinition.RECORDED_DATASET;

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

    /** Where a row stands among its key's by their version, the highest first: a column of the session's own. */
    private static final String HIGHEST = "__highest";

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
        SqlDialect dialect = Databases.dialect(connection.databaseType());
        boolean straight = !(landingOn(connection.databaseType()) instanceof LandingInOneText text) || text.readsIntoATable();
        String group = declared.ingest().datasetGroup();
        String kind = Objects.requireNonNull(Objects.requireNonNull(declared.ingest().readMode()).formatType());
        BatchLanding.Layout layout = kind.equals("CSV") ? WrittenLayout.of(declared) : null;
        List<Landing> landings = new ArrayList<>();
        for (Protocol.PIngestDataset d : declared.ingest().datasets()) {
            if (datasets.contains(d.name())) {
                SqlDdl.CreateTable table = Ddl.createTable(ctx.findOwnTableDefinition(ingest, d.name()).orElseThrow(), group);
                DataRef named = Objects.requireNonNull(files.get(d.name()));
                Cleaning cleaning = cleaning(d);
                Map<String, BatchLanding.Written> dates = kind.equals("Parquet") ? Map.of() : WrittenTimes.of(declared, table,
                        dialect.timestampColumnDigits());
                BatchLanding.Delivered delivered = layout != null
                        ? new BatchLanding.Delivered.Csv(named.name(), layout, dates, cleaning.trim())
                        : kind.equals("JSON") ? new BatchLanding.Delivered.Json(named.name(), dates, cleaning.trim())
                                : new BatchLanding.Delivered.Parquet(named.name(), Objects.requireNonNull(
                                        declared.ingest().readMode().format()).scanned().useVectorizedScanner(),
                                        cleaning.trim());
                DataRef.Format format = layout != null ? new DataRef.Csv(layout.delimiter(), layout.quote(), layout.escape(),
                        layout.named(), layout.named() ? 0 : layout.header()) : kind.equals("JSON") ? LINES
                                : DataRef.Parquet.PARQUET;
                landings.add(new Landing(table, tableOf(declared, d, connection), STAGED + (landings.size() + 1), delivered,
                        written(named, format, kind), change(declared, d, mayBeEmpty.contains(d.name())),
                        d.storageLayoutClusterColumns(), straight, cleaning));
            }
        }
        // each file with its table, sorted: the order the model writes its datasets in is no part of a delivery
        String id = request != null ? request : Hash.ofUtf8(String.join("\n", landings.stream().map(l ->
                l.file().digest() + " " + l.name()).sorted().toList())).hex();
        Delivery delivery = new Delivery(ingest, landings, WrittenTimes.zones(declared), id, request != null);
        ExecutionPlan.Target target = Targets.of(new ExecutionPlan.Database.Declared(ConnectionPlans.of(connection), null),
                dialect);
        Batch batch = switch (landingOn(connection.databaseType())) {
            case LandingInSteps landing -> new InSteps(delivery, landing, dialect, target);
            case LandingInOneText landing -> new InOneText(delivery, landing, dialect, target);
        };
        return ExecutionPlan.writing(List.of(), new ExecutionPlan.Sequence(batch.steps()));
    }

    /** How a JSON file's bytes are sent: as lines, each whole, which a file of one value a line is. A JSON text holds
     *  the character that would part two values only where it is no JSON. */
    private static final DataRef.Csv LINES = new DataRef.Csv('\u0001', null, null, false, 0);

    /** {@code file}, its bytes read in the {@code format} its ingest says, whose files are of {@code kind}. A reference
     *  that calls its file a CSV one is whoever names the file's, who has not read the model; one that calls it another
     *  kind than its ingest's is refused. */
    private static DataRef written(DataRef file, DataRef.Format format, String kind) {
        if (!(file.format() instanceof DataRef.Csv) && !file.format().equals(format)) {
            throw new IllegalArgumentException("the file " + file.name() + " is " + file.format().getClass().getSimpleName()
                    + ": its ingest's files are " + kind + " ones");
        }
        return new DataRef(file.namespace(), file.name(), file.digest(), file.size(), format);
    }

    /** Whether {@code ingest}'s files are of {@code kind}. */
    private static boolean files(IngestDefinition ingest, String kind) {
        Protocol.PIngestReadMode read = ingest.ingest().readMode();
        return read != null && kind.equals(read.formatType());
    }

    /** How a dataset's delivery is cleaned as it lands, by its preprocessors: whether rows {@code alike} in every column
     *  are one row; the column whose highest value says which of a key's rows is taken, or null; whether such a row is
     *  taken only where that value is higher than its key's kept row has; and the whitespace its texts are read without. */
    private record Cleaning(boolean alike, @Nullable String version, boolean increasing, BatchLanding.Trim trim) {

        /** Whether it takes some of a file's rows and leaves others. */
        boolean ofRows() {
            return alike || version != null;
        }

        boolean any() {
            return ofRows() || trim.leading() || trim.trailing();
        }
    }

    private static Cleaning cleaning(Protocol.PIngestDataset d) {
        Protocol.PIngestTakeMaxVersionFieldRecord highest = d.preprocessors().stream()
                .filter(Protocol.PIngestTakeMaxVersionFieldRecord.class::isInstance)
                .map(Protocol.PIngestTakeMaxVersionFieldRecord.class::cast).findFirst().orElse(null);
        return new Cleaning(d.preprocessors().stream().anyMatch(
                Protocol.PIngestFilterOutExactDuplicateRecords.class::isInstance), highest == null ? null
                        : highest.versionField(), highest != null && highest.requireIncreasingVersion(),
                new BatchLanding.Trim(d.preprocessors().stream().anyMatch(
                        Protocol.PIngestTrimLeadingWhitespace.class::isInstance), d.preprocessors().stream().anyMatch(
                                Protocol.PIngestTrimTrailingWhitespace.class::isInstance)));
    }

    /** A dataset's table as the model declares it, the name {@link #METADATA} records it by ({@link #tableOf}), the name of
     *  what its file is read into, how its ingest has its file read, the file its rows of this batch are in, what they do
     *  to the rows it keeps, the columns the model has it sorted by, whether its database reads a file {@code straight}
     *  into a table it keeps, and how its delivery is cleaned. */
    private record Landing(SqlDdl.CreateTable table, String name, String staged, BatchLanding.Delivered delivered,
            DataRef file, Change change, List<String> order, boolean straight, Cleaning cleaning) {

        /** The name of what its file is read into: where its rows are cleaned, a table they are taken from on their way
         *  to {@link #staged}. */
        String arrived() {
            return cleaning.ofRows() ? staged + "_all" : staged;
        }

        /** What it stages, as columns of a table of the session's own that names each as written and has no key: a key
         *  two of a file's rows have is refused by name, not by the table. */
        List<SqlDdl.Column> waiting() {
            Stream<SqlDdl.Column> all = digest() == null ? brought().stream() : Stream.concat(brought().stream(),
                    Stream.of(Objects.requireNonNull(digest()).column()));
            return all.map(c -> new SqlDdl.Column(c.name(), true, c.type(), c.notNull(), false)).toList();
        }

        /** The dataset's own columns. */
        List<SqlDdl.Column> own() {
            return table.columns().stream().filter(c -> change instanceof Change.Append
                    || !IngestWords.MILESTONES.contains(c.name())).toList();
        }

        /** What its files bring: its own columns, and last the field that marks a row deleted, where that is none of them.
         *  A row it marks may bring its key alone, and with it its version where the highest of a key's is taken, which
         *  a row that has none cannot be told from: what another lacks is refused as it is added. */
        List<SqlDdl.Column> brought() {
            if (!(change instanceof Change.Milestoned m) || m.deletes() == null) {
                return own();
            }
            String field = m.deletes().deleteField();
            Stream<SqlDdl.Column> its = own().stream().map(c -> new SqlDdl.Column(c.name(), c.declaredQuoted(), c.type(),
                    c.primaryKey() || c.name().equals(cleaning.version()), c.primaryKey()));
            return (own().stream().anyMatch(c -> c.name().equals(field)) ? its : Stream.concat(its, Stream.of(
                    new SqlDdl.Column(field, true, new SqlDdl.ColumnType.Plain(SqlDdl.ColumnType.Kind.VARCHAR), false,
                            false)))).toList();
        }

        List<SqlDdl.Column> key() {
            return own().stream().filter(SqlDdl.Column::primaryKey).toList();
        }

        /** The columns its file is all there is within. */
        List<SqlDdl.Column> scope(Change.Milestoned m) {
            return own().stream().filter(c -> m.scope().contains(c.name())).toList();
        }

        BatchLanding.@Nullable Digest digest() {
            return change.compares() ? new BatchLanding.Digest(column(IngestWords.LAKE_DIGEST), own()) : null;
        }

        /** Its file's rows wait in the session, to be compared with those its table keeps or to be put in order, or since
         *  its database reads none straight into a table it keeps. */
        boolean waits() {
            return change.compares() || !order.isEmpty() || !straight || cleaning.ofRows();
        }

        /** What its table is kept sorted by: what the model says, a time by its day; or else, where its rows are compared, its
         *  partitions and when each row ended. */
        List<BatchLanding.Part> laid() {
            if (!order.isEmpty()) {
                return order.stream().map(this::column).map(c -> new BatchLanding.Part(c, WrittenTimes.kind(c)
                        == SqlDdl.ColumnType.Kind.TIMESTAMP)).toList();
            }
            return change instanceof Change.Milestoned m && m.compares() ? Stream.concat(m.partitions().stream(), Stream.of(
                    IngestWords.LAKE_OUT_ID)).map(c -> new BatchLanding.Part(column(c), false)).toList() : List.of();
        }

        BatchLanding.OpenRows open() {
            return new BatchLanding.OpenRows(key(), column(IngestWords.LAKE_OUT_ID), IngestWords.OPEN_BATCH_ID);
        }

        /** How the model has its file read, as one text: within which columns the file is all there is, what marks a row of
         *  it deleted, how each date and time is written, and how the file is laid out, where its format says. Its columns
         *  are its table's: other ones are refused. */
        String read(Change.Milestoned m) {
            List<Object> read = new ArrayList<>(List.of(m.scope()));
            if (m.deletes() != null) {
                read.add(List.of(m.deletes().deleteField(), m.deletes().deleteValues()));
            }
            if (cleaning.any()) {
                read.add(Arrays.asList("cleaned", cleaning.alike(), cleaning.version(), cleaning.increasing(),
                        cleaning.trim().leading(), cleaning.trim().trailing()));
            }
            if (!(delivered instanceof BatchLanding.Delivered.Csv csv)) {
                return Json.toCompact(read);
            }
            csv.dates().forEach((column, its) -> read.add(Arrays.asList(column, its.format() == null ? null : its.words(),
                    its.zone())));
            BatchLanding.Layout layout = csv.layout();
            if (!layout.equals(WrittenLayout.HEADED)) {
                read.add(Arrays.asList(String.valueOf(layout.delimiter()), layout.quote() == null ? null
                        : String.valueOf(layout.quote()), layout.escape() == null ? null : String.valueOf(layout.escape()),
                        layout.header(), layout.named()));
            }
            return Json.toCompact(read);
        }

        /** A column of its table, by its name. */
        SqlDdl.Column column(String name) {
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
         *  hold, or null. {@code partitions}: the columns its dataset is partitioned by. */
        record Milestoned(List<String> partitions, List<String> scope, boolean overwrite,
                Protocol.@Nullable PIngestDeleteIndicator deletes, boolean mayBeEmpty) implements Change {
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
        return snapshot(read) ? new Change.Milestoned(d.ingestPartitionColumns(), d.ingestPartitionColumns(),
                d.preprocessors().stream().anyMatch(Protocol.PIngestOverwriteOnSnapshot.class::isInstance), null, mayBeEmpty)
                : new Change.Milestoned(d.ingestPartitionColumns(), d.primaryKey(), false, read.deleteIndicator(), true);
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
    static String tableOf(IngestDefinition ingest, Protocol.PIngestDataset d, ConnectionDefinition connection) {
        String group = ingest.ingest().datasetGroup();
        String bare = landingOn(connection.databaseType()).defaultSchema();
        if (bare == null) {
            bare = ConnectionSpecification.defaultSchema(ConnectionPlans.of(connection).specification());
        }
        return (group == null || group.equalsIgnoreCase(bare) ? d.name() : group + "." + d.name()).toLowerCase(Locale.ROOT);
    }

    static BatchLanding landingOn(ConnectionDefinition.DatabaseType type) {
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
                || !files(ingest, "CSV") && !files(ingest, "Parquet") && !files(ingest, "JSON")
                || ingest.ingest().schedule() != null || !(d.source() instanceof Protocol.PIngestColumns columns)) {
            return "is not one a history target lands so far: CSV, Parquet or JSON files (Delta<CSV>, Snapshot<Parquet>),"
                    + " appended or milestoned (writeMode=AppendOnly, writeMode=BatchMilestoned), with its columns written out";
        }
        String none = landingOn(type).noParquet();
        if (files(ingest, "Parquet") && none != null) {
            return "is delivered as Parquet files, " + none;
        }
        if (files(ingest, "JSON") && !landingOn(type).readsJson()) {
            return "is delivered as JSON files, which lite does not land on a " + type + " database yet";
        }
        if (Boolean.TRUE.equals(Objects.requireNonNull(read.format()).scanned().replaceInvalidCharacters())) {
            return "says replaceInvalidCharacters=true: a file with bytes that are no UTF-8 text is refused, and none of them"
                    + " is replaced";
        }
        Cleaning cleaning = cleaning(d);
        if (cleaning.any() && !landingOn(type).cleansADelivery()) {
            return "has its deliveries cleaned (preprocessors=[ ... ]), which lite does not do on a " + type
                    + " database yet";
        }
        if (d.preprocessors().stream().anyMatch(Protocol.PIngestTakeMaxVersionFieldRecord.class::isInstance)) {
            String highest = "says " + IngestWords.TAKE_MAX_VERSION_FIELD_RECORD;
            if (cleaning.version() == null) {
                return highest + " and no versionField: which column says a row's version is not public";
            }
            if (d.primaryKey().isEmpty()) {
                return highest + " and names no key (pk=[ ... ]): the highest version is each key's";
            }
            if (cleaning.increasing() && (appended || snapshot(read))) {
                return highest + " with requireIncreasingVersion=true, which only an incremental dataset takes (Delta<...>,"
                        + " writeMode=BatchMilestoned): " + (appended ? "an appended one keeps every row, and has no one"
                                + " row of a key to be higher than" : "a snapshot is the whole set, each row its key's own");
            }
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
        if (landingOn(type) instanceof LandingInOneText text) {
            for (String name : names) {
                if (text.namesItsOwn(name)) {
                    return "declares the column " + name + ", which a load's own statements on a " + type
                            + " database would read for a name of theirs";
                }
            }
        }
        int longest = landingOn(type).longestName();
        String lock = landingOn(type) instanceof LandingInOneText ? lockOf(ingest.qualifiedName()) : LOCK;
        for (String name : Stream.concat(Stream.of(Objects.requireNonNullElse(ingest.ingest().datasetGroup(), ""),
                d.name(), lock), names.stream()).toList()) {
            if (name.getBytes(StandardCharsets.UTF_8).length > longest) {
                return "has the name " + name + ", of which a " + type + " database keeps the first " + longest
                        + " bytes: two such names could be one there";
            }
        }
        if (d.name().equalsIgnoreCase(lock) || d.name().equalsIgnoreCase(METADATA)) {
            return "is named as a table of lite's own on a history target";
        }
        return IngestPlanner.unlanded(ingest, d, d.primaryKey());
    }

    /** The one table {@code ingest}'s batches take their turns at, where a change of a table's rows holds the whole table. */
    private static String lockOf(String ingest) {
        return LOCK + "_" + ingest.replace("::", "__");
    }

    /** The ingest's {@code landings}: the clocks its files are written by, and the request they come with, the caller's own
     *  or not. */
    private record Delivery(String ingest, List<Landing> landings, List<String> zones, String request, boolean callersId) {
    }

    /** One batch: the trees of what it asks, changes and answers, however its database takes them. */
    private abstract static class Batch {

        final String ingest;
        final List<Landing> landings;
        final List<String> zones;
        final String request;
        final boolean callersId;
        final SqlDialect dialect;
        final ExecutionPlan.Target target;
        final SqlDdl.CreateTable lock;
        final SqlDdl.CreateTable metadata;

        Batch(Delivery delivery, SqlDialect dialect, ExecutionPlan.Target target, String lock, List<SqlDdl.Column> locked) {
            this.ingest = delivery.ingest();
            this.landings = delivery.landings();
            this.zones = delivery.zones();
            this.request = delivery.request();
            this.callersId = delivery.callersId();
            this.dialect = dialect;
            this.target = target;
            SqlDdl.CreateTable beside = landings.getFirst().table();
            this.lock = own(beside, lock, locked);
            this.metadata = metadata(beside);
        }

        /** Its steps, in order. */
        abstract List<ExecutionPlan.Node> steps();

        /** The rows {@code l}'s file brought, as {@code s}, each column by its name in the file. */
        abstract SqlSource staged(Landing l);

        /** {@code rows}, each where this batch's {@link #number} can be read beside it: none where it has none. */
        abstract SqlSource beside(SqlSource rows);

        /** This batch's number, beside a row. */
        abstract SqlExpr number();

        /** The batch before this one, in a change that has no row beside it. */
        abstract SqlExpr before();

        /** This batch has a number: its request has not landed. */
        abstract SqlExpr numbered();

        /** What this batch does to {@code l}'s table, counted. */
        abstract Counts counts(Landing l);

        abstract void write(SqlDml statement);

        /** Nothing lands where {@code query} raises. */
        abstract void ask(SqlSelect query);

        /** Nothing lands where one of {@code why} holds. */
        final void refuse(List<SqlExpr.Case.When> why) {
            if (!why.isEmpty()) {
                ask(select(new SqlSource.Dual(), null, List.of(value("refused", SqlType.Scalar.VARCHAR, new SqlExpr.Case(why,
                        null, SqlExpr.Reason.RAISE)))));
            }
        }

        /** Why the batch cannot land where it would, or as the request it is. */
        final Stream<SqlExpr.Case.When> misplaced() {
            return Stream.concat(landings.stream().flatMap(this::notItsOwn), Stream.of(landedOtherwise()));
        }

        /** Why {@code l}'s file cannot land again. */
        final Stream<SqlExpr.Case.When> again(Landing l) {
            return l.change() instanceof Change.Milestoned m && !callersId ? changedSince(l, m) : Stream.of();
        }

        /** {@code l}'s snapshot has no rows, and was not said to have none. */
        final Stream<SqlExpr.Case.When> empty(Landing l) {
            return !(l.change() instanceof Change.Milestoned m) || m.mayBeEmpty() ? Stream.of()
                    : Stream.of(new SqlExpr.Case.When(and(numbered(), not(new SqlExpr.Exists(select(staged(l), null, List.of(
                            one()))))), SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(RaiseKind.SNAPSHOT_EMPTY, List.of(
                                    text(l.table().table()))))));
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
        final SqlExpr landed(SqlExpr also) {
            return new SqlExpr.Exists(select(read(metadata, "m"), and(is("ingest_request_id", request), also),
                    List.of(one())));
        }

        /** The rows of {@link #METADATA} of this batch's datasets: a request's id is another batch's too where it lands
         *  other datasets. */
        final SqlExpr named() {
            return landings.stream().map(l -> is("table_name", l.name())).reduce(Batch::or).orElseThrow();
        }

        /** {@code l}'s rows put with those its table keeps, where the batch has read them beside it. */
        final void merge(Landing l) {
            switch (l.change()) {
                case Change.Append a -> add(l, null);
                case Change.Milestoned m -> {
                    close(l, m, open());
                    add(l, !m.compares() ? null : held(m, not(new SqlExpr.Exists(select(read(kept(l), "t"), and(
                            among(l, l.key(), open()), same(l.key())), List.of(one()))))));
                }
            }
        }

        /** The staged rows added to {@code l}'s table where {@code where}, each this batch's and open. */
        private void add(Landing l, @Nullable SqlExpr where) {
            List<SqlSelect.Projection> values = Stream.concat(l.own().stream().map(c -> new SqlSelect.Projection(
                    staged(c.name()), c.name(), null)), added(l).stream()).toList();
            write(new SqlDml.InsertSelect(l.table().schema(), l.table().table(), l.table().quoting(), values.stream().map(
                    SqlSelect.Projection::outputName).toList(), new LinkedHashSet<>(l.own().stream().filter(
                            SqlDdl.Column::declaredQuoted).map(SqlDdl.Column::name).toList()),
                    select(beside(staged(l)), where, values).withOrderBy(inOrder(l))));
        }

        /** The order the rows a batch adds to {@code l}'s table arrive in. */
        List<SqlSelect.SortKey> inOrder(Landing l) {
            return List.of();
        }

        /** What a row this batch adds to {@code l}'s table has after its own columns. */
        final List<SqlSelect.Projection> added(Landing l) {
            List<SqlSelect.Projection> values = new ArrayList<>();
            if (l.change() instanceof Change.Milestoned) {
                values.add(value(IngestWords.LAKE_DIGEST, SqlType.Scalar.VARCHAR, l.change().compares()
                        ? staged(IngestWords.LAKE_DIGEST) : text("")));
            }
            values.add(value(IngestWords.LAKE_IN_ID, SqlType.Scalar.BIGINT, number()));
            values.add(value(IngestWords.LAKE_OUT_ID, SqlType.Scalar.BIGINT, new SqlExpr.IntLit(
                    IngestWords.OPEN_BATCH_ID)));
            return values;
        }

        /** The rows {@code open} is true of that the staged ones end, closed at the batch before this one: of those in its
         *  scope, each that the batch does not hold just as it is, or, where it overwrites, every one. */
        final void close(Landing l, Change.Milestoned m, SqlExpr open) {
            SqlExpr ended = inScope(l, m, open);
            if (m.compares()) {
                ended = and(ended, not(isStaged(l, held(m, same(Stream.concat(l.key().stream(), Stream.of(l.column(
                        IngestWords.LAKE_DIGEST))).toList())))));
            }
            write(new SqlDml.Update(l.table().schema(), l.table().table(), l.table().quoting(), "t", Map.of(), List.of(
                    new SqlDml.Update.Assignment(IngestWords.LAKE_OUT_ID, false, before())), and(numbered(), ended)));
        }

        /** {@code row} is true of the kept row {@code t}, which is in the batch's scope. */
        final SqlExpr inScope(Landing l, Change.Milestoned m, SqlExpr row) {
            return m.scope().isEmpty() ? row : and(among(l, l.scope(m), row), isStaged(l, same(l.scope(m))));
        }

        /** {@code row} is true of the kept row {@code t}, which has each of the {@code shared} columns as some row of
         *  {@code l}'s file has it: said beside what says it already where the database looks through all the others
         *  otherwise. */
        final SqlExpr among(Landing l, List<SqlDdl.Column> shared, SqlExpr row) {
            return among(l, shared, row, staged(l));
        }

        /** {@link #among(Landing, List, SqlExpr)}, the file's rows read from {@code rows}. */
        SqlExpr among(Landing l, List<SqlDdl.Column> shared, SqlExpr row, SqlSource rows) {
            return row;
        }

        /** Every row of {@code l}'s file, as {@code s}, where its rows are cleaned on their way to be staged. */
        static SqlSource arrived(Landing l) {
            return read(temporary(l.arrived(), List.of()), "s");
        }

        /** {@code l}'s staged rows made of those that arrived: each once where rows the same in every column are one row; of
         *  a key's rows the one of the highest version; and, where a version must increase, none whose key's kept row has
         *  one as high, but a row marked deleted. Two rows of a key with the same highest version both wait, and are refused
         *  as any key twice is. The table they wait in is there already ({@link #waiting}). */
        final void clean(Landing l) {
            Cleaning cleaning = l.cleaning();
            List<String> names = l.waiting().stream().map(SqlDdl.Column::name).toList();
            List<SqlSelect.Projection> columns = names.stream().map(n -> new SqlSelect.Projection(staged(n), n, null))
                    .toList();
            SqlSelect rows = select(arrived(l), null, columns);
            String version = cleaning.version();
            if (version == null) {
                rows = rows.withDistinct();
            } else {
                SqlSelect ranked = select(arrived(l), null, Stream.concat(columns.stream(), Stream.of(value(HIGHEST,
                        SqlType.Scalar.BIGINT, new SqlExpr.WindowCall(new SqlAgg.RankingFn(SqlAgg.Fn.DENSE_RANK, List.of()),
                                l.key().stream().map(k -> staged(k.name())).toList(), List.of(new SqlSelect.SortKey(
                                        staged(version), false, null, null)), null)))).toList());
                SqlExpr taken = EqSame.ofThePlansOwn(staged(HIGHEST), new SqlExpr.IntLit(1));
                if (cleaning.increasing()) {
                    SqlDdl.Column kept = l.column(version);
                    SqlExpr higher = not(new SqlExpr.Exists(select(read(kept(l), "t"), and(and(among(l, l.key(), open(),
                            arrived(l)), same(l.key())), SqlExpr.Call.of(SqlFn.GREATER_EQUAL, SqlExpr.Column.physical("t",
                                    kept.name(), kept.declaredQuoted()), staged(version))), List.of(one()))));
                    // a row marked deleted ends its key's row whatever its version: one sent again with its mark deletes
                    taken = and(taken, l.change() instanceof Change.Milestoned m && m.deletes() != null
                            ? or(marked(m.deletes()), higher) : higher);
                }
                rows = select(new SqlSource.Subselect(cleaning.alike() ? ranked.withDistinct() : ranked, "s", null), taken,
                        columns);
            }
            write(new SqlDml.InsertSelect(null, l.staged(), NameQuoting.BARE, names, new LinkedHashSet<>(names), rows));
        }

        /** The table {@code l}'s cleaned rows wait in, made as its file is read: before the batch takes its turn, since on
         *  one database the making of a table ends a transaction, and a batch refused after it would keep its number. */
        final void waiting(Landing l) {
            make(temporary(l.staged(), l.waiting()));
        }

        /** A table of the session's own, made. */
        abstract void make(SqlDdl.CreateTable table);

        /** {@code l}'s file has one key in two of its rows. */
        final Stream<SqlExpr.Case.When> twice(Landing l) {
            if (l.key().isEmpty()) {
                return Stream.of();
            }
            SqlSelect twice = select(staged(l), null, List.of(one())).withGroupBy(l.key().stream().map(c -> staged(c.name()))
                    .toList()).withHaving(SqlExpr.Call.of(SqlFn.GREATER, new SqlAgg.Reducer(SqlAgg.Fn.COUNT, List.of(), false,
                            List.of()), new SqlExpr.IntLit(1)));
            return Stream.of(new SqlExpr.Case.When(new SqlExpr.Exists(twice), SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                    RaiseKind.FILE_KEY_TWICE, List.of(text(l.file().name()), text(l.key().stream().map(SqlDdl.Column::name)
                            .collect(Collectors.joining(", "))))))));
        }

        /** {@code counts}, with what {@code l}'s file brought counted of the rows that arrived, where they are cleaned: a
         *  delivery brought every row its file has. */
        private Counts ofTheFile(Landing l, Counts counts) {
            return !l.cleaning().ofRows() ? counts : new Counts(cross(counts.from(), tally("f", arrived(l), null,
                    List.of(counted("n")))), inner("f", "n"), counts.inserted(), counts.updated(), counts.terminated());
        }

        /** {@code row} is true of the staged row {@code s}, which is not marked deleted. */
        static SqlExpr held(Change.Milestoned m, SqlExpr row) {
            return m.deletes() == null ? row : and(row, not(marked(m.deletes())));
        }

        /** The staged row {@code s} is marked deleted: its field is one of the values, each read as one of the field's
         *  type. */
        static SqlExpr marked(Protocol.PIngestDeleteIndicator deletes) {
            return SqlExpr.Call.of(SqlFn.COALESCE, deletes.deleteValues().stream().map(v -> EqSame.ofThePlansOwn(staged(
                    deletes.deleteField()), text(v))).reduce(Batch::or).orElseThrow(), new SqlExpr.BoolLit(false));
        }

        /** {@code l}'s file landed before, and a batch since the last time has added or ended a row in its scope: it does not
         *  say whether it comes late or the data has gone back to it. Or its delivery would land nothing, and the model had
         *  it read another way that last time: its rows are not what it says now. Two questions, as not every database asks
         *  one of another table's rows under an "or". */
        private Stream<SqlExpr.Case.When> changedSince(Landing l, Change.Milestoned m) {
            SqlExpr batch = inner("f", "batch");
            SqlExpr added = SqlExpr.Call.of(SqlFn.GREATER, column("t", IngestWords.LAKE_IN_ID), batch);
            SqlExpr ended = and(SqlExpr.Call.of(SqlFn.GREATER_EQUAL, column("t", IngestWords.LAKE_OUT_ID), batch),
                    not(open()));
            SqlExpr readOtherwise = and(not(numbered()), not(EqSame.ofThePlansOwn(inner("f", FILE_READ), text(l.read(m)))));
            return Stream.concat(changed(l, m, or(added, ended)), Stream.of(select(last(l), readOtherwise, List.of(one()))))
                    .map(q -> new SqlExpr.Case.When(new SqlExpr.Exists(q), SqlExpr.Call.of(SqlFn.ERROR,
                            new SqlExpr.RaiseText(RaiseKind.FILE_LANDED_BEFORE, List.of(text(l.table().table()))))));
        }

        /** The batch {@code l}'s file landed in last, as {@code f}. */
        final SqlSource last(Landing l, SqlSelect.Projection... more) {
            return new SqlSource.Subselect(select(read(metadata, "m"), itsFile(l), Stream.concat(Stream.of(value("batch",
                    SqlType.Scalar.BIGINT, column("m", "table_batch_id")), value(FILE_READ, SqlType.Scalar.VARCHAR,
                            member("batch_source_info", FILE_READ))), Stream.of(more)).toList()).withOrderBy(List.of(
                                    SqlSelect.SortKey.desc(column("m", "table_batch_id")))).withLimit(1L), "f", null);
        }

        /** Whether {@code since} is true, after the batch {@link #last}, of a row {@code t} in the scope of {@code l}'s
         *  file: questions, each asked by itself. */
        Stream<SqlSelect> changed(Landing l, Change.Milestoned m, SqlExpr since) {
            return Stream.of(select(cross(last(l), read(kept(l), "t")), inScope(l, m, since), List.of(one())));
        }

        /** The kept row {@code t} is one no batch has ended. */
        static SqlExpr open() {
            return EqSame.ofThePlansOwn(column("t", IngestWords.LAKE_OUT_ID), new SqlExpr.IntLit(IngestWords.OPEN_BATCH_ID));
        }

        /** The kept row {@code t} of {@code l}'s table has a staged one {@code s} where {@code where}. */
        private SqlExpr isStaged(Landing l, SqlExpr where) {
            return new SqlExpr.Exists(select(staged(l), where, List.of(one())));
        }

        /** The staged row {@code s} and the kept one {@code t} have the same {@code columns}, none ever null. */
        static SqlExpr same(List<SqlDdl.Column> columns) {
            return columns.stream().map(c -> EqSame.ofThePlansOwn(staged(c.name()), SqlExpr.Column.physical("t", c.name(),
                    c.declaredQuoted()))).reduce(Batch::and).orElseThrow();
        }

        /** A staged row's column: every database's staging keeps the name's case. */
        static SqlExpr staged(String name) {
            return SqlExpr.Column.physical("s", name, true);
        }

        /** What a batch did to a dataset's table, as legend-engine's loader counts it: the rows its file {@code brought}; a
         *  row whose key it holds again is updated, unless it is just as it was; any other it ends is terminated; the rest of
         *  what it holds is inserted. Each reads the one row of {@code from}. */
        record Counts(SqlSource from, SqlExpr brought, SqlExpr inserted, SqlExpr updated, SqlExpr terminated) {
        }

        /** What this batch will do to {@code l}'s table, counted before the change, from the open rows in its scope and the
         *  staged ones, so a long history costs nothing. */
        final Counts before(Landing l) {
            List<SqlSelect.Projection> brought = new ArrayList<>(List.of(counted("n")));
            SqlExpr n = inner("c", "n");
            if (!(l.change() instanceof Change.Milestoned m)) {
                return new Counts(tally("c", staged(l), null, brought), n, n, none(), none());
            }
            SqlExpr again = inner("k", "again");
            SqlExpr updated = again;
            SqlExpr held = n;
            List<SqlSelect.Projection> kept = new ArrayList<>(List.of(counted("kept"), counted("again", staged(
                    l.key().getFirst().name()))));
            if (m.compares()) {
                kept.add(counted("same", oneWhere(same(List.of(l.column(IngestWords.LAKE_DIGEST))))));
                updated = minus(again, inner("k", "same"));
            }
            if (m.deletes() != null) {
                brought.add(counted("held", oneWhere(not(marked(m.deletes())))));
                held = inner("c", "held");
            }
            SqlSource changes = tally("k", new SqlSource.Join(read(kept(l), "t"), staged(l), SqlSource.Join.Kind.LEFT,
                    held(m, same(l.key()))), inScope(l, m, open()), kept);
            return new Counts(cross(tally("c", staged(l), null, brought), changes), n, minus(held, again), updated,
                    minus(inner("k", "kept"), again));
        }

        /** The dataset's row of this batch. */
        final void record(Landing l) {
            List<SqlExpr> file = new ArrayList<>(List.of(text("file_paths"), new SqlExpr.JsonArray(List.of(text(
                    l.file().name()))), text(FILE_DIGEST), text(l.file().digest())));
            if (l.change() instanceof Change.Milestoned m) {
                file.addAll(List.of(text(FILE_READ), text(l.read(m))));
            }
            Counts counts = ofTheFile(l, counts(l));
            List<SqlSelect.Projection> row = List.of(
                    value("table_name", SqlType.Scalar.VARCHAR, text(l.name())),
                    value("batch_start_ts_utc", SqlType.Scalar.TIMESTAMP, now()),
                    value("batch_end_ts_utc", SqlType.Scalar.TIMESTAMP, now()),
                    value("batch_status", SqlType.Scalar.VARCHAR, text("DONE")),
                    value("table_batch_id", SqlType.Scalar.BIGINT, number()),
                    value("ingest_request_id", SqlType.Scalar.VARCHAR, text(request)),
                    value("batch_source_info", SqlType.Scalar.JSON, new SqlExpr.JsonObject(file)),
                    value("additional_metadata", SqlType.Scalar.JSON, new SqlExpr.JsonObject(List.of(text(INGEST),
                            text(ingest), text(DATASET), text(l.table().table())))),
                    value("batch_statistics", SqlType.Scalar.JSON, new SqlExpr.JsonObject(List.of(
                            text("incomingRecordCount"), counts.brought(), text("rowsInserted"), counts.inserted(),
                            text("rowsUpdated"), counts.updated(), text("rowsDeleted"), none(), text("rowsTerminated"),
                            counts.terminated()))));
            write(new SqlDml.InsertSelect(metadata.schema(), METADATA, metadata.quoting(), row.stream().map(
                    SqlSelect.Projection::outputName).toList(), Set.of(), select(beside(counts.from()), null, row)));
        }

        static SqlExpr none() {
            return new SqlExpr.IntLit(0);
        }

        /** One past the last number in the row {@code l} of {@link #lock}. */
        static SqlExpr next() {
            return SqlExpr.Call.of(SqlFn.PLUS, column("l", "batch_id"), new SqlExpr.IntLit(1));
        }

        static SqlExpr minus(SqlExpr a, SqlExpr b) {
            return SqlExpr.Call.of(SqlFn.MINUS, a, b);
        }

        /** One where {@code where}, else null. */
        static SqlExpr oneWhere(SqlExpr where) {
            return new SqlExpr.Case(List.of(new SqlExpr.Case.When(where, new SqlExpr.IntLit(1))), null,
                    SqlExpr.Reason.OPERATOR);
        }

        /** One row: {@code counts} of the rows of {@code from} where {@code where}. */
        static SqlSource tally(String alias, SqlSource from, @Nullable SqlExpr where, List<SqlSelect.Projection> counts) {
            return new SqlSource.Subselect(select(from, where, counts), alias, null);
        }

        /** How many rows there are, or, of {@code what}, how many have one. */
        static SqlSelect.Projection counted(String name, SqlExpr... what) {
            return value(name, SqlType.Scalar.BIGINT, new SqlAgg.Reducer(SqlAgg.Fn.COUNT, List.of(what), false, List.of()));
        }

        /** What this request's batch did, a row for each dataset, read back from {@link #METADATA}: this one, or the
         *  one that landed it before. */
        final SqlSelect answer() {
            return select(read(metadata, "m"), and(is("ingest_request_id", request), named()), List.of(
                            value("dataset", SqlType.Scalar.VARCHAR, member("additional_metadata", DATASET)),
                            value("batch", SqlType.Scalar.BIGINT, column("m", "table_batch_id")),
                            value("already_landed", SqlType.Scalar.BOOLEAN, not(numbered())),
                            statistic("incoming", "incomingRecordCount"),
                            statistic("inserted", "rowsInserted"),
                            statistic("updated", "rowsUpdated"),
                            statistic("terminated", "rowsTerminated")))
                    .withOrderBy(List.of(SqlSelect.SortKey.asc(column("m", "table_name"))));
        }

        /** The step whose rows are {@link #answer}'s, which {@code sql} gives. */
        static ExecutionPlan.Node answering(SqlSelect answer, ExecutionPlan.Sql sql) {
            Type.RelationType schema = new Type.RelationType(answer.outputs().stream().map(c -> new Type.Column(c.name(),
                    c.type() == SqlType.Scalar.VARCHAR ? Type.Primitive.STRING
                            : c.type() == SqlType.Scalar.BOOLEAN ? Type.Primitive.BOOLEAN : Type.Primitive.INTEGER,
                    Multiplicity.Bounded.ONE)).toList());
            ExecutionPlan.TdsResult.Shape rows = ExecutionPlan.TdsResult.Shape.RELATION;
            return new ExecutionPlan.TdsResult(rows, PlanColumns.of(schema, answer, rows), sql);
        }

        private static SqlSelect.Projection statistic(String name, String statistic) {
            return value(name, SqlType.Scalar.BIGINT, statistic(statistic));
        }

        static SqlExpr statistic(String name) {
            return member("batch_statistics", name, SqlType.Scalar.BIGINT);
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

        /** The schema its tables are in, or null where their names say none. */
        final SqlDdl.@Nullable CreateSchema schema() {
            return lock.schema() == null ? null : new SqlDdl.CreateSchema(lock.schema(), lock.quoting().schema());
        }

        static final SqlDdl.Column LAST = new SqlDdl.Column("batch_id", false, plain(SqlDdl.ColumnType.Kind.BIGINT), true,
                false);

        private static SqlDdl.CreateTable metadata(SqlDdl.CreateTable beside) {
            return own(beside, METADATA, IngestDefinition.BATCH_RECORDS.columns().stream().map(c -> declared(c.name(),
                    com.legend.compiler.element.StoreCompiler.declaredType(c.dataType()), c.primaryKey())).toList());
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
        static SqlDdl.CreateTable kept(Landing l) {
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
        static SqlDdl.CreateTable temporary(String name, List<SqlDdl.Column> columns) {
            return new SqlDdl.CreateTable(null, name, NameQuoting.BARE, columns, true);
        }

        static SqlDdl.Column declared(String name, SqlDdl.ColumnType type, boolean key) {
            return new SqlDdl.Column(name, false, type, key, key);
        }

        static SqlDdl.ColumnType plain(SqlDdl.ColumnType.Kind kind) {
            return new SqlDdl.ColumnType.Plain(kind);
        }

        // ---- the trees

        static SqlSource read(SqlDdl.CreateTable t, String alias) {
            return new SqlSource.Table(t.schema() == null ? t.table() : t.schema() + "." + t.table(), alias, List.of(), false,
                    Map.of(), t.quoting());
        }

        static SqlSource cross(SqlSource a, SqlSource b) {
            return new SqlSource.Join(a, b, SqlSource.Join.Kind.CROSS, null);
        }

        private static SqlExpr is(String column, String text) {
            return EqSame.ofThePlansOwn(column("m", column), text(text));
        }

        static SqlSelect select(SqlSource from, @Nullable SqlExpr where, List<SqlSelect.Projection> values) {
            return new SqlSelect(values, false, from, where, List.of(), null, null, List.of(), null, null,
                    values.stream().map(SqlSelect.Projection::out).filter(Objects::nonNull).toList());
        }

        static SqlSelect.Projection value(String name, SqlType type, SqlExpr value) {
            return new SqlSelect.Projection(value, name, new OutputCol(name, type, false));
        }

        static SqlExpr column(String alias, String name) {
            return SqlExpr.Column.physical(alias, name);
        }

        /** A column of the inner query {@code alias}. */
        static SqlExpr inner(String alias, String name) {
            return SqlExpr.Column.derived(alias, name);
        }

        static SqlExpr text(String text) {
            return new SqlExpr.StringLit(text);
        }

        private static SqlExpr now() {
            return SqlExpr.Call.of(SqlFn.NOW);
        }

        static SqlExpr not(SqlExpr e) {
            return SqlExpr.Call.of(SqlFn.NOT, e);
        }

        static SqlExpr and(SqlExpr a, SqlExpr b) {
            return SqlExpr.Call.of(SqlFn.AND, a, b);
        }

        private static SqlExpr or(SqlExpr a, SqlExpr b) {
            return SqlExpr.Call.of(SqlFn.OR, a, b);
        }

        static SqlSelect.Projection one() {
            return value("one", SqlType.Scalar.BIGINT, new SqlExpr.IntLit(1));
        }
    }

    /** A batch sent a statement at a time, all in one transaction of the program's. */
    private static final class InSteps extends Batch {

        /** This batch's number, in a table of the session's own: one row, or none where its request has landed. Every
         *  row a batch writes takes its number from here, so a request that comes again writes none. */
        private static final String NUMBER = "__batch";

        private final LandingInSteps landing;
        private final List<ExecutionPlan.Node> steps = new ArrayList<>();

        InSteps(Delivery delivery, LandingInSteps landing, SqlDialect dialect, ExecutionPlan.Target target) {
            super(delivery, dialect, target, LOCK, List.of(declared("ingest", plain(SqlDdl.ColumnType.Kind.VARCHAR), true),
                    LAST));
            this.landing = landing;
        }

        @Override
        List<ExecutionPlan.Node> steps() {
            landing.locks(ingest, Stream.concat(Stream.of(lock, metadata), landings.stream().map(Batch::kept)).toList())
                    .forEach(s -> effect("a lock", s));
            if (!zones.isEmpty()) {
                steps.add(new ExecutionPlan.Check(PlanMaker.sql(landing.known(zones), dialect, target)));
            }
            landings.forEach(this::read);
            makeTables();
            takeNumber();
            landings.forEach(this::land);
            SqlSelect answer = answer();
            steps.add(answering(answer, PlanMaker.sql(answer, dialect, target)));
            drop(NUMBER);
            return steps;
        }

        /** Each table that is missing, lite's own two and the datasets', one whose columns are another's refused. */
        private void makeTables() {
            if (schema() != null) {
                ddl(schema());
            }
            ddl(lock);
            ddl(metadata);
            for (Landing l : landings) {
                SqlDdl.CreateTable kept = kept(l);
                SqlDdl.CreateTable model = temporary("__made", kept.columns());
                landing.making(kept, model, l.change() instanceof Change.Append ? null : l.open()).forEach(s ->
                        effect("a table's making", s));
                steps.add(new ExecutionPlan.Check(PlanMaker.sql(landing.asDeclared(kept, model), dialect, target)));
                drop(model.table());
            }
        }

        /** The ingest's next number, taken in its row of {@link #LOCK} and held in {@link #NUMBER}, where this request has
         *  not landed. */
        private void takeNumber() {
            write(new SqlDml.InsertSelect(lock.schema(), LOCK, lock.quoting(), List.of("ingest", "batch_id"), Set.of(),
                    select(new SqlSource.Dual(), not(new SqlExpr.Exists(select(read(lock, "l"), ofIngest(),
                            List.of(one())))), List.of(value("ingest", SqlType.Scalar.VARCHAR, text(ingest)),
                                    value("batch_id", SqlType.Scalar.BIGINT, none())))));
            refuse(misplaced().toList());
            write(new SqlDml.CreateTempTableAs(NUMBER, select(read(lock, "l"), and(ofIngest(), not(landed(named()))),
                    List.of(value("batch_id", SqlType.Scalar.BIGINT, next())))));
            write(new SqlDml.Update(lock.schema(), LOCK, lock.quoting(), "l", Map.of(), List.of(new SqlDml.Update.Assignment(
                    "batch_id", false, next())), and(ofIngest(), numbered())));
        }

        private SqlExpr ofIngest() {
            return EqSame.ofThePlansOwn(column("l", "ingest"), text(ingest));
        }

        /** {@code l}'s file read into a table of the session's own. */
        private void read(Landing l) {
            // rows that are cleaned arrive in a table with no key: a key two of them have is no error there
            List<SqlDdl.Column> columns = !l.cleaning().ofRows() ? l.brought() : l.brought().stream().map(c ->
                    new SqlDdl.Column(c.name(), c.declaredQuoted(), c.type(), c.notNull(), false)).toList();
            steps.add(LoadPlanner.load(ExecutionPlan.Load.Cadence.AT_STEP, LoadSteps.delivered(l.file(), landing.staging(
                    temporary(l.arrived(), columns), l.change().compares() ? l.digest() : null, l.delivered())), target));
            if (l.cleaning().ofRows()) {
                waiting(l);
            }
        }

        /** {@code l}'s staged rows put with those its table keeps. */
        private void land(Landing l) {
            if (l.cleaning().ofRows()) {
                clean(l);
                refuse(twice(l).toList());
            }
            refuse(Stream.concat(empty(l), again(l)).toList());
            record(l);
            merge(l);
            drop(l.staged());
            if (l.cleaning().ofRows()) {
                drop(l.arrived());
            }
        }

        @Override
        void make(SqlDdl.CreateTable table) {
            ddl(table);
        }

        @Override
        SqlSource staged(Landing l) {
            return read(temporary(l.staged(), List.of()), "s");
        }

        private static SqlSource batch() {
            return read(temporary(NUMBER, List.of()), "b");
        }

        @Override
        SqlSource beside(SqlSource rows) {
            return cross(rows, batch());
        }

        @Override
        SqlExpr number() {
            return column("b", "batch_id");
        }

        @Override
        SqlExpr before() {
            return new SqlExpr.ScalarSubquery(select(batch(), null, List.of(value("batch_id", SqlType.Scalar.BIGINT,
                    minus(number(), new SqlExpr.IntLit(1))))));
        }

        @Override
        SqlExpr numbered() {
            return new SqlExpr.Exists(select(batch(), null, List.of(one())));
        }

        @Override
        Counts counts(Landing l) {
            return before(l);
        }

        private void ddl(SqlDdl statement) {
            effect("a table's making", dialect.render(statement));
        }

        private void drop(String temporary) {
            steps.add(new ExecutionPlan.Effect(PlanMaker.dropping(dialect, temporary, target), null));
        }

        private void effect(String what, String statement) {
            steps.add(new ExecutionPlan.Effect(PlanMaker.text(what, statement, target), null));
        }

        @Override
        void write(SqlDml statement) {
            steps.add(new ExecutionPlan.Update(PlanMaker.sql(statement, dialect, target), null));
        }

        @Override
        void ask(SqlSelect query) {
            steps.add(new ExecutionPlan.Check(PlanMaker.sql(query, dialect, target)));
        }
    }

    /** A batch sent as one text, after its files. A file that is not compared with the rows its table keeps is read straight
     *  into that table: its rows are then those of this batch. */
    private static final class InOneText extends Batch {

        private final LandingInOneText landing;
        private final List<LandingInOneText.Act> acts = new ArrayList<>();

        InOneText(Delivery delivery, LandingInOneText landing, SqlDialect dialect, ExecutionPlan.Target target) {
            super(delivery, dialect, target, lockOf(delivery.ingest()), List.of(LAST));
            this.landing = landing;
        }

        @Override
        List<ExecutionPlan.Node> steps() {
            LoadSteps.Builder files = new LoadSteps.Builder();
            landing.enters(schema(), landings.stream().map(InOneText::sent).toList()).forEach(files::statement);
            landings.forEach(l -> files.add(LoadSteps.sent(l.file(), landing.place(sent(l)))));

            if (!zones.isEmpty()) {
                acts.add(new LandingInOneText.Act.Zones(zones));
            }
            landings.forEach(this::read);
            acts.add(new LandingInOneText.Act.Own(metadata));
            landings.forEach(l -> acts.add(new LandingInOneText.Act.Kept(kept(l), l.laid(),
                    l.change() instanceof Change.Append ? null : l.open())));
            List<LandingInOneText.Act> before = gathered();
            // in the batch's turn: a version that must increase is asked of the rows the table keeps then
            landings.stream().filter(l -> l.cleaning().ofRows()).forEach(l -> {
                clean(l);
                refuse(twice(l).toList());
            });
            landings.forEach(l -> refuse(Stream.concat(l.waits() ? empty(l) : Stream.of(), again(l)).toList()));
            List<LandingInOneText.Act> asked = gathered();
            landings.forEach(this::land);

            SqlDml turn = new SqlDml.Update(lock.schema(), lock.table(), lock.quoting(), "l", Map.of(), List.of(
                    new SqlDml.Update.Assignment("batch_id", false, next())), null);
            SqlSelect number = select(read(lock, "l"), null, List.of(value("batch_id", SqlType.Scalar.BIGINT, new SqlExpr.Case(
                    Stream.concat(misplaced(), Stream.of(new SqlExpr.Case.When(not(landed(named())), column("l", "batch_id"))))
                            .toList(), null, SqlExpr.Reason.RAISE))));
            SqlSelect answer = answer();
            return List.of(LoadPlanner.load(ExecutionPlan.Load.Cadence.AT_STEP, files.build(), target), answering(answer,
                    PlanMaker.sql(landing.whole(new LandingInOneText.Batch(before, lock, turn, number, asked, gathered(),
                            answer)), dialect, target)));
        }

        /** What has been added to {@link #acts} since it was last asked. */
        private List<LandingInOneText.Act> gathered() {
            List<LandingInOneText.Act> all = List.copyOf(acts);
            acts.clear();
            return all;
        }

        private static LandingInOneText.Sent sent(Landing l) {
            return new LandingInOneText.Sent(l.arrived(), l.delivered(), l.brought());
        }

        @Override
        void make(SqlDdl.CreateTable table) {
            acts.add(new LandingInOneText.Act.Own(table));
        }

        /** {@code l}'s file checked, and its rows read into the session where they wait there. */
        private void read(Landing l) {
            if (l.delivered() instanceof BatchLanding.Delivered.Parquet
                    || l.delivered() instanceof BatchLanding.Delivered.Csv csv && csv.layout().named()) {
                acts.add(new LandingInOneText.Act.Header(sent(l)));
            }
            if (l.waits()) {
                acts.add(new LandingInOneText.Act.Staged(sent(l), l.digest()));
                if (l.cleaning().ofRows()) {
                    waiting(l);
                } else {
                    refuse(twice(l).toList());
                }
            }
        }

        private void land(Landing l) {
            if (!landing.readsIntoATable()) {
                record(l);
                merge(l);
                return;
            }
            if (l.waits()) {
                merge(l);
            } else {
                acts.add(new LandingInOneText.Act.Copied(sent(l), kept(l), added(l)));
                refuse(Stream.concat(twice(l), empty(l)).toList());
                if (l.change() instanceof Change.Milestoned m) {
                    close(l, m, and(open(), SqlExpr.Call.of(SqlFn.LESS, column("t", IngestWords.LAKE_IN_ID), number())));
                }
            }
            record(l);
        }

        @Override
        SqlSource staged(Landing l) {
            return l.waits() ? read(temporary(l.staged(), List.of()), "s") : its(l);
        }

        /** The rows this batch has added to {@code l}'s table, as {@code s}. */
        private SqlSource its(Landing l) {
            return rows(l, EqSame.ofThePlansOwn(column("x", IngestWords.LAKE_IN_ID), number()));
        }

        /** The rows of {@code l}'s table where {@code where}, as {@code s}: each of its own columns by its name in a file, and
         *  the batch it came in. */
        private static SqlSource rows(Landing l, @Nullable SqlExpr where) {
            return new SqlSource.Subselect(select(read(kept(l), "x"), where, Stream.concat(l.own().stream().map(c ->
                    new SqlSelect.Projection(SqlExpr.Column.physical("x", c.name(), c.declaredQuoted()), c.name(), null)),
                    Stream.of(value(IngestWords.LAKE_IN_ID, SqlType.Scalar.BIGINT, column("x", IngestWords.LAKE_IN_ID))))
                    .toList()), "s", null);
        }

        /** {@inheritDoc} A file read straight into its table has not been read as this is asked. The rows its last batch wrote
         *  tell its scope where they are all it brought; where that one compared them and left some as they were, theirs may
         *  be any. */
        @Override
        Stream<SqlSelect> changed(Landing l, Change.Milestoned m, SqlExpr since) {
            if (l.waits() || m.scope().isEmpty()) {
                return super.changed(l, m, since);
            }
            SqlExpr wrote = new SqlExpr.Exists(select(rows(l, null), and(EqSame.ofThePlansOwn(staged(IngestWords.LAKE_IN_ID),
                    inner("f", "batch")), same(l.scope(m))), List.of(one())));
            SqlSource last = last(l, value("left", SqlType.Scalar.BIGINT, minus(minus(statistic("incomingRecordCount"),
                    statistic("rowsInserted")), statistic("rowsUpdated"))));
            return Stream.of(select(cross(last(l), read(kept(l), "t")), and(since, wrote), List.of(one())),
                    select(cross(last, read(kept(l), "t")), and(since, SqlExpr.Call.of(SqlFn.GREATER, inner("f", "left"),
                            none())), List.of(one())));
        }

        /** {@inheritDoc} What the table is sorted by of them, each by itself: it tells the database what files of its own to
         *  leave alone. */
        @Override
        SqlExpr among(Landing l, List<SqlDdl.Column> shared, SqlExpr row, SqlSource rows) {
            return l.laid().stream().filter(p -> shared.contains(p.column())).map(p -> EqSame.ofThePlansOwn(its(p,
                    SqlExpr.Column.physical("t", p.column().name(), p.column().declaredQuoted())), select(rows, null,
                            List.of(new SqlSelect.Projection(its(p, staged(p.column().name())), p.column().name(), null)))))
                    .reduce(row, Batch::and);
        }

        /** {@inheritDoc} As its model has the table sorted, a day's by the time itself last: a file of the database's own
         *  then holds a few of the values, not some of every one. */
        @Override
        List<SqlSelect.SortKey> inOrder(Landing l) {
            List<BatchLanding.Part> by = l.order().isEmpty() ? List.of() : l.laid();
            return Stream.concat(by.stream().map(p -> its(p, staged(p.column().name()))), by.stream().filter(
                    BatchLanding.Part::day).map(p -> staged(p.column().name()))).map(SqlSelect.SortKey::asc).toList();
        }

        private static SqlExpr its(BatchLanding.Part part, SqlExpr value) {
            return part.day() ? new SqlExpr.Cast(value, SqlType.Scalar.DATE, SqlExpr.Reason.OPERATOR) : value;
        }

        @Override
        SqlSource beside(SqlSource rows) {
            return rows;
        }

        @Override
        SqlExpr number() {
            return LandingInOneText.NUMBER;
        }

        @Override
        SqlExpr before() {
            return minus(number(), new SqlExpr.IntLit(1));
        }

        @Override
        SqlExpr numbered() {
            return SqlExpr.Call.of(SqlFn.IS_NOT_NULL, number());
        }

        /** {@inheritDoc} Counted after the change, by what this batch wrote: its number on each row it added, and the one before
         *  on each it ended. Where every file's rows wait in the session, before it, from them: to look for what it wrote the
         *  database may read all its table keeps. */
        @Override
        Counts counts(Landing l) {
            if (!landing.readsIntoATable()) {
                return before(l);
            }
            SqlSource brought = tally("c", staged(l), null, List.of(counted("n")));
            SqlExpr n = inner("c", "n");
            if (l.change() instanceof Change.Append) {
                return new Counts(brought, n, n, none(), none());
            }
            SqlSource added = tally("a", its(l), null, List.of(counted("n")));
            SqlSource ended = tally("e", new SqlSource.Join(read(kept(l), "t"), its(l), SqlSource.Join.Kind.LEFT, same(l.key())),
                    EqSame.ofThePlansOwn(column("t", IngestWords.LAKE_OUT_ID), before()), List.of(counted("n"),
                            counted("again", staged(l.key().getFirst().name()))));
            SqlExpr again = inner("e", "again");
            return new Counts(cross(cross(brought, added), ended), n, minus(inner("a", "n"), again), again,
                    minus(inner("e", "n"), again));
        }

        @Override
        void write(SqlDml statement) {
            acts.add(new LandingInOneText.Act.Changed(statement));
        }

        @Override
        void ask(SqlSelect query) {
            acts.add(new LandingInOneText.Act.Asked(query));
        }
    }
}
