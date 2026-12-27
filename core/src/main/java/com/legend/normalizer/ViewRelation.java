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

    /** An already-resolved table reference as a relation expression: the physical
     * tableReference, or — when the table is a VIEW — the view's
     * RELATION expression (the identity-carrying frame; a bare
     * tableReference would name an unknown physical table). */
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
                    throughCondition, db, phys, model, md);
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
                        vc0.name(), db, phys, model, md);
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
                        viewName + "_filter", db, phys, model, md);
            }
        }
        for (RelationalOperation keyOp : view.groupByColumns()) {
            List<JoinChainEmission.JoinNavSpec> navs = new ArrayList<>();
            JoinChainEmission.collectJoinNavigations(keyOp, navs);
            for (JoinChainEmission.JoinNavSpec nav : navs) {
                JoinChainEmission.emitJoinChain(vp, nav.chain(), nav.chainDb(),
                        viewName + "_groupBy", db, phys, model, md);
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
            JoinChainEmission.emitJoinChain(vp, through.joins(), through.sourceDb(), viewName + "_filter", db,
                    phys, model, md);
            kept = JoinChainEmission.filterThroughJoins(vp, through, throughCondition, r, db, phys, model, md);
        }
        SetNode src = vp.expr;
        if (kept != null) {
            src = SetNodes.platform("filter", List.of(src, new SetNode.Lambda(List.of(r), List.of(kept))));
        }
        if (GroupBySynthesis.groups(view)) {
            src = GroupBySynthesis.viewRows(src, view, viewName, scope, r, ones, vp.view());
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
            // over the view's DECLARED columns, as the engine projects them (pureToSQLQuery.pure:5147-5157)
            src = SetNodes.platform("distinct", List.of(src));
        }
        return src;
    }

    /** A column value the signature declares {@code [1]}, trusted to one
     *  (the store's contract: a view's PRIMARY KEY, a NOT NULL column);
     *  any other column as emitted. */
    static SetNode declaredOne(java.util.Set<String> ones, String column,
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
    record Frame(DatabaseDefinition.ViewDefinition view, String viewName, ResolvedMapping md) {

        /**
         * The view's column {@code column} of {@code table} is read as: the view's own of the name, which spells it
         * as the view declares it (unquoted identifiers are case-insensitive; the frame row carries the declared
         * spelling); else the declared column whose expression is exactly that table's column (the view's own column
         * mappings are the fact, no root inference). Null where the reference is to neither, and stands as it is; a
         * table the view reads but a column it does not carry is loud.
         */
        DatabaseDefinition.ViewDefinition.@com.legend.base.Nullable ViewColumnMapping carrying(String table,
                String column) {
            String read = MappingNormalizer.canonicalTable(table);
            if (read.equalsIgnoreCase(viewName)) {
                for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
                    if (vc.name().equalsIgnoreCase(column)) {
                        return vc;
                    }
                }
                return null;
            }
            boolean readsTable = false;
            for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
                if (vc.expression() instanceof RelationalOperation.ColumnRef vcr
                        && MappingNormalizer.canonicalTable(vcr.table()).equalsIgnoreCase(read)) {
                    readsTable = true;
                    if (vcr.column().equalsIgnoreCase(column)) {
                        return vc;
                    }
                }
            }
            if (readsTable) {
                throw new NotImplementedException("column '" + table + "." + column
                        + "' is read under view '" + viewName + "', which declares no column"
                        + " carrying it; mapping=" + md.qualifiedName());
            }
            return null;
        }

        /** The table a column of {@code table} the view carries is read from: the view, as the reference spells it
         *  where it names the view. */
        String spelled(String table) {
            return MappingNormalizer.canonicalTable(table).equalsIgnoreCase(viewName) ? table : viewName;
        }

        /** {@code op}, each column it reads the view's. */
        RelationalOperation read(RelationalOperation op) {
            if (!(op instanceof RelationalOperation.ColumnRef cr)) {
                return op.mapChildren(this::read);
            }
            DatabaseDefinition.ViewDefinition.ViewColumnMapping vc = carrying(cr.table(), cr.column());
            String table = vc == null ? cr.table() : spelled(cr.table());
            return vc == null || vc.name().equals(cr.column()) && table.equals(cr.table()) ? cr
                    : new RelationalOperation.ColumnRef(cr.databaseName(), table, vc.name());
        }

        List<RelationalOperation> read(List<RelationalOperation> ops) {
            List<RelationalOperation> out = new ArrayList<>(ops.size());
            for (RelationalOperation op : ops) {
                out.add(read(op));
            }
            return out;
        }
    }

    /** {@code op} read through the {@link Frame} of {@code (db, table)} where that names a view — the
     * set's main relation is its frame; the operation unchanged otherwise. */
    static RelationalOperation frameRewriteIfView(RelationalOperation op, String db,
            String table, ResolvedMapping md, ModelBuilder model) {
        DatabaseDefinition.ViewDefinition view = model.findView(db, table).orElseGet(MissProbe::miss);
        RelationalOperation out = view == null ? op : new Frame(view, table, md).read(op);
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
}
