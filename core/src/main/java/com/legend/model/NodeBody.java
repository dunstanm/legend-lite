// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import java.util.Objects;

/**
 * A synthesized function's body held as the node it was built as: one expression. The type-checker types the function
 * from the node. Two are equal only when they are the same one.
 */
public final class NodeBody implements FunctionBody {

    private final SetNode expression;

    public NodeBody(SetNode expression) {
        this.expression = Objects.requireNonNull(expression, "expression");
    }

    public SetNode expression() {
        return expression;
    }

    @Override
    public String toString() {
        return "NodeBody[" + expression.getClass().getSimpleName() + "]";
    }
}
