// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedNewInstance;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.CatalogFeature;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlType;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Variant/instance-literal SHAPE recognition for the {@link Lowerer} —
 * split from it purely by size (the file guardrail; the
 * Comparators/manyPropertyMap precedent). Pure static predicates and
 * rebuilds over the typed tree; no lowering state.
 */
final class VariantShapes {

    /** A comparison where one side rides the Any/JSON channel and the
     * other is a primitive LITERAL: the literal enters the channel
     * (to_json) — a bare VARCHAR would be parsed AS JSON by the engine
     * (getH2Versions' version cell against '1.4.200'). */
    static List<SqlExpr> alignLiteralToJson(List<TypedSpec> typed, List<SqlExpr> lowered) {
        for (int i = 0; i < 2; i++) {
            int j = 1 - i;
            if (isJson(lowered.get(i)) && !isJson(lowered.get(j))
                    && CastPolicy.literalish(typed.get(j))) {
                SqlExpr wrapped = SqlExpr.Call.of(SqlFn.TO_VARIANT, lowered.get(j));
                return i == 0 ? List.of(lowered.get(0), wrapped) : List.of(wrapped, lowered.get(1));
            }
        }
        return lowered;
    }

    private static boolean isJson(SqlExpr e) {
        return e.type() instanceof com.legend.sql.TypeFact.Typed t
                && t.type() == com.legend.sql.SqlType.Scalar.JSON;
    }

    private VariantShapes() {
    }

    /** An instance literal in relation position: {@code ^X(…)} or a collection of them. */
    static boolean isInstanceLiteral(TypedSpec source) {
        return source instanceof TypedNewInstance
                || (source instanceof TypedCollection c
                        && !c.elements().isEmpty()
                        && c.elements().stream().allMatch(e ->
                                e instanceof TypedNewInstance));
    }

    /**
     * The variant→class cast at the base of a property-access chain
     * ({@code to(@C).a.b} — every {@code source()} hop a property access),
     * or null when the chain roots elsewhere.
     */
    /** {@code $x.payload->get('person')->to(@Person)->isEmpty()}: EMPTINESS of a
     *  class conversion of a VARIANT. The conversion never materializes — the
     *  value is empty exactly when the JSON node is NULL (a missing key, a JSON
     *  null); the engine's DuckDB adapter passes these (PCT composition tests).
     *  The materialized to(@Class) VALUE stays its verbatim refusal (CastPolicy). */
    static boolean emptinessOverClassCast(com.legend.compiler.spec.typed.TypedNativeCall n) {
        return (Lowerer.isFamily(n, com.legend.builtin.Pure.AT_COLLECTION_IS_EMPTY) || Lowerer.isFamily(n, com.legend.builtin.Pure.AT_COLLECTION_IS_NOT_EMPTY))
                && n.args().size() == 1
                && n.args().get(0) instanceof TypedCast vc
                && variantCastBase(vc) == vc;
    }

    static SqlExpr emptiness(com.legend.compiler.spec.typed.TypedNativeCall n,
            java.util.function.Function<TypedSpec, SqlExpr> scalar) {
        TypedCast vc = (TypedCast) n.args().get(0);
        boolean none = Lowerer.isFamily(n, com.legend.builtin.Pure.AT_COLLECTION_IS_EMPTY);
        SqlExpr held = scalar.apply(vc.source());
        if (Stamps.isMany(vc)) {
            SqlExpr empty = Scalars.noElements(elements(held));
            return none ? empty : SqlExpr.Call.of(SqlFn.NOT, empty);
        }
        return SqlExpr.Call.of(none ? SqlFn.IS_NULL : SqlFn.IS_NOT_NULL, held);
    }

    static @com.legend.base.Nullable TypedCast variantCastBase(TypedSpec spec) {
        TypedSpec cur = spec;
        while (cur instanceof TypedPropertyAccess pa) {
            cur = pa.source();
        }
        if (cur instanceof TypedCast vc
                && vc.source().info().type() instanceof Type.ClassType vsrc
                && PlatformTypes.isVariant(vsrc)
                && vc.target() instanceof Type.ClassType vtgt
                && !PlatformTypes.isVariant(vtgt)) {
            return vc;
        }
        return null;
    }

    /** {@code p} read out of the document its base casts to a class ({@link #variantCastBase}): a field at each
     *  property, the same field of every element where a list is read through, the last one at its own type. */
    static SqlExpr read(TypedPropertyAccess p, Function<TypedSpec, SqlExpr> scalar,
            Function<Type, Optional<List<Type.Column>>> layout, Supplier<String> element) {
        Type leaf = p.info().type();
        if (leaf instanceof Type.ClassType lc && !PlatformTypes.isVariant(lc) && !PlatformTypes.isAny(lc)) {
            // a class-typed LEAF is the unsupported-column case: real relation runtime's verbatim rejection
            throw new ModelException(LegendCompileException.Phase.LOWER,
                    com.legend.error.CompileKind.TYPE_NOT_SUPPORTED_YET, List.of(lc.fqn()));
        }
        SqlType held = PureSql.type(leaf);
        java.util.ArrayDeque<TypedPropertyAccess> path = new java.util.ArrayDeque<>();
        TypedSpec base = p;
        while (base instanceof TypedPropertyAccess step) {
            path.addFirst(step);
            base = step.source();
        }
        SqlExpr value = scalar.apply(((TypedCast) base).source());
        SqlExpr list = null;
        String x = "";
        boolean absent = false;
        if (Stamps.isMany(base)) {
            list = elements(value);
            x = element.get();
            value = SqlExpr.Column.derived(null, x);
        }
        for (TypedPropertyAccess step : path) {
            // over a list, a read's own multiplicity is the list's: the class says the property's
            Multiplicity own = list == null ? step.info().multiplicity() : declared(step, layout);
            value = SqlExpr.Call.of(SqlFn.VARIANT_GET, value, new SqlExpr.StringLit(step.property()));
            if (!own.isMany()) {
                absent |= !Multiplicity.Bounded.ONE.equals(own);
                continue;
            }
            SqlExpr inner = step != p ? elements(value)
                    : listOf(value, new SqlExpr.Cast(value, held, SqlExpr.Reason.DECLARED),
                            new SqlExpr.Cast(value, new SqlType.Array(held), SqlExpr.Reason.DECLARED));
            list = list == null ? inner : each(list, x, inner, true);
            if (step == p) {
                return list;
            }
            x = element.get();
            value = SqlExpr.Column.derived(null, x);
            absent = false;
        }
        SqlExpr one = new SqlExpr.Cast(value, held, SqlExpr.Reason.DECLARED);
        if (list == null) {
            return one;
        }
        // an element without the property has no value of it
        return absent ? new SqlExpr.CompactList(each(list, x, one, false)) : each(list, x, one, false);
    }

    private static Multiplicity declared(TypedPropertyAccess read, Function<Type, Optional<List<Type.Column>>> layout) {
        Type owner = read.source().info().type();
        return layout.apply(owner).orElse(List.of()).stream()
                .filter(c -> c.name().equals(read.property())).findFirst().map(Type.Column::multiplicity)
                .orElseThrow(() -> new NotImplementedException(CatalogFeature.M2M_TRANSFORM_OVER_TO_MANY,
                        "'" + read.property() + "' of '" + owner.typeName() + "', an association's end, read through a list of a JSON document is not supported yet"));
    }

    private static SqlExpr elements(SqlExpr document) {
        return listOf(document, document, SqlExpr.Call.of(SqlFn.VARIANT_ELEMENTS, document));
    }

    /** What {@code document} holds where a list is declared: {@code array}'s elements, or the {@code one} value it is,
     *  which legend-engine's reader takes for a list of one. Nothing, or a JSON null, is {@code array}'s to answer. */
    private static SqlExpr listOf(SqlExpr document, SqlExpr one, SqlExpr array) {
        SqlExpr kind = SqlExpr.Call.of(SqlFn.JSON_TYPE, document);
        SqlExpr listed = SqlExpr.Call.of(SqlFn.OR, CanonicalRenderSql.isKind(kind, com.legend.sql.JsonKind.ARRAY),
                CanonicalRenderSql.isKind(kind, com.legend.sql.JsonKind.NULL));
        return new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.NOT, listed),
                ListEncodings.ofOne(one))), array, SqlExpr.Reason.CARRIER);
    }

    private static SqlExpr each(SqlExpr list, String x, SqlExpr value, boolean lists) {
        return ListEncodings.map(list, new SqlExpr.Lambda(List.of(x), value), false, false, false, lists);
    }

    /** Rebuild a pair struct with fields COERCED to the LUB's slots (Any -> variant). */
    static SqlExpr pairToLub(SqlExpr pair, Type own, Type.GenericType lub) {
        String[] names = {"first", "second"};
        List<SqlExpr.StructLit.Field> fields = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            SqlExpr f = SqlExpr.StructGet.of(pair, names[i]);
            Type lubArg = lub.arguments().get(i);
            Type ownArg = own instanceof Type.GenericType og && og.arguments().size() == 2
                    ? og.arguments().get(i) : null;
            if (lubArg instanceof Type.ClassType lc
                    && PlatformTypes.isAny(lc)
                    && (ownArg == null || !(ownArg instanceof Type.ClassType oc
                            && PlatformTypes.isAny(oc)))) {
                f = SqlExpr.Call.of(SqlFn.TO_VARIANT, f);
            }
            fields.add(new SqlExpr.StructLit.Field(names[i], f));
        }
        return new SqlExpr.StructLit(fields);
    }
}
