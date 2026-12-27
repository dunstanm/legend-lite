// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.OuterReads;
import com.legend.sql.OutputCol;
import com.legend.sql.SqlAgg;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * A median, mode or quantile over a WHOLE partition, for a database whose ordered-set aggregates are not window functions
 * (Postgres: percentile_cont / mode take no OVER clause). Over a window with no order and no frame the value is the aggregate
 * of the partition's rows, so the partitions of a fresh copy of the select's source, under the select's own filter, are
 * grouped once and joined to its rows:
 *
 * <pre>
 *   SELECT t.id, p.v0 FROM t LEFT JOIN (SELECT c.k AS k0, percentile_cont(0.5) ... AS v0 FROM t AS c GROUP BY c.k) AS p
 *     ON t.k IS NOT DISTINCT FROM p.k0
 * </pre>
 *
 * With no keys there is one partition, which a subquery answers once. Any other window (ordered, framed), one that reads a
 * row around the select, or a select over a join, is left as it is: the dialect refuses it by name.
 */
final class WholePartitionOrderedSets extends SqlRewriter {

    private static final Set<SqlAgg.Fn> ORDERED_SETS =
            Set.of(SqlAgg.Fn.MEDIAN, SqlAgg.Fn.MODE, SqlAgg.Fn.QUANTILE_CONT, SqlAgg.Fn.QUANTILE_DISC);

    private final UnaryOperator<SqlExpr> compared;

    /** {@code compared}: a key as this database compares two that may both be missing in a join, at no more than it must. */
    WholePartitionOrderedSets(UnaryOperator<SqlExpr> compared) {
        this.compared = compared;
    }

    /** The partitions of one list of keys: the join's name, and the column that holds each ordered set. */
    private record Partitions(String alias, Map<SqlAgg.Reducer, String> values) {
    }

    @Override
    protected SqlQuery select(SqlSelect s) {
        if (!s.groupBy().isEmpty() || s.from() instanceof SqlSource.Join
                || CarrierStrategies.copyWithAlias(s.from(), "copy") == null) {
            return s;
        }
        String from = s.from().alias();
        Map<List<SqlExpr>, Partitions> found = new LinkedHashMap<>();
        LookupsAsJoins.Each read = new LookupsAsJoins.Each(e -> {
            if (!(e instanceof SqlExpr.WindowCall w && w.fn() instanceof SqlAgg.Reducer r && ORDERED_SETS.contains(r.fn()))
                    || !w.orderBy().isEmpty() || w.frame() != null || !OuterReads.of(e).stream().allMatch(from::equals)) {
                return e;
            }
            Partitions its = found.computeIfAbsent(w.partitionBy(), k -> new Partitions(from + "_p" + found.size(),
                    new LinkedHashMap<>()));
            String value = its.values().computeIfAbsent(r, x -> "v" + its.values().size());
            return w.partitionBy().isEmpty() ? new SqlExpr.ScalarSubquery(groups(s, its.alias(), List.of(), Map.of(r, value)))
                    : derived(its.alias(), value, r.type());
        });
        List<SqlSelect.Projection> projections = Stars.spelled(s).stream().map(p -> new SqlSelect.Projection(read.of(p.expr()),
                p.alias(), p.out())).toList();
        if (found.isEmpty()) {
            return s;
        }
        SqlSource source = s.from();
        for (Map.Entry<List<SqlExpr>, Partitions> partitions : found.entrySet()) {
            List<SqlExpr> keys = partitions.getKey();
            String alias = partitions.getValue().alias();
            SqlExpr on = null;
            for (int i = 0; i < keys.size(); i++) {
                SqlExpr same = SqlExpr.Call.of(SqlFn.NULL_SAFE_EQUAL, compared.apply(keys.get(i)),
                        compared.apply(derived(alias, "k" + i, keys.get(i).type())));
                on = on == null ? same : SqlExpr.Call.of(SqlFn.AND, on, same);
            }
            source = on == null ? source : new SqlSource.Join(source, new SqlSource.Subselect(groups(s, alias + "c", keys,
                    partitions.getValue().values()), alias, null), SqlSource.Join.Kind.LEFT, on);
        }
        return s.withFrom(source).withProjections(projections);
    }

    /** The rows of {@code s}'s source again, as {@code copied}, grouped by {@code keys}: each key, then each ordered set. */
    private static SqlSelect groups(SqlSelect s, String copied, List<SqlExpr> keys, Map<SqlAgg.Reducer, String> values) {
        String from = s.from().alias();
        List<SqlExpr> by = keys.stream().map(k -> CarrierStrategies.remapAlias(k, from, copied)).toList();
        List<SqlSelect.Projection> columns = new ArrayList<>();
        by.forEach(k -> columns.add(new SqlSelect.Projection(k, "k" + columns.size(), null)));
        values.forEach((r, name) -> columns.add(new SqlSelect.Projection(new SqlAgg.Reducer(r.fn(), r.args().stream().map(a ->
                CarrierStrategies.remapAlias(a, from, copied)).toList(), r.distinct(), r.orderBy()), name, null)));
        return new SqlSelect(columns, false, Objects.requireNonNull(CarrierStrategies.copyWithAlias(s.from(), copied)),
                s.where() == null ? null : CarrierStrategies.remapAlias(s.where(), from, copied), by, null, null, List.of(), null,
                null, List.of());
    }

    /** A column made here, of what it was made from. */
    private static SqlExpr derived(String alias, String name, TypeFact type) {
        return type instanceof TypeFact.Typed t ? SqlExpr.Column.of(alias, name, t.type(), true, OutputCol.Origin.DERIVED)
                : SqlExpr.Column.derived(alias, name);
    }
}
