// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.base.Nullable;
import com.legend.compiler.spec.typed.TypedNewInstance;
import com.legend.compiler.spec.typed.TypedSpec;
import java.util.List;
import java.util.Map;

/**
 * The rows in tables that hold some objects of a source class. Which of its properties those objects have is told by
 * the lines of these rows, which need not be those of the class's root set: a property leads to the set its own line
 * names, and to an object that is a part of its owner's row, which has no set.
 *
 * @param of   the source the rows are of
 * @param part what its line says of an object that a row holds for its owner; null where the row is the object's own
 */
record SourceRows(ClassSource of, @Nullable TypedNewInstance part) {

    /** Whether they have a line for {@code property}. */
    boolean give(String property) {
        return lines().containsKey(property);
    }

    private Map<String, TypedSpec> lines() {
        return part == null ? of.bindings() : part.properties();
    }

    /** The rows of what {@code property} of these objects leads to; null where that is no one source in tables, as
     *  where an object is in part in its owner's row and in part in its own. */
    @Nullable SourceRows behind(String property, ClassSources sources, AssociationJoins joins) {
        TypedSpec line = lines().get(property);
        if (line != null && Substitution.otherwiseOf(line) != null) {
            return null;
        }
        TypedNewInstance held = Substitution.embeddedPartialOf(line);
        if (held != null || part != null) {
            return held == null ? null : new SourceRows(of, held);
        }
        ClassSource to = line == null ? joins.targetOf(of, property) : sources.sourceAt(of, List.of(property));
        return to == null ? null : new SourceRows(to, null);
    }
}
