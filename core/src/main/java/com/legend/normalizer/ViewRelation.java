package com.legend.normalizer;


import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.error.CatalogFeature;
import com.legend.error.NotImplementedException;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.FilterMapping;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Views as standalone RELATION expressions (V1b/V1c): a grouped or
 * filtered view expands to its own {@code tableReference -> [~filter]
 * -> (groupBy | project) -> [distinct]} pipeline, consumed either as a
 * class-mapping source override or as a join-hop target.
 */
final class ViewRelation {

    private ViewRelation() {
    }

    /** A class's MAIN SOURCE as a relation expression: the physical
     * tableReference, or — when the ~mainTable is a VIEW — the view's
     * RELATION expression (the identity-carrying frame; a bare
     * tableReference would name an unknown physical table). */
    static SetNode mainSourceRef(ResolvedMapping md,
            String classFqn, ModelBuilder model) {
        return sourceRefFor(MappingNormalizer.mainTableDefOf(md, classFqn, model),
                model, md);
    }

    /** The relation expression for an already-resolved table reference —
     * the tail of {@link #mainSourceRef} for callers that anchor a class
     * on a table other than its own ~mainTable (embedded-owner anchors). */
    static SetNode sourceRefFor(
            LegacyMappingDefinition.TableReference ref, ModelBuilder model,
            ResolvedMapping md) {
        String table = MappingNormalizer.canonicalTable(ref.table());
        DatabaseDefinition.ViewDefinition view =
                model.findView(ref.database(), table).orElseGet(MissProbe::miss);
        return view != null
                ? md.views().body(view)
                : SetNodes.tableRead(ref.database(), table);
    }

    /**
     * A VIEW as a standalone RELATION expression — the join-hop target:
     * {@code tableReference(physRoot) -> [~filter] -> (groupBy | project)
     * -> [distinct]}. Output column names are the view's declared column
     * names, so join conditions and terminal reads spelling
     * {@code <view>.<col>} resolve against this row.
     */

    /** The owner a message names: the mapping expanding the view, or — for
     *  the E.5 lift, which has no mapping — the store itself. */
    static String owner(@com.legend.base.Nullable ResolvedMapping md, String db) {
        return md == null ? "store=" + db : "mapping=" + md.qualifiedName();
    }

    /** THE view's relation body — called by {@link LiftedViews#body} ONCE per
     *  view (the lift): a view whose root or hop is another view reads that
     *  view's body from the same owner. {@code record} is what the view's record resolved (its root table, its
     *  filter): the view's own errors were the record's to find, so what cannot be written here is a gap. */
    static SetNode viewRelationExpr(
            DatabaseDefinition.ViewDefinition view, String viewName, String db,
            ModelBuilder model, @com.legend.base.Nullable ResolvedMapping md, LiftedViews views,
            com.legend.compiler.element.type.Type.RelationType signature,
            com.legend.compiler.element.ViewRecord.Checked record) {
        String phys = record.mainTable();
        // the columns the SIGNATURE declares [1] — a PRIMARY KEY of the view, a
        // NOT NULL column — conform by emission: the store's own trust wrap
        // (Pure.Lite.TRUST_ONE erases in SQL); the compiler checks the rest
        java.util.Set<String> ones = new java.util.HashSet<>();
        for (com.legend.compiler.element.type.Type.Column c : signature.columns()) {
            if (c.multiplicity().equals(com.legend.compiler.element.type.Multiplicity.Bounded.ONE)) {
                ones.add(c.name());
            }
        }
        SetNode.Row r = new SetNode.Row("vr");
        // VIEW-ON-VIEW: the inferred root is itself a view — expand it
        // recursively as the SOURCE relation (engine lineage model:
        // orderPnlViewOnView → root → (v) orderPnlView → (t) orderPnlTable;
        // scanRelationsTests.pure golden). The outer view's ColumnRefs
        // spell <innerView>.<declaredCol>, which is exactly the inner
        // relation's output row, so the scope key stays `phys`.
        DatabaseDefinition.ViewDefinition innerView =
                model.findView(db, phys).orElseGet(MissProbe::miss);
        SetNode source = innerView != null
                ? views.body(innerView)
                : SetNodes.tableRead(db, phys);
        // the filter's definition is the record's: found, or the view was refused before this ran
        DatabaseDefinition.FilterDefinition viewFilterDef = record.filter();
        FilterMapping.JoinMediated through = view.filter() instanceof FilterMapping.JoinMediated jm ? jm : null;
        RelationalOperation throughCondition = through == null || viewFilterDef == null ? null
                : JoinChainEmission.nullSafe(viewFilterDef.condition(),
                        through.filter() instanceof com.legend.model.FilterPointer.Cross c ? c.db() : db, model);
        if (through != null && innerView == null && model.knowledge().table(db, phys).isEmpty()) {
            // legal in legend-engine, so no error of the model: the view's columns may read another database's table
            throw new NotImplementedException("a filter through joins of the table '" + phys + "', which " + db
                    + " neither declares nor includes, is not supported yet");
        }
        if (through != null && throughCondition != null && through.inner()) {
            source = JoinChainEmission.rowsKept(Pipeline.forView(source, views, db, model), through,
                    throughCondition, null, db, phys, model, md);
        }
        // JOIN-NAVIGATING view columns (orderPnl: @Join | T.COL) hoist as
        // slots on a real Pipeline — the same pass-2 machinery PM bodies
        // use; the JoinNavigation arm of RelOpTranslator then resolves
        // them through the pipeline view (V1c).
        Pipeline vp = Pipeline.forView(source, views, db, model);
        for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc0
                : view.columnMappings()) {
            List<JoinChainEmission.JoinNavSpec> navs0 = new ArrayList<>();
            JoinChainEmission.collectJoinNavigations(vc0.expression(), navs0);
            for (JoinChainEmission.JoinNavSpec nav : navs0) {
                JoinChainEmission.emitJoinChain(vp, nav.chain(), nav.chainDb(),
                        vc0.name(), null, db, phys, r, model, md,
                        /*classTypedTerminus*/ false);
            }
        }
        // The ~filter condition and ~groupBy key ops can navigate joins
        // too — hoist theirs the SAME way, BEFORE the pipeline expr is
        // taken: an un-hoisted chain used to fall back to a flattened
        // alias and the terminal read silently bound through another
        // chain's slot (audit 18 finding 2; slotFor is loud now).
        // a direct filter's condition is read as legend-engine reads it, a column of the root's plain name on the root
        // (ViewRecord.readOnTheTable), so the lift reads what the record counts as the root
        RelationalOperation viewFilter = null;
        if (viewFilterDef != null && through == null) {
            viewFilter = JoinChainEmission.nullSafe(
                    com.legend.compiler.element.ViewRecord.readOnTheTable(viewFilterDef.condition(), phys), db, model);
            List<JoinChainEmission.JoinNavSpec> navs = new ArrayList<>();
            JoinChainEmission.collectJoinNavigations(viewFilter, navs);
            for (JoinChainEmission.JoinNavSpec nav : navs) {
                JoinChainEmission.emitJoinChain(vp, nav.chain(), nav.chainDb(),
                        viewName + "_filter", null, db, phys, r, model, md,
                        /*classTypedTerminus*/ false);
            }
        }
        for (RelationalOperation keyOp : view.groupByColumns()) {
            List<JoinChainEmission.JoinNavSpec> navs = new ArrayList<>();
            JoinChainEmission.collectJoinNavigations(keyOp, navs);
            for (JoinChainEmission.JoinNavSpec nav : navs) {
                JoinChainEmission.emitJoinChain(vp, nav.chain(), nav.chainDb(),
                        viewName + "_groupBy", null, db, phys, r, model, md,
                        /*classTypedTerminus*/ false);
            }
        }
        Map<String, SetNode> scope = new LinkedHashMap<>();
        scope.put(phys, r);
        MappingNormalizer.seedAliasScope(scope, vp, r, phys);
        SetNode kept = null;
        if (viewFilter != null) {
            // a table the filter reads that the view does not join is the record's to find, before this ran
            // (ViewRecord.Checked#raisedAtRun): a table two of the view's joins reach, and a joined table the filter
            // spells otherwise than its join does, are the translator's to answer
            kept = RelOpTranslator.translate(viewFilter, scope, null, r, vp.view());
        } else if (through != null && throughCondition != null && !through.inner()) {
            // after the columns' scope: a table only the filter joins is none of theirs
            JoinChainEmission.emitJoinChain(vp, through.joins(), through.sourceDb(), viewName + "_filter", null, db,
                    phys, r, model, md, /*classTypedTerminus*/ false);
            kept = JoinChainEmission.filterThroughJoins(vp, through, throughCondition, r, db, phys, model, md);
        }
        SetNode src = vp.expr;
        if (kept != null) {
            src = SetNodes.platform("filter", List.of(src, new SetNode.Lambda(List.of(r), List.of(kept))));
        }
        boolean syntheticKeyCols = false;
        if (!view.groupByColumns().isEmpty()) {
            List<RelationalOperation> keyOps = view.groupByColumns();
            boolean[] claimed = new boolean[keyOps.size()];
            List<SetNode.Col> keyCols = new ArrayList<>();
            List<SetNode.Col> aggCols = new ArrayList<>();
            for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
                RelationalOperation expr = vc.expression();
                if (expr instanceof RelationalOperation.FunctionCall fc
                        && GroupBySynthesis.isGroupReducer(fc)) {
                    SetNode selector = RelOpTranslator.translate(
                            fc.args().get(0), scope, null, r, vp.view());
                    SetNode.Row vals = new SetNode.Row("vals");
                    aggCols.add(new SetNode.Col(vc.name(),
                            new SetNode.Lambda(List.of(r), List.of(selector)),
                            new SetNode.Lambda(List.of(vals),
                                    List.of(declaredOne(ones, vc.name(), SetNodes.platform(
                                            RelOpTranslator.dynaFnName(fc),
                                            List.of(vals)))))));
                    continue;
                }
                int match = -1;
                for (int i = 0; i < keyOps.size(); i++) {
                    if (!claimed[i] && GroupBySynthesis.groupByOpsMatch(expr, keyOps.get(i))) {
                        match = i;
                        break;
                    }
                }
                if (match < 0) {
                    // H2-LENIENT per-row column under view ~groupBy
                    // (modelJoins LegalEntity_View: name/value bare over
                    // group by ENTITY_ID — H2 1.x returns a per-group
                    // witness): an implicit first()-reduced aggregate —
                    // DB-side (ANY_VALUE), the engine-style text spells
                    // the bare column exactly like the golden
                    SetNode wSel = RelOpTranslator.value(
                            expr, scope, null, r, vp.view());
                    if (wSel instanceof SetNode.Many none && none.values().isEmpty()) {
                        // absent in every row: one more key that parts no group
                        keyCols.add(new SetNode.Col(vc.name(), new SetNode.Lambda(List.of(r), List.of(wSel)), null));
                        continue;
                    }
                    SetNode.Row wVals = new SetNode.Row("vals");
                    aggCols.add(new SetNode.Col(vc.name(),
                            new SetNode.Lambda(List.of(r), List.of(wSel)),
                            new SetNode.Lambda(List.of(wVals),
                                    List.of(declaredOne(ones, vc.name(),
                                            SetNodes.platform("first", List.of(wVals)))))));
                    continue;
                }
                claimed[match] = true;
                SetNode keyValue = RelOpTranslator.value(expr, scope,
                        null, r, vp.view());
                keyCols.add(new SetNode.Col(vc.name(),
                        new SetNode.Lambda(List.of(r), List.of(declaredOne(ones, vc.name(), keyValue))),
                        null));
            }
            for (int i = 0; i < keyOps.size(); i++) {
                if (!claimed[i]) {
                    // grouped-but-unprojected key: keep the grouping exact
                    SetNode keyValue = RelOpTranslator.translate(keyOps.get(i),
                            scope, null, r, vp.view());
                    keyCols.add(new SetNode.Col("k" + i,
                            new SetNode.Lambda(List.of(r), List.of(keyValue)), null));
                    syntheticKeyCols = true;
                }
            }
            // the view's rows grouped by key EXPRESSIONS: the internal-desugar
            // identity (Pure.Lite.GROUP_BY_COMPUTED_KEYS, batch 5 leg 5d)
            src = SetNodes.exact(com.legend.builtin.Pure.Lite.GROUP_BY_COMPUTED_KEYS, List.of(src,
                    new SetNode.Cols(keyCols), new SetNode.Cols(aggCols)));
        } else {
            List<SetNode.Col> cols = new ArrayList<>(view.columnMappings().size());
            for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
                SetNode val = RelOpTranslator.value(vc.expression(), scope,
                        null, r, vp.view());
                cols.add(new SetNode.Col(vc.name(),
                        new SetNode.Lambda(List.of(r), List.of(declaredOne(ones, vc.name(), val))),
                        null));
            }
            src = SetNodes.platform("project", List.of(src, new SetNode.Cols(cols)));
        }
        if (view.distinct()) {
            // ~distinct is over the view's DECLARED columns (the engine
            // projects only those, pureToSQLQuery.pure:5147-5157). The
            // grouped path may carry synthetic k<i> columns keeping the
            // grouping exact — distinct over rows already unique per
            // keys+aggs removes NOTHING; drop the synthetic columns first
            // so groups agreeing on declared columns collapse (audit 18
            // finding 4).
            if (syntheticKeyCols) {
                SetNode.Row vd = new SetNode.Row("vd");
                List<SetNode.Col> declared = new ArrayList<>(view.columnMappings().size());
                for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc
                        : view.columnMappings()) {
                    declared.add(new SetNode.Col(vc.name(),
                            new SetNode.Lambda(List.of(vd),
                                    List.of(new SetNode.Read(vd, vc.name()))), null));
                }
                src = SetNodes.platform("project",
                        List.of(src, new SetNode.Cols(declared)));
            }
            src = SetNodes.platform("distinct", List.of(src));
        }
        return src;
    }

    /** A column value the signature declares {@code [1]}, trusted to one
     *  (the store's contract: a view's PRIMARY KEY, a NOT NULL column);
     *  any other column as emitted. */
    private static SetNode declaredOne(java.util.Set<String> ones, String column,
            SetNode value) {
        return ones.contains(column)
                ? new SetNode.Trusted(value)
                : value;
    }

    /** Every {@code <view>.<col>} reference in {@code op} (a filter or
     * join condition written against a VIEW of {@code db}) substituted by
     * the view column's underlying expression, recursively (a view on a
     * view): the flattened set reads the base tables, so its filter must
     * too. Non-view references pass through. A column that is no one row's
     * ({@link #noRowsOwn}) is refused, as a join over such a view is
     * ({@link MappingNormalizer#resolveViewRefsInJoin}). */
    static RelationalOperation inlineViewRefs(RelationalOperation op, String db,
            ModelBuilder model) {
        if (op instanceof RelationalOperation.ColumnRef cr) {
            DatabaseDefinition.ViewDefinition view = model.findView(db, cr.table()).orElseGet(MissProbe::miss);
            if (view != null) {
                for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
                    if (vc.name().equals(cr.column())) {
                        String why = noRowsOwn(view, vc.expression());
                        if (why != null) {
                            throw new NotImplementedException(CatalogFeature.FILTER, "a ~filter of a table's set that"
                                    + " reads column '" + cr.column() + "' of view '" + cr.table() + "', which " + why
                                    + ", is not supported yet");
                        }
                        return inlineViewRefs(vc.expression(), db, model);
                    }
                }
            }
            return op;
        }
        return op.mapChildren(x -> inlineViewRefs(x, db, model));
    }

    /** Why a view's {@code column} is not a value each row of the base table has of its own: the view leaves rows out,
     *  or makes one row of several; null where it is. */
    private static @com.legend.base.Nullable String noRowsOwn(DatabaseDefinition.ViewDefinition view,
            RelationalOperation column) {
        if (view.filter() != null) {
            return "has a ~filter of its own";
        }
        if (GroupBySynthesis.aggregates(column)) {
            return "aggregates it";
        }
        return view.groupByColumns().isEmpty() || ofTheKeys(column, view.groupByColumns()) ? null
                : "groups by other columns";
    }

    /** Whether {@code op} is one of a group's keys or worked out from them: every row of the group has it. */
    private static boolean ofTheKeys(RelationalOperation op, List<RelationalOperation> keys) {
        for (RelationalOperation key : keys) {
            if (GroupBySynthesis.groupByOpsMatch(op, key)) {
                return true;
            }
        }
        if (op instanceof RelationalOperation.ColumnRef || op instanceof RelationalOperation.JoinNavigation) {
            return false;
        }
        for (RelationalOperation part : op.children()) {
            if (!ofTheKeys(part, keys)) {
                return false;
            }
        }
        return true;
    }

    /**
     * THE FRAME RULE (engine {@code findTableForColumnInAlias}, the view's
     * alias): under a view-backed set the row is the view's declared
     * columns, and a reference to a column of the view's ROOT table
     * resolves to the declared column that carries exactly that column —
     * loud when none does (the engine's "column not in the view"). Every
     * relational operation the set evaluates (property expressions, the
     * ~filter conditions, ~groupBy keys, ~primaryKey) passes through here;
     * a join condition departs from the view by name and needs nothing.
     */
    static RelationalOperation frameRewrite(RelationalOperation op,
            DatabaseDefinition.ViewDefinition view, String viewName, ResolvedMapping md) {
        if (!(op instanceof RelationalOperation.ColumnRef cr)) {
            return op.mapChildren(x -> frameRewrite(x, view, viewName, md));
        }
        String table = MappingNormalizer.canonicalTable(cr.table());
        // a reference to the VIEW itself spells the column as the view
        // declares it (unquoted identifiers are case-insensitive; the frame
        // row carries the declared spelling)
        if (table.equalsIgnoreCase(viewName)) {
            for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
                if (vc.name().equalsIgnoreCase(cr.column())) {
                    return vc.name().equals(cr.column()) ? cr
                            : new RelationalOperation.ColumnRef(cr.databaseName(), cr.table(), vc.name());
                }
            }
            return cr;
        }
        // a reference to a column the view CARRIES (a declared column whose
        // expression is exactly that table's column) resolves to the declared
        // column — the view's own column mappings are the fact, no root
        // inference; a reference to a table the view reads but a column it
        // does not carry is loud
        boolean readsTable = false;
        for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
            if (vc.expression() instanceof RelationalOperation.ColumnRef vcr
                    && MappingNormalizer.canonicalTable(vcr.table()).equalsIgnoreCase(table)) {
                readsTable = true;
                if (vcr.column().equalsIgnoreCase(cr.column())) {
                    return new RelationalOperation.ColumnRef(cr.databaseName(), viewName, vc.name());
                }
            }
        }
        if (readsTable) {
            throw new NotImplementedException("column '" + cr.table() + "." + cr.column()
                    + "' is read under view '" + viewName + "', which declares no column"
                    + " carrying it; mapping=" + md.qualifiedName());
        }
        return cr;
    }

    /** {@link #frameRewrite} when {@code (db, table)} names a view — the
     * set's main relation is its frame; the operation unchanged otherwise. */
    static RelationalOperation frameRewriteIfView(RelationalOperation op, String db,
            String table, ResolvedMapping md, ModelBuilder model) {
        DatabaseDefinition.ViewDefinition view = model.findView(db, table).orElseGet(MissProbe::miss);
        RelationalOperation out = view == null ? op : frameRewrite(op, view, table, md);
        return declaredSpelling(out, db, model);
    }

    /** A filter's condition reached through joins, each column on the table it is of: the one the joins end at where
     *  that has the column's table's name, else the main one, read through the frame where that is a view and the
     *  filter a class mapping's ({@code set}; null for a view's own filter). */
    static RelationalOperation onItsTables(RelationalOperation op, @com.legend.base.Nullable String terminal,
            String mainDb, String mainTable, @com.legend.base.Nullable ResolvedMapping set, ModelBuilder model) {
        if (!(op instanceof RelationalOperation.ColumnRef) && !(op instanceof RelationalOperation.JoinNavigation)) {
            return op.mapChildren(x -> onItsTables(x, terminal, mainDb, mainTable, set, model));
        }
        RelationalOperation framed = set == null || terminal != null
                && com.legend.compiler.element.ViewRecord.namesTheTable(op, terminal)
                ? declaredSpelling(op, mainDb, model) : frameRewriteIfView(op, mainDb, mainTable, set, model);
        return terminal == null ? framed
                : com.legend.compiler.element.ViewRecord.readOnTheTable(framed, terminal);
    }

    /** Every reference to a VIEW's column — the departing frame's or a
     * target view's — spelled as the view declares it (unquoted identifiers
     * are case-insensitive; a view's row carries the declared spelling). */
    static RelationalOperation declaredSpelling(RelationalOperation op, String db,
            ModelBuilder model) {
        if (op instanceof RelationalOperation.ColumnRef cr) {
            String vdb = cr.databaseName() != null && !cr.databaseName().isEmpty()
                    ? cr.databaseName() : db;
            DatabaseDefinition.ViewDefinition v = model.findView(vdb,
                    MappingNormalizer.canonicalTable(cr.table())).orElseGet(MissProbe::miss);
            if (v == null) {
                return cr;
            }
            for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : v.columnMappings()) {
                if (vc.name().equalsIgnoreCase(cr.column())) {
                    return vc.name().equals(cr.column()) ? cr
                            : new RelationalOperation.ColumnRef(cr.databaseName(), cr.table(), vc.name());
                }
            }
            return cr;
        }
        return op.mapChildren(x -> declaredSpelling(x, db, model));
    }

    /** The set rewritten through its view's frame: property mappings,
     * ~groupBy keys and ~primaryKey name the view's declared columns. */
    static ClassMapping.Relational throughFrame(ClassMapping.Relational rcm,
            DatabaseDefinition.ViewDefinition view, String viewName, ResolvedMapping md) {
        List<PropertyMapping> pms = new ArrayList<>(rcm.propertyMappings().size());
        for (PropertyMapping pm : rcm.propertyMappings()) {
            pms.add(pmThroughFrame(pm, view, viewName, md));
        }
        List<RelationalOperation> groupBy = new ArrayList<>(rcm.groupBy().size());
        for (RelationalOperation k : rcm.groupBy()) {
            groupBy.add(frameRewrite(k, view, viewName, md));
        }
        List<RelationalOperation> pk = new ArrayList<>(rcm.primaryKey().size());
        for (RelationalOperation k : rcm.primaryKey()) {
            pk.add(frameRewrite(k, view, viewName, md));
        }
        return new ClassMapping.Relational(rcm.className(), rcm.setId(), rcm.extendsSetId(),
                rcm.root(), rcm.mainTable(), rcm.filter(), rcm.distinct(), groupBy, pk, pms,
                rcm.propertyTargetSets(), rcm.aggregation());
    }

    private static PropertyMapping pmThroughFrame(PropertyMapping pm,
            DatabaseDefinition.ViewDefinition view, String viewName, ResolvedMapping md) {
        return switch (pm) {
            case PropertyMapping.Column col -> {
                RelationalOperation.ColumnRef r = (RelationalOperation.ColumnRef) frameRewrite(
                        new RelationalOperation.ColumnRef(col.database(), col.table(), col.column()),
                        view, viewName, md);
                yield new PropertyMapping.Column(col.propertyName(), col.database(), r.table(), r.column(),
                        col.binding());
            }
            case PropertyMapping.EnumeratedColumn ec -> {
                RelationalOperation.ColumnRef r = (RelationalOperation.ColumnRef) frameRewrite(
                        new RelationalOperation.ColumnRef(ec.database(), ec.table(), ec.column()),
                        view, viewName, md);
                yield new PropertyMapping.EnumeratedColumn(ec.propertyName(), ec.enumMappingId(),
                        ec.database(), r.table(), r.column());
            }
            case PropertyMapping.Expression ex -> new PropertyMapping.Expression(ex.propertyName(),
                    frameRewrite(ex.expression(), view, viewName, md), ex.binding());
            case PropertyMapping.LocalProperty lp -> new PropertyMapping.LocalProperty(
                    lp.propertyName(), lp.type(), lp.multiplicity(),
                    pmThroughFrame(lp.body(), view, viewName, md));
            case PropertyMapping.Embedded em -> {
                List<PropertyMapping> subs = new ArrayList<>(em.propertyMappings().size());
                for (PropertyMapping s : em.propertyMappings()) {
                    subs.add(pmThroughFrame(s, view, viewName, md));
                }
                List<RelationalOperation> epk = new ArrayList<>(em.primaryKey().size());
                for (RelationalOperation k : em.primaryKey()) {
                    epk.add(frameRewrite(k, view, viewName, md));
                }
                yield new PropertyMapping.Embedded(em.propertyName(), subs, epk);
            }
            // joins depart from the view by name (their conditions are
            // translated against the frame row at emission); the other
            // kinds carry no column of the root
            default -> pm;
        };
    }
}
