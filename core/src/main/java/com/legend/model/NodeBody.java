// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.ValueSpecification;

import java.util.AbstractList;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Supplier;

/**
 * A synthesized function's body held as the node it was built as: one expression. The type-checker types the function
 * from the node. Read as a list it is the same expression written as Pure, written when it is first read.
 */
public final class NodeBody extends AbstractList<ValueSpecification> implements RandomAccess, FromNodes {

    /** The body written as Pure. {@code origins}: the node each Pure node was written from, by identity. */
    public record Written(ValueSpecification expression, Map<ValueSpecification, SetNode> origins) {
    }

    private final SetNode expression;
    private final Supplier<Written> writer;
    private volatile @Nullable Written written;

    public NodeBody(SetNode expression, Supplier<Written> writer) {
        this.expression = Objects.requireNonNull(expression, "expression");
        this.writer = Objects.requireNonNull(writer, "writer");
    }

    public SetNode expression() {
        return expression;
    }

    /** The body written as Pure, written once. */
    public Written written() {
        Written w = written;
        if (w == null) {
            synchronized (this) {
                w = written;
                if (w == null) {
                    w = Objects.requireNonNull(writer.get(), "written");
                    written = w;
                }
            }
        }
        return w;
    }

    @Override
    public @Nullable SetNode origin(ValueSpecification pure) {
        Written w = written;
        return w == null ? null : w.origins().get(pure);
    }

    @Override
    public ValueSpecification get(int index) {
        Objects.checkIndex(index, 1);
        return written().expression();
    }

    @Override
    public int size() {
        return 1;
    }
}
