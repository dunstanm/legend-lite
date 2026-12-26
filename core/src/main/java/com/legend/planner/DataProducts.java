// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.AccessPointReads;
import com.legend.compiler.spec.typed.TypedTableReference;
import com.legend.model.DataProductDefinition;
import com.legend.model.IngestDefinition;
import com.legend.model.LegacyMappingDefinition;
import com.legend.protocol.Protocol;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.DataProductAccessor;
import com.legend.protocol.spec.IngestAccessor;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * WHAT A DATA PRODUCT READS (docs/DEPLOYMENT_DESIGN_2026_11_14.md §7, step 2): the datasets a deployment of it lands --
 * upstream's deploy artifact's {@code dependencyDatasets} (legend-studio {@code V1_DataProductArtifact.ts}) -- each
 * an ingest's dataset: the tables its model groups' mappings map their classes onto (each relational class binding's
 * main table, through the mapping's includes, as the compiled mapping stamps it), and the tables its access points'
 * functions read ({@code #>{db.table}#} or {@code #I{ingest.DATASET}#}, written there or read through another access
 * point, {@code #P{product.accessPoint}#}), each found among the ingests its store includes. A table no ingest makes is
 * named, never passed over: nothing would land it.
 */
public final class DataProducts {

    private DataProducts() {
    }

    /** An ingest's dataset, by their names. */
    public record Dataset(String ingest, String name) {
        @Override
        public String toString() {
            return ingest + "." + name;
        }
    }

    /** What is read: the ingests' datasets, in order, and every table no ingest makes (a problem a deployment names). */
    public record Read(Set<Dataset> datasets, List<String> unlanded) {
        Read() {
            this(new LinkedHashSet<>(), new ArrayList<>());
        }
    }

    /** What {@code product} reads. */
    public static Read datasets(ModelContext ctx, DataProductDefinition product) {
        Read read = new Read();
        for (Protocol.PAccessPointGroup g : product.dataProduct().accessPointGroups()) {
            if (g.mapping() != null) {
                for (LegacyMappingDefinition.TableReference t : mainTables(ctx, g.mapping(), read.unlanded())) {
                    land(ctx, t.database(), t.table(), read);
                }
            }
            for (Protocol.PLakehouseAccessPoint ap : g.accessPoints()) {
                read(ctx, product, ap, read);
            }
        }
        return read;
    }

    /** What {@code product}'s access point {@code ap} reads. */
    static Read datasets(ModelContext ctx, DataProductDefinition product, Protocol.PLakehouseAccessPoint ap) {
        Read read = new Read();
        read(ctx, product, ap, read);
        return read;
    }

    /** The datasets that the function of {@code view} reads, as its refresh does: its function typed, so that each call
     *  is of the overload it runs, and every call in it inlined. One that typing refuses is refused here too. */
    static Set<Dataset> typed(ModelContext ctx, IngestDefinition.View view) {
        Set<Dataset> read = new LinkedHashSet<>();
        // a view's rows are its last statement's, with the lets it reads in it
        PlanMaker.inlined(Compiler.queryResolved(ctx, view.function())).getLast().eachNode(n -> {
            Dataset dataset = n instanceof TypedTableReference table ? datasetOf(ctx, table) : null;
            if (dataset != null) {
                read.add(dataset);
            }
        });
        return read;
    }

    /** The datasets that the text of {@code view}'s function names, and every function of the names it calls: what is
     *  known of its reads where typing refuses it. */
    static Set<Dataset> named(ModelContext ctx, IngestDefinition.View view) {
        Read read = new Read();
        read(ctx, view.function(), new HashSet<>(), read);
        return read.datasets();
    }

    private static void read(ModelContext ctx, DataProductDefinition product, Protocol.PLakehouseAccessPoint ap,
            Read into) {
        read(ctx, ap.func(), new HashSet<>(Set.of(product.qualifiedName() + "." + ap.id())), into);
    }

    private static void read(ModelContext ctx, ValueSpecification function, Set<String> entered, Read into) {
        List<IngestDefinition.TableRead> reads = new ArrayList<>();
        scan(ctx, function, reads, entered, into.unlanded());
        for (IngestDefinition.TableRead r : reads) {
            land(ctx, r.database(), r.schema() == null ? r.table() : r.schema() + "." + r.table(), into);
        }
    }

    /** Each relational class binding's main table, through the mapping's includes, in order: the compiled mapping's
     *  stamped source (MappingDefinition.RelationalSource, docs/LEGACY_MAPPING_REACHBACK_CENSUS.md's razor: a
     *  closed fact read verbatim from the binding, never from the parse). */
    private static List<LegacyMappingDefinition.TableReference> mainTables(ModelContext ctx, String mapping,
            List<String> unlanded) {
        Optional<com.legend.model.MappingDefinition> m = ctx.findMapping(mapping);
        if (m.isEmpty()) {
            unlanded.add("the mapping " + mapping + ", which the model does not declare");
            return List.of();
        }
        List<LegacyMappingDefinition.TableReference> tables = new ArrayList<>();
        for (com.legend.model.MappingDefinition.ClassBinding b : com.legend.compiler.element.MappingIncludes.bindings(ctx, m.get())) {
            if (b instanceof com.legend.model.MappingDefinition.ClassBinding.Relational r
                    && r.source() instanceof com.legend.model.MappingDefinition.RelationalSource t) {
                LegacyMappingDefinition.TableReference ref = new LegacyMappingDefinition.TableReference(t.database(),
                        t.table());
                if (!tables.contains(ref)) {
                    tables.add(ref);
                }
            }
        }
        return tables;
    }

    /** The dataset {@code table} ({@code T}, or {@code SCHEMA.T}) of {@code database} is, a materialized view among
     *  them, which has no table in the model; null where no ingest makes the table. */
    static @com.legend.base.Nullable Dataset datasetOf(ModelContext ctx, String database, String table) {
        String owner = ownerOf(ctx, database, table);
        return owner == null ? null : ctx.findIngest(owner).flatMap(ingest -> ingest.dataset(table)).map(d ->
                new Dataset(owner, d.name())).orElse(null);
    }

    /** The dataset whose rows, or the record of whose batches, {@code table} reads; null where no ingest makes it. */
    static @com.legend.base.Nullable Dataset datasetOf(ModelContext ctx, TypedTableReference table) {
        return datasetOf(ctx, table.connectedStore(), table.historyOf() != null ? table.historyOf() : table.table());
    }

    /** The store that has {@code table}, as a read of {@code database} finds it; null where none does. */
    static @com.legend.base.Nullable String ownerOf(ModelContext ctx, String database, String table) {
        return ctx.findDatasetOwner(database, table).orElse(null);
    }

    /** {@code table} of {@code database} added to what is read: the dataset it is, or a table no ingest makes. */
    private static void land(ModelContext ctx, String database, String table, Read into) {
        Dataset dataset = datasetOf(ctx, database, table);
        if (dataset != null) {
            into.datasets().add(dataset);
            return;
        }
        String what = unmade(database, table);
        if (!into.unlanded().contains(what)) {
            into.unlanded().add(what);
        }
    }

    /** {@code table} of {@code database}, which no ingest makes, as a refusal names it. */
    static String unmade(String database, String table) {
        return "the table " + table + " of " + database + ", which no ingest makes";
    }

    /** Every table a function reads ({@code #>{db.table}#}, {@code #I{ingest.DATASET}#}), in order: wherever the read
     *  is written (the one walk every reader of a specification shares, {@link ValueSpecification#children}), through
     *  the functions of the model it calls and through the access points it reads ({@code
     *  #P{product.accessPoint}#}, found as a query's read finds them, {@code AccessPointReads.lookup}, a problem it
     *  names added to {@code unlanded}), each entered once (an access point by {@code product.accessPoint}). */
    private static void scan(ModelContext ctx, ValueSpecification v, List<IngestDefinition.TableRead> out,
            Set<String> entered, List<String> unlanded) {
        if (v instanceof AppliedFunction f) {
            IngestDefinition.TableRead r = IngestDefinition.tableRead(f);
            if (r != null) {
                out.add(r);
            } else if (entered.add(f.function())) {
                for (com.legend.model.FunctionDefinition called : ctx.findFunctionDefinitions(f.function())) {
                    called.statements().forEach(b -> scan(ctx, b, out, entered, unlanded));
                }
            }
        } else if (v instanceof DataProductAccessor read) {
            AccessPointReads.Found found = AccessPointReads.lookup(ctx, read);
            Protocol.PLakehouseAccessPoint point = found.point();
            String name = read.product() + "." + read.accessPoint();
            if (point == null) {
                String what = "#P{" + name + "}#, refused: " + found.problem();
                if (!unlanded.contains(what)) {
                    unlanded.add(what);
                }
            } else if (entered.add(name)) {
                scan(ctx, point.func(), out, entered, unlanded);
            }
        } else if (v instanceof IngestAccessor read) {
            out.add(new IngestDefinition.TableRead(read.ingest(), null, read.dataset()));
        }
        v.children().forEach(c -> scan(ctx, c, out, entered, unlanded));
    }

    /**
     * An access point a statement reads ({@code #P{product.accessPoint}#}, as the inliner meets it), served on
     * {@code runtime}: one with a target only on a runtime of that engine -- the database the runtime's connections
     * declare, by its name ({@code Compiler.executesOn}) -- and refused by name elsewhere, naming the access point, its
     * target and the runtime's database (docs/DEPLOYMENT_DESIGN_2026_11_14.md §7); one with no target wherever the
     * query runs.
     */
    public static void served(ModelContext ctx, com.legend.compiler.spec.typed.TypedAccessPointRead read,
            @com.legend.base.Nullable String runtime) {
        if (read.target() == null) {
            return;
        }
        String database = Compiler.executesOn(ctx, runtime).type().name();
        if (!database.equals(read.target())) {
            throw new com.legend.error.MappingResolutionException("the access point " + read.product() + "."
                    + read.accessPoint() + " is served on " + read.target() + " (its target), and "
                    + DeploymentPlanner.place(ctx, java.util.Objects.requireNonNull(runtime)) + " runs on " + database,
                    runtime);
        }
    }
}
