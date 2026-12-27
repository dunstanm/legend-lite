// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import com.legend.sql.SqlExpr;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlUnion;
import com.legend.sql.SqlWith;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * THE COLUMNS OF A UNION'S SELECTS. A union puts columns together by their place, and a star gives a stored table's columns
 * in the table's own order, with any that the model does not say. So a select of a union whose star reads a stored table
 * says its columns:
 *
 * <pre>
 *   SELECT t0.ID AS ID, t0.QTY AS QTY FROM TRADE AS t0 UNION ALL SELECT ...
 * </pre>
 */
final class UnionColumns {

    private UnionColumns() {
    }

    /** {@code s}, one of the selects of a union, its columns said. {@code said}: the common table expressions whose star
     *  gives the columns that the statement says. */
    static SqlSelect said(SqlSelect s, Set<String> said) {
        if (!ofATable(s, said)) {
            return s;
        }
        List<SqlSelect.Projection> columns = new ArrayList<>();
        for (SqlSelect.Projection p : s.projections().isEmpty()
                ? List.of(new SqlSelect.Projection(new SqlExpr.Star(null), null, null)) : s.projections()) {
            boolean known = switch (p.expr()) {
                case SqlExpr.Star star -> SqlSelect.starred(s.from(), star.table(), List.of(), false, columns);
                case SqlExpr.StarExcept star -> SqlSelect.starred(s.from(), star.table(), star.except(), false, columns);
                default -> columns.add(p);
            };
            if (!known) {
                return s;   // a source beside the table whose columns only the database knows
            }
        }
        return s.withProjections(columns);
    }

    /** Whether the columns of {@code q} are a stored table's as the table has them: a star of it reads one. */
    static boolean ofATable(SqlQuery q, Set<String> said) {
        return switch (q) {
            case SqlSelect s -> (s.projections().isEmpty() || s.projections().stream().anyMatch(p ->
                    p.expr() instanceof SqlExpr.Star || p.expr() instanceof SqlExpr.StarExcept)) && ofATable(s.from(), said);
            case SqlUnion u -> false;   // each of its selects says its own
            case SqlWith w -> {
                Set<String> scope = new HashSet<>(said);
                for (SqlWith.Cte c : w.ctes()) {
                    if (!ofATable(c.query(), scope)) {
                        scope.add(c.name());
                    }
                }
                yield ofATable(w.body(), scope);
            }
        };
    }

    private static boolean ofATable(SqlSource from, Set<String> said) {
        return switch (from) {
            case SqlSource.Table t -> true;
            case SqlSource.Cte c -> !said.contains(c.name());
            case SqlSource.Join j -> ofATable(j.left(), said) || ofATable(j.right(), said);
            case SqlSource.Subselect sub -> ofATable(sub.inner(), said);
            case SqlSource.Held h -> false;
            case SqlSource.Values v -> false;
            case SqlSource.ListElements le -> false;
            case SqlSource.Pivot p -> false;
            case SqlSource.Unpivot up -> false;
            case SqlSource.SourceUrl u -> false;
            case SqlSource.RawSql r -> false;
            case SqlSource.GridReport g -> false;
            case SqlSource.Catalog c -> false;
            case SqlSource.Dual d -> false;
        };
    }
}
