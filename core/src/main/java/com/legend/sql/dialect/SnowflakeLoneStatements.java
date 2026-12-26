// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.OutputCol;
import com.legend.sql.SqlAgg;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * WHICH OF SNOWFLAKE'S STATEMENTS GO ALONE (docs/designs/2026-12-26-query-from-anywhere.md): those that a session with
 * every setting another way answers as one of lite's does, so that a request need not set its session up first. They hold
 * the forms such a session was seen to read as this dialect writes them ({@link #FORMS},
 * {@code exec.DeployedAccessPointsSnowflakeTest}), and no two names that are one where a session tells no case apart,
 * which Snowflake refuses there as ambiguous.
 */
final class SnowflakeLoneStatements {

    /** The forms a view's text may hold, but those that this dialect writes otherwise there, since a session's settings
     *  decide them: a date and a date-time written in the statement, a day's text, now and today, and the Monday of a
     *  week. And beside them those of a grid's own aggregates and windows, and of a class's filters and joins. */
    static final KeptForms FORMS = AnsiSqlRenderer.READ_BY_A_STRANGER.and(
            Set.of(SqlAgg.Fn.MEDIAN, SqlAgg.Fn.QUANTILE_CONT, SqlAgg.Fn.STDDEV_SAMP, SqlAgg.Fn.STDDEV_POP,
                    SqlAgg.Fn.VAR_SAMP, SqlAgg.Fn.VAR_POP, SqlAgg.Fn.STRING_AGG, SqlAgg.Fn.CORR, SqlAgg.Fn.COVAR_SAMP,
                    SqlAgg.Fn.COVAR_POP, SqlAgg.Fn.ARG_MAX, SqlAgg.Fn.ARG_MIN, SqlAgg.Fn.ROW_NUMBER, SqlAgg.Fn.RANK,
                    SqlAgg.Fn.DENSE_RANK, SqlAgg.Fn.PERCENT_RANK, SqlAgg.Fn.CUME_DIST, SqlAgg.Fn.NTILE, SqlAgg.Fn.LAG,
                    SqlAgg.Fn.LEAD, SqlAgg.Fn.FIRST_VALUE, SqlAgg.Fn.LAST_VALUE),
            Set.of(SqlExpr.NullLit.class, SqlExpr.Group.class, SqlExpr.Exists.class, SqlExpr.WindowCall.class),
            Set.of("HUGEINT to HUGEINT", "Decimal to Decimal", "Decimal to DOUBLE"),
            Set.of("a Join LEFT", "a filter of groups", "a filter of a window", "a union of all rows", "an offset"))
            .less(Set.of(SqlFn.TODAY, SqlFn.NOW, SqlFn.MAKE_TIMESTAMP), Set.of(SqlExpr.DateLit.class, SqlExpr.TimestampLit.class),
                    Set.of("DATE to VARCHAR"), Set.of("DATE_TRUNC by WEEK"));

    /** Where a text beside a date is read as one, by the format its session has. */
    private static final Set<SqlFn> COMPARES = Set.of(SqlFn.EQUAL, SqlFn.NOT_EQUAL, SqlFn.NULL_SAFE_EQUAL,
            SqlFn.NULL_SAFE_NOT_EQUAL, SqlFn.LESS, SqlFn.LESS_EQUAL, SqlFn.GREATER, SqlFn.GREATER_EQUAL, SqlFn.IN,
            SqlFn.COALESCE);

    private SnowflakeLoneStatements() {
    }

    /** What keeps {@code written}, a query after {@code dialect}'s passes, from going alone, each in words: nothing where
     *  it goes. */
    static List<String> keptBy(SqlQuery written, Snowflake dialect) {
        List<String> out = new ArrayList<>(KeptForms.of(written).beyond(FORMS));
        for (OutputCol c : written.outputs()) {
            if (!(c.type() instanceof SqlType.Decimal)
                    && (!(c.type() instanceof SqlType.Scalar) || c.type() == SqlType.Scalar.JSON)) {
                out.add("a document answered, " + c.name());
            }
        }
        new SqlRewriter() {
            private final Map<String, String> sources = new HashMap<>();

            @Override
            protected SqlQuery select(SqlSelect s) {
                Map<String, String> labels = new HashMap<>();
                s.outputs().forEach(c -> apart(labels, c.name()));
                return s;
            }

            @Override
            protected SqlSource source(SqlSource s) {
                if (s instanceof SqlSource.Table t) {
                    if (t.call()) {
                        out.add("a table that a function makes");
                    }
                    inCapitals(dialect.tableName(t.name(), t.quoting()));
                }
                if (s instanceof SqlSource.Values v) {
                    Map<String, String> columns = new HashMap<>();
                    v.outputs().forEach(c -> apart(columns, c.name()));
                }
                if (!(s instanceof SqlSource.Join) && !(s instanceof SqlSource.Dual)) {
                    apart(sources, s.alias());
                }
                return s;
            }

            @Override
            protected SqlExpr expr(SqlExpr e) {
                if (AnsiSqlRenderer.inASessionsZone(e)) {
                    out.add("an instant");
                }
                switch (e) {
                    case SqlExpr.PlanParam p -> out.add("a value handed to it");
                    case SqlExpr.Column c when c.origin() == OutputCol.Origin.PHYSICAL
                            || c.origin() == OutputCol.Origin.PHYSICAL_QUOTED -> inCapitals(dialect.columnName(c));
                    case SqlExpr.Call c when COMPARES.contains(c.fn()) || c.fn() == SqlFn.DECIMAL_TO_TEXT -> {
                        if (c.args().stream().anyMatch(a -> a.type() instanceof TypeFact.Unknown)) {
                            out.add("a value of no known type");
                        }
                        if (c.args().stream().anyMatch(a -> is(a, SqlType.Scalar.VARCHAR))
                                && c.args().stream().anyMatch(a -> is(a, SqlType.Scalar.DATE) || is(a, SqlType.Scalar.TIMESTAMP))) {
                            out.add("a text beside a date");
                        }
                    }
                    default -> { }
                }
                return e;
            }

            private void inCapitals(String name) {
                if (!name.equals(name.toUpperCase(Locale.ROOT))) {
                    out.add("the name " + name + ", which a session may read in capitals");
                }
            }

            private void apart(Map<String, String> names, String name) {
                String other = names.putIfAbsent(name.toUpperCase(Locale.ROOT), name);
                if (other != null && !other.equals(name)) {
                    out.add("the names " + other + " and " + name + ", which a session may read as one");
                }
            }
        }.rewrite(written);
        return out;
    }

    private static boolean is(SqlExpr e, SqlType type) {
        return e.type() instanceof TypeFact.Typed t && t.type() == type;
    }
}
