// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler;

import com.legend.model.DatabaseDefinition;

import java.util.Optional;

/**
 * THE store lookups every reader of store facts shares &mdash; the model
 * index answers them ({@code ModelBuilder}, the normalizer's view of the
 * model) and the compile context relays them ({@link ModelContext}). All
 * three are INCLUDE-CLOSURE aware: an including database resolves the
 * included database's tables and views, own first.
 */
public interface StoreLookups {

    /** The full store definition of {@code dbFqn}. */
    Optional<DatabaseDefinition> findDatabase(@com.legend.base.Nullable String dbFqn);

    /** The TABLE {@code name} ({@code T} or {@code SCHEMA.T}) reached from
     *  {@code dbFqn}, with its declared columns. */
    Optional<DatabaseDefinition.TableDefinition> findTableDefinition(String dbFqn, String name);

    /** The TABLE {@code name} declared in {@code dbFqn} ITSELF (its
     *  includes not consulted) — which database OWNS a table. */
    Optional<DatabaseDefinition.TableDefinition> findOwnTableDefinition(String dbFqn, String name);

    /** The VIEW {@code name} ({@code V} or {@code SCHEMA.V}) reached from {@code dbFqn}. */
    Optional<DatabaseDefinition.ViewDefinition> findView(String dbFqn, String name);

    /** Whether an ingest makes the table {@code name} ({@code T} or {@code SCHEMA.T}) as a read of {@code dbFqn} finds
     *  it: {@code dbFqn}'s own dataset where it is an ingest, else the first of the stores it includes, in their order,
     *  that has a table by the name. Asked of what the ingests declare ({@code ingestOf}, by name), so it is answered
     *  the same before an ingest's database is made as after, and for a dataset that has no table in it. */
    default boolean ingestMakes(String dbFqn, String name,
            java.util.function.Function<String, Optional<com.legend.model.IngestDefinition>> ingestOf) {
        return ingestMakes(dbFqn, name, ingestOf, new java.util.HashSet<>()) == Boolean.TRUE;
    }

    /** {@link #ingestMakes}: null where {@code dbFqn} has no table by the name, its own or an included store's. */
    private @com.legend.base.Nullable Boolean ingestMakes(String dbFqn, String name,
            java.util.function.Function<String, Optional<com.legend.model.IngestDefinition>> ingestOf,
            java.util.Set<String> seen) {
        if (!seen.add(dbFqn)) {
            return null;
        }
        com.legend.model.IngestDefinition ingest = ingestOf.apply(dbFqn).orElse(null);
        if (ingest != null) {
            return ingest.makes(name) ? Boolean.TRUE : null;
        }
        if (findOwnTableDefinition(dbFqn, name).isPresent()) {
            return Boolean.FALSE;
        }
        for (String included : findDatabase(dbFqn).map(DatabaseDefinition::includes).orElse(java.util.List.of())) {
            Boolean made = ingestMakes(included, name, ingestOf, seen);
            if (made != null) {
                return made;
            }
        }
        return null;
    }
}
