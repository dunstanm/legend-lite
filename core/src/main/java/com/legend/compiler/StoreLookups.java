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

    /** The database that declares the TABLE {@code name}, as a read of {@code dbFqn} finds it: its own table first, then
     *  its includes' in their order; empty where none does. */
    default Optional<String> findTableOwner(String dbFqn, String name) {
        return Optional.ofNullable(tableOwner(dbFqn, name, new java.util.HashSet<>()));
    }

    private @com.legend.base.Nullable String tableOwner(String dbFqn, String name, java.util.Set<String> seen) {
        if (!seen.add(dbFqn)) {
            return null;
        }
        if (findOwnTableDefinition(dbFqn, name).isPresent()) {
            return dbFqn;
        }
        for (String included : findDatabase(dbFqn).map(DatabaseDefinition::includes).orElse(java.util.List.of())) {
            String owner = tableOwner(included, name, seen);
            if (owner != null) {
                return owner;
            }
        }
        return null;
    }
}
