package com.legend.compiler.spec;

import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.MappingExpansion;
import com.legend.protocol.spec.LambdaFunction;

import java.util.List;

/**
 * A mapping's ModelJoin association mappings as legend-engine compiles them (HelperMappingBuilder's
 * processModelJoinAssociationMapping and PropertyMappingBuilder at the pin), held by the type-checker's compile check
 * ({@link SpecCompiler#checkEveryBody}): the lambda takes two parameters, which pair with the association's two ends
 * by type (both typed, the ends of two classes) or by name, and where both ends' classes are mapped its body is a
 * Boolean[1]. The record pairs them and writes the body's programs ({@link MappingExpansion#modelJoins()}); this types
 * them. legend-pure has no ModelJoin, so every edition holds them. Lite's own expansion pairs them again when a query
 * reads the association ({@code normalizer.ModelJoinNesting}).
 */
final class ModelJoinChecks {

    private ModelJoinChecks() {
    }

    /** Refuse the mapping's first ModelJoin that breaks a rule, its refusal the mapping's. */
    static void check(MappingExpansion record, SpecCompiler specs) {
        String mappingFqn = record.mappingFqn();
        for (MappingExpansion.ModelJoinTyping typing : record.modelJoins()) {
            MappingExpansion.Unpaired unpaired = typing.unpaired();
            if (unpaired != null) {
                throw new ModelException(LegendCompileException.Phase.MAPPING, unpaired.kind(), unpaired.operands(),
                        mappingFqn);
            }
            for (LambdaFunction program : typing.programs()) {
                // each condition a program of its own (SpecCompiler.program)
                specs.program(() -> {
                    com.legend.compiler.element.type.ExprType last;
                    try {
                        List<com.legend.compiler.spec.typed.TypedSpec> typed = specs.typeQueryBody(program);
                        last = typed.get(typed.size() - 1).info();
                    } catch (LegendCompileException e) {
                        throw e.element() != null ? e : ModelException.attributed(e, mappingFqn);
                    }
                    // its body a Boolean[1] (PropertyMappingBuilder's compileModelJoinBooleanLambda)
                    if (last.type() != com.legend.compiler.element.type.Type.Primitive.BOOLEAN
                            || !last.multiplicity().equals(com.legend.compiler.element.type.Multiplicity.Bounded.ONE)) {
                        throw new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.MODEL_JOIN_BOOLEAN,
                                List.of(), mappingFqn);
                    }
                });
            }
        }
    }
}
