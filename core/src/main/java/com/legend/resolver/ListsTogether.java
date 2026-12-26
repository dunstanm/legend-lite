// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.base.Nullable;
import com.legend.builtin.Pure;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedAggCol;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedConcatenate;
import com.legend.compiler.spec.typed.TypedDrop;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedFrom;
import com.legend.compiler.spec.typed.TypedFuncCol;
import com.legend.compiler.spec.typed.TypedGetAll;
import com.legend.compiler.spec.typed.TypedGraphFetch;
import com.legend.compiler.spec.typed.TypedGraphTree;
import com.legend.compiler.spec.typed.TypedGroupBy;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedLimit;
import com.legend.compiler.spec.typed.TypedMap;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedProject;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSelect;
import com.legend.compiler.spec.typed.TypedSerialize;
import com.legend.compiler.spec.typed.TypedSerializeGraph;
import com.legend.compiler.spec.typed.TypedSlice;
import com.legend.compiler.spec.typed.TypedSort;
import com.legend.compiler.spec.typed.TypedSortBy;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.CatalogFeature;
import com.legend.error.NotImplementedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * A query over several lists of objects put together: two that the query joins into one itself, or the sets of a union
 * one of which is mapped in Pure. Each list answers it, and the answers are put together, the first list's and then the
 * next one's. A sort, a cut or a group is of all the objects: what it reads of one is a column of each list's answer
 * beside what the query asks, and it is done over the rows.
 */
final class ListsTogether {

    static final String CONCATENATE = "meta::pure::functions::collection::concatenate";

    /** The column that holds an object as its graph writes it. */
    private static final String OBJECT = "result";

    private final ClassSources sources;
    private final BiFunction<StoreResolver.Context, String, String> dispatch;
    private final BiFunction<TypedFrom, StoreResolver.Context, StoreResolver.Context> fromContext;
    private final Predicate<TypedSpec> anchored;
    private final BiFunction<TypedSpec, StoreResolver.Context, TypedSpec> resolve;
    private final IntSupplier fresh;

    ListsTogether(ClassSources sources, BiFunction<StoreResolver.Context, String, String> dispatch,
            BiFunction<TypedFrom, StoreResolver.Context, StoreResolver.Context> fromContext,
            Predicate<TypedSpec> anchored, BiFunction<TypedSpec, StoreResolver.Context, TypedSpec> resolve,
            IntSupplier fresh) {
        this.sources = sources;
        this.dispatch = dispatch;
        this.fromContext = fromContext;
        this.anchored = anchored;
        this.resolve = resolve;
        this.fresh = fresh;
    }

    /** {@code lists} of objects, each with what is done to every one of its own, and what is done to all of them, from
     *  the first sort or cut on. */
    private record Together(List<TypedSpec> lists, TypedConcatenate.Of of, List<TypedSpec> onAll) {}

    /** {@code n}'s answer, a query over several lists put together, or those objects; null where it is neither. */
    @Nullable TypedSpec of(TypedSpec n, StoreResolver.Context context) {
        boolean objects = objects(n);
        if (!objects && n.children().isEmpty()) {
            return null;
        }
        TypedSpec list = objects ? n : n instanceof TypedSerialize s ? StoreResolver.serializedChain(s)
                : n.children().get(0);
        Together t = together(list, RoutingContext.spineContext(n, context, fromContext));
        if (t == null) {
            requireNoneElsewhere(n);
            return null;
        }
        if (objects) {
            return wholeObjects(n, t, context);
        }
        return switch (n) {
            case TypedMap m -> values(m, m.mapper(), t, context);
            case TypedPropertyAccess pa when objects(list) -> values(pa, ofOne(pa), t, context);
            case TypedProject p when objects(list) -> project(p, t, context);
            case TypedGroupBy g when objects(list) -> groupBy(g, t, context);
            case TypedSerialize s when objects(list) -> graph(s, t, context);
            case TypedNativeCall c when objects(list) -> asked(c, t, context);
            default -> null;
        };
    }

    private static boolean objects(TypedSpec n) {
        return n instanceof TypedMap m ? Anchors.givesObjects(m)
                : Type.asClassType(n.info().type()) instanceof Type.ClassType;
    }

    /** Refuses {@code n}, which reads a list at another place, of two lists put together: what they resolve to is the
     *  text of their objects, and no list. */
    private static void requireNoneElsewhere(TypedSpec n) {
        if ((n instanceof TypedNativeCall || n instanceof com.legend.compiler.spec.typed.TypedRelationOp)
                && n.children().stream().skip(1).anyMatch(k -> objects(k) && k instanceof TypedNativeCall c
                        && twoLists(c))) {
            throw refused(n instanceof TypedNativeCall c ? "'" + c.callee().qualifiedName() + "'"
                    : n.getClass().getSimpleName());
        }
    }

    /** Whether {@code c} puts two lists together. */
    static boolean twoLists(TypedNativeCall c) {
        return c.args().size() == 2 && CONCATENATE.equals(c.callee().qualifiedName());
    }

    // ---- the lists -------------------------------------------------------

    /** The lists {@code list} is of, and what is done to them; null where it is one. */
    private @Nullable Together together(TypedSpec list, StoreResolver.Context spine) {
        List<TypedSpec> done = new ArrayList<>();
        TypedSpec at = list;
        List<TypedSpec> lists = lists(at, spine);
        while (lists == null) {
            TypedSpec from = at instanceof TypedFrom f ? f.source() : !objects(at) ? null
                    : at instanceof TypedNativeCall c && Anchors.isDeactivate(c) ? c.args().get(0)
                    : Questions.stepFrom(at);
            if (from == null) {
                return null;
            }
            done.add(at);
            at = from;
            lists = lists(at, spine);
        }
        TypedConcatenate.Of of = at instanceof TypedGetAll ? TypedConcatenate.Of.SETS
                : TypedConcatenate.Of.COLLECTIONS;
        List<TypedSpec> each = new ArrayList<>(lists);
        List<TypedSpec> onAll = new ArrayList<>();
        Collections.reverse(done);
        for (TypedSpec op : done) {
            if (ofEach(op, onAll, of)) {
                each.replaceAll(l -> on(op, l));
            } else {
                onAll.add(op);
            }
        }
        return new Together(each, of, onAll);
    }

    /** Whether {@code op}, done after {@code onAll}, is each list's own to do. */
    private static boolean ofEach(TypedSpec op, List<TypedSpec> onAll, TypedConcatenate.Of of) {
        boolean sortedAtMost = onAll.stream().allMatch(s -> ClassSorts.classSortOf(s) != null || s instanceof TypedSortBy);
        return switch (op) {
            case TypedFrom f -> true;
            case TypedNativeCall c when Anchors.isDeactivate(c) || StoreResolver.isClassToOne(c) -> true;
            // a sort leaves every object, and two sets hold none of each other's
            case TypedNativeCall c when Pipelines.isClassDistinct(c) ->
                    sortedAtMost && of == TypedConcatenate.Of.SETS;
            case TypedFilter f -> sortedAtMost;
            case TypedCast c -> sortedAtMost;
            case TypedMap m -> onAll.isEmpty();
            default -> onAll.isEmpty() && Questions.isRead(op);
        };
    }

    private @Nullable List<TypedSpec> lists(TypedSpec n, StoreResolver.Context spine) {
        if (n instanceof TypedNativeCall c && twoLists(c) && c.args().stream().allMatch(anchored)) {
            return c.args();
        }
        String mapping = n instanceof TypedGetAll g && g.setId() == null ? SourceQueries.mappingOf(g, dispatch, spine)
                : null;
        List<String> sets = mapping == null ? null : sources.setsOfUnionWithPure(mapping, ((TypedGetAll) n).classFqn());
        return sets == null ? null : sets.stream().<TypedSpec>map(((TypedGetAll) n)::ofSet).toList();
    }

    /** {@code n}, which reads a list, reading {@code list}. */
    private static TypedSpec on(TypedSpec n, TypedSpec list) {
        List<TypedSpec> parts = new ArrayList<>(n.children());
        parts.set(0, parts.get(0) instanceof TypedGraphFetch f ? on(f, list) : list);
        return n.withChildren(parts);
    }

    /** What {@code answer} gives of each list, put together. */
    private static TypedSpec each(Together t, ExprType info, UnaryOperator<TypedSpec> answer) {
        return t.lists().stream().map(answer).reduce((a, b) -> new TypedConcatenate(a, b, t.of(), info)).orElseThrow();
    }

    // ---- what is asked of them -------------------------------------------

    private TypedSpec project(TypedProject p, Together t, StoreResolver.Context context) {
        if (t.onAll().isEmpty()) {
            return each(t, p.info(), l -> resolve.apply(on(p, l), context));
        }
        OnRows on = onRows(t, p);
        List<TypedFuncCol> columns = new ArrayList<>(p.columns());
        columns.addAll(on.beside());
        List<Type.Column> row = new ArrayList<>(Type.requireRelationSchema(p.info().type()).columns());
        on.beside().forEach(k -> row.add(column(k)));
        ExprType info = rows(row);
        TypedSpec rows = on.done(each(t, info, l -> resolve.apply(new TypedProject(l, columns, info), context)));
        return new TypedSelect(rows, p.columns().stream().map(TypedFuncCol::name).toList(), p.info());
    }

    /** {@code n}, the value {@code of} gives of each object. */
    private TypedSpec values(TypedSpec n, TypedLambda of, Together t, StoreResolver.Context context) {
        if (!t.onAll().isEmpty()) {
            return project(ScalarValueReads.scalarMapAsProject(n.children().get(0), of, n.info().multiplicity()), t,
                    context);
        }
        return t.lists().stream().map(l -> resolve.apply(on(n, l), context)).reduce((a, b) -> new TypedConcatenate(a, b,
                t.of(), Type.isRelation(a.info().type()) && Type.isRelation(b.info().type())
                        ? TypedConcatenate.unionInfo(a, b, n.info().multiplicity()) : n.info())).orElseThrow();
    }

    /** {@code read}, a property of each of its objects, as a function of one. */
    private TypedLambda ofOne(TypedPropertyAccess read) {
        Type.ClassType of = (Type.ClassType) Objects.requireNonNull(Type.asClassType(read.source().info().type()));
        ExprType value = sources.ctx().findProperty(of.fqn(), read.property())
                .map(p -> new ExprType(read.info().type(), p.multiplicity())).orElse(read.info());
        TypedVariable x = variable(of);
        return over(x, new TypedPropertyAccess(x, read.property(), value));
    }

    private TypedSpec groupBy(TypedGroupBy g, Together t, StoreResolver.Context context) {
        List<TypedFuncCol> read = new ArrayList<>();
        g.keys().forEach(k -> beside(read, k.fn().orElseThrow()));
        for (TypedAggCol a : g.aggs()) {
            beside(read, isTheObject(a.map()) ? counted(a) : a.map());
            a.order().forEach(o -> beside(read, o.key()));
        }
        ExprType info = rows(read.stream().map(ListsTogether::column).toList());
        TypedSpec rows = project(new TypedProject(t.lists().get(0), read, info), t, context);
        var at = read.iterator();
        java.util.function.Supplier<TypedLambda> next = () -> reading(rows, at.next().name());
        List<TypedGroupBy.GroupKey> keys = g.keys().stream()
                .map(k -> new TypedGroupBy.GroupKey(k.column(), Optional.of(next.get()))).toList();
        List<TypedAggCol> aggs = new ArrayList<>();
        for (TypedAggCol a : g.aggs()) {
            TypedLambda of = next.get();
            aggs.add(new TypedAggCol(a.name(), of, a.reduce(), a.order().stream().map(o ->
                    new TypedAggCol.AggOrder(next.get(), o.ascending(), o.nullOrder())).toList()));
        }
        return new TypedGroupBy(rows, keys, aggs, g.info());
    }

    private static boolean isTheObject(TypedLambda l) {
        return l.body().get(l.body().size() - 1) instanceof TypedVariable v && l.parameters().contains(v.name());
    }

    /** What {@code a}, which groups the objects themselves, counts them by. */
    private TypedLambda counted(TypedAggCol a) {
        if (!(a.reduce().body().get(a.reduce().body().size() - 1) instanceof TypedNativeCall c && counts(c)
                && c.args().get(0) instanceof TypedVariable)) {
            throw refused("a group of whole objects that '" + a.name() + "' does more than count");
        }
        return new TypedLambda(a.map().parameters(), List.of(number(1)), ExprType.one(new Type.FunctionType(
                a.map().functionType().params(), new Type.Param(Type.Primitive.INTEGER, Multiplicity.Bounded.ONE))));
    }

    private static boolean counts(TypedNativeCall c) {
        return c.args().size() == 1 && (Pure.AT_COLLECTION_SIZE.contains(c.callee().id())
                || Pure.AT_COLLECTION_COUNT.contains(c.callee().id()));
    }

    /** How many the objects are, or whether there are any: of the rows they are. */
    private @Nullable TypedSpec asked(TypedNativeCall c, Together t, StoreResolver.Context context) {
        TypedNativeCall ofRows = counts(c) ? Pipelines.classExtentCount(c, sources.ctx())
                : Pipelines.classEmptinessRewrite(c, l -> true);
        if (ofRows != c) {
            return ofRows.mapChildren(k -> resolve.apply(k, context));
        }
        if (t.of() == TypedConcatenate.Of.SETS) {
            return null;
        }
        throw refused("'" + c.callee().qualifiedName() + "'");
    }

    // ---- objects as they are written ---------------------------------------

    private TypedSpec wholeObjects(TypedSpec n, Together t, StoreResolver.Context context) {
        if (!t.onAll().isEmpty()) {
            throw refused("the objects themselves, sorted or cut and with no tree");
        }
        return inTurn(t.lists().stream().map(l -> resolve.apply(l, context)).toList(), t, n.info());
    }

    private TypedSpec graph(TypedSerialize s, Together t, StoreResolver.Context context) {
        if (t.onAll().isEmpty()) {
            return inTurn(t.lists().stream().map(l -> resolve.apply(on(s, l), context)).toList(), t, s.info());
        }
        OnRows on = onRows(t, s);
        List<TypedGraphTree> tree = new ArrayList<>(s.tree());
        on.beside().forEach(k -> tree.add(TypedGraphTree.of(k.name(), k.fn(), null, List.of())));
        TypedSerialize shown = s.source() instanceof TypedGraphFetch f ? new TypedSerialize(new TypedGraphFetch(
                f.source(), tree, f.info(), f.checked(), f.as(), f.rules()), tree, s.config(), s.info(),
                s.readThroughExecuteValues()) : new TypedSerialize(s.source(), tree, s.config(), s.info(),
                s.readThroughExecuteValues());
        List<TypedSerializeGraph> graphs = t.lists().stream().map(l -> (TypedSerializeGraph)
                resolve.apply(on(shown, l), context)).flatMap(g -> g.writers().stream()).toList();
        List<Type.Column> row = new ArrayList<>(List.of(new Type.Column(OBJECT,
                new Type.ClassType(PlatformTypes.VARIANT), Multiplicity.Bounded.ONE)));
        on.beside().forEach(k -> row.add(column(k)));
        ExprType info = rows(row);
        TypedSpec rows = on.done(graphs.stream().map(g -> objectRows(g, on.beside(), info)).reduce((a, b) ->
                new TypedConcatenate(a, b, t.of(), info)).orElseThrow());
        TypedLambda object = reading(rows, OBJECT);
        TypedSerializeGraph first = graphs.get(0);
        TypedSerializeGraph out = new TypedSerializeGraph(rows, object.parameters().get(0), List.of(
                new TypedFuncCol("value", object)), List.of(), true, true, first.classFqn(), first.info());
        return s.readThroughExecuteValues() ? out.readThroughExecute() : out;
    }

    /** {@code graphs}' objects, the first's and then the next one's. */
    private static TypedSpec inTurn(List<TypedSpec> graphs, Together t, ExprType info) {
        return graphs.stream().reduce((a, b) -> a instanceof TypedSerializeGraph first
                && b instanceof TypedSerializeGraph next && Objects.equals(first.classFqn(), next.classFqn())
                ? TypedSerializeGraph.inTurn(first, next) : new TypedConcatenate(a, b, t.of(), info)).orElseThrow();
    }

    /** The objects {@code g} writes, a row each, and what of its nodes is {@code beside} them. */
    private TypedSpec objectRows(TypedSerializeGraph g, List<TypedFuncCol> beside, ExprType info) {
        List<String> names = beside.stream().map(TypedFuncCol::name).toList();
        List<TypedFuncCol> shown = g.leaves().stream().filter(l -> names.contains(l.name())).toList();
        if (shown.size() != names.size()) {
            throw refused("a sort or a cut of lists one of which is sorted or cut itself");
        }
        TypedVariable row = new TypedVariable(g.rowVar(), ExprType.one(Type.requireRelationSchema(
                g.source().info().type())));
        List<TypedFuncCol> columns = new ArrayList<>(List.of(new TypedFuncCol(OBJECT, over(row, g.ofItsRow(row,
                g.leaves().stream().filter(l -> !names.contains(l.name())).toList())))));
        columns.addAll(shown);
        return new TypedProject(g.source(), columns, info);
    }

    // ---- what is done to all of them ---------------------------------------

    /** What is done to the rows, the first of it first, and the values it reads, a column each beside what is asked. */
    private record OnRows(List<TypedFuncCol> beside, List<UnaryOperator<TypedSpec>> steps) {
        TypedSpec done(TypedSpec rows) {
            TypedSpec out = rows;
            for (UnaryOperator<TypedSpec> step : steps) {
                out = step.apply(out);
            }
            return out;
        }
    }

    /** What {@code t} does to all its objects, for {@code top}, which reads them after that. */
    private OnRows onRows(Together t, TypedSpec top) {
        List<TypedSpec> ops = t.onAll().stream().map(op -> op instanceof TypedNativeCall c
                ? Objects.requireNonNullElse(ClassSorts.ofRows(c), c) : op).toList();
        int cut = 0;
        while (cut < ops.size() && !FlattenOps.cuts(ops.get(cut))) {
            cut++;
        }
        if (cut < ops.size() && FlattenOps.readLists(ops.subList(cut + 1, ops.size()), top)) {
            throw refused("a list of the objects a cut leaves");
        }
        OnRows out = new OnRows(new ArrayList<>(), new ArrayList<>());
        for (int i = 0; i < ops.size(); i++) {
            TypedSpec asWritten = t.onAll().get(i);
            out.steps().add(switch (ops.get(i)) {
                case TypedSortBy s -> {
                    String by = beside(out.beside(), s.key());
                    yield r -> new TypedSort(r, List.of(new TypedSort.TypedSortKey(by, s.ascending(), null)), r.info());
                }
                case TypedFilter f -> {
                    String kept = beside(out.beside(), f.predicate());
                    yield r -> new TypedFilter(r, reading(r, kept), r.info(), TypedFilter.Stamp.NONE);
                }
                case TypedLimit l -> r -> new TypedLimit(r, l.count(), r.info());
                case TypedDrop d -> r -> new TypedDrop(r, d.count(), r.info());
                case TypedSlice s -> r -> new TypedSlice(r, s.start(), s.stop(), r.info(), s.function());
                default -> throw refused(asWritten instanceof TypedNativeCall c
                        ? "'" + c.callee().qualifiedName() + "'" : Questions.isRead(asWritten)
                        ? "the objects that '" + Questions.propertyOf(asWritten) + "' leads to from sorted or cut ones"
                        : asWritten.getClass().getSimpleName());
            });
        }
        return out;
    }

    /** The name of the column of {@code columns} that {@code value} is now. */
    private String beside(List<TypedFuncCol> columns, TypedLambda value) {
        String name = "_k" + fresh.getAsInt();
        columns.add(new TypedFuncCol(name, value));
        return name;
    }

    private static NotImplementedException refused(String what) {
        return new NotImplementedException(CatalogFeature.SEVERAL_SETS, "a query over several lists of objects put"
                + " together reads " + what + ", which is not supported yet");
    }

    // ---- typed nodes ---------------------------------------------------------

    private static Type.Column column(TypedFuncCol c) {
        Type.Param value = c.fn().functionType().result();
        return new Type.Column(c.name(), value.type(), value.multiplicity().isMany() ? Multiplicity.Bounded.ZERO_ONE
                : value.multiplicity());
    }

    private static ExprType rows(List<Type.Column> columns) {
        return ExprType.one(Type.relation(new Type.RelationType(columns)));
    }

    private static TypedCInteger number(long n) {
        return new TypedCInteger(n, ExprType.one(Type.Primitive.INTEGER));
    }

    private TypedVariable variable(Type type) {
        return new TypedVariable("_l" + fresh.getAsInt(), ExprType.one(type));
    }

    /** The {@code column} of one of {@code rows}. */
    private TypedLambda reading(TypedSpec rows, String column) {
        Type.RelationType row = Type.requireRelationSchema(rows.info().type());
        Type.Column c = row.columns().stream().filter(k -> k.name().equals(column)).findFirst().orElseThrow();
        TypedVariable r = variable(row);
        return over(r, new TypedPropertyAccess(r, column, new ExprType(c.type(), c.multiplicity())));
    }

    private static TypedLambda over(TypedVariable v, TypedSpec body) {
        return new TypedLambda(List.of(v.name()), List.of(body), ExprType.one(new Type.FunctionType(
                List.of(new Type.Param(v.info().type(), v.info().multiplicity())),
                new Type.Param(body.info().type(), body.info().multiplicity()))));
    }
}
