// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.KeyExpression;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.AbstractList;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Supplier;

/**
 * A relational set's function body held as the set's record: the rows it maps, the name it gives one row, and a line
 * for each binding of the instance it builds from a row. The type-checker types the function from the record. Read as
 * a list it is the same body written as Pure, {@code rows->map(row | ^Class(...))}, written when it is first read.
 */
public final class SetBody extends AbstractList<ValueSpecification> implements RandomAccess {

    /**
     * One binding of the instance: a property and the value a row gives it. {@code column} names the column of the
     * set's own row the value reads, where the value is that read and nothing more ({@code one}: trusted to hold
     * exactly one value); null for any other value.
     */
    public record Line(String property, KeyExpression value, @Nullable String column, boolean one) {
        public Line {
            Objects.requireNonNull(property, "property");
            Objects.requireNonNull(value, "value");
        }
    }

    private final String classFqn;
    private final ValueSpecification rows;
    private final Variable row;
    private final List<Line> lines;
    private final Supplier<ValueSpecification> pure;
    private final Object construction = new Object();
    private volatile @Nullable List<ValueSpecification> written;

    /** {@code pure}: the body written as Pure, asked for once. */
    public SetBody(String classFqn, ValueSpecification rows, Variable row, List<Line> lines,
            Supplier<ValueSpecification> pure) {
        this.classFqn = Objects.requireNonNull(classFqn, "classFqn");
        this.rows = Objects.requireNonNull(rows, "rows");
        this.row = Objects.requireNonNull(row, "row");
        this.lines = List.copyOf(lines);
        this.pure = Objects.requireNonNull(pure, "pure");
    }

    /** The class of the instances the set builds. */
    public String classFqn() {
        return classFqn;
    }

    /** The rows the set maps. */
    public ValueSpecification rows() {
        return rows;
    }

    /** The variable a line reads one row by. */
    public Variable row() {
        return row;
    }

    /** The instance's bindings, in the order the written body gives them. */
    public List<Line> lines() {
        return lines;
    }

    /** What tells the instance the set builds from any other construction, as a construction written in Pure is
     *  told by its node. */
    public Object construction() {
        return construction;
    }

    /** One written body, whichever reader asks first: a reader that keeps a node of it meets that node again. */
    private List<ValueSpecification> written() {
        List<ValueSpecification> w = written;
        if (w == null) {
            synchronized (this) {
                w = written;
                if (w == null) {
                    w = List.of(pure.get());
                    written = w;
                }
            }
        }
        return w;
    }

    @Override
    public ValueSpecification get(int index) {
        return written().get(index);
    }

    @Override
    public int size() {
        return 1;
    }
}
