// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;

import java.util.List;
import java.util.stream.Stream;

/**
 * THE VALUES THAT A STATEMENT TAKES, EACH ONCE, AND THE NAME ITS TEXT HAS FOR EACH (docs/designs/
 * 2026-12-26-query-from-anywhere.md): what a {@link SqlWriter} writes at each place of one, where the statement's first text
 * has a {@code ?}. A render with it is the same render, of the same query.
 */
final class NamedValues {

    /** How a dialect names them. */
    interface Naming {
        /** Whether a value that is bound so can be handed over by a name. */
        boolean takes(RenderedStatement.Binding binding);

        /** Writes a place of the value numbered {@code n}, from 0, which is bound as {@code binding} says. */
        void value(SqlWriter w, int n, RenderedStatement.Binding binding);

        /** Writes the place of a key's text in a copy of a per-key region: the copy's own among those of every key, which are
         *  the value numbered {@code n}. */
        void key(SqlWriter w, int n);

        /** Writes the statement that takes {@code values}: {@code query}, and what stands about it. */
        void statement(SqlWriter w, List<RenderedStatement.Binding> values, SqlWriter.Piece query);
    }

    private final Naming naming;
    /** In the order they are named: the keys' last, since nothing reads them where there is no key, and they can be left out. */
    private final List<RenderedStatement.Bind> values;

    private NamedValues(Naming naming, List<RenderedStatement.Bind> values) {
        this.naming = naming;
        this.values = values;
    }

    /** Those of {@code binds}; null where it takes none, or one that {@code naming} cannot name. */
    static @Nullable NamedValues of(List<RenderedStatement.Bind> binds, Naming naming) {
        List<RenderedStatement.Bind> values = Stream.concat(binds.stream().filter(b -> !keys(b)), binds.stream().filter(NamedValues::keys))
                .distinct().toList();
        return values.isEmpty() || values.stream().anyMatch(v -> !naming.takes(v.binding())) ? null : new NamedValues(naming, values);
    }

    private static boolean keys(RenderedStatement.Bind bind) {
        return bind.binding() instanceof RenderedStatement.Binding.Key;
    }

    /** Writes a place of {@code bind}'s value. */
    void write(SqlWriter w, RenderedStatement.Bind bind) {
        int n = values.indexOf(bind);
        if (n < 0) {
            throw new IllegalStateException("a statement rendered again takes a value that it did not take: " + bind);
        }
        if (keys(bind)) {
            naming.key(w, n);
        } else {
            naming.value(w, n, bind.binding());
        }
    }

    /** {@code query} written into {@code w}, a writer with these names, as the statement that takes them. */
    RenderedStatement.Named statement(SqlWriter w, SqlWriter.Piece query) {
        naming.statement(w, values.stream().map(RenderedStatement.Bind::binding).toList(), query);
        RenderedStatement written = w.statement();
        return new RenderedStatement.Named(written.sql(), values.stream().<RenderedStatement.Named.Value>map(v ->
                v.binding() instanceof RenderedStatement.Binding.Key key ? new RenderedStatement.Named.Value.Keys(key.cell())
                        : new RenderedStatement.Named.Value.Parameter(v.parameter())).toList(), written.regions());
    }
}
