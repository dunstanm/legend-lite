// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.builtin.DynaFn;
import com.legend.builtin.Pure;
import com.legend.error.CatalogFeature;
import com.legend.error.NotImplementedException;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/**
 * ~groupBy synthesis (doc §5.3.5) + stage 2: class-typed Join PMs on a
 * grouped set navigate the GROUPED relation on its key columns. Split
 * from MappingNormalizer (file-size seam, audit-19 window).
 */
final class GroupBySynthesis {

    private GroupBySynthesis() {
    }

    /** The columns of the grouped row: each key's, by its place, and the one each property's line reads. */
    record Columns(List<String> keys, Map<String, String> read) {
    }

    /** The first line that is a key's operation names its column, and every other line that is reads the same one; an
     *  aggregate has a column of its own name. A line that is neither a key nor an aggregate has none: legend-engine
     *  compiles the mapping, and a query that reads the property fails; here the typer refuses the property. */
    static Columns columnsOf(ClassMapping.Relational rcm) {
        List<RelationalOperation> keyOps = rcm.groupBy();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (PropertyMapping pm : rcm.propertyMappings()) {
            names.add(pm.propertyName());
        }
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < keyOps.size(); i++) {
            String base = keyBaseName(keyOps.get(i));
            keys.add(fresh(base != null ? "k" + i + "__" + base : "k" + i, names));
        }
        Set<Integer> named = new HashSet<>();
        Map<String, String> read = new LinkedHashMap<>();
        for (PropertyMapping pm : rcm.propertyMappings()) {
            if (isAggregatePm(pm)) {
                read.put(pm.propertyName(), pm.propertyName());
                continue;
            }
            RelationalOperation line = pm instanceof PropertyMapping.Join ? null : pmAsRelationalOp(pm);
            int key = -1;
            for (int i = 0; line != null && i < keyOps.size(); i++) {
                if (groupByOpsMatch(line, keyOps.get(i)) && (key < 0 || named.contains(key) && !named.contains(i))) {
                    key = i;
                }
            }
            if (key >= 0) {
                if (named.add(key)) {
                    keys.set(key, pm.propertyName());
                }
                read.put(pm.propertyName(), keys.get(key));
            }
        }
        return new Columns(keys, read);
    }

    /**
     * The grouped relation's OUTPUT name for each ColumnRef ~groupBy key
     * of the main table — the SAME naming applyGroupBy projects (a key a
     * non-aggregate PM claims takes the PM's name; unclaimed keys are
     * {@code k<i>__<base>}). Only plain column keys are navigable.
     */
    static Map<String, String> groupedKeyColumnNames(
            ClassMapping.Relational rcm, String mainTable) {
        List<RelationalOperation> keyOps = rcm.groupBy();
        List<String> keyNames = columnsOf(rcm).keys();
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < keyOps.size(); i++) {
            if (keyOps.get(i) instanceof RelationalOperation.ColumnRef cr
                    && (cr.table() == null || cr.table().equals(mainTable))) {
                out.put(cr.column(), keyNames.get(i));
            }
        }
        return out;
    }

    /**
     * Rewrite the just-appended navigate's condition: source-side reads
     * ({@code $s.<physicalCol>}) become the grouped output columns. A
     * source read outside the key map is LOUD — never a silent miss.
     */
    static SetNode renameGroupedNavCond(
            SetNode expr, Map<String, String> groupedNames,
            String propName, ResolvedMapping md) {
        if (!(expr instanceof SetNode.Call nav
                && nav.function().equals(Pure.Lite.LEGACY_NAVIGATE)
                && nav.parameters().size() >= 4
                && nav.parameters().get(3) instanceof SetNode.Lambda cond
                && cond.parameters().size() == 2)) {
            throw new NotImplementedException("~groupBy Join PM '" + propName
                    + "' did not emit a single navigate step; mapping="
                    + md.qualifiedName());
        }
        String srcVar = cond.parameters().get(0).name();
        List<SetNode> newBody = new ArrayList<>();
        for (SetNode b : cond.body()) {
            newBody.add(renameSourceReads(b, srcVar, groupedNames, propName, md));
        }
        List<SetNode> ps = new ArrayList<>(nav.parameters());
        ps.set(3, new SetNode.Lambda(cond.parameters(), newBody));
        return nav.withParameters(ps);
    }

    private static SetNode renameSourceReads(SetNode v,
            String srcVar, Map<String, String> groupedNames, String propName,
            ResolvedMapping md) {
        if (v instanceof SetNode.Read ap
                && ap.receiver() instanceof SetNode.Row rv
                && rv.name().equals(srcVar)) {
            String renamed = groupedNames.get(ap.property());
            if (renamed == null) {
                throw new NotImplementedException("~groupBy Join PM '"
                        + propName + "' joins on column '" + ap.property()
                        + "', which is not a ~groupBy key — a grouped set"
                        + " cannot be navigated on a non-key; mapping="
                        + md.qualifiedName());
            }
            return new SetNode.Read(rv, renamed);
        }
        return switch (v) {
            case SetNode.Call af -> af.withParameters(af.parameters().stream().map(x -> renameSourceReads(
                            x, srcVar, groupedNames, propName, md)).toList());
            case SetNode.Read ap2 -> new SetNode.Read(
                    renameSourceReads(ap2.receiver(), srcVar, groupedNames,
                            propName, md), ap2.property());
            default -> v.mapChildren(x -> renameSourceReads(x, srcVar,
                    groupedNames, propName, md));
        };
    }

    /** {@code source} grouped by the set's keys, with a column for each aggregate. {@code unwritten} is told of a line
     *  lite cannot write over a group, whose property has no column. */
    static SetNode applyGroupBy(SetNode source,
                                                  ClassMapping.Relational rcm,
                                                  SetNode.Row rowBind, String mainTable,
                                                  Pipeline p, ResolvedMapping md,
                                                  BiConsumer<PropertyMapping, NotImplementedException> unwritten) {
        Map<String, SetNode> scope = new LinkedHashMap<>();
        scope.put(mainTable, rowBind);
        MappingNormalizer.seedAliasScope(scope, p, rowBind, mainTable);

        List<RelationalOperation> keyOps = rcm.groupBy();
        Columns columns = columnsOf(rcm);
        p.groupedColumns.putAll(columns.read());
        // A JOIN PM (class-typed navigation) is not part of the grouped ROW: the engine navigates a grouped set
        // through the join machinery, never the grouped projection.
        List<PropertyMapping> aggPms = new ArrayList<>();
        for (PropertyMapping pm : rcm.propertyMappings()) {
            if (isAggregatePm(pm)) {
                aggPms.add(pm);
            } else if (!(pm instanceof PropertyMapping.Join) && pmAsRelationalOp(pm) == null) {
                unwritten.accept(pm, new NotImplementedException(
                        CatalogFeature.GROUP_BY, "PropertyMapping '" + pm.getClass().getSimpleName()
                      + "' for property '" + pm.propertyName()
                      + "' is not supported under ~groupBy (only a column, an expression, a join's column, an "
                      + "enumeration of one, and an aggregate are). Mapping=" + md.qualifiedName()));
            }
        }
        // Build key ColSpecs.
        List<SetNode.Col> keyCols = new ArrayList<>(keyOps.size());
        for (int i = 0; i < keyOps.size(); i++) {
            SetNode keyValue = RelOpTranslator.translate(keyOps.get(i), scope, null,
                    rowBind, p.view());
            keyCols.add(new SetNode.Col(columns.keys().get(i),
                    new SetNode.Lambda(List.of(rowBind), List.of(keyValue)), null));
        }
        // Build aggregate ColSpecs with fn1 (selector) + fn2 (aggregate).
        List<SetNode.Col> aggCols = new ArrayList<>(aggPms.size());
        for (PropertyMapping pm : aggPms) {
            try {
                aggCols.add(aggregate(pm.propertyName(), (RelationalOperation.FunctionCall)
                        Objects.requireNonNull(pmAsRelationalOp(pm)), scope, rowBind, p.view(), false));
            } catch (NotImplementedException gap) {
                unwritten.accept(pm, gap);
            }
        }
        // the mapped TABLE's rows are grouped by key EXPRESSIONS: the
        // internal-desugar identity (Pure.Lite.GROUP_BY_COMPUTED_KEYS —
        // upstream's relation groupBy takes bare column names; batch 5 leg 5d)
        return SetNodes.exact(Pure.Lite.GROUP_BY_COMPUTED_KEYS, List.of(source,
                new SetNode.Cols(keyCols), new SetNode.Cols(aggCols)));
    }

    /** The aggregate column {@code name}: the value of each row that {@code call} reduces, and the reduction, which the
     *  dynafunction's pure passthrough makes. A {@code distinct} the call takes is of the group's values, no row's;
     *  what it takes besides is the same for every row. {@code one}: the column is declared {@code [1]}. */
    private static SetNode.Col aggregate(String name, RelationalOperation.FunctionCall call,
            Map<String, SetNode> scope, SetNode.Row row, RelOpTranslator.PipelineView pipeline, boolean one) {
        RelationalOperation of = call.args().get(0);
        boolean distinct = of instanceof RelationalOperation.FunctionCall inner && isDistinct(inner);
        if (distinct) {
            of = ((RelationalOperation.FunctionCall) of).args().get(0);
        }
        if (isDistinct(call) || aggregates(of)) {
            throw new NotImplementedException(CatalogFeature.GROUP_BY, "column '" + name + "' "
                    + (isDistinct(call) ? "is the distinct values of a group, which no function reduces to one"
                            : "aggregates an aggregate") + ": not supported yet");
        }
        SetNode.Row vals = new SetNode.Row("vals");
        List<SetNode> taken = new ArrayList<>(call.args().size());
        taken.add(distinct ? SetNodes.platform("distinct", List.of(vals)) : vals);
        for (RelationalOperation besides : call.args().subList(1, call.args().size())) {
            if (readsARow(besides)) {
                throw new NotImplementedException(CatalogFeature.GROUP_BY, "column '" + name + "' aggregates two"
                        + " columns together ('" + call.name() + "'): not supported yet");
            }
            taken.add(RelOpTranslator.translate(besides, scope, null, row, pipeline));
        }
        SetNode reduced = SetNodes.platform(RelOpTranslator.dynaFnName(call), taken);
        return new SetNode.Col(name,
                new SetNode.Lambda(List.of(row), List.of(RelOpTranslator.translate(of, scope, null, row, pipeline))),
                new SetNode.Lambda(List.of(vals), List.of(one ? new SetNode.Trusted(reduced) : reduced)));
    }

    private static boolean isDistinct(RelationalOperation.FunctionCall call) {
        return call.args().size() == 1 && RelOpTranslator.dyna(call) == DynaFn.DISTINCT;
    }

    private static boolean readsARow(RelationalOperation op) {
        for (RelationalOperation part : op.descendants()) {
            if (part instanceof RelationalOperation.ColumnRef || part instanceof RelationalOperation.JoinNavigation) {
                return true;
            }
        }
        return false;
    }

    /** Whether each row of a view is of a group of its table's rows: it has keys, or a column aggregates without. */
    static boolean groups(DatabaseDefinition.ViewDefinition view) {
        if (!view.groupByColumns().isEmpty()) {
            return true;
        }
        for (DatabaseDefinition.ViewDefinition.ViewColumnMapping column : view.columnMappings()) {
            if (!(column.expression() instanceof RelationalOperation.ColumnRef) && aggregates(column.expression())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The rows of a view that {@link #groups}, of {@code source}'s: by the view's keys, or all as one group. A key and
     * a reduction are columns of the grouped relation. A column worked out from them, {@code plus(max(T.X), 1)}, is
     * projected over it, as SQL computes it from the group. A column that reads a row's value and no aggregate, in a
     * view with keys, is any row's of the group, as H2 1.x answers it. {@code ones}: the columns declared {@code [1]}.
     */
    static SetNode viewRows(SetNode source, DatabaseDefinition.ViewDefinition view, String viewName,
            Map<String, SetNode> scope, SetNode.Row row, Set<String> ones, RelOpTranslator.PipelineView pipeline) {
        List<DatabaseDefinition.ViewDefinition.ViewColumnMapping> columns = view.columnMappings();
        List<RelationalOperation> keys = view.groupByColumns();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (DatabaseDefinition.ViewDefinition.ViewColumnMapping column : columns) {
            names.add(column.name());
        }
        String[] keyNames = new String[keys.size()];
        boolean[] over = new boolean[columns.size()];
        boolean projected = false;
        List<SetNode.Col> keyCols = new ArrayList<>();
        List<SetNode.Col> aggCols = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            String name = columns.get(i).name();
            RelationalOperation op = columns.get(i).expression();
            if (op instanceof RelationalOperation.FunctionCall call
                    && (reducesRows(call) || !keys.isEmpty() && isGroupReducer(call) && !aggregates(call))) {
                aggCols.add(aggregate(name, call, scope, row, pipeline, ones.contains(name)));
                continue;
            }
            int key = 0;
            while (key < keyNames.length && !(keyNames[key] == null && groupByOpsMatch(op, keys.get(key)))) {
                key++;
            }
            if (key == keyNames.length && (keys.isEmpty() || aggregates(op))) {
                over[i] = true;
                projected = true;
                continue;
            }
            SetNode value = RelOpTranslator.value(op, scope, null, row, pipeline);
            if (key < keyNames.length) {
                keyNames[key] = name;
                keyCols.add(new SetNode.Col(name, new SetNode.Lambda(List.of(row),
                        List.of(ViewRelation.declaredOne(ones, name, value))), null));
            } else if (value instanceof SetNode.Many none && none.values().isEmpty()) {
                // absent in every row: one more key that parts no group
                keyCols.add(new SetNode.Col(name, new SetNode.Lambda(List.of(row), List.of(value)), null));
            } else {
                SetNode.Row vals = new SetNode.Row("vals");
                aggCols.add(new SetNode.Col(name, new SetNode.Lambda(List.of(row), List.of(value)),
                        new SetNode.Lambda(List.of(vals), List.of(ViewRelation.declaredOne(ones, name,
                                SetNodes.platform("first", List.of(vals)))))));
            }
        }
        for (int i = 0; i < keyNames.length; i++) {
            if (keyNames[i] == null) {
                // a key the view does not show: the grouping stays exact, and rows that differ in it alone are the
                // view's own, which its ~distinct makes one
                String name = fresh("k" + i, names);
                keyNames[i] = name;
                keyCols.add(new SetNode.Col(name, new SetNode.Lambda(List.of(row),
                        List.of(RelOpTranslator.translate(keys.get(i), scope, null, row, pipeline))), null));
                projected |= view.distinct();
            }
        }
        List<SetNode.Col> shown = new ArrayList<>();
        if (projected) {
            SetNode.Row group = new SetNode.Row("vd");
            for (int i = 0; i < columns.size(); i++) {
                String name = columns.get(i).name();
                shown.add(new SetNode.Col(name, new SetNode.Lambda(List.of(group), List.of(!over[i]
                        ? new SetNode.Read(group, name)
                        : ViewRelation.declaredOne(ones, name, RelOpTranslator.value(
                                overGroup(columns.get(i).expression(), name, viewName, keys, keyNames, call -> {
                                    String own = fresh("a" + aggCols.size(), names);
                                    aggCols.add(aggregate(own, call, scope, row, pipeline, false));
                                    return own;
                                }), Map.of(viewName, group), null, group,
                                RelOpTranslator.PipelineView.outside(false, pipeline.names()))))), null));
            }
        }
        // grouped by key EXPRESSIONS: the internal-desugar identity, as a set's rows are ({@link #applyGroupBy})
        SetNode rows = keys.isEmpty()
                ? SetNodes.platform("aggregate", List.of(source, new SetNode.Cols(aggCols)))
                : SetNodes.exact(Pure.Lite.GROUP_BY_COMPUTED_KEYS, List.of(source,
                        new SetNode.Cols(keyCols), new SetNode.Cols(aggCols)));
        return projected ? SetNodes.platform("project", List.of(rows, new SetNode.Cols(shown))) : rows;
    }

    /** {@code name}, or the first like it that none of {@code taken} is, compared as a database does: {@code A1} and
     *  {@code a1} are one name. */
    private static String fresh(String name, Set<String> taken) {
        String own = name;
        while (!taken.add(own)) {
            own += "_";
        }
        return own;
    }

    /** {@code op} over the rows of a group: each part the group has a value of, a key or a reduction, is the column of
     *  the grouped relation that holds it. */
    private static RelationalOperation overGroup(RelationalOperation op, String column, String view,
            List<RelationalOperation> keys, String[] keyNames,
            java.util.function.Function<RelationalOperation.FunctionCall, String> reduction) {
        for (int i = 0; i < keyNames.length; i++) {
            if (groupByOpsMatch(op, keys.get(i))) {
                return new RelationalOperation.ColumnRef(null, view, keyNames[i]);
            }
        }
        if (op instanceof RelationalOperation.FunctionCall call && reducesRows(call)) {
            return new RelationalOperation.ColumnRef(null, view, reduction.apply(call));
        }
        if (op instanceof RelationalOperation.ColumnRef || op instanceof RelationalOperation.JoinNavigation) {
            throw new NotImplementedException(CatalogFeature.GROUP_BY, "column '" + column + "' of view '" + view
                    + "' reads a row's value where the view's rows are groups: it is neither aggregated nor one of the"
                    + " view's ~groupBy columns, so a group has no one value of it");
        }
        return op.mapChildren(x -> overGroup(x, column, view, keys, keyNames, reduction));
    }

    /**
     * Is this mapping/view column expression a REDUCTION of the group — a
     * one-argument call of an engine dynafunction that passes through to a
     * pure function consuming a COLLECTION ({@code sum(Number[*])},
     * {@code count(Any[*])}, {@code average}, {@code min}/{@code max},
     * {@code first} …)? The engine itself decides nothing here (it emits the
     * SQL verbatim and the database aggregates); this platform's {@code ~groupBy}
     * decomposition needs the fact, and reads it from the two registries — the
     * dynafunction registry for the name, the catalog for the shape — instead of
     * a hand list (the 2026-09-11 audit found that list carrying {@code avg} and
     * {@code stdDev}, neither an engine dynafunction).
     */
    static boolean isGroupReducer(RelationalOperation.FunctionCall fc) {
        return fc.args().size() == 1 && DynaFn.of(fc.name()).filter(GroupBySynthesis::takesACollection).isPresent();
    }

    /** What the engine writes over one row's values, though the Pure function of the name takes a collection. */
    private static final Set<DynaFn> OF_ONE_ROW = Set.of(DynaFn.AND, DynaFn.CAST, DynaFn.CONTAINS, DynaFn.EQUAL,
            DynaFn.EXISTS, DynaFn.GREATEST, DynaFn.HASH_CODE, DynaFn.IS_EMPTY, DynaFn.IS_NOT_EMPTY, DynaFn.LEAST,
            DynaFn.MINUS, DynaFn.OR, DynaFn.PLUS, DynaFn.TIMES, DynaFn.TO_ONE, DynaFn.TO_VARIANT);

    /**
     * Whether {@code op} holds, at any depth, a call the database reduces rows by ({@code sum(T.X)},
     * {@code joinStrings(T.X, ',')}): its value is then no one row's, in a view with a {@code ~groupBy} or without.
     */
    static boolean aggregates(RelationalOperation op) {
        for (RelationalOperation part : op.descendants()) {
            if (part instanceof RelationalOperation.FunctionCall call && reducesRows(call)) {
                return true;
            }
        }
        return false;
    }

    /** {@code max} of one value is the group's, of two the greater of a row's; of a written array, that array's. */
    private static boolean reducesRows(RelationalOperation.FunctionCall call) {
        List<RelationalOperation> args = call.args();
        if (!args.isEmpty() && args.get(0) instanceof RelationalOperation.ArrayLiteral) {
            return false;
        }
        return DynaFn.of(call.name()).filter(fn -> takesACollection(fn) && !OF_ONE_ROW.contains(fn)
                && !(args.size() > 1 && (fn == DynaFn.MAX || fn == DynaFn.MIN))).isPresent();
    }

    private static boolean takesACollection(DynaFn fn) {
        if (fn.resolution() != DynaFn.Resolution.PURE) {
            return false;
        }
        for (String fqn : fn.fqns()) {
            for (var native_ : Pure.nativeFunctionsAt(fqn)) {
                if (!native_.parameters().isEmpty()
                        && isCollection(native_.parameters().get(0).multiplicity())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isCollection(com.legend.protocol.Multiplicity m) {
        return !(m instanceof com.legend.protocol.Multiplicity.Concrete c)
                || c.upperBound() == null || c.upperBound() > 1;
    }


    static boolean isAggregatePm(PropertyMapping pm) {
        return pmAsRelationalOp(pm) instanceof RelationalOperation.FunctionCall fc && isGroupReducer(fc);
    }

    static @com.legend.base.Nullable RelationalOperation pmAsRelationalOp(PropertyMapping pm) {
        if (pm instanceof PropertyMapping.Column col) {
            return new RelationalOperation.ColumnRef(col.database(), col.table(), col.column());
        }
        if (pm instanceof PropertyMapping.Expression expr) {
            return expr.expression();
        }
        // an enumeration's line is its code here: a group is of a code, decoded above the grouping
        if (pm instanceof PropertyMapping.EnumeratedColumn col) {
            return new RelationalOperation.ColumnRef(col.database(), col.table(), col.column());
        }
        if (pm instanceof PropertyMapping.EnumeratedExpression expr) {
            return expr.expression();
        }
        if (pm instanceof PropertyMapping.JoinTerminalColumn jtc) {
            return new RelationalOperation.JoinNavigation(jtc.database(),
                    jtc.joins(), jtc.terminalColumn());
        }
        return null;
    }

    /**
     * Structural equality MODULO the database qualifier: a PM rewritten
     * through a view carries the mapping's db FQN while the view's own
     * ~groupBy keys parse unqualified — same table+column IS the same key.
     */
    static boolean groupByOpsMatch(RelationalOperation a, RelationalOperation b) {
        if (a instanceof RelationalOperation.ColumnRef ca
                && b instanceof RelationalOperation.ColumnRef cb) {
            // The qualifier is ignored only when ONE side lacks it (the
            // view-rewrite stamps the mapping's db onto PMs while view keys
            // parse unqualified); two EXPLICIT different dbs never match
            // (same-named tables across included dbs; audit).
            boolean dbOk = ca.databaseName() == null || cb.databaseName() == null
                    || ca.databaseName().equals(cb.databaseName());
            return dbOk && Objects.equals(ca.table(), cb.table())
                    && Objects.equals(ca.column(), cb.column());
        }
        return Objects.equals(a, b);
    }

    static @com.legend.base.Nullable String keyBaseName(RelationalOperation op) {
        if (op instanceof RelationalOperation.ColumnRef cr) return cr.column();
        if (op instanceof RelationalOperation.TargetColumnRef tr) return tr.column();
        return null;
    }
}
