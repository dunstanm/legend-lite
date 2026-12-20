package com.legend.compiler.spec;

import com.legend.compiler.ModelBuilder;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.Type;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.ClassMapping;
import com.legend.model.LegacyMappingDefinition;

import java.util.List;

/**
 * A relation-function set's rules that type a value, held by the type-checker's compile check
 * ({@link SpecCompiler#checkEveryBody}): its primary key as legend-engine's third pass checks it
 * (ClassMappingThirdPassBuilder at the pin: each column the set's {@code ~primaryKey} names is one its function's
 * relation returns, its function typed), then each property's expression of a multiplicity the property's subsumes
 * (legend-engine's MappingValidator, legend-pure's RelationFunctionInstanceSetImplementationValidator). The set's other
 * rules are the model's ({@code ModelIntegrity}).
 */
final class RelationFunctionChecks {

    private RelationFunctionChecks() {
    }

    /** {@code md}'s first refusal, or null. */
    static @com.legend.base.Nullable RuntimeException check(LegacyMappingDefinition md, ModelBuilder model,
            SpecCompiler specs) {
        for (ClassMapping cm : md.classMappings()) {
            if (!(cm instanceof ClassMapping.RelationFunction rf)) {
                continue;
            }
            List<Type.Column> columns;
            String functionName;
            com.legend.protocol.spec.ValueSpecification pipeline;
            try {
                if (rf.funcRef() == null) {
                    pipeline = java.util.Objects.requireNonNull(rf.inlineSource());
                    List<com.legend.compiler.spec.typed.TypedSpec> body = specs.typeQueryBody(pipeline);
                    columns = columns(body.get(body.size() - 1).info().type());
                    functionName = "";
                } else {
                    TypedFunction fn = function(rf.funcRef(), model, specs);
                    if (fn == null) {
                        // a function the model lacks: the model's own refusal
                        continue;
                    }
                    List<com.legend.compiler.spec.typed.TypedSpec> body = specs.compile(fn).body();
                    columns = columns(body.get(body.size() - 1).info().type());
                    functionName = com.legend.protocol.Protocol.splitFqn(fn.qualifiedName())[1];
                    pipeline = fn.definition() instanceof com.legend.model.FunctionDefinition fd
                            && fd.body().size() == 1 ? fd.body().get(0) : null;
                }
            } catch (LegendCompileException e) {
                // the function's own refusal, which the compile check reports at the function
                continue;
            }
            String id = com.legend.model.SetId.of(rf);
            if (!rf.primaryKey().isEmpty()) {
                if (columns.isEmpty()) {
                    return new ModelException(LegendCompileException.Phase.MAPPING,
                            CompileKind.RELATION_FUNCTION_NO_COLUMNS, List.of(functionName), md.qualifiedName());
                }
                for (String key : rf.primaryKey()) {
                    if (columns.stream().noneMatch(c -> c.name().equals(key))) {
                        return new ModelException(LegendCompileException.Phase.MAPPING,
                                CompileKind.RELATION_FUNCTION_PRIMARY_KEY, List.of(key, id, md.qualifiedName(),
                                        String.join(", ", columns.stream().map(Type.Column::name).toList())),
                                md.qualifiedName());
                    }
                }
            }
            if (pipeline != null) {
                RuntimeException refused = multiplicities(rf.columns(), rf.className(), pipeline, md, model, specs);
                if (refused != null) {
                    return refused;
                }
            }
        }
        return null;
    }

    /** Each property's expression (a column read, or an expression of the row) of a multiplicity the property's
     *  subsumes (legend-engine's MappingValidator.validateRelationFunctionPropertyMapping, which mirrors legend-pure's
     *  RelationFunctionInstanceSetImplementationValidator): the expression typed over a row of the set's relation, as
     *  the mapping's own function reads it; an embedded property's, over the same row. A mapping-local property and
     *  an inline set are not checked here. */
    private static @com.legend.base.Nullable RuntimeException multiplicities(List<ClassMapping.RelationFunction.Col> cols,
            String ownerFqn, com.legend.protocol.spec.ValueSpecification pipeline, LegacyMappingDefinition md,
            ModelBuilder model, SpecCompiler specs) {
        com.legend.model.ClassDefinition owner = model.knowledge().hierarchyClass(ownerFqn).orElse(null);
        if (owner == null) {
            return null;
        }
        for (ClassMapping.RelationFunction.Col c : cols) {
            if (c.local() || c.inlineSetId() != null) {
                continue;
            }
            if (c.isEmbedded()) {
                if (model.knowledge().propertyType(owner, c.property())
                        instanceof com.legend.protocol.TypeExpression.NameRef nr) {
                    RuntimeException refused = multiplicities(c.embedded(), nr.name(), pipeline, md, model, specs);
                    if (refused != null) {
                        return refused;
                    }
                }
                continue;
            }
            if (!(model.knowledge().propertyMultiplicity(owner, c.property())
                    instanceof com.legend.protocol.Multiplicity.Concrete declared)) {
                continue;
            }
            com.legend.protocol.spec.Variable row = new com.legend.protocol.spec.Variable("rf_row");
            com.legend.protocol.spec.ValueSpecification read = c.expr() != null
                    ? ClassMapping.RelationFunction.Col.bindSrc(c.expr(), row)
                    : c.column() == null ? null : new com.legend.protocol.spec.AppliedProperty(row, c.column());
            if (read == null) {
                continue;
            }
            com.legend.compiler.element.type.Multiplicity body;
            try {
                List<com.legend.compiler.spec.typed.TypedSpec> typed = specs.typeQueryBody(Calls.platform("map",
                        List.of(pipeline, new com.legend.protocol.spec.LambdaFunction(List.of(row), List.of(read)))));
                com.legend.compiler.spec.typed.TypedLambda lambda = rowLambda(typed.get(typed.size() - 1));
                if (lambda == null || lambda.body().isEmpty()) {
                    continue;
                }
                body = lambda.body().get(lambda.body().size() - 1).info().multiplicity();
            } catch (LegendCompileException e) {
                // the expression's own refusal: the mapping's function is refused where it is typed
                continue;
            }
            if (body instanceof com.legend.compiler.element.type.Multiplicity.Bounded b && !subsumes(declared, b)) {
                return new ModelException(LegendCompileException.Phase.MAPPING,
                        CompileKind.RELATION_PROPERTY_MULTIPLICITY, List.of(c.property(), text(declared), b.text()),
                        md.qualifiedName());
            }
        }
        return null;
    }

    /** The lambda over the row, in the typed read. */
    private static com.legend.compiler.spec.typed.@com.legend.base.Nullable TypedLambda rowLambda(
            com.legend.compiler.spec.typed.TypedSpec spec) {
        if (spec instanceof com.legend.compiler.spec.typed.TypedLambda lambda
                && lambda.parameters().contains("rf_row")) {
            return lambda;
        }
        for (com.legend.compiler.spec.typed.TypedSpec child : spec.children()) {
            com.legend.compiler.spec.typed.TypedLambda found = rowLambda(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** Whether {@code declared} subsumes {@code actual} (legend-pure's Multiplicity.subsumes). */
    private static boolean subsumes(com.legend.protocol.Multiplicity.Concrete declared,
            com.legend.compiler.element.type.Multiplicity.Bounded actual) {
        return declared.lowerBound() <= actual.lower() && (declared.upperBound() == null
                || actual.upper() != null && actual.upper() <= declared.upperBound());
    }

    /** {@code m} as legend-pure prints a multiplicity ({@code [1]}, {@code [0..1]}, {@code [*]}, {@code [1..*]}). */
    private static String text(com.legend.protocol.Multiplicity.Concrete m) {
        return new com.legend.compiler.element.type.Multiplicity.Bounded(m.lowerBound(), m.upperBound()).text();
    }

    /** The function {@code ref} names, by path or by signature id, or null. */
    private static @com.legend.base.Nullable TypedFunction function(String ref, ModelBuilder model,
            SpecCompiler specs) {
        List<com.legend.model.Function> found = model.findFunction(ref);
        if (found.isEmpty()) {
            found = model.findFunctionById(ref);
        }
        if (found.size() != 1) {
            return null;
        }
        com.legend.model.Function definition = found.get(0);
        for (TypedFunction tf : specs.ctx().findFunction(definition.qualifiedName())) {
            if (tf.definition() == definition) {
                return tf;
            }
        }
        return null;
    }

    /** A relation type's columns; none for any other type. */
    private static List<Type.Column> columns(Type t) {
        if (t instanceof Type.GenericType g && g.arguments().size() == 1
                && g.arguments().get(0) instanceof Type.RelationType r) {
            return r.columns();
        }
        return t instanceof Type.RelationType r ? r.columns() : List.of();
    }
}
