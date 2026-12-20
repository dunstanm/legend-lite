package com.legend.compiler.spec;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.ClassMapping;
import com.legend.model.LegacyMappingDefinition;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.List;

/**
 * An AggregationAware set's views' specifications, typed as both upstream compilers type them (legend-engine's
 * HelperMappingBuilder.processAggregateSpecification, legend-pure's own processing of an aggregate specification),
 * held by the type-checker's compile check on every edition ({@link SpecCompiler#checkEveryBody}): each group-by
 * function and each map function typed over {@code $this}, the set's class; each aggregate function over
 * {@code $mapped}, its map function's values. The views' sets are typed as any set is ({@code M2mChecks}).
 */
final class AggregateViewChecks {

    private AggregateViewChecks() {
    }

    /** {@code md}'s first refusal, or null. */
    static @com.legend.base.Nullable RuntimeException check(LegacyMappingDefinition md, SpecCompiler specs) {
        for (ClassMapping cm : md.classMappings()) {
            try {
                if (cm instanceof ClassMapping.Pure p) {
                    for (ClassMapping.Pure.PureAggregateView view : p.aggregateViews()) {
                        specification(p.className(), view.groupByFunctions(), view.aggregateValues(), specs);
                    }
                } else if (cm instanceof ClassMapping.Relational r && r.aggregation() != null) {
                    for (ClassMapping.AggregateView view : r.aggregation().views()) {
                        specification(r.className(), view.groupByFunctions(), view.aggregateValues(), specs);
                    }
                }
            } catch (LegendCompileException e) {
                return ModelException.attributed(e, md.qualifiedName());
            }
        }
        return null;
    }

    private static void specification(String className, List<ValueSpecification> groupBy,
            List<ClassMapping.AggregateValue> values, SpecCompiler specs) {
        List<Variable> self = List.of(new Variable("this", new TypeExpression.NameRef(className),
                new com.legend.protocol.Multiplicity.Concrete(1, 1)));
        for (ValueSpecification fn : groupBy) {
            specs.typeQueryBody(new LambdaFunction(self, body(fn)));
        }
        for (ClassMapping.AggregateValue value : values) {
            List<com.legend.compiler.spec.typed.TypedSpec> mapped =
                    specs.typeQueryBody(new LambdaFunction(self, body(value.mapFn())));
            ExprType out = mapped.get(mapped.size() - 1).info();
            String typeName = switch (out.type()) {
                case Type.Primitive pr -> pr.typeName();
                case Type.ClassType c -> c.fqn();
                case Type.EnumType e -> e.fqn();
                default -> null;
            };
            if (typeName == null) {
                continue;
            }
            specs.typeQueryBody(new LambdaFunction(List.of(new Variable("mapped",
                    new TypeExpression.NameRef(typeName), new com.legend.protocol.Multiplicity.Concrete(0, null))),
                    body(value.aggregateFn())));
        }
    }

    /** A specification's function as written: a lambda's body, or the expression itself. */
    private static List<ValueSpecification> body(ValueSpecification fn) {
        return fn instanceof LambdaFunction lf ? lf.body() : List.of(fn);
    }
}
