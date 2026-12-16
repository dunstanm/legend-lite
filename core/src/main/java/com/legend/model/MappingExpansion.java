// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.model;

import java.util.List;
import java.util.Objects;

/**
 * A legacy mapping's EXPANSION, run when it is first needed (the normalizer on demand,
 * {@code docs/designs/2026-12-16-normalizer-on-demand.md}). Phase E checks every mapping's record on every route and
 * leaves the expansion -- the compiled binding table and the functions that realize the mapping's sets and
 * associations -- to the model's index, which runs it at the first lookup that needs it (a query planned through the
 * mapping, a listing of every function). A model whose queries read one mapping expands that one (and what it reads),
 * and a route that reads no mapping expands none.
 *
 * <p>The expansion is lowering only: it raises no model error, because the record refused every model it would refuse
 * (phase E's pre-pass). Where lite cannot expand a shape yet, the set or association is poisoned and refused when a query
 * needs it; where it cannot expand the mapping at all, {@link #expand} throws the gap, and the index refuses the mapping
 * when it is used.
 *
 * <p>Its result is a function of the model alone, so the index runs it at most once a model.
 */
public interface MappingExpansion {

    /** The mapping's path. */
    String mappingFqn();

    /** The classes the mapping's sets map, in declaration order: names its record carries, which phase F checks are
     *  types and classes while the expansion waits (the compiled binding table, which phase F checks of an expanded
     *  mapping, is not written yet). */
    List<String> mappedClasses();

    /** The stores its includes substitute, each original and replacement in declaration order, which phase F checks
     *  are stores while the expansion waits. */
    List<String> substitutedStores();

    /** The mapping expanded: its compiled binding table, and the functions realizing it with their names resolved
     *  (E.6), in the order phase E lifted them. */
    Expanded expand();

    /** What an expansion produces. */
    record Expanded(MappingDefinition mapping, List<FunctionDefinition> functions) {
        public Expanded {
            Objects.requireNonNull(mapping, "mapping");
            functions = List.copyOf(functions);
        }
    }
}
