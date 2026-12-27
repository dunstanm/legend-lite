// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.resolver;

import com.legend.base.Nullable;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedNewInstance;
import com.legend.compiler.spec.typed.TypedSpec;
import java.util.List;
import java.util.Map;

/**
 * What holds in tables the objects of a source class that a line leads to. Which of its properties they have is told by
 * the lines of the rows that hold them, which need not be those of the class's root set: a property leads to the set its
 * own line names, and to an object that is a part of its owner's row, which has no set.
 */
sealed interface SourceRows {

    /** Whether one of the objects may have a value for {@code property}: not where none of their rows has a line for
     *  it. */
    boolean give(String property);

    /** What holds the objects that {@code property} of these leads to. */
    SourceRows behind(String property, ClassSources sources, AssociationJoins joins);

    /** Whether the rows a step reaches have what the objects do for {@code property}: not where only their owners' rows
     *  hold it. */
    default boolean reach(String property) {
        return true;
    }

    /** Not told: whether an object has a property is found where it is read, which refuses one its row has no line
     *  for. */
    static final SourceRows NOT_TOLD = new NotTold();

    record NotTold() implements SourceRows {
        @Override public boolean give(String property) {
            return true;
        }

        @Override public SourceRows behind(String property, ClassSources sources, AssociationJoins joins) {
            return this;
        }
    }

    /** The rows of one source. */
    record One(ClassSource rows) implements SourceRows {
        @Override public boolean give(String property) {
            return rows.bindings().containsKey(property);
        }

        @Override public SourceRows behind(String property, ClassSources sources, AssociationJoins joins) {
            TypedSpec line = rows.bindings().get(property);
            TypedNewInstance held = Substitution.embeddedPartialOf(line);
            if (line == null || held == null) {
                return of(line == null ? joins.targetOf(rows, property) : sources.sourceAt(rows, List.of(property)));
            }
            SourceRows part = new One(rows.withLines(held.classFqn(), held.properties()));
            TypedNativeCall otherwise = Substitution.otherwiseOf(line);
            return otherwise == null ? part : new InPart(part, of(sources.sourceAt(rows.withLines(rows.classFqn(),
                    Map.of(property, otherwise.args().get(1))), List.of(property))));
        }

        private static SourceRows of(@Nullable ClassSource rows) {
            return rows == null ? NOT_TOLD : new One(rows);
        }
    }

    /** Objects each held in {@code part} by its owner's row, and for what that has no line for by a row of its own. */
    record InPart(SourceRows part, SourceRows own) implements SourceRows {
        @Override public boolean give(String property) {
            return part.give(property) || own.give(property);
        }

        @Override public SourceRows behind(String property, ClassSources sources, AssociationJoins joins) {
            return (part.give(property) ? part : own).behind(property, sources, joins);
        }

        @Override public boolean reach(String property) {
            return own.give(property) || !part.give(property);
        }
    }

    /** The objects of {@code lists} put together. */
    record Together(List<SourceRows> lists) implements SourceRows {
        @Override public boolean give(String property) {
            return lists.stream().anyMatch(l -> l.give(property));
        }

        @Override public SourceRows behind(String property, ClassSources sources, AssociationJoins joins) {
            return new Together(lists.stream().map(l -> l.behind(property, sources, joins)).toList());
        }

        @Override public boolean reach(String property) {
            return lists.stream().allMatch(l -> l.reach(property));
        }
    }
}
