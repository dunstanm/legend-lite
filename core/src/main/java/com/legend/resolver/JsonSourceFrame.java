// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedIf;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSourceUrl;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.NotImplementedException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * THE JSON SOURCE FRAME (XStore leg §1, re-platformed by JAVA_EVICTION_PLAN
 * E3; onto the load by B2a, 2026-11-11, docs/DATA_DELIVERY_DESIGN_2026_11_10.md
 * §5): a {@code JsonModelConnection(class=C, url='data:application/json,…')}
 * realizes as the payload's {@code data:} source relation -- one row per
 * record holding its raw JSON text and its place ({@link TypedSourceUrl#ORDINAL});
 * the planner cuts the payload into its records and its database's dialect
 * reads them in the statement itself, one bound parameter or its own rows
 * ({@code planner.DataSources}; the JSON pass, 2026-11-11). The DATABASE does all
 * reading (every property binds as a typed variant extraction over the
 * {@code data} cell: registered {@code get} + the {@code to(@T)} cast +
 * {@code toOne}). The CLASS DECLARATION is the schema (model-driven DDL
 * discipline); class-typed properties contribute nothing (reads through them
 * keep their own walls).
 */
final class JsonSourceFrame {

    /** The hidden row-identity column (never a binding). */
    static final String FRAME_ORDINAL = com.legend.compiler.spec.typed.TypedSourceUrl.ORDINAL;

    private JsonSourceFrame() {
    }

    /** {@code ${var}} URL-template substitution from the let env (the
     * engine binds url parameters from in-scope query lets); a var whose
     * let is not a string LITERAL stays verbatim — its row is textual and
     * downstream filters treat it as data (loud divergence, never crash). */
    static Map<String, String> substituteUrlParams(Map<String, String> urls,
            Map<String, TypedSpec> letBindings) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var e : urls.entrySet()) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\\$\\{(\\w+)\\}").matcher(e.getValue());
            // StringBuffer, not StringBuilder: the StringBuilder overloads
            // of Matcher.appendReplacement/appendTail are Java 9 additions
            // that TeaVM's class library does not carry, and the planner
            // has to survive an ahead-of-time compile to WebAssembly. The
            // synchronisation costs nothing on a local that never escapes.
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                TypedSpec b = letBindings.get(m.group(1));
                m.appendReplacement(sb,
                        java.util.regex.Matcher.quoteReplacement(
                                b instanceof TypedCString cs
                                        ? cs.value() : m.group(0)));
            }
            m.appendTail(sb);
            out.put(e.getKey(), sb.toString());
        }
        return out;
    }

    /** {@code classFqn}'s frame over the JSON connection's {@code url}: the
     *  payload's {@code data:} source relation, each class property a typed
     *  read of a record's {@code data} cell. */
    static ClassSource frame(ModelContext ctx, String mappingFqn,
            String classFqn, String url, StoreResolver.Context context) {
        String prefix = "data:application/json,";
        if (!url.startsWith(prefix)) {
            throw new NotImplementedException("JsonModelConnection url for '"
                    + classFqn + "' is not a data:application/json literal —"
                    + " remote/parameterized sources are not supported yet");
        }
        var cls = ctx.findClass(classFqn).orElseThrow(() ->
                new IllegalStateException("resolver bug: JSON-sourced class '"
                        + classFqn + "' unknown to the model"));
        Type variant = new Type.ClassType(
                com.legend.compiler.element.type.PlatformTypes.VARIANT);
        var one = Multiplicity.Bounded.ONE;
        var zeroOne = Multiplicity.Bounded.ZERO_ONE;
        // one row per record: its RAW TEXT, a Variant cell the database parses,
        // and the HIDDEN ROW ORDINAL, its place in the payload: two sets
        // composed over the SAME frame read one table and correlate on it
        // (mixed-union per-member children, XSTORE_LEG design). Not a class
        // property: excluded from bindings, so no serialize leaf or query
        // read ever sees it. The payload's records are the planner's cut
        // (DataSources), loaded by the plan: never rows in the statement.
        Type.RelationType rowType = new Type.RelationType(List.of(
                new Type.Column("data", variant, one),
                new Type.Column(FRAME_ORDINAL, Type.Primitive.INTEGER, one)));
        ExprType rowInfo = new ExprType(rowType, one);
        TypedSpec pipeline = new TypedSourceUrl(url,
                new ExprType(Type.relation(rowType), one), true);
        String rowVar = "src_json";
        TypedSpec data = new TypedPropertyAccess(
                new TypedVariable(rowVar, rowInfo), "data",
                new ExprType(variant, one));
        // the STRING-key overload (real get.pure has two 2-arg forms:
        // String key and Integer index — audit slice 2 registered both)
        TypedFunction getFn = ctx.findFunction(com.legend.builtin.NativeFn.ResolverForm.VARIANT_GET.fqn())
                .stream()
                .filter(f -> f.parameters().size() == 2
                        && f.parameters().get(1).type()
                                == com.legend.compiler.element.type
                                        .Type.Primitive.STRING)
                .findFirst().orElseThrow(() -> new IllegalStateException(
                        "resolver bug: the String-key variant get overload"
                        + " is not in the catalog"));
        TypedFunction toOneFn = fn(ctx,
                com.legend.builtin.Pure.Lite.TRUST_ONE, 1);
        Map<String, TypedSpec> bindings = new LinkedHashMap<>();
        for (var p : cls.properties()) {
            // Variant IS a column carrier; other class-typed properties
            // contribute nothing (reads through them keep their own walls)
            if (Type.asClassType(p.type()) instanceof Type.ClassType ct
                    && !PlatformTypes.isVariant(ct)) {
                continue;
            }
            TypedSpec v = new TypedNativeCall(getFn, List.of(data,
                    new TypedCString(p.name(),
                            new ExprType(Type.Primitive.STRING, one))),
                    new ExprType(variant, zeroOne));
            if (p.multiplicity().isMany()) {
                bindings.put(p.name(), valuesOf(ctx, v, p.type()));
                continue;
            }
            if (!PlatformTypes.isVariant(p.type())) {
                // the platform's own to(@T) seam: -> becomes ->> + CAST
                v = new TypedCast(v, p.type(),
                        new ExprType(p.type(), zeroOne), TypedCast.PURE_CAST);
            }
            if (one.equals(p.multiplicity())) {
                // conform to the declared [1] BY EMISSION (toOne erases
                // value-wise in SQL — an absent key stays a NULL cell)
                v = new TypedNativeCall(toOneFn, List.of(v),
                        new ExprType(p.type(), one));
            }
            bindings.put(p.name(), v);
        }
        if (bindings.isEmpty()) {
            throw new NotImplementedException("JSON-sourced class '" + classFqn
                    + "' declares no scalar properties — nothing to realize");
        }
        return new ClassSource(mappingFqn, classFqn, "json", pipeline,
                rowVar, bindings, rowType, context);
    }

    /** The values a document gives a list property, {@code json}: an array's elements, or the one value written without
     *  its array, as the normalizer's own set of a JSON source reads it. */
    private static TypedSpec valuesOf(ModelContext ctx, TypedSpec json, Type element) {
        var one = Multiplicity.Bounded.ONE;
        TypedSpec isList = new TypedNativeCall(fn(ctx, com.legend.builtin.Pure.Lite.IS_KIND, 2),
                List.of(json, new TypedCString("list", new ExprType(Type.Primitive.STRING, one))),
                new ExprType(Type.Primitive.BOOLEAN, Multiplicity.Bounded.ZERO_ONE));
        ExprType many = new ExprType(element, Multiplicity.Bounded.ZERO_MANY);
        return new TypedIf(new TypedNativeCall(fn(ctx, com.legend.builtin.Pure.IS_TRUE__BOOLEAN_01.qualifiedName(), 1),
                        List.of(isList), new ExprType(Type.Primitive.BOOLEAN, one)),
                new TypedCast(json, element, many, com.legend.builtin.Pure.AT_VARIANT_CONVERT_TO_MANY.get(0)),
                java.util.Optional.of(new TypedNativeCall(
                        fn(ctx, com.legend.builtin.Pure.CONCATENATE__T_MANY__T_MANY.qualifiedName(), 2),
                        List.of(new TypedCast(json, element, new ExprType(element, Multiplicity.Bounded.ZERO_ONE),
                                TypedCast.PURE_CAST), new TypedCollection(List.of(), many)), many)), many);
    }

    private static TypedFunction fn(ModelContext ctx, String fqn, int arity) {
        List<TypedFunction> fns = ctx.findFunction(fqn).stream()
                .filter(f -> f.parameters().size() == arity).toList();
        if (fns.size() != 1) {
            throw new IllegalStateException("resolver bug: expected exactly"
                    + " one " + arity + "-arg '" + fqn + "' in the catalog,"
                    + " found " + fns.size());
        }
        return fns.get(0);
    }

    /** ONE from()-scope entry (StoreResolver.fromContext): the re-scoped
     * Context; the runtime rides ALONGSIDE an explicit mapping (a
     * self-sourced M2M's upstream dispatch needs the candidate set). */
    static StoreResolver.Context fromContext(
            com.legend.compiler.spec.typed.TypedFrom fr,
            StoreResolver.Context outer,
            java.util.Map<String, com.legend.compiler.spec.typed.TypedSpec>
                    letBindings) {
        if (fr.runtimeValue() != null) {
            throw com.legend.compiler.spec.typed.ExecutionContext.notKnown(fr.runtimeValue());
        }
        return scoped(fr, outer, letBindings).withExecutedExtent(fr.executedExtent())
                .withExtentFrame(fr.extentFrame());
    }

    /** {@code outer} as {@code fr} says otherwise. A runtime it names, declared or written as a value, stands alone:
     *  no model connection of the enclosing context's is read under it. */
    private static StoreResolver.Context scoped(com.legend.compiler.spec.typed.TypedFrom fr,
            StoreResolver.Context outer, Map<String, TypedSpec> letBindings) {
        Map<String, String> json = fr.jsonSources();
        boolean ownRuntime = json != null || fr.runtime().isPresent();
        if (!ownRuntime && fr.chainMappings() == null && fr.mapping().isEmpty()) {
            return outer;
        }
        return new StoreResolver.Context(
                fr.mapping().isPresent() ? fr.mapping().get().fullPath()
                        : fr.runtime().isPresent() ? null : outer.explicitMapping(),
                fr.runtime().isPresent() ? fr.runtime().get().fullPath() : outer.runtimeFqn(),
                ownRuntime || fr.chainMappings() != null ? fr.chainMappings() : outer.chainMappings(),
                json != null ? substituteUrlParams(json, letBindings) : ownRuntime ? null : outer.jsonSources(), null);
    }
}
