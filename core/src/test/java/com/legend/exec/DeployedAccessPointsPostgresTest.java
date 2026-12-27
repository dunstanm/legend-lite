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
        return read(p, user, zone, List.of(), sql);
    }

    /** {@code sql}'s rows, read by {@code user} in a session that has first run {@code first}. */
    private List<String> read(Project p, String user, String zone, List<String> first, String sql) {
        try (Sessions.Session reader = TestBackends.postgresAt("jdbc:postgresql://127.0.0.1:" + EmbeddedPostgres.shared().port()
                + "/" + names.get(p.database.body()) + "?user=" + user)) {
            Fixture asked = Fixture.on(reader, DatabaseType.Postgres);
            asked.execute("SET TimeZone = '" + zone + "'");
            first.forEach(asked::execute);
            return asked.texts(sql).stream().map(r -> String.join(",", r)).toList();
        }
    }

    /** {@inheritDoc} The driver takes no session that writes a date another way, so the stranger is a function that
     *  sets each for its own call. */
    @Override
    List<String> readAsAStranger(Project p, String zone, List<String> columns, String from) {
        String stranger = "t_stranger_" + Long.toHexString(System.nanoTime());
        StringBuilder sets = new StringBuilder();
        strangers(zone).forEach((name, value) -> sets.append(" SET ").append(name).append(" = ").append(value));
        // a function takes a hundred arguments at most: the columns are joined fifty at a time
        List<String> joined = new ArrayList<>();
        for (int i = 0; i < columns.size(); i += 50) {
            joined.add("concat_ws(',', " + String.join(", ", columns.subList(i, Math.min(i + 50, columns.size()))) + ")");
        }
        p.change("CREATE FUNCTION " + stranger + "() RETURNS SETOF text LANGUAGE sql" + sets + " AS $f$ SELECT concat_ws(',', "
                + String.join(", ", joined) + ") FROM " + from + " ORDER BY 1 $f$");
        return read(p, zone, "SELECT * FROM " + stranger + "()");
    }

    @Override
    Map<String, String> strangers(String zone) {
        Map<String, String> set = new java.util.LinkedHashMap<>();
        set.put("TimeZone", "'" + zone + "'");
        set.put("DateStyle", "'German, DMY'");
        set.put("IntervalStyle", "'sql_standard'");
        set.put("timezone_abbreviations", "'India'");
        set.put("extra_float_digits", "-3");
        set.put("bytea_output", "'escape'");
        // read when a text is made, which a view's and a function's body was by lite: a reader's change nothing
        set.put("array_nulls", "off");
        set.put("transform_null_equals", "on");
        set.put("standard_conforming_strings", "off");
        set.put("escape_string_warning", "off");
        set.put("backslash_quote", "off");
        set.put("quote_all_identifiers", "on");
        set.put("search_path", "pg_temp");
        return set;
    }

    @Override
    Map<String, String> settings(Project p) {
        Map<String, String> all = new java.util.LinkedHashMap<>();
        server().texts("SELECT name, category FROM pg_settings WHERE context IN ('user', 'superuser')").forEach(r ->
                all.put(r.get(0), r.get(1)));
        return all;
    }

    @Override
    Map<String, List<String>> changeNoAnswer() {
        return Map.of(
                "a part of a number's or a date's text that a locale writes: the patterns lite writes hold none", List.of(
                        "lc_numeric", "lc_time", "lc_monetary"),
                "a text lite writes searches no text, holds no XML and reads no index of its own making", List.of(
                        "default_text_search_config", "xmlbinary", "xmloption", "gin_fuzzy_search_limit"),
                "how the server talks to its client, the characters and the words of a message: no answer", List.of(
                        "client_encoding", "client_min_messages", "icu_validation_level", "lc_messages"),
                "what a statement that makes or maintains something is given: a read makes nothing", List.of(
                        "check_function_bodies", "createrole_self_grant", "default_table_access_method", "default_tablespace",
                        "default_toast_compression", "temp_tablespaces", "gin_pending_list_limit", "vacuum_failsafe_age",
                        "vacuum_freeze_min_age", "vacuum_freeze_table_age", "vacuum_multixact_failsafe_age",
                        "vacuum_multixact_freeze_min_age", "vacuum_multixact_freeze_table_age", "lo_compat_privileges",
                        "local_preload_libraries", "session_preload_libraries", "dynamic_library_path"),
                "a transaction's kind, and whether or how long a statement may run: a read answers the same or fails", List.of(
                        "default_transaction_deferrable", "default_transaction_isolation", "default_transaction_read_only",
                        "transaction_deferrable", "transaction_isolation", "transaction_read_only", "session_replication_role",
                        "statement_timeout", "lock_timeout", "idle_in_transaction_session_timeout", "idle_session_timeout",
                        "restrict_nonsystem_relation_kind", "row_security"),
                "the order of rows that no sort puts in one, which is no answer", List.of("synchronize_seqscans"),
                "how the server connects, plans, uses memory and disk, logs, counts and debugs its own work", List.of(
                        "Connections and Authentication / Authentication", "Connections and Authentication / TCP Settings",
                        "Developer Options", "Error Handling", "Lock Management", "Query Tuning / Genetic Query Optimizer",
                        "Query Tuning / Other Planner Options", "Query Tuning / Planner Cost Constants",
                        "Query Tuning / Planner Method Configuration", "Replication / Sending Servers",
                        "Reporting and Logging / Process Title", "Reporting and Logging / What to Log",
                        "Reporting and Logging / When to Log", "Resource Usage / Asynchronous Behavior",
                        "Resource Usage / Cost-Based Vacuum Delay", "Resource Usage / Disk", "Resource Usage / Memory",
                        "Statistics / Cumulative Query and Index Statistics", "Statistics / Monitoring",
                        "Write-Ahead Log / Settings"));
    }

    @Override
    String named(String name, String value) {
        return name + " => " + value;
    }

    @Override
    String list(String... values) {
        return "ARRAY[" + String.join(", ", values) + "]";
    }

    @Override
    String emptyList() {
        return "'{}'";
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

    /** Each reader reads the rows that are theirs, through the view and through the function, with no right on the
     *  table: deployed by one user and read by others, so the text holds no user. The user is the role a session acts
     *  as: one it took with SET ROLE, else the one it signed in as. */
    @Test
    void eachReaderReadsTheirOwnRows() throws Exception {
        String a = "a" + java.util.UUID.randomUUID().toString().substring(0, 7);
        String b = "b" + java.util.UUID.randomUUID().toString().substring(0, 7);
        roles.addAll(List.of(a, b));
        Project p = new Project(database(), ASKING);
        p.load("ID,VENUE,QTY,DAY,PX,SEEN,OK\n1," + a + ",1,2026-12-24,1,2026-12-24 10:00:00,true\n2," + b
                + ",2,2026-12-24,1,2026-12-24 10:00:00,true\n3," + a + ",3,2026-12-24,1,2026-12-24 10:00:00,true\n");
        p.deploy();
        String upTo = p.deployed("mine_up_to") + "(BIGINT)";
        p.change("CREATE ROLE " + a + " LOGIN", "CREATE ROLE " + b + " LOGIN", "GRANT USAGE ON SCHEMA t__desk TO " + a + ", "
                + b, "GRANT SELECT ON " + p.deployed("mine") + " TO " + a + ", " + b, "GRANT EXECUTE ON FUNCTION " + upTo
                        + " TO " + a + ", " + b, "GRANT " + b + " TO " + a);
        String view = "SELECT CAST(id AS VARCHAR) FROM " + p.deployed("mine") + " ORDER BY 1";
        String function = "SELECT CAST(id AS VARCHAR) FROM " + called(p.deployed("mine_up_to"), "2") + " ORDER BY 1";
        assertEquals(List.of("1", "3"), read(p, a, UTC, view));
        assertEquals(List.of("1"), read(p, a, UTC, function));
        assertEquals(List.of("2"), read(p, b, UTC, view));
        assertEquals(List.of("2"), read(p, b, UTC, function));
        refused("permission denied for table trade", () -> read(p, a, UTC, "SELECT id FROM public.trade"));
        // the one who deployed them has no row of that name
        assertEquals(List.of(), read(p, "postgres", UTC, view));
        // a role taken, and a session made another user's by one who may
        assertEquals(List.of("2"), read(p, a, UTC, List.of("SET ROLE " + b), view));
        assertEquals(List.of("2"), read(p, a, UTC, List.of("SET ROLE " + b), function));
        refused("permission denied to set role", () -> read(p, b, UTC, List.of("SET ROLE " + a), view));
        assertEquals(List.of("1", "3"), read(p, "postgres", UTC, List.of("SET SESSION AUTHORIZATION " + a), view));
        assertEquals(List.of("1"), read(p, "postgres", UTC, List.of("SET SESSION AUTHORIZATION " + a), function));
        assertEquals(List.of("2"), read(p, "postgres", UTC, List.of("SET SESSION AUTHORIZATION " + a, "SET ROLE " + b), view));
        assertEquals(List.of("2"), read(p, "postgres", UTC, List.of("SET SESSION AUTHORIZATION " + a, "SET ROLE " + b),
                function));
        // the view lets no reader's own function see the rows it hides
        assertEquals(List.of("{security_barrier=true}"), read(p, UTC, "SELECT CAST(c.reloptions AS VARCHAR) FROM pg_class c"
                + " JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 't__desk' AND c.relname = 'mine'"));
    }

    /** A desk's rows for those a table says are on it: the text asks who reads it in a query inside another, and the view
     *  and the function are each reader's own there too, the view as the kind that hides what it leaves out. */
    @Test
    void eachReaderReadsTheRowsOfTheirDesks() throws Exception {
        String a = "a" + java.util.UUID.randomUUID().toString().substring(0, 7);
        String b = "b" + java.util.UUID.randomUUID().toString().substring(0, 7);
        roles.addAll(List.of(a, b));
        String mine = MARK + "->filter(m|($m.KEY == currentUserId()) && ($m.SECTOR == $f.DESK))";
        Map<String, String> filters = Map.of("counted", mine + "->size() > 0", "some", mine + "->isNotEmpty()", "within",
                "$f.DESK->in(" + MARK + "->filter(m|$m.KEY == currentUserId())->select(~[SECTOR]))");
        List<String> points = new ArrayList<>();
        filters.forEach((name, filter) -> {
            points.add(name + ": LH(|" + FILL + "->filter(f|" + filter + ")->select(~[ID]))");
            points.add(name + "_up_to: LH(n: Integer[1]|" + FILL + "->filter(f|(" + filter + ") && ($f.ID <= $n))->select(~[ID]))");
        });
        Project p = new Project(database(), String.join(", ", points));
        p.load("Fills", "FILL", FILLS);
        p.load("Marks", "MARK", "NO,KEY,MARKED,PRICE,SECTOR\n1," + a + ",,,A\n2," + b + ",,,B\n3," + b + ",,,C\n4,,,,A\n");
        p.deploy();
        p.change("CREATE ROLE " + a + " LOGIN", "CREATE ROLE " + b + " LOGIN", "GRANT USAGE ON SCHEMA t__desk TO " + a + ", " + b,
                "GRANT SELECT ON ALL TABLES IN SCHEMA t__desk TO " + a + ", " + b, "GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA t__desk TO "
                        + a + ", " + b);
        for (String name : filters.keySet()) {
            String view = "SELECT CAST(id AS VARCHAR) FROM " + p.deployed(name) + " ORDER BY 1";
            String function = "SELECT CAST(id AS VARCHAR) FROM " + called(p.deployed(name + "_up_to"), "5") + " ORDER BY 1";
            assertEquals(List.of("1", "2", "3", "4"), read(p, a, UTC, view), name);
            assertEquals(List.of("1", "2", "3", "4"), read(p, a, UTC, function), name);
            assertEquals(List.of("5", "6", "7", "8", "9"), read(p, b, UTC, view), name);
            assertEquals(List.of("5"), read(p, b, UTC, function), name);
            assertEquals(List.of(), read(p, "postgres", UTC, view), name);
            assertEquals(List.of("{security_barrier=true}"), read(p, UTC, "SELECT CAST(c.reloptions AS VARCHAR) FROM pg_class c"
                    + " JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 't__desk' AND c.relname = '" + name + "'"));
        }
    }

    private static void refused(String words, org.junit.jupiter.api.function.Executable read) {
        String said = String.valueOf(assertThrows(DataError.class, read).getMessage());
        assertTrue(said.contains(words), said);
    }
}
