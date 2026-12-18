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

    /**
     * The mapping's functions written in the user's Pure, for a compile check that types them without expanding the
     * mapping (the normalizer on demand, the design's amendment of 2026-12-18,
     * {@code docs/designs/2026-12-16-normalizer-on-demand.md}): the function {@link #expand} writes for each set and
     * association whose code is the user's Pure -- an M2M set, a relation-function set, an association joined over
     * Pure -- as it writes it, never indexed, and expanding nothing. A relational set, a union or an inheritance of
     * sets, and an association mapped through joins are written in the relational language: their names are the
     * record's, checked where the model is built, and their functions are typed when a query first reads them, or
     * by a check that expands the mapping. A set or an association lite cannot expand yet is left out: a gap,
     * refused when a query needs it.
     */
    Checked check();

    /**
     * The mapping's first refusal under LEGEND-PURE'S STRUCTURE RULES for a relational mapping, over the mapping as
     * it is written, or null: a property mapped once; an enumeration property mapped through an enumeration mapping;
     * a data type's property on no bare join; a class's property by a join; a class mapping's filter's join from
     * its table. legend-engine compiles a mapping that breaks them, so they are no part of the model's build: the
     * record answers when it is asked, and takes nothing from who asks. The type-checker asks, where its edition's
     * compile check holds them (the compile check by edition, the design's amendment of 2026-12-18).
     */
    @com.legend.base.Nullable Refusal structure();

    /** A mapping's refusal, and the class whose mapping it is of. */
    record Refusal(String mappedClass, RuntimeException failure) {
        public Refusal {
            Objects.requireNonNull(mappedClass, "mappedClass");
            Objects.requireNonNull(failure, "failure");
        }
    }

    /** What the check reads: the functions to type, and the model error writing them raised, if one did (the
     *  expansion's first, as a strict build's expansion raises it). */
    record Checked(List<FunctionDefinition> functions, @com.legend.base.Nullable RuntimeException failure) {
        public Checked {
            functions = List.copyOf(functions);
        }
    }
}
