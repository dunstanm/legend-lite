// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.sql.SqlAgg;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlRewriter;
import com.legend.sql.SqlType;
import com.legend.sql.TypeFact;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The forms a statement holds: its functions, its aggregates, the kinds of its expressions, its casts, each from the
 * type it reads to the type it makes, and the units its functions of dates count by. A text a database keeps (a view's, a function's) is read by sessions lite never
 * set up, whose settings an account, a database or a user's profile may have chosen. So such a text holds only the forms
 * its dialect names ({@code AnsiSqlRenderer#keptForms}), each of which a session with every such setting another way has
 * read through a view and answered as lite does ({@code exec.DeployedAccessPoints}, which holds the dialect's forms to
 * those it read); any other is refused by name.
 */
public record KeptForms(Set<SqlFn> functions, Set<SqlAgg.Fn> aggregates, Set<Class<? extends SqlExpr>> kinds,
        Set<String> casts, Set<String> units) {

    /** No form: a dialect whose database keeps no text of lite's. */
    static final KeptForms NONE = new KeptForms(Set.of(), Set.of(), Set.of(), Set.of(), Set.of());

    /** What {@code body} holds. */
    public static KeptForms of(SqlQuery body) {
        Set<SqlFn> functions = EnumSet.noneOf(SqlFn.class);
        Set<SqlAgg.Fn> aggregates = EnumSet.noneOf(SqlAgg.Fn.class);
        Set<Class<? extends SqlExpr>> kinds = new LinkedHashSet<>();
        Set<String> casts = new LinkedHashSet<>();
        Set<String> units = new LinkedHashSet<>();
        new SqlRewriter() {
            @Override
            protected SqlExpr expr(SqlExpr e) {
                kinds.add(e.getClass());
                switch (e) {
                    case SqlExpr.Call c -> {
                        functions.add(c.fn());
                        for (SqlExpr argument : c.args()) {
                            if (argument instanceof SqlExpr.DatePartLit by) {
                                units.add(c.fn() + " by " + by.part());
                            }
                        }
                    }
                    case SqlAgg.Reducer r -> aggregates.add(r.fn());
                    case SqlExpr.WindowCall w -> aggregates.add(switch (w.fn()) {
                        case SqlAgg.Reducer r -> r.fn();
                        case SqlAgg.RankingFn r -> r.fn();
                        case SqlAgg.ValueFn v -> v.fn();
                    });
                    case SqlExpr.Cast c -> casts.add(named(c.value().type()) + " to " + named(c.target()));
                    default -> { }
                }
                return e;
            }
        }.rewrite(body);
        return new KeptForms(Collections.unmodifiableSet(functions), Collections.unmodifiableSet(aggregates),
                Collections.unmodifiableSet(kinds), Collections.unmodifiableSet(casts), Collections.unmodifiableSet(units));
    }

    /** Those of this statement's forms that {@code named} does not hold, each in words. */
    List<String> beyond(KeptForms named) {
        List<String> out = new ArrayList<>();
        functions.stream().filter(f -> !named.functions.contains(f)).forEach(f -> out.add(f.toString()));
        aggregates.stream().filter(a -> !named.aggregates.contains(a)).forEach(a -> out.add("the aggregate " + a));
        kinds.stream().filter(k -> !named.kinds.contains(k)).forEach(k -> out.add("a " + k.getSimpleName()));
        casts.stream().filter(c -> !named.casts.contains(c)).forEach(c -> out.add("a cast of " + c));
        units.stream().filter(u -> !named.units.contains(u)).forEach(out::add);
        return out;
    }

    private static String named(TypeFact fact) {
        return fact instanceof TypeFact.Typed typed ? named(typed.type()) : fact.getClass().getSimpleName();
    }

    private static String named(SqlType type) {
        return type instanceof SqlType.Scalar scalar ? scalar.name() : type.getClass().getSimpleName();
    }
}
