// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.resolver;

import com.legend.compiler.spec.typed.TypedConcatenate;
import com.legend.compiler.spec.typed.TypedFrom;
import com.legend.compiler.spec.typed.TypedMap;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedSerializeGraph;
import com.legend.compiler.spec.typed.TypedSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * Class-collection CONCATENATES ({@code Product.all()->concatenate(
 * Product.all())}) at the anchored-node seam — the engine's one
 * unionalias instance stream (concatenate testAll: 8 instances, u_type
 * per thread).
 */
final class ClassConcatenates {
    private ClassConcatenates() {
    }

    /** A scalar map over an EXECUTED concatenate (the execute() frame
     * wraps the concatenate: {@code $result.values.name}): each side
     * keeps the frame, the reads UNION ALL. */
    static TypedSpec mapOverExecuted(TypedMap m, TypedFrom fr0, TypedNativeCall c,
            UnaryOperator<TypedSpec> resolve) {
        List<TypedSpec> lk = new ArrayList<>(fr0.children());
        lk.set(0, c.args().get(0));
        List<TypedSpec> rk = new ArrayList<>(fr0.children());
        rk.set(0, c.args().get(1));
        return new TypedConcatenate(
                resolve.apply(new TypedMap(fr0.withChildren(lk), m.mapper(), m.info())),
                resolve.apply(new TypedMap(fr0.withChildren(rk), m.mapper(), m.info())),
                TypedConcatenate.Of.COLLECTIONS, m.info());
    }

    /** The whole-instance terminal: each side resolved as its own
     * object-space chain; the objects of one class are ONE graph's, each
     * side's written by its own (the two may be read at two dates);
     * anything else UNION ALLs the resolved sides. */
    static TypedSpec terminal(TypedNativeCall c, TypedSpec lhs, TypedSpec rhs) {
        if (lhs instanceof TypedSerializeGraph first && rhs instanceof TypedSerializeGraph next
                && java.util.Objects.equals(first.classFqn(), next.classFqn())) {
            return TypedSerializeGraph.inTurn(first, next);
        }
        return new TypedConcatenate(lhs, rhs, TypedConcatenate.Of.COLLECTIONS, c.info());
    }
}
