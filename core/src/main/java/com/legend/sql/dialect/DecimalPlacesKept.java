// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.DeclaredKind;
import com.legend.sql.OutputCol;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlType;
import com.legend.sql.SqlUnion;
import com.legend.sql.SqlWith;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/**
 * A DECIMAL KEEPS ITS PLACES BESIDE ONE OF MORE WHOLE DIGITS, on DuckDB. Where one column holds two decimals (a CASE, a
 * COALESCE, the greater or the lesser of two, a list, a union) DuckDB finds one type for both, and where that needs more than
 * 38 digits it gives up places and says nothing. A total is always so: the sum of a DECIMAL(10,2) is a DECIMAL(38,2), beside
 * which 2.2525 is 2.25. So the one of more whole digits is read with the places of both:
 *
 * <pre>
 *   CASE WHEN t.k = 'a' THEN 1.5004 ELSE CAST(SUM(t.x) AS DECIMAL(38, 4)) END
 * </pre>
 *
 * A value too large for that is DuckDB's own refusal.
 */
final class DecimalPlacesKept extends SqlRewriter {

    /** The most digits of a decimal, and the places of one whose digits are not said, as one that a run hands over. */
    private static final int DIGITS = 38;
    private static final int UNSAID = 18;

    @Override
    protected SqlExpr expr(SqlExpr e) {
        return switch (e) {
            case SqlExpr.Case c -> {
                List<SqlExpr> values = new ArrayList<>(c.whens().stream().map(SqlExpr.Case.When::then).toList());
                if (c.otherwise() != null) {
                    values.add(c.otherwise());
                }
                List<SqlExpr> kept = kept(values);
                yield kept == values ? c : new SqlExpr.Case(IntStream.range(0, c.whens().size()).mapToObj(i ->
                        new SqlExpr.Case.When(c.whens().get(i).condition(), kept.get(i))).toList(),
                        c.otherwise() == null ? null : kept.getLast(), c.reason());
            }
            case SqlExpr.Call c when c.fn() == SqlFn.COALESCE || c.fn() == SqlFn.GREATEST || c.fn() == SqlFn.LEAST -> {
                List<SqlExpr> kept = kept(c.args());
                yield kept == c.args() ? c : new SqlExpr.Call(c.fn(), kept);
            }
            case SqlExpr.ArrayLit a -> {
                List<SqlExpr> kept = kept(a.elements());
                yield kept == a.elements() ? a : new SqlExpr.ArrayLit(kept);
            }
            default -> e;
        };
    }

    /** Values of which one column holds any. */
    private static List<SqlExpr> kept(List<SqlExpr> values) {
        int places = values.stream().mapToInt(v -> v.type() instanceof TypeFact.Typed t ? places(t.type())
                : isHanded(v) ? UNSAID : 0).max().orElse(0);
        return mapList(values, v -> with(places, v));
    }

    @Override
    protected SqlQuery union(SqlUnion u) {
        List<List<OutputCol>> each = new ArrayList<>();
        columns(u, each);
        int width = each.get(0).size();
        if (each.stream().anyMatch(columns -> columns.size() != width)) {
            return u;   // DuckDB's own refusal
        }
        int[] places = IntStream.range(0, width).map(i -> each.stream().mapToInt(columns -> places(columns.get(i).type())).max()
                .orElse(0)).toArray();
        List<SqlQuery> branches = mapList(u.branches(), b -> with(places, b));
        return branches == u.branches() ? u : new SqlUnion(branches, u.all(), u.outputs());
    }

    /** The columns of each select that {@code q} puts together. */
    private static void columns(SqlQuery q, List<List<OutputCol>> into) {
        switch (q) {
            case SqlSelect s -> into.add(s.outputs());
            case SqlUnion u -> u.branches().forEach(b -> columns(b, into));
            case SqlWith w -> columns(w.body(), into);
        }
    }

    /** {@code q}, each of its columns beside others of so many {@code places}. */
    private static SqlQuery with(int[] places, SqlQuery q) {
        return switch (q) {
            case SqlSelect s -> {
                List<OutputCol> its = s.outputs();
                if (IntStream.range(0, its.size()).noneMatch(i -> cut(places[i], its.get(i).type()))) {
                    yield s;
                }
                SqlSelect spelled = s.withProjections(Stars.spelled(s));
                yield spelled.withColumnsAs(IntStream.range(0, its.size()).mapToObj(i -> new SqlSelect.Projection(
                        with(places[i], spelled.projections().get(i).expr()), its.get(i).name(), its.get(i))).toList());
            }
            case SqlUnion u -> {
                List<SqlQuery> branches = mapList(u.branches(), b -> with(places, b));
                yield branches == u.branches() ? u : new SqlUnion(branches, u.all(), u.outputs());
            }
            case SqlWith w -> {
                SqlQuery body = with(places, w.body());
                yield body == w.body() ? w : w.with(w.ctes(), body);
            }
        };
    }

    /** {@code e} beside others of so many {@code places}. */
    private static SqlExpr with(int places, SqlExpr e) {
        return e.type() instanceof TypeFact.Typed t && cut(places, t.type())
                ? new SqlExpr.Cast(e, new SqlType.Decimal(DIGITS, places), SqlExpr.Reason.DIALECT) : e;
    }

    /** Whether a value of {@code type} has too many whole digits to leave others beside it their {@code places}. */
    private static boolean cut(int places, SqlType type) {
        return type instanceof SqlType.Decimal d && d.precision() - d.scale() + places > DIGITS;
    }

    private static int places(SqlType type) {
        return type instanceof SqlType.Decimal d ? d.scale() : 0;
    }

    /** Whether {@code e} is a number that the run hands over, or is worked out from one. */
    private static boolean isHanded(SqlExpr e) {
        return e instanceof SqlExpr.PlanParam p ? p.declared() == DeclaredKind.DECIMAL || p.declared() == DeclaredKind.NUMBER
                || p.declared() == DeclaredKind.FLOAT : e.children().stream().anyMatch(DecimalPlacesKept::isHanded);
    }
}
