// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.error;

/**
 * A relational set its mapping writes in a way lite does not read, found while the set's function is typed: THE SET
 * IS REFUSED WHOLE, wherever a query reads it, and never on one property of it.
 *
 * <p>The type-checker leaves a property's refused value in its place in the set's constructor, to be refused where a
 * query reads that property ({@code typed.TypedRefusal}). That reaches every reader of a data type's property, which
 * is read through its binding alone. A class's property is a navigation, read through its join's slot and its routes
 * besides, by readers that never look at the binding, so a refusal of one cannot stand on the binding: it is this,
 * which no constructor's binding takes for its own. One case raises it: a class's property its set maps twice
 * ({@code NewChecker}; the normalizer on demand, the design's amendment of 2026-12-18). Step 4 of that design keeps
 * a property's refusal on the pipeline for every reader to raise, and takes this back to the property.
 */
public final class SetNotSupportedException extends NotImplementedException {

    public SetNotSupportedException(String message) {
        super(message);
    }
}
