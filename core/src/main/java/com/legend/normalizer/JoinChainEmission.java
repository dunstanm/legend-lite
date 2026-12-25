// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.builtin.DynaFn;
import com.legend.compiler.spec.Calls;
import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.error.CatalogFeature;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.protocol.TypeExpression;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.FilterMapping;
import com.legend.model.FilterPointer;
import com.legend.model.JoinChainElement;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.CString;
import com.legend.protocol.spec.ColSpec;
import com.legend.protocol.spec.ColSpecArray;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.PackageableElementPtr;
import com.legend.protocol.spec.PureCollection;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
/**
 * Join-chain hop emission (Pass 1 structural, Pass 2 nested JoinNav): slot minting, path dedup, chain walking. Split from MappingNormalizer (the Doors split).
 */
final class JoinChainEmission {

    private JoinChainEmission() {}

    static void emitHopsForStructuralPm(Pipeline p, PropertyMapping pm,
                                               String ownerClassFqn, String mainDb,
                                               String mainTable, Variable rowBind,
                                               ModelBuilder model, ResolvedMapping md) {
        switch (pm) {
            case PropertyMapping.Join j when p.droppedRoutedProps
                    .contains(j.propertyName()) -> {
                // routed property dropped at classification (poisoned
                // reason on the ledger) — no hops, no slot, no binding
            }
            case PropertyMapping.Join j -> emitJoinChain(p, j.joins(), j.database(),
                    j.propertyName(), ownerClassFqn, mainDb, mainTable,
                    rowBind, model, md, /*classTypedTerminus*/ true,
                    j.targetSetId());
            case PropertyMapping.JoinTerminalColumn jtc -> emitJoinChain(p,
                    jtc.joins(), jtc.database(), /*propName*/ null, ownerClassFqn,
                    mainDb, mainTable, rowBind, model, md, /*classTypedTerminus*/ false);
            case PropertyMapping.LocalProperty lp -> emitHopsForStructuralPm(p, lp.body(),
                    ownerClassFqn, mainDb, mainTable, rowBind, model, md);
            case PropertyMapping.OtherwiseEmbedded oe -> {
                emitOtherwiseEmbeddedHop(p, oe,
                        ownerClassFqn, mainDb, mainTable, rowBind, model, md);
                // the PARTIAL's structural sub-PMs hoist like a plain
                // embedded block (bondClassification: @J inside
                // Otherwise(...)) — without them the partial's ctor
                // field reads a slot that was never minted
                ClassDefinition oeOwner = model.knowledge().hierarchyClass(ownerClassFqn)
                        .orElseThrow(() -> MissProbe.neverFired("JoinChainEmission#1"));
                TypeExpression oeType = oeOwner == null ? null
                        : model.knowledge().propertyType(oeOwner, oe.propertyName());
                if (oeType instanceof TypeExpression.NameRef nr) {
                    for (PropertyMapping sub : oe.embedded()) {
                        if (sub instanceof PropertyMapping.Join j
                                && p.aliasToTargetTable.containsKey(j.propertyName())
                                && classTypedTargetIfMapped(nr.name(),
                                        j.propertyName(), model, p.ledger()) != null
                                && !nr.name().equals(
                                        p.navSlotOwner.get(j.propertyName()))) {
                            throw new NotImplementedException(
                                    "Otherwise-embedded sub-PM '"
                                  + j.propertyName()
                                  + "' collides with an existing pipeline slot"
                                  + " of the same name. Mapping="
                                  + md.qualifiedName());
                        }
                        recordNavSlotOwner(p, sub, nr.name(), model);
                        emitHopsForStructuralPm(p, sub, nr.name(), mainDb,
                                mainTable, rowBind, model, md);
                    }
                }
            }
            case PropertyMapping.Embedded emb -> {
                // sub-PM join chains hoist into the TOP pipeline (the
                // embedded instance shares the owner's row); the owner for
                // class-typed detection is the EMBEDDED class
                ClassDefinition owner = MissProbe.knownMiss(model.knowledge().hierarchyClass(ownerClassFqn));
                TypeExpression propType = owner == null ? null
                        : model.knowledge().propertyType(owner, emb.propertyName());
                if (propType instanceof TypeExpression.NameRef nr) {
                    for (PropertyMapping sub : emb.propertyMappings()) {
                        if (sub instanceof PropertyMapping.Join j
                                && p.aliasToTargetTable.containsKey(j.propertyName())
                                && classTypedTargetIfMapped(nr.name(),
                                        j.propertyName(), model, p.ledger()) != null
                                && !nr.name().equals(
                                        p.navSlotOwner.get(j.propertyName()))) {
                            throw new NotImplementedException(
                                    "Embedded sub-PM '" + j.propertyName()
                                  + "' collides with an existing pipeline slot"
                                  + " of the same name; distinct same-named"
                                  + " class-typed joins across embedded levels"
                                  + " are a roadmap feature. Mapping="
                                  + md.qualifiedName());
                        }
                        recordNavSlotOwner(p, sub, nr.name(), model);
                        emitHopsForStructuralPm(p, sub, nr.name(), mainDb,
                                mainTable, rowBind, model, md);
                    }
                }
            }
            case PropertyMapping.InlineEmbedded ie -> {
                // the referenced set's PMs splice at materialization (the
                // inline instance shares the owner's row) — their
                // STRUCTURAL hops hoist into the TOP pipeline exactly like
                // a direct embedded block (firm() Inline[f1] where f1
                // carries employees: @firmEmployees)
                ClassMapping.Relational referenced = null;
                for (ClassMapping cm : md.classMappings()) {
                    if (cm instanceof ClassMapping.Relational r2
                            && java.util.Objects.equals(
                                    ResolvedMapping.idOf(r2), ie.setId())) {
                        referenced = r2;
                        break;
                    }
                }
                ClassDefinition owner = model.knowledge().hierarchyClass(ownerClassFqn).orElseThrow(() -> new IllegalStateException("F7.8: class unresolved at JoinChainEmission#2 (this default NEVER fired on the corpus census; a miss here is a real model gap): " + ownerClassFqn));
                TypeExpression propType = owner == null ? null
                        : model.knowledge().propertyType(owner, ie.propertyName());
                if (referenced != null
                        && propType instanceof TypeExpression.NameRef) {
                    // the spliced PMs belong to the REFERENCED set's class
                    // (a subclass of the declared prop type — Inline[airline]
                    // splices Airline's own props like planes)
                    String inlCls = referenced.className();
                    for (PropertyMapping sub : referenced.propertyMappings()) {
                        if (sub instanceof PropertyMapping.Join j
                                && p.aliasToTargetTable.containsKey(j.propertyName())
                                && classTypedTargetIfMapped(inlCls,
                                        j.propertyName(), model, p.ledger()) != null
                                && !inlCls.equals(
                                        p.navSlotOwner.get(j.propertyName()))) {
                            throw new NotImplementedException(
                                    "Inline-embedded sub-PM '" + j.propertyName()
                                  + "' collides with an existing pipeline slot"
                                  + " of the same name. Mapping="
                                  + md.qualifiedName());
                        }
                        recordNavSlotOwner(p, sub, inlCls, model);
                        emitHopsForStructuralPm(p, sub, inlCls, mainDb,
                                mainTable, rowBind, model, md);
                    }
                }
            }
            default -> { /* Column / Enum / Expression:
                            nested JoinNav handled in Pass 2 */ }
        }
    }

    /**
     * Emit the OtherwiseEmbedded fallback's pipeline step: a
     * {@code legacyNavigate(~<propName>: getAll(Target), {sr,tr|cond})}
     * binding the fallback class instance as a named slot. The map
     * terminal then composes {@code otherwise(^Inner(...), $row.slot)}.
     */
    static void emitOtherwiseEmbeddedHop(Pipeline p,
                                                PropertyMapping.OtherwiseEmbedded oe,
                                                String ownerClassFqn, String mainDb,
                                                String mainTable, Variable rowBind,
                                                ModelBuilder model, ResolvedMapping md) {
        if (!(oe.fallback() instanceof PropertyMapping.Join joinFallback)) {
            throw new NotImplementedException(
                    "OtherwiseEmbedded PM '" + oe.propertyName() + "' fallback kind "
                  + oe.fallback().getClass().getSimpleName()
                  + " not supported (Join only). Mapping=" + md.qualifiedName());
        }
        // the record refuses an unknown owner and a non-class property first (MappingReferences)
        ClassDefinition owner = model.knowledge().hierarchyClass(ownerClassFqn).orElseThrow(() ->
                MappingReferences.missedByRecord(MappingReferences.otherwiseUnknownOwner(oe.propertyName(),
                        ownerClassFqn, md.qualifiedName())));
        TypeExpression propType = model.knowledge().propertyType(owner, oe.propertyName());
        if (!(propType instanceof TypeExpression.NameRef nr)) {
            throw MappingReferences.missedByRecord(
                    MappingReferences.otherwiseNonClass(oe.propertyName(), md.qualifiedName()));
        }
        String targetClassFqn = nr.name();
        if (!p.ledger().isMapped(targetClassFqn)) {
            throw new NotImplementedException(
                    "OtherwiseEmbedded PM '" + oe.propertyName() + "' target class '"
                  + targetClassFqn + "' is not mapped; mapping=" + md.qualifiedName());
        }
        // Emit the fallback Join chain as a legacyNavigate step under
        // a slot named after the property. The terminal `map` reads
        // $row.<propName> and composes with the partial ^Inner(...).
        // the fallback's set is a PIN the navigator carries (a route into
        // that set's function), never a stamped fact consulted at lookup
        emitJoinChain(p, joinFallback.joins(), joinFallback.database(),
                oe.propertyName(), ownerClassFqn, mainDb, mainTable,
                rowBind, model, md, /*classTypedTerminus*/ true,
                joinFallback.targetSetId() != null ? joinFallback.targetSetId()
                        : oe.fallbackSetId());
    }

    /**
     * PER-ARM routed chains (push-into-arm): the member routes diverge, so
     * NO shared prefix exists to emit physically — each route's mid hops
     * live INSIDE the owning member's thread (union synthesis inbound
     * chains) and the ONE navigate reads each route's FIRST hop. The
     * representative hop for the slot is the primary route's first hop
     * (the one touching the main table).
     */
    private static List<JoinChainElement> perArmHops(Pipeline p,
            @com.legend.base.Nullable String propName, @com.legend.base.Nullable String targetClassFqn,
            List<JoinChainElement> hops) {
        if (targetClassFqn == null || hops.size() < 2) {
            return hops;
        }
        List<UnionSynthesis.UnionRoute> rr = p.unionRoutes.get(propName);
        return rr != null && !UnionSynthesis.uniformChainedRoutes(
                UnionSynthesis.memberJoins(rr))
                ? List.of(hops.get(0)) : hops;
    }

    /**
     * Emit one join chain. Intermediate hops are clean-sheet
     * {@code join} steps. The final hop is a {@code legacyNavigate}
     * iff {@code classTypedTerminus} is true AND the property's
     * declared target class is mapped; otherwise the final hop is
     * also a clean {@code join} binding a physical sub-row.
     *
     * <p>Shared chain prefixes across PMs dedup via
     * {@link Pipeline#aliasToTargetTable}.
     */
    static void emitJoinChain(Pipeline p, List<JoinChainElement> hops,
                                     @com.legend.base.Nullable String chainDb,
                                     @com.legend.base.Nullable String propName,
                                     @com.legend.base.Nullable String ownerClassFqn, String mainDb,
                                     String mainTable, Variable rowBind,
                                     ModelBuilder model, @com.legend.base.Nullable ResolvedMapping md,
                                     boolean classTypedTerminus) {
        emitJoinChain(p, hops, chainDb, propName, ownerClassFqn, mainDb, mainTable,
                rowBind, model, md, classTypedTerminus, null);
    }

    /** {@code routedSetId}: the PM's {@code prop[setId]} route. When the
     * property has exactly ONE route entry, the declared target class has
     * NO Relational set of its own (an Operation-mapped hierarchy root
     * such as the metamodel store's RelationalOperationElement) and the
     * routed set's class is a strict subclass, the navigation lands on
     * THAT class — the engine's one routed set IS the rows. Several
     * entries ({@code vehicles[p, car]} + {@code vehicles[p, bike]}) keep
     * the per-arm union dispatch. */
    static void emitJoinChain(Pipeline p, List<JoinChainElement> hops,
                                     @com.legend.base.Nullable String chainDb,
                                     @com.legend.base.Nullable String propName,
                                     @com.legend.base.Nullable String ownerClassFqn, String mainDb,
                                     String mainTable, Variable rowBind,
                                     ModelBuilder model, @com.legend.base.Nullable ResolvedMapping md,
                                     boolean classTypedTerminus,
                                     @com.legend.base.Nullable String routedSetId) {
        // a CLASS-TYPED chain is a mapping's; the view lift (E.5) emits
        // physical hops only and carries no mapping
        ResolvedMapping owner = classTypedTerminus
                ? Objects.requireNonNull(md, "class-typed join chain without its mapping") : md;
        String targetClassFqn = null;
        if (classTypedTerminus && propName != null) {
            // a class-typed property ALWAYS ends in a navigate (legacy routes
            // as composition, §11 A15): its target resolves under the QUERIED
            // mapping at demand — a class no closure maps is loud there, never
            // a dropped PM or a physical sub-row
            targetClassFqn = classTypedTarget(ownerClassFqn, propName, model);
            List<UnionSynthesis.UnionRoute> routeEntries = propName == null
                    ? null : p.unionRoutes.get(propName);
            if (targetClassFqn != null && routedSetId != null
                    && (routeEntries == null || routeEntries.size() == 1)
                    && !MappingNormalizer.hasMainTable(Objects.requireNonNull(owner), targetClassFqn, model)
                    && owner.set(routedSetId)
                            instanceof ClassMapping routed
                    && !routed.className().equals(targetClassFqn)
                    && model.knowledge().isSubtype(routed.className(), targetClassFqn)) {
                targetClassFqn = routed.className();
                // the navigation is no longer a union route: its target
                // rows are the member's own extent, keys unsuffixed
                p.unionRoutes.remove(propName);
            }
        }
        hops = perArmHops(p, propName, targetClassFqn, hops);
        int lastIdx = hops.size() - 1;
        List<String> prefixPath = new ArrayList<>();
        String prevAlias = null;
        String prevTable = mainTable;
        for (int i = 0; i < hops.size(); i++) {
            JoinChainElement hop = hops.get(i);
            prefixPath.add(hop.joinName());
            boolean isLastHop = i == lastIdx;
            boolean emitNavigate = isLastHop && targetClassFqn != null;

            // Dedup. Physical sub-row hops are identified by their STRUCTURED
            // prefix path (the ordered join names from the main table), so a
            // chain [A, B] and a single join literally named "A__B" stay
            // distinct. Class-instance hops dedup on the property name, since
            // their slot is the property, not a flattened chain.
            List<String> pathKey = emitNavigate ? null : List.copyOf(prefixPath);
            String navAlias = emitNavigate
                    ? mintNavSlotAlias(p, model, mainDb, mainTable, Objects
                            .requireNonNull(propName, "nav hop needs propName")) : null;
            // A hop's declared join type ({@code > (INNER) @J}) is read by
            // NOTHING here, on purpose: the engine ISOLATES a property
            // mapping's chain in the property's own subquery, so an INNER hop
            // never drops the parent row — it only shapes the property's
            // value (engine testInnerJoinIsolationAtRoot / AtChild, the
            // join-isolation family; a LEFT+filter realization LOST 22
            // DuckDB rows: audit fix A4, docs/GATES.md 2026-09-15). The
            // parent-level LEFT is therefore the engine's row shape, and the
            // only INNER that changes rows is the mapping ~filter's
            // (filterThroughJoins).
            if (emitNavigate) {
                if (p.aliasToTargetTable.containsKey(navAlias)) {
                    prevTable = p.aliasToTargetTable.get(navAlias);
                    prevAlias = navAlias;
                    continue;
                }
            } else {
                String existing = p.pathToSlot.get(pathKey);
                if (existing != null) {
                    prevTable = p.aliasToTargetTable.get(existing);
                    prevAlias = existing;
                    continue;
                }
            }
            // The slot name read back in generated Pure ($row.<slot>). For a
            // class hop it is the property name; for a physical hop it is the
            // human-readable "__"-joined path, disambiguated only if that name
            // would clash with a different slot (the structured pathKey, not
            // the name, is the identity readers resolve through slotFor).
            String slotAlias = emitNavigate ? navAlias : uniqueSlotName(p, pathKey);

            String hopDb = hop.databaseName() != null ? hop.databaseName()
                    : (chainDb != null ? chainDb : mainDb);
            // a mapping's chain: the record refuses an unknown join first (MappingReferences). The view lift's
            // (E.5, no mapping): the view's record refuses one the view itself navigates (ViewRecord); what reaches
            // here is a join navigated inside a database filter's condition, the store's own error
            DatabaseDefinition.JoinDefinition jd = model.findJoin(hopDb, hop.joinName())
                    .orElseThrow(() -> md == null
                            ? new ModelException(LegendCompileException.Phase.NORMALIZE,
                                    "Join '" + hop.joinName() + "' not found in db '"
                                  + hopDb + "'; PM='" + propName + "', "
                                  + ViewRelation.owner(md, hopDb))
                            : MappingReferences.missedByRecord(MappingReferences.joinNotFound(hop.joinName(), hopDb,
                                    propName, md.qualifiedName())));
            // a SOLE non-source view candidate in the condition is the
            // join's TARGET — expanded as a relation, never substituted
            RelationalOperation joinCond = jd.operation();
            // a join condition names its two relations by table: a view's
            // columns in their declared spelling (a reference to the view's
            // root table here means the JOINED table, never the frame)
            if (prevTable != null) {
                joinCond = ViewRelation.declaredSpelling(joinCond, hopDb, model);
            }
            Set<String> condTables = new LinkedHashSet<>();
            RelOpTranslator.collectTablesIn(joinCond, condTables);
            condTables.remove(prevTable);
            String viewTarget = condTables.size() == 1
                    && model.findView(hopDb, condTables.iterator().next()).isPresent()
                    ? condTables.iterator().next() : null;
            if (viewTarget != null && emitNavigate) {
                RelationalOperation sub = plainClassViewCond(joinCond,
                        viewTarget, targetClassFqn, hopDb, model, Objects.requireNonNull(owner));
                if (sub != null) { joinCond = sub; viewTarget = null; }
            }
            HopTarget ht = hopTarget(joinCond, viewTarget, prevTable, hopDb,
                    hop.joinName(), propName, i, p, model, md);
            joinCond = ht.cond();
            if (prevAlias == null) {
                collectColumnsOf(mainTable, joinCond, p.joinKeys);
            }
            String targetTable = ht.table();
            viewTarget = ht.view();

            Variable s = new Variable("s");
            Variable t = new Variable("t");
            Joined joined = new Joined(hop.joinName(), joinCond, prevTable, prevAlias, targetTable,
                    RelOpTranslator.PipelineView.outside(md != null, p.names));
            LambdaFunction condLambda = new LambdaFunction(List.of(s, t), List.of(joined.on(s, t)));

            if (emitNavigate) {
                ColSpec slot = new ColSpec(Objects.requireNonNull(slotAlias, "slotAlias"),
                        new LambdaFunction(List.of(), List.of(Calls.platform("getAll", List.of(new PackageableElementPtr(Objects
                                        .requireNonNull(targetClassFqn)))))), null);
                // The condition speaks TABLE-row scope while the slot's
                // thunk is the CLASS extent — spell the target's table row
                // into the call so the cond lambda's T types (the same
                // conform-by-emission cure as legacyAssocPredicate).
                // a VIEW target navigates over the view's RELATION (the
                // same expansion the physical-hop arm uses — engine: views
                // are subselects, joins accept Table OR View)
                ValueSpecification targetRows = viewTarget != null
                        ? p.views.body(model.findView(hopDb, viewTarget).orElseThrow())
                        : Calls.tableRead(hopDb, targetTable);
                // ROUTED union navigation: ONE navigate carries the OR over
                // ALL the property's route entries, each entry's condition
                // built from ITS OWN join with target-side reads suffixed by
                // ITS member ordinal (engine `<col>_<i>`) — exactly the
                // routed members' threads carry keys, the others read NULL.
                List<UnionSynthesis.UnionRoute> routes = propName == null ? null
                        : p.unionRoutes.get(propName);
                LambdaFunction navCond = condLambda;
                if (routes != null) {
                    // LEGACY ROUTES AS COMPOSITION: one navigate step carrying
                    // every route the author wrote — each names the target
                    // SET'S OWN FUNCTION, its rows (a per-arm chain's mids
                    // joined inside the route) and its join as written. The
                    // union publishes nothing; the navigator composed it.
                    p.expr = Calls.exact(Pure.Lite.LEGACY_NAVIGATE,
                            List.of(p.expr, slot, new PureCollection(routeList(p, routes,
                                    propName, prevTable, prevAlias, mainTable, s, t, model,
                                    Objects.requireNonNull(owner)))));
                } else {
                    p.expr = Calls.exact(Pure.Lite.LEGACY_NAVIGATE,
                            routedSetId == null || com.legend.model.SetId.isDefault(routedSetId, targetClassFqn)
                                    ? List.of(p.expr, slot, targetRows, navCond)
                                    : List.of(p.expr, slot, targetRows, navCond, new CString(routedSetId)));
                }
                p.classSlots.add(slotAlias);
            } else {
                ValueSpecification targetRel = viewTarget != null
                        ? p.views.body(model.findView(hopDb, viewTarget).orElseThrow())
                        : Calls.tableRead(hopDb, targetTable);
                // a VIEW hop carries the frame identity in the spare
                // alias channel — the checker lifts it onto the slot
                ColSpec slot = new ColSpec(java.util.Objects.requireNonNull(slotAlias, "slotAlias"),
                        new LambdaFunction(List.of(), List.of(targetRel)),
                        null, viewTarget);
                p.expr = Calls.exact(Pure.Lite.JOIN_SLOT,
                        List.of(p.expr, slot, condLambda));
            }
            p.aliasToTargetTable.put(slotAlias, targetTable);
            String columnsOfView = viewTarget;
            p.aliasToTargetHasColumn.put(slotAlias,
                    column -> targetHasColumn(hopDb, targetTable, columnsOfView, column, model));
            if (!emitNavigate) {
                p.pathToSlot.put(pathKey, slotAlias);
                p.joined.put(slotAlias, joined);
            }
            prevTable = targetTable;
            prevAlias = slotAlias;
        }
    }

    /** One physical hop's join: from the table it leaves, in the row itself or in the sub-row {@code fromAlias}, to
     *  {@code toTable}. */
    record Joined(String joinName, RelationalOperation on, @com.legend.base.Nullable String fromTable,
            @com.legend.base.Nullable String fromAlias, String toTable, RelOpTranslator.PipelineView view) {

        /** The join's own condition, between {@code row} and the {@code target} it looks for. */
        ValueSpecification on(Variable row, Variable target) {
            return condition(row, target, null);
        }

        /** Whether {@code row} found its {@code target}. */
        ValueSpecification found(Variable row, ValueSpecification target) {
            return condition(row, target, row);
        }

        private ValueSpecification condition(Variable row, ValueSpecification target,
                @com.legend.base.Nullable Variable rowBind) {
            Map<String, ValueSpecification> scope = new LinkedHashMap<>();
            scope.put(fromTable, fromAlias == null ? row : new AppliedProperty(row, fromAlias));
            if (!toTable.equals(fromTable)) {
                scope.put(toTable, target);
            }
            return RelOpTranslator.translate(on, scope, target, rowBind, view);
        }

        boolean readsWhatItLeaves(RelationalOperation op) {
            return op instanceof RelationalOperation.ColumnRef c
                    && MappingNormalizer.canonicalTable(c.table()).equals(fromTable);
        }

        boolean readsWhatItFinds(RelationalOperation op) {
            return op instanceof RelationalOperation.TargetColumnRef
                    || op instanceof RelationalOperation.ColumnRef && !readsWhatItLeaves(op);
        }
    }

    /** A filter's condition, an {@code =} of two columns of {@code db} that may each be null true of two nulls:
     *  legend-engine's {@code isEqualsFromFilter} (dbExtension.pure). */
    static RelationalOperation nullSafe(RelationalOperation condition, @com.legend.base.Nullable String db,
            ModelBuilder model) {
        RelationalOperation op = condition.mapChildren(o -> nullSafe(o, db, model));
        return op instanceof RelationalOperation.Comparison c && c.op() == com.legend.model.ComparisonOp.EQ
                && mayBeNull(c.left(), db, model) && mayBeNull(c.right(), db, model)
                ? new RelationalOperation.FunctionCall(DynaFn.NULL_SAFE_EQUAL.dynaName(), List.of(c.left(), c.right()))
                : op;
    }

    /** Whether {@code op} is a column its table does not declare {@code NOT NULL}; a view declares none. */
    private static boolean mayBeNull(RelationalOperation op, @com.legend.base.Nullable String db, ModelBuilder model) {
        return op instanceof RelationalOperation.ColumnRef c && model.knowledge()
                .column(c.databaseName() == null || c.databaseName().isEmpty() ? db : c.databaseName(),
                        MappingNormalizer.canonicalTable(c.table()), c.column())
                .filter(column -> column.primaryKey() || column.notNull()).isEmpty();
    }

    /** {@code filter}'s condition over the rows of its joins, kept to the rows its leading {@code (INNER)} joins find
     *  a match for. The joins are left ones, so a condition that needs a join's row already is. A table the condition
     *  names is the one the joins end at, where that one has its plain name (as legend-engine reads it: a chain may
     *  come back to the main table, or to a table the main view reads), before any other. {@code set} is the mapping
     *  whose class the filter is of, null where it is a view's. */
    static ValueSpecification filterThroughJoins(Pipeline p, FilterMapping.JoinMediated filter,
            RelationalOperation condition, Variable row, String mainDb, String mainTable, ModelBuilder model,
            @com.legend.base.Nullable ResolvedMapping set) {
        String terminal = slotFor(p, filter.joins());
        ValueSpecification terminalRow = new AppliedProperty(row, terminal);
        Map<String, ValueSpecification> scope = new LinkedHashMap<>();
        String terminalTable = p.aliasToTargetTable.get(terminal);
        if (terminalTable != null) {
            scope.put(terminalTable, terminalRow);
        }
        condition = ViewRelation.onItsTables(condition, terminalTable, mainDb, mainTable, set, model);
        scope.putIfAbsent(mainTable, row);
        MappingNormalizer.seedAliasScope(scope, p, row, mainTable);
        ValueSpecification out = RelOpTranslator.translate(condition, scope, terminalRow, row, p.view());
        List<JoinChainElement> joins = filter.joins();
        RelationalOperation read = condition;
        boolean found = needs(read, op -> op instanceof RelationalOperation.TargetColumnRef
                || op instanceof RelationalOperation.ColumnRef c
                        && terminalRow.equals(scope.get(MappingNormalizer.canonicalTable(c.table()))));
        for (int i = joins.size() - 1; i >= 0; i--) {
            String slot = slotFor(p, joins.subList(0, i + 1));
            Joined join = Objects.requireNonNull(p.joined.get(slot));
            if (!found && isInner(filter, i)) {
                // legend-engine nests an (INNER) join under the outer one before it: no row there finds both or neither
                if (java.util.stream.IntStream.range(0, i).anyMatch(before -> !isInner(filter, before))) {
                    throw notHeldToItsJoin(filter, join, "after an outer one");
                }
                if (!needs(join.on(), join::readsWhatItFinds)) {
                    throw notHeldToItsJoin(filter, join, "whose condition may hold of a row it does not find");
                }
                out = Calls.platform("and", List.of(out, join.found(row, new AppliedProperty(row, slot))));
                found = true;
            }
            found = found && needs(join.on(), join::readsWhatItLeaves);
        }
        return out;
    }

    private static boolean isInner(FilterMapping.JoinMediated filter, int join) {
        return join == 0 ? filter.inner()
                : filter.joins().get(join).joinType() == com.legend.model.JoinType.INNER;
    }

    private static NotImplementedException notHeldToItsJoin(FilterMapping.JoinMediated filter, Joined join,
            String which) {
        return new NotImplementedException(CatalogFeature.FILTER_VIA_JOIN, "~filter '" + filter.filter().name()
                + "', which a null passes, through (INNER) join '" + join.joinName() + "', " + which + ", is not supported yet");
    }

    /** Whether {@code condition} cannot hold where the row whose columns {@code reads} knows is missing, each of them
     *  null. */
    private static boolean needs(RelationalOperation condition,
            java.util.function.Predicate<RelationalOperation> reads) {
        return switch (condition) {
            case RelationalOperation.BooleanOp b when b.op() == com.legend.model.LogicalOp.AND ->
                    needs(b.left(), reads) || needs(b.right(), reads);
            case RelationalOperation.BooleanOp b -> needs(b.left(), reads) && needs(b.right(), reads);
            case RelationalOperation.Comparison c -> nullOf(c.left(), reads) || nullOf(c.right(), reads);
            case RelationalOperation.IsNotNull n -> nullOf(n.operand(), reads);
            case RelationalOperation.Group g -> needs(g.inner(), reads);
            default -> nullOf(condition, reads);
        };
    }

    /** Whether {@code value} is null where that row is missing. */
    private static boolean nullOf(RelationalOperation value, java.util.function.Predicate<RelationalOperation> reads) {
        return switch (value) {
            case RelationalOperation.Group g -> nullOf(g.inner(), reads);
            case RelationalOperation.FunctionCall f -> DynaFn.of(f.name()).filter(NULL_OF_NULL::contains).isPresent()
                    && f.args().stream().anyMatch(a -> nullOf(a, reads));
            default -> reads.test(value);
        };
    }

    /** Functions known to answer null where an argument is one. A filter that needs any other keeps its join's
     *  condition too, which is never wrong. */
    private static final Set<DynaFn> NULL_OF_NULL = Set.of(DynaFn.ABS, DynaFn.ENDS_WITH, DynaFn.LEFT,
            DynaFn.LENGTH, DynaFn.LTRIM, DynaFn.MINUS, DynaFn.RIGHT, DynaFn.RTRIM, DynaFn.STARTS_WITH, DynaFn.SUBSTRING,
            DynaFn.TIMES, DynaFn.TO_LOWER, DynaFn.TO_UPPER, DynaFn.TRIM);

    /** The minted navigate slot of a class-typed property. A miss is LOUD:
     * every class-typed join PM mints its slot in pass 1, so a miss means
     * the property's navigate was never emitted — the old
     * {@code getOrDefault(prop, prop)} read bound the physical sub-row of a
     * same-named chain instead (audit 2026-09-15 P0-7). */
    static String navSlotFor(Pipeline p, String propName) {
        String slot = p.navSlotByProp.get(propName);
        if (slot == null) {
            throw new NotImplementedException("class-typed property '" + propName
                    + "' has no navigate slot on this pipeline — its join was never emitted");
        }
        return slot;
    }

    /** A named relation of {@code db} as an expression: a VIEW's
     * projection, else a table reference. */
    private static ValueSpecification relationRef(String db, String name, ModelBuilder model,
            ResolvedMapping md) {
        return model.findView(db, name).isPresent()
                ? md.views().body(model.findView(db, name).orElseThrow())
                : Calls.tableRead(db, name);
    }

    /**
     * The ROUTE LIST of a routed navigation (legacy routes as composition,
     * docs/LEGACY_ROUTES_AS_COMPOSITION_2026_09_13.md §5, §11): per route,
     * {@code route(<target set's function>, <rows>, {s,t|cond})}. A
     * single-hop route and a shared-prefix chain's last hop read the
     * target set's table at the navigator's landing (the prefix's physical
     * slots are already on the pipeline); a PER-ARM chain joins its mids
     * onto the set's table INSIDE the route (walked back from the set,
     * {@link UnionSynthesis#inboundArmSteps}) and its condition is the
     * chain's FIRST hop over (navigator row, the landing mid). A route to
     * the class's ROOT set beside member routes targets the class extent.
     * The set's function is named by the mapping that DEFINES the set: a
     * plain function reference, resolved under the queried mapping.
     */
    private static List<ValueSpecification> routeList(Pipeline p,
            List<UnionSynthesis.UnionRoute> routes, @com.legend.base.Nullable String propName,
            @com.legend.base.Nullable String prevTable, @com.legend.base.Nullable String prevAlias,
            String mainTable, Variable s, Variable t, ModelBuilder model,
            ResolvedMapping md) {
        boolean perArm = !UnionSynthesis.uniformChainedRoutes(
                UnionSynthesis.memberJoins(routes));
        List<ValueSpecification> out = new ArrayList<>(routes.size());
        for (UnionSynthesis.UnionRoute route : routes) {
            PropertyMapping.Join j = route.join();
            List<JoinChainElement> chain = j.joins();
            UnionSynthesis.PinTarget pin = UnionSynthesis.resolvePin(md, j.targetSetId(), model);
            ClassMapping member = pin == null ? null : pin.set();
            // a ROUTE INTO A ~func MEMBER (A13): the route's rows are the
            // function's rows, its key a column of them (the join names the
            // relation the function reads); a chain pushed into such an arm
            // has no table to root at — loud
            ClassMapping.RelationFunction rfMember = member instanceof ClassMapping.RelationFunction rf
                    ? rf : null;
            if (rfMember == null && !(member instanceof ClassMapping.Relational)) {
                throw new NotImplementedException("route '" + propName + "[" + j.targetSetId()
                        + "]' targets a set that is not Relational; mapping=" + md.qualifiedName());
            }
            ClassMapping.Relational rm = member instanceof ClassMapping.Relational r0 ? r0 : null;
            LegacyMappingDefinition.TableReference memberMain = rm == null ? null
                    : rm.mainTable() != null ? rm.mainTable() : MappingNormalizer.inferMainTableQuiet(rm);
            if (rm != null && memberMain == null) {
                throw new NotImplementedException("route '" + propName + "[" + j.targetSetId()
                        + "]' targets a set with no main table; mapping=" + md.qualifiedName());
            }
            boolean inArm = perArm && chain.size() > 1;
            if (inArm && rfMember != null) {
                throw new NotImplementedException("route '" + propName + "[" + j.targetSetId()
                        + "]' pushes a chain into a ~func member; mapping=" + md.qualifiedName());
            }
            JoinChainElement hop = inArm ? chain.get(0) : chain.get(chain.size() - 1);
            String db = hop.databaseName() != null ? hop.databaseName() : j.database();
            // the record refuses an unknown join first (MappingReferences)
            DatabaseDefinition.JoinDefinition jd = model.findJoin(db, hop.joinName()).orElseThrow(() ->
                    MappingReferences.missedByRecord(MappingReferences.joinNotFound(hop.joinName(), db, propName,
                            md.qualifiedName())));
            if (inArm || prevAlias == null) {
                collectColumnsOf(mainTable, jd.operation(), p.joinKeys);   // each route starts from the set's table
            }
            ValueSpecification rows;
            ValueSpecification cond;
            if (inArm) {
                LegacyMappingDefinition.TableReference mm = java.util.Objects.requireNonNull(memberMain);
                List<UnionSynthesis.LiftMidStep> steps = UnionSynthesis.inboundArmSteps(
                        j, java.util.Objects.requireNonNull(propName), mm.table(), md, model);
                rows = relationRef(mm.database(), mm.table(), model, md);
                for (UnionSynthesis.LiftMidStep st : steps) {
                    rows = Calls.exact(Pure.Lite.JOIN_SLOT, List.of(rows,
                            new ColSpec(st.alias(), new LambdaFunction(List.of(),
                                    List.of(relationRef(st.db(), st.table(), model, md))), null),
                            st.cond()));
                }
                UnionSynthesis.LiftMidStep landing = steps.get(steps.size() - 1);
                Map<String, ValueSpecification> scope = new LinkedHashMap<>();
                scope.put(mainTable, s);
                scope.put(landing.table(), new AppliedProperty(t, landing.alias()));
                cond = RelOpTranslator.translate(
                        ViewRelation.declaredSpelling(jd.operation(), db, model),
                        scope, t, null, RelOpTranslator.PipelineView.outside(true, p.names));
            } else {
                String rPrev = java.util.Objects.requireNonNull(prevTable);
                Set<String> tables = new LinkedHashSet<>();
                RelOpTranslator.collectTablesIn(jd.operation(), tables);
                tables.remove(rPrev);
                String tgt = tables.size() == 1 && model.findView(db, tables.iterator().next()).isPresent()
                        ? tables.iterator().next()
                        : MappingNormalizer.determineTargetTable(jd.operation(), rPrev,
                                hop.joinName(), propName, chain.size(), md.qualifiedName());
                rows = rfMember != null
                        ? MappingNormalizer.relationFunctionPipeline(rfMember, model)
                        : model.findView(db, tgt).isPresent()
                        ? md.views().body(model.findView(db, tgt).orElseThrow())
                        : Calls.tableRead(db, tgt);
                Map<String, ValueSpecification> scope = new LinkedHashMap<>();
                scope.put(rPrev, prevAlias == null ? s : new AppliedProperty(s, prevAlias));
                if (!tgt.equals(rPrev)) {
                    scope.put(tgt, t);
                }
                cond = RelOpTranslator.translate(
                        ViewRelation.declaredSpelling(jd.operation(), db, model),
                        scope, t, null, RelOpTranslator.PipelineView.outside(true, p.names));
            }
            // a ROOT route beside others names the root set's own function
            // (its class-level function); the queried mapping resolves it
            ValueSpecification target = Calls.exact(
                    UnionSynthesis.memberFunction(java.util.Objects.requireNonNull(pin)),
                    List.of());
            out.add(Calls.exact(Pure.Lite.ROUTE, List.of(target, rows,
                    new LambdaFunction(List.of(s, t), List.of(cond)))));
        }
        return out;
    }

    /** Record which class OWNS a class-typed sub-PM's nav slot (keyed by
     * property name — the slot alias space) so the collision guards can
     * distinguish a same-owner routed SIBLING (dedups into one routed
     * navigate) from a genuine cross-level clash (ledger cluster 66). */
    private static void recordNavSlotOwner(Pipeline p, PropertyMapping sub,
            String ownerCls, ModelBuilder model) {
        if (sub instanceof PropertyMapping.Join j
                && classTypedTarget(ownerCls, j.propertyName(), model) != null) {
            p.navSlotOwner.putIfAbsent(j.propertyName(), ownerCls);
        }
    }

    /**
     * The navigate-slot alias for a class-typed join PM: the property name,
     * MINTED PAST any physical main-table column of the same name (the slot
     * pseudo-column and the physical column share one relation row — the
     * checker rightly rejects the duplicate). Deterministic and recorded so
     * the binding read uses the same name.
     */
    static String mintNavSlotAlias(Pipeline p, ModelBuilder model,
            String mainDb, String mainTable, String propName) {
        String known = p.navSlotByProp.get(propName);
        if (known != null) {
            return known;
        }
        String tableName = mainTable != null && mainTable.contains(".")
                ? mainTable.substring(mainTable.lastIndexOf('.') + 1) : mainTable;
        // include-aware: the main table may live in an INCLUDED database
        // (classMappingFilterWithInnerJoin's milestongingDB includes the
        // milestoning db that declares ProductTable.exchange)
        // a slot named after the platform's RELATION accessors (`columns`,
        // `rows`) would read as the accessor on the row var — mint clear.
        // The column test ignores case: the slot and the column share one
        // SQL row, where an unquoted `mid` and `MID` are the same name.
        boolean collides = model.knowledge().table(mainDb, tableName)
                        .map(td -> hasColumnIgnoringCase(td, propName))
                        .orElse(false)
                || propName.equals("columns")
                || propName.equals(com.legend.compiler.element.type.PlatformTypes.ROWS_MARKER);
        String alias = collides ? propName + "_nav" : propName;
        // ALWAYS minted past every slot already on the pipeline: a physical
        // chain whose single join is literally named like the property
        // claimed that slot first (audit 2026-09-15 P0-7 — the loop ran
        // only on the column-collision branch, so the class hop dedup'd
        // onto the physical sub-row and no navigate was emitted)
        while (p.aliasToTargetTable.containsKey(alias)) {
            alias = alias + "_";
        }
        p.navSlotByProp.put(propName, alias);
        return alias;
    }

    /** Whether {@code table} has a column named {@code name}, case ignored: a loop where a stream was, asked once a
     *  class-typed property (2026-12-16, docs/records/pmcd-json-speed-2026-12-15/). */
    private static boolean hasColumnIgnoringCase(DatabaseDefinition.TableDefinition table, String name) {
        for (DatabaseDefinition.ColumnDefinition column : table.columns()) {
            if (column.name().equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }


    /**
     * Pick the slot identifier for a freshly-emitted physical sub-row hop.
     * The default is the human-readable {@code "__"}-joined path. If a
     * <em>different</em> path already produced that exact name (a genuine
     * collision — e.g. chain {@code [A, B]} vs a single join named
     * {@code "A__B"}), a deterministic suffix is appended until the name is
     * free. The structured {@link Pipeline#pathToSlot} key, not this name,
     * is the dedup identity; readers recover the name via {@link #slotFor}.
     */
    static String uniqueSlotName(Pipeline p,
            @com.legend.base.Nullable List<String> path) {
        String base = String.join("__", path);
        if (!p.aliasToTargetTable.containsKey(base)) return base;
        int n = 2;
        String candidate;
        do {
            candidate = base + "__" + n++;
        } while (p.aliasToTargetTable.containsKey(candidate));
        return candidate;
    }

    /** Ordered join names of a chain — the structured {@link Pipeline#pathToSlot} key. */
    static List<String> joinPath(List<JoinChainElement> hops) {
        List<String> names = new ArrayList<>(hops.size());
        for (JoinChainElement h : hops) names.add(h.joinName());
        return names;
    }

    /**
     * Recover the pipeline slot name a physical chain was emitted under.
     * Resolves through the structured path registry (collision-proof).
     * A miss is LOUD: emitted chains are always registered, so a miss
     * means some translated expression navigates a join that was never
     * hoisted — the old flattened-name fallback let the terminal read
     * silently bind through ANOTHER chain's slot (audit 18 finding 2).
     */
    static String slotFor(Pipeline p, List<JoinChainElement> hops) {
        List<String> key = joinPath(hops);
        String slot = p.pathToSlot.get(key);
        if (slot == null) {
            throw new NotImplementedException("join chain " + key
                    + " was never emitted on this pipeline — the expression"
                    + " navigates a join that was not hoisted as a slot");
        }
        return slot;
    }

    static @com.legend.base.Nullable String classTypedTargetIfMapped(
            @com.legend.base.Nullable String ownerClassFqn,
            String propName, ModelBuilder model, MappingLedger ledger) {
        ClassDefinition owner = MissProbe.knownMiss(model.knowledge().hierarchyClass(ownerClassFqn));
        if (owner == null) return null;
        TypeExpression propType = model.knowledge().propertyType(owner, propName);
        // a parameterized declaration (SetImplementation.class: Class<Any>,
        // PropertyMapping.property: Property<Nil,Any|*> — the real m3 ends)
        // targets its RAW class: the mapped set is the raw class's
        String tgt = propType instanceof TypeExpression.NameRef nr ? nr.name()
                : propType instanceof TypeExpression.Generic g ? g.name() : null;
        if (tgt == null) return null;
        // the declared class itself, or an ABSTRACTION of mapped classes
        // (Table.columns : RelationalOperationElement[*] routed to the
        // Column set): either way the property is a navigation, never a
        // column read; the route names the concrete target downstream
        return ledger.isMapped(tgt) || hasMappedSubclass(tgt, model, ledger) ? tgt : null;
    }

    /** The declared class of a class-typed property, mapped or not (a
     * parameterized declaration targets its raw class); null when the
     * property is not class-typed. */
    static @com.legend.base.Nullable String classTypedTarget(
            @com.legend.base.Nullable String ownerClassFqn, String propName, ModelBuilder model) {
        ClassDefinition owner = MissProbe.knownMiss(model.knowledge().hierarchyClass(ownerClassFqn));
        if (owner == null) return null;
        TypeExpression propType = model.knowledge().propertyType(owner, propName);
        String tgt = propType instanceof TypeExpression.NameRef nr ? nr.name()
                : propType instanceof TypeExpression.Generic g ? g.name() : null;
        return tgt != null && model.knowledge().hierarchyClass(tgt).isPresent() ? tgt : null;
    }

    private static boolean hasMappedSubclass(String base, ModelBuilder model,
            MappingLedger ledger) {
        // the graph's classes strictly below base (the catalog's are not
        // the graph's), any of them mapped in this mapping's closure
        return model.knowledge().subtree(base).stream().anyMatch(c ->
                model.findClass(c).isPresent() && ledger.isMapped(c));
    }

    record JoinNavSpec(List<JoinChainElement> chain, @com.legend.base.Nullable String chainDb) {}

    static void collectJoinNavigationsInPms(List<PropertyMapping> pms,
                                                   List<JoinNavSpec> out) {
        collectJoinNavigationsInPms(pms, out, null);
    }

    /** {@code md} non-null resolves Inline splice references — the
     * referenced set's expression-level {@code @Join} navigations hoist
     * into the OWNER pipeline exactly like a direct embedded block. */
    static void collectJoinNavigationsInPms(List<PropertyMapping> pms,
            List<JoinNavSpec> out, @com.legend.base.Nullable ResolvedMapping md) {
        for (PropertyMapping pm : pms) {
            switch (pm) {
                case PropertyMapping.EnumeratedExpression ee -> collectJoinNavigations(ee.expression(), out);
                case PropertyMapping.Expression expr -> collectJoinNavigations(expr.expression(), out);
                case PropertyMapping.LocalProperty lp -> collectJoinNavigationsInPms(List.of(lp.body()), out, md);
                case PropertyMapping.Embedded emb -> collectJoinNavigationsInPms(emb.propertyMappings(), out, md);
                case PropertyMapping.OtherwiseEmbedded oe ->
                        collectJoinNavigationsInPms(oe.embedded(), out, md);
                case PropertyMapping.JoinTerminalColumn jtc ->
                        collectJoinNavigations(jtc.terminalColumn(), out);
                // an Inline splice CARRIES the referenced set's JoinNavs
                // (bookCatalogMap: authors() Inline[author_impl] whose
                // author_impl reads @Book_Authorship | ...) — resolvable
                // only with the enclosing mapping in hand
                case PropertyMapping.InlineEmbedded ie -> {
                    if (md != null) {
                        for (var cm : md.classMappings()) {
                            if (cm instanceof ClassMapping.Relational r2
                                    && java.util.Objects.equals(
                                            ResolvedMapping.idOf(r2),
                                            ie.setId())) {
                                collectJoinNavigationsInPms(
                                        r2.propertyMappings(), out, md);
                                break;
                            }
                        }
                    }
                }
                // Join / Column / EnumeratedColumn: Join handled by
                // Pass 1; the others don't carry JoinNav.
                case PropertyMapping.Join ignored -> { }
                case PropertyMapping.Column ignored -> { }
                case PropertyMapping.EnumeratedColumn ignored -> { }
            }
        }
    }

    static void collectColumnsOf(String table, RelationalOperation op, Set<String> out) {
        if (op instanceof RelationalOperation.ColumnRef c && MappingNormalizer.canonicalTable(c.table()).equals(table)) {
            out.add(c.column());
        }
        op.children().forEach(child -> collectColumnsOf(table, child, out));
    }

    static void collectJoinNavigations(RelationalOperation op,
                                              List<JoinNavSpec> out) {
        switch (op) {
            case RelationalOperation.JoinNavigation jn -> {
                out.add(new JoinNavSpec(jn.chain(), jn.databaseName()));
                if (jn.terminal() != null) collectJoinNavigations(jn.terminal(), out);
            }
            case RelationalOperation.FunctionCall fc ->
                    fc.args().forEach(a -> collectJoinNavigations(a, out));
            case RelationalOperation.Comparison cmp -> {
                collectJoinNavigations(cmp.left(), out);
                collectJoinNavigations(cmp.right(), out);
            }
            case RelationalOperation.BooleanOp bo -> {
                collectJoinNavigations(bo.left(), out);
                collectJoinNavigations(bo.right(), out);
            }
            case RelationalOperation.IsNull n   -> collectJoinNavigations(n.operand(), out);
            case RelationalOperation.IsNotNull n -> collectJoinNavigations(n.operand(), out);
            case RelationalOperation.Group g    -> collectJoinNavigations(g.inner(), out);
            case RelationalOperation.ArrayLiteral a ->
                    a.elements().forEach(e -> collectJoinNavigations(e, out));
            case RelationalOperation.Lambda lam -> collectJoinNavigations(lam.body(), out);
            case RelationalOperation.LambdaParam ignored -> { }
            case RelationalOperation.ColumnRef ignored -> { }
            case RelationalOperation.TargetColumnRef ignored -> { }
            case RelationalOperation.Literal ignored -> { }
        }
    }
    /** PASS-2 source-side substitution + target determination. A VIEW
     * landing (detected up front OR determined after substitution) carries
     * its identity in {@code view} — the emission arms expand it as the
     * view's RELATION frame instead of a tableReference. */
    private record HopTarget(RelationalOperation cond, String table,
            @com.legend.base.Nullable String view) {
    }

    private static HopTarget hopTarget(RelationalOperation joinCond,
            @com.legend.base.Nullable String viewTarget, @com.legend.base.Nullable String prevTable, String hopDb,
            String joinName, @com.legend.base.Nullable String propName, int i, Pipeline p,
            ModelBuilder model, @com.legend.base.Nullable ResolvedMapping md) {
        if (viewTarget != null) {
            return new HopTarget(joinCond, viewTarget, viewTarget);
        }
        // PASS 2: source-side view projections substitute (plain views
        // only); target-side view refs stay VERBATIM, so a view landing
        // is recognizable here too (the source-view + view-target pair —
        // the early detection above only fires when the source side is
        // the pipeline's own prevTable)
        joinCond = MappingNormalizer.resolveViewRefsInJoin(joinCond, hopDb,
                prevTable, model, md, null, null);
        String targetTable = MappingNormalizer.determineTargetTable(
                joinCond, prevTable, joinName,
                propName == null ? "<nested>" : propName,
                i + 1, ViewRelation.owner(md, hopDb));
        String view = model.findView(hopDb, targetTable).isPresent()
                ? targetTable : null;
        return new HopTarget(joinCond, targetTable, view);
    }

    /** A CLASS-typed navigate re-roots at the TARGET CLASS's pipeline,
     * whose row speaks PHYSICAL columns — when the sole view candidate is
     * a PLAIN (rename-only) re-spelling of that class's own ~mainTable,
     * the cond substitutes to physical (PASS-1 doctrine) and the returned
     * cond replaces the expansion. Null = keep the expansion: a non-plain
     * view (filter/groupBy/distinct — a REAL relation the join lands on),
     * a foreign table's view, or an unmapped target class. */
    private static @com.legend.base.Nullable RelationalOperation plainClassViewCond(
            RelationalOperation joinCond, String viewTarget,
            @com.legend.base.Nullable String targetClassFqn, String hopDb, ModelBuilder model,
            ResolvedMapping md) {
        if (targetClassFqn == null) {
            return null;
        }
        DatabaseDefinition.ViewDefinition vd =
                model.findView(hopDb, viewTarget).orElseThrow();
        if (vd.filter() != null || !vd.groupByColumns().isEmpty()
                || vd.distinct()) {
            return null;
        }
        // JOIN-NAVIGATING columns disqualify too: substituting them would
        // splice a @Join expr into the cond (personFirmView.firm_name) —
        // rename-only means every column is a plain ColumnRef
        for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc
                : vd.columnMappings()) {
            List<JoinNavSpec> navs = new ArrayList<>();
            collectJoinNavigations(vc.expression(), navs);
            if (!navs.isEmpty()) {
                return null;
            }
        }
        String vPhys = model.viewMainTable(hopDb, vd);
        // an unmapped target (no main table to name) ends the view's route: asked, not caught (the second audit of
        // PR #323, 2026-12-17: until then a model error caught as control flow)
        LegacyMappingDefinition.TableReference tgtRef = MappingNormalizer.mainTableOrNull(md, targetClassFqn);
        if (tgtRef == null) {
            return null;
        }
        String tgtMain = tgtRef.table();
        // the condition speaks the TARGET CLASS's row: a class over the
        // view's PHYSICAL table reads physical columns (substitute); a class
        // over the VIEW itself is its frame — its row is the view's declared
        // columns, so the condition keeps the view's refs (leg 6b; the old
        // flattening let a view-backed class speak physical columns too).
        // A ~groupBy/~distinct class mapping's pipeline speaks GROUPED
        // outputs, not physical — its row is a real relation; keep the
        // expansion there (testReprocessGroupByAlias's grouped Person).
        if (!vPhys.equals(tgtMain)) {
            return null;
        }
        // SINGLE-SET, group-free, NON-TEMPORAL targets only: union routes
        // and milestoned targets carry their own emission disciplines
        // (suffixed keys / temporal columns) that speak the view's row —
        // those keep the expansion (sweep-proven: unionOfViews +
        // milestoned-view regressions under the looser gate).
        List<ClassMapping.Relational> sets = md.relationalSets(targetClassFqn);
        if (sets.size() != 1 || !sets.get(0).groupBy().isEmpty()
                || sets.get(0).distinct()
                || MilestoningFacts.isTemporal(targetClassFqn, model)) {
            return null;
        }
        return MappingNormalizer.resolveViewRefsInJoin(
                joinCond, hopDb, vPhys, model, md, viewTarget, null);
    }

    /**
     * The (INNER)-typed mapping ~filter as a ROW-EXPLODING source relation:
     * {@code project(filter(main-table + filter join chain, cond),
     * [every base column under its original name])}. Duplicate parent rows
     * (one per matching chain terminal row) survive the projection — the
     * engine's getRelationalElementWithInnerJoin shape. The chain emits as
     * pipeline joins, the condition kept to the rows they found
     * ({@link #filterThroughJoins}).
     */
    static ValueSpecification innerFilteredSource(
            ClassMapping.Relational rcm, FilterMapping.JoinMediated jm,
            ModelBuilder model, ResolvedMapping md, MappingLedger ledger) {
        var jmMain = java.util.Objects.requireNonNull(rcm.mainTable(),
                "join-mediated filter on a set without ~mainTable");
        String mainDb = jmMain.database();
        String mainTable = jmMain.table();
        String dbFqn = switch (jm.filter()) {
            case FilterPointer.Cross c -> c.db();
            case FilterPointer.Local l -> jm.sourceDb();
        };
        // the record refuses an unknown filter first (MappingReferences)
        DatabaseDefinition.FilterDefinition fd = model.findFilter(
                dbFqn, jm.filter().name()).orElseThrow(() -> MappingReferences.missedByRecord(
                        MappingReferences.filterNotFound(jm.filter().name(), dbFqn, rcm.className(),
                                md.qualifiedName())));
        // NOTE (leg 4, sweep-bisected): threading the class's backingView
        // here converts the view-to-view (INNER) ~filter pair BUT breaks
        // unionOfViews + a milestoned-view single under FULL-corpus
        // assembly (cross-family duplicate resolution) — the next rung
        // must gate that threading by the failing assemblies' shapes.
        // the main relation: a table, or a VIEW's frame (the engine's
        // ViewSelectSQLQuery — the filter chain departs from the view's row)
        return rowsKept(new Pipeline(relationRef(mainDb, mainTable, model, md), ledger, md.views(), md.names()),
                jm,
                nullSafe(fd.condition(), dbFqn, model), rcm.className(), mainDb, mainTable, model, md);
    }

    /** The rows an {@code (INNER)} filter keeps of the main table {@code p} starts from, each once for every row its
     *  joins find, with the table's own columns alone: a join a column writes is another join. */
    static ValueSpecification rowsKept(Pipeline p, FilterMapping.JoinMediated filter, RelationalOperation condition,
            @com.legend.base.Nullable String owner, String mainDb, String mainTable, ModelBuilder model,
            @com.legend.base.Nullable ResolvedMapping md) {
        Variable r = new Variable("irow");
        emitJoinChain(p, filter.joins(), filter.sourceDb(), /* propName */ null, owner, mainDb, mainTable,
                r, model, md, /* classTypedTerminus */ false);
        ValueSpecification src = Calls.platform("filter", List.of(p.expr,
                new LambdaFunction(List.of(r), List.of(
                        filterThroughJoins(p, filter, condition, r, mainDb, mainTable, model, md)))));
        // every base column under its original name: a table's columns, or
        // a view's declared columns (the frame's row)
        List<String> baseNames = model.findView(mainDb, mainTable)
                .map(view -> view.columnMappings().stream()
                        .map(DatabaseDefinition.ViewDefinition.ViewColumnMapping::name).toList())
                .orElseGet(() -> model.knowledge().table(mainDb, mainTable)
                        .orElseThrow(() -> MissProbe.neverFired("JoinChainEmission#4")).columns().stream()
                        .map(DatabaseDefinition.ColumnDefinition::name).toList());
        Variable vd = new Variable("vd");
        List<ColSpec> baseCols = new ArrayList<>(baseNames.size());
        for (String name : baseNames) {
            baseCols.add(new ColSpec(name,
                    new LambdaFunction(List.of(vd), List.of(new AppliedProperty(vd, name))), null));
        }
        return Calls.platform("project", List.of(src,
                new ColSpecArray(baseCols)));
    }

    /** Whether a hop's target relation declares {@code column} — among a view's column mappings, else the
     * physical table's columns; false when the relation is unknown (the terminal rebase then leaves the column
     * where spelled). */
    private static boolean targetHasColumn(String dbFqn, String targetTable,
            @com.legend.base.Nullable String viewTarget, String column, ModelBuilder model) {
        if (viewTarget != null) {
            return model.findView(dbFqn, viewTarget).stream().anyMatch(v ->
                    v.columnMappings().stream().anyMatch(c -> c.name().equalsIgnoreCase(column)));
        }
        DatabaseDefinition.TableDefinition t =
                model.knowledge().table(dbFqn, targetTable).orElseThrow(() -> MissProbe.neverFired("JoinChainEmission#3"));
        return t != null && t.columns().stream().anyMatch(c -> c.name().equalsIgnoreCase(column));
    }


}
