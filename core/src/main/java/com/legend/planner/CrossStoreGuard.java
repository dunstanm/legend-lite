// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedTableReference;

import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The CROSS-STORE execution wall (C2.2): a resolved query names every
 * physical table's store, and the runtime maps stores to connections —
 * but execution runs on ONE session connection. When the runtime binds
 * the touched stores to DIFFERENT connections, executing them all on
 * the session connection would silently return rows from the wrong
 * database (the corpus only ever surfaced this as a plan NPE). Multiple
 * Database elements sharing one connection — the ordinary corpus shape
 * — pass untouched; only a genuine multi-connection demand walls.
 */
public final class CrossStoreGuard {

    private CrossStoreGuard() {
    }

    /** {@code body}, checked against where it runs, as that place keeps the tables it reads: a table's key is a fact
     *  of the table as its target keeps it ({@link #asKept}). */
    public static List<TypedSpec> check(List<TypedSpec> body, ModelContext ctx,
            @com.legend.base.Nullable String runtimeFqn) {
        // a statement executes only after Compiler.executesOn decided its session, which refuses
        // no runtime and an undefined one first (C3b: these were silent passes; measured unreached
        // 2026-10-03 across both corpora, the core tests, PCT and Channel B)
        if (runtimeFqn == null) {
            throw new IllegalStateException("a statement executes with no runtime: Compiler.executesOn"
                    + " refuses that before execution");
        }
        if (ctx.findDeployment(runtimeFqn).isPresent()) {
            onDeployment(body, ctx, runtimeFqn);
            var live = ctx.findDeployment(runtimeFqn).orElseThrow().deployment().live();
            boolean appendedKey = live != null && DeploymentPlanner.keepsAnAppendedKey(ctx, live.connection());
            return eachTable(body, t -> asKept(t, ctx, appendedKey,
                    view -> DeploymentPlanner.heldAs(ctx, runtimeFqn, view)));
        }
        var rt = ctx.findRuntime(runtimeFqn).orElseThrow(() -> new IllegalStateException(
                "runtime '" + runtimeFqn + "' is not defined: Compiler.executesOn refuses that before execution"));
        // WHAT THE STATEMENT READS FIRST, then only what that needs (2026-11-29: until then every call walked the
        // includes of every store the runtime binds before it looked at the statement -- 5% of a relational corpus
        // run, for setups of hundreds of statements that read no table at all, under a runtime that binds dozens of
        // stores; docs/records/corpus-speed-2026-11-29.md). The platform's own metamodel store is the one exemption:
        // no runtime binds it, the executor routes it to the system database
        var touched = new TreeSet<String>();
        for (TypedSpec n : body) {
            BodyPlanner.collectStores(n, touched);
        }
        touched.remove(com.legend.builtin.SystemMetamodel.STORE_FQN);
        if (touched.isEmpty()) {
            return body;
        }
        for (TypedTableReference t : tables(body)) {
            if (t.historyOf() != null) {
                throw new com.legend.error.MappingResolutionException("the query reads " + history(t) + ", which a"
                        + " deployment's history target keeps: runtime '" + runtimeFqn + "' is no deployment, and lite"
                        + " cannot tell that its database keeps batches", runtimeFqn);
            }
        }
        // a store the runtime binds by name is read from its own binding; only a store it does not name can be one
        // a bound database INCLUDES, and only then are the bindings' includes walked
        var direct = rt.connectionBindings();
        var bindings = direct.keySet().containsAll(touched) ? direct : withIncludes(direct, ctx);
        // store -> bound connection, touched stores only. A touched store the runtime does not bind is REFUSED by
        // name (it rode the session connection before C3b -- legend-engine's connectionByElement at(0);
        // SEMANTICS_REGISTER S27)
        var conns = new TreeMap<String, String>();
        // (in the touched stores' order, which is sorted: the refusal names them in one order)
        var unbound = new java.util.ArrayList<String>();
        for (String store : touched) {
            java.util.List<String> bound = bindings.get(store);
            if (bound == null) {
                unbound.add(store);
                continue;
            }
            // a store bound to SEVERAL connections is itself the multi-connection shape the distinct-check below
            // refuses, so record each under a keyed name
            for (int i = 0; i < bound.size(); i++) {
                conns.put(i == 0 ? store : store + "#" + i, bound.get(i));
            }
        }
        if (!unbound.isEmpty()) {
            throw new com.legend.error.NotImplementedException("the query reads " + unbound + ", which runtime '"
                    + runtimeFqn + "' does not bind to a connection");
        }
        // a store bound to a connection no query runs on (a topic store's brokers, a drop location, a simulated
        // source) is refused by name: the session's target is decided among the runtime's other connections
        // (Compiler.executesOn), so its tables would be read from another store's database (PR #339's audit,
        // 2026-12-18: such a query answered a DuckDB table of the topic's name)
        for (var e : conns.entrySet()) {
            var conn = ctx.findConnection(e.getValue());
            if (conn.isPresent() && !com.legend.database.Databases.answersQueries(conn.get().databaseType())) {
                String store = e.getKey().contains("#") ? e.getKey().substring(0, e.getKey().indexOf('#'))
                        : e.getKey();
                throw new com.legend.error.NotImplementedException("the query reads " + store + ", which runtime '"
                        + runtimeFqn + "' binds to connection '" + e.getValue() + "', a "
                        + conn.get().databaseType() + " connection: no query runs on it (its rows are queried"
                        + " where an ingest lands them)");
            }
        }
        var distinct = new TreeSet<>(conns.values());
        if (distinct.size() > 1) {
            throw new com.legend.error.NotImplementedException(
                    "query touches stores bound to DIFFERENT connections "
                    + conns + " under runtime '" + runtimeFqn
                    + "' — multi-connection execution is not modeled"
                    + " (one session connection per query)");
        }
        if (distinct.isEmpty()) {
            return body;
        }
        String on = distinct.first();
        boolean appendedKey = DeploymentPlanner.keepsAnAppendedKey(ctx, on);
        return eachTable(body, t -> asKept(t, ctx, appendedKey,
                view -> DeploymentPlanner.heldOn(ctx, on, view, runtimeFqn)));
    }

    /** {@code t} as the place it is read at keeps its table: with a key only where the table is held to one, so that
     *  a key that comes twice is counted as two rows. An appended dataset's is where {@code appendedKey} says it is
     *  made with one: elsewhere a later batch may bring a key again. No view's is on a server that makes its table from
     *  a plan, where no batch lands that would refuse a key twice; such a view is read in the types that plan holds its
     *  columns in, {@code held} (empty anywhere else), since the model keeps no table for a view. */
    private static TypedTableReference asKept(TypedTableReference t, ModelContext ctx, boolean appendedKey,
            java.util.function.Function<DataProducts.Dataset,
                    java.util.Map<String, com.legend.sql.SqlDdl.ColumnType>> held) {
        DataProducts.Dataset dataset = DataProducts.datasetOf(ctx, t.connectedStore(), t.table());
        if (dataset == null) {
            return t;
        }
        if (t.historyOf() == null && ctx.findIngestView(t.connectedStore(), t.table()).isPresent()) {
            var types = held.apply(dataset);
            if (!types.isEmpty()) {
                return t.heldAs(types).withoutKey();
            }
        }
        return appendedKey || !appended(ctx, dataset) ? t : t.withoutKey();
    }

    /** {@code body} with each table it reads as {@code kept} has it. A node two statements share stays one node. */
    private static List<TypedSpec> eachTable(List<TypedSpec> body,
            java.util.function.UnaryOperator<TypedTableReference> kept) {
        var done = new java.util.IdentityHashMap<TypedSpec, TypedSpec>();
        var out = new java.util.ArrayList<TypedSpec>(body.size());
        boolean same = true;
        for (TypedSpec n : body) {
            TypedSpec now = eachTable(n, kept, done);
            same &= now == n;
            out.add(now);
        }
        return same ? body : out;
    }

    private static TypedSpec eachTable(TypedSpec n, java.util.function.UnaryOperator<TypedTableReference> kept,
            java.util.Map<TypedSpec, TypedSpec> done) {
        TypedSpec was = done.get(n);
        if (was != null) {
            return was;
        }
        TypedSpec now = n instanceof TypedTableReference t ? kept.apply(t)
                : n.mapChildren(c -> eachTable(c, kept, done));
        done.put(n, now);
        return now;
    }

    /** Whether {@code dataset} is appended to: a batch adds its rows and closes none. */
    private static boolean appended(ModelContext ctx, DataProducts.Dataset dataset) {
        var ingest = ctx.findIngest(dataset.ingest()).orElseThrow();
        return ingest.ingest().datasets().stream().anyMatch(d -> d.name().equals(dataset.name())
                && "append_only".equals(ingest.writeModeOf(d)));
    }

    /** A deployment holds the datasets it loads and nothing else: a read of any other table is refused by name, since its
     *  database may hold one of that name with other rows. A read of a dataset's history is refused where the
     *  deployment's queries run on its live target, which keeps the current rows alone. */
    private static void onDeployment(List<TypedSpec> body, ModelContext ctx, String deployment) {
        var tables = tables(body);
        if (tables.isEmpty()) {
            return;
        }
        DeploymentPlanner.Landed landed = DeploymentPlanner.landed(ctx, deployment);
        if (!landed.problems().isEmpty()) {
            throw new com.legend.error.MappingResolutionException("the query runs on the deployment " + deployment
                    + ", which cannot be landed: " + String.join("; ", landed.problems()), deployment);
        }
        var missing = new java.util.LinkedHashSet<String>();
        for (TypedTableReference t : tables) {
            String table = t.historyOf() != null ? t.historyOf() : t.table();
            DataProducts.Dataset dataset = DataProducts.datasetOf(ctx, t.connectedStore(), table);
            if (dataset == null) {
                missing.add(DataProducts.unmade(t.connectedStore(), table));
            } else if (landed.views().contains(dataset)) {
                // a view's rows are where a refresh lands them
                String unread = HistoryPlanner.viewsUnread(ctx, deployment, dataset);
                if (unread != null) {
                    missing.add("the materialized view " + dataset + ", which " + unread);
                }
            } else if (!landed.datasets().contains(dataset)) {
                missing.add((ctx.findIngestView(t.connectedStore(), table).isPresent() ? "the materialized view "
                        : "the dataset ") + dataset);
            }
        }
        if (!missing.isEmpty()) {
            throw new com.legend.error.MappingResolutionException("the query reads " + String.join(" and ", missing)
                    + ": the deployment " + deployment + " does not load it", deployment);
        }
        var live = ctx.findDeployment(deployment).orElseThrow().deployment().live();
        for (TypedTableReference t : tables) {
            if (t.historyOf() != null && live != null) {
                throw new com.legend.error.MappingResolutionException("the query reads " + history(t) + ", which a"
                        + " history target keeps: a query on the deployment " + deployment + " runs on its live target "
                        + live.connection() + ", which keeps the current rows alone", deployment);
            }
        }
    }

    /** What {@code t}, a read of a dataset's history, reads, as a refusal names it. */
    private static String history(TypedTableReference t) {
        return java.util.Objects.requireNonNull(t.historyOf()).equals(t.table())
                ? "the table " + t.table() + " of " + t.store() + " as it was at a batch"
                : "the record of the batches of the table " + t.historyOf() + " of " + t.store();
    }

    /** Refuses {@code stores}, the stores a resolved statement reads ({@code SystemRoutes.stores}), where they hold the
     *  system metamodel store beside a user store: no single session runs it, the system database being separate from
     *  user connections (the walk's route, {@code SystemRoutes.of}, and the program road's statements,
     *  {@code ProductStatements.prepare}, 2026-11-04). */
    public static void oneSession(java.util.Set<String> stores) {
        if (stores.size() > 1 && stores.contains(com.legend.builtin.SystemMetamodel.STORE_FQN)) {
            throw new com.legend.error.NotImplementedException("a query reading"
                    + " the system metamodel store AND a user store " + stores
                    + " has no single session — the system database is"
                    + " separate from user connections");
        }
    }

    /** The runtime's bindings, each also covering every store its database INCLUDES, at any depth: an included
     *  database's tables are part of the including one, reached through its connection (a store bound directly
     *  keeps its own binding too, so a conflicting one is still the multi-connection shape refused above). */
    private static java.util.Map<String, java.util.List<String>> withIncludes(
            java.util.Map<String, java.util.List<String>> bindings, ModelContext ctx) {
        var out = new TreeMap<String, java.util.List<String>>(bindings);
        for (var e : bindings.entrySet()) {
            var work = new java.util.ArrayDeque<String>(java.util.List.of(e.getKey()));
            var seen = new TreeSet<String>();
            while (!work.isEmpty()) {
                String store = work.poll();
                if (!seen.add(store)) {
                    continue;
                }
                ctx.findDatabase(store).ifPresent(db -> db.includes().forEach(inc -> {
                    out.putIfAbsent(inc, e.getValue());
                    work.add(inc);
                }));
            }
        }
        return out;
    }

    /** The table references of {@code body}, the platform's own metamodel store's aside. */
    private static java.util.Set<TypedTableReference> tables(List<TypedSpec> body) {
        var into = new java.util.LinkedHashSet<TypedTableReference>();
        for (TypedSpec n : body) {
            n.eachNode(r -> {
                if (r instanceof TypedTableReference t
                        && !t.store().equals(com.legend.builtin.SystemMetamodel.STORE_FQN)) {
                    into.add(t);
                }
            });
        }
        return into;
    }
}
