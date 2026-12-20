package com.legend.compiler.spec;

import com.legend.compiler.ModelBuilder;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.AssociationDefinition;
import com.legend.model.AssociationMapping;
import com.legend.model.ClassMapping;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.Variable;

import java.util.List;

/**
 * A mapping's ModelJoin association mappings as legend-engine compiles them (HelperMappingBuilder's
 * processModelJoinAssociationMapping and PropertyMappingBuilder at the pin), held by the type-checker's compile check
 * ({@link SpecCompiler#checkEveryBody}): the lambda takes two parameters, which pair with the association's two ends
 * by type (both typed, the ends of two classes) or by name, and where both ends' classes are mapped its body is a
 * Boolean[1]. legend-pure has no ModelJoin, so every edition holds them. Lite's own expansion pairs them again when a
 * query reads the association ({@code normalizer.ModelJoinNesting}).
 */
final class ModelJoinChecks {

    private ModelJoinChecks() {
    }

    /** The mapping's first refusal, or null. */
    static @com.legend.base.Nullable RuntimeException check(com.legend.model.MappingExpansion record,
            ModelBuilder model, SpecCompiler specs) {
        String mappingFqn = record.mappingFqn();
        for (com.legend.model.MappingExpansion.ModelJoinTyping typing : record.modelJoins()) {
            AssociationMapping.ModelJoin mj = typing.mapping();
            AssociationDefinition ad = model.findAssociation(mj.associationName()).orElseThrow();
            LambdaFunction lambda = mj.lambda();
            try {
                if (lambda.parameters().size() != 2) {
                    throw error(mappingFqn, CompileKind.MODEL_JOIN_TWO_PARAMETERS);
                }
                // legend-engine pairs the property each direction maps: the first end's, then the second's
                AssociationDefinition.AssociationEndDefinition p1 = ad.property1();
                AssociationDefinition.AssociationEndDefinition p2 = ad.property2();
                String[] pair = pair(mappingFqn, lambda, p2, p1, specs);
                pair(mappingFqn, lambda, p1, p2, specs);
                // the body, for each pair of sets the first direction maps (a set of the owning end's class, the
                // second end's, and one of the navigated end's), typed over each set's mapping class: its class and
                // its local properties
                for (com.legend.model.MappingExpansion.JoinSet source : typing.property2Sets()) {
                    for (com.legend.model.MappingExpansion.JoinSet target : typing.property1Sets()) {
                        requireBoolean(mappingFqn, lambda, pair, source, target, specs);
                    }
                }
            } catch (LegendCompileException e) {
                return e.element() != null ? e : ModelException.attributed(e, mappingFqn);
            }
        }
        return null;
    }

    private static final com.legend.protocol.Multiplicity ONE = new com.legend.protocol.Multiplicity.Concrete(1, 1);

    /** The lambda's parameters paired with {@code thisEnd} and {@code thatEnd} (legend-engine's
     *  resolveLambdaParamNames): by type where both are typed and the ends are of two classes, else by name. */
    private static String[] pair(String md, LambdaFunction lambda,
            AssociationDefinition.AssociationEndDefinition thisEnd,
            AssociationDefinition.AssociationEndDefinition thatEnd, SpecCompiler specs) {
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
            boolean p0IsThis = subtype(thisType, t0, specs);
            boolean p1IsThat = subtype(thatType, t1, specs);
            boolean p0IsThat = subtype(thatType, t0, specs);
            boolean p1IsThis = subtype(thisType, t1, specs);
            if (p0IsThis && p1IsThat) {
                return new String[] {p0.name(), p1.name()};
            }
            if (p0IsThat && p1IsThis) {
                return new String[] {p1.name(), p0.name()};
            }
            throw error(md, CompileKind.MODEL_JOIN_PARAMETER_TYPES, simple(thisType), simple(thatType), p0.name(), t0,
                    p1.name(), t1);
        }
        if (p0.name().equals(srcName) && p1.name().equals(tgtName)) {
            return new String[] {p0.name(), p1.name()};
        }
        if (p0.name().equals(tgtName) && p1.name().equals(srcName)) {
            return new String[] {p1.name(), p0.name()};
        }
        if (self) {
            throw error(md, CompileKind.MODEL_JOIN_SELF_NAMES, srcName, tgtName, p0.name(), p1.name());
        }
        throw error(md, CompileKind.MODEL_JOIN_UNPAIRED, p0.name(), p1.name(), srcName, tgtName, simple(thisType),
                simple(thatType));
    }

    /** Whether {@code child} is {@code parent} or a subtype of it (Pure's Type.subTypeOf). */
    private static boolean subtype(@com.legend.base.Nullable String child, String parent, SpecCompiler specs) {
        return child != null && (child.equals(parent) || specs.ctx().isSubtype(child, parent));
    }

    /** The body, typed with the parameters paired to {@code source}'s class and {@code target}'s and each local
     *  property of either set read as a value of its declared type, is a Boolean[1] (PropertyMappingBuilder's
     *  compileModelJoinBooleanLambda). */
    private static void requireBoolean(String md, LambdaFunction lambda, String[] pair,
            com.legend.model.MappingExpansion.JoinSet source, com.legend.model.MappingExpansion.JoinSet target,
            SpecCompiler specs) {
        java.util.Map<String, Variable> locals = new java.util.LinkedHashMap<>();
        java.util.Map<String, com.legend.model.MappingExpansion.JoinSet> byParam =
                java.util.Map.of(pair[0], source, pair[1], target);
        List<com.legend.protocol.spec.ValueSpecification> body = lambda.body().stream()
                .map(vs -> withLocals(vs, byParam, locals)).toList();
        List<Variable> parameters = new java.util.ArrayList<>();
        parameters.add(new Variable(pair[0], new TypeExpression.NameRef(source.className()), ONE));
        parameters.add(new Variable(pair[1], new TypeExpression.NameRef(target.className()), ONE));
        parameters.addAll(locals.values());
        List<com.legend.compiler.spec.typed.TypedSpec> typed = specs.typeQueryBody(new LambdaFunction(parameters, body));
        com.legend.compiler.element.type.ExprType last = typed.get(typed.size() - 1).info();
        if (last.type() != com.legend.compiler.element.type.Type.Primitive.BOOLEAN
                || !last.multiplicity().equals(com.legend.compiler.element.type.Multiplicity.Bounded.ONE)) {
            throw error(md, CompileKind.MODEL_JOIN_BOOLEAN);
        }
    }

    /** {@code vs} with each read of a local property of a parameter's set ({@code $p.local}) a variable of the
     *  property's declared type and multiplicity, each one added to {@code locals}. */
    private static com.legend.protocol.spec.ValueSpecification withLocals(com.legend.protocol.spec.ValueSpecification vs,
            java.util.Map<String, com.legend.model.MappingExpansion.JoinSet> byParam,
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
        List<com.legend.protocol.spec.ValueSpecification> children = vs.children();
        if (children.isEmpty()) {
            return vs;
        }
        return vs.withChildren(children.stream().map(c -> withLocals(c, byParam, locals)).toList());
    }

    private static @com.legend.base.Nullable String head(TypeExpression type) {
        return switch (type) {
            case TypeExpression.NameRef nr -> nr.name();
            case TypeExpression.Generic g -> g.name();
            default -> null;
        };
    }

    /** A class by its name alone, as legend-engine's getTypeNameOrPlaceholder writes an end's type. */
    private static String simple(@com.legend.base.Nullable String path) {
        return path == null ? "Type" : com.legend.protocol.Protocol.splitFqn(path)[1];
    }

    private static ModelException error(String mappingFqn, CompileKind kind, String... operands) {
        return new ModelException(LegendCompileException.Phase.MAPPING, kind, List.of(operands), mappingFqn);
    }
}
