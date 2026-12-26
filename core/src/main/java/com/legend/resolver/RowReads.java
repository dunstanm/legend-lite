// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a class's rows are read through: each property's value, and by {@link #name} each column of the row itself, for
 * what the planner compares and no program names (a join's key).
 */
final class RowReads extends LinkedHashMap<String, TypedSpec> {

    private static final String COLUMN = "$row:";

    /** Between two steps of a path: a column's quoted name may hold any other character. */
    private static final String STEP = "\u0000";

    private final String rowVar;
    private final Type.RelationType row;
    private final String prefix;

    RowReads(Map<String, TypedSpec> bindings, String rowVar, Type.RelationType row, String prefix) {
        super(bindings);
        this.rowVar = rowVar;
        this.row = row;
        this.prefix = prefix;
    }

    /** The name the column at {@code path}, of the row or of a table joined to it, is read by. */
    static String name(java.util.List<String> path) {
        return COLUMN + String.join(STEP, path);
    }

    private @com.legend.base.Nullable TypedSpec column(Object key) {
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
        return c != null ? c : super.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
        return super.containsKey(key) || column(key) != null;
    }
}
