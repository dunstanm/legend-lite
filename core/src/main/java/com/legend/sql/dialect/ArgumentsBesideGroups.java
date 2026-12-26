// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlAgg;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;

import java.util.List;

/**
 * A FUNCTION'S ARGUMENT BESIDE A GROUP, in a macro's text on DuckDB: as DuckDB makes a macro it reads a parameter as a
 * column, which a select that groups refuses outside its aggregates and its keys ("must appear in the GROUP BY clause"). A
 * query of its own there, {@code (SELECT n)}, is one value to the group.
 */
final class ArgumentsBesideGroups extends SqlRewriter {

    /** Each parameter of an expression as a query of its own. */
    private static final class Asked extends SqlRewriter {
        SqlExpr in(SqlExpr e) {
            return rewriteExpr(e);
        }

        @Override
        protected SqlExpr expr(SqlExpr e) {
            return e instanceof SqlExpr.PlanParam ? new SqlExpr.ScalarSubquery(new SqlSelect(List.of(new SqlSelect.Projection(e, null,
                    null)), false, new SqlSource.Dual(), null, List.of(), null, null, List.of(), null, null, List.of())) : e;
        }
    }

    private static final Asked ASKED = new Asked();

    @Override
    protected SqlQuery select(SqlSelect s) {
        if (s.groupBy().isEmpty() && s.having() == null && s.projections().stream().noneMatch(p -> aggregates(p.expr()))) {
            return s;
        }
        List<SqlSelect.Projection> projections = s.projections().stream().map(p -> s.groupBy().contains(p.expr()) ? p
                : new SqlSelect.Projection(ASKED.in(p.expr()), p.alias(), p.out())).toList();
        List<SqlSelect.SortKey> keys = s.orderBy().stream().map(k -> s.groupBy().contains(k.expr()) ? k
                : new SqlSelect.SortKey(ASKED.in(k.expr()), k.ascending(), k.nullOrder(), k.outputName())).toList();
        return new SqlSelect(projections, s.distinct(), s.from(), s.where(), s.groupBy(),
                s.having() == null ? null : ASKED.in(s.having()), s.qualify(), keys, s.limit(), s.offset(), s.outputs());
    }

    private static boolean aggregates(SqlExpr e) {
        return e instanceof SqlAgg.Reducer || e.children().stream().anyMatch(ArgumentsBesideGroups::aggregates);
    }
}
