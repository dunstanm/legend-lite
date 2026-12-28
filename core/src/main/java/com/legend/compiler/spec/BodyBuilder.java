// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.base.Nullable;
import com.legend.builtin.NativeFn;
import com.legend.builtin.Pure;
import com.legend.compiler.NameResolver;
import com.legend.compiler.ResolvedNames;
import com.legend.error.NotImplementedException;
import com.legend.model.ClassDefinition;
import com.legend.model.FunctionDefinition;
import com.legend.model.MappingExpansion;
import com.legend.model.SetBody;
import com.legend.model.SetNode;
import com.legend.platform.CoreFn;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * What the body of a function a mapping generates is written with: one operation for each thing a body can hold.
 *
 * <p>The writing hands on what an operation answers and never looks inside it. A function of a row is given as one, and
 * is asked once, over the rows as they are then: rows are finished before anything reads one of them.
 */
public final class BodyBuilder {

    // =====================================================================
    //  Rows
    // =====================================================================

    /** The rows of {@code store}'s {@code table}. */
    public SetNode table(String store, String table) {
        return new SetNode.Call("tableReference", List.of(new SetNode.Element(store), new SetNode.Text(table)));
    }

    /** Every instance of {@code classFqn}. */
    public SetNode extent(String classFqn) {
        return call("getAll", new SetNode.Element(classFqn));
    }

    /** What the generated function {@code fqn} answers: a set's instances, a view's rows. */
    public SetNode function(String fqn) {
        return exact(fqn);
    }

    /** The rows, or the values, that {@code condition} keeps. */
    public SetNode filter(SetNode rows, String row, UnaryOperator<SetNode> condition) {
        return call("filter", rows, ofOne(row, condition));
    }

    /** What {@code value} answers for each. */
    public SetNode map(SetNode rows, String row, UnaryOperator<SetNode> value) {
        return call("map", rows, ofOne(row, value));
    }

    /** The rows made of {@code columns}. */
    public SetNode project(SetNode rows, String row, Function<SetNode, List<Column>> columns) {
        return call("project", rows, columns(row, columns));
    }

    /** The rows with {@code columns} beside their own. */
    public SetNode extend(SetNode rows, String row, Function<SetNode, List<Column>> columns) {
        return call("extend", rows, columns(row, columns));
    }

    /** The rows' {@code columns} alone. */
    public SetNode select(SetNode rows, List<String> columns) {
        return call("select", rows, named(columns));
    }

    /** Each row once. */
    public SetNode distinct(SetNode rows) {
        return call("distinct", rows);
    }

    /** The rows told apart by {@code columns}. */
    public SetNode distinct(SetNode rows, List<String> columns) {
        return call("distinct", rows, named(columns));
    }

    /** The rows of both. */
    public SetNode concatenate(SetNode first, SetNode second) {
        return call("concatenate", first, second);
    }

    /** One row for each group of the rows that agree on {@code keys}. */
    public SetNode groupBy(SetNode rows, String row, Function<SetNode, Grouping> grouping) {
        SetNode.Row of = new SetNode.Row(row);
        Grouping written = grouping.apply(of);
        return exact(Pure.Lite.GROUP_BY_COMPUTED_KEYS, rows, columns(of, written.keys()),
                aggregates(of, written.aggregates()));
    }

    /** One row for all the rows. */
    public SetNode aggregate(SetNode rows, String row, Function<SetNode, List<Aggregate>> aggregates) {
        SetNode.Row of = new SetNode.Row(row);
        return call("aggregate", rows, aggregates(of, aggregates.apply(of)));
    }

    /**
     * The rows with the row of {@code joined} each meets beside them, under the name {@code slot}.
     *
     * @param frame the name the joined rows are read under in the database, where it is not their own
     */
    public SetNode join(SetNode rows, String slot, @Nullable String frame, SetNode joined, BinaryOperator<SetNode> on) {
        return join(rows, "s", "t", slot, frame, joined, on);
    }

    /** {@link #join}, its two rows under names a person cannot write: the condition holds what a person wrote. */
    public SetNode joinAsWritten(SetNode rows, String slot, SetNode joined, BinaryOperator<SetNode> on) {
        return join(rows, own("_mj0"), own("_mj1"), slot, null, joined, on);
    }

    private SetNode join(SetNode rows, String left, String right, String slot, @Nullable String frame, SetNode joined,
            BinaryOperator<SetNode> on) {
        return exact(Pure.Lite.JOIN_SLOT, rows, slot(slot, joined, frame), ofTwo(left, right, on));
    }

    /**
     * The rows with the instances of {@code classFqn} each is linked to beside them, under the name {@code slot}.
     *
     * @param through the rows {@code classFqn}'s instances are made of
     * @param setId the set they are made by, where it is not the class's own
     */
    public SetNode navigate(SetNode rows, String slot, String classFqn, SetNode through, BinaryOperator<SetNode> on,
            @Nullable String setId) {
        SetNode.Col to = slot(slot, extent(classFqn), null);
        SetNode.Lambda condition = ofTwo("s", "t", on);
        return setId == null ? exact(Pure.Lite.LEGACY_NAVIGATE, rows, to, through, condition)
                : exact(Pure.Lite.LEGACY_NAVIGATE, rows, to, through, condition, new SetNode.Text(setId));
    }

    /** {@link #navigate} to the instances of several sets, each by a route of its own. */
    public SetNode navigate(SetNode rows, String slot, String classFqn, List<Route> routes) {
        List<SetNode> written = new ArrayList<>(routes.size());
        for (Route route : routes) {
            written.add(route.written());
        }
        return exact(Pure.Lite.LEGACY_NAVIGATE, rows, slot(slot, extent(classFqn), null), new SetNode.Many(written));
    }

    /**
     * A way from {@code rows} to the instances one set makes.
     *
     * @param function the set's function
     * @param through the rows its instances are made of
     */
    public Route route(SetNode rows, String function, SetNode through, BinaryOperator<SetNode> on) {
        return new Route(exact(Pure.Lite.ROUTE, function(function), through, ofTwo("s", "t", on)));
    }

    /**
     * What an association's function says: which rows of {@code firstRows}, of the end the function's first parameter
     * is, go with which of {@code secondRows}.
     */
    public SetNode linked(SetNode firstRows, SetNode secondRows, BinaryOperator<SetNode> on) {
        return linked(firstRows, secondRows, ofTwo("srcRow", "tgtRow", on));
    }

    /** {@link #linked}, by a condition a person wrote, whose own variables none of the rows' names can be. */
    public SetNode linkedAsWritten(SetNode firstRows, SetNode secondRows, BinaryOperator<SetNode> on) {
        return linked(firstRows, secondRows, ofTwo(own("srcRow"), own("tgtRow"), on));
    }

    /** The same of the instances the sets {@code firstSet} and {@code secondSet} build. */
    public SetNode linkedAsWritten(String firstSet, String secondSet, BinaryOperator<SetNode> on) {
        return linked(text(firstSet), text(secondSet), ofTwo(own("srcRow"), own("tgtRow"), on));
    }

    private SetNode linked(SetNode first, SetNode second, SetNode.Lambda on) {
        return exact(Pure.Lite.LEGACY_ASSOC_PREDICATE, parameter("a"), parameter("b"), first, second, on);
    }

    /** A column of rows being made. */
    public record Column(String name, SetNode value) {
    }

    /** A column of a group: what it takes of each row, and what it makes of what it took. */
    public record Aggregate(String name, SetNode of, UnaryOperator<SetNode> reduced) {
    }

    /** What rows are grouped by, and what each group holds beside it. */
    public record Grouping(List<Column> keys, List<Aggregate> aggregates) {
    }

    /** What {@link #route} answers. */
    public record Route(SetNode written) {
    }

    // =====================================================================
    //  Values
    // =====================================================================

    /** A parameter of the function. */
    public SetNode parameter(String name) {
        return new SetNode.Row(name);
    }

    /** {@code from}'s column, slot or property {@code name}. */
    public SetNode read(SetNode from, String name) {
        return new SetNode.Read(from, name);
    }

    /** {@code value}, taken as exactly one. */
    public SetNode one(SetNode value) {
        return new SetNode.Trusted(value);
    }

    public SetNode text(String value) {
        return new SetNode.Text(value);
    }

    public SetNode whole(Number value) {
        return new SetNode.Whole(value);
    }

    public SetNode real(double value) {
        return new SetNode.Real(value);
    }

    public SetNode truth(boolean value) {
        return new SetNode.Truth(value);
    }

    /** The value {@code value} of the enumeration {@code enumFqn}. */
    public SetNode enumValue(String enumFqn, String value) {
        return new SetNode.EnumOf(enumFqn, value);
    }

    /** No value. */
    public SetNode none() {
        return new SetNode.Many(List.of());
    }

    public SetNode many(List<SetNode> values) {
        return new SetNode.Many(values);
    }

    /** A platform function by its bare name. */
    public SetNode call(String name, SetNode... args) {
        return call(name, List.of(args));
    }

    public SetNode call(String name, List<SetNode> args) {
        NameResolver.CallNames named = NameResolver.builtCallNames(name, args.size());
        return new SetNode.Call(named.function(), args, named.referents(), false);
    }

    /** The function {@code fqn}. */
    public SetNode exact(String fqn, SetNode... args) {
        return exact(fqn, List.of(args));
    }

    public SetNode exact(String fqn, List<SetNode> args) {
        return new SetNode.Call(fqn, args);
    }

    /** The function {@code name} means here, one of {@code candidates}. */
    public SetNode among(String name, List<String> candidates, List<SetNode> args) {
        return new SetNode.Call(name, args, candidates, false);
    }

    /** An operator between {@code operands}, one of {@code candidates}. */
    public SetNode runAmong(String operator, List<String> candidates, List<SetNode> operands) {
        return new SetNode.Call(operator, List.of(new SetNode.Many(operands)), candidates, true);
    }

    /** An operator between {@code operands}, by its bare name. */
    public SetNode run(String operator, SetNode... operands) {
        return run(operator, List.of(operands));
    }

    public SetNode run(String operator, List<SetNode> operands) {
        NameResolver.CallNames named = NameResolver.builtCallNames(operator, 1);
        return runAmong(named.function(), named.referents(), operands);
    }

    /** {@code then} where {@code condition} holds, else {@code otherwise}. */
    public SetNode choice(SetNode condition, SetNode then, SetNode otherwise) {
        return call("if", condition, ofNone(then), ofNone(otherwise));
    }

    /** {@link #choice}, which raises {@code message} where {@code condition} is not; {@code instance}: a value of the
     *  type it would have. */
    public SetNode choiceOrRaise(SetNode condition, SetNode then, String message, SetNode instance) {
        return call("if", condition, ofNone(then),
                new SetNode.Lambda(List.of(), List.of(call("fail", text(message)), instance)));
    }

    /** {@code value} cast to {@code type}. */
    public SetNode cast(SetNode value, String type) {
        return call("cast", value, type(type));
    }

    /** The document {@code value} read as one {@code type}. */
    public SetNode to(SetNode value, String type) {
        return call("to", value, type(type));
    }

    /** The document {@code value} read as several of {@code type}. */
    public SetNode toMany(SetNode value, String type) {
        return call(CoreFn.TO_MANY.parseName(), value, type(type));
    }

    /** {@code value} converted to {@code type}, as its property declares it. */
    public SetNode convertedAsDeclared(SetNode value, String type) {
        return exact(Pure.Lite.CAST_AS_DECLARED, value, type(type));
    }

    /** {@code value} converted to a text, as its property declares it. */
    public SetNode textAsDeclared(SetNode value) {
        return exact(Pure.Lite.CAST_AS_DECLARED, value);
    }

    /** {@code value} taken as of {@code type}, as its property declares it; nothing is converted. */
    public SetNode takenAsDeclared(SetNode value, String type) {
        return exact(Pure.Lite.TYPE_AS_DECLARED, value, type(type));
    }

    /** {@code value} taken as a text, as its property declares it; nothing is converted. */
    public SetNode takenAsText(SetNode value) {
        return exact(Pure.Lite.TYPE_AS_DECLARED, value);
    }

    /** {@code value} read as the document it holds. */
    public SetNode document(SetNode value) {
        return exact(Pure.Lite.CAST_AS_DECLARED, value, new SetNode.TypeOf(
                com.legend.compiler.element.type.PlatformTypes.VARIANT));
    }

    /** An expression a person wrote. */
    public SetNode written(ValueSpecification written) {
        return new SetNode.Pure(written);
    }

    /** An expression a person wrote, where its variables stand for {@code views}. */
    public SetNode written(ValueSpecification written, Map<String, View> views) {
        return new SetNode.Pure(written, written(views));
    }

    /**
     * {@code value} handed to the set {@code setId}, which builds an instance of {@code classFqn} from it, for
     * {@code property} of {@code mapping}. {@code given}: the classes the set builds from, by which the value is
     * checked, none where that is not known; {@code union}: the set is one of several.
     */
    public SetNode handed(SetNode value, String classFqn, String setId, String mapping, String property,
            List<String> given, boolean union) {
        return new SetNode.Handed(classFqn, value, setId,
                given.isEmpty() ? null : new SetNode.Handoff(mapping, property, given, union));
    }

    /** What a person's variable stands for: {@code row}, every property of which is a column of its name. */
    public View whole(SetNode row) {
        return new View(new SetNode.View(row));
    }

    /** What a person's variable stands for: {@code row}, but for the properties of {@code reads}, each of which is what
     *  that gives. */
    public View whole(SetNode row, Map<String, SetNode> reads) {
        return new View(new SetNode.View(row, true, reads, Map.of()));
    }

    /** What a person's variable stands for: {@code row}, and what each property an expression reads of it is. */
    public View view(SetNode row, Map<String, SetNode> reads, Map<String, View> through) {
        return new View(new SetNode.View(row, false, reads, written(through)));
    }

    private static Map<String, SetNode.View> written(Map<String, View> views) {
        Map<String, SetNode.View> written = new LinkedHashMap<>();
        views.forEach((name, view) -> written.put(name, view.written()));
        return written;
    }

    /** What a person's variable stands for. */
    public record View(SetNode.View written) {
    }

    /** {@code body}, which a person wrote over the {@code parameters} and over what {@code views} make of its
     *  variables, to be typed as a function's is. */
    public MappingExpansion.Program program(List<FunctionDefinition.ParameterDefinition> parameters,
            Map<String, View> views, List<ValueSpecification> body) {
        return new MappingExpansion.Program(parameters, List.of(), written(views), body);
    }

    // =====================================================================
    //  Instances
    // =====================================================================

    /**
     * What a line gives its property.
     *
     * @param stored the property as its class declares it, for a value that is to be as declared; null for one taken as
     *        it is written
     * @param refused whether lite does not support the line
     */
    public record Field(String name, SetNode value, boolean local,
            ClassDefinition.@Nullable PropertyDefinition stored, boolean refused) {
    }

    /** What {@code value} writes for the property {@code name}: where lite does not support it, its refusal, raised by
     *  what reads the property. */
    public Field field(String name, boolean local, ClassDefinition.@Nullable PropertyDefinition stored,
            Supplier<SetNode> value) {
        try {
            return new Field(name, value.get(), local, stored, false);
        } catch (NotImplementedException gap) {
            return refused(name, local, gap);
        }
    }

    /** The property {@code name}, whose line lite does not support. */
    public Field refused(String name, boolean local, NotImplementedException gap) {
        return new Field(name, new SetNode.Unsupported(gap), local, null, true);
    }

    /** An instance of {@code classFqn}. */
    public SetNode instance(String classFqn, Collection<Field> fields) {
        return instance(classFqn, fields, List.of());
    }

    /** An instance of {@code classFqn}; {@code again} holds what a second line gives a property that takes one. */
    public SetNode instance(String classFqn, Collection<Field> fields, Collection<Field> again) {
        List<SetNode.Bound> bounds = new ArrayList<>(fields.size() + again.size());
        for (Field field : fields) {
            bounds.add(new SetNode.Bound(field.name(), asDeclared(field), field.local()));
        }
        for (Field field : again) {
            bounds.add(new SetNode.Bound(field.name(), field.value(), field.local()));
        }
        return exact(AppliedFunction.NEW, new SetNode.Element(classFqn), new SetNode.Made(classFqn, bounds));
    }

    /** The body of a set's function: an instance of {@code classFqn} for each of {@code rows}. */
    public SetBody set(String classFqn, SetNode rows, String row, Function<SetNode, Lines> lines) {
        SetNode.Row of = new SetNode.Row(row);
        Lines written = lines.apply(of);
        List<SetBody.Line> out = new ArrayList<>(written.fields().size() + written.again().size());
        for (Field field : written.fields()) {
            SetNode value = asDeclared(field);
            String column = field.local() ? null : columnOf(field.value(), of);
            out.add(new SetBody.Line(field.name(), value, field.local(), column,
                    column != null && value instanceof SetNode.Trusted));
        }
        for (Field field : written.again()) {
            out.add(new SetBody.Line(field.name(), field.value(), field.local(), null, false));
        }
        return new SetBody(classFqn, rows, of, out);
    }

    /** The body of the function of a set of {@code classFqn} whose lines are {@code of}'s, over {@code rows}. */
    public SetBody set(String classFqn, SetNode rows, SetBody of) {
        return new SetBody(classFqn, rows, of.row(), of.lines());
    }

    /** What a set's lines give its properties; {@code again} as in {@link #instance}. */
    public record Lines(Collection<Field> fields, Collection<Field> again) {
    }

    /** The column {@code value} is a plain read of. */
    private static @Nullable String columnOf(SetNode value, SetNode.Row row) {
        return value instanceof SetNode.Read read && row.equals(read.receiver()) ? read.property() : null;
    }

    private static final Set<String> PRIMITIVES = Set.of("Integer", "String", "Float", "Boolean", "Decimal", "Number",
            "StrictDate", "DateTime", "Date");
    private static final String PLATFORM_TYPES = "meta::pure::metamodel::type::";

    /** {@code field}'s value as its property declares it: a document's field read as the declared type, and one value
     *  where the property takes exactly one. */
    private SetNode asDeclared(Field field) {
        ClassDefinition.PropertyDefinition stored = field.stored();
        SetNode value = field.value();
        if (stored == null) {
            return value;
        }
        String primitive = stored.type() instanceof TypeExpression.NameRef of ? primitive(of.name()) : null;
        if (primitive != null && untyped(value)) {
            value = to(value, primitive);
        }
        return stored.multiplicity() instanceof Multiplicity.Concrete m && m.lowerBound() == 1
                && Integer.valueOf(1).equals(m.upperBound()) && !takenAsItIs(value) ? one(value) : value;
    }

    /** The platform's primitive {@code name} names, by its simple name: its name alone or the platform's path, so that a
     *  person's own {@code model::Integer} is none. */
    public static @Nullable String primitive(String name) {
        String simple = name.startsWith(PLATFORM_TYPES) ? name.substring(PLATFORM_TYPES.length()) : name;
        return PRIMITIVES.contains(simple) ? simple : null;
    }

    /** Whether {@code value} reads a document's field with no type stated. */
    private static boolean untyped(SetNode value) {
        String function = value instanceof SetNode.Call call ? call.function()
                : value instanceof SetNode.Pure pure && pure.written() instanceof AppliedFunction written
                        ? written.function() : null;
        return NativeFn.RowGetter.GET.property().equals(function);
    }

    /** Whether {@code value} is a link or an instance, which a property that takes exactly one takes as it is. */
    private static boolean takenAsItIs(SetNode value) {
        return value instanceof SetNode.Call call ? takenAsItIs(call.function(), call.referents())
                : value instanceof SetNode.Pure pure && pure.written() instanceof AppliedFunction written
                        && takenAsItIs(written.function(), written.referents());
    }

    private static boolean takenAsItIs(String function, List<String> referents) {
        return ResolvedNames.form(function, referents).filter(form -> form == CoreFn.NAVIGATE).isPresent()
                || function.equals(Pure.Lite.LEGACY_NAVIGATE)
                || function.equals(Pure.Lite.OTHERWISE)
                || function.equals(AppliedFunction.NEW);
    }

    // =====================================================================
    //  Parts of a call
    // =====================================================================

    private static SetNode.Lambda ofNone(SetNode value) {
        return new SetNode.Lambda(List.of(), List.of(value));
    }

    private static SetNode.Lambda ofOne(String row, UnaryOperator<SetNode> value) {
        SetNode.Row of = new SetNode.Row(row);
        return new SetNode.Lambda(List.of(of), List.of(value.apply(of)));
    }

    private static SetNode.Lambda ofTwo(String first, String second, BinaryOperator<SetNode> value) {
        SetNode.Row left = new SetNode.Row(first);
        SetNode.Row right = new SetNode.Row(second);
        return new SetNode.Lambda(List.of(left, right), List.of(value.apply(left, right)));
    }

    /** {@code name} as no person can write it. */
    public static String own(String name) {
        return SetNode.Row.own(name).name();
    }

    private static SetNode.TypeOf type(String name) {
        return new SetNode.TypeOf(NameResolver.builtTypeName(name));
    }

    private static SetNode.Cols columns(String row, Function<SetNode, List<Column>> columns) {
        SetNode.Row of = new SetNode.Row(row);
        return columns(of, columns.apply(of));
    }

    private static SetNode.Cols columns(SetNode.Row row, List<Column> columns) {
        List<SetNode.Col> cols = new ArrayList<>(columns.size());
        for (Column column : columns) {
            cols.add(new SetNode.Col(column.name(), new SetNode.Lambda(List.of(row), List.of(column.value())), null));
        }
        return new SetNode.Cols(cols);
    }

    private static SetNode.Cols aggregates(SetNode.Row row, List<Aggregate> aggregates) {
        List<SetNode.Col> cols = new ArrayList<>(aggregates.size());
        for (Aggregate aggregate : aggregates) {
            cols.add(new SetNode.Col(aggregate.name(), new SetNode.Lambda(List.of(row), List.of(aggregate.of())),
                    ofOne("vals", aggregate.reduced())));
        }
        return new SetNode.Cols(cols);
    }

    private static SetNode.Cols named(List<String> columns) {
        List<SetNode.Col> cols = new ArrayList<>(columns.size());
        for (String column : columns) {
            cols.add(new SetNode.Col(column, null, null));
        }
        return new SetNode.Cols(cols);
    }

    private static SetNode.Col slot(String name, SetNode rows, @Nullable String frame) {
        return new SetNode.Col(name, ofNone(rows), null, frame);
    }
}
