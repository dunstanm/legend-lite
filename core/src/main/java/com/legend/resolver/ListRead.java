// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.base.Nullable;
import com.legend.builtin.Pure;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;
import java.util.ArrayList;
import java.util.List;

/**
 * A list of values a property reads through a join ({@code $row.<step>.WORD}, declared {@code String[*]}), each put
 * through the {@code calls} its mapping makes of it, the outermost first. A fetched object reads it in a subquery of its
 * own: joined onto the object's row, it would give the object once for every value.
 *
 * @param step null where the join is inside one member of a union, and the object's row does not have it
 */
record ListRead(TypedPropertyAccess column, @Nullable Step step, List<TypedNativeCall> calls) {

    record Step(TypedSpec table, TypedLambda condition) {}

    /** The list {@code binding}, the mapping of {@code classFqn}'s {@code property} over {@code cs}'s row, reads: null
     * where it reads none. */
    static @Nullable ListRead of(ClassSource cs, String classFqn, String property, TypedSpec binding, ModelContext ctx) {
        var declared = ctx.findProperty(classFqn, property).orElse(null);
        if (declared == null || Type.asClassType(declared.type()) instanceof Type.ClassType) {
            return null;
        }
        List<TypedNativeCall> calls = new ArrayList<>();
        TypedSpec read = binding;
        while (read instanceof TypedNativeCall call && call.args().size() == 1 && takesOneValue(call)) {
            if (!Pure.isToOneCall(call.callee().qualifiedName())) {
                calls.add(call);
            }
            read = call.args().get(0);
        }
        if (!(read instanceof TypedPropertyAccess column
                && column.source() instanceof TypedPropertyAccess at
                && at.source() instanceof TypedVariable row && row.name().equals(cs.rowVar())
                && (declared.multiplicity().isMany() || column.info().multiplicity().isMany()))) {
            return null;
        }
        var navigate = Pipelines.outerNavSteps(cs.pipeline()).get(at.property());
        var slot = Pipelines.joinSlots(cs.pipeline()).get(at.property());
        if (navigate == null && slot == null && !Pipelines.navSteps(cs.pipeline()).containsKey(at.property())
                && !Pipelines.slotAliases(cs.pipeline()).contains(at.property())) {
            return null;
        }
        return new ListRead(column, navigate != null ? new Step(navigate.target(), navigate.predicate())
                : slot != null ? new Step(slot.target(), slot.condition()) : null, calls);
    }

    /** {@code value}, one of the list's, put through the calls. */
    TypedSpec each(TypedSpec value) {
        TypedSpec out = value;
        for (int i = calls.size() - 1; i >= 0; i--) {
            out = calls.get(i).withChildren(List.of(out));
        }
        return out;
    }

    private static boolean takesOneValue(TypedNativeCall call) {
        return Pure.isToOneCall(call.callee().qualifiedName())
                || !call.callee().parameters().get(0).multiplicity().isMany();
    }
}
