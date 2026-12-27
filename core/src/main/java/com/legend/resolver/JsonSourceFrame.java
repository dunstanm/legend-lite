// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.Property;
import com.legend.compiler.element.TypedClass;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedCollectionRelation;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedFuncCol;
import com.legend.compiler.spec.typed.TypedGetAll;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedNavigate;
import com.legend.compiler.spec.typed.TypedProject;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSourceUrl;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedTypeRef;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.NotImplementedException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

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
 * discipline). An object, or a list of them, that a record holds under a
 * class-typed property is a frame of its own, one row an object ({@link #held}),
 * and the property a step to it as a mapping's join is, so whatever reads a join
 * reads it. A file's records have no place to find them by, and no frames below.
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
        boolean payload = url.startsWith("data:application/json,");
        if (!payload && !url.startsWith("file:")) {
            throw new NotImplementedException("JsonModelConnection url for '"
                    + classFqn + "' is not a data:application/json literal or a file —"
                    + " remote/parameterized sources are not supported yet");
        }
        TypedClass cls = ctx.findClass(classFqn).orElseThrow(() -> new IllegalStateException(
                "resolver bug: JSON-sourced class '" + classFqn + "' unknown to the model"));
        Type variant = new Type.ClassType(PlatformTypes.VARIANT);
        var one = Multiplicity.Bounded.ONE;
        // one row per record: its RAW TEXT, a Variant cell the database parses,
        // and the HIDDEN ROW ORDINAL, its place in the payload: two sets
        // composed over the SAME frame read one table and correlate on it
        // (mixed-union per-member children, XSTORE_LEG design). Not a class
        // property: excluded from bindings, so no serialize leaf or query
        // read ever sees it. The payload's records are the planner's cut
        // (DataSources), loaded by the plan: never rows in the statement.
        Type.Column record = new Type.Column("data", variant, one);
        Type.RelationType rowType = new Type.RelationType(payload
                ? List.of(record, new Type.Column(FRAME_ORDINAL, Type.Primitive.INTEGER, one)) : List.of(record));
        return source(ctx, mappingFqn, cls, SET_ID,
                new TypedSourceUrl(url, new ExprType(Type.relation(rowType), one), payload), rowType, context);
    }

    private static final String SET_ID = "json";
    /** The column of an object's place among those its record holds under the property, named by the way to it. */
    private static final String HELD_PLACE = "u_frame_at";
    private static final String HELD = "u_frame_held__";

    /** Whether {@code column} is one of those that say which record, and which object of it, a frame's row is. */
    static boolean isKey(String column) {
        return column.equals(FRAME_ORDINAL) || column.startsWith(HELD_PLACE);
    }

    /** The place of the objects held under {@code property} by the rows whose keys are {@code keys}. */
    private static Type.Column place(List<Type.Column> keys, String property) {
        String of = keys.get(keys.size() - 1).name();
        return new Type.Column((of.equals(FRAME_ORDINAL) ? HELD_PLACE : of) + "_" + property, Type.Primitive.INTEGER,
                Multiplicity.Bounded.ONE);
    }

    /** The columns of {@code rows} that say where its objects stand in their lists: a frame's keys, under whatever
     *  prefix a join gave them, each once. None where the rows start at a table, whose order is its own. */
    static List<Type.Column> places(TypedSpec rows) {
        TypedSpec from = rows;
        while (!from.children().isEmpty()) {
            from = from.children().get(0);
        }
        Type.RelationType row = Type.requireRelationSchema(rows.info().type());
        return from instanceof TypedSourceUrl json && json.records()
                || row.columns().stream().anyMatch(c -> c.name().equals(FRAME_ORDINAL)) ? places(row) : List.of();
    }

    static List<Type.Column> places(Type.RelationType row) {
        Map<String, Type.Column> out = new LinkedHashMap<>();
        for (Type.Column c : row.columns()) {
            int at = Math.max(c.name().indexOf(FRAME_ORDINAL), c.name().indexOf(HELD_PLACE));
            if (at >= 0) {
                out.putIfAbsent(c.name().substring(at), c);
            }
        }
        return List.copyOf(out.values());
    }

    /** The id the step of the frame {@code setId} of {@code classFqn} to the objects held under {@code property} goes to:
     *  no mapping can write it. */
    static String heldId(@com.legend.base.Nullable String setId, String classFqn, String property) {
        return setId + "\u0000" + classFqn + "." + property;
    }

    /** The properties of {@code classFqn} whose values are objects a record holds, each reached as a navigation: its
     *  own, those it inherits, and those an association gives it that {@code mappingFqn} does not map otherwise. */
    static Map<String, Type.ClassType> objects(ModelContext ctx, String mappingFqn, String classFqn) {
        Map<String, Type.ClassType> out = new LinkedHashMap<>();
        if (classFqn.equals(PlatformTypes.ANY)) {
            return out;   // a plain value
        }
        for (Property p : properties(ctx, mappingFqn, classFqn)) {
            if (Type.asClassType(p.type()) instanceof Type.ClassType ct && !PlatformTypes.isVariant(ct)
                    && ctx.findClass(ct.fqn()).isPresent()) {
                out.put(p.name(), ct);
            } else if (p.multiplicity().isMany()) {
                out.put(EACH + p.name(), new Type.ClassType(PlatformTypes.ANY));
            }
        }
        return out;
    }

    private static List<Property> properties(ModelContext ctx, String mappingFqn, String classFqn) {
        Map<String, Property> out = new LinkedHashMap<>();
        collect(ctx, mappingFqn, classFqn, out);
        return List.copyOf(out.values());
    }

    /** The property of an object a record holds that is its own JSON. */
    private static final String RECORD = "u_record";

    /** The list of plain values {@code object}, one a record holds, has under {@code p}: a value of its own row. */
    static TypedSpec listOf(ModelContext ctx, TypedSpec object, Property p) {
        return valuesIn(ctx, get(ctx, new TypedPropertyAccess(object, RECORD, new ExprType(
                new Type.ClassType(PlatformTypes.VARIANT), object.info().multiplicity())), p.name()), p.type(),
                Multiplicity.Bounded.ZERO_MANY);
    }

    /** What the property of an object that reaches each value of a plain list it holds, a row a value, starts with. */
    static final String EACH = "u_each_";
    /** The value such a row holds. */
    static final String VALUE = "u_value";

    private static void collect(ModelContext ctx, String mappingFqn, String classFqn, Map<String, Property> out) {
        TypedClass cls = ctx.findClass(classFqn).orElseThrow();
        for (Property p : cls.properties()) {
            if (p instanceof Property.Stored) {
                out.putIfAbsent(p.name(), p);
            }
        }
        for (String name : ctx.associationProperties(classFqn)) {
            String of = ctx.findAssociationOf(classFqn, name).orElseThrow().qualifiedName();
            if (ctx.findMapping(mappingFqn).orElseThrow().withIncludes(ctx::findMapping).stream()
                    .allMatch(m -> m.associationBinding(of) == null)) {
                ctx.findProperty(classFqn, name).ifPresent(p -> out.putIfAbsent(name, p));
            }
        }
        cls.superClassFqns().stream().filter(s -> ctx.findClass(s).filter(c -> !c.isNative()).isPresent())
                .forEach(s -> collect(ctx, mappingFqn, s, out));
    }

    /** The frame of the objects {@code of}'s records hold under {@code property}, one row an object: its own JSON, its
     *  record's keys, and its place among them. */
    static ClassSource held(ModelContext ctx, ClassSource of, String property) {
        var one = Multiplicity.Bounded.ONE;
        Type variant = new Type.ClassType(PlatformTypes.VARIANT);
        boolean plain = property.startsWith(EACH);
        String name = plain ? property.substring(EACH.length()) : property;
        var p = properties(ctx, of.mappingFqn(), of.classFqn()).stream().filter(q -> q.name().equals(name))
                .findFirst().orElseThrow();
        TypedSpec records = records(of.pipeline());
        Type.RelationType record = Type.requireRelationSchema(records.info().type());
        List<Type.Column> keys = keys(record);
        Type.Column place = place(keys, property);
        if (!p.multiplicity().isMany()) {
            return heldAlone(ctx, of, p, records, record, place);
        }
        Type.RelationType object = new Type.RelationType(List.of(new Type.Column(HELD, variant, one), place));

        TypedVariable r = new TypedVariable("r_record", ExprType.one(record));
        TypedSpec objects = valuesIn(ctx, get(ctx, column(r, "data", variant), name), variant, p.multiplicity());
        List<Type.Column> both = new ArrayList<>(record.columns());
        both.addAll(object.columns());
        Type.RelationType beside = new Type.RelationType(both);
        TypedSpec rows = new TypedNativeCall(fn(ctx, "meta::pure::functions::relation::lateral", 2), List.of(records,
                lambda(List.of(r), new TypedCollectionRelation(objects, HELD, place.name(),
                        ExprType.one(Type.relation(object))))), ExprType.one(Type.relation(beside)));

        TypedVariable h = new TypedVariable("r_held", ExprType.one(beside));
        List<TypedFuncCol> columns = new ArrayList<>();
        List<Type.Column> own = new ArrayList<>();
        columns.add(new TypedFuncCol("data", lambda(List.of(h), column(h, HELD, variant)), null));
        own.add(new Type.Column("data", variant, one));
        for (Type.Column k : both) {
            if (isKey(k.name())) {
                columns.add(new TypedFuncCol(k.name(), lambda(List.of(h), column(h, k.name(), k.type())), null));
                own.add(k);
            }
        }
        Type.RelationType rowType = new Type.RelationType(own);
        if (plain) {
            TypedVariable v = new TypedVariable("src_json", ExprType.one(rowType));
            Map<String, TypedSpec> bindings = Map.of(VALUE, read(ctx, get(ctx, column(v, "data", variant), "$"),
                    p.type(), Multiplicity.Bounded.ZERO_ONE));
            return new ClassSource(of.mappingFqn(), PlatformTypes.ANY, heldId(of.setId(), of.classFqn(), property),
                    new TypedProject(rows, columns, ExprType.one(Type.relation(rowType))), "src_json", bindings, rowType,
                    false, of.context());
        }
        Type.ClassType cls = (Type.ClassType) Objects.requireNonNull(Type.asClassType(p.type()));
        return source(ctx, of.mappingFqn(), ctx.findClass(cls.fqn()).orElseThrow(),
                heldId(of.setId(), of.classFqn(), property),
                new TypedProject(rows, columns, ExprType.one(Type.relation(rowType))), rowType, of.context());
    }

    /** The frame of the one object each of {@code of}'s records may hold as {@code p}: the record's own row, with no list
     *  to read, where it holds one. */
    private static ClassSource heldAlone(ModelContext ctx, ClassSource of, Property p, TypedSpec records,
            Type.RelationType record, Type.Column place) {
        var one = Multiplicity.Bounded.ONE;
        Type variant = new Type.ClassType(PlatformTypes.VARIANT);
        TypedVariable r = new TypedVariable("r_record", ExprType.one(record));
        List<TypedFuncCol> columns = new ArrayList<>();
        List<Type.Column> own = new ArrayList<>();
        TypedSpec object = valuesIn(ctx, get(ctx, column(r, "data", variant), p.name()), variant, p.multiplicity());
        columns.add(new TypedFuncCol("data", lambda(List.of(r), object), null));
        own.add(new Type.Column("data", variant, p.multiplicity()));
        for (Type.Column k : keys(record)) {
            columns.add(new TypedFuncCol(k.name(), lambda(List.of(r), column(r, k.name(), k.type())), null));
            own.add(k);
        }
        columns.add(new TypedFuncCol(place.name(), lambda(List.of(r), new TypedCInteger(0L, ExprType.one(place.type()))),
                null));
        own.add(place);
        Type.RelationType there = new Type.RelationType(own);
        TypedSpec rows = new TypedProject(records, columns, ExprType.one(Type.relation(there)));
        if (!one.equals(p.multiplicity())) {
            TypedVariable h = new TypedVariable("r_held", ExprType.one(there));
            rows = new TypedFilter(rows, lambda(List.of(h), new TypedNativeCall(new Callees(ctx).isNotEmpty(),
                    List.of(new TypedPropertyAccess(h, "data", new ExprType(variant, p.multiplicity()))),
                    ExprType.one(Type.Primitive.BOOLEAN))), rows.info(), TypedFilter.Stamp.NONE);
        }
        Type.ClassType cls = (Type.ClassType) Objects.requireNonNull(Type.asClassType(p.type()));
        return source(ctx, of.mappingFqn(), ctx.findClass(cls.fqn()).orElseThrow(),
                heldId(of.setId(), of.classFqn(), p.name()), rows, there, of.context());
    }

    /** A frame's rows, below its steps. */
    private static TypedSpec records(TypedSpec pipeline) {
        return pipeline instanceof TypedNavigate step ? records(step.source()) : pipeline;
    }

    private static List<Type.Column> keys(Type.RelationType row) {
        return row.columns().stream().filter(c -> isKey(c.name())).toList();
    }

    /** {@code cls} read of {@code rows}, each one's {@code data} its record's JSON: a plain property is a read of the
     *  cell, and one whose values are objects a step to their own frame, which finds its record by the record's keys. */
    private static ClassSource source(ModelContext ctx, String mappingFqn, TypedClass cls, String setId, TypedSpec rows,
            Type.RelationType rowType, StoreResolver.Context context) {
        var one = Multiplicity.Bounded.ONE;
        TypedSpec pipeline = rows;
        List<Type.Column> columns = new ArrayList<>(rowType.columns());
        Map<String, Type.Column> steps = new LinkedHashMap<>();
        List<Type.Column> keys = keys(rowType);
        for (var o : (keys.isEmpty() ? Map.<String, Type.ClassType>of()
                : objects(ctx, mappingFqn, cls.qualifiedName())).entrySet()) {
            String slot = o.getKey();
            while (columns.stream().map(Type.Column::name).toList().contains(slot)) {
                slot += "_";
            }
            Type.Column step = new Type.Column(slot, o.getValue(), one);
            steps.put(o.getKey(), step);
            columns.add(step);
            List<Type.Column> held = new ArrayList<>(keys);
            held.add(0, new Type.Column("data", new Type.ClassType(PlatformTypes.VARIANT), one));
            held.add(place(keys, o.getKey()));
            TypedVariable r = new TypedVariable("r_record", ExprType.one(rowType));
            TypedVariable h = new TypedVariable("r_held", ExprType.one(new Type.RelationType(held)));
            Callees callees = new Callees(ctx);
            ExprType bool = ExprType.one(Type.Primitive.BOOLEAN);
            TypedSpec on = null;
            for (Type.Column k : keys) {
                TypedSpec same = new TypedNativeCall(Objects.requireNonNull(callees.equal()),
                        List.of(column(r, k.name(), k.type()), column(h, k.name(), k.type())), bool);
                on = on == null ? same : new TypedNativeCall(callees.and(), List.of(on, same), bool);
            }
            pipeline = new TypedNavigate(pipeline, Optional.of(slot), new TypedGetAll(o.getValue().fqn(), List.of(),
                    false, false, new ExprType(o.getValue(), Multiplicity.Bounded.ZERO_MANY),
                    heldId(setId, cls.qualifiedName(), o.getKey())), lambda(List.of(r, h), Objects.requireNonNull(on)),
                    TypedNavigate.Form.PRE_MAP, ExprType.one(Type.relation(new Type.RelationType(columns))));
        }
        Type.RelationType row = new Type.RelationType(columns);
        TypedVariable each = new TypedVariable("src_json", ExprType.one(row));
        Map<String, TypedSpec> bindings = plain(ctx, properties(ctx, mappingFqn, cls.qualifiedName()), each,
                !keys.isEmpty());
        steps.forEach((property, step) -> bindings.put(property, column(each, step.name(), step.type())));
        if (keys.size() > 1) {
            bindings.put(RECORD, column(each, "data", new Type.ClassType(PlatformTypes.VARIANT)));
        }
        if (bindings.isEmpty()) {
            throw new NotImplementedException("JSON-sourced class '" + cls.qualifiedName()
                    + "' declares no properties — nothing to realize");
        }
        return new ClassSource(mappingFqn, cls.qualifiedName(), setId, pipeline, "src_json", bindings, row, false,
                context);
    }

    /** The key of the list of plain values {@code read} reads of a record; null where it reads no such list. */
    static @com.legend.base.Nullable String listRead(TypedSpec read) {
        return read instanceof TypedNativeCall c && com.legend.builtin.Pure.AT_LEGEND_LITE_VALUES_IN.contains(c.callee().id())
                && !Multiplicity.Bounded.ZERO_ONE.equals(c.info().multiplicity()) && c.args().get(0) instanceof TypedNativeCall get && get.args().get(1) instanceof TypedCString key
                ? key.value() : null;
    }

    /** Each property of {@code of} that holds plain values, a typed read of {@code row}'s record. */
    private static Map<String, TypedSpec> plain(ModelContext ctx, List<Property> of, TypedVariable row, boolean steps) {
        Type variant = new Type.ClassType(PlatformTypes.VARIANT);
        var one = Multiplicity.Bounded.ONE;
        TypedFunction toOneFn = fn(ctx, com.legend.builtin.Pure.Lite.TRUST_ONE, 1);
        Map<String, TypedSpec> bindings = new LinkedHashMap<>();
        for (Property p : of) {
            boolean object = Type.asClassType(p.type()) instanceof Type.ClassType ct && !PlatformTypes.isVariant(ct);
            if (object && (steps || p.multiplicity().isMany())) {
                continue;   // a list with no steps has no reader: a read through it is refused by name
            }
            TypedSpec v = get(ctx, column(row, "data", variant), p.name());
            if (p.multiplicity().isMany()) {
                bindings.put(p.name(), valuesIn(ctx, v, p.type(), p.multiplicity()));
                continue;
            }
            v = read(ctx, v, p.type(), object ? p.multiplicity() : Multiplicity.Bounded.ZERO_ONE);
            if (one.equals(p.multiplicity()) && !object) {
                // conform to the declared [1] BY EMISSION (toOne erases
                // value-wise in SQL — an absent key stays a NULL cell)
                v = new TypedNativeCall(toOneFn, List.of(v), new ExprType(p.type(), one));
            }
            bindings.put(p.name(), v);
        }
        return bindings;
    }

    /** The one value {@code json} is, read as {@code type}. */
    private static TypedSpec read(ModelContext ctx, TypedSpec json, Type type, Multiplicity size) {
        if (type == Type.Primitive.DATE || type == Type.Primitive.DATE_TIME) {
            return valuesIn(ctx, json, type, size);
        }
        // the platform's own to(@T) seam: -> becomes ->> + CAST
        return PlatformTypes.isVariant(type) ? json
                : new TypedCast(json, type, new ExprType(type, size), TypedCast.PURE_CAST);
    }

    /** The document's reader of a property's values ({@code Pure.Lite.VALUES_IN}). */
    private static TypedSpec valuesIn(ModelContext ctx, TypedSpec json, Type type, Multiplicity size) {
        Type any = new Type.ClassType(PlatformTypes.ANY);
        return new TypedNativeCall(fn(ctx, com.legend.builtin.Pure.Lite.VALUES_IN, 3),
                List.of(json, new TypedTypeRef(type, ExprType.one(type)),
                        new TypedTypeRef(any, new ExprType(any, size))), new ExprType(type, size));
    }

    private static TypedSpec column(TypedVariable row, String name, Type type) {
        return new TypedPropertyAccess(row, name, ExprType.one(type));
    }

    /** What the record {@code data} holds under {@code key}. */
    private static TypedSpec get(ModelContext ctx, TypedSpec data, String key) {
        // the STRING-key overload (get.pure has two 2-arg forms: String key and Integer index)
        TypedFunction getFn = ctx.findFunction(com.legend.builtin.NativeFn.ResolverForm.VARIANT_GET.fqn())
                .stream()
                .filter(f -> f.parameters().size() == 2 && f.parameters().get(1).type() == Type.Primitive.STRING)
                .findFirst().orElseThrow(() -> new IllegalStateException(
                        "resolver bug: the String-key variant get overload is not in the catalog"));
        return new TypedNativeCall(getFn, List.of(data, new TypedCString(key, ExprType.one(Type.Primitive.STRING))),
                new ExprType(new Type.ClassType(PlatformTypes.VARIANT), Multiplicity.Bounded.ZERO_ONE));
    }

    private static TypedLambda lambda(List<TypedVariable> over, TypedSpec body) {
        return new TypedLambda(over.stream().map(TypedVariable::name).toList(), List.of(body),
                ExprType.one(new Type.FunctionType(
                        over.stream().map(v -> new Type.Param(v.info().type(), v.info().multiplicity())).toList(),
                        new Type.Param(body.info().type(), body.info().multiplicity()))));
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
                json != null ? substituteUrlParams(json, letBindings) : ownRuntime ? null : outer.jsonSources(), null)
                .withAlone(outer.alone());
    }
}
