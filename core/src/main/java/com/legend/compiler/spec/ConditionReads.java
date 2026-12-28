// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.base.Nullable;
import com.legend.compiler.element.type.ExprType;
import com.legend.protocol.spec.ValueSpecification;

import java.util.Map;
import java.util.Objects;

/**
 * How a condition a person wrote over two objects was typed where a row stands for each
 * ({@link BodyBuilder#condition}).
 *
 * @param written the condition
 * @param reads   by the variable that names each object, what its row gives for each property read of it
 * @param value   what the condition gives
 */
record ConditionReads(ValueSpecification written, Map<String, Map<String, ExprType>> reads, ExprType value) {

    ConditionReads {
        Objects.requireNonNull(written, "written");
        Objects.requireNonNull(value, "value");
    }

    /** What the row that {@code object} names gives for {@code property}; null where the condition reads none. */
    @Nullable ExprType of(String object, String property) {
        Map<String, ExprType> row = reads.get(object);
        return row == null ? null : row.get(property);
    }
}
