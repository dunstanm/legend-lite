// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.protocol.Protocol;
import com.legend.protocol.TypeExpression;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A {@code ###Lakehouse} Ingest as the model holds it (docs/DEEPHAVEN_TABLES_AND_SOURCES_2026_10_29.md §3a; the
 * declared extension LITE-DESIGN-lakehouse): where datasets land, how their rows arrive and how they land, kept as the
 * protocol record the parser or the reader made.
 *
 * <p>An ingest makes a database of its own, as Legend's does (legend-studio's round-trip fixtures call them
 * "ingest-generated databases"): {@link #database} -- one table for each dataset, in the schema the dataset group
 * names, else the default one. A store's {@code include Ingest x::Y} includes that database, so a mapping reads a
 * dataset as any table. A dataset whose columns are written out takes them as written; one made by a plain read of
 * another store's table ({@code |#>{db::Topics."tp.trades"}#}, every stream and pull of the desk) takes that table's
 * columns, so nothing is written twice. Every other function makes a materialized view ({@link #isView}), whose
 * columns are its function's: they are typed when something first reads the view, never here, so a view has no table
 * in this database (docs/designs/2026-12-24-materialized-views-and-availability.md, step 2).
 *
 * <p>The checks the design's §7 asks of an ingest run here, where its tables are made: a dataset's key and its
 * partitions are among its columns, a batch milestoned dataset has a key, a {@code retention} is only on appended data,
 * a pulled dataset is a query of another store, a delete indicator's field is each of the ingest's datasets' and none is
 * appended, a share of rows to keep is of a dataset given whole. A batch milestoned dataset lands with upstream's three
 * columns after its own -- {@code LAKE_DIGEST} VARCHAR(64), {@code LAKE_IN_ID} and {@code LAKE_OUT_ID} BIGINT, none null
 * (legend-studio's lakehouse Cube round trip) -- its latest rows {@code LAKE_OUT_ID = 999999999}
 * (docs/DEPLOYMENT_DESIGN_2026_11_14.md §5). Its table may hold a key's every version, so the table's key is the
 * dataset's with {@code LAKE_IN_ID}, as legend-engine's own tests declare theirs. Business temporal milestoning adds two
 * more columns lite does not make yet: refused by name.
 */
public record IngestDefinition(String qualifiedName, Protocol.PIngest ingest) implements PackageableElement {

    /** The record a history target keeps of every batch it lands, a row for each dataset in each batch: legend-engine's
     *  loader's table, by its name and its nine columns, which {@code #I{ingest.DATASET|metadata}#} reads
     *  (docs/designs/2026-12-22-lakehouse-end-to-end.md, step 2). Its key is a table and its batch. It sits in the schema
     *  its ingest's tables are in. */
    public static final DatabaseDefinition.TableDefinition BATCH_RECORDS = new DatabaseDefinition.TableDefinition(
            "batch_metadata", List.of(
                    new DatabaseDefinition.ColumnDefinition("table_name", new RelationalDataType.Varchar(255), true, true),
                    new DatabaseDefinition.ColumnDefinition("batch_start_ts_utc", new RelationalDataType.Timestamp(), false,
                            false),
                    new DatabaseDefinition.ColumnDefinition("batch_end_ts_utc", new RelationalDataType.Timestamp(), false,
                            false),
                    new DatabaseDefinition.ColumnDefinition("batch_status", new RelationalDataType.Varchar(32), false, false),
                    new DatabaseDefinition.ColumnDefinition("table_batch_id", new RelationalDataType.BigInt(), true, true),
                    new DatabaseDefinition.ColumnDefinition("ingest_request_id", new RelationalDataType.Varchar(64), false,
                            false),
                    new DatabaseDefinition.ColumnDefinition("batch_source_info", new RelationalDataType.Json(), false, false),
                    new DatabaseDefinition.ColumnDefinition("additional_metadata", new RelationalDataType.Json(), false,
                            false),
                    new DatabaseDefinition.ColumnDefinition("batch_statistics", new RelationalDataType.Json(), false,
                            false)));

    /** The dates every table an ingest makes keeps, a view's too: its batches, in the two columns a history target gives
     *  an appended table as well, whose own read shows neither. */
    public static final DatabaseDefinition.TableDefinition.Milestoning KEPT_BY_BATCH =
            new DatabaseDefinition.TableDefinition.Milestoning(null, null,
                    new DatabaseDefinition.TableDefinition.Milestoning.Batches(com.legend.protocol.IngestWords.LAKE_IN_ID,
                            com.legend.protocol.IngestWords.LAKE_OUT_ID), List.of());

    /** The members of a batch record's {@code additional_metadata} that say whose rows its table holds: the ingest, by
     *  its full name, and the dataset, by its own. */
    public static final String RECORDED_INGEST = "ingest";
    public static final String RECORDED_DATASET = "dataset";

    /** The member of a batch record's {@code additional_metadata} that holds what the batch says of itself: a document of
     *  the class its ingest names ({@code batchAttributesType}). */
    public static final String RECORDED_ATTRIBUTES = "batch_attributes";

    /** The profile a model declares ({@code Profile lake::landing { tags: [keepAtLeast]; }}) to say of an ingest what no
     *  field of it does, and its one tag: the least share of a table's rows that a snapshot leaves. */
    public static final String LANDING = "lake::landing";
    public static final String KEEP_AT_LEAST = "keepAtLeast";

    /** What a {@link #KEEP_AT_LEAST} says: a share in percent, of the {@code dataset} it names or of every one. */
    private record Kept(@com.legend.base.Nullable String dataset, int percent) {

        private static final java.util.regex.Pattern WRITTEN = java.util.regex.Pattern.compile(
                "(?:(.*\\S)\\s+)?(100|[1-9]?[0-9])%");
    }

    /** Where a dataset made by a read of another table finds that table: the store's tables through its includes. */
    @FunctionalInterface
    public interface TableLookup {
        /** {@code schema} null for a table named without one; both names bare (their quotes off). */
        Optional<DatabaseDefinition.TableDefinition> find(String database, @com.legend.base.Nullable String schema,
                String table);
    }

    /** The write mode a dataset lands by, on the wire: its own, else the ingest's; null when neither says. */
    public @com.legend.base.Nullable String writeModeOf(Protocol.PIngestDataset d) {
        return d.writeMode() != null ? d.writeMode() : ingest.writeMode();
    }

    /** The least share, in percent, of the rows {@code d}'s table has that a snapshot of it leaves: what a tag says of it
     *  by its name, else what one says of every dataset; null where none does. */
    public @com.legend.base.Nullable Integer keepsAtLeast(Protocol.PIngestDataset d) {
        Integer every = null;
        for (Kept k : kept()) {
            if (d.name().equals(k.dataset())) {
                return k.percent();
            }
            every = k.dataset() == null ? Integer.valueOf(k.percent()) : every;
        }
        return every;
    }

    private List<Kept> kept() {
        List<Kept> all = new ArrayList<>();
        for (Protocol.PTaggedValue tv : ingest.taggedValues()) {
            if (tv.tag().profile().equals(LANDING) && tv.tag().value().equals(KEEP_AT_LEAST)) {
                java.util.regex.Matcher written = Kept.WRITTEN.matcher(tv.value());
                if (!written.matches()) {
                    throw new IllegalArgumentException(tagged(tv.value()) + ": it is a share of a table's rows, 0% to 100%,"
                            + " after a dataset's name where it is of that one alone ('50%', 'TRADES 0%')");
                }
                all.add(new Kept(written.group(1), Integer.parseInt(written.group(2))));
            }
        }
        return all;
    }

    private String tagged(String value) {
        return "the ingest '" + qualifiedName + "' is tagged " + LANDING + "." + KEEP_AT_LEAST + " = '" + value + "'";
    }

    /** Refused by name: a share of a dataset the ingest has not, one said twice, and one that would guard nothing, of
     *  what no load or refresh gives whole. {@code changes}: the views known to give only what is new or has changed,
     *  which their functions say as they are planned, and no sooner. */
    public void checkKept(java.util.function.Predicate<Protocol.PIngestDataset> isView, java.util.Set<String> changes) {
        List<String> whole = ingest.datasets().stream().filter(d -> "batch_milestoned".equals(writeModeOf(d))
                && (isView.test(d) ? !changes.contains(d.name()) : ingest.readMode() != null && ingest.readMode().kind()
                        .equals("Snapshot"))).map(Protocol.PIngestDataset::name).toList();
        java.util.Set<String> said = new java.util.HashSet<>();
        for (Kept k : kept()) {
            String as = tagged((k.dataset() == null ? "" : k.dataset() + " ") + k.percent() + "%");
            if (k.dataset() != null && ingest.datasets().stream().noneMatch(d -> d.name().equals(k.dataset()))) {
                throw new IllegalArgumentException(as + ", and has no dataset '" + k.dataset() + "'");
            }
            if (!said.add(Objects.requireNonNullElse(k.dataset(), ""))) {
                throw new IllegalArgumentException(as + ", and says another share of " + (k.dataset() == null
                        ? "every dataset" : "that dataset"));
            }
            if (k.dataset() == null ? whole.isEmpty() : !whole.contains(k.dataset())) {
                throw new IllegalArgumentException(as + ", and " + (k.dataset() == null ? "none of its datasets is" : "that"
                        + " dataset is not") + " given whole (a snapshot, or a view that does not read |incoming, landed"
                        + " BatchMilestoned): any other delivery says only what is new or has changed");
            }
        }
    }

    /** Whether a load or a refresh of what this ingest's views read goes on to refresh them. */
    public boolean autoTriggers() {
        return Boolean.TRUE.equals(ingest.autoTrigger());
    }

    /** Whether {@code d} is a materialized view: made by a function other than a plain read of a table no ingest makes.
     *  {@code ingestMakes}: whether an ingest makes the table a read names, as the read's store finds it. A plain read
     *  of an ingest's table is a view, of every row. */
    public static boolean isView(Protocol.PIngestDataset d, java.util.function.Predicate<TableRead> ingestMakes) {
        if (!(d.source() instanceof Protocol.PIngestFunction)) {
            return false;
        }
        TableRead read = tableRead(d);
        return read == null || ingestMakes.test(read);
    }

    /** Whether a read of {@code table} ({@code D}, or {@code SCHEMA.D}) of this ingest names one of its datasets, a view
     *  among them: by what the ingest declares, whether or not its database is made yet. */
    public boolean makes(String table) {
        return dataset(table).isPresent();
    }

    /** The dataset a read of {@code table} ({@code D}, or {@code SCHEMA.D}) of this ingest names. */
    public Optional<Protocol.PIngestDataset> dataset(String table) {
        return ingest.datasets().stream().filter(d -> names(d, table)).findFirst();
    }

    private boolean names(Protocol.PIngestDataset d, String table) {
        String group = ingest.datasetGroup();
        return table.equals(d.name()) || table.equals((group == null ? "default" : group) + "." + d.name());
    }

    /** A materialized view: its ingest and its dataset. */
    public record View(IngestDefinition ingest, Protocol.PIngestDataset dataset) {

        /** Its name as a refusal says it: {@code ingest.VIEW}. */
        public String name() {
            return ingest.qualifiedName() + "." + dataset.name();
        }

        public com.legend.protocol.spec.LambdaFunction function() {
            return ((Protocol.PIngestFunction) dataset.source()).function();
        }

        /** Its table as a reference carries it: after its ingest's dataset group, where it names one. */
        public String table() {
            String group = ingest.ingest().datasetGroup();
            return group == null ? dataset.name() : group + "." + dataset.name();
        }

        /** Whether a read of {@code table} ({@code VIEW}, or {@code SCHEMA.VIEW}) of its ingest names it. */
        public boolean named(String table) {
            return ingest.names(dataset, table);
        }
    }

    /** A read of another store's table: the store, the schema if one is written, the table -- the names bare, as
     *  the store declares them ({@code "tp.trades"} is the table {@code tp.trades}). */
    public record TableRead(String database, @com.legend.base.Nullable String schema, String table) {
        /** The table as a store is asked for it: {@code T}, or {@code SCHEMA.T}. */
        public String name() {
            return schema == null ? table : schema + "." + table;
        }
    }

    /** The table a dataset made by a plain read reads, or null for any other source. */
    public static @com.legend.base.Nullable TableRead tableRead(Protocol.PIngestDataset d) {
        if (!(d.source() instanceof Protocol.PIngestFunction f) || !f.function().parameters().isEmpty()
                || f.function().body().size() != 1
                || !(f.function().body().get(0) instanceof com.legend.protocol.spec.AppliedFunction call)) {
            return null;
        }
        return tableRead(call);
    }

    /** The table a call reads when it is a table reference ({@code #>{db.table}#}), or null for any other call. */
    public static @com.legend.base.Nullable TableRead tableRead(com.legend.protocol.spec.AppliedFunction call) {
        if (!call.isTableReference() || call.parameters().size() != 2
                || !(call.parameters().get(0) instanceof com.legend.protocol.spec.PackageableElementPtr db)
                || !(call.parameters().get(1) instanceof com.legend.protocol.spec.CString table)) {
            return null;
        }
        List<String> parts = RelationalIdentifier.parts(table.value());
        if (parts.size() > 2) {
            return null;
        }
        String last = RelationalIdentifier.bare(parts.get(parts.size() - 1));
        return new TableRead(db.fullPath(), parts.size() == 2 ? RelationalIdentifier.bare(parts.get(0)) : null, last);
    }

    /** The database this ingest makes, its tables' columns and keys; refused by name where the design's checks fail. A
     *  dataset that reads another store's table takes its key as it takes its columns, the table's, unless it writes
     *  its own ({@code pk=}; docs/DEPLOYMENT_DESIGN_2026_11_14.md §4). A view ({@link #isView}, by {@code ingestMakes})
     *  has no table here: what can be said of one without its columns is checked, the rest where its function is
     *  typed. */
    public DatabaseDefinition database(TableLookup tables, java.util.function.Predicate<TableRead> ingestMakes) {
        boolean pull = ingest.schedule() != null;
        if (ingest.barrier() != null) {
            String its = "the ingest '" + qualifiedName + "' has a barrier";
            if (ingest.datasets().stream().noneMatch(d -> isView(d, ingestMakes))) {
                throw new IllegalArgumentException(its + ", and no materialized view that waits for it");
            }
            if (ingest.barrier().parameters().size() != 1) {
                throw new IllegalArgumentException(its + " of " + ingest.barrier().parameters().size() + " parameters: it takes"
                        + " one, the newest batch of each ingest its views read ({latest | ...})");
            }
        }
        checkKept(d -> isView(d, ingestMakes), java.util.Set.of());
        Protocol.PIngestDeleteIndicator delete = ingest.readMode() == null ? null : ingest.readMode().deleteIndicator();
        List<DatabaseDefinition.TableDefinition> made = new ArrayList<>();
        for (Protocol.PIngestDataset d : ingest.datasets()) {
            String mode = writeModeOf(d);
            String where = "the ingest '" + qualifiedName + "''s dataset '" + d.name() + "'";
            if ("batch_milestoned_business_temporal".equals(mode)) {
                throw new IllegalArgumentException(where + " is batch milestoned business temporal: the LAKE_FROM and"
                        + " LAKE_THRU columns it lands with are not made yet");
            }
            boolean milestoned = "batch_milestoned".equals(mode);
            if (d.retention() != null && !"append_only".equals(mode)) {
                throw new IllegalArgumentException(where + " keeps a retention, which only appended data has"
                        + " (writeMode=AppendOnly)");
            }
            if (delete != null && !milestoned) {
                throw new IllegalArgumentException(where + " is not batch milestoned, so a delete indicator has no key"
                        + " to remove: an ingest with deletes lands its datasets BatchMilestoned");
            }
            List<String> key = d.primaryKey();
            List<DatabaseDefinition.ColumnDefinition> read = new ArrayList<>();
            switch (d.source()) {
                case Protocol.PIngestColumns written -> {
                    if (pull) {
                        throw new IllegalArgumentException(where + " is pulled, so it is a query of the source's"
                                + " store (|#>{db.table}#), not columns written out");
                    }
                    for (TypeExpression.Column c : written.columns()) {
                        read.add(new DatabaseDefinition.ColumnDefinition(c.name(), columnType(where, c), false,
                                notNull(where, c)));
                    }
                }
                case Protocol.PIngestFunction f -> {
                    if (isView(d, ingestMakes)) {
                        if (!f.function().parameters().isEmpty()) {
                            throw new IllegalArgumentException(where + " is a materialized view whose function takes"
                                    + " parameters: a view is computed with none");
                        }
                        if (milestoned && key.isEmpty()) {
                            throw new IllegalArgumentException(where + " is batch milestoned and names no key (pk=["
                                    + " ... ]): its versions are each key's");
                        }
                        continue;
                    }
                    TableRead source = Objects.requireNonNull(tableRead(d));
                    DatabaseDefinition.TableDefinition table = tables.find(source.database(), source.schema(),
                                    source.table())
                            .orElseThrow(() -> new IllegalArgumentException(where + " reads the table '"
                                    + (source.schema() == null ? "" : source.schema() + ".") + source.table() + "' of '"
                                    + source.database() + "', which it does not declare"));
                    read.addAll(table.columns());
                    if (key.isEmpty()) {
                        key = table.columns().stream().filter(DatabaseDefinition.ColumnDefinition::primaryKey)
                                .map(DatabaseDefinition.ColumnDefinition::name).toList();
                    }
                }
            }
            List<String> keyOf = key;
            for (String k : keyOf) {
                tellsRows(read, k, where + "'s key '" + k + "'");
            }
            for (String p : d.ingestPartitionColumns()) {
                tellsRows(read, p, where + "'s partition '" + p + "'");
            }
            for (String s : d.storageLayoutClusterColumns()) {
                tellsRows(read, s, where + " is sorted by '" + s + "' (storageLayoutClusterColumns), which");
            }
            if (milestoned && keyOf.isEmpty()) {
                throw new IllegalArgumentException(where + " is batch milestoned and names no key (pk=[ ... ], or the"
                        + " read table's primary key): its versions are each key's");
            }
            // a delivery may mark its deletes in a field beside the columns written out; a table read has no other
            if (delete != null && d.source() instanceof Protocol.PIngestFunction
                    && read.stream().noneMatch(c -> c.name().equals(delete.deleteField()))) {
                throw new IllegalArgumentException(where + " has no column '" + delete.deleteField() + "', the field"
                        + " its ingest's delete indicator reads");
            }
            if (delete != null && read.stream().anyMatch(c -> c.name().equals(delete.deleteField()))) {
                tellsRows(read, delete.deleteField(), where + "'s delete field '" + delete.deleteField() + "'");
            }
            for (int i = 0; i < d.preprocessors().size(); i++) {
                Protocol.PIngestPreprocessor p = d.preprocessors().get(i);
                String word = com.legend.protocol.IngestWords.wordOf(p);
                if (d.preprocessors().subList(0, i).stream().anyMatch(q -> com.legend.protocol.IngestWords.wordOf(q)
                        .equals(word))) {
                    throw new IllegalArgumentException(where + " names the preprocessor " + word + " twice");
                }
                if (p instanceof Protocol.PIngestTakeMaxVersionFieldRecord highest && highest.versionField() != null) {
                    orders(read, highest.versionField(), where + "'s version field '" + highest.versionField() + "'");
                }
            }
            if (milestoned) {
                for (String lake : com.legend.protocol.IngestWords.MILESTONES) {
                    if (read.stream().anyMatch(c -> c.name().equals(lake))) {
                        throw new IllegalArgumentException(where + " declares the column '" + lake + "', which its"
                                + " batch milestoning adds");
                    }
                }
            }
            made.add(table(d.name(), read, keyOf, milestoned));
        }
        // the model's layout (FromProtocol.toDatabaseDefinition): a schema is recorded only when named -- the dataset
        // group -- and the flat list holds every table, the bare-name lookup's mirror
        List<DatabaseDefinition.SchemaDefinition> schemas = ingest.datasetGroup() == null ? List.of()
                : List.of(new DatabaseDefinition.SchemaDefinition(ingest.datasetGroup(), made, List.of(), List.of()));
        return new DatabaseDefinition(qualifiedName, List.of(), schemas, made, List.of(), List.of(), List.of(),
                List.of(), List.of());
    }

    /** The table of the dataset {@code name}: {@code own}, its own columns, those of {@code key} its key's, then the
     *  three its batch milestoning adds. A view's is made so where it is landed, of its function's columns. */
    public static DatabaseDefinition.TableDefinition table(String name, List<DatabaseDefinition.ColumnDefinition> own,
            List<String> key, boolean milestoned) {
        List<DatabaseDefinition.ColumnDefinition> columns = new ArrayList<>();
        for (DatabaseDefinition.ColumnDefinition c : own) {
            columns.add(new DatabaseDefinition.ColumnDefinition(c.name(), c.dataType(), key.contains(c.name()),
                    c.notNull(), c.quoted()));
        }
        if (milestoned) {
            columns.add(new DatabaseDefinition.ColumnDefinition(com.legend.protocol.IngestWords.LAKE_DIGEST,
                    new RelationalDataType.Varchar(64), false, true));
            columns.add(new DatabaseDefinition.ColumnDefinition(com.legend.protocol.IngestWords.LAKE_IN_ID,
                    new RelationalDataType.BigInt(), true, true));
            columns.add(new DatabaseDefinition.ColumnDefinition(com.legend.protocol.IngestWords.LAKE_OUT_ID,
                    new RelationalDataType.BigInt(), false, true));
        }
        return new DatabaseDefinition.TableDefinition(name, columns, KEPT_BY_BATCH, false);
    }

    private static boolean notNull(String where, TypeExpression.Column c) {
        if (!(c.multiplicity() instanceof com.legend.protocol.Multiplicity.Concrete m)
                || m.upperBound() == null || m.upperBound() != 1 || m.lowerBound() > 1) {
            throw new IllegalArgumentException(where + "'s column '" + c.name() + "' holds more than one value: a"
                    + " table's column holds one ([1] or [0..1])");
        }
        return m.lowerBound() == 1;
    }

    private static final String PRECISE = "meta::pure::precisePrimitives::";


    /** {@code name} is one of {@code columns} that rows are told or sorted by: a document is written in many ways, and one
     *  database compares it by its text where another compares what it says. */
    private static void tellsRows(List<DatabaseDefinition.ColumnDefinition> columns, String name, String as) {
        DatabaseDefinition.ColumnDefinition column = columns.stream().filter(c -> c.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(as + " is not one of its columns"));
        if (column.dataType() instanceof RelationalDataType.SemiStructured
                || column.dataType() instanceof RelationalDataType.Json) {
            throw new IllegalArgumentException(as + " is a document (Variant), which rows are not told or sorted by");
        }
    }

    /** {@code name} is one of {@code columns} that a key's rows are put in order by: one every database orders alike, a
     *  text being ordered by each its own way, with a value in every row. */
    private static void orders(List<DatabaseDefinition.ColumnDefinition> columns, String name, String as) {
        DatabaseDefinition.ColumnDefinition column = columns.stream().filter(c -> c.name().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(as + " is not one of its columns"));
        boolean ordered = switch (column.dataType()) {
            case RelationalDataType.BigInt t -> true;
            case RelationalDataType.Integer_ t -> true;
            case RelationalDataType.SmallInt t -> true;
            case RelationalDataType.TinyInt t -> true;
            case RelationalDataType.Decimal t -> true;
            case RelationalDataType.Numeric t -> true;
            case RelationalDataType.Timestamp t -> true;
            case RelationalDataType.Date_ t -> true;
            case RelationalDataType.Float_ t -> false;
            case RelationalDataType.Double_ t -> false;
            case RelationalDataType.Real t -> false;
            case RelationalDataType.Bit t -> false;
            case RelationalDataType.Varchar t -> false;
            case RelationalDataType.Char_ t -> false;
            case RelationalDataType.Binary t -> false;
            case RelationalDataType.Varbinary t -> false;
            case RelationalDataType.Time t -> false;
            case RelationalDataType.TimestampNs t -> false;
            case RelationalDataType.Distinct t -> false;
            case RelationalDataType.Other t -> false;
            case RelationalDataType.SemiStructured t -> false;
            case RelationalDataType.Json t -> false;
            case RelationalDataType.Array t -> false;
            case RelationalDataType.Object_ t -> false;
        };
        if (!ordered) {
            throw new IllegalArgumentException(as + " is typed " + RelationalDataType.sqlText(column.dataType())
                    + ": a version is a whole number, a decimal, a date or a time");
        }
        if (!column.notNull()) {
            throw new IllegalArgumentException(as + " may be empty: a row with no version has no place among its key's"
                    + " (write the column [1])");
        }
    }

    /**
     * A written column's table type: Legend's precise primitives (meta::pure::precisePrimitives) as their relational
     * types, and the Pure types that name one exactly -- {@code Boolean} a BIT, {@code StrictDate} a DATE, {@code
     * DateTime} a TIMESTAMP, {@code String} a VARCHAR of no bound (the model's own reading of a bare VARCHAR). A type
     * that names no width ({@code Integer}, {@code Float}, {@code Number}, {@code Decimal} without its precision) is
     * refused by name, with the precise types to write.
     */
    private static RelationalDataType columnType(String where, TypeExpression.Column c) {
        String name;
        List<com.legend.protocol.spec.ValueSpecification> args;
        switch (c.type()) {
            case TypeExpression.NameRef n -> {
                name = n.name();
                args = List.of();
            }
            case TypeExpression.Generic g when g.arguments().isEmpty() && g.multiplicityArguments().isEmpty() -> {
                name = g.name();
                args = g.typeVariableValues();
            }
            default -> throw new IllegalArgumentException(where + "'s column '" + c.name() + "' has a type a table's"
                    + " column cannot hold");
        }
        String bare = name.startsWith(PRECISE) ? name.substring(PRECISE.length()) : name;
        int[] n = new int[args.size()];
        for (int i = 0; i < n.length; i++) {
            if (!(args.get(i) instanceof com.legend.protocol.spec.CInteger ci)) {
                throw new IllegalArgumentException(where + "'s column '" + c.name() + "': " + bare
                        + " takes whole numbers");
            }
            n[i] = ci.value().intValue();
        }
        RelationalDataType t = switch (bare) {
            case "TinyInt" -> n.length == 0 ? new RelationalDataType.TinyInt() : null;
            case "SmallInt" -> n.length == 0 ? new RelationalDataType.SmallInt() : null;
            case "Int" -> n.length == 0 ? new RelationalDataType.Integer_() : null;
            case "BigInt" -> n.length == 0 ? new RelationalDataType.BigInt() : null;
            case "Float4" -> n.length == 0 ? new RelationalDataType.Float_() : null;
            case "Double" -> n.length == 0 ? new RelationalDataType.Double_() : null;
            case "Varchar" -> n.length == 1 ? new RelationalDataType.Varchar(n[0]) : null;
            case "Decimal" -> n.length == 2 ? new RelationalDataType.Decimal(n[0], n[1]) : null;
            case "Numeric" -> n.length == 2 ? new RelationalDataType.Numeric(n[0], n[1]) : null;
            case "Timestamp", "DateTime" -> n.length == 0 ? new RelationalDataType.Timestamp() : null;
            case "Date", "StrictDate" -> n.length == 0 ? new RelationalDataType.Date_() : null;
            case "Boolean" -> n.length == 0 ? new RelationalDataType.Bit() : null;
            case "Variant", "meta::pure::metamodel::variant::Variant" ->
                    n.length == 0 ? new RelationalDataType.SemiStructured() : null;
            case "String" -> n.length == 0 ? new RelationalDataType.Varchar(Integer.MAX_VALUE) : null;
            default -> throw new IllegalArgumentException(where + "'s column '" + c.name() + "' is typed " + bare
                    + ", which names no table type: write TinyInt, SmallInt, Int, BigInt, Float4, Double,"
                    + " Varchar(n), Decimal(p, s), Numeric(p, s), Timestamp, StrictDate, Boolean, Variant or String");
        };
        if (t == null) {
            throw new IllegalArgumentException(where + "'s column '" + c.name() + "' writes " + bare + " with "
                    + n.length + " value(s) in parentheses");
        }
        return t;
    }
}
