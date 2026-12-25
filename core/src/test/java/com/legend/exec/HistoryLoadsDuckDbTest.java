// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.error.DataError;
import com.legend.model.ConnectionDefinition.DatabaseType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link HistoryLoads} on a DuckDB file. */
class HistoryLoadsDuckDbTest extends HistoryLoads {

    private int databases;

    @Override
    DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    @Override
    Db database() {
        return new Db("type: DuckDB; specification: DuckDB { path: '" + dir.resolve("history-" + ++databases + ".duckdb")
                .toString().replace('\\', '/') + "'; }; auth: Test;", null);
    }

    @Override
    void landed(int loads) {
        assertTrue(loads >= 1, "one of them at least");
    }

    @Override
    boolean readsPastAByteOrderMark() {
        return true;
    }

    @Override
    boolean keepsADocumentsText() {
        return true;
    }

    @Override
    boolean takesALooseDocument() {
        return true;
    }

    @Test
    void itsReaderTakesTheReadersOwn() throws Exception {
        for (var file : READERS_OWN.entrySet()) {
            assertEquals(file.getValue(), readersOwn(file.getKey()), file.getKey());
        }
    }

    /** Its JSON functions read a comma after an object's last member, and its reader of text leaves a byte-order mark
     *  out; any other line that is no JSON object is refused by the file's name. */
    @Test
    void itsReaderTakesSomeOfTheJsonReadersOwn() throws Exception {
        for (var file : JSON_READERS_OWN.entrySet()) {
            if (file.getKey().contains(",}") || file.getKey().startsWith("\uFEFF")) {
                assertEquals(file.getValue(), jsonReadersOwn(file.getKey()), file.getKey());
            } else {
                String said = String.valueOf(assertThrows(DataError.class, () -> jsonReadersOwn(file.getKey()), file.getKey())
                        .getMessage());
                assertTrue(said.startsWith("the file 'T-") && said.contains(": one of its lines is not one JSON object"), said);
            }
        }
        assertEquals(List.of("a,10000000000000000"), jsonReadersOwn(JSON_EXPONENT));
        // it reads a whole number's column by nineteen digits past the point, and as a double
        assertEquals(List.of("a,1"), jsonReadersOwn(JSON_FRACTION));
    }
}
