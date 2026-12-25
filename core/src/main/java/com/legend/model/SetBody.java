// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.base.Nullable;
import com.legend.protocol.spec.KeyExpression;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.AbstractList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.Supplier;

/**
 * A relational set's function body held as the set's record: the rows it maps, the name it gives one row, and a line
 * for each binding of the instance it builds from a row, each as set nodes. The type-checker types the function from
 * the record. Read as a list it is the same body written as Pure, {@code rows->map(row | ^Class(...))}, written when
 * it is first read.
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

    /**
     * The record written as Pure: its rows, its row, each line's value in the lines' order, and the whole function.
     * {@code origins}: the node each Pure node of the rows and the values was written from, by identity.
     */
    public record Written(ValueSpecification rows, Variable row, List<KeyExpression> values,
            ValueSpecification function, Map<ValueSpecification, SetNode> origins) {
    }

    private final String classFqn;
    private final SetNode rows;
    private final SetNode.Row row;
    private final List<Line> lines;
    private final Supplier<Written> writer;
    private final Object construction = new Object();
    private volatile @Nullable Written written;
    private volatile @Nullable List<ValueSpecification> statements;

    public SetBody(String classFqn, SetNode rows, SetNode.Row row, List<Line> lines, Supplier<Written> writer) {
        this.classFqn = Objects.requireNonNull(classFqn, "classFqn");
        this.rows = Objects.requireNonNull(rows, "rows");
        this.row = Objects.requireNonNull(row, "row");
        this.lines = List.copyOf(lines);
        this.writer = Objects.requireNonNull(writer, "writer");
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

    /** The record written as Pure, written once. */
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

    /** The node {@code pure} was written from, where the record is written and {@code pure} is a node of its rows or
     *  its values; else null. */
    @Override
    public @Nullable SetNode origin(ValueSpecification pure) {
        Written w = written;
        return w == null ? null : w.origins().get(pure);
    }

    @Override
    public ValueSpecification get(int index) {
        List<ValueSpecification> s = statements;
        if (s == null) {
            s = List.of(written().function());
            statements = s;
        }
        return s.get(index);
    }

    @Override
    public int size() {
        return 1;
    }
}
