// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.model.ConnectionDefinition.DatabaseType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link HistoryLoads} on a DuckDB file. */
class HistoryLoadsDuckDbTest extends HistoryLoads {

    private int databases;

    @Override
    DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    @Override
    String database() {
        return "type: DuckDB; specification: DuckDB { path: '" + dir.resolve("history-" + ++databases + ".duckdb")
                .toString().replace('\\', '/') + "'; }; auth: Test;";
    }

    @Override
    void landed(int loads) {
        assertTrue(loads >= 1, "one of them at least");
    }

    @Test
    void itsReaderTakesTheReadersOwn() throws Exception {
        for (String file : READERS_OWN) {
            assertEquals(List.of(file.contains("long") ? "a long name,1" : "a,1"), readersOwn(file), file);
        }
    }
}
