// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.compiler.element.ModelContext;
import com.legend.executionplan.ExecutionPlan;
import com.legend.planner.HistoryPlanner.Batch;
import com.legend.planner.HistoryPlanner.InSteps;
import com.legend.planner.HistoryPlanner.Kept;
import com.legend.sql.NameQuoting;
import com.legend.sql.SqlDdl;
import com.legend.sql.dialect.BatchLanding;
import com.legend.sql.dialect.DeployedViews;
import com.legend.sql.dialect.LandingInOneText;
import com.legend.sql.dialect.LandingInSteps;
import com.legend.sql.dialect.SqlDialect;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * THE TABLES A DEPLOY MAKES on a deployment's history target: each dataset's and each materialized view's, and lite's own
 * beside them, where an ingest's batches take their turns, their record and the days something was said for. Each is made
 * where it is missing. One that is there is left as it is, no row of it read, and the deploy is refused where its columns
 * or its key are not its model's. A load and a refresh make none ({@link HistoryPlanner}), and nothing drops one.
 */
final class DeployedTables {

    private final BatchLanding on;
    private final SqlDialect dialect;
    private final ExecutionPlan.Target target;
    private final List<DeployedViews.Unmade> leftOut;
    private final List<Kept> kept;
    private final List<BatchLanding.Deployed> own;

    DeployedTables(ModelContext ctx, String deployment, SqlDialect dialect, ExecutionPlan.Target target) {
        this.on = HistoryPlanner.landing(ctx, deployment);
        this.dialect = dialect;
        this.target = target;
        this.leftOut = HistoryPlanner.landsViews(on) ? List.of() : DeploymentPlanner.landed(ctx, deployment).views().stream().map(v ->
                new DeployedViews.Unmade(null, v.ingest() + "." + v.name(), "a refresh does not land views on "
                        + DeploymentPlanner.history(ctx, deployment).databaseType() + " so far")).toList();
        List<HistoryPlanner.Tables> each = HistoryPlanner.tables(ctx, deployment);
        this.kept = each.stream().flatMap(t -> t.kept().stream()).toList();
        this.own = once(each.stream().flatMap(t -> t.own().stream()));
    }

    /** Each view that has none, since no refresh would land it there. */
    List<DeployedViews.Unmade> leftOut() {
        return leftOut;
    }

    /** Every one of them, its schema said. */
    List<SqlDdl.CreateTable> all() {
        return tables().map(t -> t.schema() != null ? t : new SqlDdl.CreateTable(on.defaultSchema(), t.table(), new NameQuoting(
                true, t.quoting().table(), t.quoting().in()), t.columns(), t.ifNotExists())).toList();
    }

    private Stream<SqlDdl.CreateTable> tables() {
        return deployed().map(BatchLanding.Deployed::table);
    }

    private Stream<BatchLanding.Deployed> deployed() {
        return Stream.concat(own.stream(), kept.stream().map(Kept::deployed));
    }

    private List<SqlDdl.CreateSchema> schemas() {
        return once(tables().map(Batch::schemaOf).filter(Objects::nonNull));
    }

    /** Each of {@code all} where it comes first: ingests of one schema share what is made there. */
    private static <T> List<T> once(Stream<T> all) {
        return List.copyOf(all.collect(Collectors.toCollection(LinkedHashSet::new)));
    }

    /** What is sent before the deploy's transaction, each committed by itself: the making of what is in a catalog, and of what
     *  a database makes by a text that answers nothing. */
    List<ExecutionPlan.Effect> first() {
        return switch (on) {
            case LandingInSteps landing -> landing.catalog() == null ? List.of() : Stream.concat(schemas().stream(), tables())
                    .map(on::whereMissing).map(this::sent).toList();
            case LandingInOneText landing -> landing.answersAMaking() ? List.of() : making(landing).map(s ->
                    new ExecutionPlan.Effect(s, null)).toList();
        };
    }

    private Stream<ExecutionPlan.Sql> making(LandingInOneText landing) {
        return kept.isEmpty() ? Stream.of() : landing.making(schemas(), deployed().toList()).stream().map(s -> PlanMaker.sql(s,
                dialect, target));
    }

    /** The steps that make them, or, in a catalog, hold them to their models. */
    List<ExecutionPlan.Node> steps() {
        List<ExecutionPlan.Node> steps = new ArrayList<>();
        if (kept.isEmpty()) {
            return steps;
        }
        switch (on) {
            case LandingInSteps landing -> {
                landing.locksADeploy().forEach(s -> steps.add(new ExecutionPlan.Effect(PlanMaker.text("a lock", s, target),
                        null)));
                if (on.catalog() == null) {
                    Stream.concat(schemas().stream(), own.stream().map(BatchLanding.Deployed::table)).map(on::whereMissing)
                            .map(this::sent).forEach(steps::add);
                }
                for (Kept k : kept) {
                    SqlDdl.CreateTable model = InSteps.modelOf(k);
                    landing.making(k.table(), model, k.open()).stream().map(this::sent).forEach(steps::add);
                    steps.addAll(InSteps.asDeclared(landing, dialect, target, k, model));
                }
            }
            case LandingInOneText landing -> {
                if (landing.answersAMaking()) {
                    making(landing).map(ExecutionPlan.Check::new).forEach(steps::add);
                }
            }
        }
        return steps;
    }

    private ExecutionPlan.Effect sent(String statement) {
        return new ExecutionPlan.Effect(PlanMaker.text("a table's making", statement, target), null);
    }
}
