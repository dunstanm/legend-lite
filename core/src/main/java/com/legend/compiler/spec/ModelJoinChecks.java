package com.legend.compiler.spec;

import com.legend.base.Nullable;
import com.legend.builtin.Pure;
import com.legend.compiler.ResolvedNames;
import com.legend.compiler.element.Property;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.FunctionDefinition;
import com.legend.model.MappingExpansion;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.CBoolean;
import com.legend.protocol.spec.CDate;
import com.legend.protocol.spec.CDecimal;
import com.legend.protocol.spec.CFloat;
import com.legend.protocol.spec.CInteger;
import com.legend.protocol.spec.CString;
import com.legend.protocol.spec.PureCollection;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * A mapping's ModelJoin association mappings as legend-engine compiles them (HelperMappingBuilder's
 * processModelJoinAssociationMapping and PropertyMappingBuilder at the pin), held by the type-checker's compile check
 * ({@link SpecCompiler#checkEveryBody}): the lambda takes two parameters, which pair with the association's two ends
 * by type (both typed, the ends of two classes) or by name, and where both ends' classes are mapped its body is a
 * Boolean[1]. The record pairs them and writes the body's programs ({@link MappingExpansion#modelJoins()}); this types
 * them. legend-pure has no ModelJoin, so every edition holds them. Lite's own expansion pairs them again when a query
 * reads the association ({@code normalizer.ModelJoinNesting}).
 *
 * <p>The association's function holds the same body, typed over the two ends' rows. Where the rows give what the ends'
 * classes declare, that typing is the program's, and the body is not typed again.
 */
final class ModelJoinChecks {

    private ModelJoinChecks() {
    }

    private static final ExprType HOLDS = ExprType.one(Type.Primitive.BOOLEAN);
    private static final List<String> EQUAL = List.of(Pure.EQUAL__ANY_MANY__ANY_MANY.qualifiedName());

    /** Refuse the mapping's first ModelJoin that breaks a rule, its refusal the mapping's. {@code overRows}: how the
     *  function at a path, an association's, typed its body over the ends' rows; null where it says nothing of it. */
    static void check(MappingExpansion record, SpecCompiler specs,
            Function<String, @Nullable ConditionReads> overRows) {
        String mappingFqn = record.mappingFqn();
        for (MappingExpansion.ModelJoinTyping typing : record.modelJoins()) {
            MappingExpansion.Unpaired unpaired = typing.unpaired();
            if (unpaired != null) {
                throw new ModelException(LegendCompileException.Phase.MAPPING, unpaired.kind(), unpaired.operands(),
                        mappingFqn);
            }
            ConditionReads rows = typing.programs().isEmpty() ? null : overRows.apply(typing.function());
            for (MappingExpansion.Program program : typing.programs()) {
                if (rows != null && typedAs(rows, program, specs)) {
                    continue;
                }
                // each condition a program of its own (SpecCompiler.program)
                specs.program(() -> {
                    ExprType last;
                    try {
                        List<TypedSpec> typed = specs.typeProgram(program);
                        last = typed.get(typed.size() - 1).info();
                    } catch (LegendCompileException e) {
                        throw e.element() != null ? e : ModelException.attributed(e, mappingFqn);
                    }
                    // its body a Boolean[1] (PropertyMappingBuilder's compileModelJoinBooleanLambda)
                    if (!last.equals(HOLDS)) {
                        throw new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.MODEL_JOIN_BOOLEAN,
                                List.of(), mappingFqn);
                    }
                });
            }
        }
    }

    /** Whether typing {@code program} gives what {@code rows} was typed as: a Boolean[1] of the same body. */
    static boolean typedAs(ConditionReads rows, MappingExpansion.Program program, SpecCompiler specs) {
        return rows.value().equals(HOLDS) && program.statements().equals(List.of(rows.written()))
                && alike(rows.written(), false, rows, program, specs);
    }

    /** Whether {@code code} is typed over the ends' classes as it was over their rows: it is calls, lists and literal
     *  values, whose types follow from its properties' alone, and each row gives those as its class declares them.
     *  {@code compared}: an equality takes its value, and takes any, so that the class has the property is enough. */
    private static boolean alike(ValueSpecification code, boolean compared, ConditionReads rows,
            MappingExpansion.Program program, SpecCompiler specs) {
        return switch (code) {
            case AppliedProperty read when read.receiver() instanceof Variable end -> {
                ExprType row = rows.of(end.name(), read.property());
                ExprType declared = row == null ? null : declared(end.name(), read.property(), program, specs);
                yield declared != null && (compared || declared.equals(row));
            }
            case AppliedFunction call -> {
                boolean equality = ResolvedNames.referents(call).equals(EQUAL);
                yield call.parameters().stream().allMatch(value -> alike(value, equality, rows, program, specs));
            }
            case PureCollection list ->
                    list.values().stream().allMatch(value -> alike(value, false, rows, program, specs));
            case CBoolean ignored -> true;
            case CDate ignored -> true;
            case CDecimal ignored -> true;
            case CFloat ignored -> true;
            case CInteger ignored -> true;
            case CString ignored -> true;
            default -> false;
        };
    }

    /** What {@code property} of the end {@code end} is declared as, by the mapping where it is a local one of the set,
     *  else by the set's class; null where the class stores none of the name. */
    private static @Nullable ExprType declared(String end, String property, MappingExpansion.Program program,
            SpecCompiler specs) {
        String local = program.reads().getOrDefault(end, Map.of()).get(property);
        for (FunctionDefinition.ParameterDefinition p : program.parameters()) {
            if (local != null && p.name().equals(local)) {
                return specs.declared(p.type(), p.multiplicity());
            }
            if (local == null && p.name().equals(end)) {
                return p.type() instanceof TypeExpression.NameRef of
                        && specs.ctx().findProperty(of.name(), property).orElse(null) instanceof Property.Stored stored
                        ? new ExprType(stored.type(), stored.multiplicity()) : null;
            }
        }
        return null;
    }
}
