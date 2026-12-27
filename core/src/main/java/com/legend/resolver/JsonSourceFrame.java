// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.base.Nullable;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.Property;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedCollectionRelation;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedFuncCol;
import com.legend.compiler.spec.typed.TypedGetAll;
import com.legend.compiler.spec.typed.TypedJoinSlot;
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
import java.util.function.Function;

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

    /** What the id of a document's rows starts with, and what stands before each part that follows: the mapping whose
     *  sets read the document, then the class and the property that hold the objects, and so on down. */
    private static final String DOCUMENT = "json";
    private static final String OF = "\u0000";
    /** Before a property held to one object. */
    private static final String ONE = "\u0001";

    /** The id of a document's records, as the sets of {@code mappingFqn} read them: none a mapping can write. */
    static String records(String mappingFqn) {
        return DOCUMENT + OF + mappingFqn;
    }

    /** The mapping whose sets read the document that {@code setId} names rows of; null where it names no document's. */
    static @Nullable String mappingOf(@Nullable String setId) {
        return setId == null || !setId.startsWith(DOCUMENT + OF) ? null : setId.split(OF, 3)[1];
    }

    /** The step from a record to itself, an object as those it holds are. */
    private static final RowReads.Step ITSELF = new RowReads.Step("", false);

    /** What holds the objects {@code id} names, those at {@code step} of the objects {@code setId} names. */
    record Holder(String setId, String classFqn, RowReads.Step step) {

        private String id() {
            return setId + OF + classFqn + OF + (step.one() ? ONE : "") + step.property();
        }

        /** Null where {@code id} names a document's own records. */
        static @Nullable Holder of(String id) {
            int property = id.lastIndexOf(OF);
            int cls = id.lastIndexOf(OF, property - 1);
            if (cls < 0) {
                return null;
            }
            boolean one = id.startsWith(ONE, property + 1);
            return new Holder(id.substring(0, cls), id.substring(cls + 1, property),
                    new RowReads.Step(id.substring(property + 1 + (one ? ONE.length() : 0)), one));
        }
    }

    private static final Type VARIANT = new Type.ClassType(PlatformTypes.VARIANT);

    /** A row's own JSON. */
    private static final String DATA = "data";
    /** Where a value stands among those its record holds under a property. */
    private static final String PLACE = "u_frame_at";
    /** What the columns that say which record holds a row's object start with. */
    private static final String KEY = "u_frame_of_";
    /** A value of a list. */
    private static final String VALUE = "u_frame_value";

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
        if (ctx.findClass(classFqn).isEmpty()) {
            throw new IllegalStateException("resolver bug: JSON-sourced class '"
                    + classFqn + "' unknown to the model");
        }
        // one row per record: its RAW TEXT, a Variant cell the database parses,
        // and the HIDDEN ROW ORDINAL, its place in the payload: two sets
        // composed over the SAME frame read one table and correlate on it
        // (mixed-union per-member children, XSTORE_LEG design). Not a class
        // property: excluded from bindings, so no serialize leaf or query
        // read ever sees it. The payload's records are the planner's cut
        // (DataSources), loaded by the plan: never rows in the statement.
        Type.Column record = new Type.Column(DATA, VARIANT, Multiplicity.Bounded.ONE);
        Type.RelationType row = new Type.RelationType(payload ? List.of(record, new Type.Column(FRAME_ORDINAL,
                Type.Primitive.INTEGER, Multiplicity.Bounded.ONE)) : List.of(record));
        return source(ctx, mappingFqn, classFqn, records(mappingFqn), new TypedSourceUrl(url,
                ExprType.one(Type.relation(row)), payload), context);
    }

    /** The columns that together say which object of a document each of {@code rows} is; none where they are rows of no
     *  document. */
    static List<Type.Column> keys(TypedSpec rows) {
        return !ofADocument(rows) ? List.of() : Type.requireRelationSchema(rows.info().type()).columns().stream()
                .filter(c -> c.name().equals(FRAME_ORDINAL) || c.name().equals(PLACE) || c.name().startsWith(KEY))
                .toList();
    }

    /** The columns that say, in turn, where what each of {@code rows} is made of stands in its document: a join gives
     *  those of its right side a prefix. None where the rows start at a table, whose order is its own. */
    static List<Type.Column> places(TypedSpec rows) {
        return !ofADocument(rows) ? List.of() : places(Type.requireRelationSchema(rows.info().type()));
    }

    static List<Type.Column> places(Type.RelationType row) {
        return row.columns().stream().filter(c -> c.name().endsWith(FRAME_ORDINAL) || c.name().endsWith(PLACE))
                .toList();
    }

    /** Whether {@code rows} are those of what a JSON document holds. */
    static boolean ofADocument(TypedSpec rows) {
        TypedSpec from = rows;
        while (!from.children().isEmpty()) {
            from = from.children().get(0);
        }
        return from instanceof TypedSourceUrl json && json.records();
    }

    /** The properties of {@code classFqn} whose values a record holds: those it stores, and those an association gives
     *  it that {@code mappingFqn} does not map. */
    private static List<Property> properties(ModelContext ctx, String mappingFqn, String classFqn) {
        List<Property> out = new ArrayList<>(ctx.storedProperties(classFqn));
        var mapped = ctx.findMapping(mappingFqn).orElseThrow().withIncludes(ctx::findMapping);
        for (String name : ctx.associationProperties(classFqn)) {
            String of = ctx.findAssociationOf(classFqn, name).orElseThrow().qualifiedName();
            if (mapped.stream().allMatch(m -> m.associationBinding(of) == null)) {
                ctx.findProperty(classFqn, name).ifPresent(out::add);
            }
        }
        return out;
    }

    /** The class of the objects {@code p} leads to; null where its values are plain. */
    private static Type.@Nullable ClassType objects(Property p) {
        return Type.asClassType(p.type()) instanceof Type.ClassType of && !PlatformTypes.isVariant(of) ? of : null;
    }

    /** The frame of the objects {@code of}'s records hold at {@code step}, one row an object: its own JSON, its
     *  record's keys, and in a list its place there. Of a step held to one, a row a record: what is there is asked where
     *  it is read. */
    static ClassSource held(ModelContext ctx, ClassSource of, RowReads.Step step) {
        TypedSpec records = of.pipeline();
        while (records instanceof TypedNavigate || records instanceof TypedJoinSlot) {
            records = records.children().get(0);
        }
        String setId = Objects.requireNonNull(of.setId());
        if (step.equals(ITSELF)) {
            TypedVariable r = new TypedVariable("r_record", ExprType.one(Type.requireRelationSchema(records.info().type())));
            return source(ctx, of.mappingFqn(), of.classFqn(), new Holder(setId, of.classFqn(), step).id(), keyed(records,
                    r, keys(records), DATA, record(ctx, setId, data(r)), null), of.context());
        }
        Property p = properties(ctx, of.mappingFqn(), of.classFqn()).stream().filter(q -> q.name().equals(step.property()))
                .findFirst().orElseThrow();
        return source(ctx, of.mappingFqn(), Objects.requireNonNull(objects(p)).fqn(),
                new Holder(setId, of.classFqn(), step).id(), step.one() ? under(ctx, setId, records, p)
                        : p.multiplicity().isMany() ? each(ctx, setId, records, p, DATA, VARIANT)
                        : alone(ctx, setId, records, p), of.context());
    }

    /** The JSON of the object that {@code row}, one of the set {@code setId}'s, is. */
    private static TypedSpec record(ModelContext ctx, String setId, TypedSpec data) {
        Holder holder = Holder.of(setId);
        return holder == null || !holder.step().one() ? data
                : valuesIn(ctx, data, VARIANT, Multiplicity.Bounded.ONE);
    }

    /** What each of {@code records} holds under {@code p}, whatever it is. */
    private static TypedSpec under(ModelContext ctx, String setId, TypedSpec records, Property p) {
        TypedVariable r = new TypedVariable("r_record", ExprType.one(Type.requireRelationSchema(records.info().type())));
        return keyed(records, r, keys(records), DATA, get(ctx, record(ctx, setId, data(r)), p.name()), null);
    }

    /** What {@code records} hold under {@code p}, a list, a row a value: it, as {@code type}, in the column
     *  {@code name}, its record's keys, and its place there. */
    private static TypedSpec each(ModelContext ctx, String setId, TypedSpec records, Property p, String name, Type type) {
        Type.RelationType record = Type.requireRelationSchema(records.info().type());
        TypedVariable r = new TypedVariable("r_record", ExprType.one(record));
        Type.Column value = new Type.Column(VALUE, type, Multiplicity.Bounded.ONE);
        Type.Column at = new Type.Column("u_frame_nth", Type.Primitive.INTEGER, Multiplicity.Bounded.ONE);
        List<Type.Column> beside = new ArrayList<>(record.columns());
        beside.addAll(List.of(value, at));
        TypedSpec rows = new TypedNativeCall(fn(ctx, "meta::pure::functions::relation::lateral", 2), List.of(records,
                lambda(List.of(r), new TypedCollectionRelation(valuesIn(ctx, get(ctx, record(ctx, setId, data(r)), p.name()), type,
                        p.multiplicity()), value.name(), at.name(), ExprType.one(Type.relation(new Type.RelationType(
                                List.of(value, at))))))), ExprType.one(Type.relation(new Type.RelationType(beside))));
        TypedVariable h = new TypedVariable("r_held", ExprType.one(new Type.RelationType(beside)));
        return keyed(rows, h, keys(records), name, column(h, value), column(h, at));
    }

    /** The object each of {@code records} holds as {@code p}, where it holds one: the record's own row, with no list to
     *  read. */
    private static TypedSpec alone(ModelContext ctx, String setId, TypedSpec records, Property p) {
        TypedVariable r = new TypedVariable("r_record", ExprType.one(Type.requireRelationSchema(records.info().type())));
        TypedSpec rows = keyed(records, r, keys(records), DATA, valuesIn(ctx, get(ctx, record(ctx, setId, data(r)), p.name()), VARIANT,
                p.multiplicity()), null);
        if (Multiplicity.Bounded.ONE.equals(p.multiplicity())) {
            return rows;
        }
        TypedVariable h = new TypedVariable("r_held", ExprType.one(Type.requireRelationSchema(rows.info().type())));
        return new TypedFilter(rows, lambda(List.of(h), new TypedNativeCall(new Callees(ctx).isNotEmpty(),
                List.of(new TypedPropertyAccess(h, DATA, new ExprType(VARIANT, p.multiplicity()))),
                ExprType.one(Type.Primitive.BOOLEAN))), rows.info(), TypedFilter.Stamp.NONE);
    }

    /** {@code rows}, {@code row} one of them, as {@code value} in the column {@code name}, their record's {@code keys},
     *  and where they are a list's their place {@code at} in it. */
    private static TypedSpec keyed(TypedSpec rows, TypedVariable row, List<Type.Column> keys, String name,
            TypedSpec value, @Nullable TypedSpec at) {
        Type.RelationType held = held(new Type.Column(name, value.info().type(), value.info().multiplicity()), keys,
                at != null);
        List<TypedSpec> cells = new ArrayList<>(List.of(value));
        keys.forEach(k -> cells.add(column(row, k)));
        if (at != null) {
            cells.add(at);
        }
        List<TypedFuncCol> columns = new ArrayList<>();
        for (TypedSpec cell : cells) {
            columns.add(new TypedFuncCol(held.columns().get(columns.size()).name(), lambda(List.of(row), cell), null));
        }
        return new TypedProject(rows, columns, ExprType.one(Type.relation(held)));
    }

    /** The row of a {@code value} that a record with {@code keys} holds, in a list where {@code listed}. */
    private static Type.RelationType held(Type.Column value, List<Type.Column> keys, boolean listed) {
        List<Type.Column> out = new ArrayList<>(List.of(value));
        keys.forEach(k -> out.add(new Type.Column(KEY + (out.size() - 1), k.type(), k.multiplicity())));
        if (listed) {
            out.add(new Type.Column(PLACE, Type.Primitive.INTEGER, Multiplicity.Bounded.ONE));
        }
        return new Type.RelationType(out);
    }

    /** {@code classFqn} read of {@code rows}, each one's {@code data} its record's JSON. A plain value is a read of the
     *  cell, and so is a list of them in a document's own record. The values of any other list, and the objects a record
     *  holds, are rows of their own that find it by its keys: a list joined as a table's is, objects a step to their
     *  frame. */
    private static ClassSource source(ModelContext ctx, String mappingFqn, String classFqn, String setId, TypedSpec rows,
            StoreResolver.Context context) {
        Type.RelationType record = Type.requireRelationSchema(rows.info().type());
        List<Type.Column> keys = keys(rows);
        List<Type.Column> columns = new ArrayList<>(record.columns());
        TypedSpec pipeline = rows;
        Map<String, Function<TypedVariable, TypedSpec>> reads = new LinkedHashMap<>();
        Map<String, String> ones = new LinkedHashMap<>();
        for (Property p : properties(ctx, mappingFqn, classFqn)) {
            Type.ClassType of = objects(p);
            boolean list = of == null && p.multiplicity().isMany() && !(rows instanceof TypedSourceUrl);
            if (!list && (of == null || keys.isEmpty())) {
                if (of == null || !p.multiplicity().isMany()) {   // a file's objects have no step: a read of a list is refused by name
                    reads.put(p.name(), row -> inPlace(ctx, record(ctx, setId, data(row)), p));
                }
                continue;
            }
            String slot = free(p.name(), columns);
            if (of == null) {
                TypedSpec values = each(ctx, setId, rows, p, VALUE, p.type());
                Type.RelationType held = Type.requireRelationSchema(values.info().type());
                Type.Column step = new Type.Column(slot, held, Multiplicity.Bounded.ONE);
                columns.add(step);
                pipeline = new TypedJoinSlot(pipeline, slot, values, ofItsRecord(ctx, record, keys, held),
                        ExprType.one(Type.relation(new Type.RelationType(columns))));
                reads.put(p.name(), row -> new TypedPropertyAccess(column(row, step), VALUE,
                        new ExprType(p.type(), Multiplicity.Bounded.ZERO_ONE)));
            } else {
                Type.Column step = new Type.Column(slot, of, Multiplicity.Bounded.ONE);
                pipeline = navigate(pipeline, columns, step, new Holder(setId, classFqn,
                        new RowReads.Step(p.name(), false)), ofItsRecord(ctx, record, keys, held(new Type.Column(DATA,
                                VARIANT, Multiplicity.Bounded.ONE), keys, p.multiplicity().isMany())));
                reads.put(p.name(), row -> column(row, step));
                Type.Column one = new Type.Column(free(p.name(), columns), of, Multiplicity.Bounded.ONE);
                pipeline = navigate(pipeline, columns, one, new Holder(setId, classFqn,
                        new RowReads.Step(p.name(), true)), ofItsRecord(ctx, record, keys, held(new Type.Column(DATA,
                                VARIANT, Multiplicity.Bounded.ZERO_ONE), keys, false)));
                ones.put(p.name(), one.name());
            }
        }
        if (reads.isEmpty()) {
            throw new NotImplementedException("JSON-sourced class '" + classFqn
                    + "' declares no properties — nothing to realize");
        }
        Type.Column itself = new Type.Column(free("itself", columns), new Type.ClassType(classFqn), Multiplicity.Bounded.ONE);
        if (!keys.isEmpty()) {
            pipeline = navigate(pipeline, columns, itself, new Holder(setId, classFqn, ITSELF), ofItsRecord(ctx, record,
                    keys, held(new Type.Column(DATA, VARIANT, Multiplicity.Bounded.ONE), keys, false)));
        }
        Type.RelationType row = new Type.RelationType(columns);
        TypedVariable each = new TypedVariable("src_json", ExprType.one(row));
        Map<String, TypedSpec> bindings = new LinkedHashMap<>();
        reads.forEach((property, read) -> bindings.put(property, read.apply(each)));
        return new ClassSource(mappingFqn, classFqn, setId, pipeline, each.name(), new RowReads(bindings, each.name(),
                row, "", (cells, path) -> path.isEmpty() ? keys.isEmpty() ? null : cells.apply(itself.name())
                        : path.size() == 1 && ones.get(path.get(0).property()) instanceof String one
                        ? cells.apply(one) : behind(ctx, classFqn, record(ctx, setId, cells.apply(DATA)), path)), row,
                false, context);
    }

    private static String free(String name, List<Type.Column> columns) {
        return columns.stream().anyMatch(c -> c.name().equals(name)) ? free(name + "_", columns) : name;
    }

    /** {@code rows}, those of {@code columns}, each led to the objects that {@code holder} names by {@code step}, a
     *  column more. */
    private static TypedSpec navigate(TypedSpec rows, List<Type.Column> columns, Type.Column step, Holder holder,
            TypedLambda on) {
        columns.add(step);
        return new TypedNavigate(rows, Optional.of(step.name()), new TypedGetAll(((Type.ClassType) step.type()).fqn(),
                List.of(), false, false, new ExprType(step.type(), Multiplicity.Bounded.ZERO_MANY), holder.id()), on,
                TypedNavigate.Form.PRE_MAP, ExprType.one(Type.relation(new Type.RelationType(columns))));
    }

    /** Whether a record of {@code classFqn} holds all that {@code path} leads through: no step of it is one that
     *  {@code mappingFqn} maps an association for. */
    static boolean holds(ModelContext ctx, String mappingFqn, String classFqn, List<RowReads.Step> path) {
        String at = classFqn;
        for (RowReads.Step step : path) {
            Property p = at == null ? null : properties(ctx, mappingFqn, at).stream()
                    .filter(q -> q.name().equals(step.property())).findFirst().orElse(null);
            if (p == null) {
                return false;
            }
            Type.ClassType of = objects(p);
            at = of == null ? null : of.fqn();
        }
        return true;
    }

    /** What {@code json}, a record of {@code classFqn}, holds at the end of {@code path}: plain values, one list where a
     *  step of it leads to many. */
    private static TypedSpec behind(ModelContext ctx, String classFqn, TypedSpec json, List<RowReads.Step> path) {
        RowReads.Step step = path.get(0);
        Property p = ctx.findProperty(classFqn, step.property()).orElseThrow();
        List<RowReads.Step> on = path.subList(1, path.size());
        if (on.stream().limit(Math.max(0, on.size() - 1)).noneMatch(RowReads.Step::one) && !(step.one() && !on.isEmpty())) {
            TypedSpec read = inPlace(ctx, json, p);
            return SourceQueries.walked(ctx, step.one() ? one(ctx, read) : read, on);
        }
        // to the last object that a toOne() on the way holds to one
        if (p.multiplicity().isMany() && !step.one()) {
            throw new NotImplementedException(com.legend.error.CatalogFeature.M2M_TRANSFORM_OVER_TO_MANY, "toOne() of the '"
                    + on.stream().filter(RowReads.Step::one).findFirst().orElseThrow().property() + "' of every one of '"
                    + step.property() + "' of a JSON document is not supported yet");
        }
        TypedSpec held = get(ctx, json, p.name());
        return behind(ctx, Objects.requireNonNull(objects(p)).fqn(),
                step.one() ? valuesIn(ctx, held, VARIANT, Multiplicity.Bounded.ONE) : held, on);
    }

    /** {@code value}, held to one by {@code toOne()}. */
    static TypedSpec one(ModelContext ctx, TypedSpec value) {
        return new TypedNativeCall(new Callees(ctx).of(com.legend.builtin.Pure.TO_ONE__T_MANY), List.of(value),
                ExprType.one(value.info().type()));
    }

    /** What makes a row {@code held} one of the {@code record}'s, whose keys are {@code keys}. */
    private static TypedLambda ofItsRecord(ModelContext ctx, Type.RelationType record, List<Type.Column> keys,
            Type.RelationType held) {
        Callees callees = new Callees(ctx);
        TypedVariable r = new TypedVariable("r_record", ExprType.one(record));
        TypedVariable h = new TypedVariable("r_held", ExprType.one(held));
        TypedSpec on = null;
        for (int i = 0; i < keys.size(); i++) {
            TypedSpec same = new TypedNativeCall(Objects.requireNonNull(callees.equal()), List.of(column(r, keys.get(i)),
                    column(h, held.columns().get(i + 1))), ExprType.one(Type.Primitive.BOOLEAN));
            on = on == null ? same : new TypedNativeCall(callees.and(), List.of(on, same),
                    ExprType.one(Type.Primitive.BOOLEAN));
        }
        return lambda(List.of(r, h), Objects.requireNonNull(on));
    }

    /** What the record {@code json} holds under {@code p}. */
    private static TypedSpec inPlace(ModelContext ctx, TypedSpec json, Property p) {
        TypedSpec v = get(ctx, json, p.name());
        boolean object = objects(p) != null;
        if (p.multiplicity().isMany() && !object || isDate(p.type())) {
            v = valuesIn(ctx, v, p.type(), p.multiplicity().isMany() ? p.multiplicity() : Multiplicity.Bounded.ZERO_ONE);
        } else if (!PlatformTypes.isVariant(p.type())) {
            // the platform's own to(@T) seam: -> becomes ->> + CAST
            v = new TypedCast(v, p.type(), new ExprType(p.type(), object ? p.multiplicity()
                    : Multiplicity.Bounded.ZERO_ONE), TypedCast.PURE_CAST);
        }
        // conform to the declared [1] BY EMISSION (toOne erases
        // value-wise in SQL — an absent key stays a NULL cell)
        return !Multiplicity.Bounded.ONE.equals(p.multiplicity()) || object ? v : new TypedNativeCall(
                fn(ctx, com.legend.builtin.Pure.Lite.TRUST_ONE, 1), List.of(v), ExprType.one(p.type()));
    }

    /** The property whose list of plain values {@code read} reads of its record's cell; null where it reads none. */
    static @Nullable String listRead(TypedSpec read) {
        return read instanceof TypedNativeCall c && com.legend.builtin.Pure.AT_LEGEND_LITE_VALUES_IN
                .contains(c.callee().id()) && c.info().multiplicity().isMany()
                && c.args().get(0) instanceof TypedNativeCall get && get.args().get(1) instanceof TypedCString key
                        ? key.value() : null;
    }

    private static boolean isDate(Type type) {
        return type == Type.Primitive.DATE || type == Type.Primitive.DATE_TIME;
    }

    /** The document's reader of a property's values ({@code Pure.Lite.VALUES_IN}). */
    private static TypedSpec valuesIn(ModelContext ctx, TypedSpec json, Type type, Multiplicity size) {
        Type any = new Type.ClassType(PlatformTypes.ANY);
        return new TypedNativeCall(fn(ctx, com.legend.builtin.Pure.Lite.VALUES_IN, 3),
                List.of(json, new TypedTypeRef(type, ExprType.one(type)),
                        new TypedTypeRef(any, new ExprType(any, size))), new ExprType(type, size));
    }

    private static TypedSpec data(TypedVariable row) {
        return new TypedPropertyAccess(row, DATA, ExprType.one(VARIANT));
    }

    private static TypedSpec column(TypedVariable row, Type.Column column) {
        return new TypedPropertyAccess(row, column.name(), new ExprType(column.type(), column.multiplicity()));
    }

    /** What the record {@code json} holds under {@code key}. */
    private static TypedSpec get(ModelContext ctx, TypedSpec json, String key) {
        // the STRING-key overload (real get.pure has two 2-arg forms:
        // String key and Integer index — audit slice 2 registered both)
        TypedFunction getFn = ctx.findFunction(com.legend.builtin.NativeFn.ResolverForm.VARIANT_GET.fqn())
                .stream()
                .filter(f -> f.parameters().size() == 2
                        && f.parameters().get(1).type() == Type.Primitive.STRING)
                .findFirst().orElseThrow(() -> new IllegalStateException(
                        "resolver bug: the String-key variant get overload"
                        + " is not in the catalog"));
        return new TypedNativeCall(getFn, List.of(json, new TypedCString(key, ExprType.one(Type.Primitive.STRING))),
                new ExprType(VARIANT, Multiplicity.Bounded.ZERO_ONE));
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
