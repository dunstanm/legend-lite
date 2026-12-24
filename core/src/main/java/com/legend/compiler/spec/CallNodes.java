// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.builtin.Pure;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedUserCall;
import com.legend.platform.ImplementationTable;

import java.util.List;

/**
 * THE MINT of a call node for a resolved overload — the resolved callee rides
 * the node, never a name. THE PICK (platform architecture untangle, step 4a):
 * the node's kind is the implementation table's answer, not the declaration's
 * kind. A declaration the platform runs by its own rule or form is minted a
 * NATIVE call whatever it is — a bodied declaration with a registered rule
 * lowers by the rule, never by its body. Only a Body row is minted a user call
 * and inlined.
 */
final class CallNodes {

    private CallNodes() {
    }

    /** {@code declared}, one of the platform's own functions ({@code Pure.java}), as the model compiles it. */
    static TypedFunction platformFunction(com.legend.compiler.element.ModelContext ctx,
            com.legend.model.NativeFunctionDefinition declared) {
        com.legend.model.FunctionId id = com.legend.model.FunctionId.of(declared);
        return ctx.findFunction(declared.qualifiedName()).stream().filter(f -> f.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalStateException("the platform has no " + id + " (Pure.java)"));
    }

    static TypedSpec mint(ImplementationTable implementations, TypedFunction chosen,
            List<TypedSpec> args, ExprType out) {
        return mint(implementations, chosen, args, out, null);
    }

    /** The parsed-call form: the source span (the call-NAME token, the parser's
     * named-call convention) rides the native node — the raise-emission
     * provenance channel (leg 2). */
    static TypedSpec mint(ImplementationTable implementations, TypedFunction chosen,
            List<TypedSpec> args, ExprType out, com.legend.protocol.@com.legend.base.Nullable SourceInfo pos) {
        // A call is a NATIVE node when the platform runs the declaration by its
        // own rule or form (the table's row), or when there is no body to run;
        // a bodied declaration the platform REFUSES stays a user call — the
        // inliner reads the Refused row and raises the wall. (Minting a refused
        // body as a native node bypassed the wall: the corpus's SQL-printer
        // bodies were inlined through their switch arms, 1.2s -> 100s,
        // 2026-09-25.)
        boolean nativeNode = chosen.body().isEmpty()
                || implementations.runsByRule(chosen.definition());
        return nativeNode
                ? NormalizeFolds.foldReflection(new TypedNativeCall(chosen, args, out, pos))
                : new TypedUserCall(chosen, args, out, pos);
    }

    /** {@code n}, or the table it picks the one value of: a table is one value, not its rows, so its {@code first()},
     *  {@code head()}, {@code last()} and {@code at(0)} are the table, and no other place of it is in range.
     *  ({@code $tds.rows} is the rows, many.) The call's own type says which it picks, a table or a row: the
     *  type-checker gave it its collection's element type. Asked once every function the query reaches is inlined:
     *  a call written in a generic function has its type, and a place held in a {@code let} its number, only then. */
    static TypedSpec ofOneTable(TypedSpec n) {
        if (!(n instanceof TypedNativeCall call) || call.args().isEmpty() || !Type.isRelation(call.info().type())
                || !Type.oneTable(call.args().get(0).info())) {
            return n;
        }
        TypedSpec table = call.args().get(0);
        com.legend.model.FunctionId id = call.callee().id();
        if (call.args().size() == 1 && (Pure.AT_COLLECTION_FIRST.contains(id) || Pure.AT_COLLECTION_HEAD.contains(id)
                || Pure.AT_COLLECTION_LAST.contains(id))) {
            return table;
        }
        if (call.args().size() == 2 && Pure.AT_COLLECTION_AT.contains(id)
                && call.args().get(1) instanceof com.legend.compiler.spec.typed.TypedCInteger place) {
            if (place.value().longValue() == 0) {
                return table;
            }
            throw new com.legend.error.TypeInferenceException("at(" + place.value() + ") of a table: a table is one"
                    + " value, so at(0) is the table and no other place is in range (its rows are its .rows, and"
                    + " slice(" + place.value() + ", " + (place.value().longValue() + 1) + ") cuts to that row)");
        }
        return n;
    }
}
