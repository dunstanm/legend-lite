// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.spec.typed.TypedCrossTypeComparison;
import com.legend.compiler.spec.typed.TypedSpec;

import java.util.List;

/**
 * One walk of a function's typed body for the rules that read every node of one. A comparison across types is refused
 * at the first ({@link CrossTypeComparisons}); and the walk says which of the two rules of legend-engine's compile the
 * body holds a node for ({@link RelationQuantifierChecks}, {@link MilestonedEndChecks}), so that a body with none is
 * not walked again for them. Each rule keeps its own test of a node and its own refusal.
 */
final class BodyScan {

    /** The body holds a quantified comparison over a relation. */
    static final int QUANTIFIED = 1;
    /** The body holds a class read through a property of a class. */
    static final int CLASS_READ = 2;

    private BodyScan() {
    }

    /** Refuses the first comparison across types in {@code body}; else which of the two rules {@code body} holds a
     *  node for, as the flags above. */
    static int scan(List<? extends TypedSpec> body) {
        int held = 0;
        for (TypedSpec statement : body) {
            held |= scan(statement);
        }
        return held;
    }

    private static int scan(TypedSpec n) {
        if (n instanceof TypedCrossTypeComparison c) {
            throw CrossTypeComparisons.refusal(c);
        }
        int held = 0;
        if (RelationQuantifierChecks.reads(n)) {
            held |= QUANTIFIED;
        }
        if (MilestonedEndChecks.reads(n)) {
            held |= CLASS_READ;
        }
        for (TypedSpec k : n.children()) {
            held |= scan(k);
        }
        return held;
    }
}
