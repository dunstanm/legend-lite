// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.base.Nullable;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedSpec;

/**
 * A part of a call as its typing rule takes it: typed by whoever holds the call, from the Pure it is written as or
 * from a set's node. A rule over parts is one rule for both.
 */
final class Part {

    private Part() {
    }

    /** A part that is a value, typed; null where its holder has no typing of it. */
    interface Value {
        @Nullable TypedSpec typed();
    }

    /** A part that is a function written in place, typed against the function type {@code against} with what
     *  {@code b} has solved; null where its holder has no typing of it. */
    interface Function {
        @Nullable TypedSpec typed(Type against, Bindings b);
    }

    /** One column of a column specification: its name, the function that maps a row to its value and, of an
     *  aggregate, the function that reduces the values. */
    record Column(String name, @Nullable Function first, @Nullable Function second) {
    }

    /** One route of a routed navigate: its target, its rows and its condition over a source row and a row of its
     *  own. */
    record Route(Value target, Value rows, Function condition) {
    }
}
