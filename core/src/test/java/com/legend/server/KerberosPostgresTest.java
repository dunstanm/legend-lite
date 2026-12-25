// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.json.Json;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.security.auth.Subject;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A QUERY RUNS IN POSTGRES AS THE PERSON WHO SENT IT (docs/designs/2026-12-24-server-auth-delegation.md): by the
 * Kerberos ticket their request hands on, checked with the server's own key; and every request that does not show who is
 * asking is refused by name before anything is opened.
 */
class KerberosPostgresTest {

    private static final PrintStream OUT = System.out;
    private static final PrintStream ERR = System.err;
    private static final ByteArrayOutputStream SAID = new ByteArrayOutputStream();
    /** Every ticket sent. */
    private static final List<String> TICKETS = new java.util.concurrent.CopyOnWriteArrayList<>();

    private static KerberosRealm realm;
    private static Served.Carried lite;
    private static HttpClient client;
    private static Subject alice;
    private static Subject bob;

    @BeforeAll
    static void aCompany() throws Exception {
        realm = new KerberosRealm(Path.of(System.getenv("TEST_TMPDIR")));
        try (Connection c = realm.administrator(); Statement s = c.createStatement()) {
            String reader = "COALESCE(NULLIF(current_setting('role'), 'none'), session_user)";
            s.execute("CREATE ROLE alice LOGIN; CREATE ROLE bob LOGIN;"
                    + " CREATE TABLE deals (owner text, item text); INSERT INTO deals VALUES ('alice', 'a1'), ('alice', 'a2'),"
                    + " ('bob', 'b1');"
                    + " CREATE TABLE policed AS SELECT * FROM deals; ALTER TABLE policed ENABLE ROW LEVEL SECURITY;"
                    + " CREATE POLICY own ON policed USING (owner = current_user);"
                    + " CREATE TABLE kept (owner text, item text);"
                    + " CREATE VIEW slow AS SELECT p.* FROM pg_sleep(11), deals p WHERE owner = 'alice';"
                    + " CREATE VIEW viewed WITH (security_barrier) AS SELECT * FROM deals WHERE owner = " + reader + ";"
                    + " CREATE FUNCTION theirs() RETURNS SETOF deals LANGUAGE sql SECURITY DEFINER AS $$ SELECT * FROM deals"
                    + " WHERE owner = " + reader + " $$; CREATE VIEW called AS SELECT * FROM theirs();"
                    + " GRANT SELECT ON deals, policed, viewed, called, slow TO alice, bob;"
                    + " GRANT SELECT, INSERT ON kept TO alice, bob");
        }
        alice = KerberosRealm.signIn("alice");
        bob = KerberosRealm.signIn("bob");
        lite = served(realm.keytab());
        client = HttpClient.newHttpClient();
        System.setOut(new PrintStream(SAID, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(SAID, true, StandardCharsets.UTF_8));
    }

    private static Served.Carried served(String keytab) throws Exception {
        Served.Carried carried = Served.on(LegendHttpServer.LITE, LegendHttpServer.NO_SOURCES,
                Transport.Listen.DEFAULT_STALL, Transport.Listen.DEFAULT_KEEP_ALIVE,
                new Transport.Limits(4, 4, 64L << 20, Duration.ofSeconds(1), Duration.ofMinutes(1)),
                LegendHttpServer.BUSY_WAIT, keytab);
        carried.server().start();
        return carried;
    }

    /** No ticket in what the server printed or in what the database wrote. */
    @AfterAll
    static void nothingKept() throws Exception {
        System.setOut(OUT);
        System.setErr(ERR);
        client.close();
        lite.server().stop();
        String written = SAID.toString(StandardCharsets.UTF_8) + realm.log();
        realm.close();
        assertFalse(TICKETS.isEmpty());
        for (String ticket : TICKETS) {
            assertFalse(written.contains(ticket.substring("Negotiate ".length())), "a ticket was written");
        }
    }

    private static String ticket(Subject person) {
        return ticket(person, "HTTP", true);
    }

    private static String ticket(Subject person, String service, boolean handedOn) {
        String ticket = KerberosRealm.ticket(person, service, handedOn);
        TICKETS.add(ticket);
        return ticket;
    }

    private static final String SERVER = "type: Postgres; specification: Static { name: 'postgres'; host: 'localhost';"
            + " port: PORT; }; auth: DelegatedKerberos;";

    private static HttpRequest.Builder ask(Served.Carried server, String operation, String connection, String query) {
        Map<String, Object> request = new LinkedHashMap<>();
        StringBuilder tables = new StringBuilder();
        for (String table : List.of("deals", "policed", "viewed", "called", "kept", "slow")) {
            tables.append(" Table ").append(table).append(" (owner VARCHAR(20), item VARCHAR(20))");
        }
        request.put("model", "###Relational\nDatabase t::DB (" + tables + " )\n###Connection\n"
                + "RelationalDatabaseConnection t::Conn { store: t::DB; " + connection.replace("PORT",
                        String.valueOf(realm.port)) + " }\n###Runtime\n"
                + "Runtime t::RT { mappings: []; connections: [ t::DB: [ db: t::Conn ] ]; }\n");
        request.put("query", Json.parse(com.legend.door.Parse.lambdaJson(query, false)));
        request.put("runtime", "t::RT");
        if (operation.equals("run")) {
            request.put("format", "json");
        }
        return HttpRequest.newBuilder().timeout(Duration.ofMinutes(1)).uri(URI.create("http://localhost:"
                + server.transport().port() + LiteV1Planning.API + "query/" + operation))
                .POST(HttpRequest.BodyPublishers.ofString(Json.toCompact(request)));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request, String... headers) throws Exception {
        if (headers.length > 0) {
            request.headers(headers);
        }
        HttpResponse<String> answer = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        for (String ticket : TICKETS) {
            assertFalse(answer.body().contains(ticket.substring("Negotiate ".length())), "a ticket in an answer");
        }
        return answer;
    }

    private static String items(String table) {
        return "|#>{t::DB." + table + "}#->select(~[item])->sort(ascending(~item))";
    }

    private static final String ASKED = "|#>{t::DB.deals}#->filter(d|$d.owner == currentUserId())->select(~[item])"
            + "->sort(ascending(~item))";

    private static void assertItems(HttpResponse<String> answer, String... items) {
        assertEquals(200, answer.statusCode(), answer.body());
        List<String> said = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([ab][0-9])\"").matcher(answer.body());
        while (m.find()) {
            said.add(m.group(1));
        }
        assertEquals(List.of(items), said, answer.body());
    }

    private static long opened() throws Exception {
        return realm.log().lines().filter(l -> l.contains("connection received")).count();
    }

    private static void noSessionLeft() throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try (Connection c = realm.administrator(); Statement s = c.createStatement()) {
            while (true) {
                try (ResultSet r = s.executeQuery("SELECT count(*) FROM pg_stat_activity WHERE usename IN ('alice', 'bob')")) {
                    r.next();
                    if (r.getInt(1) == 0) {
                        return;
                    }
                }
                assertTrue(System.nanoTime() - end < 0, "a session is left");
                Thread.sleep(20);
            }
        }
    }

    /** One request, sent by each: the query, a view, a function and the database's own policy each give them their own
     *  rows; the plan is the same bytes and holds no name. */
    @Test
    void eachGetsTheirOwnRows() throws Exception {
        for (String query : List.of(ASKED, items("viewed"), items("called"), items("policed"))) {
            assertItems(send(ask(lite, "run", SERVER, query), "Authorization", ticket(alice)), "a1", "a2");
            noSessionLeft();
            HttpResponse<String> bobs = send(ask(lite, "run", SERVER, query), "Authorization", ticket(bob));
            assertItems(bobs, "b1");
            assertTrue(bobs.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Negotiate "),
                    "the server proves itself to its caller");
            noSessionLeft();
            String plan = send(ask(lite, "plan", SERVER, query), "Authorization", ticket(alice)).body();
            assertEquals(plan, send(ask(lite, "plan", SERVER, query), "Authorization", ticket(bob)).body());
            assertFalse(plan.contains("alice") || plan.contains("bob"), plan);
        }
        assertTrue(realm.log().contains("GSS (authenticated=yes, encrypted=yes"), realm.log());
    }

    @Test
    void whatOneWritesIsWrittenAsThem() throws Exception {
        HttpResponse<String> written = send(ask(lite, "run", SERVER, "|#>{t::DB.policed}#->write(#>{t::DB.kept}#)"),
                "Authorization", ticket(bob));
        assertEquals(200, written.statusCode(), written.body());
        noSessionLeft();
        assertItems(send(ask(lite, "run", SERVER, items("kept")), "Authorization", ticket(alice)), "b1");
    }

    /** The sign-in's reads are bounded at 10 seconds, and a query's are not. */
    @Test
    void aQueryMayBeSilentForLongerThanASignIn() throws Exception {
        assertItems(send(ask(lite, "run", SERVER, items("slow")), "Authorization", ticket(alice)), "a1", "a2");
    }

    /** Requests of both at once, on the server's several threads: neither ever gets the other's rows. */
    @Test
    void bothAtOnce() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> asked = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            asked.add(client.sendAsync(ask(lite, "run", SERVER, items("policed")).header("Authorization",
                    ticket(i % 2 == 0 ? alice : bob)).build(), HttpResponse.BodyHandlers.ofString()));
        }
        for (int i = 0; i < asked.size(); i++) {
            assertItems(asked.get(i).get(), i % 2 == 0 ? new String[] {"a1", "a2"} : new String[] {"b1"});
        }
        noSessionLeft();
    }

    private static void refused(HttpResponse<String> answer, String words) {
        assertEquals(401, answer.statusCode(), answer.body());
        assertEquals("signIn", ((Json.Obj) Json.parse(answer.body())).getString("kind"), answer.body());
        assertTrue(answer.body().contains(words), answer.body());
        assertTrue(answer.headers().allValues("WWW-Authenticate").contains("Negotiate"), answer.headers().toString());
    }

    @Test
    void whoeverDoesNotShowWhoTheyAreIsRefusedAndNothingIsOpened() throws Exception {
        long before = opened();
        refused(send(ask(lite, "run", SERVER, ASKED)), "carried no Kerberos ticket");
        refused(send(ask(lite, "run", SERVER, ASKED), "Authorization", "Basic YWxpY2U6cHc="), "carried no Kerberos ticket");
        refused(send(ask(lite, "run", SERVER, ASKED), "Authorization", "Negotiate bGV0IG1lIGlu"), "forged");
        refused(send(ask(lite, "run", SERVER, ASKED), "Authorization", "Negotiate ???"), "forged");
        refused(send(ask(lite, "run", SERVER, ASKED), "Authorization", ticket(KerberosRealm.signIn("late"))), "ended");
        refused(send(ask(lite, "run", SERVER, ASKED), "Authorization", ticket(alice, "postgres", true)),
                "for another service");
        refused(send(ask(lite, "run", SERVER, ASKED), "Authorization", ticket(alice, "HTTP", false)),
                "was not handed on");
        assertEquals(before, opened());
        String once = ticket(alice);
        assertItems(send(ask(lite, "run", SERVER, ASKED), "Authorization", once), "a1", "a2");
        before = opened();
        refused(send(ask(lite, "run", SERVER, ASKED), "Authorization", once), "sent before");
        assertEquals(before, opened());
        Served.Carried keyless = served(null);
        try {
            refused(send(ask(keyless, "run", SERVER, ASKED), "Authorization", ticket(alice)), "--kerberos-keytab");
        } finally {
            keyless.server().stop();
        }
        assertEquals(before, opened());
    }

    /** A page of another site, in the browser of someone whose ticket it attaches by itself. */
    @Test
    void anotherSitesPageIsRefusedBeforeTheTicketIsRead() throws Exception {
        long before = opened();
        for (String page : List.of("https://elsewhere.example", "null", "http://localhost.elsewhere.example")) {
            HttpResponse<String> answer = send(ask(lite, "run", SERVER, ASKED).header("Content-Type", "text/plain"),
                    "Origin", page, "Authorization", ticket(alice));
            assertEquals(403, answer.statusCode(), answer.body());
        }
        assertEquals(before, opened());
        // a page let through is never told that it may read what a ticket got
        HttpResponse<String> near = send(ask(lite, "run", SERVER, ASKED), "Origin", "http://localhost:3000",
                "Authorization", ticket(alice));
        assertEquals(200, near.statusCode());
        assertTrue(near.headers().firstValue("Access-Control-Allow-Credentials").isEmpty());
        assertEquals("Content-Type", near.headers().firstValue("Access-Control-Allow-Headers").orElseThrow());
    }

    /** What a model writes for a host or a database is that and nothing more: no setting of the driver's. */
    @Test
    void aModelSetsNothingOfTheSession() throws Exception {
        for (String name : List.of("postgres?user=bob", "postgres?options=-c%20role=bob", "postgres&user=bob",
                "postgres?gssEncMode=disable")) {
            HttpResponse<String> answer = send(ask(lite, "run", SERVER.replace("'postgres'", "'" + name + "'"), ASKED),
                    "Authorization", ticket(alice));
            assertEquals(500, answer.statusCode(), answer.body());
            assertTrue(answer.body().contains("database \\\"" + name + "\\\" does not exist"), answer.body());
        }
        long before = opened();
        HttpResponse<String> host = send(ask(lite, "run", SERVER.replace("'localhost'", "'localhost:" + realm.port
                + "/postgres?user=bob&x='"), ASKED), "Authorization", ticket(alice));
        assertNotEquals(200, host.statusCode());
        assertTrue(host.body().contains("no host's name"), host.body());
        assertEquals(before, opened());
    }

    @Test
    void anyOtherConnectionRunsAsItDid() throws Exception {
        String duck = "type: DuckDB; specification: DuckDB { }; auth: Test;";
        HttpResponse<String> answer = send(ask(lite, "run", duck, "|1 + 1"));
        assertEquals(200, answer.statusCode(), answer.body());
        HttpResponse<String> password = send(ask(lite, "run", SERVER.replace("DelegatedKerberos;",
                "UserNamePassword { userNameVaultReference: 'U'; passwordVaultReference: 'P'; };"), ASKED));
        assertEquals(400, password.statusCode(), password.body());
        assertTrue(password.body().contains("VaultUserNamePassword authentication is not implemented"), password.body());
    }
}
