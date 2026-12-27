// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.compiler.element.type;

import java.util.AbstractList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * A relation type's columns in their order, each also found by its name. A wide relation proves its names differ
 * through an index of them, and that index is the one its reads use: a set's constructor reads its row once a
 * property, and a scan of the row for each would cost the square of its width.
 */
final class Columns extends AbstractList<Type.Column> implements RandomAccess {

    /** Up to this many columns, a name is compared with each column's; more are indexed. */
    private static final int FEW = 16;

    private final Type.Column[] columns;
    private final @com.legend.base.Nullable Map<String, Type.Column> byName;
    private final @com.legend.base.Nullable String repeated;
    private final boolean namesVariable;

    private Columns(Type.Column[] columns, @com.legend.base.Nullable Map<String, Type.Column> byName,
            @com.legend.base.Nullable String repeated, boolean namesVariable) {
        this.columns = columns;
        this.byName = byName;
        this.repeated = repeated;
        this.namesVariable = namesVariable;
    }

    static Columns of(List<Type.Column> columns) {
        if (columns instanceof Columns already) {
            return already;
        }
        int n = columns.size();
        Type.Column[] own = new Type.Column[n];
        boolean namesVariable = false;
        for (int i = 0; i < n; i++) {
            own[i] = Objects.requireNonNull(columns.get(i));
            namesVariable = namesVariable || own[i].type().namesVariable();
        }
        String repeated = null;
        if (n <= FEW) {
            for (int i = 1; i < n && repeated == null; i++) {
                String name = own[i].name();
                for (int j = 0; j < i; j++) {
                    if (own[j].name().equals(name)) {
                        repeated = name;
                        break;
                    }
                }
            }
            return new Columns(own, null, repeated, namesVariable);
        }
        Map<String, Type.Column> byName = new HashMap<>(n * 4 / 3 + 1);
        for (Type.Column c : own) {
            if (byName.putIfAbsent(c.name(), c) != null && repeated == null) {
                repeated = c.name();
            }
        }
        return new Columns(own, byName, repeated, namesVariable);
    }

    /** The name of the first column, in order, that an earlier column already has; null when every name differs. */
    @com.legend.base.Nullable String repeated() {
        return repeated;
    }

    /** Whether a column's type {@linkplain Type#namesVariable() names a variable}. */
    boolean namesVariable() {
        return namesVariable;
    }

    /** The column of exactly this name, or null. */
    Type.@com.legend.base.Nullable Column named(String name) {
        if (byName != null) {
            return byName.get(name);
        }
        for (Type.Column c : columns) {
            if (c.name().equals(name)) {
                return c;
            }
        }
        return null;
    }

    @Override
    public Type.Column get(int index) {
        return columns[index];
    }

    @Override
    public int size() {
        return columns.length;
    }
}
