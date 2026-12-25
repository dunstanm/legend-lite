// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.TypeInferenceException;
import com.legend.model.SetBody;

import java.util.List;

/**
 * A relational set's function typed from its record ({@link SetBody}): the instance one of its rows builds, and the
 * rows mapped to it. The typing is the one its body written as Pure, {@code rows->map(row | ^Class(...))}, has.
 */
final class SetChecker {

    private SetChecker() {
    }

    /** {@code rows}: the set's rows, typed. */
    static TypedSpec check(Typer t, SetBody set, TypedSpec rows, Env env) {
        Type.RelationType row = Type.relationSchema(rows.info().type());
        if (row == null) {
            throw new TypeInferenceException("the set of '" + set.classFqn() + "' maps the rows of a relation, and"
                    + " its rows are " + rows.info().type().typeName());
        }
        Type.Param one = new Type.Param(row, Multiplicity.Bounded.ONE);
        TypedSpec made = NewChecker.ofSet(t, set, row,
                env.with(set.row().name(), new ExprType(row, one.multiplicity())));
        TypedLambda builds = Overloads.lambda(List.of(set.row().name()), List.of(one), List.of(made));
        return MapChecker.ofRows(rows, builds);
    }
}
