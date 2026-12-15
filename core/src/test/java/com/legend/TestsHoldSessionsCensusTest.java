// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend;

import com.legend.testing.SourceFiles;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * THE TESTS THAT STILL HOLD JDBC, COUNTED (the serving path's tests' contract, T:
 * docs/designs/2026-12-14-serving-path-end-to-end.md, "A test holds a product session, never a
 * {@code java.sql.Connection} ... The tests move a helper at a time behind a count that only falls"; phase 4.2 of
 * docs/records/serving-path-2026-12-14/PLAN.md). A test's own statements and reads go through its session
 * ({@code testbackend.Fixture}); a test file that still names a JDBC type that holds a database (a connection, a
 * statement, a result set, the driver manager) is counted here, by test tree, and each tree's count is pinned at what
 * it is: a file moved onto sessions lowers its tree's pin in the same change, and a pin never rises
 * (tools/guards/shrink_only.py watches {@code HOLDING}). At the end the pins are the JDBC implementation's own tests,
 * a named list.
 *
 * <p>What is counted is the file's text: an import of the type, {@code java.sql.*}, or its qualified name.
 * {@code java.sql.SQLException} and the value types ({@code Timestamp}, {@code Date}, {@code Types}) hold nothing
 * and are not counted. The test backends themselves ({@code testbackend/}: where a session is opened over the
 * driver's connection) are the JDBC side by construction, and are not counted either.
 */
@Tag("census")
class TestsHoldSessionsCensusTest {

    /** A JDBC type that holds a database, named: imported, or written out. */
    private static final Pattern HOLDS = Pattern.compile("java\\.sql\\.(?:Connection|Statement|PreparedStatement"
            + "|CallableStatement|ResultSet|ResultSetMetaData|DatabaseMetaData|DriverManager|Savepoint|\\*)(?![\\w])"
            // a file that reaches the connection beneath its session holds it too, whatever type it names
            + "|TestSessions\\.connectionOf\\(");

    /** The tests' backends: where the driver's connection becomes a session. */
    private static final String BACKENDS = "/testbackend/";

    /** Each test tree's files that still hold JDBC. Only falls. Measured 2026-12-15 with the first move (the files
     *  that only handed their connection to the product, sent fixture statements and read their own rows): the core's
     *  273 to 54; PCT's 2 and the corpus's 3 not yet moved. */
    private static final Map<String, Integer> HOLDING = Map.of(
            "core/src/test/java", 54,
            "pct/src/test", 2,
            "spec/src", 3);

    /** Each counted tree's pin, as this run reads them: the core's, PCT's and the corpus's (compatibility's guard
     *  target adds the test runner's and compatibility's: SystemTestsHoldSessionsCensusTest). */
    Map<String, Integer> holding() {
        return HOLDING;
    }

    @Test
    void theTestsThatHoldJdbcOnlyFall() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        Map<String, List<String>> files = new TreeMap<>();
        for (String root : holding().keySet()) {
            List<Path> declared = SourceFiles.under(root);
            assertTrue(declared.stream().anyMatch(f -> f.toString().endsWith(".java")), "the census read no Java"
                    + " under " + root + ": declare it in the census target's files");
            List<String> holders = new java.util.ArrayList<>();
            for (Path f : declared) {
                String path = SourceFiles.path(f);
                if (!path.endsWith(".java") || path.contains(BACKENDS) || path.contains("/src/main/")
                        || path.endsWith("TestsHoldSessionsCensusTest.java")) {
                    continue;
                }
                if (holds(Files.readString(f, StandardCharsets.UTF_8))) {
                    holders.add(path);
                }
            }
            found.put(root, holders.size());
            files.put(root, holders);
        }
        assertEquals(new TreeMap<>(holding()), found, "the test files that hold a JDBC type moved: one moved onto its"
                + " session (testbackend.Fixture) lowers its tree's pin here, in the same change; a new test holds a"
                + " session, never a java.sql.Connection (the tests' contract). The holders: " + files);
    }

    /** Whether {@code source} names a JDBC type that holds a database. */
    static boolean holds(String source) {
        return HOLDS.matcher(source).find();
    }

    @Test
    void theCountReadsAHoldingTypeAndNoValueType() {
        assertTrue(holds("A.java: import java.sql.Connection;"));
        assertTrue(holds("A.java: import java.sql.*;"));
        assertTrue(holds("try (java.sql.Statement st = c.createStatement()) {"));
        assertTrue(holds("java.sql.DriverManager.getConnection(url)"));
        assertTrue(holds("SqlParity.seed(backend, TestSessions.connectionOf(session), tables)"));
        assertTrue(!holds("A.java: import java.sql.SQLException; import java.sql.Timestamp; import java.sql.Types;"));
        assertTrue(!holds("A.java: import com.legend.exec.Sessions;"));
    }
}
