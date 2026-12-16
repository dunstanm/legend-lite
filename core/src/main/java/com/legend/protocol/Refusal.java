// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol;

/**
 * A refusal of the protocol JSON a reader reads ({@link Fields}): a named reason, never a guess, and where in the text
 * the refused value is.
 */
final class Refusal extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /** Whether the message names its place, or the JSON is no text's and none can be named; when not, the rule
     *  reading the innermost object names that object's ({@link Fields#read}). */
    final boolean placed;

    Refusal(String message, boolean placed) {
        super(message);
        this.placed = placed;
    }
}
