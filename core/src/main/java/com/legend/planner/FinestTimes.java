// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.sql.OutputCol;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.SqlUnion;
import com.legend.sql.SqlWith;

import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Which of a statement's columns hold times read from a column kept to the nanosecond, so that a view keeps them so too.
 *  A database that keeps some times finer than others keeps those in fewer years, and a time's type does not say which it
 *  is: {@link SqlType} has one. */
final class FinestTimes extends SqlRewriter {

    /** Such columns, by the table, the alias or the query they are of. */
    private final Map<String, Set<String>> tables;
    private final Map<String, Set<String>> aliases = new HashMap<>();
    private final Map<SqlQuery, Set<String>> queries = new IdentityHashMap<>();

    private FinestTimes(Map<String, Set<String>> tables) {
        this.tables = new HashMap<>(tables);
    }

    /** Those of {@code rows}, by the names it answers them under; {@code tables}: those of each table it reads. */
    static Set<String> of(SqlQuery rows, Map<String, Set<String>> tables) {
        FinestTimes walk = new FinestTimes(tables);
        return walk.those(walk.rewrite(rows));
    }

    /** Those of {@code table}. */
    static Set<String> of(SqlDdl.CreateTable table) {
        return table.columns().stream().filter(c -> WrittenTimes.kind(c) == SqlDdl.ColumnType.Kind.TIMESTAMP_NS).map(
                SqlDdl.Column::name).collect(Collectors.toSet());
    }

    private Set<String> those(SqlQuery q) {
        return queries.getOrDefault(q, Set.of());
    }

    @Override
    protected SqlWith.Cte cte(SqlWith.Cte c) {
        tables.put(c.name(), those(c.query()));
        return c;
    }

    @Override
    protected SqlSource source(SqlSource s) {
        Set<String> its = switch (s) {
            case SqlSource.Table t -> tables.getOrDefault(t.name(), Set.of());
            case SqlSource.Cte c -> tables.getOrDefault(c.name(), Set.of());
            case SqlSource.Subselect sub -> those(sub.inner());
            case SqlSource.Unpivot up -> those(up.rows());
            case SqlSource.Pivot p -> p.outputs().stream().filter(o -> under(p.source()).contains(o.name())).map(
                    OutputCol::name).collect(Collectors.toSet());
            // its two sides have aliases of their own, and the rest read no column a load keeps
            case SqlSource.Join j -> Set.of();
            case SqlSource.Dual d -> Set.of();
            case SqlSource.Held h -> Set.of();
            case SqlSource.SourceUrl u -> Set.of();
            case SqlSource.RawSql r -> Set.of();
            case SqlSource.GridReport g -> Set.of();
            case SqlSource.Catalog c -> Set.of();
            case SqlSource.ListElements le -> Set.of();
            case SqlSource.Values v -> Set.of();
        };
        if (!its.isEmpty()) {
            aliases.computeIfAbsent(s.alias(), a -> new HashSet<>()).addAll(its);
        }
        return s;
    }

    /** Those of every table in {@code from}. */
    private Set<String> under(SqlSource from) {
        return from instanceof SqlSource.Join j ? both(under(j.left()), under(j.right())) : from instanceof SqlSource.Dual
                ? Set.of() : aliases.getOrDefault(from.alias(), Set.of());
    }

    /** Those a star gives: of {@code table}, or of every table in {@code from} where it names none. */
    private Set<String> starred(@Nullable String table, SqlSource from) {
        return table == null ? under(from) : aliases.getOrDefault(table, Set.of());
    }

    private static Set<String> both(Set<String> a, Set<String> b) {
        Set<String> all = new HashSet<>(a);
        all.addAll(b);
        return all;
    }

    @Override
    protected SqlQuery select(SqlSelect s) {
        Set<String> its = new HashSet<>();
        if (s.projections().isEmpty()) {
            its.addAll(under(s.from()));
        }
        for (SqlSelect.Projection p : s.projections()) {
            if (p.expr() instanceof SqlExpr.Star all) {
                its.addAll(starred(all.table(), s.from()));
            } else if (p.expr() instanceof SqlExpr.StarExcept most) {
                its.addAll(starred(most.table(), s.from()));
            } else if (p.out() != null && p.out().type() == SqlType.Scalar.TIMESTAMP && new Reads().finest(p.expr())) {
                its.add(p.out().name());
            }
        }
        queries.put(s, its);
        return s;
    }

    @Override
    protected SqlQuery union(SqlUnion u) {
        queries.put(u, u.branches().stream().flatMap(b -> IntStream.range(0, u.outputs().size()).filter(i -> those(b).contains(
                b.outputs().get(i).name())).mapToObj(i -> u.outputs().get(i).name())).collect(Collectors.toSet()));
        return u;
    }

    @Override
    protected SqlQuery with(SqlWith w) {
        queries.put(w, those(w.body()));
        return w;
    }

    /** Whether an expression reads one of those columns. */
    private final class Reads extends SqlRewriter {

        private final Set<SqlExpr.Column> found = new HashSet<>();

        boolean finest(SqlExpr e) {
            rewriteExpr(e);
            return !found.isEmpty();
        }

        @Override
        protected SqlExpr expr(SqlExpr e) {
            if (e instanceof SqlExpr.Column c && c.table() != null && aliases.getOrDefault(c.table(), Set.of()).contains(
                    c.name())) {
                found.add(c);
            }
            return e;
        }
    }
}
