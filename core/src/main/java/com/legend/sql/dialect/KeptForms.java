// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlAgg;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.SqlUnion;
import com.legend.sql.SqlWith;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The forms a statement holds: its functions, its aggregates, the kinds of its expressions, its casts, each from the
 * type it reads to the type it makes, the units its functions of dates count by, and its shapes: what it reads from and
 * what it does with rows (a join, a union, distinct rows, a group, a sort, a limit, each function over a window and how
 * the window is framed, an aggregate that says its order). A text a database keeps (a view's, a function's)
 * is read by sessions lite never set up, whose settings an account, a database or a user's profile may have chosen. So such a text holds only the forms
 * its dialect names ({@code AnsiSqlRenderer#keptForms}), each of which a session with every such setting another way has
 * read through a view and answered as lite does ({@code exec.DeployedAccessPoints}, which holds the dialect's forms to
 * those it read); any other is refused by name. One kind of form answers each reader otherwise, as it is meant to:
 * {@code ofItsReader}, the functions that say who is reading, each read by other users than the one who deployed it.
 */
public record KeptForms(Set<SqlFn> functions, Set<SqlAgg.Fn> aggregates, Set<Class<? extends SqlExpr>> kinds,
        Set<String> casts, Set<String> units, Set<String> shapes, Set<SqlFn> ofItsReader) {

    /** No form: a dialect whose database keeps no text of lite's. */
    static final KeptForms NONE = new KeptForms(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());

    /** These and more of them. */
    /** These forms, and {@code function} with the casts it comes in. */
    KeptForms and(SqlFn function, Set<String> moreCasts) {
        return new KeptForms(both(functions, Set.of(function)), aggregates, kinds, both(casts, moreCasts), units, shapes, ofItsReader);
    }

    KeptForms and(Set<SqlAgg.Fn> moreAggregates, Set<Class<? extends SqlExpr>> moreKinds, Set<String> moreCasts,
            Set<String> moreShapes) {
        return new KeptForms(functions, both(aggregates, moreAggregates), both(kinds, moreKinds), both(casts, moreCasts),
                units, both(shapes, moreShapes), ofItsReader);
    }

    private static <T> Set<T> both(Set<? extends T> some, Set<? extends T> more) {
        Set<T> out = new LinkedHashSet<>(some);
        out.addAll(more);
        return Collections.unmodifiableSet(out);
    }

    /** What {@code body} holds. */
    public static KeptForms of(SqlQuery body) {
        Set<SqlFn> functions = EnumSet.noneOf(SqlFn.class);
        Set<SqlAgg.Fn> aggregates = EnumSet.noneOf(SqlAgg.Fn.class);
        Set<Class<? extends SqlExpr>> kinds = new LinkedHashSet<>();
        Set<String> casts = new LinkedHashSet<>();
        Set<String> units = new LinkedHashSet<>();
        Set<String> shapes = new LinkedHashSet<>();
        new SqlRewriter() {
            @Override
            protected SqlSource source(SqlSource s) {
                shapes.add(s instanceof SqlSource.Values v && v.payload() == null && v.rows().stream().flatMap(List::stream)
                        .allMatch(cell -> cell instanceof SqlExpr.StringLit || cell instanceof SqlExpr.IntLit)
                        ? "a table of written texts and whole numbers" : "a " + s.getClass().getSimpleName() + (s instanceof SqlSource.Join join ? " " + join.kind() : ""));
                return s;
            }

            @Override
            protected SqlQuery select(SqlSelect s) {
                if (s.distinct()) {
                    shapes.add("distinct rows");
                }
                if (!s.groupBy().isEmpty()) {
                    shapes.add("a group");
                }
                if (s.having() != null) {
                    shapes.add("a filter of groups");
                }
                if (s.qualify() != null) {
                    shapes.add("a filter of a window");
                }
                if (!s.orderBy().isEmpty()) {
                    shapes.add("a sort");
                }
                if (s.limit() != null) {
                    shapes.add("a limit");
                }
                if (s.offset() != null) {
                    shapes.add("an offset");
                }
                return s;
            }

            @Override
            protected SqlQuery union(SqlUnion u) {
                shapes.add(u.all() ? "a union of all rows" : "a union");
                return u;
            }

            @Override
            protected SqlQuery with(SqlWith w) {
                shapes.add(w.recursive() ? "a recursive WITH" : "a WITH");
                return w;
            }

            @Override
            protected SqlExpr expr(SqlExpr e) {
                kinds.add(e.getClass());
                switch (e) {
                    case SqlExpr.Call c when countsAGiven(c) -> shapes.add("a given list counted");
                    case SqlExpr.Call c when c.fn() == SqlFn.LIST_HOLDS_OTHER -> shapes.add("a given list held to written texts");
                    case SqlExpr.Call c -> {
                        functions.add(c.fn());
                        for (SqlExpr argument : c.args()) {
                            if (argument instanceof SqlExpr.DatePartLit by) {
                                units.add(c.fn() + " by " + by.part());
                            }
                        }
                    }
                    case SqlAgg.Reducer r -> {
                        aggregates.add(r.fn());
                        ordered(r);
                    }
                    // a function over a window is a form of its own: a database can write the two in other ways
                    case SqlExpr.WindowCall w -> {
                        shapes.add(switch (w.fn()) {
                            case SqlAgg.Reducer r -> {
                                ordered(r);
                                yield r.fn();
                            }
                            case SqlAgg.RankingFn r -> r.fn();
                            case SqlAgg.ValueFn v -> v.fn();
                        } + " over a window");
                        if (w.frame() != null) {
                            shapes.add(framed(w.frame()));
                        }
                    }
                    case SqlExpr.Cast c -> casts.add(read(c.value()) + " to " + named(c.target()));
                    default -> { }
                }
                return e;
            }

            private void ordered(SqlAgg.Reducer r) {
                if (!r.orderBy().isEmpty()) {
                    shapes.add("an ordered " + r.fn());
                }
            }
        }.rewrite(body);
        return new KeptForms(Collections.unmodifiableSet(functions), Collections.unmodifiableSet(aggregates),
                Collections.unmodifiableSet(kinds), Collections.unmodifiableSet(casts), Collections.unmodifiableSet(units),
                Collections.unmodifiableSet(shapes), Set.of());
    }

    /** Whether {@code c} counts a list its reader gives, which is no list the text makes. */
    static boolean countsAGiven(SqlExpr.Call c) {
        return c.fn() == SqlFn.LIST_LENGTH && c.args().get(0) instanceof SqlExpr.PlanParam;
    }

    /** Whether this statement asks who is reading it, as {@code named} says that is asked. */
    public boolean asksItsReader(KeptForms named) {
        return functions.stream().anyMatch(named.ofItsReader::contains);
    }

    /** Those of this statement's forms that {@code named} does not hold, each in words. */
    List<String> beyond(KeptForms named) {
        List<String> out = new ArrayList<>();
        functions.stream().filter(f -> !named.functions.contains(f) && !named.ofItsReader.contains(f)).forEach(f ->
                out.add(f.toString()));
        aggregates.stream().filter(a -> !named.aggregates.contains(a)).forEach(a -> out.add("the aggregate " + a));
        kinds.stream().filter(k -> !named.kinds.contains(k)).forEach(k -> out.add("a " + k.getSimpleName()));
        casts.stream().filter(c -> !named.casts.contains(c)).forEach(c -> out.add("a cast of " + c));
        units.stream().filter(u -> !named.units.contains(u)).forEach(out::add);
        shapes.stream().filter(shape -> !named.shapes.contains(shape)).forEach(out::add);
        return out;
    }

    /** How a window's rows are bounded: by rows or by a range, and what an offset of it counts. */
    private static String framed(SqlExpr.WindowCall.Frame frame) {
        String by = counted(frame.from());
        String until = counted(frame.to());
        return "a window framed by " + frame.kind() + (by.isEmpty() || by.equals(until) ? until
                : until.isEmpty() ? by : by + " and" + until);
    }

    private static String counted(SqlExpr.WindowCall.Frame.Bound bound) {
        return switch (bound) {
            case SqlExpr.WindowCall.Frame.Bound.UnboundedPreceding u -> "";
            case SqlExpr.WindowCall.Frame.Bound.UnboundedFollowing u -> "";
            case SqlExpr.WindowCall.Frame.Bound.CurrentRow c -> "";
            case SqlExpr.WindowCall.Frame.Bound.Preceding p -> " of a number";
            case SqlExpr.WindowCall.Frame.Bound.Following f -> " of a number";
            case SqlExpr.WindowCall.Frame.Bound.IntervalPreceding p -> " of " + p.unit();
            case SqlExpr.WindowCall.Frame.Bound.IntervalFollowing f -> " of " + f.unit();
            case SqlExpr.WindowCall.Frame.Bound.ComputedPreceding c -> " of a computed number";
            case SqlExpr.WindowCall.Frame.Bound.ComputedFollowing c -> " of a computed number";
        };
    }

    /** What a cast reads: its value's type, and the function where only that is known. */
    private static String read(SqlExpr value) {
        return value.type() instanceof TypeFact.Unknown && value instanceof SqlExpr.Call c ? "a " + c.fn() : named(value.type());
    }

    private static String named(TypeFact fact) {
        return fact instanceof TypeFact.Typed typed ? named(typed.type()) : fact.getClass().getSimpleName();
    }

    static String named(SqlType type) {
        return type instanceof SqlType.Scalar scalar ? scalar.name() : type.getClass().getSimpleName();
    }
}
