// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.testing;

import org.apache.kerby.kerberos.kerb.KrbException;
import org.apache.kerby.kerberos.kerb.identity.backend.MemoryIdentityBackend;
import org.apache.kerby.kerberos.kerb.request.KdcClientRequest;
import org.apache.kerby.kerberos.kerb.server.KdcConfigKey;
import org.apache.kerby.kerberos.kerb.server.SimpleKdcServer;
import org.apache.kerby.kerberos.kerb.type.KerberosTime;
import org.apache.kerby.kerberos.kerb.type.ad.AuthorizationData;
import org.apache.kerby.kerberos.kerb.type.base.KrbMessageType;
import org.apache.kerby.kerberos.kerb.type.ticket.EncTicketPart;
import org.apache.kerby.kerberos.kerb.type.ticket.TicketFlag;
import org.ietf.jgss.GSSContext;
import org.ietf.jgss.GSSManager;
import org.ietf.jgss.GSSName;
import org.ietf.jgss.Oid;

import javax.security.auth.Subject;
import javax.security.auth.callback.Callback;
import javax.security.auth.callback.PasswordCallback;
import javax.security.auth.login.AppConfigurationEntry;
import javax.security.auth.login.Configuration;
import javax.security.auth.login.LoginContext;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A COMPANY'S SIGN-IN, FOR A TEST: a Kerberos server in this process (Apache Kerby; or MIT's, {@link #restricted}) that knows alice, bob, lite's server
 * and a database, and that database: a Postgres that lets a person in by their ticket alone, and its own administrator
 * freely.
 */
public final class EmbeddedKerberosPostgres implements AutoCloseable {

    private static final String REALM = "LITE.TEST";

    /** Whose tickets are ended as they are made. */
    private static final String LATE = "late";

    /** Kerby hands a ticket on without marking it so, and the JDK's client refuses the answer: marked here. */
    public static final class Backend extends MemoryIdentityBackend {
        @Override
        public AuthorizationData getIdentityAuthorizationData(KdcClientRequest request, EncTicketPart ticket)
                throws KrbException {
            if (request.getMsgType() == KrbMessageType.TGS_REQ) {
                if (request.getServerEntry().getPrincipalName().startsWith("krbtgt/")
                        || request.getTgt().getEncPart().getFlags().isFlagSet(TicketFlag.FORWARDED)) {
                    ticket.getFlags().setFlag(TicketFlag.FORWARDED);
                }
                if (ticket.getCname().getName().startsWith(LATE)
                        && request.getServerEntry().getPrincipalName().startsWith("HTTP/")) {
                    ticket.setEndTime(new KerberosTime(System.currentTimeMillis()
                            - TimeUnit.HOURS.toMillis(1)));
                }
            }
            return super.getIdentityAuthorizationData(request, ticket);
        }
    }

    private final Path dir;
    private final AutoCloseable loginServer;
    private final Process postgres;
    private final int port;

    public EmbeddedKerberosPostgres(Path tmp) throws Exception {
        this(tmp, false);
    }

    /** A company whose login server is MIT's and lets lite's account act for people towards the services it lists
     *  ({@link MitLoginServer}), which Kerby cannot. */
    public static EmbeddedKerberosPostgres restricted(Path tmp) throws Exception {
        return new EmbeddedKerberosPostgres(tmp, true);
    }

    private EmbeddedKerberosPostgres(Path tmp, boolean restricted) throws Exception {
        dir = Files.createTempDirectory(tmp, "realm");
        int kdcPort = freePort();
        // a host is the name as it is written: MIT's library otherwise adds this machine's own DNS domain to `localhost`
        Path conf = Files.writeString(dir.resolve("krb5.conf"), """
                [libdefaults]
                 default_realm = LITE.TEST
                 forwardable = true
                 udp_preference_limit = 1
                 dns_lookup_kdc = false
                 dns_lookup_realm = false
                 rdns = false
                 dns_canonicalize_hostname = false
                 qualify_shortname = ""
                [realms]
                 LITE.TEST = {
                  kdc = localhost:KDC
                 }
                [domain_realm]
                 localhost = LITE.TEST
                """.replace("KDC", String.valueOf(kdcPort)));
        loginServer = restricted ? new MitLoginServer(dir, conf, kdcPort, freePort(), dir) : kerby(kdcPort);
        // once it has started: Kerby names a file of its own there
        System.setProperty("java.security.krb5.conf", conf.toString());
        port = freePort();
        postgres = postgres(conf);
    }

    private AutoCloseable kerby(int kdcPort) throws Exception {
        SimpleKdcServer kdc = new SimpleKdcServer();
        kdc.setWorkDir(Files.createDirectory(dir.resolve("kdc")).toFile());
        kdc.setKdcHost("localhost");
        kdc.setKdcRealm(REALM);
        kdc.setAllowUdp(false);
        kdc.setAllowTcp(true);
        kdc.setKdcTcpPort(kdcPort);
        kdc.getBackendConfig().setString("kdc_identity_backend", Backend.class.getName());
        // Kerby asks for a proof of the password without naming the kind MIT's kinit gives, and kinit then gives none: it is
        // not asked for, and only who knows the password can open the ticket
        kdc.getKdcConfig().setBoolean(KdcConfigKey.PREAUTH_REQUIRED, false);
        kdc.init();
        kdc.start();
        for (String person : List.of("alice", "bob", LATE)) {
            kdc.createPrincipal(person, password(person));
        }
        kdc.createPrincipals("HTTP/localhost", "postgres/localhost");
        kdc.exportPrincipal("HTTP/localhost", dir.resolve("lite.keytab").toFile());
        kdc.exportPrincipal("postgres/localhost", dir.resolve("postgres.keytab").toFile());
        return kdc::stop;
    }

    /** {@code work} while MIT's login server ({@link #restricted}) is down. */
    public void withNoLoginServer(java.util.concurrent.Callable<?> work) throws Exception {
        MitLoginServer mit = (MitLoginServer) loginServer;
        mit.down();
        try {
            work.call();
        } finally {
            mit.up();
        }
    }

    /** {@code work} while MIT's login server takes calls and answers none. */
    public void withFrozenLoginServer(java.util.concurrent.Callable<?> work) throws Exception {
        MitLoginServer mit = (MitLoginServer) loginServer;
        mit.frozen();
        try {
            work.call();
        } finally {
            mit.thawed();
        }
    }

    /** The file of the server's own key. */
    public String keytab() {
        return dir.resolve("lite.keytab").toString();
    }

    private static String password(String person) {
        return person + "-password";
    }

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    /** {@code person} signed in to the company, once a day. */
    public static Subject signIn(String person) throws Exception {
        return signIn(person, Map.of("principal", person + "@" + REALM, "refreshKrb5Config", "true"));
    }

    /** {@code person} signed in by kinit with a ticket that is not forwardable, which it gives where nothing asks for one
     *  that is. */
    public Subject signInNotForwardable(String person) throws Exception {
        String tickets = kinit(person, "-F").get("KRB5CCNAME").substring("FILE:".length());
        return signIn(person, Map.of("principal", person + "@" + REALM, "useTicketCache", "true", "ticketCache", tickets,
                "doNotPrompt", "true"));
    }

    private static Subject signIn(String person, Map<String, String> how) throws Exception {
        Configuration kerberos = new Configuration() {
            @Override
            public AppConfigurationEntry[] getAppConfigurationEntry(String name) {
                return new AppConfigurationEntry[] {new AppConfigurationEntry(
                        "com.sun.security.auth.module.Krb5LoginModule",
                        AppConfigurationEntry.LoginModuleControlFlag.REQUIRED,
                        how)};
            }
        };
        LoginContext login = new LoginContext("person", new Subject(), asked -> {
            for (Callback c : asked) {
                if (c instanceof PasswordCallback p) {
                    p.setPassword(password(person).toCharArray());
                }
            }
        }, kerberos);
        login.login();
        return login.getSubject();
    }

    /** The header {@code person}'s request carries for {@code service} on this machine, their ticket handed on or not. */
    public static String ticket(Subject person, String service, boolean handedOn) {
        return Subject.callAs(person, () -> {
            GSSManager kerberos = GSSManager.getInstance();
            GSSContext context = kerberos.createContext(kerberos.createName(service + "@localhost",
                    GSSName.NT_HOSTBASED_SERVICE), new Oid("1.3.6.1.5.5.2"), null, GSSContext.DEFAULT_LIFETIME);
            context.requestMutualAuth(true);
            context.requestCredDeleg(handedOn);
            try {
                return "Negotiate " + Base64.getEncoder().encodeToString(context.initSecContext(new byte[0], 0, 0));
            } finally {
                context.dispose();
            }
        });
    }

    /** {@code person} signed in as they are at their own machine, by {@code kinit}: the environment any program of theirs
     *  then runs in. */
    public Map<String, String> atTheirMachine(String person) throws Exception {
        return kinit(person, "-f");
    }

    private Map<String, String> kinit(String person, String forwardable) throws Exception {
        Path tickets = dir.resolve(person + forwardable + ".tickets");
        Map<String, String> theirs = Map.of("KRB5_CONFIG", dir.resolve("krb5.conf").toString(), "KRB5CCNAME",
                "FILE:" + tickets, "LD_LIBRARY_PATH", libraries().toString());
        Path log = dir.resolve("kinit.log");
        ProcessBuilder b = new ProcessBuilder(Runfile.property("kerberos.postgres.root").toRealPath().getParent()
                .resolve("bin/kinit").toString(), forwardable, person + "@" + REALM).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        b.environment().putAll(theirs);
        Process kinit = b.start();
        try (java.io.OutputStream typed = kinit.getOutputStream()) {
            typed.write((password(person) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        if (!kinit.waitFor(30, TimeUnit.SECONDS) || kinit.exitValue() != 0) {
            kinit.destroyForcibly();
            throw new IllegalStateException("kinit: " + Files.readString(log));
        }
        return theirs;
    }

    /** The one Kerberos library on a person's machine: a folder of the pinned one's files, which their programs search
     *  first. A program may load Kerberos by other libraries of this machine's too (a browser's desktop ones do), and two
     *  of it do not go together: the browser then sends no ticket and says nothing. */
    private Path libraries() throws Exception {
        Path one = dir.resolve("kerberos");
        if (!Files.isDirectory(one)) {
            Files.createDirectory(one);
            Path pinned = Runfile.property("kerberos.postgres.root").toRealPath().getParent().resolve("lib");
            for (String library : List.of("libgssapi_krb5.so.2", "libkrb5.so.3", "libk5crypto.so.3", "libkrb5support.so.0",
                    "libcom_err.so.3", "libkeyutils.so.1", "libcrypto.so.3")) {
                Files.createSymbolicLink(one.resolve(library), pinned.resolve(library).toRealPath());
            }
        }
        return one;
    }

    /** The library a browser of theirs signs in by. */
    public Path library() throws Exception {
        return libraries().resolve("libgssapi_krb5.so.2");
    }

    public int port() {
        return port;
    }

    private Connection administrator() throws SQLException {
        return administrator("postgres");
    }

    private Connection administrator(String database) throws SQLException {
        return DriverManager.getConnection("jdbc:postgresql://127.0.0.1:" + port + "/" + database + "?user=postgres");
    }

    /** What {@code query} answers the database's administrator in {@code database}: each row's values as text, or null. */
    public List<List<String>> asked(String database, String query) throws SQLException {
        try (Connection c = administrator(database); Statement s = c.createStatement(); ResultSet r = s.executeQuery(query)) {
            List<List<String>> rows = new ArrayList<>();
            while (r.next()) {
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= r.getMetaData().getColumnCount(); i++) {
                    row.add(r.getString(i));
                }
                rows.add(row);
            }
            return rows;
        }
    }

    /** {@code statements} run by the database's administrator: its people, its tables and what each may read. */
    public void change(String... statements) throws SQLException {
        changeIn("postgres", statements);
    }

    /** {@link #change} in {@code database}. */
    public void changeIn(String database, String... statements) throws SQLException {
        try (Connection c = administrator(database); Statement s = c.createStatement()) {
            for (String statement : statements) {
                s.execute(statement);
            }
        }
    }

    /** How many sessions the people have open. */
    public int sessions() throws SQLException {
        try (Connection c = administrator(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT count(*) FROM pg_stat_activity WHERE usename IN ('alice', 'bob')")) {
            r.next();
            return r.getInt(1);
        }
    }

    /** What the database has written of who came to it. */
    public String log() throws Exception {
        return Files.readString(dir.resolve("postgres.log"), StandardCharsets.UTF_8);
    }

    private Process postgres(Path conf) throws Exception {
        Path pinned = Runfile.property("kerberos.postgres.root").toRealPath().getParent();
        Path bin = Files.createDirectories(dir.resolve("pg/bin"));
        Files.createSymbolicLink(dir.resolve("pg/lib"), pinned.resolve("lib"));
        Files.createSymbolicLink(dir.resolve("pg/share"), pinned.resolve("share"));
        for (String program : List.of("initdb", "postgres")) {
            installed(pinned.resolve("bin").resolve(program), bin.resolve(program));
        }
        Path log = dir.resolve("postgres.log");
        Path data = dir.resolve("data");
        Process made = run(conf, log, bin.resolve("initdb").toString(), "-D", data.toString(), "-A", "trust", "-U",
                "postgres", "-E", "UTF8", "--no-locale", "--no-sync");
        if (!made.waitFor(60, TimeUnit.SECONDS) || made.exitValue() != 0) {
            throw new IllegalStateException("initdb: " + Files.readString(log));
        }
        Files.writeString(data.resolve("postgresql.conf"), """

                listen_addresses = '127.0.0.1'
                port = PORT
                unix_socket_directories = ''
                fsync = off
                log_connections = on
                krb_server_keyfile = 'KEYTAB'
                """.replace("PORT", String.valueOf(port)).replace("KEYTAB", dir.resolve("postgres.keytab").toString()),
                StandardOpenOption.APPEND);
        Files.writeString(data.resolve("pg_hba.conf"), """
                host all postgres 127.0.0.1/32 trust
                hostgssenc all all 127.0.0.1/32 gss include_realm=0 krb_realm=LITE.TEST
                """);
        Process server = run(conf, log, bin.resolve("postgres").toString(), "-D", data.toString());
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!Files.readString(log).contains("ready to accept connections")) {
            if (!server.isAlive() || System.nanoTime() - end > 0) {
                server.destroyForcibly();
                throw new IllegalStateException("postgres: " + Files.readString(log));
            }
            Thread.sleep(20);
        }
        return server;
    }

    /** {@code program} of conda-forge's copied, the place its installer writes a folder's path in holding this one's:
     *  as long as before, ended by zeros. */
    private void installed(Path program, Path copy) throws Exception {
        String bytes = Files.readString(program, StandardCharsets.ISO_8859_1);
        String zones = dir.resolve("pg/share/zoneinfo").toString();
        Matcher built = Pattern.compile("/home/conda/[^\0]*_h_env_placehold[^\0]*/share/zoneinfo(?=\0)").matcher(bytes);
        String done = built.replaceAll(at -> Matcher.quoteReplacement(zones
                + "\0".repeat(at.group().length() - zones.length())));
        Files.writeString(copy, done, StandardCharsets.ISO_8859_1);
        if (!copy.toFile().setExecutable(true)) {
            throw new IllegalStateException("not made executable: " + copy);
        }
    }

    private Process run(Path conf, Path log, String... command) throws Exception {
        ProcessBuilder b = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        b.environment().put("KRB5_CONFIG", conf.toString());
        b.environment().put("KRB5RCACHEDIR", dir.toString());
        return b.start();
    }

    @Override
    public void close() throws Exception {
        postgres.destroy();
        if (!postgres.waitFor(10, TimeUnit.SECONDS)) {
            postgres.destroyForcibly();
        }
        loginServer.close();
    }
}
