// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.database.Databases;
import com.legend.executionplan.ExecutionPlan;
import com.legend.sql.SqlQuery;
import com.legend.sql.dialect.RenderedStatement;
import com.legend.sql.dialect.SqlDialect;

/**
 * A QUERY'S PLAN AS A HOST THAT HAS NO DRIVER OF JAVA'S TAKES IT, a page or Python by itself (docs/designs/
 * 2026-12-26-query-from-anywhere.md). Java's driver takes a value for each {@code ?}, and tells its session by itself how to
 * write a date and a double as text; what a page and Python send a statement with may do neither. So a statement that takes
 * values is there a second time, each value named once, rendered from the same tree by the same dialect; and its session
 * says what that driver would have said. A plan that Java runs has neither.
 */
public final class HostPlans {

    private HostPlans() {
    }

    /** {@code plan}, whose answer is one statement's or a pivot's by its keys, for a host; any other as it is. */
    public static ExecutionPlan of(ExecutionPlan plan) {
        return new ExecutionPlan(plan.parameters(), switch (plan.root()) {
            case ExecutionPlan.TdsResult r -> new ExecutionPlan.TdsResult(r.shape(), r.columns(), handed(r.sql()));
            case ExecutionPlan.Keyed k -> new ExecutionPlan.Keyed(handed(k.keys()), k.keysOf(), k.admitted(), k.keyFields(),
                    k.outputs(), k.perKeyAt(), handed(k.body()), k.snapshot(), k.maxColumns(), k.shape());
            case ExecutionPlan.Sequence s -> s;
            case ExecutionPlan.Update u -> u;
            case ExecutionPlan.Check c -> c;
            case ExecutionPlan.Effect e -> e;
            case ExecutionPlan.Load l -> l;
            case ExecutionPlan.Constant c -> c;
        }, plan.writes());
    }

    private static ExecutionPlan.Sql handed(ExecutionPlan.Sql sql) {
        SqlDialect dialect = Databases.dialect(ConnectionPlans.model(sql.target().database().type()));
        return sql.handed(sql.target().telling(dialect.landingSessionSetup()), named(sql, dialect));
    }

    private static ExecutionPlan.@Nullable Named named(ExecutionPlan.Sql sql, SqlDialect dialect) {
        SqlQuery tree = sql.tree();
        if (sql.slots().isEmpty() || tree == null || DataSources.namesPayloads(tree)) {
            return null;
        }
        RenderedStatement again = dialect.renderNamed(tree);
        if (again == null || again.named() == null) {
            return null;
        }
        if (!again.sql().equals(sql.statement())) {
            throw new IllegalStateException("a plan's statement and the one that its tree renders are two: " + sql.statement()
                    + " and " + again.sql());
        }
        RenderedStatement.Named named = again.named();
        return new ExecutionPlan.Named(named.sql(), named.values().stream().<ExecutionPlan.Named.Value>map(v -> switch (v) {
            case RenderedStatement.Named.Value.Parameter p -> new ExecutionPlan.Named.Value.Parameter(p.name(), p.perKey());
            case RenderedStatement.Named.Value.Keys k -> new ExecutionPlan.Named.Value.Keys(k.cell());
        }).toList(), PlanMaker.regions(named.regions()));
    }
}
