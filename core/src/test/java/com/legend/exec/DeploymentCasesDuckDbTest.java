// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.model.ConnectionDefinition.DatabaseType;
import org.junit.jupiter.api.AfterEach;

/** {@link DeploymentCases} on a DuckDB file. */
class DeploymentCasesDuckDbTest extends DeploymentCases {

    private int databases;

    @AfterEach
    void letGo() {
        Sessions.releaseKeptFiles();
    }

    @Override
    DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    @Override
    String database() {
        return "type: DuckDB; specification: DuckDB { path: '" + dir.resolve("history" + ++databases + ".duckdb").toString()
                .replace('\\', '/') + "'; }; auth: Test;";
    }
}
