// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;

import java.nio.file.Path;
import java.util.List;

/** {@link DeployedAccessPoints} on a DuckDB file: a function is a table macro. A reader is in a schema of its own that
 *  holds a table named as the access points' own. */
class DeployedAccessPointsDuckDbTest extends DeployedAccessPoints {

    private int databases;
    private final java.util.Map<String, Path> paths = new java.util.HashMap<>();

    @Override
    DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    @Override
    Db database() {
        Path file = dir.resolve("deployed-" + ++databases + ".duckdb");
        String body = "type: DuckDB; specification: DuckDB { path: '" + file.toString().replace('\\', '/') + "'; }; auth: Test;";
        paths.put(body, file);
        return new Db(body, "t", null);
    }

    @Override
    List<String> read(Project p, String zone, String sql) {
        Sessions.releaseKeptFiles();
        try (Sessions.Session reader = TestBackends.platformFileSession(paths.get(p.database.body()))) {
            Fixture asked = Fixture.on(reader, DatabaseType.DuckDB);
            asked.execute("SET TimeZone = '" + zone + "'");
            asked.execute("CREATE SCHEMA IF NOT EXISTS elsewhere");
            asked.execute("CREATE TABLE IF NOT EXISTS elsewhere.TRADE (ID BIGINT)");
            asked.execute("USE elsewhere");
            return asked.texts(sql).stream().map(r -> String.join(",", r)).toList();
        }
    }

    @Override
    String named(String name, String value) {
        return name + " := " + value;
    }

    @Override
    String unmarked(String name) {
        return "COMMENT ON MACRO TABLE " + name + " IS NULL";
    }
}
