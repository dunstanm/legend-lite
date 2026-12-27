package com.legend.normalizer;


import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.error.CatalogFeature;
import com.legend.error.NotImplementedException;
import com.legend.model.DatabaseDefinition;
import com.legend.model.FilterMapping;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.RelationalOperation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Views as standalone RELATION expressions (V1b/V1c): a grouped or
 * filtered view expands to its own {@code tableReference -> [~filter]
 * -> (groupBy | project) -> [distinct]} pipeline, consumed either as a
 * class-mapping source override or as a join-hop target.
 */
final class ViewRelation {

    private ViewRelation() {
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

    /** THE view's relation body — called by {@link LiftedViews#lift} ONCE per
     *  view: a view whose root or hop is another view reads that view's body
     *  from the same owner, which lifts it first. {@code record} is what the view's record resolved (its root table, its
     *  filter): the view's own errors were the record's to find, so what cannot be written here is a gap. */
    static SetNode viewRelationExpr(
            DatabaseDefinition.ViewDefinition view, String viewName, String db,
            ModelBuilder model, LiftedViews views,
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
        StoreRelation root = StoreRelation.of(new LegacyMappingDefinition.TableReference(db, phys), model);
        // JOIN-NAVIGATING expressions (orderPnl: @Join | T.COL), a column's, the ~filter's, a ~groupBy key's, hoist as
        // slots on a real Pipeline before any is translated: the JoinNavigation arm of RelOpTranslator resolves a
        // navigation through the slot its chain was carried in
        List<Hoist> hoists = new ArrayList<>();
        for (DatabaseDefinition.ViewDefinition.ViewColumnMapping vc : view.columnMappings()) {
            hoist(vc.expression(), vc.name(), root, model, views, hoists);
        }
        // the filter's definition is the record's: found, or the view was refused before this ran
        DatabaseDefinition.FilterDefinition viewFilterDef = record.filter();
        FilterMapping.JoinMediated through = view.filter() instanceof FilterMapping.JoinMediated jm ? jm : null;
        // a direct filter's condition is read as legend-engine reads it, a column of the root's plain name on the root
        // (ViewRecord.readOnTheTable), so the lift reads what the record counts as the root
        RelationalOperation viewFilter = null;
        Hoist filterThrough = null;
        Found<RelationalOperation> filterKeeps = null;
        if (viewFilterDef != null && through != null) {
            String of = through.inner() ? null : viewName + "_filter";
            ResolvedSet.Chain chain = ResolvedSet.chain(through.joins(), through.sourceDb(), of, root, null, model,
                    views);
            filterThrough = new Hoist(of, chain);
            filterKeeps = ResolvedSet.kept(viewFilterDef,
                    through.filter() instanceof com.legend.model.FilterPointer.Cross c ? c.db() : db, chain, root,
                    null, model);
        } else if (viewFilterDef != null) {
            viewFilter = JoinChainEmission.nullSafe(
                    com.legend.compiler.element.ViewRecord.readOnTheTable(viewFilterDef.condition(), phys), db, model);
            hoist(viewFilter, viewName + "_filter", root, model, views, hoists);
        }
        for (RelationalOperation keyOp : view.groupByColumns()) {
            hoist(keyOp, viewName + "_groupBy", root, model, views, hoists);
        }
        liftWhatItReads(root, hoists, filterThrough, views);

        SetNode source = root.rows(views);
        if (through != null && root.missing() != null) {
            // legal in legend-engine, so no error of the model: the view's columns may read another database's table
            throw new NotImplementedException("a filter through joins of the table '" + phys + "', which " + db
                    + " neither declares nor includes, is not supported yet");
        }
        if (through != null && filterThrough != null && through.inner()) {
            source = JoinChainEmission.rowsKept(Pipeline.forView(source, views, root), through, filterThrough.chain(),
                    filterKeeps, null);
        }
        Pipeline vp = Pipeline.forView(source, views, root);
        for (Hoist hoist : hoists) {
            hoist.onto(vp);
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
        } else if (through != null && filterThrough != null && !through.inner()) {
            // after the columns' scope: a table only the filter joins is none of theirs
            filterThrough.onto(vp);
            kept = JoinChainEmission.filterThroughJoins(vp, through, filterThrough.chain(), filterKeeps, r);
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

    /** A chain an expression of a view navigates. {@code of}: what the expression is, for a gap's words. */
    private record Hoist(@com.legend.base.Nullable String of, ResolvedSet.Chain chain) {
        void onto(Pipeline vp) {
            JoinChainEmission.walkChain(vp, chain, of, null, vp.main.table(), null, JoinChainEmission.FromTable.NO);
        }
    }

    private static void hoist(RelationalOperation op, String of, StoreRelation root, ModelBuilder model,
            LiftedViews views, List<Hoist> into) {
        List<RelationalOperation.JoinNavigation> navigations = new ArrayList<>();
        JoinChainEmission.collectJoinNavigations(op, navigations);
        for (RelationalOperation.JoinNavigation nav : navigations) {
            into.add(new Hoist(of, ResolvedSet.chain(nav, of, root, null, model, views)));
        }
    }

    /** The views a view reads, its root and those its chains land on, lifted: each is there to be read, or its wall
     *  is. */
    private static void liftWhatItReads(StoreRelation root, List<Hoist> hoists,
            @com.legend.base.Nullable Hoist filter, LiftedViews views) {
        if (root.view() != null) {
            views.lift(root.view());
        }
        for (Hoist hoist : hoists) {
            hoist.chain().views().forEach(views::lift);
        }
        if (filter != null) {
            filter.chain().views().forEach(views::lift);
        }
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
     * ({@link MappingNormalizer#resolveViewRefsInJoin}). {@code path}: the views' columns gone into to reach
     * {@code op}, null for a condition as it is written. */
    static RelationalOperation inlineViewRefs(RelationalOperation op, String db,
            ModelBuilder model, com.legend.compiler.element.@com.legend.base.Nullable ViewColumnPath path) {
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
                        return inlineViewRefs(vc.expression(), db, model,
                                com.legend.compiler.element.ViewColumnPath.into(vc, view, db, path));
                    }
                }
            }
            return op;
        }
        return op.mapChildren(x -> inlineViewRefs(x, db, model, path));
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
