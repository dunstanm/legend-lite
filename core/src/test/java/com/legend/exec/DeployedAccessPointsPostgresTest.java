// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.error.DataError;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;
import com.legend.testing.EmbeddedPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link DeployedAccessPoints} on a Postgres server. A reader signs in as the server's own account, or as a role the
 *  test makes. */
class DeployedAccessPointsPostgresTest extends DeployedAccessPoints {

    private final List<Sessions.Session> databases = new ArrayList<>();
    private final Map<String, String> names = new HashMap<>();
    private final List<String> roles = new ArrayList<>();

    @Override
    DatabaseType type() {
        return DatabaseType.Postgres;
    }

    /** The connection names no user, so its driver signs in as the account this test runs as: the server's own, which
     *  the target's {@code user.name} says. */
    @Override
    Db database() {
        databases.add(TestBackends.of(DatabaseType.Postgres).openWorkspaceSession());
        String name = server().texts("SELECT current_database()").getFirst().getFirst();
        String body = "type: Postgres; specification: Static { name: '" + name + "'; host: '127.0.0.1'; port: "
                + EmbeddedPostgres.shared().port() + "; }; auth: Test;";
        names.put(body, name);
        return new Db(body, "t", null);
    }

    private Fixture server() {
        return Fixture.on(databases.getLast());
    }

    @AfterEach
    void drop() {
        databases.forEach(Sessions.Session::close);
        try (Sessions.Session any = TestBackends.of(DatabaseType.Postgres).openWorkspaceSession()) {
            roles.forEach(role -> Fixture.on(any).execute("DROP ROLE IF EXISTS " + role));
        }
    }

    @Override
    List<String> read(Project p, String zone, String sql) {
        return read(p, "postgres", zone, sql);
    }

    private List<String> read(Project p, String user, String zone, String sql) {
        try (Sessions.Session reader = TestBackends.postgresAt("jdbc:postgresql://127.0.0.1:" + EmbeddedPostgres.shared().port()
                + "/" + names.get(p.database.body()) + "?user=" + user)) {
            Fixture asked = Fixture.on(reader, DatabaseType.Postgres);
            asked.execute("SET TimeZone = '" + zone + "'");
            return asked.texts(sql).stream().map(r -> String.join(",", r)).toList();
        }
    }

    /** {@inheritDoc} The driver takes no session that writes a date another way, so the stranger is a function that
     *  sets its own: German dates. */
    @Override
    List<String> readAsAStranger(Project p, String zone, List<String> columns, String from) {
        String stranger = "t_stranger_" + Long.toHexString(System.nanoTime());
        p.change("CREATE FUNCTION " + stranger + "() RETURNS SETOF text LANGUAGE sql SET TimeZone = '" + zone
                + "' SET DateStyle = 'German, DMY' AS $f$ SELECT concat_ws(',', " + String.join(", ", columns) + ") FROM "
                + from + " ORDER BY 1 $f$");
        return read(p, zone, "SELECT * FROM " + stranger + "()");
    }

    @Override
    String named(String name, String value) {
        return name + " => " + value;
    }

    @Override
    String unmarked(String name) {
        return "COMMENT ON FUNCTION " + name + "(VARCHAR, DATE) IS NULL";
    }

    /** A reader with a right on the view alone reads it, and one with none does not; a function is called by those
     *  given the right to, and by nobody else. Rights stay when it is deployed again, and go with a view whose columns
     *  changed. */
    @Test
    void aReaderNeedsARightOnTheViewAndNoneOnItsTables() throws Exception {
        Db database = database();
        Project p = new Project(database, FIRST);
        p.load(TRADES);
        p.deploy();
        String reader = "ap_reader_" + Long.toHexString(System.nanoTime());
        String other = "ap_other_" + Long.toHexString(System.nanoTime());
        roles.addAll(List.of(reader, other));
        String at = p.deployed("at") + "(VARCHAR, DATE)";
        p.change("CREATE ROLE " + reader + " LOGIN", "CREATE ROLE " + other + " LOGIN", "GRANT USAGE ON SCHEMA t__desk TO "
                + reader + ", " + other, "GRANT SELECT ON " + p.deployed("trades") + " TO " + reader, "GRANT EXECUTE ON FUNCTION "
                        + at + " TO " + reader);
        String its = "SELECT CAST(ID AS VARCHAR) FROM " + p.deployed("trades") + " ORDER BY 1";
        String called = "SELECT CAST(ID AS VARCHAR) FROM " + called(p.deployed("at"), "'XLON'", "DATE '2026-01-01'");
        for (int deploys = 1; deploys <= 2; deploys++) {
            assertEquals(List.of("1", "2", "3"), read(p, reader, UTC, its));
            assertEquals(List.of("1"), read(p, reader, UTC, called));
            refused("permission denied for table trade", () -> read(p, reader, UTC, "SELECT id FROM public.trade"));
            refused("permission denied for view trades", () -> read(p, other, UTC, its));
            refused("permission denied for function at", () -> read(p, other, UTC, called));
            p.deploy();
        }
        new Project(database, SECOND).deploy();
        refused("permission denied for view trades", () -> read(p, reader, UTC, its));
    }

    /** A reader whose session writes a date another way reads the text lite answers: the view's text says the digits. The
     *  driver takes no session of another style, so the reader is a function that sets it for its own call. */
    @Test
    void aReaderWhoWritesDatesAnotherWayReadsLitesText() throws Exception {
        Project p = new Project(database(), FIRST);
        p.load(TRADES);
        p.deploy();
        p.change("CREATE FUNCTION t_reader() RETURNS TABLE (theirs text, lites text) LANGUAGE sql SET DateStyle = 'German, DMY'"
                + " AS 'SELECT CAST(day AS VARCHAR), daytext FROM " + p.deployed("trades") + " ORDER BY id'");
        assertEquals(List.of("24.12.2026,2026-12-24", "23.12.2026,2026-12-23", "20.12.2026,2026-12-20"), read(p, UTC,
                "SELECT theirs, lites FROM t_reader()"));
    }

    private static void refused(String words, org.junit.jupiter.api.function.Executable read) {
        String said = String.valueOf(assertThrows(DataError.class, read).getMessage());
        assertTrue(said.contains(words), said);
    }
}
