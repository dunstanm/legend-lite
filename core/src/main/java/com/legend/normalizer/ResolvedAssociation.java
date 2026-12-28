// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.base.Nullable;
import com.legend.model.AssociationPropertyMapping;
import com.legend.model.MappingDefinition;
import com.legend.compiler.spec.BodyBuilder;
import com.legend.compiler.spec.RowView;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.protocol.spec.ValueSpecification;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the load step resolved of one association mapping. Its function is written from this, and looks nothing
 * of it up again.
 */
sealed interface ResolvedAssociation {

    /**
     * A Relational association mapping's predicate. {@code line}: the line it is made of; null where every line is
     * its source set's own. {@code anchors}: the two ends' tables for that line, one of an end that has none of its
     * own taken from the join; null where the line is no join of one hop, or an end has none. {@code landed}: the
     * line's one hop between them, which the predicate reads; null where it reads none. {@code tableless}: where an
     * end has no table of its own, the class the reason for withholding the predicate names.
     */
    record Predicate(@Nullable AssociationPropertyMapping line,
            @Nullable Found<AssociationSynthesis.EndAnchors> anchors,
            @Nullable Found<AssociationSynthesis.Landed> landed, @Nullable String tableless)
            implements ResolvedAssociation {
    }

    /**
     * A cross-store association mapping. {@code first}: for each of its lines, whether it maps the association's
     * first property; it maps the second otherwise. {@code between}: the sets its lines go between, one of each end.
     * {@code a}, {@code b}: the first and the second property's ends.
     * {@code conditions}: each line's condition over the two ends' rows; null where a condition is written over the
     * ends' classes instead, an end having no rows of its own or a line that is no column.
     */
    record Cross(boolean[] first, List<MappingDefinition.AssociationBinding.Ends> between, Found<ResolvedEnd> a,
            Found<ResolvedEnd> b, @Nullable Found<List<Condition>> conditions) implements ResolvedAssociation {
    }

    /** A model join. {@code a}, {@code b}: the association's two ends. {@code read}: its condition, where both ends
     *  are found. */
    record Joined(Found<ResolvedEnd> a, Found<ResolvedEnd> b, Found<Reading> read) implements ResolvedAssociation {
    }

    /** A model join's condition over the two ends' rows. {@code hops}: the ends of other associations it reads
     *  through, in order, up to the first that is not found. */
    record Reading(List<Found<Nested>> hops, Found<Condition> condition) {
    }

    /** An end a model join reads through: the one {@code property} leads to from the first end ({@code fromFirst})
     *  or from the second, by that association's own model join in the mapping. */
    record Nested(boolean fromFirst, String property, ResolvedEnd.OfRows end, Found<Condition> condition) {
    }

    /** A condition over two rows as it was written: the variable it names each row by, and what it reads of it. */
    record Condition(ValueSpecification written, String first, RelationReads ofFirst, String second,
            RelationReads ofSecond) {

        TypedSpec over(BodyBuilder b, TypedSpec firstRow, TypedSpec secondRow) {
            return b.written(written, views(b, firstRow, secondRow));
        }

        /** {@link #over} of a model join's own condition, which its compile check asks of ({@link
         *  BodyBuilder#condition}). */
        TypedSpec checkedOver(BodyBuilder b, TypedSpec firstRow, TypedSpec secondRow) {
            return b.condition(written, views(b, firstRow, secondRow));
        }

        private Map<String, RowView> views(BodyBuilder b, TypedSpec firstRow, TypedSpec secondRow) {
            Map<String, RowView> views = new LinkedHashMap<>();
            views.put(first, ofFirst.over(b, firstRow));
            views.put(second, ofSecond.over(b, secondRow));
            return views;
        }
    }
}
