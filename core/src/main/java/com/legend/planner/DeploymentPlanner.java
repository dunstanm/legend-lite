// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.compiler.element.ModelContext;
import com.legend.model.ConnectionDefinition;
import com.legend.model.ConnectionSpecification;
import com.legend.model.DeploymentDefinition;
import com.legend.model.IngestDefinition;
import com.legend.protocol.Protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A DEPLOYMENT, CHECKED (docs/DEPLOYMENT_DESIGN_2026_11_14.md §8 and §9, step 1 of its order): what one
 * environment lands ({@code deploys}), from which sources ({@code sources}), on which targets ({@code live},
 * {@code history}), keeping how much ({@code keep}).
 *
 * <p>{@code deploys} names ingests and data products; a product lands the datasets it reads ({@link DataProducts}).
 * {@link #validate} names every reason the deployment cannot be landed: a name that is not what it should be (an
 * ingest or a data product deployed, a connection, a store a source feeds; a table a product reads that no ingest
 * makes); a dataset whose store no source binds to the one world simulated where its rows land; a dataset with no {@code keep} on a live target, or one that does not fit its write mode (an appended
 * dataset keeps rows, a span or all of them; a milestoned one its {@code current} version a key, or its
 * {@code versions}) -- the compiler assumes no default (AGENTS.md invariant 4); and what is not landed yet, each by
 * name (the history tier; a pull, a view). The live target here is a database lite runs a host's loads on, a tab's
 * own DuckDB (the design's step 5): it lands by its ingests' plans ({@link IngestPlanner}), each asked with the
 * deployment, whose {@code keep} {@link #keptRows} reads. A server whose tables a plan makes at its start is the
 * design's steps 1 to 4, not landed here yet (docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md, phase 4). Nothing is applied
 * here.
 */
public final class DeploymentPlanner {

    private DeploymentPlanner() {
    }

    /** Every reason {@code deployment} cannot be landed, in the order they are found; empty when it can. */
    public static List<String> validate(ModelContext ctx, String deployment) {
        return new Check(ctx, find(ctx, deployment)).run();
    }

    /**
     * How many rows {@code deployment}'s live target keeps of {@code ingest}'s dataset (docs/DEPLOYMENT_DESIGN_2026_11_14.md
     * §8, step 5: a tab's landing): its {@code LastRows(n)}, or null when it keeps every row ({@code all}) or a milestoned
     * dataset's current version a key. Refused, with every reason, when the deployment does not validate, and by name
     * when it does not land the dataset.
     */
    public static @com.legend.base.Nullable Long keptRows(ModelContext ctx, String deployment, IngestDefinition ingest,
            String dataset) {
        DeploymentDefinition dp = find(ctx, deployment);
        List<String> problems = new Check(ctx, dp).run();
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("the deployment " + deployment + " cannot be landed: "
                    + String.join("; ", problems));
        }
        // the ingest as the deployment holds it (the same record), and the dataset's landing there
        Landing landing = deployed(ctx, dp.deployment(), new ArrayList<>()).stream()
                .filter(d -> d.ingest().equals(ingest) && d.datasetNames().contains(dataset))
                .flatMap(d -> d.landings(ctx).stream()).filter(l -> l.table().equals(dataset)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("the deployment " + deployment + " lands no dataset "
                        + dataset + " of " + ingest.qualifiedName()));
        boolean milestoned = !landing.key().isEmpty();
        Protocol.PKeepRule rule = java.util.Objects.requireNonNull(ruleOf(keepByScope(
                java.util.Objects.requireNonNull(dp.deployment().live())), dataset, milestoned));
        return rule instanceof Protocol.PKeepRows r ? r.rows() : null;
    }

    private static DeploymentDefinition find(ModelContext ctx, String deployment) {
        return ctx.findDeployment(deployment).orElseThrow(() -> new IllegalArgumentException("the model declares no"
                + " Deployment " + deployment));
    }

    /** One dataset a deployment lands: its table, the store its source binds ({@code store}: a topic store, or the
     *  ingest its files are delivered to), its topic (null: a delivered file), and the key its milestoned versions are
     *  kept by (empty: appended). */
    private record Landing(String table, String store, @com.legend.base.Nullable String topic, List<String> key) {
        /** Where its rows come from, said in a problem. */
        String from() {
            return topic != null ? "reads the topic " + topic + " of " + store : "is delivered to " + store + " as files";
        }
    }

    /** An ingest a deployment lands, and which of its datasets: all of them ({@code datasets} null) when it is deployed
     *  itself, those a deployed data product reads otherwise. */
    private record Deployed(IngestDefinition ingest, java.util.@com.legend.base.Nullable Set<String> datasets) {
        /** Its datasets, those it lands: each a topic's records or a delivered file. */
        List<Landing> landings(ModelContext ctx) {
            List<Landing> out = new ArrayList<>();
            for (IngestTopics.Topic t : IngestTopics.ofIngest(ctx, ingest)) {
                out.add(new Landing(t.table(), t.store(), t.topic(), t.key()));
            }
            for (IngestTopics.DeliveredFile f : IngestTopics.filesOf(ctx, ingest)) {
                out.add(new Landing(f.table(), f.store(), null, f.key()));
            }
            return out.stream().filter(t -> datasets == null || datasets.contains(t.table())).toList();
        }

        List<String> datasetNames() {
            return ingest.ingest().datasets().stream().map(Protocol.PIngestDataset::name)
                    .filter(n -> datasets == null || datasets.contains(n)).toList();
        }
    }

    /** What {@code d} deploys, as ingests: each ingest it names, and the datasets each data product it names reads
     *  (DataProducts), in its order, an ingest named twice once; a name that is neither, and a table a product reads
     *  that no ingest makes, added to {@code problems}. */
    private static List<Deployed> deployed(ModelContext ctx, Protocol.PDeployment d, List<String> problems) {
        Map<String, Deployed> out = new LinkedHashMap<>();
        String where = "the deployment " + d.qualifiedName();
        for (String name : d.deploys()) {
            Optional<IngestDefinition> ingest = ctx.findIngest(name);
            Optional<com.legend.model.DataProductDefinition> product = ctx.findDataProduct(name);
            if (ingest.isPresent()) {
                out.put(name, new Deployed(ingest.get(), null));
            } else if (product.isPresent()) {
                DataProducts.Read read = DataProducts.datasets(ctx, product.get());
                read.unlanded().forEach(u -> problems.add(where + "'s data product " + name + " reads " + u));
                read.datasets().forEach((ing, sets) -> {
                    Deployed had = out.get(ing);
                    if (had == null || had.datasets() != null) {
                        java.util.Set<String> all = new java.util.LinkedHashSet<>();
                        if (had != null) {
                            all.addAll(java.util.Objects.requireNonNull(had.datasets()));
                        }
                        all.addAll(sets);
                        out.put(ing, new Deployed(ctx.findIngest(ing).orElseThrow(), all));
                    }
                });
            } else {
                problems.add(where + " deploys " + name + ", which is no Ingest or DataProduct the model declares");
            }
        }
        return new ArrayList<>(out.values());
    }

    /** A target's {@code keep}, by scope: a dataset's name, or {@code appended} / {@code milestoned}. */
    private static Map<String, Protocol.PKeepRule> keepByScope(Protocol.PDeploymentTarget t) {
        Map<String, Protocol.PKeepRule> m = new LinkedHashMap<>();
        for (Protocol.PKeep k : t.keep()) {
            m.put(k.scope(), k.rule());
        }
        return m;
    }

    private static final String APPENDED = "appended";
    private static final String MILESTONED = "milestoned";

    /** What a dataset keeps: its own rule, else its write mode's; null when neither is written. */
    private static Protocol.@com.legend.base.Nullable PKeepRule ruleOf(Map<String, Protocol.PKeepRule> keep,
            String dataset, boolean milestoned) {
        Protocol.PKeepRule own = keep.get(dataset);
        return own != null ? own : keep.get(milestoned ? MILESTONED : APPENDED);
    }

    /** Whether {@code c} is a live target: a database the platform runs plans on, where lite runs a host's loads (a
     *  tab's own DuckDB). */
    private static boolean landsHostLoads(ConnectionDefinition c) {
        return com.legend.database.Databases.implemented().contains(c.databaseType());
    }

    /** How many Simulated connections {@code d}'s sources bind {@code store} to. */
    private static int simulated(ModelContext ctx, Protocol.PDeployment d, String store) {
        int found = 0;
        for (Protocol.PDeploymentSource s : d.sources()) {
            if (s.stores().contains(store) && ctx.findConnection(s.connection())
                    .filter(c -> c.specification() instanceof ConnectionSpecification.Simulated).isPresent()) {
                found++;
            }
        }
        return found;
    }

    /** One deployment's checks, their problems gathered. */
    private static final class Check {
        private final ModelContext ctx;
        private final Protocol.PDeployment d;
        private final String where;
        private final List<String> problems = new ArrayList<>();

        Check(ModelContext ctx, DeploymentDefinition dp) {
            this.ctx = ctx;
            this.d = dp.deployment();
            this.where = "the deployment " + dp.qualifiedName();
        }

        List<String> run() {
            List<Deployed> ingests = deployed(ctx, d, problems);
            sources();
            if (d.history() != null) {
                problems.add(where + " lands a history tier on " + d.history().connection() + ", which lite does not"
                        + " land yet (docs/DEPLOYMENT_DESIGN_2026_11_14.md §15: after the filtered-mapping fix)");
            }
            Protocol.PDeploymentTarget live = d.live();
            if (live == null) {
                if (d.history() == null) {
                    problems.add(where + " names no target (live: or history:)");
                }
                return problems;
            }
            if (liveTarget(live)) {
                for (Deployed ingest : ingests) {
                    landed(ingest, live);
                }
                scopes(live, ingests);
            }
            return problems;
        }

        /** Each source a connection, each store it feeds a Database or an Ingest. */
        private void sources() {
            for (Protocol.PDeploymentSource s : d.sources()) {
                Optional<ConnectionDefinition> source = ctx.findConnection(s.connection());
                if (source.isEmpty()) {
                    problems.add(where + "'s source " + s.connection() + " is no connection the model declares");
                } else {
                    paired(source.get(), "source");
                }
                for (String store : s.stores()) {
                    if (ctx.findDatabase(store).isEmpty() && ctx.findIngest(store).isEmpty()) {
                        problems.add(where + "'s source " + s.connection() + " feeds " + store
                                + ", which is no Database or Ingest the model declares");
                    }
                }
            }
        }

        /** A connection's type and its specification together, as a runtime's are read ({@code database.Databases}): a
         *  deployment reads a source by its specification and a target by its type, so one written with the other's is
         *  a problem named here. */
        private boolean paired(ConnectionDefinition c, String as) {
            try {
                com.legend.database.Databases.requireItsSpecification(c);
                return true;
            } catch (com.legend.error.ModelException e) {
                problems.add(where + "'s " + as + ": " + e.getMessage());
                return false;
            }
        }

        /** Whether the live target is one a deployment lands on -- a tab's own DuckDB -- a problem named when it is
         *  anything else. */
        private boolean liveTarget(Protocol.PDeploymentTarget live) {
            Optional<ConnectionDefinition> c = ctx.findConnection(live.connection());
            if (c.isEmpty()) {
                problems.add(where + "'s live target " + live.connection() + " is no connection the model declares");
                return false;
            }
            if (!paired(c.get(), "live target")) {
                return false;
            }
            if (!landsHostLoads(c.get())) {
                problems.add(where + "'s live target " + live.connection() + " is a " + c.get().databaseType()
                        + " connection: a live target is a database lite runs a host's loads on, as a tab's own DuckDB"
                        + " (its ingests' plans)");
                return false;
            }
            return true;
        }

        /** An ingest's datasets on the live target: arriving on topics or delivered as files, each one's store bound to
         *  the one world simulated where its rows land (a Simulated connection: a browser tab opens no Kafka
         *  connection); each dataset kept by a rule that fits its write mode. */
        private void landed(Deployed deployed, Protocol.PDeploymentTarget live) {
            IngestDefinition ingest = deployed.ingest();
            String of = where + "'s ingest " + ingest.qualifiedName();
            if (!IngestTopics.readsTopics(ingest) && !IngestTopics.receivesFiles(ingest)) {
                Protocol.PIngestReadMode read = ingest.ingest().readMode();
                problems.add(of + " lands " + (read == null ? "views alone" : "by " + read.kind()
                        + (read.format() == null ? "" : "<" + read.format() + ">")
                        + (ingest.ingest().schedule() == null ? "" : " on a schedule")) + ", which a live target"
                        + " does not land yet (a topic's records do, Delta<JSON>, and delivered files, Snapshot<CSV>;"
                        + " pulls and views are later steps)");
                return;
            }
            List<Landing> landings;
            try {
                landings = deployed.landings(ctx);
            } catch (IllegalArgumentException | IllegalStateException e) {
                problems.add(of + ": " + e.getMessage());
                return;
            }
            Map<String, Protocol.PKeepRule> keep = keepByScope(live);
            for (Landing t : landings) {
                // a tab's world publishes its topics and drops its files in the tab (a browser opens no Kafka
                // connection): every source a Simulated one
                int bound = simulated(ctx, d, t.store());
                if (bound != 1) {
                    problems.add(of + "'s dataset " + t.table() + " " + t.from() + ", which the deployment's sources"
                            + " bind to " + (bound == 0 ? "no Simulated connection" : bound + " Simulated connections")
                            + ": a tab lands from the world simulated in it");
                }
                boolean milestoned = !t.key().isEmpty();
                Protocol.PKeepRule rule = ruleOf(keep, t.table(), milestoned);
                String dataset = of + "'s dataset " + t.table();
                if (rule == null) {
                    problems.add(dataset + " keeps nothing on the live target: name its rule (" + t.table() + ": ... or "
                            + (milestoned ? MILESTONED + ": current" : APPENDED + ": LastRows(n)")
                            + "); the compiler assumes no default");
                    continue;
                }
                switch (rule) {
                    case Protocol.PKeepRows r -> appendedOnly(dataset, milestoned, "LastRows(" + r.rows() + ")");
                    case Protocol.PKeepAll a -> appendedOnly(dataset, milestoned, "all");
                    case Protocol.PKeepFor f -> problems.add(dataset + " keeps Last('" + f.duration() + "'): a span of"
                            + " time is not kept on a live target yet (keep its latest rows, LastRows(n))");
                    case Protocol.PKeepCurrent c -> {
                        if (!milestoned) {
                            problems.add(dataset + " is appended and keeps current: one row a key is a milestoned"
                                    + " dataset's (BatchMilestoned)");
                        }
                    }
                    case Protocol.PKeepVersions v -> problems.add(dataset + " keeps versions on the live target:"
                            + " every version is the history tier's (docs/DEPLOYMENT_DESIGN_2026_11_14.md §5); a live"
                            + " target keeps current");
                }
            }
        }

        private void appendedOnly(String dataset, boolean milestoned, String rule) {
            if (milestoned) {
                problems.add(dataset + " is milestoned and keeps " + rule + ": a milestoned dataset keeps current or"
                        + " versions");
            }
        }

        /** Each {@code keep} scope a write mode's or a deployed dataset's, its rule one that write mode keeps. */
        private void scopes(Protocol.PDeploymentTarget live, List<Deployed> ingests) {
            List<String> datasets = new ArrayList<>();
            for (Deployed ingest : ingests) {
                datasets.addAll(ingest.datasetNames());
            }
            for (Protocol.PKeep k : live.keep()) {
                boolean rows = !(k.rule() instanceof Protocol.PKeepCurrent || k.rule() instanceof Protocol.PKeepVersions);
                if (k.scope().equals(APPENDED) && !rows || k.scope().equals(MILESTONED) && rows) {
                    problems.add(where + " keeps " + k.scope() + " datasets by a rule of the other write mode"
                            + " (appended: LastRows(n), Last('PT..'), all; milestoned: current, versions)");
                } else if (!k.scope().equals(APPENDED) && !k.scope().equals(MILESTONED)
                        && !datasets.contains(k.scope())) {
                    problems.add(where + " keeps " + k.scope() + ", which is no dataset of an ingest it deploys");
                }
            }
        }
    }
}
