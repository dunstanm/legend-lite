package com.legend.resolver;

import com.legend.builtin.Pure;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedAggCol;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedDistinct;
import com.legend.compiler.spec.typed.TypedDrop;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedFrom;
import com.legend.compiler.spec.typed.TypedFuncCol;
import com.legend.compiler.spec.typed.TypedGetAll;
import com.legend.compiler.spec.typed.TypedGraphFetch;
import com.legend.compiler.spec.typed.TypedGraphTree;
import com.legend.compiler.spec.typed.TypedGroupBy;
import com.legend.compiler.spec.typed.TypedIf;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedLimit;
import com.legend.compiler.spec.typed.TypedMap;
import com.legend.compiler.spec.typed.TypedMilestonedAccess;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedNewInstance;
import com.legend.compiler.spec.typed.TypedNewInstanceCast;
import com.legend.compiler.spec.typed.TypedProject;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedRefusal;
import com.legend.compiler.spec.typed.TypedSerialize;
import com.legend.compiler.spec.typed.TypedSlice;
import com.legend.compiler.spec.typed.TypedSortBy;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.CatalogFeature;
import com.legend.error.MappingResolutionException;
import com.legend.error.NotImplementedException;
import com.legend.model.FunctionId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.IntSupplier;

/** A query over a class mapped in Pure, written as the same query over the class it maps from: each read of a
 *  property is the set's own transform of it, over the source. */
final class SourceQueries {

    /** What this cannot write over the source: a refusal, once a class mapped in Pure is known to be read. */
    private static final class Cannot extends RuntimeException {
        private final CatalogFeature feature;
        private final String what;

        Cannot(String what) {
            this(CatalogFeature.M2M_TRANSFORM, what);
        }

        Cannot(CatalogFeature feature, String what) {
            super(what, null, false, false);
            this.feature = feature;
            this.what = what;
        }
    }

    /** The query reads what the sets' rows answer: an association between sets, which joins them, or a property with
     *  no transform, which has no binding there. */
    private static final class AsRows extends RuntimeException {
        AsRows() {
            super(null, null, false, false);
        }
    }

    sealed interface Val permits Plain, Mapped {}

    /** A value as it is. */
    record Plain(TypedSpec n) implements Val {}

    /** Values of the class a set maps from, each seen through the set. */
    record Mapped(TypedSpec base, ClassSources.PureSet set, @com.legend.base.Nullable TypedSpec when,
            @com.legend.base.Nullable TypedSpec shown) implements Val {
        Mapped(TypedSpec base, ClassSources.PureSet set) {
            this(base, set, null, null);
        }

        /** The values as a graph fetch's child is written: with their filter. */
        TypedSpec child() {
            return shown == null ? base : shown;
        }
    }

    record Written(TypedSpec query, StoreResolver.Context context) {}

    private final ClassSources sources;
    private final IntSupplier fresh;
    private final java.util.function.Function<ClassSource, String> held;
    private final BiFunction<StoreResolver.Context, String, String> dispatch;
    private final StoreResolver.Context context;
    private StoreResolver.@com.legend.base.Nullable Context sourceContext;

    SourceQueries(ClassSources sources, IntSupplier fresh,
            java.util.function.Function<ClassSource, String> held,
            BiFunction<StoreResolver.Context, String, String> dispatch, StoreResolver.Context context) {
        this.context = context;
        this.held = held;
        this.dispatch = dispatch;
        this.sources = sources;
        this.fresh = fresh;
    }

    /** {@code n}, a terminal over an object chain, over the source of the set its root class is mapped by; null where
     *  its root class is not mapped in Pure. */
    @com.legend.base.Nullable Written of(TypedSpec n) {
        TypedGetAll root = root(n);
        if (root == null || context.isNone()) {
            return null;
        }
        try {
            Val v = eval(n, Map.of());
            // the class's whole objects are its set's own rows
            return sourceContext != null && v instanceof Plain p ? new Written(p.n(), sourceContext) : null;
        } catch (AsRows rows) {
            return null;
        } catch (Cannot why) {
            if (sourceContext == null) {
                return null;   // no class mapped in Pure is read
            }
            throw new NotImplementedException(why.feature, "a query over a class mapped in Pure, '"
                    + root.classFqn() + "', reads " + why.what + ", which is not supported yet");
        }
    }

    /** The properties of {@code classFqn} a query over it in {@code in} reads; null where no one Pure set is the
     *  class's there. */
    @com.legend.base.Nullable List<String> readable(String classFqn) {
        TypedGetAll all = new TypedGetAll(classFqn, List.of(), false, false,
                new ExprType(new Type.ClassType(classFqn), Multiplicity.Bounded.ZERO_MANY), null);
        if (!(extent(all) instanceof Mapped m)) {
            return null;
        }
        List<String> read = new ArrayList<>();
        for (String property : m.set().ctor().properties().keySet()) {
            if (reads(m, property)) {
                read.add(property);
            }
        }
        return read;
    }

    private boolean reads(Mapped m, String property) {
        try {
            read(m, property);
            return true;
        } catch (Cannot | AsRows | NotImplementedException | MappingResolutionException refused) {
            return false;
        }
    }

    /** The refusal of {@code property}, whose transform reads what {@code why} names. */
    private static NotImplementedException refused(ClassSources.PureSet set, String property, String why) {
        return refused(set, property, new Cannot(why));
    }

    private static NotImplementedException refused(ClassSources.PureSet set, String property, Cannot why) {
        return new NotImplementedException(why.feature, "property '" + property + "' of '" + set.classFqn()
                + "' is not supported: its transform in '" + set.mappingFqn() + "' reads " + why.what);
    }

    /** {@code e}, the transform of {@code property}; null where it only passes on a property its source's own set
     *  leaves out, and is as unmapped. One that computes with such a property is refused. */
    private @com.legend.base.Nullable TypedSpec mapped(ClassSources.PureSet set, String property,
            @com.legend.base.Nullable TypedSpec e) {
        if (e == null || sourceContext == null) {
            return e;
        }
        if (ClassSources.sumsWhatMayBeNone(set, e)) {
            throw new NotImplementedException(CatalogFeature.M2M_TRANSFORM_OVER_TO_MANY, "property '" + property
                    + "' of '" + set.classFqn() + "' is not supported: its transform in '" + set.mappingFqn()
                    + "' sums values of its source that may be none");
        }
        String out = sources.leftOut(set, e, sourceContext);
        if (out == null) {
            return e;
        }
        if (e instanceof TypedPropertyAccess) {
            return null;
        }
        throw refused(set, property, "'$" + set.srcVar() + "." + out + "', a property of source class '"
                + set.from().fqn() + "' its own mapping leaves out");
    }

    private static @com.legend.base.Nullable TypedGetAll root(TypedSpec n) {
        TypedSpec cur = n;
        while (true) {
            if (cur instanceof TypedGetAll g) {
                return g;
            }
            if (cur.children().isEmpty()) {
                return null;
            }
            cur = cur.children().get(0);
        }
    }

    // ---- values ----------------------------------------------------------

    private TypedSpec plain(TypedSpec n, Map<String, Val> env) {
        Val v = eval(n, env);
        if (v instanceof Plain p) {
            return p.n();
        }
        throw new Cannot("a whole object of " + ((Mapped) v).set().classFqn() + " in "
                + n.getClass().getSimpleName());
    }

    private Val eval(TypedSpec n, Map<String, Val> env) {
        return switch (n) {
            case TypedVariable v -> env.getOrDefault(v.name(), new Plain(v));
            case TypedGetAll g -> env.containsKey(SOURCE) ? new Plain(g) : extent(g);
            case TypedFrom f -> {
                if (Type.asClassType(f.info().type()) instanceof Type.ClassType) {
                    yield eval(f.source(), env);
                }
                throw new Cannot("a from() inside");
            }
            case TypedFilter f -> {
                Val s = eval(f.source(), env);
                if (s instanceof Mapped m && toOne(m.base())) {
                    Map<String, Val> in = new HashMap<>(env);
                    in.put(f.predicate().parameters().get(0), new Mapped(m.base(), m.set()));
                    yield new Mapped(m.base(), m.set(), and(m.when(), plain(f.predicate().body().get(0), in)),
                            new TypedFilter(m.child(), bound(f.predicate(), m, m.child(), env), m.child().info(),
                                    f.stamp()));
                }
                yield withBase(s, base -> filter(base, bound(f.predicate(), s, base, env), base.info(), f.stamp()));
            }
            case TypedSortBy sb -> {
                Val s = eval(sb.source(), env);
                yield withBase(s, base -> new TypedSortBy(base, bound(sb.key(), s, base, env), sb.ascending(),
                        sb.keyAlias(), base.info()));
            }
            case TypedLimit l -> withBase(eval(l.source(), env), b -> new TypedLimit(b, l.count(), at(b, l.info())));
            case TypedDrop d -> withBase(eval(d.source(), env), b -> new TypedDrop(b, d.count(), at(b, d.info())));
            case TypedSlice s -> withBase(eval(s.source(), env),
                    b -> new TypedSlice(b, s.start(), s.stop(), at(b, s.info()), s.function()));
            case TypedDistinct d -> withBase(eval(d.source(), env),
                    b -> new TypedDistinct(b, d.columns(), at(b, d.info())));
            case TypedMap m -> map(m, env);
            case TypedProject p -> {
                Val s = eval(p.source(), env);
                TypedSpec base = base(s);
                List<TypedFuncCol> cols = new ArrayList<>();
                for (TypedFuncCol c : p.columns()) {
                    cols.add(new TypedFuncCol(c.name(), bound(c.fn(), s, base, env), c.documentation()));
                }
                yield new Plain(new TypedProject(base, cols, p.info()));
            }
            case TypedGroupBy g -> {
                Val s = eval(g.source(), env);
                TypedSpec base = base(s);
                List<TypedGroupBy.GroupKey> keys = new ArrayList<>();
                for (TypedGroupBy.GroupKey k : g.keys()) {
                    keys.add(new TypedGroupBy.GroupKey(k.column(), k.fn().map(fn -> bound(fn, s, base, env))));
                }
                List<TypedAggCol> aggs = new ArrayList<>();
                for (TypedAggCol a : g.aggs()) {
                    aggs.add(new TypedAggCol(a.name(), bareOrBound(a.map(), s, base, env), a.reduce(),
                            a.order().stream().map(o -> new TypedAggCol.AggOrder(bound(o.key(), s, base, env),
                                    o.ascending(), o.nullOrder())).toList()));
                }
                yield new Plain(new TypedGroupBy(base, keys, aggs, g.info()));
            }
            case TypedSerialize sz -> {
                TypedSpec src = sz.source();
                boolean checked = false;
                if (src instanceof TypedGraphFetch gf) {
                    checked = gf.checked();
                    src = gf.source();
                }
                Val s = eval(src, env);
                if (!(s instanceof Mapped m)) {
                    throw new Cannot("a tree over a class not mapped in Pure");
                }
                List<TypedGraphTree> tree = tree(sz.tree(), m.set(), checked);
                TypedSpec out = new TypedSerialize(new TypedGraphFetch(m.base(), tree, m.base().info(), checked), tree,
                        sz.config(), sz.info(), sz.readThroughExecuteValues());
                yield new Plain(out);
            }
            case TypedPropertyAccess pa -> {
                Val s = eval(pa.source(), env);
                yield s instanceof Mapped m ? read(m, pa.property())
                        : new Plain(new TypedPropertyAccess(((Plain) s).n(), pa.property(),
                                through(((Plain) s).n(), pa.info())));
            }
            case TypedMilestonedAccess ma -> {
                Val s = eval(ma.source(), env);
                List<TypedSpec> dates = ma.dates().stream().map(d -> plain(d, env)).toList();
                if (s instanceof Mapped m) {
                    // the source's own dated property, passed on: read at the same dates
                    if (!(m.set().ctor().properties().get(ma.property()) instanceof TypedNewInstanceCast cast)
                            || !(cast.source() instanceof TypedPropertyAccess pa)
                            || !(pa.source() instanceof TypedVariable v) || !v.name().equals(m.set().srcVar())) {
                        throw new Cannot("a dated read of a property that is not the source's own, passed on");
                    }
                    yield read(m, new TypedNewInstanceCast(cast.classFqn(), new TypedMilestonedAccess(pa.source(),
                            pa.property(), dates, ma.sweep(), pa.info()), cast.info(), cast.targetSetId()));
                }
                yield new Plain(new TypedMilestonedAccess(((Plain) s).n(), ma.property(), dates, ma.sweep(),
                        ma.info()));
            }
            case TypedNewInstanceCast c -> throw new Cannot("a cast outside a transform");
            case TypedRefusal r -> throw new Cannot("a refused transform");
            case TypedIf i -> choice(i, env);
            case TypedNativeCall c -> call(c, env);
            case TypedLambda l -> new Plain(inner(l, env));
            default -> new Plain(n.mapChildren(k -> plain(k, env)));
        };
    }

    /** {@code info}, a property's, read of {@code source}: it may lack what its source may, and be as many. */
    private static ExprType through(TypedSpec source, ExprType info) {
        if (!(source.info().multiplicity() instanceof Multiplicity.Bounded s)
                || !(info.multiplicity() instanceof Multiplicity.Bounded p) || s.isToOne() && s.lower() > 0) {
            return info;
        }
        return new ExprType(info.type(), s.isToOne() && p.isToOne() ? Multiplicity.Bounded.ZERO_ONE
                : Multiplicity.Bounded.ZERO_MANY);
    }

    private static ExprType at(TypedSpec base, ExprType info) {
        return new ExprType(base.info().type(), info.multiplicity());
    }

    private static TypedSpec base(Val v) {
        return v instanceof Mapped m ? m.base() : ((Plain) v).n();
    }

    private static Val withBase(Val v, java.util.function.UnaryOperator<TypedSpec> f) {
        return v instanceof Mapped m ? new Mapped(f.apply(m.base()), m.set(), m.when(),
                m.shown() == null ? null : f.apply(m.shown())) : new Plain(f.apply(((Plain) v).n()));
    }

    /** {@code l} over an element of {@code of}, whose values are now {@code base}'s. */
    private TypedLambda bound(TypedLambda l, Val of, TypedSpec base, Map<String, Val> env) {
        return lambda(l, of, base, env, false);
    }

    private TypedLambda bareOrBound(TypedLambda l, Val of, TypedSpec base, Map<String, Val> env) {
        return lambda(l, of, base, env, true);
    }

    private TypedLambda lambda(TypedLambda l, Val of, TypedSpec base, Map<String, Val> env, boolean bare) {
        String p = l.parameters().get(0);
        String name = env.isEmpty() ? p : "_s" + fresh.getAsInt();
        TypedVariable v = new TypedVariable(name, ExprType.one(base.info().type()));
        Map<String, Val> in = new HashMap<>(env);
        in.put(p, of instanceof Mapped m ? new Mapped(v, m.set()) : new Plain(v));
        List<TypedSpec> body = new ArrayList<>();
        for (TypedSpec b : l.body()) {
            Val bv = eval(b, in);
            if (bv instanceof Mapped bm) {
                if (!bare || bm.base() != v) {
                    throw new Cannot("a whole object of " + bm.set().classFqn() + " from a lambda");
                }
                body.add(v);
            } else {
                body.add(((Plain) bv).n());
            }
        }
        return typed(name, base, body, l);
    }

    private static TypedLambda typed(String name, TypedSpec base, List<TypedSpec> body, TypedLambda of) {
        TypedSpec last = body.get(body.size() - 1);
        var fn = new Type.FunctionType(List.of(new Type.Param(base.info().type(), Multiplicity.Bounded.ONE)),
                new Type.Param(last.info().type(), of.functionType().result().multiplicity()));
        List<String> params = new ArrayList<>(of.parameters());
        params.set(0, name);
        if (params.size() > 1) {
            throw new Cannot("a lambda of " + params.size() + " parameters");
        }
        return new TypedLambda(params, body, ExprType.one(fn), of.quoted());
    }

    /** A lambda no object chain of the class gives its parameter. */
    private TypedLambda inner(TypedLambda l, Map<String, Val> env) {
        Map<String, Val> in = new HashMap<>(env);
        List<String> params = new ArrayList<>();
        for (int i = 0; i < l.parameters().size(); i++) {
            String p = l.parameters().get(i);
            if (env.isEmpty()) {
                params.add(p);
                in.remove(p);
                continue;
            }
            String name = "_s" + fresh.getAsInt();
            params.add(name);
            var pt = l.functionType().params().get(i);
            in.put(p, new Plain(new TypedVariable(name, new ExprType(pt.type(), pt.multiplicity()))));
        }
        return new TypedLambda(params, l.body().stream().map(b -> plain(b, in)).toList(), l.info(), l.quoted());
    }

    private Val map(TypedMap m, Map<String, Val> env) {
        Val s = eval(m.source(), env);
        if (s instanceof Mapped o && toOne(o.base()) && m.mapper().body().size() == 1) {
            Map<String, Val> in = new HashMap<>(env);
            in.put(m.mapper().parameters().get(0), new Mapped(o.base(), o.set()));
            return where(and(o.when(), there(o.base())), eval(m.mapper().body().get(0), in));
        }
        TypedSpec base = base(s);
        TypedLambda l = m.mapper();
        String p = l.parameters().get(0);
        String name = env.isEmpty() ? p : "_s" + fresh.getAsInt();
        TypedVariable v = new TypedVariable(name, ExprType.one(base.info().type()));
        Map<String, Val> in = new HashMap<>(env);
        in.put(p, s instanceof Mapped sm ? new Mapped(v, sm.set()) : new Plain(v));
        if (l.body().size() != 1) {
            throw new Cannot("a mapper of several statements");
        }
        Val b = eval(l.body().get(0), in);
        TypedSpec body = base(b);
        TypedMap out = new TypedMap(base, typed(name, base, List.of(body), l),
                new ExprType(b instanceof Mapped ? body.info().type() : m.info().type(), m.info().multiplicity()));
        if (b instanceof Mapped bm) {
            return new Mapped(out, bm.set());
        }
        if (s instanceof Mapped && !toOne(base) && !reads(body, name)) {
            // the objects are what says how many values there are
            throw new Cannot("a value that reads nothing of its object, for each object of a navigation to many");
        }
        return new Plain(out);
    }

    private Val choice(TypedIf i, Map<String, Val> env) {
        TypedSpec c = plain(i.condition(), env);
        Val t = eval(LiteralFolds.unthunk(i.thenBranch()), env);
        Val e = i.elseBranch().map(b -> eval(LiteralFolds.unthunk(b), env)).orElse(null);
        if (t instanceof Mapped || e instanceof Mapped) {
            throw new Cannot("an object chosen by an if");
        }
        return new Plain(new TypedIf(c, rethunk(i.thenBranch(), ((Plain) t).n()),
                i.elseBranch().map(b -> rethunk(b, ((Plain) java.util.Objects.requireNonNull(e)).n())), i.info()));
    }

    private static TypedSpec rethunk(TypedSpec was, TypedSpec now) {
        return was instanceof TypedLambda l && l.parameters().isEmpty()
                ? new TypedLambda(List.of(), List.of(now), l.info(), l.quoted()) : now;
    }

    // ---- a graph fetch's tree --------------------------------------------

    private List<TypedGraphTree> tree(List<TypedGraphTree> nodes, ClassSources.PureSet set, boolean checked) {
        List<TypedGraphTree> out = new ArrayList<>();
        for (TypedGraphTree t : nodes) {
            out.add(t.value() == null ? node(t, set, checked) : again(t, set, checked));
        }
        if (checked && nodes.stream().allMatch(t -> t.value() == null)) {
            for (ClassSources.Constraint c : sources.constraints(set.classFqn())) {
                String key = String.join("\u0001", CONSTRAINT, c.id(), c.level(), c.definer());
                out.add(rule(key, c.predicate(), set));
                if (c.message() != null) {
                    out.add(rule(key + "\u0001message", c.message(), set));
                }
            }
        }
        return out;
    }

    static final String CONSTRAINT = "\u0000constraint";

    private TypedGraphTree rule(String key, ClassSources.Derived d, ClassSources.PureSet set) {
        TypedVariable v = new TypedVariable("_g" + fresh.getAsInt(), ExprType.one(set.from()));
        Map<String, Val> env = new HashMap<>(Map.of("\u0000transform", new Plain(v), d.thisVar(), new Mapped(v, set)));
        return TypedGraphTree.of(key, over(v, plain(d.body(), env)), null, List.of());
    }

    /** A node an earlier layer wrote: its value, read through the next mapping. */
    private TypedGraphTree again(TypedGraphTree t, ClassSources.PureSet set, boolean checked) {
        TypedLambda l = java.util.Objects.requireNonNull(t.value());
        TypedVariable v = new TypedVariable("_g" + fresh.getAsInt(), ExprType.one(set.from()));
        Val value = eval(l.body().get(0), new HashMap<>(Map.of(l.parameters().get(0), new Mapped(v, set))));
        if (value instanceof Mapped m) {
            return TypedGraphTree.of(t.property(), over(v, m.child()), t.valueClass(),
                    tree(t.children(), m.set(), checked));
        }
        return TypedGraphTree.of(t.property(), over(v, ((Plain) value).n()), t.valueClass(), t.children());
    }

    private TypedGraphTree node(TypedGraphTree t, ClassSources.PureSet set, boolean checked) {
        if (t.subTypeFqn() != null) {
            throw new Cannot("a subtype's tree");
        }
        TypedVariable v = new TypedVariable("_g" + fresh.getAsInt(), ExprType.one(set.from()));
        Val value = property(t, set, v);
        String key = t.alias() != null ? t.alias() : sources.graphKey(set.classFqn(), t);
        if (value instanceof Mapped m) {
            List<TypedGraphTree> kids = t.children().isEmpty() ? sources.scalarTree(m.set()) : t.children();
            return TypedGraphTree.of(key, over(v, m.child()), m.set().classFqn(), tree(kids, m.set(), checked));
        }
        TypedSpec n = ((Plain) value).n();
        String cls = Type.asClassType(n.info().type()) instanceof Type.ClassType c ? c.fqn() : null;
        if (cls == null && !t.children().isEmpty()) {
            throw new Cannot("a tree below a value of no class");
        }
        if (cls != null && t.children().isEmpty()) {
            throw new Cannot("an object of the source class with no tree");
        }
        return TypedGraphTree.of(key, over(v, n), cls, t.children());
    }

    private Val property(TypedGraphTree t, ClassSources.PureSet set, TypedVariable v) {
        TypedSpec e = mapped(set, t.property(), set.ctor().properties().get(t.property()));
        if (e != null) {
            if (!t.args().isEmpty() || t.sweep()) {
                throw new Cannot("a transform read with arguments");
            }
            try {
                return new Transforms(set, v).of(e);
            } catch (Cannot why) {
                throw refused(set, t.property(), why);
            }
        }
        ClassSources.Derived d = sources.derived(set.classFqn(), t.property(), t.args().size());
        if (d != null) {
            Map<String, Val> env = new HashMap<>();
            env.put("\u0000transform", new Plain(v));
            env.put(d.thisVar(), new Mapped(v, set));
            for (int i = 0; i < t.args().size(); i++) {
                env.put(d.params().get(i), new Plain(t.args().get(i)));
            }
            return eval(d.body(), env);
        }
        if (sources.ctx().findAssociationOf(set.classFqn(), t.property()).isPresent()) {
            throw new AsRows();   // an association between sets joins their rows
        }
        var p = sources.ctx().findProperty(set.classFqn(), t.property()).orElse(null);
        if (p == null || !(p.multiplicity() instanceof Multiplicity.Bounded b) || b.lower() > 0) {
            throw new Cannot("property " + t.property() + " has no transform");
        }
        if (Type.asClassType(p.type()) instanceof Type.ClassType) {
            throw new Cannot("an unmapped class-typed property");
        }
        return new Plain(new TypedCollection(List.of(), new ExprType(p.type(), Multiplicity.Bounded.ZERO_ONE)));
    }

    private static TypedLambda over(TypedVariable v, TypedSpec body) {
        return new TypedLambda(List.of(v.name()), List.of(body), ExprType.one(new Type.FunctionType(
                List.of(new Type.Param(v.info().type(), v.info().multiplicity())),
                new Type.Param(body.info().type(), body.info().multiplicity()))));
    }

    /** The natives that hand on the objects they are given: some of them, or all in another order. */
    private static final Set<FunctionId> KEEPS = ids(Pure.AT_COLLECTION_FIRST, Pure.AT_COLLECTION_HEAD,
            Pure.AT_COLLECTION_LAST, Pure.AT_COLLECTION_AT, Pure.AT_MULTIPLICITY_TO_ONE,
            Pure.AT_MULTIPLICITY_TO_ONE_MANY, Pure.AT_COLLECTION_TAKE, Pure.AT_COLLECTION_DROP,
            Pure.AT_COLLECTION_SLICE, Pure.AT_COLLECTION_LIMIT, Pure.AT_COLLECTION_INIT, Pure.AT_COLLECTION_TAIL,
            Pure.AT_COLLECTION_REVERSE, Pure.AT_COLLECTION_REMOVE_DUPLICATES, Pure.AT_COLLECTION_DISTINCT,
            Pure.AT_COLLECTION_SORT, Pure.AT_COLLECTION_SORT_BY);
    /** The natives that answer one value of the objects they are given. */
    private static final Set<FunctionId> SUMS = ids(Pure.AT_COLLECTION_SIZE, Pure.AT_COLLECTION_COUNT,
            Pure.AT_COLLECTION_IS_EMPTY, Pure.AT_COLLECTION_IS_NOT_EMPTY, Pure.AT_COLLECTION_EXISTS,
            Pure.AT_COLLECTION_FOR_ALL);

    @SafeVarargs
    private static Set<FunctionId> ids(List<FunctionId>... natives) {
        Set<FunctionId> out = new java.util.LinkedHashSet<>();
        for (List<FunctionId> n : natives) {
            out.addAll(n);
        }
        return java.util.Collections.unmodifiableSet(out);
    }

    private Val call(TypedNativeCall c, Map<String, Val> env) {
        if (c.args().isEmpty()) {
            return new Plain(c);
        }
        Val head = eval(c.args().get(0), env);
        if (head instanceof Plain h) {
            List<TypedSpec> args = new ArrayList<>();
            args.add(h.n());
            for (TypedSpec a : c.args().subList(1, c.args().size())) {
                args.add(plain(a, env));
            }
            return new Plain(c.withChildren(args));
        }
        Mapped m = (Mapped) head;
        String name = c.callee().qualifiedName();
        FunctionId id = c.callee().id();
        boolean keeps = KEEPS.contains(id);
        if (!keeps && !SUMS.contains(id)) {
            throw new Cannot("an object of " + m.set().classFqn() + " given to " + name);
        }
        List<TypedSpec> args = new ArrayList<>();
        args.add(m.base());
        for (TypedSpec a : c.args().subList(1, c.args().size())) {
            args.add(a instanceof TypedLambda l ? bound(l, m, m.base(), env) : plain(a, env));
        }
        if (toOne(m.base()) && args.size() == 1 && keeps) {
            return m;
        }
        TypedSpec there = and(m.when(), there(m.base()));
        TypedSpec out = c.withChildren(args);
        boolean isThere = Pure.AT_COLLECTION_IS_NOT_EMPTY.contains(id);
        if (toOne(m.base()) && args.size() == 1 && (isThere || Pure.AT_COLLECTION_IS_EMPTY.contains(id))) {
            TypedSpec is = there == null ? new com.legend.compiler.spec.typed.TypedCBoolean(true,
                    ExprType.one(Type.Primitive.BOOLEAN)) : there;
            return new Plain(isThere ? is : not(is));
        }
        if (m.when() != null) {
            if (Pure.AT_COLLECTION_EXISTS.contains(id)) {
                return new Plain(java.util.Objects.requireNonNull(and(m.when(), out)));
            }
            throw new Cannot("a filtered object given to " + name);
        }
        return keeps ? new Mapped(out.withInfo(at(m.base(), c.info())), m.set()) : new Plain(out);
    }

    // ---- the mapping -----------------------------------------------------

    /** In an environment where a set's own source is read: a class there is the source's, read as it is. */
    private static final String SOURCE = "\u0000source";

    private Val extent(TypedGetAll g) {
        if (g.setId() != null && g.setId().startsWith("\u0000")) {
            return new Plain(g);
        }
        String mapping;
        try {
            mapping = dispatch.apply(context, g.classFqn());
        } catch (MappingResolutionException unmapped) {
            // no one mapping is the class's here, so no Pure set is: whatever reads it there says so
            return new Plain(g);
        }
        ClassSources.PureSet set = sources.pureSet(mapping, g.classFqn(), g.setId(), context);
        if (set == null) {
            return new Plain(g);
        }
        StoreResolver.Context in = sources.contextOf(set, context);
        TypedSpec extent = set.extent();
        if (in == null) {
            in = context;
            extent = rooted(extent, held.apply(sources.jsonSource(set, context)));
        }
        if (sourceContext != null && !sourceContext.equals(in)) {
            throw new Cannot("two contexts");
        }
        sourceContext = in;
        if (!g.milestoning().isEmpty() || g.versionSweep() || g.forEachDate()) {
            extent = dated(extent, g);
        }
        TypedSpec base = ((Plain) evalIn(extent, Map.of(SOURCE, new Plain(g)))).n();
        return new Mapped(base, set);
    }

    /** {@code extent}, the source's, read at the dates {@code g} reads the class at; a source that keeps no dates
     *  has the one version, whatever the date. */
    private TypedSpec dated(TypedSpec extent, TypedGetAll g) {
        return switch (extent) {
            case TypedGetAll s -> {
                var kept = com.legend.compiler.element.Temporal.strategyOf(sources.ctx(), s.classFqn());
                if (kept == null) {
                    yield s;
                }
                if (kept != com.legend.compiler.element.Temporal.strategyOf(sources.ctx(), g.classFqn())) {
                    throw new Cannot("a source that keeps other dates than its class");
                }
                yield new TypedGetAll(s.classFqn(), g.milestoning(), g.versionSweep(), g.forEachDate(), s.info(),
                        s.setId());
            }
            case TypedFilter f -> new TypedFilter(dated(f.source(), g), f.predicate(), f.info(), f.stamp());
            default -> throw new Cannot("a dated extent over " + extent.getClass().getSimpleName());
        };
    }

    private static TypedSpec rooted(TypedSpec n, String id) {
        return n instanceof TypedGetAll g ? new TypedGetAll(g.classFqn(), g.milestoning(), g.versionSweep(),
                g.forEachDate(), g.info(), id) : n.mapChildren(k -> rooted(k, id));
    }

    /** The mapping's own code, read with its own variables. */
    private Val evalIn(TypedSpec transform, Map<String, Val> env) {
        return new Transforms(env).of(transform);
    }

    private Val read(Mapped m, String property) {
        TypedSpec e = m.set().ctor().properties().get(property);
        if (e == null) {
            throw new AsRows();   // an association between sets joins their rows; any other has no binding there
        }
        if (mapped(m.set(), property, e) == null) {
            throw new AsRows();   // it passes on a property its source's own mapping leaves out: unmapped there
        }
        try {
            return read(m, e);
        } catch (Cannot why) {
            throw refused(m.set(), property, why);
        }
    }

    /** The transform {@code e} of {@code m}'s set, over what {@code m} is. */
    private Val read(Mapped m, TypedSpec e) {
        TypedSpec base = m.base();
        String src = m.set().srcVar();
        boolean one = toOne(base);
        if (one && path(base) || path(e, src)) {
            Val v = new Transforms(m.set(), base).of(e);
            // a path over an object that is not there is empty of itself
            return where(!one || path(e, src) ? m.when() : and(m.when(), there(base)), v);
        }
        TypedVariable v = new TypedVariable("_s" + fresh.getAsInt(), ExprType.one(base.info().type()));
        Val body = new Transforms(m.set(), v).of(e);
        TypedSpec bodyN = base(body);
        var fn = new Type.FunctionType(List.of(new Type.Param(base.info().type(), Multiplicity.Bounded.ONE)),
                new Type.Param(bodyN.info().type(), bodyN.info().multiplicity()));
        TypedMap out = new TypedMap(base, new TypedLambda(List.of(v.name()), List.of(bodyN), ExprType.one(fn)),
                new ExprType(bodyN.info().type(), one ? bodyN.info().multiplicity() : Multiplicity.Bounded.ZERO_MANY));
        if (body instanceof Mapped bm) {
            return where(m.when(), new Mapped(out, bm.set()));
        }
        if (path(bodyN)) {
            return where(m.when(), new Plain(out));
        }
        if (!one && !reads(bodyN, v.name())) {
            // the objects are what says how many values there are
            throw new Cannot("nothing of its source, and is read through a navigation to many");
        }
        // a property of an object that is not there is not there, which a computed value does not say of itself
        return where(and(m.when(), any(base)), new Plain(out));
    }

    private static boolean reads(TypedSpec e, String name) {
        return e instanceof TypedVariable v && v.name().equals(name)
                || e.children().stream().anyMatch(k -> reads(k, name));
    }

    /** What says there is one of {@code objects} at least; null where there always is. */
    private @com.legend.base.Nullable TypedSpec any(TypedSpec objects) {
        return objects.info().multiplicity() instanceof Multiplicity.Bounded b && b.lower() > 0 ? null
                : new TypedNativeCall(new Callees(sources.ctx()).isNotEmpty(), List.of(objects),
                        ExprType.one(Type.Primitive.BOOLEAN));
    }

    /** {@code base->filter(keep)}, a filter of a filter written as one. */
    private TypedSpec filter(TypedSpec base, TypedLambda keep, ExprType info, TypedFilter.Stamp stamp) {
        if (!(base instanceof TypedFilter g) || g.source() instanceof TypedGetAll || g.predicate().body().size() != 1
                || keep.body().size() != 1 || g.stamp() != stamp) {
            return new TypedFilter(base, keep, info, stamp);
        }
        String p = g.predicate().parameters().get(0);
        var pt = g.predicate().functionType().params().get(0);
        TypedSpec also = renamed(keep.body().get(0), keep.parameters().get(0),
                new TypedVariable(p, new ExprType(pt.type(), pt.multiplicity())));
        return new TypedFilter(g.source(), typed(p, g.source(),
                List.of(java.util.Objects.requireNonNull(and(g.predicate().body().get(0), also)))), info, stamp);
    }

    private static TypedSpec renamed(TypedSpec n, String from, TypedVariable to) {
        return n instanceof TypedVariable v && v.name().equals(from) ? to : n.mapChildren(k -> renamed(k, from, to));
    }

    private static boolean toOne(TypedSpec n) {
        return n.info().multiplicity() instanceof Multiplicity.Bounded b && b.isToOne();
    }

    /** What says {@code object}, one at most, is there; null where it always is. */
    private @com.legend.base.Nullable TypedSpec there(TypedSpec object) {
        return Pipelines.unwrapToOne(object) instanceof TypedVariable || !toOne(object)
                || ((Multiplicity.Bounded) object.info().multiplicity()).lower() > 0 ? null
                : new TypedNativeCall(new Callees(sources.ctx()).isNotEmpty(), List.of(object),
                        ExprType.one(Type.Primitive.BOOLEAN));
    }

    private @com.legend.base.Nullable TypedSpec and(@com.legend.base.Nullable TypedSpec a,
            @com.legend.base.Nullable TypedSpec b) {
        return a == null ? b : b == null ? a : new TypedNativeCall(new Callees(sources.ctx()).and(), List.of(a, b),
                ExprType.one(Type.Primitive.BOOLEAN));
    }

    private TypedSpec not(TypedSpec a) {
        var fn = sources.ctx().findFunction("meta::pure::functions::boolean::not").get(0);
        return new TypedNativeCall(fn, List.of(a), ExprType.one(Type.Primitive.BOOLEAN));
    }

    /** {@code v} where {@code when} holds, and nothing where it does not. */
    private Val where(@com.legend.base.Nullable TypedSpec when, Val v) {
        if (when == null) {
            return v;
        }
        if (v instanceof Mapped m) {
            TypedLambda kept = typed("_w" + fresh.getAsInt(), m.child(), List.of(when));
            return new Mapped(m.base(), m.set(), and(when, m.when()),
                    new TypedFilter(m.child(), kept, m.child().info(), TypedFilter.Stamp.NONE));
        }
        TypedSpec value = ((Plain) v).n();
        return new Plain(new TypedIf(when, value, java.util.Optional.empty(), new ExprType(value.info().type(),
                toOne(value) ? Multiplicity.Bounded.ZERO_ONE : Multiplicity.Bounded.ZERO_MANY)));
    }

    private static TypedLambda typed(String name, TypedSpec base, List<TypedSpec> body) {
        return new TypedLambda(List.of(name), body, ExprType.one(new Type.FunctionType(
                List.of(new Type.Param(base.info().type(), Multiplicity.Bounded.ONE)),
                new Type.Param(Type.Primitive.BOOLEAN, Multiplicity.Bounded.ONE))));
    }

    private static boolean path(TypedSpec n) {
        return n instanceof TypedVariable || n instanceof TypedPropertyAccess pa && path(pa.source())
                || Pipelines.unwrapToOne(n) != n && path(Pipelines.unwrapToOne(n));
    }

    private static boolean path(TypedSpec e, String srcVar) {
        TypedSpec n = Pipelines.unwrapToOne(e);
        return n instanceof TypedVariable v && v.name().equals(srcVar)
                || n instanceof TypedPropertyAccess pa && path(pa.source(), srcVar)
                || n instanceof TypedNewInstanceCast c && path(c.source(), srcVar);
    }

    /** The evaluation of one set's own code. */
    private final class Transforms {
        private final Map<String, Val> env;
        private final ClassSources.@com.legend.base.Nullable PureSet set;

        Transforms(ClassSources.PureSet set, TypedSpec source) {
            this.set = set;
            this.env = new HashMap<>(Map.of(set.srcVar(), new Plain(source)));
        }

        Transforms(Map<String, Val> env) {
            this.set = null;
            this.env = new HashMap<>(env);
            this.env.put("\u0000transform", new Plain(new TypedVariable("", ExprType.one(Type.Primitive.BOOLEAN))));
        }

        Val of(TypedSpec e) {
            TypedSpec n = e instanceof TypedNativeCall c && Pipelines.unwrapToOne(c) instanceof TypedNewInstanceCast in
                    ? in : e;
            if (n instanceof TypedNewInstanceCast cast) {
                Val v = of(cast.source());
                if (!(v instanceof Plain p)) {
                    throw new Cannot("a cast of a cast");
                }
                ClassSources.PureSet to = sources.pureSet(java.util.Objects.requireNonNull(set).mappingFqn(),
                        cast.classFqn(), cast.targetSetId(), context);
                if (to == null) {
                    // the source's object passed on as it is, or one mapped to another class by a set of sets
                    throw new Cannot(cast.source().info().type().equals(cast.info().type())
                            ? CatalogFeature.M2M_COMPLEX_PROPERTY : CatalogFeature.M2M_NESTED_SET,
                            "a target set that is not mapped in Pure: " + cast.classFqn());
                }
                if (Type.asClassType(p.n().info().type()) instanceof Type.ClassType from
                        && !sources.ctx().isSubtype(from.fqn(), to.from().fqn())) {
                    throw new Cannot("a value of " + from.fqn() + " for a set from " + to.from().fqn());
                }
                if (to.extent() instanceof TypedFilter f) {
                    TypedSpec shown = filtered(p.n(), f, to);
                    return toOne(p.n()) ? new Mapped(p.n(), to, holds(p.n(), f), shown) : new Mapped(shown, to);
                }
                return new Mapped(p.n(), to);
            }
            return eval(n, env);
        }

        /** What the target set's own ~filter says of the one value it is given. */
        private TypedSpec holds(TypedSpec value, TypedFilter f) {
            Map<String, Val> in = new HashMap<>(Map.of("\u0000transform", new Plain(value)));
            in.put(f.predicate().parameters().get(0), new Plain(value));
            TypedSpec here = plain(f.predicate().body().get(0), in);
            return f.source() instanceof TypedFilter g ? java.util.Objects.requireNonNull(and(holds(value, g), here))
                    : here;
        }

        /** The target set's own ~filter on the values it is given. */
        private TypedSpec filtered(TypedSpec values, TypedFilter f, ClassSources.PureSet to) {
            TypedSpec of = f.source() instanceof TypedFilter g ? filtered(values, g, to) : values;
            if (!(f.source() instanceof TypedFilter || f.source() instanceof TypedGetAll)) {
                throw new Cannot("a target set over " + f.source().getClass().getSimpleName());
            }
            TypedLambda keep = inner(f.predicate(), new HashMap<>(Map.of("\u0000transform", new Plain(values))));
            Multiplicity m = of.info().multiplicity() instanceof Multiplicity.Bounded b && b.isToOne()
                    ? Multiplicity.Bounded.ZERO_ONE : Multiplicity.Bounded.ZERO_MANY;
            return filter(of, keep, new ExprType(of.info().type(), m), f.stamp());
        }
    }
}
