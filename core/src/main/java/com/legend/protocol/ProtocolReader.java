// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol;

import com.legend.json.Json;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.CBoolean;
import com.legend.protocol.spec.CByteArray;
import com.legend.protocol.spec.CDate;
import com.legend.protocol.spec.CDecimal;
import com.legend.protocol.spec.CFloat;
import com.legend.protocol.spec.CInteger;
import com.legend.protocol.spec.CLatestDate;
import com.legend.protocol.spec.CString;
import com.legend.protocol.spec.CTime;
import com.legend.protocol.spec.EnumValue;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.PackageableElementPtr;
import com.legend.protocol.spec.PureCollection;
import com.legend.protocol.spec.TypeAnnotation;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;
import com.legend.values.PureDateLiteral;
import com.legend.values.PureTimeLiteral;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Protocol JSON &rarr; the value-specification records the parser produces &mdash; the MIRROR of
 * {@link ProtocolEmitter}'s value-specification rules, so an upstream {@code pure/v1} request (a
 * {@code function} or {@code lambda} field) compiles exactly as the same query written in text
 * (docs/UPSTREAM_ENDPOINTS_DESIGN_2026_09_27.md, U1), and so every value specification inside a model
 * reads back to records that emit the same bytes ({@link ModelReader}, the protocol program's read leg).
 *
 * <p>Every wire quirk the emitter reproduces is undone here, rule for rule: an enum value arrives as a
 * {@code property} on a {@code packageableElementPtr}; a {@code receiver.name(args)} call as a
 * {@code property} with its arguments after the receiver; {@code ^X(k=v)} as a {@code func new} over a
 * {@code Class<X>} type instance; {@code #>{db.schema.T}#} as a {@code classInstance} of type {@code ">"}
 * with a path; the root package as a literal {@code null}. A {@code _type} (or {@code classInstance}
 * type) with no rule here is REFUSED, naming it &mdash; never skipped, never guessed; so is a field no
 * rule takes ({@link Wire}). Positions come from {@code sourceInformation} when the JSON carries it, and
 * are absent otherwise. Islands and literals with a shape of their own read in {@link SpecIslandReader}.
 */
public final class ProtocolReader {

    private ProtocolReader() {
    }

    /**
     * How deep a lambda's JSON may nest: a query built as protocol JSON nests a few levels per chained function, so the
     * JSON library's default (64, sized for configuration files) would refuse a long one; 1024 still bounds a hostile one.
     */
    private static final Json.Config DEPTH = new Json.Config(1024);

    /** A {@code {"_type":"lambda",...}} object, as text, read at the lambda depth limit. */
    public static LambdaFunction lambda(String json) {
        Node lambda = Node.read(json, DEPTH);
        if (!lambda.isObject()) {
            throw new IllegalArgumentException("protocol JSON: a lambda is not a JSON object");
        }
        return lambdaNode(lambda);
    }

    /**
     * A {@code {"_type":"lambda",...}} object a caller already holds as a tree: written and read again (its places
     * are no text's, so a refusal names none). Older protocol shapes are read as upstream reads them, by the rules
     * that meet them ({@link #varType}, {@link OlderSpecReader#converted}).
     */
    public static LambdaFunction lambda(Json.Obj o) {
        return lambdaNode(Node.of(o));
    }

    /**
     * The {@code {"_type":"lambda",...}} object at {@code at} in a text's index: a request's lambda read where the
     * request's text was indexed (the edge's routes, one pass over the text).
     */
    public static LambdaFunction lambda(com.legend.json.JsonTape tape, int at) {
        return lambdaNode(new Node(tape, at));
    }

    /** A lambda node. */
    static LambdaFunction lambdaNode(Node node) {
        Wire w = Wire.of(node, "lambda");
        String type = w.type();
        if (!"lambda".equals(type)) {
            throw w.refuseHere("expected a lambda, got _type '" + type + "'");
        }
        return w.placing(() -> readLambda(w));
    }

    /**
     * One value specification node. An older shape legend-engine still reads is brought to today's record first
     * ({@link OlderSpecReader}): a literal written as a {@code values} list, a single value's {@code multiplicity},
     * and the older {@code _type}s.
     */
    public static ValueSpecification valueSpec(Json.Node json) {
        return valueSpec(Node.of(json));
    }

    /**
     * The let a request binds a lambda's parameter with, {@code let name = value;}: what this reader reads of
     * {@code {"_type":"func","function":"letFunction","parameters":[{"_type":"string","value":name}, value]}}, the
     * value at {@code at} in a text's index (legend-engine's execute binds each parameter so: the edge's
     * {@code ExecuteInputs}; until 2026-12-16 it wrote that JSON into the lambda's, and read the lambda then).
     */
    public static ValueSpecification let(String name, com.legend.json.JsonTape tape, int at) {
        return let(name, new Node(tape, at));
    }

    /** {@link #let(String, com.legend.json.JsonTape, int)}, of a value a caller holds as a tree. */
    public static ValueSpecification let(String name, Json.Node value) {
        return let(name, Node.of(value));
    }

    /** As {@link #func} reads a let with no {@code sourceInformation}: its name a string with no span, its value a
     *  let's value. */
    private static ValueSpecification let(String name, Node value) {
        return new AppliedFunction("letFunction", List.of(new CString(name, null, false),
                SpecIslandReader.letValue(value, null)), List.of(), null, false, false, false, false, null, null);
    }

    /** {@link #valueSpec(Json.Node)}, of a value in a text's index. */
    static ValueSpecification valueSpec(Node node) {
        if (node.isNull()) {
            // the ROOT PACKAGE spelled '::' is a literal null on the wire
            return new PackageableElementPtr("::");
        }
        Wire w = Wire.of(node, "value specification");
        String type = w.type();
        if (type != null && OlderSpecReader.isValuesList(w, type)) {
            return w.read(v -> OlderSpecReader.valuesList(v, type));
        }
        return w.placing(() -> {
            OlderSpecReader.singleValue(w, type);
            return w.read(SPECS, type, "value specification");
        });
    }

    /** The reader rule for each value-specification {@code _type} on the wire: today's, then the older ones. */
    private static final Map<String, Function<Wire, ValueSpecification>> SPECS = OlderSpecReader.withOlder(Map.ofEntries(
            Map.entry("lambda", ProtocolReader::readLambda),
            Map.entry("var", ProtocolReader::variableRef),
            Map.entry("func", ProtocolReader::func),
            Map.entry("property", ProtocolReader::property),
            Map.entry("collection", w -> new PureCollection(w.listOrEmpty("values", ProtocolReader::valueSpec),
                    collectionSpan(w))),
            Map.entry("string", ProtocolReader::string),
            Map.entry("boolean", w -> new CBoolean(w.bool("value"), w.span())),
            Map.entry("integer", w -> integer(w.take("value"), w.span())),
            Map.entry("float", ProtocolReader::floating),
            Map.entry("decimal", w -> new CDecimal(w.decimal("value"), w.span())),
            Map.entry("strictDate", w -> date(w, true)),
            Map.entry("dateTime", w -> date(w, false)),
            Map.entry("latestDate", w -> new CLatestDate(w.span())),
            Map.entry("strictTime", ProtocolReader::time),
            Map.entry("packageableElementPtr", w -> pointer(w, false)),
            Map.entry("unitType", w -> pointer(w, true)),
            Map.entry("enumValue", w -> new EnumValue(w.str("fullPath"), w.str("value"), null, w.span(), true)),
            Map.entry("byteArray", w -> new CByteArray(w.str("value"), w.span())),
            Map.entry("classInstance", SpecIslandReader::classInstance),
            Map.entry("genericTypeInstance", SpecIslandReader::typeInstance)));

    // ---------------------------------------------------------------------
    // Lambdas and variables
    // ---------------------------------------------------------------------

    private static LambdaFunction readLambda(Wire w) {
        // left out: none, as the engine's LambdaFunction starts them
        List<Variable> params = w.listOrEmpty("parameters", ProtocolReader::lambdaParameter);
        List<ValueSpecification> body = w.list("body", ProtocolReader::valueSpec);
        return w.done(new LambdaFunction(params, body, w.span()));
    }

    /**
     * A lambda parameter: an UNTYPED one is the bare {@code {"_type":"var","name":...}} (no span, no
     * multiplicity); a TYPED one carries its type, multiplicity and the span of its declaration.
     */
    private static Variable lambdaParameter(Node node) {
        Wire w = Wire.of(node, "lambda parameter");
        expectVar(w);
        TypeExpression type = varType(w);
        if (type == null) {
            // a class constraint's $this: the engine's grammar writes its multiplicity and no type
            Node m = w.opt("multiplicity");
            return w.done(m == null ? new Variable(w.str("name"))
                    : new Variable(w.str("name"), null, multiplicity(m), null));
        }
        return w.done(new Variable(w.str("name"), type, multiplicity(w.take("multiplicity")), w.span()));
    }

    /**
     * A variable's type, as legend-engine reads a {@code var}: its {@code genericType}; or, in the older protocol
     * ({@code Variable.VariableDeserializer}, "backward compatibility - old protocol"), the type its {@code class}
     * names when it has no {@code genericType}; and a {@code Result} with no type argument is {@code Result<Any|1..*>}
     * (the engine's protocol converter, {@code CorePureProtocolExtension}). {@code null} when the variable has
     * neither; a {@code class} that is not a name is left, for {@link Wire#done} to refuse. (Until 2026-12-16 a walk
     * of the whole JSON, {@code ProtocolUpgrade}, wrote both into the JSON before it was read.)
     */
    static @com.legend.base.Nullable TypeExpression varType(Wire v) {
        Node gt = v.opt("genericType");
        if (gt != null) {
            return genericType(gt, true);
        }
        Node named = v.node().field("class");
        if (named == null || !named.isString()) {
            return null;
        }
        v.take("class");
        String path = named.string();
        return isResult(path) ? resultOfAny(path, List.of(), null) : new TypeExpression.NameRef(path, null);
    }

    /** {@link #varType}, which a variable must have: refused, as a field it lacks, when it has none. */
    static TypeExpression varTypeOf(Wire v) {
        TypeExpression type = varType(v);
        if (type == null) {
            throw v.refuseHere(v.where() + " has no 'genericType'");
        }
        return type;
    }

    /**
     * A variable's type taken and not read (a declaration whose type the reader does not trust): its
     * {@code genericType}, or the older {@code class} naming it ({@link #varType}); refused when it has neither.
     */
    static void varTypeUnread(Wire v) {
        if (v.opt("genericType") != null) {
            return;
        }
        Node named = v.node().field("class");
        if (named == null || !named.isString()) {
            throw v.refuseHere(v.where() + " has no 'genericType'");
        }
        v.take("class");
    }

    private static boolean isResult(String path) {
        return "meta::pure::mapping::Result".equals(path) || "Result".equals(path);
    }

    /**
     * {@code Result<Any|1..*>} as the reader reads it: the grammar's bare {@code Result} when so named and with no
     * type-variable values, the generic type otherwise.
     */
    private static TypeExpression resultOfAny(String path, List<ValueSpecification> tvv,
            @com.legend.base.Nullable SourceInfo pos) {
        return "Result".equals(path) && tvv.isEmpty() ? new TypeExpression.NameRef(path, pos)
                : new TypeExpression.Generic(path, List.of(new TypeExpression.NameRef(ANY, null)), List.of("1..*"),
                        tvv, pos);
    }

    private static final String ANY = "meta::pure::metamodel::type::Any";

    private static void expectVar(Wire w) {
        String type = w.type();
        if (!"var".equals(type)) {
            throw Wire.refuse("expected a var, got _type '" + type + "'");
        }
    }

    /**
     * A variable REFERENCE ({@code $x}): name and span. Older JSON (the engine's Pure-side serializer) also writes
     * the variable's type and multiplicity on a reference; the engine then declares the variable with that type
     * ({@code ValueSpecificationBuilder.visit(Variable)}), so the record keeps both. One without the other the
     * engine reads and ignores: refused.
     */
    private static ValueSpecification variableRef(Wire w) {
        String name = w.str("name");
        TypeExpression type = varType(w);
        Node m = w.opt("multiplicity");
        if ((type == null) != (m == null)) {
            throw w.refuseHere("variable reference $" + name + " has a " + (type == null ? "multiplicity" : "type")
                    + " and no " + (type == null ? "type" : "multiplicity") + ": the engine ignores it alone");
        }
        return type == null ? new Variable(name, null, null, w.span())
                : new Variable(name, type, multiplicity(m), w.span());
    }

    // ---------------------------------------------------------------------
    // Applications
    // ---------------------------------------------------------------------

    /**
     * A {@code func}. Two spellings come back to the record the grammar builds: {@code ^X(...)} (a
     * {@code new} over a {@code Class<X>} type instance, {@link SpecIslandReader#newInstance}), and every
     * other call, kept as written ({@code let}'s name string, the caret specials {@code pair}/{@code col}
     * the engine desugars to, a table reference spelled as a call). An {@code fControl} (the overload's id,
     * written by the engine's Pure-side serializer and its {@code new} converter, which the engine only checks to
     * log a warning: {@code CompileContext.testFunction}) is kept on the record as a written detail and written back.
     */
    private static ValueSpecification func(Wire w) {
        String fControl = w.optStr("fControl");
        String function = w.str("function");
        List<Node> raw = w.arrOrEmpty("parameters");   // left out: none, as the engine's AppliedFunction starts
        SourceInfo pos = w.span();
        if (AppliedFunction.NEW.equals(function)) {
            // a new of the four classes the engine's converter makes a call of: that call
            AppliedFunction call = OlderSpecReader.converted(raw, pos);
            if (call != null) {
                return call;
            }
            ValueSpecification ni = SpecIslandReader.newInstance(raw, pos);
            if (ni instanceof AppliedFunction af) {
                return af.withWrittenDetails(fControl, null);
            }
        }
        List<ValueSpecification> params = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            // a let's value is read knowing the let's span: a column spec there carries it outside (the let-value form)
            params.add("letFunction".equals(function) && i == 1 ? SpecIslandReader.letValue(raw.get(i), pos)
                    : valueSpec(raw.get(i)));
        }
        return new AppliedFunction(function, params, List.of(), pos, false, false, false, false, fControl, null);
    }

    /**
     * A {@code property} node is one of three things on the wire (the emitter's rules): an ENUM value
     * (one parameter, a {@code packageableElementPtr}), a {@code receiver.name(args)} call (arguments
     * after the receiver), or a plain property access. A {@code class} (the receiver's class, written by older
     * serializers, which no compile step of the engine's reads) is kept on the record as a written detail.
     */
    private static ValueSpecification property(Wire w) {
        List<ValueSpecification> params = w.listOrEmpty("parameters", ProtocolReader::valueSpec);
        String ownerClass = w.optStr("class");
        return propertyAccess(w.str("property"), params, w.span(), ownerClass);
    }

    /** A property access {@code receiver.name} or {@code receiver.name(args)}, or an enum value, as the parser builds it. */
    static ValueSpecification propertyAccess(String name, List<ValueSpecification> params,
            @com.legend.base.Nullable SourceInfo pos, @com.legend.base.Nullable String ownerClass) {
        if (params.isEmpty()) {
            throw Wire.refuse("a property node has no receiver: " + name);
        }
        if (params.size() == 1 && params.get(0) instanceof PackageableElementPtr ptr) {
            if (ownerClass != null) {
                throw Wire.refuse("an enum value " + ptr.fullPath() + "." + name + " written with a class ('"
                        + ownerClass + "'): no record carries it");
            }
            return new EnumValue(ptr.fullPath(), name, ptr.pos(), pos, false);
        }
        if (params.size() > 1) {
            return new AppliedFunction(name, params, List.of(), pos, true, false, false, false, null, ownerClass);
        }
        return new AppliedProperty(params.get(0), name, pos, ownerClass);
    }

    /**
     * A collection's multiplicity is its size, written twice; anything else has no record. Older JSON may leave the
     * values out (none, as the engine's Collection starts them) and then the multiplicity too (the engine's [0..0]).
     */
    private static @com.legend.base.Nullable SourceInfo collectionSpan(Wire w) {
        int size = w.arrOrEmpty("values").size();
        Node m = w.opt("multiplicity");
        if (m != null || size != 0) {
            multiplicityOfSize(w.take("multiplicity"), size, "collection");
        }
        return w.span();
    }

    /** {@code {"lowerBound":n,"upperBound":n}} where {@code n} is a collection's size. */
    static void multiplicityOfSize(Node m, int size, String what) {
        Multiplicity read = multiplicity(m);
        if (!(read instanceof Multiplicity.Concrete c) || c.lowerBound() != size || c.upperBound() == null
                || c.upperBound() != size) {
            throw Wire.refuse(what + " multiplicity " + read + " is not its size " + size);
        }
    }

    // ---------------------------------------------------------------------
    // Literals
    // ---------------------------------------------------------------------

    private static ValueSpecification string(Wire w) {
        Boolean multiLine = w.optBool("multiLine");
        if (multiLine != null && !multiLine) {
            throw Wire.refuse("a string with multiLine:false -- the wire never spells it");
        }
        return new CString(w.str("value"), w.span(), multiLine != null);
    }

    static CInteger integer(Node v, @com.legend.base.Nullable SourceInfo pos) {
        BigDecimal d = Wire.exact(v, "integer literal");
        BigInteger i;
        if (d.scale() > 0 && d.stripTrailingZeros().scale() > 0) {
            throw Wire.refuse("an integer literal whose value is not an integer: " + d);
        }
        i = d.toBigIntegerExact();
        return i.bitLength() <= 63 ? new CInteger(i.longValue(), pos) : new CInteger(i, pos);
    }

    /**
     * A float literal: the double the wire carries, and its exact digits only where they do not survive the
     * double (the parser's rule, NumberLiterals.floating) -- never for JSON the emitter wrote, whose float is a
     * double's own spelling.
     */
    private static ValueSpecification floating(Wire w) {
        double d = Wire.asDouble(w.take("value"), "float literal");
        BigDecimal exact = w.decimal("value");
        return new CFloat(d, exact.compareTo(java.math.BigDecimal.valueOf(d)) != 0 ? exact : null, w.span());
    }

    /**
     * A date literal. The wire carries the source spelling verbatim; a MONTH-precision value keeps a
     * leading {@code %} (the emitter's quirk), undone here. DAY precision is {@code strictDate}, every
     * other precision {@code dateTime}: a value on the other tag has no record that emits it.
     */
    private static ValueSpecification date(Wire w, boolean strict) {
        String written = w.str("value");
        String body = written.startsWith("%") ? written.substring(1) : written;
        PureDateLiteral value = PureDateLiteral.parse(body);
        boolean day = value.precision() == PureDateLiteral.Precision.DAY;
        boolean month = value.precision() == PureDateLiteral.Precision.MONTH;
        if (day != strict || month != written.startsWith("%")) {
            throw Wire.refuse("date literal '" + written + "' on the wrong tag for its precision");
        }
        return new CDate(value, body, w.span());
    }

    /** {@code %10:10:10} -- the value verbatim without the {@code %}; an out-of-range time keeps its text. */
    private static ValueSpecification time(Wire w) {
        String written = w.str("value");
        return new CTime(timeOrNull(written), written, w.span());
    }

    private static @com.legend.base.Nullable PureTimeLiteral timeOrNull(String written) {
        try {
            return PureTimeLiteral.parse(written);
        } catch (IllegalArgumentException outOfRange) {
            return null;
        }
    }

    /**
     * A {@code packageableElementPtr}, or a {@code unitType} -- the same pointer, a {@code ~} in its path. An older
     * {@code unitType} names its unit in a field of that name ({@code UnitType.UnitTypeDeserializer}).
     */
    static ValueSpecification pointer(Wire w, boolean unit) {
        String path = unit ? OlderSpecReader.oneOf(w, "unitType", "fullPath") : w.str("fullPath");
        if ((path.indexOf('~') >= 0) != unit) {
            throw Wire.refuse("pointer '" + path + "' on the wrong tag (a unit path has '~' and only a unit has)");
        }
        return new PackageableElementPtr(path, w.span());
    }

    // ---------------------------------------------------------------------
    // Types
    // ---------------------------------------------------------------------

    /**
     * The wire's {@code genericType}: a named type, a generic application (type arguments,
     * multiplicity arguments, type-variable values), or a relation type. The engine's backward-compat
     * {@code Result} -- written {@code Result<Any|1..*>} with a span-less {@code Any} -- is the bare
     * {@code Result} the grammar parsed.
     */
    static TypeExpression genericType(Node node) {
        return genericType(node, false);
    }

    /** A generic type; a variable's ({@code variable}) with the engine's {@code Result} rule ({@link #varType}). */
    private static TypeExpression genericType(Node node, boolean variable) {
        Wire gt = Wire.of(node, "genericType");
        if (variable) {
            TypeExpression result = resultWithNoArgument(gt);
            if (result != null) {
                return result;
            }
        }
        // a list older JSON leaves out is empty, as the engine's GenericType starts it
        List<Node> multArgs = gt.arrOrEmpty("multiplicityArguments");
        Wire raw = gt.obj("rawType");
        List<Node> typeArgs = gt.arrOrEmpty("typeArguments");
        List<ValueSpecification> tvv = new ArrayList<>();
        for (Node v : gt.arrOrEmpty("typeVariableValues")) {
            tvv.add(valueSpec(v));
        }
        String rawType = raw.type();
        if ("relationType".equals(rawType)) {
            if (!multArgs.isEmpty() || !typeArgs.isEmpty() || !tvv.isEmpty()) {
                throw Wire.refuse("a relation type with type, multiplicity or value arguments");
            }
            TypeExpression rt = new TypeExpression.RelationType(raw.list("columns", ProtocolReader::column));
            raw.done(rt);
            return gt.done(rt);
        }
        if (!"packageableType".equals(rawType)) {
            throw Wire.refuse("no reader rule for a generic type whose rawType is '" + rawType
                    + "' -- add the rule, do not drop it");
        }
        String path = raw.str("fullPath");
        SourceInfo pos = raw.span();
        raw.done(path);
        if (isBareResult(path, multArgs, typeArgs, tvv)) {
            return gt.done(new TypeExpression.NameRef(path, pos));
        }
        List<TypeExpression> args = new ArrayList<>(typeArgs.size());
        for (Node a : typeArgs) {
            args.add(genericType(a));
        }
        List<String> mults = new ArrayList<>(multArgs.size());
        for (Node m : multArgs) {
            mults.add(multiplicityText(multiplicity(m)));
        }
        return gt.done(args.isEmpty() && mults.isEmpty() && tvv.isEmpty()
                ? new TypeExpression.NameRef(path, pos)
                : new TypeExpression.Generic(path, args, mults, tvv, pos));
    }

    /**
     * A variable's {@code Result} with no type argument (none written, a JSON {@code null}, or none listed): the
     * engine's converter makes it {@code Result<Any|1..*>}, writing its type and multiplicity arguments over whatever
     * was written ({@code CorePureProtocolExtension}). {@code null} for any other type, read as written.
     */
    private static @com.legend.base.Nullable TypeExpression resultWithNoArgument(Wire gt) {
        Node peek = gt.node();
        Node raw = peek.field("rawType");
        if (raw == null || !"packageableType".equals(raw.type())) {
            return null;
        }
        Node named = raw.field("fullPath");
        Node args = peek.field("typeArguments");
        if (named == null || !named.isString() || !isResult(named.string())
                || args != null && !args.isNull() && !(args.isArray() && args.items().isEmpty())) {
            return null;
        }
        gt.opt("typeArguments");
        gt.opt("multiplicityArguments");
        List<ValueSpecification> tvv = gt.listOrEmpty("typeVariableValues", ProtocolReader::valueSpec);
        Wire r = gt.obj("rawType");
        r.type();
        String path = r.str("fullPath");
        SourceInfo pos = r.span();
        r.done(path);
        return gt.done(resultOfAny(path, tvv, pos));
    }

    /** {@code Result} with exactly the engine's synthesized {@code <Any|1..*>} (a span-less Any). */
    private static boolean isBareResult(String path, List<Node> multArgs, List<Node> typeArgs,
            List<ValueSpecification> tvv) {
        if (!"Result".equals(path) || multArgs.size() != 1 || typeArgs.size() != 1 || !tvv.isEmpty()) {
            return false;
        }
        Multiplicity m = multiplicity(multArgs.get(0));
        TypeExpression any = genericType(typeArgs.get(0));
        return m.equals(new Multiplicity.Concrete(1, null)) && any instanceof TypeExpression.NameRef n
                && n.name().equals("meta::pure::metamodel::type::Any") && n.pos() == null;
    }

    /** A relation-type column: always spelled with its multiplicity on the wire. */
    private static TypeExpression.Column column(Node node) {
        Wire c = Wire.of(node, "relation column");
        return c.done(new TypeExpression.Column(c.str("name"), genericType(c.take("genericType")),
                multiplicity(c.take("multiplicity")), c.span()));
    }

    /**
     * {@code {"lowerBound":n,"upperBound":m}}; an absent upper bound is {@code *}, and so are the older spellings
     * of it, {@code null} and {@code 2147483647} ({@code Multiplicity.setUpperBound}).
     */
    static Multiplicity multiplicity(Node node) {
        Wire m = Wire.of(node, "multiplicity");
        Node upper = m.opt("upperBound");
        Integer bound = upper == null || upper.isNull() ? null : m.optInt("upperBound");
        return m.done(new Multiplicity.Concrete(m.integer("lowerBound"),
                bound == null || bound == Integer.MAX_VALUE ? null : bound));
    }

    /** A multiplicity argument as the grammar spells it ({@code *}, {@code 1}, {@code 0..1}, {@code 1..*}). */
    static String multiplicityText(Multiplicity m) {
        Multiplicity.Concrete c = (Multiplicity.Concrete) m;
        if (c.upperBound() == null) {
            return c.lowerBound() == 0 ? "*" : c.lowerBound() + "..*";
        }
        return c.lowerBound() == c.upperBound() ? String.valueOf(c.lowerBound())
                : c.lowerBound() + ".." + c.upperBound();
    }

    /** A {@code @Type} annotation's record: a unit type keeps its name span on the annotation. */
    static TypeAnnotation.Named named(TypeExpression type, @com.legend.base.Nullable SourceInfo pos) {
        return new TypeAnnotation.Named(type, pos);
    }
}
