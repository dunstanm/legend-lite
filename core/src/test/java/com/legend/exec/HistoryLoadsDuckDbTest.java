// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.error.DataError;
import com.legend.model.ConnectionDefinition.DatabaseType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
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
    List<String> lasting(Project p) {
        return p.rows("SELECT * FROM (SELECT 'schema' AS k, schema_name AS s, schema_name AS n FROM duckdb_schemas() WHERE NOT internal"
                + " AND database_name = current_database() UNION ALL SELECT 'table', schema_name, table_name || ' ' || sql FROM"
                + " duckdb_tables() WHERE NOT internal AND NOT temporary UNION ALL SELECT 'view', schema_name, view_name || ' ' ||"
                + " sql FROM duckdb_views() WHERE NOT internal AND NOT temporary UNION ALL SELECT 'index', schema_name, index_name"
                + " FROM duckdb_indexes() UNION ALL SELECT 'sequence', schema_name, sequence_name FROM duckdb_sequences() WHERE NOT"
                + " temporary UNION ALL SELECT 'type', schema_name, type_name FROM duckdb_types() WHERE NOT internal AND"
                + " database_name = current_database() UNION ALL SELECT 'function', schema_name, function_name FROM"
                + " duckdb_functions() WHERE NOT internal) ORDER BY ALL");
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

    @Override
    boolean holdsRowsToAKey() {
        return false;
    }

    @Test
    void itsReaderTakesTheReadersOwn() throws Exception {
        for (var file : READERS_OWN.entrySet()) {
            assertEquals(file.getValue(), readersOwn(file.getKey()), file.getKey());
        }
    }

    /** A table that keeps history has no index of its key, and is told by its key all the same: a file with one key
     *  twice is refused by its name, and a model with another key too. One made before, with an index, loads as it did. */
    @Test
    void aTableKeepsItsKeyWithoutAnIndexOfIt() throws Exception {
        String t = "[ T( ID: Varchar(8)[1], P: Varchar(8)[1], N: BigInt ) pk=[ ID ]; ]";
        String milestoned = "Delta<" + HEADED + "> writeMode=BatchMilestoned";
        Db db = database();
        Project p = new Project(db, "t::Feed", milestoned, t, "");
        String header = "ID,P,N\n";
        p.load(null, "T", header + "a,x,1\nb,x,2\n");
        String indexes = "SELECT count(*) FROM duckdb_constraints() WHERE table_name = 'T' AND constraint_type = 'PRIMARY KEY'";
        assertEquals(List.of("0"), p.rows(indexes));
        String twice = refused("a key twice", () -> p.load(null, "T", header + "c,x,1\nc,y,2\n"));
        assertTrue(twice.contains("two of its rows have the same ID"), twice);
        String other = refused("another key", () -> new Project(db, "t::Feed", milestoned, t.replace("pk=[ ID ]",
                "pk=[ ID, P ]"), "").load(null, "T", header + "a,x,1\n"));
        assertTrue(other.contains("the table T has no column P of type VARCHAR(8) in its key"), other);
        p.change("CREATE TABLE before (id VARCHAR, p VARCHAR NOT NULL, n BIGINT, lake_digest VARCHAR NOT NULL, lake_in_id BIGINT,"
                + " lake_out_id BIGINT NOT NULL, PRIMARY KEY (id, lake_in_id), CHECK (n > 0))");
        p.change("INSERT INTO before SELECT * FROM t");
        p.change("DROP TABLE t");
        p.change("ALTER TABLE before RENAME TO \"T\"");
        assertEquals(List.of("T,2,false,2,1,1,0"), p.load(null, "T", header + "a,x,3\nc,x,4\n"));
        assertEquals(List.of("1"), p.rows(indexes));
        assertEquals(List.of("a,1", "a,3", "b,2", "c,4"), p.rows("SELECT id, n FROM t ORDER BY 1, 2"));
    }

    @Test
    void aTablesKeyIsToldByItsColumnsNames() throws Exception {
        aKeyIsToldByItsColumnsNames();
    }

    @Test
    void everyReadOfADocumentReadsItsJson() throws Exception {
        aDocumentIsReadAsItsJson();
    }

    /** A document read of a JSON file is kept as its file writes it, without the spaces between its parts. Its JSON
     *  functions would write a number again as a double does, so a line's texts and numbers are tagged before they
     *  read it: a number keeps its digits, and no text of the file is taken for a tag, whatever it holds. */
    @Test
    void aDocumentOfAJsonFileIsKeptAsItsFileWritesIt() throws Exception {
        List<String> documents = List.of(
                "{\"y\":12345678901234567.89,\"z\":1.10,\"w\":[0.30000000000000004,1e3,\"1.50\",-0.0,1E+2]}",
                "1.10", "-5", "true", "\"\"", "\"s\"", "\"n\"", "\"n1.5\"", "\"name\"", "\"say \\\"no\\\" 12 \\\\\"",
                "\"\\u0001\\u0002true\"", "[\"\\u0001\\u00025\"]", "{\"a\":\"say \\\"\\u0001\\u0002hi\"}",
                "\"\\u0002\\u0003\\u0004\"", "[1,2.50,{\"k 1.5\":\"v\",\"n\":null,\"s\":true,\"\":\"\"}]",
                "{\"a\":[1.10,{\"b\":[2.20,{\"c\":3.30}]}]}", "[1.0,\"s1.0\",\"n1.0\"]", "{\"x\":1,\"x\":2.50}");
        StringBuilder file = new StringBuilder();
        for (int i = 0; i < documents.size(); i++) {
            file.append("{\"ID\": ").append(i).append(", \"DOC\": ").append(documents.get(i)).append(" }\n");
        }
        Project p = new Project(database(), "t::Documents", "JSON", "[ DOCUMENTS( ID: BigInt[1], DOC: Variant ); ]");
        p.load(null, "DOCUMENTS", file.toString());
        assertEquals(documents, p.rows("SELECT CAST(doc AS VARCHAR) FROM documents ORDER BY id"));
    }

    /** Its JSON functions read a comma after an object's last member, and its reader of text leaves a byte-order mark
     *  out; any other line that is no JSON object is refused by the file's name, and one with a name twice, of which
     *  its JSON functions would read the first. They are asked the line's own names: one twice inside a member is as
     *  its file writes it. */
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
        for (String file : JSON_NAMES_TWICE) {
            String said = String.valueOf(assertThrows(DataError.class, () -> jsonReadersOwn(file), file).getMessage());
            assertTrue(said.startsWith("the file 'T-") && said.contains(": one of its lines is not one JSON object, or has a"
                    + " name twice"), said);
        }
        assertEquals(List.of("a,1"), jsonReadersOwn(JSON_NAME_TWICE_WITHIN));
        assertEquals(List.of("a,10000000000000000"), jsonReadersOwn(JSON_EXPONENT));
        // it reads a whole number's column by nineteen digits past the point, and as a double
        assertEquals(List.of("a,1"), jsonReadersOwn(JSON_FRACTION));
        assertEquals(List.of("a,1"), jsonReadersOwn(JSON_FRACTION_WITH_EXPONENT));
        for (String file : JSON_TINY) {
            assertEquals(List.of("a,0"), jsonReadersOwn(file), file);
        }
        // a decimal is read by its digits, however it is written
        for (var file : JSON_DECIMALS_NO_DOUBLE_KEEPS.entrySet()) {
            assertEquals(List.of(file.getValue()), jsonDecimals(file.getKey()), file.getKey());
        }
        assertEquals(1, jsonReadersOwn(JSON_NOTHING_IN_A_TEXT).size());
    }

    /** Its reader of Parquet files takes two columns whose names differ only in their case for one name, and gives the
     *  second another: a file whose column of the dataset's name comes second has not that column, to it. */
    @Test
    void aParquetColumnNamedInAnotherCaseBeforeItsDatasetsHidesIt() throws Exception {
        String said = refused("a name in another case, first", this::aColumnsNameInAnotherCaseBeforeIt);
        assertTrue(said.contains("the file 'other-case-before.parquet' has no column ID that holds a text, which the model"
                + " declares"), said);
    }

    /** Its reader of Parquet files gives the second of two columns of one name another name. So a file with a column of
     *  its dataset's name twice is asked of its own names, and refused by its name and the column's; and a dataset's
     *  column that is in the file only as the reader's name for another is one the file has not. */
    @Test
    void aParquetColumnsNameTwiceIsRefused() throws Exception {
        String said = refused("a name twice", () -> aColumnsNameTwice(database(), 0, "Parquet", "twice"));
        assertTrue(said.contains("the file 'twice.parquet' has two columns named N"), said);
        // the second of the two a structure's
        said = refused("a name twice", () -> aColumnsNameTwice(database(), 1, "Parquet", "twice-nested"));
        assertTrue(said.contains("the file 'twice-nested.parquet' has two columns named N"), said);
        said = refused("a name its reader gives", this::aColumnNamedAsAReaderNamesAnother);
        assertTrue(said.contains("the file 'renamed.parquet' has no column n_1 that holds a whole number, which the model"
                + " declares"), said);
    }

    @Nested
    @Tag("milestoned")
    class BusinessDates extends HistoryBusinessDates {
        BusinessDates() {
            super(HistoryLoadsDuckDbTest.this);
        }
    }

    @Nested
    @Tag("desk")
    class Desk extends HistoryDesk {
        Desk() {
            super(HistoryLoadsDuckDbTest.this, 8);
        }
    }
}
