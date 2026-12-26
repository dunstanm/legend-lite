// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import com.legend.protocol.spec.ValueSpecification;

import java.util.List;

/**
 * What a function's body is held as: the statements it was written as, or what the normalizer built it as (a
 * relational set's record, or one node). A reader that needs Pure asks for the statements and meets none in a body
 * the normalizer built.
 */
public sealed interface FunctionBody permits FunctionBody.Statements, SetBody, NodeBody {

    /** A body written as Pure: its statements in order, none for a {@code {}} body. */
    record Statements(List<ValueSpecification> statements) implements FunctionBody {
        public Statements {
            statements = List.copyOf(statements);
        }
    }

    /** The body of {@code statements}. */
    static FunctionBody of(List<ValueSpecification> statements) {
        return new Statements(statements);
    }
}
