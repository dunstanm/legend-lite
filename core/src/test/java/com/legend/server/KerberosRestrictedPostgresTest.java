// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.json.Json;
import com.legend.testing.EmbeddedKerberosPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.security.auth.Subject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A QUERY RUNS IN POSTGRES AS A PERSON WHO HANDED NO TICKET ON (docs/designs/2026-12-24-server-auth-delegation.md, "The
 * restricted kind"): lite's own account asks MIT's login server for one in their name, and gets it for the services listed
 * for that account and no other.
 */
class KerberosRestrictedPostgresTest {

    private static final String ACCOUNT = "HTTP/localhost@LITE.TEST";

    private static EmbeddedKerberosPostgres realm;
    private static Served.Carried lite;
    private static HttpClient client;
    private static Subject alice;
    private static Subject bob;

    @BeforeAll
    static void aCompany() throws Exception {
        realm = EmbeddedKerberosPostgres.restricted(Path.of(System.getenv("TEST_TMPDIR")));
        realm.change("CREATE ROLE alice LOGIN", "CREATE ROLE bob LOGIN", "CREATE ROLE carol LOGIN",
                "CREATE TABLE policed (owner text, item text)",
                "INSERT INTO policed VALUES ('alice', 'a1'), ('alice', 'a2'), ('bob', 'b1')",
                "ALTER TABLE policed ENABLE ROW LEVEL SECURITY",
                "CREATE POLICY own ON policed USING (owner = current_user)",
                "GRANT SELECT ON policed TO alice, bob, carol");
        alice = EmbeddedKerberosPostgres.signIn("alice");
        bob = EmbeddedKerberosPostgres.signIn("bob");
        lite = served(ACCOUNT);
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    static void closed() throws Exception {
        client.close();
        lite.server().stop();
        realm.close();
    }

    private static Served.Carried served(String account) throws Exception {
        Served.Carried carried = Served.on(LegendHttpServer.LITE, LegendHttpServer.NO_SOURCES,
                Transport.Listen.DEFAULT_STALL, Transport.Listen.DEFAULT_KEEP_ALIVE,
                new Transport.Limits(4, 4, 64L << 20, Duration.ofSeconds(1), Duration.ofMinutes(1)),
                LegendHttpServer.BUSY_WAIT, realm.keytab(), account);
        carried.server().start();
        return carried;
    }

    private static final String MODEL = """
            ###Relational
            Database t::DB ( Table policed (owner VARCHAR(20), item VARCHAR(20)) )
            ###Connection
            RelationalDatabaseConnection t::Conn
            {
              store: t::DB;
              type: Postgres; specification: Static { name: 'postgres'; host: 'localhost'; port: 5432; }; auth: DelegatedKerberos;
            }
            ###Runtime
            Runtime t::RT { mappings: []; connections: [ t::DB: [ db: t::Conn ] ]; }
            """;

    private static final String QUERY = "|#>{t::DB.policed}#->select(~[item])->sort(ascending(~item))";

    private static HttpRequest ask(Served.Carried server, String host, String ticket) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", MODEL.replace("5432", String.valueOf(realm.port())).replace("'localhost'", "'" + host + "'"));
        request.put("query", Json.parse(com.legend.door.Parse.lambdaJson(QUERY, false)));
        request.put("runtime", "t::RT");
        request.put("format", "json");
        return HttpRequest.newBuilder().timeout(Duration.ofMinutes(1)).header("Authorization", ticket)
                .uri(URI.create("http://localhost:" + server.transport().port() + LiteV1Planning.API + "query/run"))
                .POST(HttpRequest.BodyPublishers.ofString(Json.toCompact(request))).build();
    }

    private static HttpResponse<String> send(HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    /** A ticket for lite alone. */
    private static String ticket(Subject person) {
        return EmbeddedKerberosPostgres.ticket(person, "HTTP", false);
    }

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

    private static void refused(HttpResponse<String> answer, String person, String service) {
        assertEquals(403, answer.statusCode(), answer.body());
        assertEquals("signIn", ((Json.Obj) Json.parse(answer.body())).getString("kind"), answer.body());
        assertTrue(answer.body().contains("no ticket to " + service + " in the name of " + person + "@LITE.TEST"),
                answer.body());
        assertTrue(answer.body().contains("on the list of services"), answer.body());
        assertFalse(answer.headers().allValues("WWW-Authenticate").contains("Negotiate"), "they are not asked again");
    }

    @Test
    void eachGetsTheirOwnRowsAndHandsNothingOn() throws Exception {
        assertItems(send(ask(lite, "localhost", ticket(alice))), "a1", "a2");
        assertItems(send(ask(lite, "localhost", ticket(bob))), "b1");
        assertItems(send(ask(lite, "localhost", ticket(alice))), "a1", "a2");
        assertTrue(realm.log().contains("GSS (authenticated=yes, encrypted=yes"), realm.log());
        assertTrue(realm.log().lines().noneMatch(l -> l.contains("principal=HTTP/")), "never as lite's own account");
    }

    @Test
    void whoHandsTheirTicketOnIsServedAsBefore() throws Exception {
        assertItems(send(ask(lite, "localhost", EmbeddedKerberosPostgres.ticket(bob, "HTTP", true))), "b1");
    }

    @Test
    void bothAtOnce() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> asked = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            asked.add(client.sendAsync(ask(lite, "localhost", ticket(i % 2 == 0 ? alice : bob)),
                    HttpResponse.BodyHandlers.ofString()));
        }
        for (int i = 0; i < asked.size(); i++) {
            assertItems(asked.get(i).get(), i % 2 == 0 ? new String[] {"a1", "a2"} : new String[] {"b1"});
        }
    }

    /** The login server gives lite's account a ticket of 10 seconds. */
    @Test
    void theServersAccountSignsInAgain() throws Exception {
        assertItems(send(ask(lite, "localhost", ticket(bob))), "b1");
        Thread.sleep(11_000);
        assertItems(send(ask(lite, "localhost", ticket(bob))), "b1");
    }

    /** The same Postgres by a name that is not listed, and a person nobody may act for. */
    @Test
    void whatTheLoginServerDoesNotListIsRefusedAndNothingIsOpened() throws Exception {
        long before = opened();
        refused(send(ask(lite, "127.0.0.1", ticket(alice))), "alice", "postgres/127.0.0.1");
        refused(send(ask(lite, "localhost", ticket(EmbeddedKerberosPostgres.signIn("carol")))), "carol",
                "postgres/localhost");
        assertEquals(before, opened());
    }

    /** Its silence is said as that, never as its refusal, for a ticket handed on too; and lite goes on once it is back. */
    @Test
    void aLoginServerThatIsDownIsNamed() throws Exception {
        List<String> tickets = List.of(ticket(alice), EmbeddedKerberosPostgres.ticket(alice, "HTTP", true), ticket(alice));
        long before = opened();
        realm.withNoLoginServer(() -> {
            for (String ticket : tickets.subList(0, 2)) {
                HttpResponse<String> answer = send(ask(lite, "localhost", ticket));
                assertEquals(500, answer.statusCode(), answer.body());
                assertTrue(answer.body().contains("Connection refused"), answer.body());
                assertFalse(answer.body().contains("on the list"), answer.body());
            }
            Thread.sleep(11_000);
            HttpResponse<String> later = send(ask(lite, "localhost", tickets.get(2)));
            assertEquals(403, later.statusCode(), later.body());
            assertTrue(later.body().contains("this server's own account is not signed in"), later.body());
            return null;
        });
        assertEquals(before, opened());
        assertItems(send(ask(lite, "localhost", ticket(alice))), "a1", "a2");
    }

    /** A ticket handed on needs no list, and a host the login server does not know is on none. */
    @Test
    void aHostTheLoginServerDoesNotKnowIsNamed() throws Exception {
        HttpResponse<String> answer = send(ask(lite, "nowhere.invalid", EmbeddedKerberosPostgres.ticket(alice, "HTTP", true)));
        assertEquals(500, answer.statusCode(), answer.body());
        assertTrue(answer.body().contains("Server not found in Kerberos database"), answer.body());
        assertItems(send(ask(lite, "127.0.0.1", EmbeddedKerberosPostgres.ticket(alice, "HTTP", true))), "a1", "a2");
    }

    @Test
    void aServerWithNoAccountAsksForNobody() throws Exception {
        Served.Carried keyed = served(null);
        try {
            HttpResponse<String> answer = send(ask(keyed, "localhost", ticket(alice)));
            assertEquals(403, answer.statusCode(), answer.body());
            assertTrue(answer.body().contains("alice@LITE.TEST was not handed on"), answer.body());
        } finally {
            keyed.server().stop();
        }
    }

    @Test
    void anAccountThatCannotSignInStartsNoServer() throws Exception {
        for (String account : List.of("HTTP/elsewhere@LITE.TEST", "alice@LITE.TEST")) {
            String said = assertThrows(IllegalArgumentException.class, () -> served(account)).getMessage();
            assertTrue(said.contains("--kerberos-principal " + account), said);
        }
        assertTrue(assertThrows(IllegalArgumentException.class, () -> KerberosKey.in(null, ACCOUNT)).getMessage()
                .contains("--kerberos-keytab"));
        Path empty = Files.createTempFile(Path.of(System.getenv("TEST_TMPDIR")), "none", ".keytab");
        assertThrows(IllegalArgumentException.class, () -> KerberosKey.in(empty.toString(), ACCOUNT));
    }
}
