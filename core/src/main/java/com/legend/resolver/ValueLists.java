// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.builtin.Comparisons;
import com.legend.builtin.Pure;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedGroupBy;
import com.legend.compiler.spec.typed.TypedIf;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedMap;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedProject;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSortBy;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.compiler.spec.typed.VarUse;
import com.legend.error.CatalogFeature;
import com.legend.error.NotImplementedException;
import com.legend.model.FunctionId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

/**
 * A query's reads of a whole list of values that is gathered through joins ({@code tags: @Person_Tag | TAG.NAME}). Read
 * in the object's own row the joined rows would repeat the object, so each such read is said as an aggregate over the
 * list's rows, which stand as a navigation of the object's ({@link SyntheticHeads#parkValues}): {@code count} as it is,
 * {@code isEmpty}, {@code exists}, {@code forAll} and the memberships as the count of the values they ask for. A list
 * read as a column of its own is left to the join.
 */
final class ValueLists {

    private static final String ROW = "_each";

    private final ModelContext ctx;
    private final AssociationJoins assocMaterial;
    private final Callees callees;

    ValueLists(ModelContext ctx, AssociationJoins assocMaterial) {
        this.ctx = ctx;
        this.assocMaterial = assocMaterial;
        this.callees = new Callees(ctx);
    }

    /** A chain over the objects of {@code cs}, its reads of whole lists said over their rows: its operations in place,
     *  and its last one, {@code top}. */
    TypedSpec gathered(List<TypedSpec> ops, TypedSpec top, ClassSource cs) {
        ops.replaceAll(op -> gathered(op, cs));
        return gathered(top, cs);
    }

    private TypedSpec gathered(TypedSpec op, ClassSource cs) {
        return op instanceof TypedFilter || op instanceof TypedSortBy || op instanceof TypedProject
                || op instanceof TypedGroupBy
                ? SyntheticHeads.rebuildChildren(op, c -> c instanceof TypedLambda l && l.parameters().size() == 1
                        ? l.mapChildren(b -> in(b, l.parameters().get(0), cs)) : c)
                : op;
    }

    /** The value of one element where a {@code map} runs over the list. */
    static TypedSpec eachMapped(ModelContext ctx, TypedSpec n) {
        TypedSpec each = n.mapChildren(c -> eachMapped(ctx, c));
        return each instanceof TypedMap m && applies(m.mapper()) ? applied(m, new Callees(ctx).isNotEmpty()) : each;
    }

    /** Whether {@code n} reads one joined row and nothing else of the object's row, and has no value where that row is
     *  missing: each function on the way to a column of it takes exactly one value. */
    static boolean noneOfNoRow(TypedSpec n, String objectRow) {
        if (n instanceof TypedPropertyAccess column && column.source() instanceof TypedPropertyAccess joined) {
            return joined.source() instanceof TypedVariable v && v.name().equals(objectRow);
        }
        if (!(n instanceof TypedNativeCall c)) {
            return false;
        }
        boolean read = false;
        for (int i = 0; i < c.args().size(); i++) {
            if (VarUse.reads(c.args().get(i), objectRow)) {
                boolean one = Pure.isToOneCall(c.callee().qualifiedName()) || i < c.callee().parameters().size()
                        && Multiplicity.Bounded.ONE.equals(c.callee().parameters().get(i).multiplicity());
                if (!one || !noneOfNoRow(c.args().get(i), objectRow)) {
                    return false;
                }
                read = true;
            }
        }
        return read;
    }

    private static boolean applies(TypedLambda f) {
        return f.parameters().size() == 1 && f.body().size() == 1;
    }

    private static TypedSpec applied(TypedMap m, TypedFunction holdsAValue) {
        return Substitution.appliedWhereItHoldsAValue(m, applied(m.mapper(), m.source()), holdsAValue);
    }

    private static TypedSpec applied(TypedLambda f, TypedSpec value) {
        return Substitution.inlineParam(f.body().get(0), f.parameters().get(0), value);
    }

    private TypedSpec in(TypedSpec n, String object, ClassSource cs) {
        if (n instanceof TypedLambda l && l.parameters().contains(object)) {
            return n;
        }
        UnaryOperator<TypedSpec> below = c -> in(c, object, cs);
        TypedSpec said = n instanceof TypedNativeCall c && !c.args().isEmpty() ? said(c, object, cs, below) : null;
        return said != null ? said : n.mapChildren(below);
    }

    /** A call over a whole list, or null where it is over none. */
    private @com.legend.base.Nullable TypedSpec said(TypedNativeCall c, String object, ClassSource cs,
            UnaryOperator<TypedSpec> below) {
        FunctionId f = c.callee().id();
        boolean member = Comparisons.CONTAINS.contains(f) || Comparisons.IN.contains(f);
        boolean asks = Pure.AT_COLLECTION_EXISTS.contains(f) || Pure.AT_COLLECTION_FOR_ALL.contains(f);
        boolean aggregates = CorrelatedSubselects.isAggregate(c);
        boolean empty = Pure.AT_COLLECTION_IS_EMPTY.contains(f);
        Values list = member || asks || aggregates || empty || Pure.AT_COLLECTION_IS_NOT_EMPTY.contains(f)
                ? values(c.args().get(Comparisons.IN.contains(f) ? 1 : 0), object, cs) : null;
        // over objects the query names itself, the other reads have their own forms: a join, a grouped subselect
        if (list != null && list.ofObjects() && !(asks || aggregates && list.computed() || member && list.further())) {
            return null;
        }
        if (list == null) {
            for (int i = 0; i < c.args().size(); i++) {
                Values whole = takesTheWhole(c, i) ? values(c.args().get(i), object, cs) : null;
                if (whole != null && !whole.ofObjects()) {
                    throw new NotImplementedException(CatalogFeature.JOIN_CHAIN, "'" + c.callee().qualifiedName()
                            + "' of a list of values that is gathered through joins is not supported yet");
                }
            }
            return null;
        }
        if (aggregates) {
            List<TypedSpec> args = new ArrayList<>(c.args().stream().map(below).toList());
            args.set(0, list.read());
            return c.withChildren(args);
        }
        if (member) {
            TypedSpec sought = c.args().get(Comparisons.IN.contains(f) ? 0 : 1);
            return not(none(list.where(call(java.util.Objects.requireNonNull(callees.equalities(), "equal").of()
                    .apply(f), list.each(), sought))));
        }
        if (!asks) {
            return empty ? none(list) : not(none(list));
        }
        TypedSpec holds = applied((TypedLambda) c.args().get(1), list.each());
        return Pure.AT_COLLECTION_EXISTS.contains(f) ? not(none(list.where(holds))) : none(list.where(not(holds)));
    }

    /** Whether {@code c} reads whole a list of {@code object}'s that is gathered through joins. */
    static boolean readsWhole(ModelContext ctx, TypedNativeCall c, String object, ClassSource cs) {
        for (int i = 0; i < c.args().size(); i++) {
            TypedSpec list = c.args().get(i);
            while (list instanceof TypedFilter || list instanceof TypedMap) {
                list = list instanceof TypedFilter f ? f.source() : ((TypedMap) list).source();
            }
            List<String> path = Substitution.pathOf(list, object);
            if (path != null && !path.isEmpty() && takesTheWhole(c, i) && value(ctx, cs, path) != null) {
                return true;
            }
        }
        return false;
    }

    /** Whether the call reads argument {@code i} as a collection; its first or only element is the row's own. */
    private static boolean takesTheWhole(TypedNativeCall c, int i) {
        return i < c.callee().parameters().size()
                && !(c.callee().parameters().get(i).multiplicity() instanceof Multiplicity.Bounded one && one.isToOne())
                && !Pure.isToOneCall(c.callee().qualifiedName()) && !Pure.AT_COLLECTION_FIRST.contains(c.callee().id());
    }

    private TypedSpec none(Values list) {
        return call(java.util.Objects.requireNonNull(callees.equal(), "equal"),
                new TypedNativeCall(callees.count(), List.of(list.read()), ExprType.one(Type.Primitive.INTEGER)),
                new TypedCInteger(0L, ExprType.one(Type.Primitive.INTEGER)));
    }

    private TypedSpec not(TypedSpec condition) {
        return call(callees.bool("not"), condition);
    }

    private static TypedSpec call(TypedFunction f, TypedSpec... args) {
        return new TypedNativeCall(f, List.of(args), ExprType.one(Type.Primitive.BOOLEAN));
    }

    /** A list's {@code rows}, a navigation of the object's, and one row's value: the {@code property} of the row
     *  itself, or what the query makes of it. {@code ofObjects}: the rows are associated objects, whose own property the
     *  list is of. */
    private record Values(TypedSpec rows, TypedPropertyAccess property, TypedSpec each, boolean ofObjects) {

        boolean computed() {
            return each != property;
        }

        /** Whether the rows are another object's than the query's own. */
        boolean further() {
            return rows instanceof TypedPropertyAccess p && p.source() instanceof TypedPropertyAccess;
        }

        /** The list, as an aggregate reads it. */
        TypedSpec read() {
            Multiplicity all = Multiplicity.Bounded.ZERO_MANY;
            if (!computed()) {
                return new TypedPropertyAccess(rows, property.property(), new ExprType(property.info().type(), all));
            }
            Type.Param row = new Type.Param(rows.info().type(), Multiplicity.Bounded.ONE);
            Type.Param value = new Type.Param(each.info().type(), each.info().multiplicity());
            return new TypedMap(rows, new TypedLambda(List.of(ROW), List.of(each),
                    new ExprType(new Type.FunctionType(List.of(row), value), Multiplicity.Bounded.ONE)),
                    new ExprType(each.info().type(), all));
        }

        Values with(TypedSpec value) {
            return new Values(rows, property, value, ofObjects);
        }

        /** The values {@code condition} holds for. */
        Values where(TypedSpec condition) {
            return with(new TypedIf(condition, each, Optional.empty(),
                    new ExprType(each.info().type(), Multiplicity.Bounded.ZERO_ONE)));
        }
    }

    private @com.legend.base.Nullable Values values(TypedSpec n, String object, ClassSource cs) {
        if (n instanceof TypedCollection one && one.elements().size() == 1) {
            return values(one.elements().get(0), object, cs);
        }
        if (n instanceof TypedFilter f && applies(f.predicate())) {
            Values list = values(f.source(), object, cs);
            return list == null ? null : list.where(applied(f.predicate(), list.each()));
        }
        if (n instanceof TypedMap m && applies(m.mapper())
                && !(Type.asClassType(m.mapper().body().get(0).info().type()) instanceof Type.ClassType)) {
            Values list = values(m.source(), object, cs);
            return list == null ? null
                    : list.with(applied(new TypedMap(list.each(), m.mapper(), m.info()), callees.isNotEmpty()));
        }
        // the property, below the embedded objects it is in, of the object or of the one a navigation leads to
        List<String> inside = new ArrayList<>();
        TypedSpec from = n;
        while (from instanceof TypedPropertyAccess p) {
            inside.add(0, SyntheticHeads.realHead(p.property()));
            from = p.source();
            ClassSource owner = owner(from, object, cs);
            TypedSpec value = owner == null ? null : value(ctx, owner, inside);
            if (owner != null && value != null) {
                String property = inside.get(inside.size() - 1);
                Type row = new Type.ClassType(owner.classFqn());
                return rowsOf(new TypedPropertyAccess(from, assocMaterial.synthetics().parkValues(property,
                                eachMapped(ctx, value)), new ExprType(row, Multiplicity.Bounded.ZERO_MANY)),
                        property, n.info().type());
            }
        }
        return n instanceof TypedPropertyAccess p ? ofObjects(p, object) : null;
    }

    private static Values rowsOf(TypedSpec rows, String property, Type element) {
        TypedPropertyAccess value = new TypedPropertyAccess(new TypedVariable(ROW, ExprType.one(rows.info().type())),
                property, new ExprType(element, Multiplicity.Bounded.ZERO_ONE));
        return new Values(rows, value, value, false);
    }

    /** The one value {@code n} reads of each object of a to-many navigation of {@code object}'s, or of the one object
     *  it leads to. */
    private @com.legend.base.Nullable Values ofObjects(TypedPropertyAccess n, String object) {
        if (n.info().type() instanceof Type.ClassType || !toOne(n)) {
            return null;
        }
        List<String> path = Substitution.pathOf(n.source(), object);
        if (path == null || path.isEmpty() || path.size() > 2 || !(n.source() instanceof TypedPropertyAccess objects)
                || toOne(objects) || objects.source().info().multiplicity().isMany()) {
            return null;
        }
        TypedPropertyAccess value = new TypedPropertyAccess(new TypedVariable(ROW, ExprType.one(objects.info().type())),
                n.property(), new ExprType(n.info().type(), Multiplicity.Bounded.ZERO_ONE));
        return new Values(objects, value, value, true);
    }

    private boolean toOne(TypedPropertyAccess read) {
        return read.source().info().type() instanceof Type.ClassType owner
                && ctx.findProperty(owner.fqn(), SyntheticHeads.realHead(read.property())).map(p -> p.multiplicity())
                        .filter(m -> m instanceof Multiplicity.Bounded one && one.isToOne()).isPresent();
    }

    /** What the object {@code n} is read through; null where {@code n} is not one object. */
    private @com.legend.base.Nullable ClassSource owner(TypedSpec n, String object, ClassSource cs) {
        if (n instanceof TypedVariable v) {
            return v.name().equals(object) ? cs : null;
        }
        List<String> path = Substitution.pathOf(n, object);
        if (path == null || !(n.info().multiplicity() instanceof Multiplicity.Bounded one && one.isToOne())) {
            return null;
        }
        ClassSource at = cs;
        for (String step : path) {
            at = at == null ? null : assocMaterial.targetOf(at, step);
        }
        return at;
    }

    /** One row's value of the list {@code path} leads to inside an object, or null where it leads to none. */
    private static @com.legend.base.Nullable TypedSpec value(ModelContext ctx, ClassSource owner, List<String> path) {
        String in = owner.classFqn();
        TypedSpec binding = owner.bindings().get(SyntheticHeads.realHead(path.get(0)));
        for (String step : path.subList(1, path.size())) {
            var part = Substitution.embeddedPartialOf(binding);
            if (part == null) {
                return null;
            }
            in = part.classFqn();
            binding = part.properties().get(step);
        }
        String property = path.get(path.size() - 1);
        return binding == null || InnerDemand.valueListSlots(owner, ctx, in, property, binding).isEmpty() ? null
                : binding instanceof TypedNativeCall w && w.args().size() == 1
                        && Pure.isToOneCall(w.callee().qualifiedName()) ? w.args().get(0) : binding;
    }
}
