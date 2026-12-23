// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.base.RunControl;
import com.legend.error.DataError;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.result.Output;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link HistoryLoads} on the Snowflake account whose properties file the run names ({@code SnowflakeBackend}): one
 *  database for every test, each in schemas of its own. A load signs in by itself; the test asks what it left on the
 *  suite's one session. */
class HistoryLoadsSnowflakeTest extends HistoryLoads {

    private final List<String> made = new ArrayList<>();

    @Override
    DatabaseType type() {
        return DatabaseType.Snowflake;
    }

    @Override
    Db database() throws IOException {
        String own = OWN + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        made.add(own);
        account().execute("CREATE SCHEMA " + own);
        Properties p = properties();
        // the account's name, its region and its cloud
        Matcher address = Pattern.compile("//([^.]+)\\.([^.]+)\\.([^.]+)\\.snowflakecomputing\\.com/.*[?&]role=([^&]+)").matcher(
                p.getProperty("snowflake.url"));
        assertTrue(address.find(), "the account's address says its region, its cloud and a role");
        return new Db("""
                type: Snowflake;
                specification: Snowflake { name: '%s'; account: '%s'; warehouse: '%s'; region: '%s'; cloudType: '%s'; role: '%s'; };
                auth: SnowflakePublic { publicUserName: '%s'; privateKeyVaultReference: 'KEY'; passPhraseVaultReference: 'PHRASE'; };
                """.formatted(p.getProperty("snowflake.database"), address.group(1), p.getProperty("snowflake.warehouse"),
                address.group(2), address.group(3), address.group(4), p.getProperty("snowflake.property.user")), own);
    }

    @Override
    Map<String, String> environment() throws IOException {
        Properties p = properties();
        return Map.of("KEY", Files.readString(Path.of(p.getProperty("snowflake.property.private_key_file"))), "PHRASE",
                p.getProperty("snowflake.property.private_key_file_pwd"));
    }

    private static Properties properties() throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(Path.of(System.getenv("LEGENDLITE_PCT_CLOUD_PROPERTIES")))) {
            p.load(in);
        }
        return p;
    }

    /** The suite's session. Its rows come as JSON, which the driver reads in any Java, and a time to the microsecond. */
    private static Fixture account() {
        Fixture account = Fixture.on(TestBackends.of(DatabaseType.Snowflake).openSession());
        account.execute("ALTER SESSION SET JDBC_QUERY_RESULT_FORMAT = 'JSON', TIMESTAMP_NTZ_OUTPUT_FORMAT ="
                + " 'YYYY-MM-DD HH24:MI:SS.FF6'");
        return account;
    }

    @AfterEach
    void drop() {
        for (String own : made) {
            for (List<String> schema : account().texts("SHOW TERSE SCHEMAS LIKE '" + own + "%' ->> SELECT \"name\" FROM $1")) {
                account().execute("DROP SCHEMA " + schema.getFirst());
            }
        }
    }

    @Override
    Sessions.Session session(Project p, boolean toChange) {
        Sessions.Session held = TestBackends.of(DatabaseType.Snowflake).openSession();
        Fixture.on(held).execute("USE SCHEMA " + p.database.own());
        return held;
    }

    /** {@inheritDoc} Its server signs in to no such database, so on the suite's session. */
    @Override
    void answer(Project p, String query, String runtime, Output output) throws IOException {
        try (Sessions.Session held = session(p, false)) {
            Execution.run(Compiler.query(p.ctx, query), runtime, SessionSource.given(held), PlanSessions.refusing("a read"),
                    ProductRun.Establish.AS_GIVEN, output);
        }
    }

    @Override
    String member(String column, String name) {
        return column + ":" + name + "::VARCHAR";
    }

    /** {@inheritDoc} A time ends in no zeros. */
    @Override
    String cell(String text) {
        return said(text).replaceAll("(:\\d\\d(?:\\.\\d*[1-9])?)\\.?0+$", "$1");
    }

    /** {@inheritDoc} A table once made stays, so a batch refused after leaves those it made, with no rows, and says of its
     *  ingest that no batch of it has landed. */
    @Override
    List<String> held(String table, List<String> rows) {
        List<String> landed = rows.stream().filter(r -> !table.endsWith("\"BATCH_LOCK\"") || !r.endsWith(",0")).toList();
        return landed.isEmpty() ? List.of() : super.held(table, landed);
    }

    /** {@inheritDoc} Fewer: each takes seconds here. */
    @Override
    int sent(int random) {
        return random / 5 + 2;
    }

    @Override
    void landed(int loads) {
        assertEquals(6, loads, "each waited for the one before it");
    }

    /** Each file of the readers' own lands as it is written, or is refused by its name. */
    @Test
    void itsReaderLandsTheReadersOwnAsWrittenOrRefusesThem() throws Exception {
        Set<String> refused = Set.of("ID,N\n\na,1\n", "ID,N\na,1,\n", "ID,N\na,1.0\n");
        for (var file : READERS_OWN.entrySet()) {
            if (refused.contains(file.getKey())) {
                String said = String.valueOf(assertThrows(DataError.class, () -> readersOwn(file.getKey()), file.getKey())
                        .getMessage());
                assertTrue(said.startsWith("the file 'T-"), said);
            } else {
                assertEquals(file.getValue(), readersOwn(file.getKey()), file.getKey());
            }
        }
    }

    /** A run stopped while its file is sent: the sending ends, nothing is left, and the next load lands. */
    @Test
    void aLoadStoppedWhileItsFileIsSentLeavesNothing() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt, NAME: String ); ]");
        StringBuilder rows = new StringBuilder("ID,NAME\n");
        for (int i = 0; i < 1_000_000; i++) {
            rows.append(i).append(",a name long enough to take a while\n");
        }
        Planned load = p.planned(null, "T", rows.toString());
        RunControl control = new RunControl();
        CompletableFuture<List<String>> running = CompletableFuture.supplyAsync(() -> {
            try {
                return load.run(control);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        while (!running.isDone() && !beingSent(rows.length())) {
            Thread.onSpinWait();
        }
        control.stop(RunControl.Reason.GONE);
        assertInstanceOf(RunControl.Stopped.class, assertThrows(ExecutionException.class, () -> running.get(20,
                TimeUnit.SECONDS)).getCause());
        assertEquals(List.of(), p.everything());
        assertEquals(List.of("T,1,false,1,1,0,0"), p.load(null, "T", "ID,NAME\n1,\n"));
    }

    /** The driver is handed a copy of the file, whole: one of {@code size} stands in the machine's temporary folder. */
    private static boolean beingSent(long size) {
        File[] copies = new File(System.getProperty("java.io.tmpdir")).listFiles((folder, name) -> name.startsWith(
                "legend-load-"));
        return copies != null && Arrays.stream(copies).anyMatch(f -> f.length() == size);
    }
}
