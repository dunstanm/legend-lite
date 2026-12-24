// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.resolver;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedClass;
import com.legend.compiler.element.TypedConstraint;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.CompiledFunction;
import com.legend.compiler.spec.typed.TypedGraphTree;
import com.legend.error.NotImplementedException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * One object of a checked graph fetch's tree, as legend-engine checks it (graphFetch_routing.pure's
 * {@code ensureConstraintsRequirementsForMappedProperties}, shared/constraints.pure's
 * {@code createLegacyAllConstraintsMethod}). The fetch reads what the constraints read as well as what the query wrote,
 * so it reaches objects the query never named, and those are checked too:
 * <ul>
 *   <li>a constraint whose property a set over a store does not map is not checked. A model-to-model set's is, the
 *       property missing (graphFetchInMemory.pure), which is not done: the constraint's own read refuses it;</li>
 *   <li>an object the query wrote is checked in full. One only the constraints reach is checked in full unless its class
 *       is already on the path from the root: then only by the constraints whose every property was read anyway.</li>
 * </ul>
 *
 * @param above   the classes on the path from the root to this object, its own left out
 * @param added   what the constraints above read of this object
 * @param written whether the query wrote this object; else its defects are answered and its value is not
 * @param many    whether a to-many property is on the path here
 * @param shared  whether two objects above may reach the same object here
 * @param bare    whether an object above was reached a second time, below which legend-engine reads nothing more
 */
record CheckedObject(Set<String> above, ConstraintReads added, boolean written, boolean many, boolean shared,
        boolean bare) {

    /** A constraint this object is checked by, and the class that declares it. */
    record Check(TypedConstraint constraint, String definer) {
    }

    /** What is checked of an object: its own constraints, and what is read of it in all. */
    record Checks(List<Check> own, ConstraintReads read) {
    }

    static CheckedObject root() {
        return new CheckedObject(Set.of(), new ConstraintReads(), true, false, false, false);
    }

    Checks checks(ClassSource cs, List<TypedGraphTree> tree, ModelContext ctx,
            Function<TypedConstraint, List<CompiledFunction>> bodies) {
        ConstraintReads read = added.copy();
        tree.stream().filter(t -> t.subTypeFqn() == null).forEach(t -> read.child(t.property()));
        boolean inFull = !bare && (written || !above.contains(cs.classFqn()));
        List<Check> all = declared(cs.classFqn(), ctx);
        List<ConstraintReads> needs = all.stream()
                .map(c -> ConstraintReads.of(bodies.apply(c.constraint()))).toList();
        List<Check> own = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            boolean here = inFull ? cs.over() != null || mapped(cs, needs.get(i), ctx) : read.contains(needs.get(i));
            if (here) {
                own.add(all.get(i));
            } else if (bare) {
                throw new NotImplementedException("a checked graph fetch reaches '" + cs.classFqn()
                        + "' below an object of a class it is already inside, without what the constraint '"
                        + all.get(i).constraint().name() + "' reads");
            }
        }
        if (inFull) {
            for (int i = 0; i < all.size(); i++) {
                if (own.contains(all.get(i))) {
                    read.add(needs.get(i));
                }
            }
        }
        return new Checks(own, read);
    }

    /** The object {@code property} of this one goes to, null where nothing at it or below it is checked. */
    @com.legend.base.Nullable CheckedObject child(String classFqn, String property, boolean writtenChild,
            ConstraintReads read, ModelContext ctx) {
        String target = ConstraintReads.targetOf(classFqn, property, ctx);
        if (target == null) {
            return null;
        }
        Set<String> path = new LinkedHashSet<>(above);
        path.add(classFqn);
        var end = ctx.findAssociationOf(classFqn, property).orElse(null);
        boolean ownedByOne = end != null
                && (end.property1().propertyName().equals(property) ? end.property2() : end.property1()).isToOne();
        boolean toMany = ctx.findProperty(classFqn, property).map(p -> !(p.multiplicity()
                instanceof com.legend.compiler.element.type.Multiplicity.Bounded b
                && Integer.valueOf(1).equals(b.upper()))).orElse(true);
        return new CheckedObject(path, read.childOrNone(property), writtenChild, many || toMany,
                shared || many && !ownedByOne, bare || !written && above.contains(classFqn));
    }

    /** Whether a constraint is declared on {@code classFqn} or on a class the fetch goes on to from it. */
    static boolean constrained(String classFqn, ConstraintReads read, List<TypedGraphTree> tree, ModelContext ctx) {
        if (!declared(classFqn, ctx).isEmpty()) {
            return true;
        }
        for (var e : read.children().entrySet()) {
            String target = ConstraintReads.targetOf(classFqn, e.getKey(), ctx);
            if (target != null && constrained(target, e.getValue(), List.of(), ctx)) {
                return true;
            }
        }
        for (TypedGraphTree t : tree) {
            String target = t.subTypeFqn() != null ? t.subTypeFqn()
                    : ConstraintReads.targetOf(classFqn, t.property(), ctx);
            if (target != null && constrained(target, new ConstraintReads(), t.children(), ctx)) {
                return true;
            }
        }
        return false;
    }

    /** The constraints an object of {@code classFqn} must hold: its supertypes', then its own. */
    static List<Check> declared(String classFqn, ModelContext ctx) {
        List<Check> supers = new ArrayList<>();
        ArrayDeque<String> work = new ArrayDeque<>(List.of(classFqn));
        Set<String> seen = new LinkedHashSet<>();
        List<Check> own = new ArrayList<>();
        while (!work.isEmpty()) {
            String fqn = work.poll();
            TypedClass c = seen.add(fqn) ? ctx.findClass(fqn).orElse(null) : null;
            if (c != null) {
                c.constraints().forEach(k -> (fqn.equals(classFqn) ? own : supers).add(new Check(k, fqn)));
                work.addAll(c.superClassFqns());
            }
        }
        supers.addAll(own);
        return supers;
    }

    private static boolean mapped(ClassSource cs, ConstraintReads need, ModelContext ctx) {
        return need.children().keySet().stream().allMatch(p -> cs.bindings().containsKey(p)
                || ctx.findAssociationOf(cs.classFqn(), p).isPresent()
                || Type.asClassType(ctx.findProperty(cs.classFqn(), p).orElseThrow().type()) instanceof Type.ClassType);
    }
}
