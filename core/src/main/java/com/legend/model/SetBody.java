// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.ValueSpecification;

import java.util.AbstractList;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * A relational set's function body held as the set's record: the rows it maps, the name it gives one row, and a line
 * for each binding of the instance it builds from a row, each as set nodes. The type-checker types the function from
 * the record. It stands where a function's statements stand, as one statement that is not Pure and cannot be read
 * as Pure.
 */
public final class SetBody extends AbstractList<ValueSpecification> implements RandomAccess, FromNodes {

    /**
     * One binding of the instance: a property and the value a row gives it. {@code local}: a property of the mapping,
     * not of the class. {@code column} names the column of the set's own row the value reads, where the value is that
     * read and nothing more ({@code one}: trusted to hold exactly one value); null for any other value.
     */
    public record Line(String property, SetNode value, boolean local, @Nullable String column, boolean one) {
        public Line {
            Objects.requireNonNull(property, "property");
            Objects.requireNonNull(value, "value");
        }
    }

    private final String classFqn;
    private final SetNode rows;
    private final SetNode.Row row;
    private final List<Line> lines;
    private final Object construction = new Object();

    public SetBody(String classFqn, SetNode rows, SetNode.Row row, List<Line> lines) {
        this.classFqn = Objects.requireNonNull(classFqn, "classFqn");
        this.rows = Objects.requireNonNull(rows, "rows");
        this.row = Objects.requireNonNull(row, "row");
        this.lines = List.copyOf(lines);
    }

    public String classFqn() {
        return classFqn;
    }

    public SetNode rows() {
        return rows;
    }

    public SetNode.Row row() {
        return row;
    }

    public List<Line> lines() {
        return lines;
    }

    /** The identity of the instance the set builds: one for the set, whichever way its function is typed. */
    public Object construction() {
        return construction;
    }

    @Override
    public ValueSpecification get(int index) {
        Objects.checkIndex(index, 1);
        throw new IllegalStateException("the function of a set of '" + classFqn + "' is held as the set's record:"
                + " it has no Pure to read");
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
        return "SetBody[" + classFqn + "]";
    }
}
