// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * WHETHER A QUERY READS A ROW AROUND IT: a column of a source it does not hold itself. An alias is in reach where SQL
 * has it: in the select that names it and in what that select's expressions read, never in a derived table beside it,
 * unless a lateral join puts it there.
 */
public final class OuterReads {

    private OuterReads() {
    }

    public static boolean in(SqlQuery q) {
        return query(q, Set.of());
    }

    /** {@code own}: the query's own sources in reach of {@code q}. */
    private static boolean query(SqlQuery q, Set<String> own) {
        return switch (q) {
            case SqlUnion u -> u.branches().stream().anyMatch(b -> query(b, own));
            case SqlWith w -> w.ctes().stream().anyMatch(c -> query(c.query(), own)) || query(w.body(), own);
            case SqlSelect s -> {
                Set<String> here = with(own, aliases(s.from()));
                yield source(s.from(), own)
                        || s.projections().stream().anyMatch(p -> expr(p.expr(), here))
                        || s.where() != null && expr(s.where(), here)
                        || any(s.groupBy(), here)
                        || s.having() != null && expr(s.having(), here)
                        || s.qualify() != null && expr(s.qualify(), here)
                        || s.orderBy().stream().anyMatch(k -> expr(k.expr(), here));
            }
        };
    }

    private static boolean source(SqlSource s, Set<String> own) {
        return switch (s) {
            case SqlSource.Dual d -> false;
            case SqlSource.Table t -> false;
            case SqlSource.Cte c -> false;
            case SqlSource.Held h -> false;
            case SqlSource.SourceUrl u -> false;
            case SqlSource.RawSql r -> false;
            case SqlSource.Catalog c -> false;
            case SqlSource.Subselect sub -> query(sub.inner(), own);
            case SqlSource.Unpivot u -> query(u.rows(), own);
            case SqlSource.GridReport g -> query(g.grid(), own);
            case SqlSource.ListElements l -> expr(l.list(), own);
            case SqlSource.Values v -> v.rows().stream().anyMatch(row -> any(row, own));
            case SqlSource.Pivot p -> {
                Set<String> here = with(own, aliases(p.source()));
                yield source(p.source(), own) || any(p.on(), here) || any(p.in(), here) || any(p.named(), here)
                        || p.usings().stream().anyMatch(u -> expr(u.agg(), here));
            }
            case SqlSource.Join j -> {
                boolean lateral = j.kind() == SqlSource.Join.Kind.CROSS_LATERAL
                        || j.kind() == SqlSource.Join.Kind.LEFT_LATERAL;
                yield source(j.left(), own)
                        || source(j.right(), lateral ? with(own, aliases(j.left())) : own)
                        || j.on() != null && expr(j.on(), with(own, aliases(j)));
            }
        };
    }

    private static boolean expr(SqlExpr e, Set<String> own) {
        return switch (e) {
            case SqlExpr.Column c -> c.table() != null && !own.contains(c.table());
            case SqlExpr.Star s -> s.table() != null && !own.contains(s.table());
            case SqlExpr.StarExcept s -> s.table() != null && !own.contains(s.table());
            case SqlExpr.Lambda l -> expr(l.body(), with(own, l.params()));
            case SqlExpr.ScalarSubquery q -> query(q.subquery(), own);
            case SqlExpr.Exists q -> query(q.subquery(), own);
            case SqlExpr.InSubquery q -> expr(q.value(), own) || query(q.subquery(), own);
            case SqlExpr.Quantified q -> expr(q.value(), own) || query(q.subquery(), own);
            case SqlExpr.WindowCall w -> any(w.fn().args(), own) || any(w.children(), own);
            default -> any(e.children(), own);
        };
    }

    private static boolean any(List<SqlExpr> es, Set<String> own) {
        return es.stream().anyMatch(e -> expr(e, own));
    }

    private static Set<String> aliases(SqlSource s) {
        return switch (s) {
            case SqlSource.Dual d -> Set.of();
            case SqlSource.Join j -> with(aliases(j.left()), aliases(j.right()));
            default -> Set.of(s.alias());
        };
    }

    private static Set<String> with(Set<String> own, Collection<String> more) {
        Set<String> both = new HashSet<>(own);
        both.addAll(more);
        return both;
    }
}
