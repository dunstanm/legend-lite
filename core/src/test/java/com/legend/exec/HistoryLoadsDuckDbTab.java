// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.compiler.element.ModelContext;
import com.legend.executionplan.ExecutionPlan;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.planner.IngestPlanner;
import com.legend.planner.LoadPlanner;
import com.legend.sql.dialect.DuckDb;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** An ingest's datasets on a browser tab's live target, which keeps no history: its plans run on a DuckDB in memory. */
final class HistoryLoadsDuckDbTab implements AutoCloseable {

    private final Path dir;
    private final Sessions.Session session = TestBackends.of(DatabaseType.DuckDB).openSession();
    private final Fixture database = Fixture.on(session);
    private final Map<String, IngestPlanner.Plans> plans = new TreeMap<>();

    HistoryLoadsDuckDbTab(ModelContext ctx, String ingest, List<String> datasets, Path dir) throws Exception {
        this.dir = dir;
        for (String d : datasets) {
            plans.put(d, IngestPlanner.plans(new DuckDb(), com.legend.executionplan.DatabaseType.DuckDB,
                    new LoadPlanner.DeclaredTable(ctx, ingest, "default", d), "batch"));
            run(plans.get(d).make(), "");
        }
    }

    /** {@code file}'s rows land in {@code dataset}: of {@code columns}, each a name and its type. */
    void land(String dataset, String file, String columns) throws Exception {
        String path = Files.writeString(dir.resolve("tab.csv"), file).toString().replace('\\', '/');
        run(plans.get(dataset).land(), "SELECT * FROM read_csv('" + path + "', header = true, columns = {" + columns + "})");
    }

    /** {@code sql}'s rows, their cells joined by commas. */
    List<String> rows(String sql) {
        return database.texts(sql).stream().map(r -> String.join(",", r.stream().map(String::valueOf).toList())).toList();
    }

    /** {@code plan}'s statements, the batch it lands being {@code batch}'s rows. */
    private void run(ExecutionPlan plan, String batch) throws Exception {
        ExecutionPlan.Load load = (ExecutionPlan.Load) plan.root();
        for (ExecutionPlan.LoadStep step : load.steps()) {
            switch (step) {
                case ExecutionPlan.LoadStep.Statement s -> database.execute(s.sql());
                case ExecutionPlan.LoadStep.Statements s -> {
                    for (var sql : load.plannedStatements(s)) {
                        database.execute(sql.text());
                    }
                }
                case ExecutionPlan.LoadStep.Attach a -> {
                    String attached = "CREATE TABLE \"" + a.as() + "\" AS " + batch;
                    database.execute(attached);
                }
                default -> throw new AssertionError(step);
            }
        }
    }

    @Override
    public void close() {
        session.close();
    }
}
