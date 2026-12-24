// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.executionplan.ExecutionPlan;
import com.legend.model.DatabaseDefinition;
import com.legend.protocol.Protocol;
import com.legend.sql.dialect.HostOperation;
import com.legend.sql.dialect.HostOperations;
import com.legend.sql.dialect.SqlDialect;

import java.util.HashSet;
import java.util.List;

/**
 * INGEST PLANS (docs/DESK_DATA_ROADMAP_2026_10_29.md C0; the user's go of 2026-11-14): how a dataset's rows land in a
 * host's database, planned ONCE from the ingest's own declaration and run by the host for every batch -- the platform's
 * answer to main's total wall (data enters a database only through a planned load) for rows that keep arriving. Three
 * HOST_SESSION loads, each a plan:
 *
 * <ul>
 *   <li><b>make</b>: the table as the ingest declares it, empty, a milestoned one keyed by the dataset's own key;</li>
 *   <li><b>land</b>: one batch -- the value the host holds under {@code held}, attached by name as the planner's own
 *   relation (the host holds it, the plan never does), put in by the dataset's write mode ({@code append_only} an insert
 *   from it, {@code batch_milestoned} kept current an upsert: each key's last row of the batch replacing the table's
 *   version, its milestoning columns computed by the database, a row the ingest's delete indicator marks removing its
 *   key; docs/DEPLOYMENT_DESIGN_2026_11_14.md §5) and by the ingest's read mode (a {@code Snapshot} is the whole set:
 *   the table replaced, an appended one emptied first, a milestoned one losing every key the snapshot does not hold; of
 *   a partitioned dataset, the whole set of the partitions its rows are in, which alone are replaced), the attached
 *   copy dropped before and after;</li>
 *   <li><b>keep</b>, where the dataset keeps a retention: {@code LastRows(n)} the rows older than the latest n by arrival
 *   deleted, run when a tenth of n has arrived since the last ({@link Plans#keepEvery}, data the host reads).</li>
 * </ul>
 *
 * The host writes no statement and knows no write mode. A table no ingest makes, a write mode or a retention the
 * database cannot land, is refused by name.
 */
public final class IngestPlanner {

    private IngestPlanner() {
    }

    /** The three plans of one dataset's landing, and how many rows arrive between two runs of {@code keep} (null with
     *  it, for a dataset that keeps everything). */
    public record Plans(ExecutionPlan make, ExecutionPlan land, @com.legend.base.Nullable ExecutionPlan keep,
            @com.legend.base.Nullable Long keepEvery) {
        public Plans {
            if ((keep == null) != (keepEvery == null)) {
                throw new IllegalArgumentException("a keep plan runs at a cadence, and a cadence is a keep plan's");
            }
        }
    }

    /** The relation a batch is attached as, before it is put in: the planner's own name, one a table. */
    static String landingOf(String table) {
        return "__land_" + table;
    }

    /**
     * The plans that land rows in {@code table.schema().table()} of {@code table.database()} -- a table an ingest's
     * dataset makes, reached from that database through its includes ({@code include Ingest x::Y}) -- on a database
     * {@code dialect} writes, each batch attached under {@code held}.
     */
    public static Plans plans(SqlDialect dialect, com.legend.executionplan.DatabaseType type,
            LoadPlanner.DeclaredTable table, String held) {
        return plans(dialect, type, table, held, null);
    }

    /**
     * {@link #plans}, what the table keeps decided by {@code deployment} (docs/DEPLOYMENT_DESIGN_2026_11_14.md §8, step
     * 5): its live target's {@code keep} for the dataset, never the ingest's {@code retention}; a dataset the deployment
     * does not land refused by name. Null: the ingest's own retention.
     */
    public static Plans plans(SqlDialect dialect, com.legend.executionplan.DatabaseType type,
            LoadPlanner.DeclaredTable table, String held, @com.legend.base.Nullable String deployment) {
        String name = "default".equals(table.schema()) ? table.table() : table.schema() + "." + table.table();
        DatabaseDefinition.TableDefinition def = table.ctx().findTableDefinition(table.database(), name)
                .orElseThrow(() -> new IllegalArgumentException("an ingest's plans: the Database " + table.database()
                        + " declares no table " + table.schema() + "." + table.table()));
        com.legend.model.IngestDefinition ingest = ingestOf(table, name);
        Protocol.PIngestDataset dataset = ingest.ingest().datasets().stream()
                .filter(d -> table.table().equals(d.name())).findFirst()
                .orElseThrow(() -> new IllegalStateException("the ingest " + ingest.qualifiedName() + " owns the table "
                        + table.table() + " and has no dataset of its name"));
        String mode = ingest.writeModeOf(dataset);
        boolean milestoned = "batch_milestoned".equals(mode);
        if (milestoned) {
            def = latestAlone(def);
        }
        // the key the table declares: written, or the read table's (IngestDefinition.database)
        List<String> key = def.columns().stream().filter(DatabaseDefinition.ColumnDefinition::primaryKey)
                .map(DatabaseDefinition.ColumnDefinition::name).toList();
        String unlanded = unlanded(ingest, dataset, key);
        if (unlanded != null) {
            throw new IllegalArgumentException(
                    "the ingest " + ingest.qualifiedName() + "'s dataset " + dataset.name() + " " + unlanded);
        }
        HostOperations host = HostOperations.of(dialect);
        HostOperation.Name target = HostOperation.Name.declared(table.schema(), table.table());
        List<HostOperation.Column> columns = def.columns().stream()
                .map(c -> new HostOperation.Column(c.name(), c.name())).toList();
        // a batch's own columns: the milestoning columns are the landing's, never a delivery's
        List<String> lake = com.legend.protocol.IngestWords.MILESTONES;
        List<HostOperation.Column> own = columns.stream().filter(c -> !lake.contains(c.target())).toList();
        ExecutionPlan.Target into = Targets.of(new ExecutionPlan.Database.Platform(type, null), dialect);

        // make: the table, empty
        com.legend.setup.LoadSteps.Builder made = new com.legend.setup.LoadSteps.Builder();
        String schema = "default".equals(table.schema()) ? null : table.schema();
        if (schema != null) {
            made.statement(dialect.render(new com.legend.sql.SqlDdl.CreateSchema(schema, def.schemaQuoted())));
        }
        made.statement(dialect.render(com.legend.setup.Ddl.dropDeclaredTable(def, schema)));
        made.statement(dialect.render(com.legend.setup.Ddl.createTable(def, schema)));

        // land: the batch attached as the planner's relation, put in by the write mode, the relation dropped around it
        HostOperation.Name landing = HostOperation.Name.of(landingOf(table.table()));
        HostOperation.Source.Relation from = new HostOperation.Source.Relation(landing);
        Protocol.PIngestReadMode read = ingest.ingest().readMode();
        // a snapshot is the whole set each time (§5, the user's ruling of 2026-11-15: "the whole table replaced"), or
        // the whole set of its partitions: a delta's batch is the changes
        HostOperation.Whole whole = read != null && read.kind().equals("Snapshot")
                ? new HostOperation.Whole(dataset.ingestPartitionColumns()) : null;
        List<HostOperation> put = switch (mode == null ? "" : mode) {
            case "append_only" -> whole != null
                    ? List.of(new HostOperation.Clear(target, whole, from), new HostOperation.Insert(target, columns, from))
                    : List.of(new HostOperation.Insert(target, columns, from));
            case "batch_milestoned" -> {
                Protocol.PIngestDeleteIndicator d = IngestTopics.deletes(ingest, dataset, own.stream().map(
                        HostOperation.Column::target).toList());
                yield List.of(new HostOperation.Upsert(target, own, key, from,
                        new HostOperation.Milestones(com.legend.protocol.IngestWords.LAKE_DIGEST,
                                com.legend.protocol.IngestWords.LAKE_IN_ID, com.legend.protocol.IngestWords.LAKE_OUT_ID,
                                com.legend.protocol.IngestWords.OPEN_BATCH_ID),
                        d == null ? null : new HostOperation.DeleteWhen(d.deleteField(), d.deleteValues()), whole));
            }
            default -> throw new IllegalArgumentException("the ingest " + ingest.qualifiedName() + "'s dataset "
                    + dataset.name() + " lands " + (mode == null ? "by no write mode" : "as " + mode)
                    + ": an ingest's plans land appended (AppendOnly) or keyed, each key's current version kept"
                    + " (BatchMilestoned)");
        };
        com.legend.setup.LoadSteps.Builder landed = new com.legend.setup.LoadSteps.Builder();
        List<String> drop = host.statements(new HostOperation.Drop(HostOperation.Kind.TABLE, landing));
        drop.forEach(landed::statement);
        landed.add(com.legend.setup.LoadSteps.attach(held, landingOf(table.table()), ExecutionPlan.Reach.DATABASE));
        put.forEach(op -> host.statements(op).forEach(landed::statement));
        drop.forEach(landed::statement);

        // keep: the retention, by arrival -- the deployment's keep, or the ingest's own retention
        ExecutionPlan keep = null;
        Long every = null;
        Long kept = deployment == null ? null : DeploymentPlanner.keptRows(table.ctx(), deployment, ingest, dataset.name());
        if (kept != null || deployment == null && dataset.retention() != null) {
            long rows = kept != null ? kept : switch (java.util.Objects.requireNonNull(dataset.retention())) {
                case Protocol.PIngestLastRows r -> r.rows();
                case Protocol.PIngestLast l -> throw new IllegalArgumentException("the ingest "
                        + ingest.qualifiedName() + "'s dataset " + dataset.name() + " keeps Last('" + l.duration()
                        + "'), which reads when each row arrived, and a table here records no arrival time: keep its"
                        + " latest rows (LastRows(n))");
            };
            com.legend.setup.LoadSteps.Builder trimmed = new com.legend.setup.LoadSteps.Builder();
            host.statements(new HostOperation.Bound(target, rows))
                    .forEach(trimmed::statement);
            keep = ExecutionPlan.writing(List.of(), LoadPlanner.load(ExecutionPlan.Load.Cadence.HOST_SESSION,
                    trimmed.build().steps(), into));
            every = Math.max(1, rows / 10);
        }
        return new Plans(
                ExecutionPlan.writing(List.of(), LoadPlanner.load(ExecutionPlan.Load.Cadence.HOST_SESSION,
                        made.build().steps(), into)),
                ExecutionPlan.writing(List.of(), LoadPlanner.load(ExecutionPlan.Load.Cadence.HOST_SESSION,
                        landed.build().steps(), into)),
                keep, every);
    }

    /** {@code table}, a batch milestoned dataset's, as a landing that keeps each key's latest row alone makes it: keyed
     *  by the dataset's own key. */
    private static DatabaseDefinition.TableDefinition latestAlone(DatabaseDefinition.TableDefinition table) {
        return new DatabaseDefinition.TableDefinition(table.name(), table.columns().stream().map(c -> c.name().equals(
                com.legend.protocol.IngestWords.LAKE_IN_ID) ? new DatabaseDefinition.ColumnDefinition(c.name(),
                        c.dataType(), false, c.notNull(), c.quoted()) : c).toList(), table.milestoning(),
                table.function(), table.quoted(), table.schemaQuoted());
    }

    /** Why {@code dataset} of {@code ingest}, of the key {@code key}, cannot land, or null: a milestoned one's
     *  partitions are part of its key, since a key could else be current in two at once. */
    static @com.legend.base.Nullable String unlanded(com.legend.model.IngestDefinition ingest,
            Protocol.PIngestDataset dataset, List<String> key) {
        List<String> outside = dataset.ingestPartitionColumns().stream().filter(p -> !key.contains(p)).toList();
        return outside.isEmpty() || !"batch_milestoned".equals(ingest.writeModeOf(dataset)) ? null
                : "is partitioned by " + outside + " (ingestPartitionColumns), which its key " + key + " does not hold: a"
                        + " key could be current in two partitions at once (add it to pk)";
    }

    /** The ingest whose dataset {@code name} of {@code table.database()} is; a table of a database no ingest is refused by
     *  name. */
    private static com.legend.model.IngestDefinition ingestOf(LoadPlanner.DeclaredTable table, String name) {
        String owner = DataProducts.ownerOf(table.ctx(), table.database(), name, new HashSet<>());
        if (owner == null) {
            throw new IllegalStateException("the table " + name + " is declared by " + table.database()
                    + " and owned by none of its includes");
        }
        return table.ctx().findIngest(owner).orElseThrow(() -> new IllegalArgumentException("the table "
                + table.table() + " is the Database " + owner + "'s own, not an ingest's dataset: its rows land by"
                + " no declaration (an ingest's plans land a dataset's rows)"));
    }
}
