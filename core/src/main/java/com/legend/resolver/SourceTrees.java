// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.resolver;

import com.legend.builtin.Pure;
import com.legend.compiler.element.HeldConstraint;
import com.legend.compiler.element.MilestoningStrategy;
import com.legend.compiler.element.Property;
import com.legend.compiler.element.TypedConstraint;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.ConstraintReads;
import com.legend.compiler.spec.typed.TypedCBoolean;
import com.legend.compiler.spec.typed.TypedCDate;
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedGraphFetch;
import com.legend.compiler.spec.typed.TypedGraphTree;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedNewInstance;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSerialize;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.CatalogFeature;
import com.legend.error.NotImplementedException;
import com.legend.model.FunctionId;
import com.legend.resolver.SourceQueries.Cannot;
import com.legend.resolver.SourceQueries.Env;
import com.legend.resolver.SourceQueries.Mapped;
import com.legend.resolver.SourceQueries.NotHere;
import com.legend.resolver.SourceQueries.Plain;
import com.legend.resolver.SourceQueries.Val;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The tree of a graph fetch of a class mapped in Pure, written over the class its set maps from, as
 * {@link SourceQueries} writes the query around it: a node whose line passes on a property of the source is the
 * source's own node; any other holds the value its line is, objects as a serialize of their own.
 */
final class SourceTrees {

    private final SourceQueries queries;
    private final ClassSources sources;

    SourceTrees(SourceQueries queries, ClassSources sources) {
        this.queries = queries;
        this.sources = sources;
    }

    /** A tree written over a set's source, and the rules its objects are checked by, null for none. */
    private record Tree(List<TypedGraphTree> nodes, @com.legend.base.Nullable List<TypedGraphTree.Rule> rules) {}

    /** {@code s} over the source. */
    TypedSpec serialize(TypedSerialize s, Env env) {
        TypedGraphFetch fetch = s.source() instanceof TypedGraphFetch gf ? gf : null;
        Val of = queries.eval(StoreResolver.serializedChain(s), env);
        TypedSpec objects = SourceQueries.base(of);
        if (fetch == null && !(Type.asClassType(objects.info().type()) instanceof Type.ClassType)) {
            // a list of values an earlier layer wrote
            return new TypedSerialize(objects, s.tree(), s.config(), s.info(), s.readThroughExecuteValues());
        }
        boolean checked = fetch != null && fetch.checked();
        List<TypedGraphTree.Rule> given = fetch == null ? null : fetch.rules();
        if (checked && given == null && of instanceof Plain
                && queries.ofPure(() -> tree(s.tree(), of, null, null)) != null) {
            throw new NotHere();
        }
        Tree tree = tree(s.tree(), of, checked && of instanceof Mapped ? CheckedObject.root() : null, given);
        String as = fetch != null && fetch.as() != null ? fetch.as() : of instanceof Mapped m ? m.set().classFqn() : null;
        return new TypedSerialize(new TypedGraphFetch(objects, tree.nodes(), objects.info(), checked, as, tree.rules()),
                tree.nodes(), s.config(), s.info(), s.readThroughExecuteValues());
    }

    /** The objects {@code m}, each written with the values its set gives one. */
    TypedSpec values(Mapped m) {
        Tree tree = tree(values(m.set()), m, null, null);
        TypedSpec objects = m.base();
        return new TypedSerialize(new TypedGraphFetch(objects, tree.nodes(), objects.info(), false, m.set().classFqn(),
                null), tree.nodes(), Optional.empty(), ExprType.one(Type.Primitive.STRING));
    }

    /** {@code nodes}, a tree of the objects {@code of}, written over the class they are read from. They are checked by
     *  {@code given}, the rules an earlier layer wrote, where there are any; else by {@code object}, the constraints of
     *  their class; by nothing where both are null. */
    private Tree tree(List<TypedGraphTree> nodes, Val of, @com.legend.base.Nullable CheckedObject object,
            @com.legend.base.Nullable List<TypedGraphTree.Rule> given) {
        if (of instanceof Plain p && p.by() == null) {
            return new Tree(nodes, given);
        }
        if (given != null || object == null || !(of instanceof Mapped m)) {
            return new Tree(nodes.stream().map(t -> t.value() != null ? again(t, of) : of instanceof Mapped set
                    ? node(t, set, null) : asItIs(t, (Plain) of)).toList(),
                    given == null ? null : given.stream().map(r -> again(r, of)).toList());
        }
        List<TypedGraphTree> out = new ArrayList<>();
        String cls = m.set().classFqn();
        CheckedObject.Checks checks = object.checks(cls, nodes, sources.ctx(), sources::constraintBodies);
        for (TypedGraphTree t : nodes) {
            if (t.value() != null) {
                out.add(again(t, of));
                continue;
            }
            CheckedObject below = object.child(cls, t.property(), true, checks.read(), sources.ctx());
            String target = ConstraintReads.targetOf(cls, t.property(), sources.ctx());
            out.add(node(t, m, below != null && target != null
                    && CheckedObject.constrained(target, below.added(), t.children(), sources.ctx()) ? below : null));
        }
        out.addAll(onlyChecked(nodes, m, object, checks));
        return new Tree(out, checks.own().stream().map(c -> rule(c, m)).toList());
    }

    /** The objects only the constraints read: their defects are answered, their values are not. */
    private List<TypedGraphTree> onlyChecked(List<TypedGraphTree> nodes, Mapped of, CheckedObject object,
            CheckedObject.Checks checks) {
        ClassSources.PureSet set = of.set();
        List<TypedGraphTree> out = new ArrayList<>();
        for (var read : checks.read().children().entrySet()) {
            String property = read.getKey();
            CheckedObject child = nodes.stream().anyMatch(t -> t.property().equals(property)) ? null
                    : object.child(set.classFqn(), property, false, checks.read(), sources.ctx());
            String target = ConstraintReads.targetOf(set.classFqn(), property, sources.ctx());
            if (child == null || target == null
                    || !CheckedObject.constrained(target, read.getValue(), List.of(), sources.ctx())) {
                continue;
            }
            if (checks.read().dated(property)) {
                throw new NotImplementedException(CatalogFeature.GRAPH_FETCH, "a checked graph fetch of '"
                        + set.classFqn() + "' whose constraints read '" + property + "' at a date of their own");
            }
            TypedGraphTree built = node(new TypedGraphTree(property, List.of()), of, child);
            if (!ruled(built)) {
                continue;
            }
            if (child.shared()) {
                throw new NotImplementedException(CatalogFeature.GRAPH_FETCH,
                        "a checked graph fetch whose constraints read '" + property + "' of '" + set.classFqn()
                                + "', where two objects may have the same one");
            }
            out.add(built.written(built.valueClass(), built.rules(), true));
        }
        return out;
    }

    /** Whether a rule checks an object of {@code node}, or one below it: those a step leads to are in its value. */
    private static boolean ruled(TypedGraphTree node) {
        return ruled(node.rules(), node.children()) || node.value() != null
                && node.value().body().get(0) instanceof TypedSerialize s && s.source() instanceof TypedGraphFetch f
                && ruled(f.rules(), f.tree());
    }

    private static boolean ruled(@com.legend.base.Nullable List<TypedGraphTree.Rule> rules, List<TypedGraphTree> nodes) {
        return rules != null && !rules.isEmpty() || nodes.stream().anyMatch(SourceTrees::ruled);
    }

    /** One of the objects {@code of}, as a node's value or a rule reads it. */
    private TypedVariable one(Val of) {
        return new TypedVariable(queries.unused(), ExprType.one(of instanceof Mapped m ? m.set().from()
                : SourceQueries.base(of).info().type()));
    }

    private TypedGraphTree.Rule rule(HeldConstraint check, Mapped of) {
        TypedConstraint con = check.constraint();
        return new TypedGraphTree.Rule(con.name(), con.externalId().orElse(null),
                con.level() == TypedConstraint.EnforcementLevel.WARN ? "Warn" : "Error", check.definer(),
                rule(con.predicateFqn(), of), con.messageFqn().map(f -> rule(f, of)).orElse(null));
    }

    /** A constraint's function of an object a set makes, over the object it makes it of. The versions of a dated class
     *  are not all read at one date. */
    private TypedLambda rule(String constraint, Mapped of) {
        ClassSources.Derived d = sources.constraintBody(constraint);
        TypedVariable v = one(of);
        boolean versions = of.at() != null && of.at().isEmpty() && queries.datesOf(of.set().classFqn()) != null;
        return over(v, queries.plain(d.body(), Env.MAPPING.with(d.thisVar(),
                new Mapped(v, of.set(), versions ? null : of.at(), of.rows()))));
    }

    /** A rule an earlier layer wrote, read through the next mapping. */
    private TypedGraphTree.Rule again(TypedGraphTree.Rule r, Val of) {
        TypedLambda message = r.message();
        return new TypedGraphTree.Rule(r.id(), r.externalId(), r.level(), r.definer(), again(r.predicate(), of),
                message == null ? null : again(message, of));
    }

    private TypedLambda again(TypedLambda l, Val of) {
        TypedVariable v = one(of);
        return over(v, queries.plain(l.body().get(0), Env.MAPPING.with(l.parameters().get(0), of.seen(v))));
    }

    /** A node an earlier layer wrote: its value, read through the next mapping. */
    private TypedGraphTree again(TypedGraphTree t, Val of) {
        TypedLambda l = Objects.requireNonNull(t.value());
        TypedVariable v = one(of);
        Val value = queries.eval(l.body().get(0), Env.MAPPING.with(l.parameters().get(0), of.seen(v)));
        return written(t.property(), v, value, t.valueClass(), tree(t.children(), value, null, t.rules()),
                t.defectsOnly(), l.functionType().result().multiplicity());
    }

    /** {@code t}, a node of a set's class, of the source's object. {@code under}: what its objects are checked as, null
     *  for nothing. */
    private TypedGraphTree node(TypedGraphTree t, Mapped of, @com.legend.base.Nullable CheckedObject under) {
        if (t.subTypeFqn() != null) {
            throw new Cannot("a subtype's tree");
        }
        TypedVariable v = one(of);
        List<TypedSpec> passed = isStated(t) ? List.of() : queries.passed(of.set(), of.at(), t.property());
        return held(t, v, property(t, of.seen(v), passed), of.set().classFqn(), passed, under);
    }

    /** {@code t}, a node of an object {@code of} that is read as it is: as it was, unless it leads to objects of a set
     *  mapped in Pure, or a node below it does. */
    private TypedGraphTree asItIs(TypedGraphTree t, Plain of) {
        TypedGraphTree led = queries.ofPure(() -> {
            TypedVariable v = one(of);
            String owner = ((Type.ClassType) Objects.requireNonNull(Type.asClassType(v.info().type()))).fqn();
            if (t.subTypeFqn() != null) {
                Tree below = tree(t.children(), of.seen(new TypedVariable(v.name(),
                        ExprType.one(new Type.ClassType(t.subTypeFqn())))), null, t.rules());
                return new TypedGraphTree(t.property(), below.nodes());
            }
            Val to = queries.linked(of.seen(v), t.property(), t.args(), t.sweep());
            ClassSources.Derived d = to != null ? null : sources.derived(owner, t.property(), t.args().size());
            Val value = d == null ? to : derived(d, t, of.seen(v));
            if (value != null) {
                return held(t, v, value, owner, isStated(t) ? List.of() : queries.passed(owner, t.property()), null);
            }
            Property own = sources.ctx().findProperty(owner, t.property()).orElse(null);
            if (own != null && queries.isAnothers(of.seen(v), t.property())) {
                return nothing(own, t.alias() != null ? t.alias() : key(owner, t, isStated(t) ? List.of()
                        : queries.passed(owner, t.property())), v);
            }
            List<TypedGraphTree> below = own == null ? t.children() : tree(t.children(), of.seen(new TypedPropertyAccess(v,
                    t.property(), new ExprType(own.type(), own.multiplicity()))), null, null).nodes();
            return new TypedGraphTree(t.property(), below, t.alias(), t.args(), t.sweep(), null, null, t.valueClass(),
                    t.rules(), t.defectsOnly());
        });
        if (led != null && t.subTypeFqn() != null) {
            throw new Cannot("a subtype's tree");
        }
        return led != null ? led : t;
    }

    private static boolean isStated(TypedGraphTree t) {
        return !t.args().isEmpty() || t.sweep();
    }

    /** {@code t}, a node of {@code owner}'s, that holds {@code value}, an expression over {@code v}, the object it is
     *  of. */
    private TypedGraphTree held(TypedGraphTree t, TypedVariable v, Val value, String owner, List<TypedSpec> passed,
            @com.legend.base.Nullable CheckedObject under) {
        String key = t.alias() != null ? t.alias() : key(owner, t, passed);
        Property property = sources.ctx().findProperty(owner, t.property()).orElse(null);
        if (value instanceof Plain p && SourceQueries.empty(p.n()) && property != null) {
            return nothing(property, key, v);
        }
        // a property of many holds a list, whatever its line gives
        Multiplicity as = !isStated(t) && property != null ? property.multiplicity()
                : SourceQueries.base(value).info().multiplicity();
        if (value instanceof Mapped m) {
            return written(key, v, value, t.valueClass() != null ? t.valueClass() : m.set().classFqn(),
                    tree(t.children().isEmpty() ? values(m.set()) : t.children(), m, under, t.rules()), t.defectsOnly(), as);
        }
        TypedSpec n = SourceQueries.base(value);
        if (Pipelines.unwrapToOne(n) instanceof TypedNewInstance) {
            throw new Cannot(CatalogFeature.M2M_TARGET_INSTANTIATION, "the object that the line of '" + t.property()
                    + "' builds");
        }
        if (Type.asClassType(n.info().type()) instanceof Type.ClassType) {
            return written(key, v, value, t.valueClass(), tree(t.children(), value, null, t.rules()), t.defectsOnly(), as);
        }
        if (!t.children().isEmpty()) {
            throw new Cannot("a tree below a value of no class");
        }
        return written(key, v, new Plain(ofNone(n)), t.valueClass(), new Tree(List.of(), t.rules()), t.defectsOnly(), as);
    }

    /** What the node {@code t} holds, of {@code of}, one object of its set's; where it names no date, at {@code passed},
     *  those handed down to it. */
    private Val property(TypedGraphTree t, Mapped of, List<TypedSpec> passed) {
        ClassSources.PureSet set = of.set();
        TypedSpec e = queries.mapped(of, t.property());
        if (e != null) {
            return isStated(t) ? queries.at(of, t.property(), t.args(), t.sweep(), false) : queries.read(of, t.property());
        }
        ClassSources.Derived d = sources.derived(set.classFqn(), t.property(), t.args().size());
        if (d != null) {
            return derived(d, t, of);
        }
        TypedSpec date = queries.ownDate(of, t.property(), ExprType.one(Type.Primitive.DATE));
        Val to = date != null ? new Plain(date)
                : queries.linked(of, t.property(), isStated(t) ? t.args() : passed, t.sweep());
        return to != null ? to : queries.unmapped(of, t.property());
    }

    /** The qualified property {@code d} of the object {@code of}, given what the node {@code t} gives it. */
    private Val derived(ClassSources.Derived d, TypedGraphTree t, Val of) {
        Env env = Env.MAPPING.with(d.thisVar(), of);
        for (int i = 0; i < t.args().size(); i++) {
            env = env.with(d.params().get(i), new Plain(t.args().get(i)));
        }
        return queries.eval(d.body(), env);
    }

    /** The key a node is written under: a dated property read at the date handed down to it, under that date, as the
     *  graph of a table's objects writes it. */
    private String key(String classFqn, TypedGraphTree t, List<TypedSpec> passed) {
        Property p = sources.ctx().findProperty(classFqn, t.property()).orElse(null);
        if (!passed.isEmpty() && p != null && Type.asClassType(p.type()) instanceof Type.ClassType c) {
            TypedSpec date = passed.get(passed.size() == 2 && queries.datesOf(c.fqn()) != MilestoningStrategy.PROCESSING
                    ? 1 : 0);
            if (date instanceof TypedCDate cd) {
                return t.property() + "(%" + cd.value().canonicalText() + ")";
            }
        }
        // a qualified property's value is written under its call; its objects under its name
        boolean call = p instanceof Property.Derived && !(Type.asClassType(p.type()) instanceof Type.ClassType);
        return call || !t.args().isEmpty() ? GraphEmission.callKey(t) : t.property();
    }

    /** The tree of a class-typed node written with none: the values its set maps. */
    List<TypedGraphTree> values(ClassSources.PureSet set) {
        List<TypedGraphTree> out = new ArrayList<>();
        set.ctor().properties().forEach((k, v) -> {
            if (!(Type.asClassType(v.info().type()) instanceof Type.ClassType)
                    && sources.ctx().findProperty(set.classFqn(), k).isPresent()) {
                out.add(new TypedGraphTree(k, List.of()));
            }
        });
        return out;
    }

    /** {@code n}, a value a fetched object holds: what a call answers of no values, where the database answers no
     *  value, is what Pure answers. */
    private TypedSpec ofNone(TypedSpec n) {
        TypedSpec now = n.mapChildren(this::ofNone);
        if (!(now instanceof TypedNativeCall c) || c.args().isEmpty() || !(c.args().get(0).info().multiplicity()
                instanceof Multiplicity.Bounded given) || given.lower() > 0) {
            return now;
        }
        FunctionId id = c.callee().id();
        TypedSpec none = null;
        if (Pure.AT_COLLECTION_AND.contains(id) || Pure.AT_COLLECTION_OR.contains(id)) {
            none = new TypedCBoolean(Pure.AT_COLLECTION_AND.contains(id), ExprType.one(Type.Primitive.BOOLEAN));
        } else if (Pure.AT_STRING_JOIN_STRINGS.contains(id)) {
            ExprType text = ExprType.one(Type.Primitive.STRING);
            // the prefix and the suffix, where it is given them
            none = c.args().size() != 4 ? new TypedCString("", text)
                    : new TypedNativeCall(GraphEmission.stringPlusCallee(sources.ctx()), List.of(new TypedCollection(
                            List.of(c.args().get(1), c.args().get(3)),
                            new ExprType(Type.Primitive.STRING, new Multiplicity.Bounded(2, 2)), false)), text);
        }
        return none == null ? now : new TypedNativeCall(new Callees(sources.ctx()).coalesce(), List.of(now, none),
                c.info());
    }

    /** The node of {@code value}, an expression over {@code v}, the source's object: the source's own node where the
     *  value is one of its properties, declared alike, and all below it is read off the rows that property reaches; a
     *  node of the object itself; else one that holds the value. {@code as}: how many values the node is declared to
     *  hold. */
    private TypedGraphTree written(String key, TypedVariable v, Val value, @com.legend.base.Nullable String cls,
            Tree below, boolean defects, Multiplicity as) {
        TypedSpec n = SourceQueries.base(value);
        TypedSpec read = Pipelines.unwrapToOne(n);
        List<TypedGraphTree> kids = below.nodes();
        List<TypedGraphTree.Rule> rules = below.rules();
        boolean one = isOne(as);
        if (read instanceof TypedPropertyAccess pa && pa.source() == v && (rules == null || rules.isEmpty())
                && SourceQueries.toOne(n) == one && SourceQueries.toOne(read) == one && declaresOne(pa) == one
                && kids.stream().allMatch(k -> isReadOffItsRows(k, value instanceof Mapped m ? m.rows() : null))) {
            return new TypedGraphTree(pa.property(), kids, key, List.of(), false, null, null, cls, rules, defects);
        }
        if (read == v) {
            return TypedGraphTree.of(key, over(v, v, as), cls, kids).written(cls, rules, defects);
        }
        ExprType text = new ExprType(Type.Primitive.STRING, as);
        if (!(Type.asClassType(n.info().type()) instanceof Type.ClassType)) {
            TypedSpec held = one || SourceQueries.toOne(n) ? n
                    : new TypedSerialize(n, List.of(), Optional.empty(), text);
            return TypedGraphTree.of(key, over(v, held, as), cls, kids).written(cls, rules, defects);
        }
        TypedSpec objects = new TypedSerialize(new TypedGraphFetch(n, kids, n.info(), false, cls, rules), kids,
                Optional.empty(), text);
        return TypedGraphTree.of(key, over(v, objects), cls, List.of()).written(cls, null, defects);
    }

    private static boolean isOne(Multiplicity m) {
        return m instanceof Multiplicity.Bounded b && b.isToOne();
    }

    private boolean declaresOne(TypedPropertyAccess read) {
        return !(Type.asClassType(read.source().info().type()) instanceof Type.ClassType of)
                || sources.ctx().findProperty(of.fqn(), read.property()).filter(p -> !isOne(p.multiplicity())).isEmpty();
    }

    /** Whether {@code node} is read off the rows its owner's property reaches, those {@code rows} tell of, with no value
     *  computed of them: a plain node, one that holds nothing, and an object written under a key whose own nodes all
     *  are. */
    private static boolean isReadOffItsRows(TypedGraphTree node, @com.legend.base.Nullable SourceRows rows) {
        TypedLambda value = node.value();
        if (value == null) {
            return rows == null || rows.reach(node.property());
        }
        return value.body().get(0) instanceof TypedCollection c && c.elements().isEmpty()
                || GraphEmission.ownObject(value) && (node.rules() == null || node.rules().isEmpty())
                && node.children().stream().allMatch(k -> isReadOffItsRows(k, rows));
    }

    /** The node of {@code property}, whose line is {@code []}: no value, and no object whatever its tree. */
    private static TypedGraphTree nothing(Property property, String key, TypedVariable v) {
        Type type = Type.asClassType(property.type()) instanceof Type.ClassType ? Type.Primitive.STRING
                : property.type();
        return TypedGraphTree.of(key, over(v, new TypedCollection(List.of(), new ExprType(type,
                isOne(property.multiplicity()) ? Multiplicity.Bounded.ZERO_ONE : Multiplicity.Bounded.ZERO_MANY))), null,
                List.of());
    }

    private static TypedLambda over(TypedVariable v, TypedSpec body) {
        return over(v, body, body.info().multiplicity());
    }

    /** {@code body} over {@code v}, declared to answer {@code values}. */
    private static TypedLambda over(TypedVariable v, TypedSpec body, Multiplicity values) {
        return new TypedLambda(List.of(v.name()), List.of(body), ExprType.one(new Type.FunctionType(
                List.of(new Type.Param(v.info().type(), v.info().multiplicity())),
                new Type.Param(body.info().type(), values))));
    }
}
