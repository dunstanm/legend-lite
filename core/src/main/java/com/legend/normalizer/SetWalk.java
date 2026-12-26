// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.compiler.spec.SetNodes;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.EnumerationMapping;
import com.legend.model.FilterMapping;
import com.legend.model.JoinChainElement;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PoisonKey;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;
import com.legend.model.SetNode;
import com.legend.protocol.TypeExpression;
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
    /** The set as it was resolved: with every line it writes where the walk only decides, with the lines it
     *  reads where it builds ({@link ResolvedSet#read}). */
    private final ResolvedSet tree;
    /** {@link #tree}'s set. */
    private final ClassMapping.Relational rcm;
    private final LegacyMappingDefinition.@com.legend.base.Nullable TableReference main;
    private final ResolvedMapping md;
    private final ModelBuilder model;
    private final Set<String> mapped;
    /** The set's main relation as the pipeline names it (canonical), and its database. */
    private final @com.legend.base.Nullable String mainTable;
    private final @com.legend.base.Nullable String mainDb;
    /** The closure's association lines through joins ({@link MappingReferences#associationLines}). */
    private final Map<String, List<List<JoinChainElement>>> associationLines;

    /** What the mapping's expansion records into; none while the walk only decides. */
    private final @com.legend.base.Nullable MappingLedger ledger;
    /** The pipeline the walk writes the set's function into, with a ledger. */
    private final @com.legend.base.Nullable Pipeline p;

    /**
     * The main table of {@code rcm}: the one it writes, whose database and relation the model holds, else the one
     * its lines' columns name (the inference's own refusals: none named by one table's columns, two databases).
     * None to name or infer and no set to extend, where neither upstream finds a table, is legend-pure's and
     * legend-engine's refusal at compile, in legend-pure's words; otherwise null is a gap of lite's inference:
     * nothing is built of the set, and its names are checked still. {@code frame}: the set's, which found what
     * its columns name.
     */
    static LegacyMappingDefinition.@com.legend.base.Nullable TableReference mainTableOf(ClassMapping.Relational rcm,
            SetFrame frame, ModelBuilder model) {
        if (rcm.mainTable() != null) {
            MappingReferences.mainTable(rcm.mainTable(), model);
            return rcm.mainTable();
        }
        LegacyMappingDefinition.TableReference main = frame.named();
        if (main == null && rcm.extendsSetId() == null && MappingNormalizer.upstreamsFindNoTable(rcm)) {
            throw new ModelException(LegendCompileException.Phase.NORMALIZE, CompileKind.MAIN_TABLE_UNNAMED,
                    List.of(com.legend.protocol.Protocol.splitFqn(rcm.className())[1], "[]"));
        }
        return main;
    }

    /** A walk that only decides. */
    SetWalk(ResolvedSet tree, ResolvedMapping md, ModelBuilder model, Set<String> mapped,
            Map<String, List<List<JoinChainElement>>> associationLines) {
        this.tree = tree;
        this.rcm = tree.set();
        this.main = tree.main();
        this.md = md;
        this.model = model;
        this.mapped = mapped;
        this.associationLines = associationLines;
        this.mainTable = main == null ? null : MappingNormalizer.canonicalTable(main.table());
        this.mainDb = main == null ? null : main.database();
        this.ledger = null;
        this.p = null;
    }

    /** A walk that decides and builds the set's function as it goes. {@code resolved}: the set as the mapping's
     *  record resolved it; null for a set the record did not resolve, which is resolved here.
     *  {@code sourceOverride}: a source the pipeline starts from that is no table, a view's frame. */
    SetWalk(ClassMapping.Relational written, @com.legend.base.Nullable ResolvedSet resolved, ResolvedMapping md,
            ModelBuilder model, MappingLedger ledger, com.legend.model.@com.legend.base.Nullable SetNode sourceOverride) {
        this.main = java.util.Objects.requireNonNull(written.mainTable(), "relational set without ~mainTable");
        this.tree = (resolved != null ? resolved.over(written) : ResolvedSet.of(written, main,
                SetFrame.through(written, main.database(), md, model), md, model, null)).read();
        this.rcm = tree.set();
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
                md.names());
    }

    /** One chain of a set whose main table is {@code main}, each hop held to read the table the chain has reached,
     *  the first the set's ({@link MappingReferences#filterJoinFromItsTable},
     *  {@link MappingReferences#associationChainsFromTheirTables}). */
    static void fromItsTable(List<JoinChainElement> hops, @com.legend.base.Nullable String chainDb,
            @com.legend.base.Nullable String property,
            LegacyMappingDefinition.@com.legend.base.Nullable TableReference main, ResolvedMapping md,
            ModelBuilder model) {
        fromItsTable(ResolvedSet.chain(hops, chainDb, property, main == null ? null : main.database(), model, md),
                property, main, md, model);
    }

    /** {@link #fromItsTable(List, String, String, LegacyMappingDefinition.TableReference, ResolvedMapping,
     *  ModelBuilder)} of a chain already resolved. */
    static void fromItsTable(ResolvedSet.Chain chain, @com.legend.base.Nullable String property,
            LegacyMappingDefinition.@com.legend.base.Nullable TableReference main, ResolvedMapping md,
            ModelBuilder model) {
        JoinChainEmission.walkChain(null, chain, property, null, main == null ? null : main.database(),
                main == null ? null : MappingNormalizer.canonicalTable(main.table()), model, md, true);
    }

    /** Whether {@code j} is a line of an association mapping of the closure, which the expansion's view injects
     *  into its source set (AssociationSynthesis.injectMultiHopAssociationPMs). */
    private boolean associationLine(PropertyMapping.Join j) {
        return associationLines.getOrDefault(j.propertyName(), List.of()).contains(j.joins());
    }

    /**
     * The walk, in the order the set's function is written: an (INNER) filter's source, the routes, the lines'
     * own chains, the navigations inside expressions, the filter, the grouping, each line's value. Every step
     * decides first (a name found, a rule held, a refusal raised) and then, with a ledger, writes its part of the
     * pipeline. The set's parts.
     */
    MappingNormalizer.RelationalParts run() {
        innerSource();
        return java.util.Objects.requireNonNull(passes(java.util.Objects.requireNonNull(routes())));
    }

    /** The walk where it only decides. Nothing is decided past routes that are a gap of lite's. */
    void decide() {
        innerSource();
        ResolvedSet.Routed routes = routes();
        if (routes != null) {
            passes(routes);
        }
    }

    /** The filter's steps alone, deciding: of a set that reads, but for its filter, as a set held to every rule. */
    void decideFilter() {
        innerSource();
        filter(new com.legend.model.SetNode.Row("row"));
    }

    private void innerSource() {
        // an (INNER) ~filter's row-exploding source comes first: its chain from the main table as written, its
        // filter, its main table. The engine swaps the main table for a subselect that joins the filter's chain,
        // applies the condition and projects every base column under its own name: one row a matching child
        if (rcm.filter() instanceof FilterMapping.JoinMediated inner && inner.inner()) {
            JoinChainEmission.walkChain(null, java.util.Objects.requireNonNull(tree.throughFilter()), null, null,
                    mainDb, main == null ? null : main.table(), model, md, true);
            DatabaseDefinition.FilterDefinition kept = filter(inner);
            if (main != null && tree.innerMainMissing()) {
                throw refused(innerMainTableNotFound(main.table(), main.database(), rcm.className(),
                        md.qualifiedName()));
            }
            if (p != null) {
                p.expr = JoinChainEmission.innerFilteredSource(rcm, inner,
                        java.util.Objects.requireNonNull(kept, "a set the walk builds names its filter's database"),
                        model, md, java.util.Objects.requireNonNull(ledger));
            }
        }
    }

    /** The passes after the routes; the set's parts where the walk builds, null where it only decides. */
    private MappingNormalizer.@com.legend.base.Nullable RelationalParts passes(ResolvedSet.Routed routes) {
        com.legend.model.SetNode.Row rowBind = new com.legend.model.SetNode.Row("row");
        // pass 1: the lines' own chains. On a ~groupBy set a class's line waits: its navigation lands after
        // the grouping, over the grouped rows, on the group's key columns
        boolean grouped = !rcm.groupBy().isEmpty();
        List<PropertyMapping> pms = rcm.propertyMappings();
        for (int i = 0; i < pms.size(); i++) {
            structural(pms.get(i), tree.lines().get(i), rcm.className(), tree.declared(), i, new HashSet<>(),
                    grouped && pms.get(i) instanceof PropertyMapping.Join ? null : p, routes);
        }
        // the lines' own joins: a ~distinct set is distinct by their keys and reads their slots
        Set<String> joinKeys = p == null ? Set.of() : new LinkedHashSet<>(p.joinKeys);
        Set<String> lineSlots = p == null ? Set.of() : new LinkedHashSet<>(p.aliasToTargetTable.keySet());
        // pass 2: the navigations in expressions and terminals, ~groupBy keys, a direct ~filter's condition.
        // A property mapping's are from the table, as legend-pure refuses them otherwise; a ~groupBy key's it
        // compiles (the probe g1, 2026-12-18); a store filter's are not probed, and keep main's answer
        navigations(tree.inLines(), held(routes));
        navigations(tree.inKeys(), false);
        filter(rowBind);
        return grouped(rowBind, routes, joinKeys, lineSlots);
    }

    /** The ~filter: the navigations inside a direct one's condition, a join-mediated one's chain, then the filter
     *  itself, found and, with a pipeline, applied. */
    private void filter(com.legend.model.SetNode.Row rowBind) {
        // a filter the database lacks is refused below, by its name
        ResolvedSet.Direct found = tree.direct();
        DatabaseDefinition.FilterDefinition direct = found == null ? null : found.filter();
        String directDb = found == null ? null : found.db();
        navigations(tree.inFilter(), false);
        // pass 3: a join-mediated ~filter's chain. That it starts at the set's table is legend-pure's rule
        // alone (legend-engine compiles the probe j1): an edition's check, filterJoinFromItsTable
        if (rcm.filter() instanceof FilterMapping.JoinMediated jm && !jm.inner()) {
            JoinChainEmission.walkChain(p, java.util.Objects.requireNonNull(tree.throughFilter()), null,
                    null, mainDb, mainTable, model, md, false);
        }
        // the ~filter; a direct one's condition is translated with no join target
        if (rcm.filter() instanceof FilterMapping.Direct d && directDb != null) {
            if (direct == null) {
                throw refused(filterNotFound(d.filter().name(), directDb, rcm.className(), md.qualifiedName()));
            }
            directFilterTarget(direct, directDb);
            if (p != null) {
                p.expr = MappingNormalizer.applyDirectFilter(p.expr, rowBind, java.util.Objects.requireNonNull(mainDb),
                        java.util.Objects.requireNonNull(mainTable), p, model, direct, directDb, md);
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
    }

    /** The grouping, then each line's value. */
    private MappingNormalizer.@com.legend.base.Nullable RelationalParts grouped(com.legend.model.SetNode.Row rowBind,
            ResolvedSet.Routed routes, Set<String> joinKeys, Set<String> lineSlots) {
        boolean grouped = !rcm.groupBy().isEmpty();
        List<PropertyMapping> pms = rcm.propertyMappings();
        if (grouped) {
            // ~groupBy: the keys and the aggregates' selectors are translated with no join target; the
            // properties read the grouped row, an enumeration's through its mapping
            for (RelationalOperation key : rcm.groupBy()) {
                noTarget(key);
            }
            for (int i = 0; i < pms.size(); i++) {
                PropertyMapping pm = pms.get(i);
                if (GroupBySynthesis.isAggregatePm(pm)
                        && GroupBySynthesis.pmAsRelationalOp(pm) instanceof RelationalOperation.FunctionCall fc
                        && fc.args().size() == 1) {
                    noTarget(fc.args().get(0));
                }
                if (enumerated(pm)) {
                    field(pm, tree.lines().get(i), tree.stored(i), rcm.className(), tree.declared(), i,
                            new LinkedHashSet<>(), null);
                }
            }
            if (p != null) {
                String table = java.util.Objects.requireNonNull(mainTable);
                p.expr = GroupBySynthesis.applyGroupBy(p.expr, rcm, rowBind, table, p, md);
                // the class's lines that waited navigate the grouped relation: the join condition's reads of the
                // set's row go to the grouped columns (one that is no group's key is a gap: a grouped set
                // cannot be navigated on what is not a key)
                Map<String, String> groupedNames = GroupBySynthesis.groupedKeyColumnNames(rcm, table);
                for (int i = 0; i < pms.size(); i++) {
                    if (!(pms.get(i) instanceof PropertyMapping.Join j)) {
                        continue;
                    }
                    if (j.joins().size() != 1) {
                        throw new NotImplementedException("multi-hop Join PM '" + j.propertyName()
                                + "' on a ~groupBy class is not supported yet; mapping=" + md.qualifiedName());
                    }
                    structural(j, tree.lines().get(i), rcm.className(), tree.declared(), i, new HashSet<>(), p,
                            routes);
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
        Declared declared = tree.declared();
        for (int i = 0; i < pms.size(); i++) {
            PropertyMapping pm = pms.get(i);
            Writing into = w != null && !tree.routes().dropped().containsKey(pm.propertyName())
                    && !MappingNormalizer.notReadThroughItsBinding(pm, tree.lines().get(i), rcm.className(),
                            declared, grouped)
                    ? w : null;
            MappingNormalizer.CtorField cf = !grouped
                    ? field(pm, tree.lines().get(i), tree.stored(i), rcm.className(), declared, i,
                            new LinkedHashSet<>(), into)
                    : into == null ? null : groupedField(pm, tree.lines().get(i), rcm.className(), declared, i, into);
            if (cf != null) {
                again = MappingNormalizer.putField(fields, again, pms, pm, cf, type(declared, i), model);
            }
        }
        return p == null ? null
                : new MappingNormalizer.RelationalParts(p.expr, rowBind, fields, again, p, declared);
    }

    /** The database's filter a ~filter through joins names; null where the filter names no database to look in
     *  (the chain has none and the set no main table). */
    private DatabaseDefinition.@com.legend.base.Nullable FilterDefinition filter(FilterMapping.JoinMediated jm) {
        ResolvedSet.Direct found = tree.joined();
        if (found == null) {
            return null;
        }
        if (found.filter() == null) {
            throw refused(filterNotFound(jm.filter().name(), found.db(), rcm.className(), md.qualifiedName()));
        }
        return found.filter();
    }

    /** A direct ~filter's condition as applyDirectFilter translates it: through the set's view frame, or with
     *  a view's columns read through to their expressions. */
    private void directFilterTarget(DatabaseDefinition.FilterDefinition fd, String filterDb) {
        if (mainDb == null || mainTable == null) {
            return;
        }
        RelationalOperation condition;
        try {
            condition = model.findView(mainDb, mainTable).isPresent()
                    ? ViewRelation.frameRewriteIfView(fd.condition(), mainDb, mainTable, md, model)
                    : ViewRelation.inlineViewRefs(fd.condition(), filterDb, model);
        } catch (NotImplementedException gap) {
            return;
        }
        noTarget(condition);
    }

    /** The join navigations inside expressions, each walked from the set's table. */
    private void navigations(List<ResolvedSet.Chain> chains, boolean held) {
        for (ResolvedSet.Chain chain : chains) {
            JoinChainEmission.walkChain(p, chain, null, null, mainDb, mainTable, model, md, held);
        }
    }

    /**
     * The routed joins ({@code prop[setId]}) of the lines the set writes, as its resolution gathered them: an Inline
     * splice that returns to itself is refused here. Null where a property is routed under two owners, a gap of
     * lite's: nothing is built past it, and nothing more of this set is decided.
     */
    private ResolvedSet.@com.legend.base.Nullable Routed routes() {
        ResolvedSet.Routed written = tree.routed();
        if (p == null) {
            if (written.refusal() != null) {
                throw refused(written.refusal());
            }
            return written.gap() == null ? written : null;
        }
        Routes read = tree.routes();
        if (read.refusal() != null) {
            throw refused(read.refusal());
        }
        read.dropped().forEach((property, reason) -> p.ledger().poison(new PoisonKey.ForClass(rcm.className()),
                "property '" + property + "' routes to " + reason + "; the property is dropped from this synthesis"));
        if (read.gap() != null) {
            throw new NotImplementedException(read.gap());
        }
        return written;
    }

    /** Where the chain of {@code line}, a line of {@code property} that its class declares to hold {@code type},
     *  goes. */
    private JoinChainEmission.Navigated navigated(String property, ResolvedSet.Line line,
            @com.legend.base.Nullable TypeExpression type) {
        return new JoinChainEmission.Navigated(type, line.pin(), tree.routes().several().get(property));
    }

    /** Whether a chain is held to legend-pure's rule that each hop reads the table the chain has reached: a line the
     *  set does not read still routes its property, so the lines it reads are held as the set as written holds them,
     *  and to none where its routes are a gap. A routed property's chain is held to none: it lands where the routes
     *  say, in the pipeline alone. */
    private static boolean held(ResolvedSet.Routed routes) {
        return routes.gap() == null;
    }

    /**
     * Pass 1: the chains a line carries of itself, descending where an embedded block's lines and a spliced set's
     * do. A routed property's chain lands where its routes say, so it is held to no rule here, and one the
     * classification dropped writes nothing; that an association's line starts at the set's table is legend-pure's
     * rule alone, an edition's check ({@link MappingReferences#associationChainsFromTheirTables}).
     * {@code pm} is line {@code at} of a run of lines of {@code owner}; {@code declared}: what {@code owner}
     * declares of them, null where the model has no such class.
     */
    private void structural(PropertyMapping pm, ResolvedSet.Line line, String owner,
            @com.legend.base.Nullable Declared declared, int at, Set<String> splicing,
            @com.legend.base.Nullable Pipeline p, ResolvedSet.Routed routes) {
        switch (pm) {
            case PropertyMapping.Join j -> {
                Pipeline into = p != null && tree.routes().dropped().containsKey(j.propertyName()) ? null : p;
                JoinChainEmission.walkChain(into, java.util.Objects.requireNonNull(line.chain()), j.propertyName(),
                        into == null ? null : navigated(j.propertyName(), line, type(declared, at)), mainDb,
                        mainTable, model, md,
                        held(routes) && !routes.properties().contains(j.propertyName()) && !associationLine(j));
            }
            case PropertyMapping.JoinTerminalColumn jtc -> JoinChainEmission.walkChain(p,
                    java.util.Objects.requireNonNull(line.chain()), null, null, mainDb, mainTable, model, md,
                    held(routes));
            case PropertyMapping.LocalProperty lp -> structural(lp.body(), line.subs().get(0), owner,
                    declared == null ? null : declared.block(at), 0, splicing, p, routes);
            case PropertyMapping.OtherwiseEmbedded oe -> otherwise(line, oe, owner, declared, at, splicing, p, routes);
            case PropertyMapping.Embedded emb -> {
                // the block's lines share the set's row, so their chains are the set's own; they map the
                // embedded class's properties
                if (declared != null && declared.type(at) instanceof TypeExpression.NameRef inner) {
                    Declared block = declared.block(at);
                    for (int i = 0; i < line.subs().size(); i++) {
                        PropertyMapping sub = emb.propertyMappings().get(i);
                        subLine(sub, inner.name(), type(block, i), "Embedded", "; distinct same-named class-typed"
                                + " joins across embedded levels are a roadmap feature.", p);
                        structural(sub, line.subs().get(i), inner.name(), block, i, splicing, p, routes);
                    }
                }
            }
            case PropertyMapping.InlineEmbedded ie -> {
                // the spliced set's lines map its own class's properties (a subclass of the declared one)
                ResolvedSet.Splice spliced = java.util.Objects.requireNonNull(line.splice());
                ClassMapping.Relational referenced = spliced.own();
                if (referenced != null && type(declared, at) instanceof TypeExpression.NameRef
                        && splicing.add(ie.setId())) {
                    Declared splice = spliced.declared();
                    for (int i = 0; i < line.subs().size(); i++) {
                        PropertyMapping sub = referenced.propertyMappings().get(i);
                        subLine(sub, referenced.className(), type(splice, i), "Inline-embedded", ".", p);
                        structural(sub, line.subs().get(i), referenced.className(), splice, i, splicing, p, routes);
                    }
                    splicing.remove(ie.setId());
                }
            }
            default -> {
                // a column, an enumeration's, an expression: the navigations inside them are pass 2's
            }
        }
    }

    /** What line {@code at}'s property is declared to hold; null where its class declares no property of the
     *  name, or the model has no such class. */
    private static @com.legend.base.Nullable TypeExpression type(@com.legend.base.Nullable Declared declared,
            int at) {
        return declared == null ? null : declared.type(at);
    }

    /** A line of an embedded block or of a spliced set, as the pipeline takes it: a navigation's slot is its
     *  property's name, so one the pipeline holds already for another class's property is a gap of lite's.
     *  {@code subType}: what {@code inner} declares the line's property to hold. */
    private void subLine(PropertyMapping sub, String inner, @com.legend.base.Nullable TypeExpression subType,
            String kind, String rest, @com.legend.base.Nullable Pipeline p) {
        if (p == null) {
            return;
        }
        if (sub instanceof PropertyMapping.Join j && p.aliasToTargetTable.containsKey(j.propertyName())
                && JoinChainEmission.classTypedTargetIfMapped(subType, model, p.ledger()) != null
                && !inner.equals(p.navSlotOwner.get(j.propertyName()))) {
            throw new NotImplementedException(kind + " sub-PM '" + j.propertyName()
                    + "' collides with an existing pipeline slot of the same name" + rest + " Mapping="
                    + md.qualifiedName());
        }
        JoinChainEmission.recordNavSlotOwner(p, sub, inner, subType, model);
    }

    /** An Otherwise-embedded line: its fallback's chain, a navigation the pipeline writes under the property's
     *  name (the terminal reads it beside the partial instance), then the partial's own lines. */
    private void otherwise(ResolvedSet.Line line, PropertyMapping.OtherwiseEmbedded oe, String owner,
            @com.legend.base.Nullable Declared declared, int at, Set<String> splicing,
            @com.legend.base.Nullable Pipeline p, ResolvedSet.Routed routes) {
        if (!(oe.fallback() instanceof PropertyMapping.Join)) {
            if (p != null) {
                throw new NotImplementedException("OtherwiseEmbedded PM '" + oe.propertyName() + "' fallback kind "
                        + oe.fallback().getClass().getSimpleName() + " not supported (Join only). Mapping="
                        + md.qualifiedName());
            }
            return;     // a gap of lite's: nothing is built past it, and this line is decided no further
        }
        if (declared == null) {
            throw refused(otherwiseUnknownOwner(oe.propertyName(), owner, md.qualifiedName()));
        }
        if (!(declared.type(at) instanceof TypeExpression.NameRef nr)) {
            throw refused(otherwiseNonClass(oe.propertyName(), md.qualifiedName()));
        }
        boolean targetMapped = mapped.contains(nr.name());
        if (p != null && !targetMapped) {
            throw new NotImplementedException("OtherwiseEmbedded PM '" + oe.propertyName() + "' target class '"
                    + nr.name() + "' is not mapped; mapping=" + md.qualifiedName());
        }
        // the fallback's set is a pin the navigation carries (a route into that set's function); an unmapped
        // target is a gap met before the chain, whose joins are names still
        JoinChainEmission.walkChain(p, java.util.Objects.requireNonNull(line.chain()), oe.propertyName(),
                p == null ? null : navigated(oe.propertyName(), line, nr), mainDb, mainTable, model, md,
                held(routes) && !routes.properties().contains(oe.propertyName()) && targetMapped);
        Declared block = declared.block(at);
        for (int i = 0; i < line.subs().size(); i++) {
            PropertyMapping sub = oe.embedded().get(i);
            subLine(sub, nr.name(), type(block, i), "Otherwise-embedded", ".", p);
            structural(sub, line.subs().get(i), nr.name(), block, i, splicing, p, routes);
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
     * {@code pm} is line {@code at} of a run of lines of {@code owner}, {@code line} what is resolved of it and
     * {@code stored} the column it reads; {@code declared}: what {@code owner} declares of the lines, null where
     * the model has no such class.
     */
    private MappingNormalizer.@com.legend.base.Nullable CtorField field(PropertyMapping pm, ResolvedSet.Line line,
            DatabaseDefinition.@com.legend.base.Nullable RelationColumn stored, String owner,
            @com.legend.base.Nullable Declared declared, int at, Set<String> inlineStack,
            @com.legend.base.Nullable Writing w) {
        MappingNormalizer.CtorField read = read(pm, line, stored, owner, declared, at, inlineStack, w);
        return read == null ? null : throughBinding(read, line, owner, declared);
    }

    private static MappingNormalizer.CtorField throughBinding(MappingNormalizer.CtorField read,
            ResolvedSet.Line line, String owner, @com.legend.base.Nullable Declared declared) {
        BoundDocument.Shape document = MappingNormalizer.document(line, owner, declared);
        return document == null ? read : new MappingNormalizer.CtorField(read.name(),
                BoundDocument.instance(document, read.value()), read.isLocal());
    }

    /** A line of a {@code ~groupBy} set: the grouped row's column of its name (a navigation's slot), which holds
     *  an enumeration's code, decoded here. A line that is neither a key nor an aggregate has no column: it reads
     *  one of its own name, which the typer refuses on it. */
    private MappingNormalizer.CtorField groupedField(PropertyMapping pm, ResolvedSet.Line line, String owner,
            @com.legend.base.Nullable Declared declared, int at, Writing w) {
        SetNode read = new SetNode.Read(w.row(),
                w.pipeline().groupedColumns.getOrDefault(pm.propertyName(), pm.propertyName()));
        return throughBinding(new MappingNormalizer.CtorField(pm.propertyName(), !enumerated(pm) ? read
                : MappingNormalizer.decode(found(enumeration(line), pm.propertyName(), owner), read), false),
                line, owner, declared);
    }

    /** The enumeration mapping an enumerated line is read through, as the set's resolution found it: the one of
     *  the id, or for an anonymous reference the one of the property's declared enumeration. An anonymous
     *  reference under an owner the model lacks is no refusal of this rule's: null while the walk only decides,
     *  and a bug where it builds. */
    private @com.legend.base.Nullable EnumerationMapping enumeration(ResolvedSet.Line line) {
        MappingNormalizer.EnumDecode decode = line.decode();
        if (decode == null) {
            return null;
        }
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

    private MappingNormalizer.@com.legend.base.Nullable CtorField read(PropertyMapping pm, ResolvedSet.Line line,
            DatabaseDefinition.@com.legend.base.Nullable RelationColumn stored, String owner,
            @com.legend.base.Nullable Declared declared, int at, Set<String> inlineStack,
            @com.legend.base.Nullable Writing w) {
        return switch (pm) {
            case PropertyMapping.EnumeratedExpression ee -> {
                noTarget(ee.expression());
                EnumerationMapping em = enumeration(line);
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
                            w.scope(), w.defaultTable(), w.pipeline().view()), col, type(declared, at), stored,
                            model), false);
            case PropertyMapping.EnumeratedColumn ec -> {
                EnumerationMapping em = enumeration(line);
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
                                        w.pipeline().view())), type(declared, at), model), false);
            }
            case PropertyMapping.Join j -> {
                if (w == null) {
                    yield null;
                }
                // a class's line reads its navigation's slot, any other its last hop's sub-row
                String slot = JoinChainEmission.classTypedTarget(type(declared, at), model) != null
                        ? JoinChainEmission.navSlotFor(w.pipeline(), j.propertyName())
                        : JoinChainEmission.slotFor(w.pipeline(), j.database(), j.joins());
                yield new MappingNormalizer.CtorField(j.propertyName(), new SetNode.Read(w.row(), slot), false);
            }
            case PropertyMapping.JoinTerminalColumn jtc -> {
                noTarget(jtc.terminalColumn());
                EnumerationMapping em = jtc.enumMapped() ? enumeration(line) : null;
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
                        : jtc.terminalColumn() instanceof RelationalOperation.ColumnRef
                                ? DeclaredCoercions.declaredAssertion(read, type(declared, at), stored, model) : read,
                        false);
            }
            case PropertyMapping.LocalProperty lp -> {
                MappingNormalizer.CtorField inner = field(lp.body(), line.subs().get(0), line.stored(0), owner,
                        declared == null ? null : declared.block(at), 0, inlineStack, w);
                yield inner == null ? null : new MappingNormalizer.CtorField(lp.propertyName(), inner.value(), true);
            }
            case PropertyMapping.Embedded emb -> {
                SetNode instance = embedded(emb.propertyName(), emb.propertyMappings(), line, owner,
                        declared, at, null, null, inlineStack, w);
                yield instance == null ? null
                        : new MappingNormalizer.CtorField(emb.propertyName(), instance, false);
            }
            case PropertyMapping.InlineEmbedded ie -> {
                SetNode instance = inline(ie, line, owner, declared, at, inlineStack, w);
                yield instance == null ? null : new MappingNormalizer.CtorField(ie.propertyName(), instance, false);
            }
            case PropertyMapping.OtherwiseEmbedded oe -> {
                // the partial instance beside the fallback's navigation, which pass 1 wrote under the property's
                // name
                SetNode partial = embedded(oe.propertyName(), oe.embedded(), line, owner, declared, at,
                        null, null, inlineStack, w);
                yield partial == null || w == null ? null : new MappingNormalizer.CtorField(oe.propertyName(),
                        SetNodes.exact(Pure.Lite.OTHERWISE,
                                List.of(partial, new SetNode.Read(w.row(), oe.propertyName()))), false);
            }
        };
    }

    /** An embedded block's instance: its lines {@code subs}, resolved as {@code lines}, map the properties of the
     *  class the property holds, or of {@code innerOverride}, the class of a spliced set (a subclass of the
     *  declared one, whose own properties the declared class lacks), which declares of them what {@code spliced}
     *  holds. Its lines' chains are the set's own (pass 1). The property is line {@code at}'s of a run of lines of
     *  {@code owner}, of which {@code owner} declares {@code declared}. */
    private @com.legend.base.Nullable SetNode embedded(String property, List<PropertyMapping> subs,
            ResolvedSet.Line holder, String owner, @com.legend.base.Nullable Declared declared, int at,
            @com.legend.base.Nullable String innerOverride, @com.legend.base.Nullable Declared spliced,
            Set<String> inlineStack, @com.legend.base.Nullable Writing w) {
        if (declared == null) {
            throw refused(embeddedUnknownOwner(property, owner, md.qualifiedName()));
        }
        String inner = innerOverride != null ? innerOverride
                : declared.type(at) instanceof TypeExpression.NameRef nr ? nr.name() : null;
        if (inner == null) {
            throw refused(embeddedNonClass(property, owner, md.qualifiedName()));
        }
        Declared block = innerOverride != null ? spliced : declared.block(at);
        Map<String, SetNode.Bound> fields = new LinkedHashMap<>();
        Map<String, SetNode.Bound> again = Map.of();
        for (int i = 0; i < subs.size(); i++) {
            PropertyMapping sub = subs.get(i);
            Writing into = w != null && !MappingNormalizer.notReadThroughItsBinding(sub, holder.subs().get(i),
                    inner, block, false) ? w : null;
            // a navigation reads the slot pass 1 wrote; to a class no set maps there is no instance to read
            if (into != null && sub instanceof PropertyMapping.Join j && JoinChainEmission.classTypedTargetIfMapped(
                    type(block, i), model, into.pipeline().ledger()) == null) {
                throw new NotImplementedException("Embedded sub-PM '" + j.propertyName() + "' on '" + property
                        + "' is a class-typed Join to an UNMAPPED target class \u2014 no instance to bind. Mapping="
                        + md.qualifiedName());
            }
            MappingNormalizer.CtorField cf = field(sub, holder.subs().get(i), holder.stored(i), inner, block, i,
                    inlineStack, into);
            if (cf != null) {
                again = MappingNormalizer.putField(fields, again, subs, sub, cf, type(block, i), model);
            }
        }
        return w == null ? null : MappingNormalizer.buildNewInstanceToOne(inner, fields, again, block);
    }

    /** An Inline splice's instance: the set the line's resolution found, exactly one across the include closure
     *  and of the declared class or a subclass, never splicing itself: an Inline reference is the one way an
     *  embedded block can return to itself, told by set id. */
    private @com.legend.base.Nullable SetNode inline(PropertyMapping.InlineEmbedded ie, ResolvedSet.Line line,
            String owner, @com.legend.base.Nullable Declared declared, int at, Set<String> inlineStack,
            @com.legend.base.Nullable Writing w) {
        ResolvedSet.Splice splice = java.util.Objects.requireNonNull(line.splice());
        if (splice.refusal() != null) {
            throw refused(splice.refusal());
        }
        ClassMapping.Relational referenced = java.util.Objects.requireNonNull(splice.read());
        if (!inlineStack.add(ie.setId())) {
            throw refused(inlineCycle(ie.setId(), ie.propertyName(), owner, inlineStack, md.qualifiedName()));
        }
        try {
            return embedded(ie.propertyName(), referenced.propertyMappings(), line, owner, declared, at,
                    referenced.className(), splice.declared(), inlineStack, w);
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
}
