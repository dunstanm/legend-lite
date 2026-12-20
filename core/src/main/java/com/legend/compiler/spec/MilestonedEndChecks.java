package com.legend.compiler.spec;

import com.legend.compiler.ModelBuilder;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.AssociationDefinition;

import java.util.List;

/**
 * legend-engine's refusal of a milestoned association end read with no date where the association has no other
 * milestoned end (MilestoningDatePropagationHelper.getMilestonedPropertyOwningType at the pin: the date it would
 * propagate is found through the association's other milestoned end, and with none it raises, whatever the read's
 * context). legend-engine's own rule, read by the type-checker's compile check over typed bodies (an M2M property's
 * expression, a function's body) on its edition and lite's; lite's own reading of such an end in a query, by its
 * resolver's date propagation, is unchanged.
 */
final class MilestonedEndChecks {

    private MilestonedEndChecks() {
    }

    /** The first read in {@code body} the rule refuses, or null. */
    static @com.legend.base.Nullable RuntimeException check(List<TypedSpec> body, SpecCompiler specs) {
        ModelBuilder model = specs.ctx().index().orElse(null);
        if (model == null) {
            return null;
        }
        for (TypedSpec spec : body) {
            RuntimeException refused = walk(spec, model, specs);
            if (refused != null) {
                return refused;
            }
        }
        return null;
    }

    private static @com.legend.base.Nullable RuntimeException walk(TypedSpec spec, ModelBuilder model,
            SpecCompiler specs) {
        if (spec instanceof TypedPropertyAccess access
                && access.source().info().type() instanceof Type.ClassType owner
                && access.info().type() instanceof Type.ClassType target
                && com.legend.compiler.element.Temporal.strategyOf(specs.ctx(), target.fqn()) != null) {
            AssociationDefinition association = model.findAssociationOf(owner.fqn(), access.property()).orElse(null);
            if (association != null && !otherEndMilestoned(association, access.property(), specs)) {
                return new ModelException(LegendCompileException.Phase.TYPE, CompileKind.MILESTONED_END_NO_DATE,
                        List.of(access.property()));
            }
        }
        for (TypedSpec child : spec.children()) {
            RuntimeException refused = walk(child, model, specs);
            if (refused != null) {
                return refused;
            }
        }
        return null;
    }

    /** Whether {@code association} has a milestoned end other than {@code property}. */
    private static boolean otherEndMilestoned(AssociationDefinition association, String property, SpecCompiler specs) {
        for (AssociationDefinition.AssociationEndDefinition end : List.of(association.property1(),
                association.property2())) {
            if (!end.propertyName().equals(property)
                    && end.targetClass() instanceof com.legend.protocol.TypeExpression.NameRef nr
                    && com.legend.compiler.element.Temporal.strategyOf(specs.ctx(), nr.name()) != null) {
                return true;
            }
        }
        return false;
    }
}
