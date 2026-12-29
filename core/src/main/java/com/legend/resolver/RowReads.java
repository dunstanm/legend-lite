// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedMissingCell;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * What a class's rows are read through: each property's value, by {@link #name} each column of the row itself, for
 * what the planner compares and no program names (a join's key), and by {@link #none} a cell with no value in it.
 */
final class RowReads extends LinkedHashMap<String, TypedSpec> {

    private static final String COLUMN = "$row:";

    private static final String NONE = "$none:";

    /** Between two steps of a path: a column's quoted name may hold any other character. */
    private static final String STEP = "\u0000";

    private final String rowVar;
    private final Type.RelationType row;
    private final String prefix;
    private final UnaryOperator<TypedSpec> joined;

    RowReads(Map<String, TypedSpec> bindings, String rowVar, Type.RelationType row, String prefix) {
        this(bindings, rowVar, row, prefix, UnaryOperator.identity());
    }

    private RowReads(Map<String, TypedSpec> bindings, String rowVar, Type.RelationType row, String prefix,
            UnaryOperator<TypedSpec> joined) {
        super(bindings);
        this.rowVar = rowVar;
        this.row = row;
        this.prefix = prefix;
        this.joined = joined;
    }

    /** The reads of {@code source}'s rows, each, by a column's name too, as {@code joined} has it. */
    static RowReads of(ClassSource source, UnaryOperator<TypedSpec> joined) {
        Map<String, TypedSpec> values = new LinkedHashMap<>();
        source.bindings().forEach((property, value) -> values.put(property, joined.apply(value)));
        return new RowReads(values, source.rowVar(), source.rowType(), source.composedPrefix(), joined);
    }

    /** The name the column at {@code path}, of the row or of a table joined to it, is read by. */
    static String name(java.util.List<String> path) {
        return COLUMN + String.join(STEP, path);
    }

    /** The name a cell of {@code type} with no value in it is read by, of any row. */
    static String none(Type type) {
        return NONE + (type instanceof Type.PrecisionDecimal ? Type.Primitive.DECIMAL : type).typeName();
    }

    /** Whether {@code n} reads a cell by such a name. */
    static boolean isNone(TypedSpec n) {
        return n instanceof TypedPropertyAccess read && read.property().startsWith(NONE);
    }

    private static TypedSpec noneOf(String type) {
        return new TypedMissingCell(new ExprType(Arrays.stream(Type.Primitive.values()).map(Type.class::cast)
                .filter(p -> p.typeName().equals(type)).findFirst().orElse(new Type.EnumType(type)),
                Multiplicity.Bounded.ZERO_ONE));
    }

    private @com.legend.base.Nullable TypedSpec column(Object key) {
        if (key instanceof String k && k.startsWith(NONE)) {
            return noneOf(k.substring(NONE.length()));
        }
        if (!(key instanceof String k) || !k.startsWith(COLUMN)) {
            return null;
        }
        TypedSpec read = new TypedVariable(rowVar, ExprType.one(row));
        Type.RelationType at = row;
        String[] path = k.substring(COLUMN.length()).split(STEP);
        for (int i = 0; i < path.length; i++) {
            String column = i == 0 ? prefix + path[i] : path[i];
            Type.Column c = at.columns().stream().filter(x -> x.name().equals(column)).findFirst().orElse(null);
            if (c == null) {
                return null;
            }
            read = new TypedPropertyAccess(read, column, new ExprType(c.type(), c.multiplicity()));
            at = Type.relationSchema(c.type()) instanceof Type.RelationType r ? r : at;
        }
        return joined.apply(read);
    }

    @Override
    public @com.legend.base.Nullable TypedSpec get(Object key) {
        TypedSpec c = column(key);
        return c != null ? c : super.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
        return super.containsKey(key) || column(key) != null;
    }
}
