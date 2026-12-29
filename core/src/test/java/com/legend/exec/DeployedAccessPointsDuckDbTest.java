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

    /** {@inheritDoc} A file has no accounts, and nobody to keep its tables from. */
    @Override
    boolean readsWhatIsDeployed() {
        return false;
    }

    @Override
    Db database() throws Exception {
        Path file = dir.resolve("deployed-" + ++databases + ".duckdb");
        String body = "type: DuckDB; specification: DuckDB { path: '" + file.toString().replace('\\', '/') + "'; }; auth: Test;";
        paths.put(body, file);
        return new Db(body, "t", null);
    }

    @Override
    List<String> read(Project p, String zone, String sql) {
        return read(p, java.util.Map.of("TimeZone", "'" + zone + "'", "schema", "'elsewhere'"), sql);
    }

    /** {@code sql}'s rows read by a connection of its own, which has each of {@code set} and a table of its own named as
     *  the access points' is. */
    private List<String> read(Project p, java.util.Map<String, String> set, String sql) {
        Sessions.releaseKeptFiles();
        try (Sessions.Session reader = TestBackends.platformFileSession(paths.get(p.database.body()))) {
            Fixture asked = Fixture.on(reader, DatabaseType.DuckDB);
            opened(p, asked);
            asked.execute("CREATE SCHEMA IF NOT EXISTS elsewhere");
            asked.execute("CREATE TABLE IF NOT EXISTS elsewhere.TRADE (ID BIGINT)");
            set.forEach((name, value) -> asked.execute("SET " + name + " = " + value));
            return asked.texts(sql).stream().map(r -> String.join(",", r)).toList();
        }
    }

    /** What a {@code reader} of {@code p}'s file does before it reads: nothing. */
    void opened(Project p, Fixture reader) {
    }

    @Override
    String named(String name, String value) {
        return name + " := " + value;
    }

    @Override
    String list(String... values) {
        return "[" + String.join(", ", values) + "]";
    }

    @Override
    String emptyList() {
        return "[]";
    }

    @Override
    String unmarked(String name) {
        return "COMMENT ON MACRO TABLE " + name + " IS NULL";
    }

    /** {@inheritDoc} A DuckDB file's reader is whatever program opens it. Its own sort says its direction and where no
     *  value goes, as its settings would otherwise. */
    @Override
    List<String> readAsAStranger(Project p, String zone, List<String> columns, String from) {
        return read(p, strangers(zone), "SELECT " + String.join(", ", columns) + " FROM " + from + " ORDER BY 1 ASC NULLS LAST");
    }

    /** {@inheritDoc} What a DuckDB reader has without asking: its machine's time zone and calendar, and the schema it
     *  works in. */
    @Override
    java.util.Map<String, String> strangers(String zone) {
        java.util.Map<String, String> set = new java.util.LinkedHashMap<>();
        set.put("TimeZone", "'" + zone + "'");
        set.put("Calendar", "'japanese'");
        set.put("schema", "'elsewhere'");
        set.put("search_path", "'elsewhere'");
        return set;
    }

    /** A text read as a date, with a time, a zone or neither, is to every reader what lite's own read has; a function's
     *  argument too. */
    @org.junit.jupiter.api.Test
    void aTextReadAsADateIsOneMomentToEveryReader() throws Exception {
        String read = "->filter(x|$x.DAY->isNotEmpty())->extend(~[T: x|$x.DAY->toOne()->toString()])"
                + "->extend(~[A: x|parseDate($x.T)->toString(), B: x|parseDate($x.T + 'T10:11:12.5')->toString(),"
                + " C: x|parseDate($x.T + 'T10:11:12+05:00')->toString()])";
        Project p = new Project(database(), "dated: LH(|" + FILL + read + "->select(~[ID, A, B, C])), since: LH(t: String[1]|"
                + FILL + "->filter(x|$x.DAY->isNotEmpty())->filter(x|$x.DAY->toOne() >= parseDate($t))->select(~[ID]))");
        p.load("Fills", "FILL", FILLS);
        p.deploy();
        List<String> lites = inOrder(p.query("|#P{" + p.point("dated") + "}#"));
        List<String> since = List.of("5", "6", "8");
        org.junit.jupiter.api.Assertions.assertTrue(lites.getFirst().startsWith("1,2026-12-01 00:00:00,2026-12-01 10:11:12.5,"),
                lites.getFirst());
        org.junit.jupiter.api.Assertions.assertEquals(since, inOrder(p.query("|#P{" + p.point("since") + "('2026-12-03')}#")));
        for (String zone : ZONES) {
            org.junit.jupiter.api.Assertions.assertEquals(lites, inOrder(readAsAStranger(p, zone, List.of("ID", "A", "B", "C"),
                    p.deployed("dated"))), zone);
            org.junit.jupiter.api.Assertions.assertEquals(since, inOrder(readAsAStranger(p, zone, List.of("ID"), called(
                    p.deployed("since"), "'2026-12-03'"))), zone);
        }
        String none = String.valueOf(org.junit.jupiter.api.Assertions.assertThrows(com.legend.error.DataError.class, () ->
                p.read(UTC, "ID", called(p.deployed("since"), "CAST(NULL AS VARCHAR)"))).getMessage());
        org.junit.jupiter.api.Assertions.assertTrue(none.contains("no value is given for t, which takes one"), none);
    }

    /** A sort inside a view's text, a window's, an as-of join's, a percentile's or a page's, is lite's for a reader whose
     *  session sorts the other way and puts no value first. */
    @org.junit.jupiter.api.Test
    void theSortsInsideATextAreLitesWhateverOrderItsReaderHas() throws Exception {
        Project p = new Project(database(), points());
        loadPoints(p, "TS,SYMBOL,DATA\n2026-12-22 09:30:00,AB,\n");
        p.deploy();
        for (String point : shapes().keySet()) {
            org.junit.jupiter.api.Assertions.assertEquals(inOrder(p.query("|#P{" + p.point(point) + "}#")), inOrder(read(p,
                    java.util.Map.of("default_order", "'DESC'", "default_null_order", "'NULLS_FIRST_ON_ASC_LAST_ON_DESC'"),
                    "SELECT ROW_TEXT FROM " + p.deployed(point))), point);
        }
    }
}
