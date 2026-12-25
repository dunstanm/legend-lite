package com.legend.warehouse.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.duckdb.DuckLibrary;
import com.legend.testing.Runfile;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How long a session is kept unused, and what goes with it, by a clock the test moves. */
class SessionsTest {

    private static final class Moved extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** A session is closed once it has been idle as long as it said it may be, or as long as any may, whichever is
     *  shorter; and the files it was sent are gone with it. What a server left when it stopped is gone at its start. */
    @Test
    void aSessionThatSaysHowLongItMayBeIdleIsClosedThenAndItsFilesAreGone() throws Exception {
        DuckLibrary.load(Runfile.property("warehouse.duckdb.library"));
        Path data = Files.createTempDirectory("warehouse-sessions");
        Path left = Files.writeString(Files.createDirectories(data.resolve("sent").resolve("before")).resolve("a"), "a");
        Moved clock = new Moved();
        try (Catalogs catalogs = new Catalogs(data, List.of("main"));
                Sessions sessions = new Sessions(catalogs, Duration.ofMinutes(30), clock)) {
            assertTrue(Files.notExists(left));
            Sessions.Session brief = assertNotNullOf(sessions.open("alice", "main", Duration.ofSeconds(60)));
            Sessions.Session any = assertNotNullOf(sessions.open("alice", "main", null));
            Sessions.Session longer = assertNotNullOf(sessions.open("alice", "main", Duration.ofDays(1)));
            byte[] bytes = "a\n1\n".getBytes(StandardCharsets.UTF_8);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            Path file = assertNotNullOf(sessions.keep(brief, digest, new ByteArrayInputStream(bytes)));
            clock.now = clock.now.plusSeconds(59);
            sessions.closeIdle();
            assertEquals(3, sessions.count());
            assertTrue(Files.exists(file));
            clock.now = clock.now.plusSeconds(2);
            sessions.closeIdle();
            assertNull(sessions.find("alice", brief.id()));
            assertTrue(Files.notExists(file));
            assertNull(sessions.keep(brief, digest, new ByteArrayInputStream(bytes)), "a closed session is sent nothing");
            assertEquals(List.of(any, longer), List.of(assertNotNullOf(sessions.find("alice", any.id())),
                    assertNotNullOf(sessions.find("alice", longer.id()))));
            clock.now = clock.now.plus(Duration.ofMinutes(30));
            sessions.closeIdle();
            assertEquals(0, sessions.count(), "none is kept longer than any is");
        }
    }

    /** A server started on another's data folder is refused there, and takes nothing of the other's with it. */
    @Test
    void aSecondServerOnTheSameDataLeavesTheFirstsFiles() throws Exception {
        DuckLibrary.load(Runfile.property("warehouse.duckdb.library"));
        Path data = Files.createTempDirectory("warehouse-two");
        try (Catalogs first = new Catalogs(data, List.of("main"))) {
            Path sent = Files.writeString(Files.createDirectories(first.sentDir().resolve("a-session")).resolve("a"), "a");
            Process second = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    System.getProperty("java.class.path"), "--enable-native-access=ALL-UNNAMED",
                    "com.legend.warehouse.server.WarehouseServer", "--port", "0", "--data", data.toString(), "--user", "a:b",
                    "--duckdb-library", Runfile.property("warehouse.duckdb.library").toString())
                    .redirectErrorStream(true).start();
            String said = new String(second.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(second.waitFor() != 0, said);
            assertTrue(said.contains("main.duckdb"), said);
            assertTrue(Files.exists(sent), said);
        }
    }

    private static <T> T assertNotNullOf(@com.legend.base.Nullable T value) {
        assertNotNull(value);
        return value;
    }
}
