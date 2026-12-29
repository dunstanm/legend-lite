// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.base.Nullable;
import com.legend.compiler.ResolvedNames;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.AccessPointReads;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedTableReference;
import com.legend.model.DataProductDefinition;
import com.legend.model.IngestDefinition;
import com.legend.model.LegacyMappingDefinition;
import com.legend.platform.CoreFn;
import com.legend.protocol.Protocol;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.DataProductAccessor;
import com.legend.protocol.spec.IngestAccessor;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.PackageableElementPtr;
import com.legend.protocol.spec.SqlIsland;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * WHAT A DATA PRODUCT READS (docs/DEPLOYMENT_DESIGN_2026_11_14.md §7, step 2): the datasets a deployment of it lands --
 * upstream's deploy artifact's {@code dependencyDatasets} (legend-studio {@code V1_DataProductArtifact.ts}) -- each
 * an ingest's dataset: the tables its model groups' mappings map their classes onto (each relational class binding's
 * main table, through the mapping's includes, as the compiled mapping stamps it), and the tables its access points'
 * functions read ({@code #>{db.table}#} or {@code #I{ingest.DATASET}#}, written there or read through another access
 * point, {@code #P{product.accessPoint}#}, through a class, or through a store's own view), each found among the ingests
 * its store includes. A table no ingest makes is named, never passed over: nothing would land it.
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

    /** What is read: the ingests' datasets, in order, and every table no ingest makes (a problem a deployment names).
     *  {@code through}: the classes, the stores' own views and the queries in another language that a text reads, whose
     *  tables the text does not name, and each name it calls that more than one function has, one of which reads a table
     *  no ingest makes; none in what is known {@link #whole}. {@code refused}: why lite does not plan the
     *  one function this is of, and {@code datasets} is then what its text names. */
    public record Read(Set<Dataset> datasets, List<String> unlanded, Set<String> through, @Nullable String refused) {
        Read() {
            this(new LinkedHashSet<>(), new ArrayList<>(), new LinkedHashSet<>(), null);
        }

        private void add(Read other) {
            datasets.addAll(other.datasets());
            other.unlanded().stream().filter(u -> !unlanded.contains(u)).forEach(unlanded::add);
            through.addAll(other.through());
        }
    }

    /** What {@code product} reads as far as its texts tell it, with nothing planned: of an access point whose text does not
     *  name every table it reads, what is wrong with it alone. */
    static Read said(ModelContext ctx, DataProductDefinition product) {
        return read(ctx, product, ap -> {
            Read written = datasets(ctx, product, ap);
            return written.through().isEmpty() ? written
                    : new Read(new LinkedHashSet<>(), written.unlanded(), written.through(), null);
        });
    }

    /** What {@code product}'s access point {@code ap} reads, as its text says it. */
    private static Read datasets(ModelContext ctx, DataProductDefinition product, Protocol.PLakehouseAccessPoint ap) {
        return read(ctx, ap.func(), new HashSet<>(Set.of(product.qualifiedName() + "." + ap.id())));
    }

    /** What {@code product} reads, the tables behind the classes its access points read among them. */
    static Read whole(ModelContext ctx, DataProductDefinition product) {
        return read(ctx, product, ap -> whole(ctx, product, ap));
    }

    static Read whole(ModelContext ctx, DataProductDefinition product, Protocol.PLakehouseAccessPoint ap) {
        return whole(ctx, product.qualifiedName() + "." + ap.id(), ap.func(), datasets(ctx, product, ap));
    }

    static Read whole(ModelContext ctx, IngestDefinition.View view) {
        return whole(ctx, view.name(), view.function(), read(ctx, view.function(), new HashSet<>()));
    }

    /** As {@code written}, its text's own, where that tells every table; else as it is {@link #planned}. Where lite
     *  refuses to plan it, what its text tells, and why. */
    private static Read whole(ModelContext ctx, String name, LambdaFunction function, Read written) {
        if (written.through().isEmpty()) {
            return written;
        }
        Read planned = planned(ctx, name, function);
        return planned.refused() == null ? planned
                : new Read(written.datasets(), written.unlanded(), written.through(), planned.refused());
    }

    /** What the function of {@code view} reads, as its refresh does; nothing known where lite refuses to plan it. */
    static Optional<Read> planned(ModelContext ctx, IngestDefinition.View view) {
        return Optional.of(planned(ctx, view.name(), view.function())).filter(read -> read.refused() == null);
    }

    /** What each function planned so far reads, by its name. */
    private static final class Planned {
        private final Map<String, Read> reads = new ConcurrentHashMap<>();
    }

    /** What {@code function}, {@code name}'s, reads, typed, so that each call is of the overload it runs, and planned as
     *  far as the tables that each class and view it reads stands on: once a model. */
    private static Read planned(ModelContext ctx, String name, LambdaFunction function) {
        Map<String, Read> known = ctx.derived(Planned.class, c -> new Planned()).reads;
        Read planned = known.get(name);
        if (planned == null) {
            try {
                planned = new Read();
                for (TypedTableReference t : CrossStoreGuard.tables(ProductStatements.resolved(Compiler.queryResolved(
                        ctx, function)))) {
                    land(ctx, t.connectedStore(), t.historyOf() != null ? t.historyOf() : t.table(), planned);
                }
            } catch (RuntimeException | StackOverflowError refused) {
                planned = new Read(Set.of(), List.of(), Set.of(), refused.getMessage() != null ? refused.getMessage()
                        : refused.getClass().getSimpleName());
            }
            known.putIfAbsent(name, planned);
        }
        return planned;
    }

    /** Why no rows can be computed for {@code view}: it, or a view it reads, reads itself, by the functions and the classes
     *  of the views between, which the typing of a view's function does not enter; null where none does. */
    static @Nullable String loop(ModelContext ctx, IngestDefinition.View view) {
        return loop(ctx, view, List.of(), new HashSet<>());
    }

    private static @Nullable String loop(ModelContext ctx, IngestDefinition.View view, List<String> path,
            Set<String> entered) {
        List<String> on = new ArrayList<>(path);
        on.add(view.name());
        if (path.contains(view.name())) {
            return AccessPointReads.itself("view", view.name(), on.subList(path.indexOf(view.name()), on.size()));
        }
        if (entered.add(view.name())) {
            for (Dataset read : planned(ctx, view).map(Read::datasets).orElse(Set.of())) {
                String loop = ctx.findIngestView(read.ingest(), read.name()).map(v -> loop(ctx, v, on, entered))
                        .orElse(null);
                if (loop != null) {
                    return loop;
                }
            }
        }
        return null;
    }

    /** The datasets that the text of {@code view}'s function names, and every function of the names it calls: what is
     *  known of its reads where lite refuses to plan it. */
    static Set<Dataset> named(ModelContext ctx, IngestDefinition.View view) {
        return read(ctx, view.function(), new HashSet<>()).datasets();
    }

    private static Read read(ModelContext ctx, DataProductDefinition product,
            Function<Protocol.PLakehouseAccessPoint, Read> of) {
        Read read = new Read();
        for (Protocol.PAccessPointGroup g : product.dataProduct().accessPointGroups()) {
            if (g.mapping() != null) {
                for (LegacyMappingDefinition.TableReference t : mainTables(ctx, g.mapping(), read.unlanded())) {
                    land(ctx, t.database(), t.table(), read);
                }
            }
            g.accessPoints().forEach(ap -> read.add(of.apply(ap)));
        }
        return read;
    }

    private static Read read(ModelContext ctx, ValueSpecification function, Set<String> entered) {
        Read read = new Read();
        List<IngestDefinition.TableRead> reads = new ArrayList<>();
        scan(ctx, function, reads, entered, read);
        for (IngestDefinition.TableRead r : reads) {
            if (datasetOf(ctx, r.database(), r.name()) == null && ctx.findView(r.database(), r.name()).isPresent()) {
                read.through().add(r.database() + "." + r.name());
            } else {
                land(ctx, r.database(), r.name(), read);
            }
        }
        return read;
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
    static @Nullable Dataset datasetOf(ModelContext ctx, String database, String table) {
        String owner = ownerOf(ctx, database, table);
        return owner == null ? null : ctx.findIngest(owner).flatMap(ingest -> ingest.dataset(table)).map(d ->
                new Dataset(owner, d.name())).orElse(null);
    }

    /** The dataset whose rows, or the record of whose batches, {@code table} reads; null where no ingest makes it. */
    static @Nullable Dataset datasetOf(ModelContext ctx, TypedTableReference table) {
        return datasetOf(ctx, table.connectedStore(), table.historyOf() != null ? table.historyOf() : table.table());
    }

    /** The store that has {@code table}, as a read of {@code database} finds it; null where none does. */
    static @Nullable String ownerOf(ModelContext ctx, String database, String table) {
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
     *  names added to what is {@code unlanded}), each entered once (an access point by {@code product.accessPoint}). */
    private static void scan(ModelContext ctx, ValueSpecification v, List<IngestDefinition.TableRead> out,
            Set<String> entered, Read into) {
        if (v instanceof AppliedFunction f) {
            IngestDefinition.TableRead r = IngestDefinition.tableRead(f);
            if (r != null) {
                out.add(r);
            } else if (ResolvedNames.form(f).filter(READS_A_CLASS::contains).isPresent()) {
                into.through().add(f.parameters().getFirst() instanceof PackageableElementPtr c ? c.fullPath() : f.function());
            } else if (entered.add(f.function())) {
                List<com.legend.model.FunctionDefinition> called = ctx.findFunctionDefinitions(f.function());
                if (called.size() == 1) {
                    called.getFirst().statements().forEach(b -> scan(ctx, b, out, entered, into));
                } else {
                    called.forEach(one -> oneOf(ctx, f.function(), one, out, entered, into));
                }
            }
        } else if (v instanceof SqlIsland island) {
            into.through().add(island.opening() + "}#");
        } else if (v instanceof DataProductAccessor read) {
            AccessPointReads.Found found = AccessPointReads.lookup(ctx, read);
            Protocol.PLakehouseAccessPoint point = found.point();
            String name = read.product() + "." + read.accessPoint();
            if (point == null) {
                String what = "#P{" + name + "}#, refused: " + found.problem();
                if (!into.unlanded().contains(what)) {
                    into.unlanded().add(what);
                }
            } else if (entered.add(name)) {
                scan(ctx, point.func(), out, entered, into);
            }
        } else if (v instanceof IngestAccessor read) {
            out.add(new IngestDefinition.TableRead(read.ingest(), null, read.dataset()));
        }
        v.children().forEach(c -> scan(ctx, c, out, entered, into));
    }

    /** {@link #scan} of {@code one} of the functions named {@code name}: which of them is called its types say, so a table
     *  no ingest makes is not known to be read. */
    private static void oneOf(ModelContext ctx, String name, com.legend.model.FunctionDefinition one,
            List<IngestDefinition.TableRead> out, Set<String> entered, Read into) {
        List<IngestDefinition.TableRead> reads = new ArrayList<>();
        Read its = new Read();
        one.statements().forEach(b -> scan(ctx, b, reads, entered, its));
        into.through().addAll(its.through());
        if (!its.unlanded().isEmpty()) {
            into.through().add(name);
        }
        for (IngestDefinition.TableRead r : reads) {
            if (datasetOf(ctx, r.database(), r.name()) != null || ctx.findView(r.database(), r.name()).isPresent()) {
                out.add(r);
            } else {
                into.through().add(name);
            }
        }
    }

    private static final Set<CoreFn> READS_A_CLASS = Set.of(CoreFn.GET_ALL, CoreFn.GET_ALL_FOR_EACH_DATE,
            CoreFn.GET_ALL_VERSIONS, CoreFn.GET_ALL_VERSIONS_IN_RANGE);

    /**
     * What answers an access point a statement reads ({@code #P{product.accessPoint}#}, as the inliner meets it) on
     * {@code runtime}: what is deployed for it, where the runtime is the deployment that deploys it
     * ({@link AccessPointPlanner#asDeployed}); null where its function is inlined. One with a target is served only on a runtime of that engine -- the database the runtime's connections
     * declare, by its name ({@code Compiler.executesOn}) -- and refused by name elsewhere, naming the access point, its
     * target and the runtime's database (docs/DEPLOYMENT_DESIGN_2026_11_14.md §7); one with no target wherever the
     * query runs. A query on no runtime is refused where one is asked for.
     */
    public static @Nullable TypedSpec served(ModelContext ctx, com.legend.compiler.spec.typed.TypedAccessPointRead read,
            @Nullable String runtime) {
        if (runtime == null) {
            return null;
        }
        String database = read.target() == null ? null : Compiler.executesOn(ctx, runtime).type().name();
        if (database != null && !database.equals(read.target())) {
            throw new com.legend.error.MappingResolutionException("the access point " + read.product() + "."
                    + read.accessPoint() + " is served on " + read.target() + " (its target), and "
                    + DeploymentPlanner.place(ctx, runtime) + " runs on " + database,
                    runtime);
        }
        return AccessPointPlanner.asDeployed(ctx, read, runtime);
    }
}
