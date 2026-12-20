package com.legend.compiler.spec;

import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;

import java.util.List;

/**
 * legend-engine's rule of {@code in(value, relation)} and the quantified comparisons ({@code equalAny},
 * {@code lessThanEqualAll}, ...), which their signature cannot say (its Handlers.SingleColumnRelationInference at the
 * pin): the relation has one column, and the value and the column are of one type (their common type more than Any,
 * or the value's type the column's). legend-pure's own type inference compiles a value of another type, so the rule
 * is legend-engine's own: held on its edition and lite's ({@code EditionRules.upstreamRules}), read by the
 * type-checker's compile check over each typed body ({@link SpecCompiler#checkEveryBody}).
 */
final class RelationQuantifierChecks {

    private RelationQuantifierChecks() {
    }

    /** The first call of {@code body} the rule refuses, or null. */
    static @com.legend.base.Nullable RuntimeException check(List<TypedSpec> body, SpecCompiler specs) {
        for (TypedSpec spec : body) {
            RuntimeException refused = walk(spec, specs);
            if (refused != null) {
                return refused;
            }
        }
        return null;
    }

    private static @com.legend.base.Nullable RuntimeException walk(TypedSpec spec, SpecCompiler specs) {
        if (spec instanceof TypedNativeCall call && call.args().size() == 2) {
            var member = com.legend.builtin.NativeFn.RelationQuantifier.of(call.callee().id());
            if (member.isPresent() && member.get() != com.legend.builtin.NativeFn.RelationQuantifier.EXISTS) {
                RuntimeException refused = rule(call, specs);
                if (refused != null) {
                    return refused;
                }
            }
        }
        for (TypedSpec child : spec.children()) {
            RuntimeException refused = walk(child, specs);
            if (refused != null) {
                return refused;
            }
        }
        return null;
    }

    private static @com.legend.base.Nullable RuntimeException rule(TypedNativeCall call, SpecCompiler specs) {
        Type.RelationType relation = Type.relationSchema(call.args().get(1).info().type());
        if (relation == null) {
            return null;
        }
        String name = com.legend.protocol.Protocol.splitFqn(call.callee().qualifiedName())[1];
        if (relation.columns().size() != 1) {
            return new ModelException(LegendCompileException.Phase.TYPE, CompileKind.RELATION_SINGLE_COLUMN,
                    List.of(name, text(relation)));
        }
        Type value = call.args().get(0).info().type();
        Type column = relation.columns().get(0).type();
        if (com.legend.compiler.element.type.PlatformTypes.isNil(value)) {
            return null;
        }
        Type common = specs.commonSupertype(value, column);
        boolean comparable = !com.legend.compiler.element.type.PlatformTypes.isAny(common);
        if (!comparable && !specs.conforms(column, value)) {
            return new ModelException(LegendCompileException.Phase.TYPE, CompileKind.RELATION_VALUE_COLUMN_TYPE,
                    List.of(name, simple(value), text(relation)));
        }
        return null;
    }

    /** A relation type as legend-pure prints one: {@code (name:Varchar(200))}. */
    private static String text(Type.RelationType relation) {
        StringBuilder out = new StringBuilder("(");
        for (int i = 0; i < relation.columns().size(); i++) {
            Type.Column c = relation.columns().get(i);
            out.append(i == 0 ? "" : ", ").append(c.name()).append(':').append(simple(c.type()));
        }
        return out.append(')').toString();
    }

    /** A type by its name alone (legend-pure's GenericType.print without paths). */
    private static String simple(Type t) {
        return com.legend.protocol.Protocol.splitFqn(t.typeName())[1];
    }
}
