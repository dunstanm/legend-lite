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

import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * What a class's rows are read through: each property's value, by {@link #name} each column of the row itself, for
 * what the planner compares and no program names (a join's key), by {@link #none} a cell with no value in it, and by
 * {@link #held} a value the row's own record holds behind its objects.
 */
final class RowReads extends AbstractMap<String, TypedSpec> {

    private static final String COLUMN = "$row:";

    private static final String NONE = "$none:";

    private static final String HELD = "$held:";

    /** Between two steps of a path: a column's quoted name may hold any other character. */
    private static final String STEP = "\u0000";

    /** The column {@code name} of a row holds the whole record its object is: {@code behind} is, of that cell, what is at
     *  the end of a path of the objects in it. */
    record Cell(String name, BiFunction<TypedSpec, List<String>, TypedSpec> behind) {}

    private final Map<String, TypedSpec> lines;
    private final String rowVar;
    private final Type.RelationType row;
    private final String prefix;
    private final @com.legend.base.Nullable Cell whole;

    /** {@code bindings}, read of the row {@code rowVar}, a record's where theirs is. */
    RowReads(Map<String, TypedSpec> bindings, String rowVar, Type.RelationType row, String prefix) {
        this(bindings, rowVar, row, prefix, bindings instanceof RowReads of ? of.whole : null);
    }

    RowReads(Map<String, TypedSpec> bindings, String rowVar, Type.RelationType row, String prefix,
            @com.legend.base.Nullable Cell whole) {
        this.lines = Collections.unmodifiableMap(new LinkedHashMap<>(bindings));
        this.rowVar = rowVar;
        this.row = row;
        this.prefix = prefix;
        this.whole = whole;
    }

    @Override
    public Set<Entry<String, TypedSpec>> entrySet() {
        return lines.entrySet();
    }

    /** The name the column at {@code path}, of the row or of a table joined to it, is read by. */
    static String name(List<String> path) {
        return COLUMN + String.join(STEP, path);
    }

    /** The name of the values at the end of {@code path}, a property of the object, then of those that leads to, and so
     *  on, as the record that holds the object has them: one list, not a row each. */
    static String held(List<String> path) {
        return HELD + String.join(STEP, path);
    }

    /** The path {@code property} is such a name of; null where it is none. */
    static @com.legend.base.Nullable List<String> heldAt(String property) {
        return property.startsWith(HELD) ? List.of(property.substring(HELD.length()).split(STEP)) : null;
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
        if (key instanceof String h && heldAt(h) instanceof List<String> path) {
            TypedSpec cell = whole == null ? null : column(name(List.of(whole.name())));
            return cell == null ? null : whole.behind().apply(cell, path);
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
        return read;
    }

    @Override
    public @com.legend.base.Nullable TypedSpec get(Object key) {
        TypedSpec c = column(key);
        return c != null ? c : lines.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
        return lines.containsKey(key) || column(key) != null;
    }
}
