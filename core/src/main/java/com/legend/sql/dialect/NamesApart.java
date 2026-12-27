// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.base.Nullable;
import com.legend.sql.DialectCapability;
import com.legend.sql.OutputCol;
import com.legend.sql.SourceLabels;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * TWO COLUMNS THAT THE DATABASE WOULD TAKE FOR ONE, TOLD APART. DuckDB takes no notice of a name's case, quoted or not: of a
 * subselect that holds {@code qty} and {@code QTY} it gives a read of the second the values of the first. Postgres folds the
 * names that are written bare, a store's, and refuses such a read. Inside a statement the second of the two has another name,
 * where it is made and wherever it is read; what the statement answers is labelled as before.
 *
 * <pre>
 *   SELECT t1.ID, t1."QTY" FROM (SELECT t0.ID, t0.A AS qty, t0.B AS "QTY" FROM T AS t0 LIMIT 5) AS t1
 *
 *   SELECT t1.ID AS "ID", t1."QTY_2" AS "QTY" FROM (SELECT t0.ID, t0.A AS qty, t0.B AS "QTY_2" FROM T AS t0 LIMIT 5) AS t1
 * </pre>
 */
final class NamesApart extends SqlRewriter {

    /** To a database that takes no notice of case. */
    static final Function<OutputCol, String> ANY_CASE = c -> c.name().toLowerCase(Locale.ROOT);

    /** To a database that takes no notice of the case of a name written bare, which it folds: a store's own. */
    static Function<OutputCol, String> bare(UnaryOperator<String> folded) {
        return c -> c.origin() == OutputCol.Origin.PHYSICAL ? folded.apply(c.name()) : c.name();
    }

    /** What the database takes a column's name for. */
    private final Function<OutputCol, String> taken;
    /** What a source's columns are called that have another name now, by the source's alias, which is the only one of its
     *  name in a statement, and by the name each had. */
    private final Map<String, Map<String, String>> called = new HashMap<>();
    /** The same of a common table expression, by its name. */
    private final Map<String, Map<String, String>> shared = new HashMap<>();
    /** The common table expressions that something walked so far reads. */
    private final Set<String> read = new HashSet<>();

    NamesApart(Function<OutputCol, String> taken) {
        this.taken = taken;
    }

    @Override
    public SqlQuery rewriteRoot(SqlQuery q) {
        SqlQuery made = rewrite(q);
        return called.isEmpty() ? q : SourceLabels.of(new SqlRewriter() {
            @Override
            protected SqlExpr expr(SqlExpr e) {
                return e instanceof SqlExpr.Column c && c.table() != null && called.containsKey(c.table())
                        && called.get(c.table()).get(c.name()) instanceof String now
                        ? SqlExpr.Column.derived(c.table(), now).readAs(c.type()) : e;
            }
        }.rewrite(made));
    }

    @Override
    protected SqlWith.Cte cte(SqlWith.Cte c) {
        Map<String, String> names = apart(c.query().outputs());
        if (names.isEmpty()) {
            return c;
        }
        if (read.contains(c.name())) {
            throw one("a recursion", names);
        }
        shared.put(c.name(), names);
        return new SqlWith.Cte(c.name(), named(c.query(), names), c.materialized());
    }

    @Override
    protected SqlSource source(SqlSource s) {
        return switch (s) {
            case SqlSource.Subselect sub -> {
                Map<String, String> names = apart(sub.outputs());
                yield names.isEmpty() ? sub : new SqlSource.Subselect(named(sub.inner(), names), known(sub, names), sub.frameName());
            }
            case SqlSource.Values v -> {
                Map<String, String> names = apart(v.outputs());
                yield names.isEmpty() ? v : new SqlSource.Values(v.rows(), v.columns().stream().map(c -> names.getOrDefault(c, c))
                        .toList(), known(v, names), named(v.outputs(), names), v.payload());
            }
            // which names it answers only the database knows, once it has run
            case SqlSource.Pivot p when !(p.source() instanceof SqlSource.Join) && called.containsKey(p.source().alias()) ->
                throw one("a pivot", called.get(p.source().alias()));
            case SqlSource.Cte c -> {
                read.add(c.name());
                Map<String, String> names = shared.getOrDefault(c.name(), Map.of());
                yield names.isEmpty() ? c : new SqlSource.Cte(c.name(), known(c, names), named(c.outputs(), names));
            }
            default -> s;
        };
    }

    private static DialectCapability one(String what, Map<String, String> names) {
        return new DialectCapability(what + " of columns whose names differ only in case (" + String.join(", ", names.keySet())
                + ") reached a database that takes them for one");
    }

    private String known(SqlSource s, Map<String, String> names) {
        called.put(s.alias(), names);
        return s.alias();
    }

    /** What {@code s} answers keeps its names: each column that reads one with another name now says its own, and a star over
     *  such columns is written out. */
    @Override
    protected SqlQuery select(SqlSelect s) {
        if (Stars.sources(s.from()).stream().noneMatch(f -> !(f instanceof SqlSource.Dual) && called.containsKey(f.alias()))) {
            return s;
        }
        SqlSelect labeled = AnsiSqlRenderer.labeledSelect(s);
        return labeled.withProjections(labeled.projections().stream().map(p -> {
            String own = p.expr() instanceof SqlExpr.Column c && c.table() != null && c.name().equals(p.alias())
                    ? called.getOrDefault(c.table(), Map.of()).entrySet().stream().filter(n -> n.getValue().equals(c.name()))
                            .map(Map.Entry::getKey).findFirst().orElse(null) : null;
            return own == null ? p : named(p, own);
        }).toList());
    }

    /** Another name for each of {@code columns} that the database would take for one before it, by the name it has. */
    private Map<String, String> apart(@Nullable List<OutputCol> columns) {
        if (columns == null) {
            return Map.of();
        }
        Map<String, String> first = new HashMap<>();
        Set<String> others = new LinkedHashSet<>();
        for (OutputCol c : columns) {
            // two columns of one and the same name are the statement's own, and no read tells them apart
            if (!c.name().equals(first.computeIfAbsent(taken.apply(c), k -> c.name()))) {
                others.add(c.name());
            }
        }
        if (others.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new HashMap<>();
        for (String name : others) {
            int n = 2;
            while (first.putIfAbsent(taken.apply(new OutputCol(name + "_" + n, SqlType.Scalar.VARCHAR, true)), name) != null) {
                n++;
            }
            names.put(name, name + "_" + n);
        }
        return names;
    }

    /** {@code q}, its columns by their other {@code names}. */
    private static SqlQuery named(SqlQuery q, Map<String, String> names) {
        return switch (q) {
            case SqlSelect s -> {
                SqlSelect labeled = AnsiSqlRenderer.labeledSelect(s);
                yield labeled.withProjections(labeled.projections().stream().map(p -> p.alias() != null && names.containsKey(p.alias())
                        ? named(p, names.get(p.alias())) : p).toList()).withOrderBy(s.orderBy().stream().map(k -> new SqlSelect.SortKey(
                                k.expr(), k.ascending(), k.nullOrder(), k.outputName() == null ? null
                                        : names.getOrDefault(k.outputName(), k.outputName()))).toList());
            }
            case SqlUnion u -> new SqlUnion(u.branches().stream().map(b -> named(b, names)).toList(), u.all(), named(u.outputs(),
                    names));
            case SqlWith w -> w.with(w.ctes(), named(w.body(), names));
        };
    }

    private static List<OutputCol> named(List<OutputCol> columns, Map<String, String> names) {
        return columns.stream().map(c -> names.containsKey(c.name()) ? named(c, names.get(c.name())) : c).toList();
    }

    private static OutputCol named(OutputCol c, String name) {
        return new OutputCol(Objects.requireNonNull(name), c.type(), c.nullable());
    }

    private static SqlSelect.Projection named(SqlSelect.Projection p, String name) {
        return new SqlSelect.Projection(p.expr(), name, p.out() == null ? null : named(p.out(), name));
    }
}
