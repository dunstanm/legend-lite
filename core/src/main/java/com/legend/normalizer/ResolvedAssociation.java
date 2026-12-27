// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.base.Nullable;
import com.legend.model.AssociationPropertyMapping;
import com.legend.model.DatabaseDefinition;

/**
 * What the load step resolved of one association mapping. Its function is written from this, and looks nothing
 * of it up again.
 */
sealed interface ResolvedAssociation {

    /**
     * A Relational association mapping's predicate. {@code line}: the line it is made of; null where every line is
     * its source set's own. {@code anchors}: the two ends' own tables for that line; null where the line is no join
     * of at most one hop. {@code join}: the join of the line's one hop, where the predicate reads it, for the table
     * of an end that has none of its own or for its condition; null where it reads none.
     */
    record Predicate(@Nullable AssociationPropertyMapping line, AssociationSynthesis.@Nullable OwnAnchors anchors,
            DatabaseDefinition.@Nullable JoinDefinition join) implements ResolvedAssociation {
    }

    /** A cross-store association mapping's lines: for each, whether it maps the association's first property; it
     *  maps the second otherwise. */
    record Ends(boolean[] first) implements ResolvedAssociation {
    }
}
