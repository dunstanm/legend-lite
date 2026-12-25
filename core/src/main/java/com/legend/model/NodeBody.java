// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.ValueSpecification;

import java.util.AbstractList;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * A synthesized function's body held as the node it was built as: one expression. The type-checker types the function
 * from the node. It stands where a function's statements stand, as one statement that is not Pure and cannot be read
 * as Pure.
 */
public final class NodeBody extends AbstractList<ValueSpecification> implements RandomAccess, FromNodes {

    private final SetNode expression;

    public NodeBody(SetNode expression) {
        this.expression = Objects.requireNonNull(expression, "expression");
    }

    public SetNode expression() {
        return expression;
    }

    @Override
    public ValueSpecification get(int index) {
        Objects.checkIndex(index, 1);
        throw new IllegalStateException("the function is held as the node it was built as: it has no Pure to read");
    }

    @Override
    public int size() {
        return 1;
    }

    @Override
    public boolean equals(@Nullable Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }

    @Override
    public String toString() {
        return "NodeBody[" + expression.getClass().getSimpleName() + "]";
    }
}
