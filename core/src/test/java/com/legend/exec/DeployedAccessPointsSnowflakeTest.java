// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.result.Output;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackends;
import org.junit.jupiter.api.AfterEach;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link DeployedAccessPoints} on the Snowflake account whose properties file the run names ({@code SnowflakeBackend}):
 *  one database for every test, each in schemas of its own. A deploy signs in by itself; a reader is the suite's one
 *  session, its settings put back after each read. */
class DeployedAccessPointsSnowflakeTest extends DeployedAccessPoints {

    private final List<String> made = new ArrayList<>();

    @Override
    DatabaseType type() {
        return DatabaseType.Snowflake;
    }

    @Override
    Db database() {
        String own = "lite_ap_" + UUID.randomUUID().toString().substring(0, 8);
        made.add(own.toUpperCase(Locale.ROOT));
        Properties p = TestBackends.cloudAccounts();
        // the account's name, its region and its cloud
        Matcher address = Pattern.compile("//([^.]+)\\.([^.]+)\\.([^.]+)\\.snowflakecomputing\\.com/.*[?&]role=([^&]+)").matcher(
                p.getProperty("snowflake.url"));
        assertTrue(address.find(), "the account's address says its region, its cloud and a role");
        return new Db("""
                type: Snowflake;
                specification: Snowflake { name: '%s'; account: '%s'; warehouse: '%s'; region: '%s'; cloudType: '%s'; role: '%s'; };
                auth: SnowflakePublic { publicUserName: '%s'; privateKeyVaultReference: 'KEY'; passPhraseVaultReference: 'PHRASE'; };
                """.formatted(p.getProperty("snowflake.database"), address.group(1), p.getProperty("snowflake.warehouse"),
                address.group(2), address.group(3), address.group(4), p.getProperty("snowflake.property.user")), own,
                own.toUpperCase(Locale.ROOT));
    }

    @Override
    Map<String, String> environment() throws IOException {
        Properties p = TestBackends.cloudAccounts();
        return Map.of("KEY", Files.readString(Path.of(p.getProperty("snowflake.property.private_key_file"))), "PHRASE",
                p.getProperty("snowflake.property.private_key_file_pwd"));
    }

    /** The suite's session. Its rows come as JSON, which the driver reads in any Java. */
    private static Fixture account() {
        Fixture account = Fixture.on(TestBackends.of(DatabaseType.Snowflake).openSession());
        account.execute("ALTER SESSION SET JDBC_QUERY_RESULT_FORMAT = 'JSON'");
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
    Sessions.Session session(Project p) {
        return TestBackends.of(DatabaseType.Snowflake).openSession();
    }

    /** {@inheritDoc} Its server signs in to no such database, so on the suite's session. */
    @Override
    void answer(Project p, String query, Output output) throws IOException {
        account();
        try (Sessions.Session held = session(p)) {
            Execution.run(Compiler.query(p.ctx, query), p.deployment(), SessionSource.given(held), PlanSessions.refusing("a read"),
                    ProductRun.Establish.AS_GIVEN, output);
        }
    }

    @Override
    List<String> read(Project p, String zone, String sql) {
        Fixture asked = account();
        asked.execute("ALTER SESSION SET TIMEZONE = '" + zone + "', WEEK_START = 7");
        try {
            return asked.texts(sql).stream().map(r -> String.join(",", r)).toList();
        } finally {
            asked.execute("ALTER SESSION SET TIMEZONE = 'UTC', WEEK_START = 1");
        }
    }

    /** {@inheritDoc} Every setting a session of lite's sets is set another way, and a date and a date-time are shown in
     *  another form. */
    @Override
    List<String> readAsAStranger(Project p, String zone, List<String> columns, String from) {
        Fixture asked = account();
        asked.execute("ALTER SESSION SET TIMEZONE = '" + zone + "', WEEK_START = 7, WEEK_OF_YEAR_POLICY = 0,"
                + " TIMESTAMP_TYPE_MAPPING = 'TIMESTAMP_LTZ', QUOTED_IDENTIFIERS_IGNORE_CASE = TRUE, JSON_INDENT = 2,"
                + " STRICT_JSON_OUTPUT = FALSE, DATE_OUTPUT_FORMAT = 'DD/MM/YYYY', TIMESTAMP_NTZ_OUTPUT_FORMAT ="
                + " 'DD/MM/YYYY HH24:MI'");
        try {
            return asked.texts("SELECT " + String.join(", ", columns) + " FROM " + from + " ORDER BY 1").stream().map(r ->
                    String.join(",", r)).toList();
        } finally {
            asked.execute("ALTER SESSION SET TIMEZONE = 'UTC', WEEK_START = 1, WEEK_OF_YEAR_POLICY = 1,"
                    + " TIMESTAMP_TYPE_MAPPING = 'TIMESTAMP_NTZ', QUOTED_IDENTIFIERS_IGNORE_CASE = FALSE, JSON_INDENT = 0,"
                    + " STRICT_JSON_OUTPUT = TRUE");
            asked.execute("ALTER SESSION UNSET DATE_OUTPUT_FORMAT, TIMESTAMP_NTZ_OUTPUT_FORMAT");
        }
    }

    @Override
    String called(String name, String... arguments) {
        return "TABLE(" + super.called(name, arguments) + ")";
    }

    @Override
    String named(String name, String value) {
        return name + " => " + value;
    }

    /** {@inheritDoc} A function's argument is of its parameter's own type. */
    @Override
    String floating(String digits) {
        return digits + "::FLOAT";
    }

    @Override
    String noText() {
        return "NULL::VARCHAR";
    }

    /** {@inheritDoc} A session's own text of a time stops at the millisecond unless it is asked for more. */
    @Override
    String everyDigit(String column) {
        return "TO_CHAR(" + column + ",'YYYY-MM-DD HH24:MI:SS.FF9')";
    }

    @Override
    boolean whole() {
        return false;
    }

    @Override
    String unmarked(String name) {
        return "COMMENT ON FUNCTION " + name + "(VARCHAR, DATE) IS 'somebody else''s'";
    }
}
