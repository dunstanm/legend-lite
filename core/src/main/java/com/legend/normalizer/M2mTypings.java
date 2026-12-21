package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.model.AssociationDefinition;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.EnumerationMapping;
import com.legend.model.MappingExpansion.PropertyTyping;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.ArrayList;
import java.util.List;

/**
 * A mapping's M2M property mappings as legend-engine's third pass checks them (ClassMappingThirdPassBuilder's
 * PureInstanceClassMapping arm at the pin), over the mapping as it is written: for each property an M2M set of the
 * mapping maps, the types its expression must be in the class hierarchy of and the multiplicity that must subsume
 * its own. The type-checker types the expressions ({@code compiler.spec.M2mChecks}); this reads the mapping alone,
 * expanding nothing, so a set lite cannot expand (no source, an enumeration mapping's transform) is checked too.
 * Beside it, the programs of the record's other typed rules: a ModelJoin's (its parameters paired, its body over each
 * pair of sets), an AggregationAware view's specification, a relation-function set's properties. Each program is
 * built here, the normalizer's, and only typed by the type-checker
 * ({@code SystemArchitectureTest.protocolNodesAreConstructedOnlyByTheParserAndTheNormalizer}).
 */
final class M2mTypings {

    private M2mTypings() {
    }

    private static final Multiplicity ONE = new Multiplicity.Concrete(1, 1);
    private static final Multiplicity MANY = new Multiplicity.Concrete(0, null);

    /** {@code typedWithoutRefusal}: of a function's path, whether the compile check typed it and refused nothing in
     *  it; {@code routedThere}: of such a function and a property, whether its typed body hands the property's value
     *  on to another set ({@link com.legend.model.MappingExpansion#propertyTypings}). */
    static List<PropertyTyping> of(ResolvedMapping pp, ModelBuilder model,
            java.util.function.Predicate<String> typedWithoutRefusal,
            java.util.function.BiPredicate<String, String> routedThere) {
        List<PropertyTyping> out = new ArrayList<>();
        // each Pure set with the function the expansion writes it as, and the sets of each AggregationAware view whose
        // main mapping is Pure, which no function of their own is written for (legend-engine types a view's set as
        // it types any set)
        ResolvedMapping view = pp.expansionView();
        java.util.Map<String, Long> setsPerClass = MappingNormalizer.setsPerClass(view);
        List<SetWritten> sets = new ArrayList<>();
        for (ClassMapping cm : pp.classMappings()) {
            if (cm instanceof ClassMapping.Pure pcm) {
                sets.add(new SetWritten(pcm, MappingNormalizer.classFunctionFqn(view.qualifiedName(), pcm,
                        MappingNormalizer.setDiscriminated(setsPerClass, pcm))));
                pcm.aggregateViews().forEach(v -> sets.add(new SetWritten(v.set(), null)));
            }
        }
        for (SetWritten written : sets) {
            ClassMapping.Pure pcm = written.set();
            // a class the model lacks is refused by its name elsewhere: nothing to type beneath it
            ClassDefinition target = MissProbe.knownMiss(model.knowledge().hierarchyClass(pcm.className()));
            if (target == null) {
                continue;
            }
            // the set's function typed with no refusal: each value it takes as written was checked there, and each
            // it hands on to another set (MappingNormalizer.m2mPropertyValue) was typed there, read from that typing
            String typedIn = written.function() != null && typedWithoutRefusal.test(written.function())
                    ? written.function() : null;
            for (ClassMapping.Pure.PropertyBinding pb : pcm.propertyBindings()) {
                if (pb.local() || typedIn != null && !routedThere.test(typedIn, pb.propertyName())) {
                    continue;
                }
                TypeExpression type = model.knowledge().propertyType(target, pb.propertyName());
                if (type == null) {
                    // a property the class does not have: the record's own refusal
                    continue;
                }
                Multiplicity declared = multiplicity(target, pb.propertyName(), model);
                if (declared == null) {
                    continue;
                }
                String head = head(type);
                List<String> types = new ArrayList<>();
                boolean engineOnly = false;
                if (head != null && model.findClass(head).isPresent()) {
                    ClassMapping set = pb.targetSetId() != null ? pp.set(pb.targetSetId()) : firstOfClass(pp, head);
                    engineOnly = set instanceof ClassMapping.Union;
                    sourceClasses(set, pp, types, new java.util.HashSet<>());
                } else if (pb.enumMappingId() != null) {
                    engineOnly = true;
                    String first = firstSourceValueType(pp, pb.enumMappingId());
                    if (first != null) {
                        types.add(first);
                    }
                } else if (head != null) {
                    types.add(head);
                }
                out.add(new PropertyTyping(pb.propertyName(), overSource(pcm.sourceClass(), pb.expression()), types,
                        pb.explode() ? MANY : declared, engineOnly, typedIn));
            }
        }
        return out;
    }

    /** An M2M set and the path of the function the expansion writes it as; null for an AggregationAware view's set,
     *  which no function of its own is written for. */
    private record SetWritten(ClassMapping.Pure set, @com.legend.base.Nullable String function) {
    }

    /** {@code expression} as a lambda over {@code $src}, of {@code source} (of no parameter where the set declares
     *  none). */
    private static LambdaFunction overSource(@com.legend.base.Nullable String source, ValueSpecification expression) {
        List<Variable> src = source == null ? List.of()
                : List.of(new Variable("src", new TypeExpression.NameRef(source), ONE));
        return new LambdaFunction(src, List.of(expression));
    }

    /** Each ModelJoin association mapping of the mapping: its parameters paired with the association's ends, then its
     *  body as a program for each pair of sets (the sets of each end's class or a subtype of it, the mapping's own
     *  then its includes', each with its local properties). */
    static List<com.legend.model.MappingExpansion.ModelJoinTyping> modelJoins(ResolvedMapping pp, ModelBuilder model) {
        List<com.legend.model.MappingExpansion.ModelJoinTyping> out = new ArrayList<>();
        for (com.legend.model.AssociationMapping am : pp.associationMappings()) {
            if (!(am instanceof com.legend.model.AssociationMapping.ModelJoin mj)) {
                continue;
            }
            AssociationDefinition ad = MissProbe.knownMiss(model.findAssociation(mj.associationName()));
            if (ad == null) {
                // an association the model lacks is refused by its name elsewhere
                continue;
            }
            LambdaFunction lambda = mj.lambda();
            if (lambda.parameters().size() != 2) {
                out.add(unpaired(mj, com.legend.error.CompileKind.MODEL_JOIN_TWO_PARAMETERS));
                continue;
            }
            // legend-engine pairs the property each direction maps: the first end's, then the second's
            Pairing first = pair(lambda, ad.property2(), ad.property1(), model);
            Pairing second = first.unpaired() != null ? first : pair(lambda, ad.property1(), ad.property2(), model);
            if (second.unpaired() != null) {
                out.add(new com.legend.model.MappingExpansion.ModelJoinTyping(mj, second.unpaired(), List.of()));
                continue;
            }
            // the body, for each pair of sets the first direction maps (a set of the second end's class, and one of
            // the first end's), over each set's class and its local properties
            List<LambdaFunction> programs = new ArrayList<>();
            for (JoinSet source : joinSets(pp, head(ad.property2().targetClass()), model)) {
                for (JoinSet target : joinSets(pp, head(ad.property1().targetClass()), model)) {
                    programs.add(joinProgram(lambda, first.names(), source, target));
                }
            }
            out.add(new com.legend.model.MappingExpansion.ModelJoinTyping(mj, null, programs));
        }
        return out;
    }

    /** A ModelJoin's parameters paired with two ends: their names, this end's first; or the refusal, as data. */
    private record Pairing(List<String> names, com.legend.model.MappingExpansion.@com.legend.base.Nullable Unpaired unpaired) {
    }

    private static com.legend.model.MappingExpansion.ModelJoinTyping unpaired(
            com.legend.model.AssociationMapping.ModelJoin mj, com.legend.error.CompileKind kind, String... operands) {
        return new com.legend.model.MappingExpansion.ModelJoinTyping(mj,
                new com.legend.model.MappingExpansion.Unpaired(kind, List.of(operands)), List.of());
    }

    private static Pairing refused(com.legend.error.CompileKind kind, String... operands) {
        return new Pairing(List.of(), new com.legend.model.MappingExpansion.Unpaired(kind, List.of(operands)));
    }

    /** The lambda's parameters paired with {@code thisEnd} and {@code thatEnd} (legend-engine's
     *  resolveLambdaParamNames): by type where both are typed and the ends are of two classes, else by name. */
    private static Pairing pair(LambdaFunction lambda, AssociationDefinition.AssociationEndDefinition thisEnd,
            AssociationDefinition.AssociationEndDefinition thatEnd, ModelBuilder model) {
        Variable p0 = lambda.parameters().get(0);
        Variable p1 = lambda.parameters().get(1);
        String thisType = head(thisEnd.targetClass());
        String thatType = head(thatEnd.targetClass());
        boolean self = thisType != null && thisType.equals(thatType);
        String t0 = p0.type() == null ? null : head(p0.type());
        String t1 = p1.type() == null ? null : head(p1.type());
        String srcName = thisEnd.propertyName();
        String tgtName = thatEnd.propertyName();
        if (!self && t0 != null && t1 != null) {
            boolean p0IsThis = subtype(thisType, t0, model);
            boolean p1IsThat = subtype(thatType, t1, model);
            boolean p0IsThat = subtype(thatType, t0, model);
            boolean p1IsThis = subtype(thisType, t1, model);
            if (p0IsThis && p1IsThat) {
                return new Pairing(List.of(p0.name(), p1.name()), null);
            }
            if (p0IsThat && p1IsThis) {
                return new Pairing(List.of(p1.name(), p0.name()), null);
            }
            return refused(com.legend.error.CompileKind.MODEL_JOIN_PARAMETER_TYPES, simple(thisType), simple(thatType),
                    p0.name(), t0, p1.name(), t1);
        }
        if (p0.name().equals(srcName) && p1.name().equals(tgtName)) {
            return new Pairing(List.of(p0.name(), p1.name()), null);
        }
        if (p0.name().equals(tgtName) && p1.name().equals(srcName)) {
            return new Pairing(List.of(p1.name(), p0.name()), null);
        }
        if (self) {
            return refused(com.legend.error.CompileKind.MODEL_JOIN_SELF_NAMES, srcName, tgtName, p0.name(), p1.name());
        }
        return refused(com.legend.error.CompileKind.MODEL_JOIN_UNPAIRED, p0.name(), p1.name(), srcName, tgtName,
                simple(thisType), simple(thatType));
    }

    /** Whether {@code child} is {@code parent} or a subtype of it (Pure's Type.subTypeOf). */
    private static boolean subtype(@com.legend.base.Nullable String child, String parent, ModelBuilder model) {
        return child != null && (child.equals(parent) || model.knowledge().isSubtype(child, parent));
    }

    /** A class by its name alone, as legend-engine's getTypeNameOrPlaceholder writes an end's type. */
    private static String simple(@com.legend.base.Nullable String path) {
        return path == null ? "Type" : com.legend.protocol.Protocol.splitFqn(path)[1];
    }

    /** The ModelJoin's body as a program over {@code source}'s class and {@code target}'s (the parameters named
     *  {@code names}, this end's first), each read of a local property of either set ({@code $p.local}) a parameter of
     *  the property's declared type and multiplicity. */
    private static LambdaFunction joinProgram(LambdaFunction lambda, List<String> names, JoinSet source,
            JoinSet target) {
        java.util.Map<String, Variable> locals = new java.util.LinkedHashMap<>();
        java.util.Map<String, JoinSet> byParam = new java.util.LinkedHashMap<>();
        byParam.put(names.get(0), source);
        byParam.put(names.get(1), target);
        List<ValueSpecification> body = lambda.body().stream().map(vs -> withLocals(vs, byParam, locals)).toList();
        List<Variable> parameters = new ArrayList<>();
        parameters.add(new Variable(names.get(0), new TypeExpression.NameRef(source.className()), ONE));
        parameters.add(new Variable(names.get(1), new TypeExpression.NameRef(target.className()), ONE));
        parameters.addAll(locals.values());
        return new LambdaFunction(parameters, body);
    }

    /** {@code vs} with each read of a local property of a parameter's set a variable of the property's declared type
     *  and multiplicity, each one added to {@code locals}. */
    private static ValueSpecification withLocals(ValueSpecification vs, java.util.Map<String, JoinSet> byParam,
            java.util.Map<String, Variable> locals) {
        if (vs instanceof com.legend.protocol.spec.AppliedProperty ap && ap.receiver() instanceof Variable v
                && byParam.get(v.name()) != null) {
            ClassMapping.Pure.LocalType local = byParam.get(v.name()).locals().get(ap.property());
            if (local != null) {
                String name = "mj_" + v.name() + "_" + ap.property();
                locals.putIfAbsent(name, new Variable(name, new TypeExpression.NameRef(local.type()),
                        local.multiplicity()));
                return new Variable(name);
            }
        }
        List<ValueSpecification> children = vs.children();
        if (children.isEmpty()) {
            return vs;
        }
        return vs.withChildren(children.stream().map(c -> withLocals(c, byParam, locals)).toList());
    }

    /** A set's class and its local properties' declared types, by name. */
    private record JoinSet(String className, java.util.Map<String, ClassMapping.Pure.LocalType> locals) {
    }

    /** The sets of {@code classFqn} or a subtype of it, the mapping's own then its includes', with their local
     *  properties. */
    private static List<JoinSet> joinSets(ResolvedMapping pp, @com.legend.base.Nullable String classFqn,
            ModelBuilder model) {
        List<JoinSet> out = new ArrayList<>();
        if (classFqn == null) {
            return out;
        }
        List<ClassMapping> sets = new ArrayList<>(pp.classMappings());
        sets.addAll(pp.includedSets().values());
        for (ClassMapping cm : sets) {
            if (!cm.className().equals(classFqn) && !model.knowledge().isSubtype(cm.className(), classFqn)) {
                continue;
            }
            java.util.Map<String, ClassMapping.Pure.LocalType> locals = new java.util.LinkedHashMap<>();
            if (cm instanceof ClassMapping.Pure p) {
                for (ClassMapping.Pure.PropertyBinding pb : p.propertyBindings()) {
                    if (pb.local() && pb.localType() != null) {
                        locals.putIfAbsent(pb.propertyName(), pb.localType());
                    }
                }
            } else if (cm instanceof ClassMapping.RelationFunction rf) {
                // a relation function's mapping-local columns (+key: Integer[1]: KEY), the keys a ModelJoin joins on
                for (ClassMapping.RelationFunction.Col c : rf.columns()) {
                    if (c.local() && c.localType() != null) {
                        locals.putIfAbsent(c.property(), c.localType());
                    }
                }
            }
            out.add(new JoinSet(cm.className(), java.util.Collections.unmodifiableMap(locals)));
        }
        return out;
    }

    /** The specifications of the mapping's AggregationAware views as programs (both upstreams type them): each
     *  group-by function and each map function over {@code $this}, the set's class; each aggregate function over its
     *  map function's values, read as the class's rows mapped ({@code $agg_rows->map(this | <map function>)}). */
    static List<LambdaFunction> aggregateTypings(ResolvedMapping pp) {
        List<LambdaFunction> out = new ArrayList<>();
        for (ClassMapping cm : pp.classMappings()) {
            if (cm instanceof ClassMapping.Pure p) {
                for (ClassMapping.Pure.PureAggregateView v : p.aggregateViews()) {
                    specification(p.className(), v.groupByFunctions(), v.aggregateValues(), out);
                }
            } else if (cm instanceof ClassMapping.Relational r && r.aggregation() != null) {
                for (ClassMapping.AggregateView v : r.aggregation().views()) {
                    specification(r.className(), v.groupByFunctions(), v.aggregateValues(), out);
                }
            }
        }
        return out;
    }

    private static void specification(String className, List<ValueSpecification> groupBy,
            List<ClassMapping.AggregateValue> values, List<LambdaFunction> out) {
        List<Variable> self = List.of(new Variable("this", new TypeExpression.NameRef(className), ONE));
        for (ValueSpecification fn : groupBy) {
            out.add(new LambdaFunction(self, body(fn)));
        }
        for (ClassMapping.AggregateValue value : values) {
            out.add(new LambdaFunction(self, body(value.mapFn())));
            ValueSpecification mapped = MappingNormalizer.mapOver(new Variable("agg_rows"),
                    new LambdaFunction(List.of(new Variable("this")), body(value.mapFn())));
            out.add(new LambdaFunction(List.of(new Variable("agg_rows", new TypeExpression.NameRef(className), MANY)),
                    body(value.aggregateFn()).stream().map(vs -> replacing(vs, "mapped", mapped)).toList()));
        }
    }

    /** A specification's function as written: a lambda's body, or the expression itself. */
    private static List<ValueSpecification> body(ValueSpecification fn) {
        return fn instanceof LambdaFunction lf ? lf.body() : List.of(fn);
    }

    /** {@code vs} with each read of the variable {@code name} {@code with}. */
    private static ValueSpecification replacing(ValueSpecification vs, String name, ValueSpecification with) {
        if (vs instanceof Variable v && v.name().equals(name)) {
            return with;
        }
        List<ValueSpecification> children = vs.children();
        if (children.isEmpty()) {
            return vs;
        }
        return vs.withChildren(children.stream().map(c -> replacing(c, name, with)).toList());
    }

    /** Each property of the mapping's relation-function sets as a program over the set's relation: the relation mapped
     *  by a lambda over its row ({@code rf_row}) whose body reads the property's column or expression, as the
     *  expansion's own function reads it (MappingNormalizer.synthRelationFunction); with the property's declared
     *  multiplicity. A set whose function the model does not hold as one zero-parameter expression has none. */
    static List<com.legend.model.MappingExpansion.RelationTyping> relationTypings(ResolvedMapping pp,
            ModelBuilder model) {
        List<com.legend.model.MappingExpansion.RelationTyping> out = new ArrayList<>();
        for (ClassMapping cm : pp.classMappings()) {
            if (!(cm instanceof ClassMapping.RelationFunction rf)) {
                continue;
            }
            ValueSpecification pipeline = pipeline(rf, model);
            if (pipeline != null) {
                relationColumns(rf.columns(), rf.className(), pipeline, model, out);
            }
        }
        return out;
    }

    /** The relation a relation-function set reads: its inline source, or its function's one expression, where the
     *  model holds the function as one of no parameter; null otherwise (the record's and the type-checker's own
     *  refusals say why). */
    private static @com.legend.base.Nullable ValueSpecification pipeline(ClassMapping.RelationFunction rf,
            ModelBuilder model) {
        if (rf.funcRef() == null) {
            return rf.inlineSource();
        }
        List<com.legend.model.Function> found = model.findFunction(rf.funcRef());
        if (found.isEmpty()) {
            found = model.findFunctionById(rf.funcRef());
        }
        return found.size() == 1 && found.get(0) instanceof com.legend.model.FunctionDefinition fd
                && fd.parameters().isEmpty() && fd.body().size() == 1 ? fd.body().get(0) : null;
    }

    private static void relationColumns(List<ClassMapping.RelationFunction.Col> cols, String ownerFqn,
            ValueSpecification pipeline, ModelBuilder model, List<com.legend.model.MappingExpansion.RelationTyping> out) {
        ClassDefinition owner = MissProbe.knownMiss(model.knowledge().hierarchyClass(ownerFqn));
        if (owner == null) {
            return;
        }
        for (ClassMapping.RelationFunction.Col c : cols) {
            if (c.local() || c.inlineSetId() != null) {
                continue;
            }
            if (c.isEmbedded()) {
                if (model.knowledge().propertyType(owner, c.property()) instanceof TypeExpression.NameRef nr) {
                    relationColumns(c.embedded(), nr.name(), pipeline, model, out);
                }
                continue;
            }
            // a line read through a Binding: the set's function leaves the property out (MappingNormalizer
            // .putRelationCols), so this program alone reads its column, whatever the property is (an association's
            // end too: legend-engine's MappingValidator checks every line's multiplicity, a transformer's included)
            boolean ownRead = c.binding() != null;
            Multiplicity mult = ownRead ? multiplicity(owner, c.property(), model)
                    : model.knowledge().propertyMultiplicity(owner, c.property());
            if (!(mult instanceof Multiplicity.Concrete declared)) {
                continue;
            }
            Variable row = new Variable("rf_row");
            ValueSpecification read = c.expr() != null ? ClassMapping.RelationFunction.Col.bindSrc(c.expr(), row)
                    : c.column() == null ? null : new com.legend.protocol.spec.AppliedProperty(row, c.column());
            if (read != null) {
                out.add(new com.legend.model.MappingExpansion.RelationTyping(c.property(), declared,
                        MappingNormalizer.mapOver(pipeline, new LambdaFunction(List.of(row), List.of(read))), ownRead));
            }
        }
    }

    /** The property's declared multiplicity: a stored property's (the class's or a supertype's), else an association
     *  end's that the class owns. */
    private static @com.legend.base.Nullable Multiplicity multiplicity(ClassDefinition owner, String property,
            ModelBuilder model) {
        Multiplicity stored = model.knowledge().propertyMultiplicity(owner, property);
        if (stored != null) {
            return stored;
        }
        java.util.Set<String> classes = model.knowledge().ancestorsAndSelf(owner.qualifiedName());
        for (AssociationDefinition a : model.associations().toList()) {
            if (a.property1().propertyName().equals(property) && classes.contains(head(a.property2().targetClass()))) {
                return a.property1().multiplicity();
            }
            if (a.property2().propertyName().equals(property) && classes.contains(head(a.property1().targetClass()))) {
                return a.property2().multiplicity();
            }
        }
        return null;
    }

    /** The mapping's first set of {@code classFqn}: its own, in order, then its includes' (Pure's
     *  classMappingByClass, its first). */
    private static @com.legend.base.Nullable ClassMapping firstOfClass(ResolvedMapping pp,
            String classFqn) {
        for (ClassMapping cm : pp.classMappings()) {
            if (cm.className().equals(classFqn)) {
                return cm;
            }
        }
        for (ClassMapping cm : pp.includedSets().values()) {
            if (cm.className().equals(classFqn)) {
                return cm;
            }
        }
        return null;
    }

    /** The source classes of the M2M sets {@code set} resolves to: an M2M set's own, a union's members' (legend-engine
     *  reads each member's source class; a member of another kind has none). */
    private static void sourceClasses(@com.legend.base.Nullable ClassMapping set, ResolvedMapping pp,
            List<String> out, java.util.Set<String> seen) {
        if (set == null || !seen.add(ResolvedMapping.idOf(set))) {
            return;
        }
        if (set instanceof ClassMapping.Pure p && p.sourceClass() != null) {
            out.add(p.sourceClass());
        } else if (set instanceof ClassMapping.Union u) {
            for (String member : u.memberSetIds()) {
                sourceClasses(pp.set(member), pp, out, seen);
            }
        }
    }

    /** The type of the first source value of the enumeration mapping {@code id}: String, Integer, or the
     *  enumeration a value of another enumeration names. */
    private static @com.legend.base.Nullable String firstSourceValueType(ResolvedMapping pp, String id) {
        for (EnumerationMapping em : pp.enumerationMappingsWithIncludes()) {
            String emId = em.mappingId() != null ? em.mappingId() : em.enumName().replace("::", "_");
            if (!emId.equals(id) || em.valueMappings().isEmpty()) {
                continue;
            }
            return switch (em.valueMappings().get(0).sourceValues().get(0)) {
                case EnumerationMapping.SourceValue.StringValue s -> "String";
                case EnumerationMapping.SourceValue.IntegerValue i -> "Integer";
                case EnumerationMapping.SourceValue.EnumRef r -> r.enumPath();
            };
        }
        return null;
    }

    private static @com.legend.base.Nullable String head(TypeExpression type) {
        return switch (type) {
            case TypeExpression.NameRef nr -> nr.name();
            case TypeExpression.Generic g -> g.name();
            default -> null;
        };
    }
}
