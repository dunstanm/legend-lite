// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.compiler.spec.SetNodes;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.model.AssociationDefinition;
import com.legend.model.AssociationMapping;
import com.legend.model.AssociationPropertyMapping;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.EnumerationMapping;
import com.legend.model.FilterMapping;
import com.legend.model.FilterPointer;
import com.legend.model.JoinChainElement;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;
import com.legend.model.SetNode;
import com.legend.protocol.TypeExpression;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.legend.normalizer.MappingReferences.*;

/**
 * One relational set, walked once: every name its lines read is resolved, every line decided, and what the model
 * refuses is refused. With a pipeline the set's function is built as the walk goes; with none the walk only decides.
 */
final class SetWalk {
    /** The set with the lines it reads. */
    private final ClassMapping.Relational rcm;
    /** The set with every line it writes: {@link #rcm} where the walk only decides, and where it builds unless the
     *  set reads fewer lines than it writes ({@link UnionSynthesis#readLines}). */
    private final ClassMapping.Relational written;
    private final LegacyMappingDefinition.@com.legend.base.Nullable TableReference main;
    private final ResolvedMapping md;
    private final ModelBuilder model;
    private final Set<String> mapped;
    /** The set's main relation as the pipeline names it (canonical), and its database. */
    private final @com.legend.base.Nullable String mainTable;
    private final @com.legend.base.Nullable String mainDb;
    /** What a set's routes say of its chains. {@code routed}: the properties a routed join reaches, whose chains
     *  land where the routes say (per arm, or from the navigation's route list), in the pipeline alone.
     *  {@code held}: whether a chain is held to legend-pure's rule that each hop reads the table the chain has
     *  reached. */
    private record Routes(Set<String> routed, boolean held) {
    }

    /** The closure's association lines through joins ({@link MappingReferences#associationLines}). */
    private final Set<AssociationLine> associationLines;

    /** What the mapping's expansion records into; none while the walk only decides. */
    private final @com.legend.base.Nullable MappingLedger ledger;
    /** The pipeline the walk writes the set's function into, with a ledger. */
    private final @com.legend.base.Nullable Pipeline p;

    /**
     * The main table of {@code rcm}: the one it writes, whose database and relation the model holds, else the one
     * its lines' columns name (the inference's own refusals: none named by one table's columns, two databases).
     * None to name or infer and no set to extend, where neither upstream finds a table, is legend-pure's and
     * legend-engine's refusal at compile, in legend-pure's words; otherwise null is a gap of lite's inference:
     * nothing is built of the set, and its names are checked still.
     */
    static LegacyMappingDefinition.@com.legend.base.Nullable TableReference mainTableOf(ClassMapping.Relational rcm,
            ModelBuilder model) {
        if (rcm.mainTable() != null) {
            MappingReferences.mainTable(rcm.mainTable(), model);
            return rcm.mainTable();
        }
        LegacyMappingDefinition.TableReference main = MappingNormalizer.inferMainTable(rcm, model);
        if (main == null && rcm.extendsSetId() == null && MappingNormalizer.upstreamsFindNoTable(rcm)) {
            throw new ModelException(LegendCompileException.Phase.NORMALIZE, CompileKind.MAIN_TABLE_UNNAMED,
                    List.of(com.legend.protocol.Protocol.splitFqn(rcm.className())[1], "[]"));
        }
        return main;
    }

    /** A walk that only decides. */
    SetWalk(ClassMapping.Relational rcm,
            LegacyMappingDefinition.@com.legend.base.Nullable TableReference main, ResolvedMapping md,
            ModelBuilder model, Set<String> mapped, Set<AssociationLine> associationLines) {
        this.rcm = rcm;
        this.written = rcm;
        this.main = main;
        this.md = md;
        this.model = model;
        this.mapped = mapped;
        this.associationLines = associationLines;
        this.mainTable = main == null ? null : MappingNormalizer.canonicalTable(main.table());
        this.mainDb = main == null ? null : main.database();
        this.ledger = null;
        this.p = null;
    }

    /** A walk that decides and builds the set's function as it goes. {@code sourceOverride}: a source the
     *  pipeline starts from that is no table, a view's frame. */
    SetWalk(ClassMapping.Relational written, ResolvedMapping md, ModelBuilder model, MappingLedger ledger,
            com.legend.model.@com.legend.base.Nullable SetNode sourceOverride) {
        this.written = written;
        this.rcm = UnionSynthesis.readLines(md, written, model);
        this.main = java.util.Objects.requireNonNull(rcm.mainTable(), "relational set without ~mainTable");
        this.md = md;
        this.model = model;
        this.mapped = ledger.mapped();
        this.associationLines = ledger.associationLines();
        this.mainTable = MappingNormalizer.canonicalTable(main.table());
        this.mainDb = main.database();
        this.ledger = ledger;
        // the database is an element and the table a string, the shapes #>{db.TABLE}# produces
        this.p = new Pipeline(sourceOverride != null ? sourceOverride
                : com.legend.compiler.spec.SetNodes.tableRead(main.database(), mainTable), ledger, md.views(),
                md.names(), main.database(), model);
    }

    /** {@link MappingReferences#filterJoinFromItsTable}: the filter's chain, each hop from
     *  the table it has reached. */
    void filterChainFromItsTable(FilterMapping.JoinMediated jm) {
        chain(jm.joins(), jm.sourceDb(), null, mainTable, true, true);
    }

    /** {@link MappingReferences#associationChainsFromTheirTables}: an association line's chain, each hop from
     *  the table it has reached, the first from this set's. */
    void associationChainFromItsTable(PropertyMapping.Join line) {
        chain(line.joins(), line.database(), line.propertyName(), mainTable, true, true);
    }

    /** Whether {@code j} is a line of an association mapping of the closure, which the expansion's view injects
     *  into its source set (AssociationSynthesis.injectMultiHopAssociationPMs). */
    private boolean associationLine(PropertyMapping.Join j) {
        return associationLines.contains(new AssociationLine(j.propertyName(), j.joins()));
    }

    /**
     * The walk, in the order the set's function is written: an (INNER) filter's source, the routes, the lines'
     * own chains, the navigations inside expressions, the filter, the grouping, each line's value. Every step
     * decides first (a name found, a rule held, a refusal raised) and then, with a ledger, writes its part of the
     * pipeline. The set's parts where it builds, null where it only decides.
     */
    MappingNormalizer.@com.legend.base.Nullable RelationalParts run() {
        // an (INNER) ~filter's row-exploding source comes first: its chain from the main table as written, its
        // filter, its main table. The engine swaps the main table for a subselect that joins the filter's chain,
        // applies the condition and projects every base column under its own name: one row a matching child
        if (rcm.filter() instanceof FilterMapping.JoinMediated inner && inner.inner()) {
            chain(inner.joins(), inner.sourceDb(), null, main == null ? null : main.table(), true, true);
            DatabaseDefinition.FilterDefinition kept = filter(inner);
            if (main != null && model.findView(main.database(), main.table()).isEmpty()
                    && model.knowledge().table(main.database(), main.table()).isEmpty()) {
                throw refused(innerMainTableNotFound(main.table(), main.database(), rcm.className(),
                        md.qualifiedName()));
            }
            if (p != null) {
                p.expr = JoinChainEmission.innerFilteredSource(rcm, inner,
                        java.util.Objects.requireNonNull(kept, "a set the walk builds names its filter's database"),
                        model, md, java.util.Objects.requireNonNull(ledger));
            }
        }
        com.legend.model.SetNode.Row rowBind = new com.legend.model.SetNode.Row("row");
        Routes routes = routes();
        if (routes == null) {
            return null;
        }
        // pass 1: the lines' own chains. On a ~groupBy set a class's line waits: its navigation lands after
        // the grouping, over the grouped rows, on the group's key columns
        boolean grouped = !rcm.groupBy().isEmpty();
        for (PropertyMapping pm : rcm.propertyMappings()) {
            structural(pm, rcm.className(), new HashSet<>(), grouped && pm instanceof PropertyMapping.Join ? null : p,
                    routes);
        }
        // the lines' own joins: a ~distinct set is distinct by their keys and reads their slots
        Set<String> joinKeys = p == null ? Set.of() : new LinkedHashSet<>(p.joinKeys);
        Set<String> lineSlots = p == null ? Set.of() : new LinkedHashSet<>(p.aliasToTargetTable.keySet());
        // pass 2: the navigations in expressions and terminals, ~groupBy keys, a direct ~filter's condition.
        // A property mapping's are from the table, as legend-pure refuses them otherwise; a ~groupBy key's it
        // compiles (the probe g1, 2026-12-18); a store filter's are not probed, and keep main's answer
        List<JoinChainEmission.JoinNavSpec> nested = new ArrayList<>();
        JoinChainEmission.collectJoinNavigationsInPms(rcm.propertyMappings(), nested, md);
        int ofProperties = nested.size();
        for (RelationalOperation key : rcm.groupBy()) {
            JoinChainEmission.collectJoinNavigations(key, nested);
        }
        DatabaseDefinition.FilterDefinition direct = null;
        String directDb = null;
        RelationalOperation condition = null;
        NotImplementedException unread = null;
        if (rcm.filter() instanceof FilterMapping.Direct d) {
            directDb = switch (d.filter()) {
                case FilterPointer.Cross c -> c.db();
                case FilterPointer.Local l -> mainDb;
            };
            // a filter the database lacks is refused below, by its name (the miss is the answer here)
            direct = directDb == null ? null : MissProbe.knownMiss(model.findFilter(directDb, d.filter().name()));
            if (direct != null) {
                if (mainDb != null && mainTable != null) {
                    try {
                        condition = MappingNormalizer.directCondition(direct, java.util.Objects.requireNonNull(directDb),
                                mainDb, mainTable, md, model);
                    } catch (NotImplementedException gap) {
                        unread = gap;   // the set's view has no column for one the filter reads
                    }
                }
                JoinChainEmission.collectJoinNavigations(condition != null ? condition : direct.condition(), nested);
            }
        }
        for (int i = 0; i < nested.size(); i++) {
            JoinChainEmission.JoinNavSpec spec = nested.get(i);
            JoinChainEmission.walkChain(p, spec.chain(), spec.chainDb(), null, rcm.className(), mainDb, mainTable,
                    model, md, false, null, routes.held() && i < ofProperties);
        }
        // pass 3: a join-mediated ~filter's chain. That it starts at the set's table is legend-pure's rule
        // alone (legend-engine compiles the probe j1): an edition's check, filterJoinFromItsTable
        if (rcm.filter() instanceof FilterMapping.JoinMediated jm && !jm.inner()) {
            JoinChainEmission.walkChain(p, jm.joins(), jm.sourceDb(), null, rcm.className(), mainDb, mainTable,
                    model, md, false, null, false);
        }
        // the ~filter; a direct one's condition is translated with no join target
        if (rcm.filter() instanceof FilterMapping.Direct d && directDb != null) {
            if (direct == null) {
                throw refused(filterNotFound(d.filter().name(), directDb, rcm.className(), md.qualifiedName()));
            }
            if (condition != null) {
                noTarget(condition);
            }
            if (p != null) {
                if (unread != null) {
                    throw unread;
                }
                p.expr = MappingNormalizer.applyDirectFilter(p.expr, rowBind,
                        java.util.Objects.requireNonNull(mainTable), p, java.util.Objects.requireNonNull(condition,
                                "a set the walk builds has its main table, and its filter's condition is read"));
            }
        }
        if (rcm.filter() instanceof FilterMapping.JoinMediated jm && !jm.inner()) {
            DatabaseDefinition.FilterDefinition through = filter(jm);
            if (p != null) {
                p.expr = MappingNormalizer.applyJoinMediatedFilter(p.expr, rowBind,
                        java.util.Objects.requireNonNull(mainDb), java.util.Objects.requireNonNull(mainTable), p,
                        model, jm, java.util.Objects.requireNonNull(through,
                                "a set the walk builds names its filter's database"), md);
            }
        }
        if (grouped) {
            // ~groupBy: the keys and the aggregates' selectors are translated with no join target; the
            // properties read the grouped row, an enumeration's through its mapping
            for (RelationalOperation key : rcm.groupBy()) {
                noTarget(key);
            }
            for (PropertyMapping pm : rcm.propertyMappings()) {
                if (GroupBySynthesis.isAggregatePm(pm)
                        && GroupBySynthesis.pmAsRelationalOp(pm) instanceof RelationalOperation.FunctionCall fc
                        && fc.args().size() == 1) {
                    noTarget(fc.args().get(0));
                }
                if (enumerated(pm)) {
                    field(pm, rcm.className(), new LinkedHashSet<>(), null);
                }
            }
            if (p != null) {
                String table = java.util.Objects.requireNonNull(mainTable);
                p.expr = GroupBySynthesis.applyGroupBy(p.expr, rcm, rowBind, table, p, md);
                // the class's lines that waited navigate the grouped relation: the join condition's reads of the
                // set's row go to the grouped columns (one that is no group's key is a gap: a grouped set
                // cannot be navigated on what is not a key)
                Map<String, String> groupedNames = GroupBySynthesis.groupedKeyColumnNames(rcm, table);
                for (PropertyMapping pm : rcm.propertyMappings()) {
                    if (!(pm instanceof PropertyMapping.Join j)) {
                        continue;
                    }
                    if (j.joins().size() != 1) {
                        throw new NotImplementedException("multi-hop Join PM '" + j.propertyName()
                                + "' on a ~groupBy class is not supported yet; mapping=" + md.qualifiedName());
                    }
                    structural(j, rcm.className(), new HashSet<>(), p, routes);
                    p.expr = GroupBySynthesis.renameGroupedNavCond(p.expr, groupedNames, j.propertyName(), md);
                }
            }
        }
        Writing w = null;
        if (p != null) {
            String table = java.util.Objects.requireNonNull(mainTable);
            MappingNormalizer.applyDistinct(p, rcm, rowBind, table, joinKeys, lineSlots, grouped, md, model);
            Map<String, SetNode> scope = new LinkedHashMap<>();
            scope.put(table, rowBind);
            MappingNormalizer.seedAliasScope(scope, p, rowBind, table);
            w = new Writing(rowBind, scope, table, p);
        }
        // each line's value, decided and, with a pipeline, written as the field the instance holds. A dropped
        // route has no field, and a line lite does not read through its Binding is left out of the instance: a
        // query that reads either is refused
        Map<String, SetNode.Bound> fields = new LinkedHashMap<>();
        Map<String, SetNode.Bound> again = Map.of();
        for (PropertyMapping pm : rcm.propertyMappings()) {
            Writing into = w != null && !w.pipeline().droppedRoutedProps.contains(pm.propertyName())
                    && !MappingNormalizer.notReadThroughItsBinding(pm, rcm.className(), grouped, model) ? w : null;
            MappingNormalizer.CtorField cf = !grouped ? field(pm, rcm.className(), new LinkedHashSet<>(), into)
                    : into == null ? null : groupedField(pm, rcm.className(), into);
            if (cf != null) {
                again = MappingNormalizer.putField(fields, again, rcm.propertyMappings(), pm, cf, rcm.className(),
                        model);
            }
        }
        return p == null ? null : new MappingNormalizer.RelationalParts(p.expr, rowBind, fields, again, p);
    }

    /** The database's filter a ~filter through joins names; null where the filter names no database to look in
     *  (the chain has none and the set no main table). */
    private DatabaseDefinition.@com.legend.base.Nullable FilterDefinition filter(FilterMapping.JoinMediated jm) {
        String db = switch (jm.filter()) {
            case FilterPointer.Cross c -> c.db();
            case FilterPointer.Local l -> jm.sourceDb();
        };
        if (db == null) {
            return null;
        }
        return model.findFilter(db, jm.filter().name()).orElseThrow(
                () -> refused(filterNotFound(jm.filter().name(), db, rcm.className(), md.qualifiedName())));
    }

    /** One join chain ({@link JoinChainEmission#walkChain}, with no pipeline). {@code landings}: whether the
     *  expansion lands the hops this way (not a routed property's, whose routes land them). */
    private void chain(List<JoinChainElement> hops, @com.legend.base.Nullable String chainDb,
            @com.legend.base.Nullable String property, @com.legend.base.Nullable String source,
            boolean landings, boolean fromTable) {
        JoinChainEmission.walkChain(null, hops, chainDb, property, null, mainDb, source, model, md, false, null,
                landings && fromTable);
    }

    /**
     * The routed joins ({@code prop[setId]}), collected once: an Inline splice that returns to itself is refused
     * here. With a pipeline they are classified into it. Null where a property is routed under two owners, a gap
     * of lite's: nothing is built past it, and nothing more of this set is decided.
     */
    private @com.legend.base.Nullable Routes routes() {
        Map<String, List<PropertyMapping.Join>> routed = new LinkedHashMap<>();
        Map<String, List<PropertyMapping.Join>> unnamed = new java.util.HashMap<>();
        Map<String, String> owners = new LinkedHashMap<>();
        try {
            UnionSynthesis.collectRoutedJoins(rcm.propertyMappings(), rcm.className(), md, model, routed, unnamed,
                    owners, new LinkedHashSet<>());
        } catch (NotImplementedException gap) {
            if (p != null) {
                throw gap;
            }
            return null;
        }
        if (p == null) {
            return new Routes(routed.keySet(), true);
        }
        UnionSynthesis.classifyUnionRoutes(md, rcm, model, p, routed, unnamed, owners);
        return written == rcm ? new Routes(routed.keySet(), true) : routedAsWritten();
    }

    /** The routes of the set with every line it writes: a line it does not read still routes its property, so the
     *  chains of the lines it reads are held to the rule the set as written holds them to, and to none where its
     *  routes are a gap. */
    private Routes routedAsWritten() {
        Map<String, List<PropertyMapping.Join>> routed = new LinkedHashMap<>();
        try {
            UnionSynthesis.collectRoutedJoins(written.propertyMappings(), written.className(), md, model, routed,
                    new java.util.HashMap<>(), new LinkedHashMap<>(), new LinkedHashSet<>());
        } catch (NotImplementedException gap) {
            return new Routes(routed.keySet(), false);
        }
        return new Routes(routed.keySet(), true);
    }

    /**
     * Pass 1: the chains a line carries of itself, descending where an embedded block's lines and a spliced set's
     * do. A routed property's chain lands where its routes say, so it is held to no rule here, and one the
     * classification dropped writes nothing; that an association's line starts at the set's table is legend-pure's
     * rule alone, an edition's check ({@link MappingReferences#associationChainsFromTheirTables}).
     */
    private void structural(PropertyMapping pm, String owner, Set<String> splicing,
            @com.legend.base.Nullable Pipeline p, Routes routes) {
        switch (pm) {
            case PropertyMapping.Join j -> JoinChainEmission.walkChain(
                    p != null && p.droppedRoutedProps.contains(j.propertyName()) ? null : p, j.joins(),
                    j.database(), j.propertyName(), owner, mainDb, mainTable, model, md, true, j.targetSetId(),
                    routes.held() && !routes.routed().contains(j.propertyName()) && !associationLine(j));
            case PropertyMapping.JoinTerminalColumn jtc -> JoinChainEmission.walkChain(p, jtc.joins(),
                    jtc.database(), null, owner, mainDb, mainTable, model, md, false, null, routes.held());
            case PropertyMapping.LocalProperty lp -> structural(lp.body(), owner, splicing, p, routes);
            case PropertyMapping.OtherwiseEmbedded oe -> otherwise(oe, owner, splicing, p, routes);
            case PropertyMapping.Embedded emb -> {
                // the block's lines share the set's row, so their chains are the set's own; they map the
                // embedded class's properties
                String inner = classOf(owner, emb.propertyName());
                if (inner != null) {
                    for (PropertyMapping sub : emb.propertyMappings()) {
                        subLine(sub, inner, "Embedded", "; distinct same-named class-typed joins across embedded"
                                + " levels are a roadmap feature.", p);
                        structural(sub, inner, splicing, p, routes);
                    }
                }
            }
            case PropertyMapping.InlineEmbedded ie -> {
                // the spliced set's lines map its own class's properties (a subclass of the declared one)
                ClassMapping.Relational referenced = ownRelational(ie.setId());
                if (referenced != null && classOf(owner, ie.propertyName()) != null && splicing.add(ie.setId())) {
                    for (PropertyMapping sub : referenced.propertyMappings()) {
                        subLine(sub, referenced.className(), "Inline-embedded", ".", p);
                        structural(sub, referenced.className(), splicing, p, routes);
                    }
                    splicing.remove(ie.setId());
                }
            }
            default -> {
                // a column, an enumeration's, an expression: the navigations inside them are pass 2's
            }
        }
    }

    /** The class {@code property} of {@code owner} is declared to hold, or null: the property is of no class, or
     *  the model has no such owner (refused where a rule needs one). */
    private @com.legend.base.Nullable String classOf(String owner, String property) {
        ClassDefinition oc = MissProbe.knownMiss(model.knowledge().hierarchyClass(owner));
        return oc != null && model.knowledge().propertyType(oc, property) instanceof TypeExpression.NameRef nr
                ? nr.name() : null;
    }

    /** A line of an embedded block or of a spliced set, as the pipeline takes it: a navigation's slot is its
     *  property's name, so one the pipeline holds already for another class's property is a gap of lite's. */
    private void subLine(PropertyMapping sub, String inner, String kind, String rest,
            @com.legend.base.Nullable Pipeline p) {
        if (p == null) {
            return;
        }
        if (sub instanceof PropertyMapping.Join j && p.aliasToTargetTable.containsKey(j.propertyName())
                && JoinChainEmission.classTypedTargetIfMapped(inner, j.propertyName(), model, p.ledger()) != null
                && !inner.equals(p.navSlotOwner.get(j.propertyName()))) {
            throw new NotImplementedException(kind + " sub-PM '" + j.propertyName()
                    + "' collides with an existing pipeline slot of the same name" + rest + " Mapping="
                    + md.qualifiedName());
        }
        JoinChainEmission.recordNavSlotOwner(p, sub, inner, model);
    }

    /** An Otherwise-embedded line: its fallback's chain, a navigation the pipeline writes under the property's
     *  name (the terminal reads it beside the partial instance), then the partial's own lines. */
    private void otherwise(PropertyMapping.OtherwiseEmbedded oe, String owner, Set<String> splicing,
            @com.legend.base.Nullable Pipeline p, Routes routes) {
        if (!(oe.fallback() instanceof PropertyMapping.Join fallback)) {
            if (p != null) {
                throw new NotImplementedException("OtherwiseEmbedded PM '" + oe.propertyName() + "' fallback kind "
                        + oe.fallback().getClass().getSimpleName() + " not supported (Join only). Mapping="
                        + md.qualifiedName());
            }
            return;     // a gap of lite's: nothing is built past it, and this line is decided no further
        }
        ClassDefinition oc = model.knowledge().hierarchyClass(owner)
                .orElseThrow(() -> refused(otherwiseUnknownOwner(oe.propertyName(), owner, md.qualifiedName())));
        if (!(model.knowledge().propertyType(oc, oe.propertyName()) instanceof TypeExpression.NameRef nr)) {
            throw refused(otherwiseNonClass(oe.propertyName(), md.qualifiedName()));
        }
        boolean targetMapped = mapped.contains(nr.name());
        if (p != null && !targetMapped) {
            throw new NotImplementedException("OtherwiseEmbedded PM '" + oe.propertyName() + "' target class '"
                    + nr.name() + "' is not mapped; mapping=" + md.qualifiedName());
        }
        // the fallback's set is a pin the navigation carries (a route into that set's function); an unmapped
        // target is a gap met before the chain, whose joins are names still
        JoinChainEmission.walkChain(p, fallback.joins(), fallback.database(), oe.propertyName(), owner, mainDb,
                mainTable, model, md, true,
                fallback.targetSetId() != null ? fallback.targetSetId() : oe.fallbackSetId(),
                routes.held() && !routes.routed().contains(oe.propertyName()) && targetMapped);
        for (PropertyMapping sub : oe.embedded()) {
            subLine(sub, nr.name(), "Otherwise-embedded", ".", p);
            structural(sub, nr.name(), splicing, p, routes);
        }
    }

    /** What a line's value is written with: the row the instance is made from, the tables in its scope, the table a
     *  column that names none reads, the pipeline. */
    private record Writing(SetNode.Row row, Map<String, SetNode> scope, String defaultTable, Pipeline pipeline) {
    }

    private static boolean enumerated(PropertyMapping pm) {
        return pm instanceof PropertyMapping.EnumeratedColumn || pm instanceof PropertyMapping.EnumeratedExpression
                || pm instanceof PropertyMapping.JoinTerminalColumn jtc && jtc.enumMapped();
    }

    /**
     * One line's value: what it reads is decided (no {@code {target}} outside a join, an enumeration's mapping
     * found, an embedded block's class, a spliced set) and, with {@code w}, written as the field the instance
     * holds, read through its Binding where it has one. Null where the walk only decides this line.
     */
    private MappingNormalizer.@com.legend.base.Nullable CtorField field(PropertyMapping pm, String owner,
            Set<String> inlineStack, @com.legend.base.Nullable Writing w) {
        MappingNormalizer.CtorField read = read(pm, owner, inlineStack, w);
        return read == null ? null : throughBinding(read, pm, owner);
    }

    private MappingNormalizer.CtorField throughBinding(MappingNormalizer.CtorField read, PropertyMapping pm,
            String owner) {
        String bound = BoundDocument.readClass(owner, pm.propertyName(), pm.binding(), model);
        return bound == null ? read : new MappingNormalizer.CtorField(read.name(),
                BoundDocument.instance(bound, read.value(), model), read.isLocal());
    }

    /** A line of a {@code ~groupBy} set: the grouped row's column of its name (a navigation's slot), which holds
     *  an enumeration's code, decoded here. A line that is neither a key nor an aggregate has no column: it reads
     *  one of its own name, which the typer refuses on it. */
    private MappingNormalizer.CtorField groupedField(PropertyMapping pm, String owner, Writing w) {
        SetNode read = new SetNode.Read(w.row(),
                w.pipeline().groupedColumns.getOrDefault(pm.propertyName(), pm.propertyName()));
        String mappingId = switch (pm) {
            case PropertyMapping.EnumeratedColumn ec -> ec.enumMappingId();
            case PropertyMapping.EnumeratedExpression ee -> ee.enumMappingId();
            case PropertyMapping.JoinTerminalColumn jtc -> jtc.enumMappingId();
            default -> null;
        };
        return throughBinding(new MappingNormalizer.CtorField(pm.propertyName(), !enumerated(pm) ? read
                : MappingNormalizer.decode(found(enumeration(pm.propertyName(), mappingId, owner),
                        pm.propertyName(), owner), read), false),
                pm, owner);
    }

    /** The enumeration mapping {@code property} is read through: the one of the id, or for an anonymous reference
     *  the one of the property's declared enumeration. An anonymous reference under an owner the model lacks is
     *  no refusal of this rule's: null while the walk only decides, and a bug where it builds. */
    private @com.legend.base.Nullable EnumerationMapping enumeration(String property,
            @com.legend.base.Nullable String mappingId, String owner) {
        if (mappingId == null && model.knowledge().hierarchyClass(owner).isEmpty()) {
            return null;
        }
        MappingNormalizer.EnumDecode decode = MappingNormalizer.enumDecode(property, mappingId, md, owner, model);
        if (decode.refusal() != null) {
            throw refused(decode.refusal());
        }
        return decode.mapping();
    }

    /** The mapping a line the walk builds is decoded through. */
    private EnumerationMapping found(@com.legend.base.Nullable EnumerationMapping em, String property,
            String owner) {
        if (em == null) {
            throw new IllegalStateException("an enum-mapped property '" + property + "' of a class the model"
                    + " lacks, '" + owner + "'; mapping=" + md.qualifiedName());
        }
        return em;
    }

    private MappingNormalizer.@com.legend.base.Nullable CtorField read(PropertyMapping pm, String owner,
            Set<String> inlineStack, @com.legend.base.Nullable Writing w) {
        return switch (pm) {
            case PropertyMapping.EnumeratedExpression ee -> {
                noTarget(ee.expression());
                EnumerationMapping em = enumeration(ee.propertyName(), ee.enumMappingId(), owner);
                if (w == null) {
                    yield null;
                }
                yield new MappingNormalizer.CtorField(ee.propertyName(), MappingNormalizer.decode(
                        found(em, ee.propertyName(), owner),
                        MappingNormalizer.storeValue(pm, w.row(), w.pipeline(), () -> RelOpTranslator.value(
                                ee.expression(), w.scope(), null, w.row(), w.pipeline().view()))), false);
            }
            case PropertyMapping.Column col -> w == null ? null : new MappingNormalizer.CtorField(col.propertyName(),
                    DeclaredCoercions.coerceColumnToDeclared(RelOpTranslator.columnRead(col.table(), col.column(),
                            w.scope(), w.defaultTable(), w.pipeline().view()), col, owner, model,
                            w.pipeline().ledger()), false);
            case PropertyMapping.EnumeratedColumn ec -> {
                EnumerationMapping em = enumeration(ec.propertyName(), ec.enumMappingId(), owner);
                if (w == null) {
                    yield null;
                }
                yield new MappingNormalizer.CtorField(ec.propertyName(), MappingNormalizer.decode(
                        found(em, ec.propertyName(), owner),
                        RelOpTranslator.columnRead(ec.table(), ec.column(), w.scope(), w.defaultTable(),
                                w.pipeline().view())), false);
            }
            case PropertyMapping.Expression e -> {
                noTarget(e.expression());
                yield w == null ? null : new MappingNormalizer.CtorField(e.propertyName(),
                        DeclaredCoercions.coerceToDeclaredNumeric(MappingNormalizer.storeValue(pm, w.row(),
                                w.pipeline(), () -> RelOpTranslator.value(e.expression(), w.scope(), null, w.row(),
                                        w.pipeline().view())), e.propertyName(), owner, model), false);
            }
            case PropertyMapping.Join j -> {
                if (w == null) {
                    yield null;
                }
                // a class's line reads its navigation's slot, any other its last hop's sub-row
                String slot = JoinChainEmission.classTypedTarget(owner, j.propertyName(), model) != null
                        ? JoinChainEmission.navSlotFor(w.pipeline(), j.propertyName())
                        : JoinChainEmission.slotFor(w.pipeline(), j.database(), j.joins());
                yield new MappingNormalizer.CtorField(j.propertyName(), new SetNode.Read(w.row(), slot), false);
            }
            case PropertyMapping.JoinTerminalColumn jtc -> {
                noTarget(jtc.terminalColumn());
                EnumerationMapping em = jtc.enumMapped()
                        ? enumeration(jtc.propertyName(), jtc.enumMappingId(), owner) : null;
                if (w == null) {
                    yield null;
                }
                String alias = JoinChainEmission.slotFor(w.pipeline(), jtc.database(), jtc.joins());
                Map<String, SetNode> scope = new LinkedHashMap<>(w.scope());
                String terminalTable = w.pipeline().aliasToTargetTable.get(alias);
                if (terminalTable != null) {
                    scope.put(terminalTable, new SetNode.Read(w.row(), alias));
                }
                SetNode read = RelOpTranslator.value(jtc.terminalColumn(), scope, null, w.row(),
                        w.pipeline().view());
                // read as the declared property with no cast (an Integer property over a DOUBLE column gives
                // the engine's rows, the raw doubles); wrapped only where the kinds truly differ
                yield new MappingNormalizer.CtorField(jtc.propertyName(), jtc.enumMapped()
                        ? MappingNormalizer.decode(found(em, jtc.propertyName(), owner), read)
                        : DeclaredCoercions.declaredAssertion(read, jtc, owner, model, w.pipeline().ledger()),
                        false);
            }
            case PropertyMapping.LocalProperty lp -> {
                MappingNormalizer.CtorField inner = field(lp.body(), owner, inlineStack, w);
                yield inner == null ? null : new MappingNormalizer.CtorField(lp.propertyName(), inner.value(), true);
            }
            case PropertyMapping.Embedded emb -> {
                SetNode instance = embedded(emb.propertyName(), emb.propertyMappings(), owner, null, inlineStack, w);
                yield instance == null ? null
                        : new MappingNormalizer.CtorField(emb.propertyName(), instance, false);
            }
            case PropertyMapping.InlineEmbedded ie -> {
                SetNode instance = inline(ie, owner, inlineStack, w);
                yield instance == null ? null : new MappingNormalizer.CtorField(ie.propertyName(), instance, false);
            }
            case PropertyMapping.OtherwiseEmbedded oe -> {
                // the partial instance beside the fallback's navigation, which pass 1 wrote under the property's
                // name
                SetNode partial = embedded(oe.propertyName(), oe.embedded(), owner, null, inlineStack, w);
                yield partial == null || w == null ? null : new MappingNormalizer.CtorField(oe.propertyName(),
                        SetNodes.exact(Pure.Lite.OTHERWISE,
                                List.of(partial, new SetNode.Read(w.row(), oe.propertyName()))), false);
            }
        };
    }

    /** An embedded block's instance: its lines map the properties of the class the property holds, or of
     *  {@code innerOverride}, the class of a spliced set (a subclass of the declared one, whose own properties the
     *  declared class lacks). Its lines' chains are the set's own (pass 1). */
    private @com.legend.base.Nullable SetNode embedded(String property, List<PropertyMapping> subs, String owner,
            @com.legend.base.Nullable String innerOverride, Set<String> inlineStack,
            @com.legend.base.Nullable Writing w) {
        ClassDefinition oc = model.knowledge().hierarchyClass(owner)
                .orElseThrow(() -> refused(embeddedUnknownOwner(property, owner, md.qualifiedName())));
        String inner = innerOverride != null ? innerOverride
                : model.knowledge().propertyType(oc, property) instanceof TypeExpression.NameRef nr
                        ? nr.name() : null;
        if (inner == null) {
            throw refused(embeddedNonClass(property, owner, md.qualifiedName()));
        }
        Map<String, SetNode.Bound> fields = new LinkedHashMap<>();
        Map<String, SetNode.Bound> again = Map.of();
        for (PropertyMapping sub : subs) {
            Writing into = w != null && !MappingNormalizer.notReadThroughItsBinding(sub, inner, false, model)
                    ? w : null;
            // a navigation reads the slot pass 1 wrote; to a class no set maps there is no instance to read
            if (into != null && sub instanceof PropertyMapping.Join j && JoinChainEmission.classTypedTargetIfMapped(
                    inner, j.propertyName(), model, into.pipeline().ledger()) == null) {
                throw new NotImplementedException("Embedded sub-PM '" + j.propertyName() + "' on '" + property
                        + "' is a class-typed Join to an UNMAPPED target class \u2014 no instance to bind. Mapping="
                        + md.qualifiedName());
            }
            MappingNormalizer.CtorField cf = field(sub, inner, inlineStack, into);
            if (cf != null) {
                again = MappingNormalizer.putField(fields, again, subs, sub, cf, inner, model);
            }
        }
        return w == null ? null : MappingNormalizer.buildNewInstanceToOne(inner, fields, again, model);
    }

    /** An Inline splice's instance: the referenced set, exactly one across the include closure (legend-engine
     *  asserts it, "Found too many or not enough matches"), of the declared class or a subclass, never splicing
     *  itself: an Inline reference is the one way an embedded block can return to itself, told by set id. */
    private @com.legend.base.Nullable SetNode inline(PropertyMapping.InlineEmbedded ie, String owner,
            Set<String> inlineStack, @com.legend.base.Nullable Writing w) {
        List<ClassMapping.Relational> matches = new ArrayList<>();
        for (LegacyMappingDefinition m : md.closure()) {
            for (ClassMapping cm : m.classMappings()) {
                if (cm instanceof ClassMapping.Relational r
                        && java.util.Objects.equals(ResolvedMapping.idOf(r), ie.setId())) {
                    matches.add(r);
                }
            }
        }
        if (matches.isEmpty()) {
            throw refused(inlineUnknownSet(ie.propertyName(), ie.setId(), md.qualifiedName()));
        }
        if (matches.size() > 1) {
            throw refused(inlineAmbiguousSet(ie.propertyName(), ie.setId(), matches.size(),
                    matches.stream().map(ClassMapping::className).distinct().toList(), md.qualifiedName()));
        }
        ClassMapping.Relational referenced = matches.get(0);
        ClassDefinition oc = MissProbe.knownMiss(model.knowledge().hierarchyClass(owner));
        if (oc != null && model.knowledge().propertyType(oc, ie.propertyName()) instanceof TypeExpression.NameRef dn
                && !model.knowledge().isSubtype(referenced.className(), dn.name())) {
            throw refused(inlineNotSubtype(ie.propertyName(), ie.setId(), referenced.className(), dn.name(),
                    md.qualifiedName()));
        }
        if (!inlineStack.add(ie.setId())) {
            throw refused(inlineCycle(ie.setId(), ie.propertyName(), owner, inlineStack, md.qualifiedName()));
        }
        try {
            return embedded(ie.propertyName(), referenced.propertyMappings(), owner, referenced.className(),
                    inlineStack, w);
        } finally {
            inlineStack.remove(ie.setId());
        }
    }

    /** A relational operation translated with no join target (RelOpTranslator.translate): no {@code {target}}
     *  in it, a join navigation's terminal included. */
    private void noTarget(RelationalOperation op) {
        for (RelationalOperation o : op.descendants()) {
            if (o instanceof RelationalOperation.TargetColumnRef t) {
                throw refused(targetOutsideJoin(t.column()));
            }
        }
    }

    /** The first of this mapping's own Relational sets with id {@code setId} (the structural walks' rule). */
    private ClassMapping.@com.legend.base.Nullable Relational ownRelational(String setId) {
        for (ClassMapping cm : md.classMappings()) {
            if (cm instanceof ClassMapping.Relational r2
                    && java.util.Objects.equals(ResolvedMapping.idOf(r2), setId)) {
                return r2;
            }
        }
        return null;
    }
}
