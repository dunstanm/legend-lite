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
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedPackageableRef;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSortBy;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.CatalogFeature;
import com.legend.error.NotImplementedException;

import java.util.List;
import java.util.function.Function;

/**
 * Chain-shape normalizations the resolver applies BEFORE object-space
 * resolution (group F burn, 2026-09-02) — two pure rewrites the engine's
 * own mapping-metamodel bodies need:
 *
 * <ul>
 *   <li><b>{@code last()} over a sorted chain</b> is {@code first()} over
 *   the same chain sorted the other way: the nearest {@code sortBy} below
 *   (through the row-preserving filter / cast wrappers) flips direction and
 *   the call becomes the first-like row-count op the pipeline already
 *   lowers ({@code LIMIT 1}). A {@code last()} with no sort beneath stays
 *   as written — the resolver's loud wall, never an arbitrary row.</li>
 *   <li><b>Element identity equality</b>: {@code $x.cls == SomeElement}
 *   where the property is class-typed (a row) and the other side is a
 *   REFERENCE to a tracked, system-mapped element (D3) compares the D2
 *   identities — the row's primary-key pseudo-binding read against the
 *   reference's path literal ({@code elementToPath} on both sides, folded
 *   here). Pure's instance equality over metamodel elements IS identity.</li>
 * </ul>
 */
public final class ChainNormalizer {

    private ChainNormalizer() {
    }

    private static final String LAST_FQN = "meta::pure::functions::collection::last";

    static TypedSpec normalize(TypedSpec stmt, ModelContext ctx,
            Function<TypedPackageableRef, java.util.Optional<String>> trackedElementClass) {
        return stmt.rewriteNodes(n -> true, n -> normalized(n, ctx, trackedElementClass));
    }

    /** {@code r}, its children normalized. */
    private static TypedSpec normalized(TypedSpec r, ModelContext ctx,
            Function<TypedPackageableRef, java.util.Optional<String>> trackedElementClass) {
        if (r instanceof TypedNativeCall c && c.args().size() == 1
                && LAST_FQN.equals(c.callee().qualifiedName())) {
            TypedSpec flipped = flipNearestSort(c.args().get(0));
            if (flipped != null) {
                return new TypedNativeCall(oneArgCallee(ctx,
                        "meta::pure::functions::collection::first"),
                        List.of(flipped), c.info());
            }
        }
        if (r instanceof TypedNativeCall c && c.args().size() == 2
                && Comparisons.EQUAL.contains(c.callee().id())) {
            TypedSpec a = c.args().get(0);
            TypedSpec b = c.args().get(1);
            TypedSpec rw = identityEquality(c, a, b, ctx, trackedElementClass);
            if (rw == null) {
                rw = identityEquality(c, b, a, ctx, trackedElementClass);
            }
            if (rw != null) {
                return rw;
            }
        }
        return r;
    }

    /**
     * A query over stored objects without the {@code toOneMany()} calls on them and on what it reads off them: inside a
     * store query the call says how many values are expected and checks nothing, as {@code toOne()} does. One over
     * values the query itself wrote keeps its check.
     */
    static TypedSpec withoutToOneMany(TypedSpec query, ModelContext ctx) {
        return query.rewriteNodes(n -> true, n -> {
            if (!(n instanceof TypedNativeCall c) || c.args().isEmpty() || !fromAnObject(c.args().get(0))) {
                return n;
            }
            if (Pure.AT_MULTIPLICITY_TO_ONE_MANY.contains(c.callee().id())) {
                return c.args().get(0);
            }
            if ((Pure.AT_COLLECTION_EXISTS.contains(c.callee().id()) || Pure.AT_COLLECTION_FOR_ALL.contains(c.callee().id()))
                    && isOneValueAnObject(c.args().get(0), ctx)) {
                throw new NotImplementedException(CatalogFeature.EXISTS_OVER_TO_MANY, "exists() and forAll() over the"
                        + " values of a property that holds one an object are not supported yet: ask the objects"
                        + " themselves, as $x.tasks->exists(t|$t.title == 'a')");
            }
            return n;
        });
    }

    /** Whether {@code n} reads a property that holds at most one plain value in each object, however many are reached: its
     *  values are a joined row each, never a list. */
    private static boolean isOneValueAnObject(TypedSpec n, ModelContext ctx) {
        return switch (n) {
            case TypedPropertyAccess pa -> Type.asClassType(pa.info().type()) == null
                    && Type.asClassType(pa.source().info().type()) instanceof Type.ClassType owner
                    && ctx.findProperty(owner.fqn(), pa.property()).filter(p -> !p.multiplicity().isMany()).isPresent();
            case com.legend.compiler.spec.typed.TypedMap m -> isOneValueAnObject(m.mapper().body().getLast(), ctx);
            case TypedFilter f -> isOneValueAnObject(f.source(), ctx);
            default -> false;
        };
    }

    /** Whether the values of {@code n} are stored objects, or are read off one: a list in the query is neither, whatever
     *  its elements or a condition read. */
    private static boolean fromAnObject(TypedSpec n) {
        return switch (n) {
            case com.legend.compiler.spec.typed.TypedGetAll ignored -> true;
            case com.legend.compiler.spec.typed.TypedVariable v -> Type.asClassType(v.info().type()) != null;
            case com.legend.compiler.spec.typed.TypedIf i -> fromAnObject(i.thenBranch())
                    && i.elseBranch().map(ChainNormalizer::fromAnObject).orElse(true);
            case com.legend.compiler.spec.typed.TypedCollection ignored -> false;
            // a function of a list hands its elements on; one of a value computes its own
            case TypedNativeCall c -> !c.args().isEmpty()
                    && c.callee().parameters().get(0).multiplicity().isMany() && fromAnObject(c.args().get(0));
            default -> !n.children().isEmpty() && fromAnObject(n.children().get(0));
        };
    }

    /** {@code n} with its nearest sortBy (through filter / cast) reversed;
     * null when no sort is beneath. */
    private static @com.legend.base.Nullable TypedSpec flipNearestSort(TypedSpec n) {
        return switch (n) {
            case TypedSortBy sb -> new TypedSortBy(sb.source(), sb.key(),
                    !sb.ascending(), sb.keyAlias(), sb.info());
            case TypedFilter f -> {
                TypedSpec inner = flipNearestSort(f.source());
                yield inner == null ? null
                        : f.rebuilt(inner, f.predicate(), f.info());
            }
            case TypedCast tc -> {
                TypedSpec inner = flipNearestSort(tc.source());
                yield inner == null ? null : tc.withChildren(List.of(inner));
            }
            // a navigation preserves its source's order (pure map/flatten)
            case TypedPropertyAccess pa -> {
                TypedSpec inner = flipNearestSort(pa.source());
                yield inner == null ? null : pa.withChildren(List.of(inner));
            }
            default -> null;
        };
    }

    /** {@code equal(<class-typed row read>, <tracked element reference>)}
     * as key-equality; null when the pair is not that shape. */
    private static @com.legend.base.Nullable TypedSpec identityEquality(TypedNativeCall eq,
            TypedSpec row, TypedSpec ref, ModelContext ctx,
            Function<TypedPackageableRef, java.util.Optional<String>> trackedElementClass) {
        // the row read's class: bare or parameterized (the spec's
        // SetImplementation.class is Class<Any> — Type.classFqn)
        // a SINGLE-ELEMENT pick around the read (toOne / first / at(0) —
        // the system functions' `.resolved->toOne()`, a test's `->at(0)`)
        // is the read itself for identity: the rewrite yields one boolean
        // per picked row, and a many-row pick stays loud downstream (the
        // condition egress demands exactly one)
        row = unwrapSinglePick(row);
        if (!(row instanceof TypedPropertyAccess) && ref instanceof TypedPackageableRef gpr) {
            return keyIdentity(eq, row, gpr, ctx, trackedElementClass);
        }
        String rowCls = row instanceof TypedPropertyAccess rpa
                ? Type.classFqn(rpa.info().type()) : null;
        if (!(ref instanceof TypedPackageableRef pr)
                || !(row instanceof TypedPropertyAccess pa)
                || rowCls == null) {
            return null;
        }
        String refCls = trackedElementClass.apply(pr).orElse(null);
        // a CLASS reference is typed Class<X> (Typer.classReference); its
        // element is a Class row when the Class metaclass is seeded
        if (refCls == null && pr.info().type() instanceof Type.GenericType g
                && com.legend.compiler.element.type.PlatformTypes.isClassMetaclass(g)
                && ctx.tracksClassifier(com.legend.compiler.element.type.PlatformTypes.CLASS_METACLASS)) {
            refCls = com.legend.compiler.element.type.PlatformTypes.CLASS_METACLASS;
        }
        if (refCls == null || !(ctx.isSubtype(refCls, rowCls)
                || ctx.isSubtype(rowCls, refCls))) {
            return null;
        }
        // the navigation's FOREIGN-KEY IDENTITY pseudo-binding (registered
        // by ClassSources when the slot's join is one equality on the
        // target's key) — a plain row read, so it resolves in every scope;
        // an unregisterable slot stays the loud "not mapped" wall
        ExprType str = new ExprType(Type.Primitive.STRING, Multiplicity.Bounded.ONE);
        TypedSpec keyRead = new TypedPropertyAccess(pa.source(),
                com.legend.model.ClassMapping.foreignKeyBinding(pa.property()), str);
        return new TypedNativeCall(eq.callee(),
                List.of(keyRead, new TypedCString(pr.fullPath(), str)), eq.info(), null);
    }

    /** {@code equal(<element-typed class query>, <tracked element reference>)}
     * for a query that is NOT a navigation read (a union of guarded if
     * branches, a filtered extent): identity is the KEY — the query's
     * instances mapped to their primary-key pseudo-binding (every class
     * source registers it), the one instance's key against the reference's
     * path. Null when the pair is not that shape or the metaclass has no
     * single key column. */
    private static @com.legend.base.Nullable TypedSpec keyIdentity(TypedNativeCall eq,
            TypedSpec row, TypedPackageableRef pr, ModelContext ctx,
            Function<TypedPackageableRef, java.util.Optional<String>> trackedElementClass) {
        String rowCls = Type.classFqn(row.info().type());
        String refCls = trackedElementClass.apply(pr).orElse(null);
        if (rowCls == null || refCls == null || !(ctx.isSubtype(refCls, rowCls)
                || ctx.isSubtype(rowCls, refCls))) {
            return null;
        }
        var md = ctx.findMapping(com.legend.builtin.SystemMetamodel.MAPPING_FQN).orElse(null);
        List<String> pk = md == null ? List.of()
                : md.bindings().ofClass(refCls).stream().findFirst()
                        .map(com.legend.model.MappingDefinition.ClassBinding::primaryKeyColumns)
                        .orElse(List.of());
        if (pk.size() != 1) {
            return null;
        }
        var one = Multiplicity.Bounded.ONE;
        ExprType str = new ExprType(Type.Primitive.STRING, one);
        Type elem = row.info().type();
        String v = "_idk";
        TypedSpec keyRead = new TypedPropertyAccess(
                new com.legend.compiler.spec.typed.TypedVariable(v, new ExprType(elem, one)),
                com.legend.model.ClassMapping.primaryKeyBinding(pk.get(0)), str);
        var keys = new com.legend.compiler.spec.typed.TypedMap(row,
                new com.legend.compiler.spec.typed.TypedLambda(List.of(v), List.of(keyRead),
                        new ExprType(new Type.FunctionType(List.of(new Type.Param(elem, one)),
                                new Type.Param(Type.Primitive.STRING, one)), one)),
                new ExprType(Type.Primitive.STRING, Multiplicity.Bounded.ZERO_MANY));
        TypedSpec key = new TypedNativeCall(oneArgCallee(ctx,
                "meta::pure::functions::multiplicity::toOne"), List.of(keys), str);
        return new TypedNativeCall(eq.callee(),
                List.of(key, new TypedCString(pr.fullPath(), str)), eq.info(), null);
    }

    /** {@code equal(a, b)} as the identity condition of two element-typed
     *  sides — minted HERE (a compiler layer) for the verdict layer's
     *  {@code assertIs} arm; the normalizer's own identity rewrite then
     *  turns it into the key compare. */
    public static TypedSpec identityCondition(ModelContext ctx, TypedSpec a, TypedSpec b) {
        var eqFns = ctx.findFunction("meta::pure::functions::boolean::equal")
                .stream().filter(f -> f.parameters().size() == 2).toList();
        if (eqFns.size() != 1) {
            throw new IllegalStateException("resolver bug: expected one 2-arg boolean::equal");
        }
        return new TypedNativeCall(eqFns.get(0), List.of(a, b),
                new ExprType(Type.Primitive.BOOLEAN, Multiplicity.Bounded.ONE));
    }

    private static TypedSpec unwrapSinglePick(TypedSpec n) {
        while (n instanceof TypedNativeCall c && !c.args().isEmpty()) {
            // as its code wrote it (TypedNativeCall.writtenId: legend-engine's toOne with no check is a toOne; L4, 2026-12-02)
            com.legend.model.FunctionId key = c.writtenId();
            boolean pick = (Pure.AT_MULTIPLICITY_TO_ONE.contains(key) && c.args().size() == 1)
                    || ((Pure.AT_RELATION_FIRST.contains(key) || Pure.AT_COLLECTION_FIRST.contains(key)) && c.args().size() == 1)
                    // distinctness does not change WHICH elements: identity-preserving
                    || (Comparisons.REMOVE_DUPLICATES.contains(key) && c.args().size() == 1)
                    || (Pure.AT_COLLECTION_AT.contains(key) && c.args().size() == 2
                            && c.args().get(1) instanceof com.legend.compiler.spec.typed.TypedCInteger i
                            && i.value().longValue() == 0);
            if (!pick) {
                break;
            }
            n = c.args().get(0);
        }
        return n;
    }

    /** The one-parameter registration of a collection native by FQN. */
    static TypedFunction oneArgCallee(ModelContext ctx, String fqn) {
        var fns = ctx.findFunction(fqn).stream()
                .filter(f -> f.parameters().size() == 1).toList();
        if (fns.size() != 1) {
            throw new IllegalStateException("resolver bug: expected one 1-arg " + fqn);
        }
        return fns.get(0);
    }
}
