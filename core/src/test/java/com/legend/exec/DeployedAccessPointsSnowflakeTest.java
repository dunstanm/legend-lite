// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.caller.SignIn;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        account();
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

    /** {@inheritDoc} The suite's session, given each setting and put back as it was. */
    @Override
    List<String> readAsAStranger(Project p, String zone, List<String> columns, String from) {
        return otherwise(strangers(zone), false, () -> account().texts("SELECT " + String.join(", ", columns) + " FROM "
                + from + " ORDER BY 1").stream().map(r -> String.join(",", r)).toList());
    }

    /** {@code read}'s answer in the suite's session given each of {@code others} first, and after them lite's own setup
     *  where {@code thenLitesSetup}; the session is lite's own again afterwards. */
    private static <T> T otherwise(Map<String, String> others, boolean thenLitesSetup, java.util.function.Supplier<T> read) {
        Fixture asked = account();
        asked.execute("ALTER SESSION SET " + String.join(", ", others.entrySet().stream().map(e -> e.getKey() + " = "
                + e.getValue()).toList()));
        try {
            if (thenLitesSetup) {
                litesOwnSetup().forEach(asked::execute);
            }
            return read.get();
        } finally {
            asked.execute("ALTER SESSION UNSET " + String.join(", ", others.keySet()));
            litesOwnSetup().forEach(asked::execute);
        }
    }

    /** What a session of lite's is given when it opens. */
    private static List<String> litesOwnSetup() {
        return java.util.Objects.requireNonNull(com.legend.database.Databases.dialect(DatabaseType.Snowflake)).sessionSetup();
    }

    /** A session that had other formats for a date, a time of day and a date-time before lite set it up, as an account,
     *  a user or a role can give one, answers lite's own queries as a default session does: lite's setup names the
     *  formats its statements are written for. The second set reads a written date as another date and says nothing,
     *  where the first refuses it. */
    @org.junit.jupiter.api.Test
    void litesOwnQueriesAnswerTheSameWhateverFormatsTheirSessionHad() throws Exception {
        Project p = new Project(database(), FIRST);
        p.load(TRADES);
        String rows = "|#I{" + p.database.own() + "::Trades.TRADE}#->latest()";
        Map<String, String> queries = new java.util.LinkedHashMap<>();
        queries.put("a written date", rows + "->filter(t|$t.DAY >= %2026-12-22)->select(~[ID])");
        queries.put("a written date-time", rows + "->filter(t|$t.SEEN > %2026-12-22T09:30:00)->select(~[ID])");
        queries.put("days to a written date", rows + "->extend(~[N: t|dateDiff($t.DAY->toOne(), %2026-12-10,"
                + " DurationUnit.DAYS)])->select(~[ID, N])");
        queries.put("a written time of day", rows + "->extend(~[T: t|if($t.ID > 1, |%10:30:00, |%11:00:00)->toString()])"
                + "->select(~[ID, T])");
        queries.put("a date's and a time of day's text", rows + "->extend(~[D: t|$t.DAY->toOne()->toString(),"
                + " T: t|$t.SEEN->toOne()->cast(@StrictTime)->toString()])->select(~[ID, D, T])");
        queries.put("a text read as a date", rows + "->extend(~[P: t|'2026-12-10'->parseDate()->toString()])->select(~[ID, P])");
        queries.put("a date-time made into a document", rows + "->extend(~[V: t|$t.SEEN->toOne()->toVariant(),"
                + " S: t|$t.SEEN->toOne()->toVariant()->to(@String)])->select(~[ID, V, S])");
        // each in the order of its trades
        queries.replaceAll((name, query) -> query + "->sort(ascending(~ID))");
        Map<String, List<String>> plain = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> q : queries.entrySet()) {
            plain.put(q.getKey(), p.query(q.getValue()));
        }
        assertEquals(List.of("1,-14", "2,-13", "3,-10"), plain.get("days to a written date"));
        assertEquals(List.of("1,11:00:00", "2,10:30:00", "3,10:30:00"), plain.get("a written time of day"));
        assertEquals(List.of("1,2026-12-24,10:00:00", "2,2026-12-23,11:30:00", "3,2026-12-20,09:00:00"),
                plain.get("a date's and a time of day's text"));
        assertEquals(List.of("1,\"\"\"2026-12-24 10:00:00.000\"\"\",2026-12-24 10:00:00.000",
                "2,\"\"\"2026-12-23 11:30:00.000\"\"\",2026-12-23 11:30:00.000",
                "3,\"\"\"2026-12-20 09:00:00.000\"\"\",2026-12-20 09:00:00.000"), plain.get("a date-time made into a document"));
        Map<String, String> refusing = new java.util.LinkedHashMap<>();
        refusing.put("DATE_INPUT_FORMAT", "'DD/MM/YYYY'");
        refusing.put("TIME_INPUT_FORMAT", "'HH12:MI:SS AM'");
        refusing.put("TIMESTAMP_INPUT_FORMAT", "'DD/MM/YYYY HH24:MI:SS'");
        refusing.put("DATE_OUTPUT_FORMAT", "'DD/MM/YYYY'");
        refusing.put("TIME_OUTPUT_FORMAT", "'HH12:MI AM'");
        refusing.put("TIMESTAMP_NTZ_OUTPUT_FORMAT", "'DD/MM/YYYY HH24:MI'");
        Map<String, String> misreading = new java.util.LinkedHashMap<>();
        misreading.put("DATE_INPUT_FORMAT", "'YYYY-DD-MM'");
        misreading.put("TIMESTAMP_INPUT_FORMAT", "'YYYY-DD-MM\"T\"HH24:MI:SS'");
        for (Map<String, String> others : List.of(refusing, misreading)) {
            for (Map.Entry<String, String> q : queries.entrySet()) {
                assertEquals(plain.get(q.getKey()), otherwise(others, true, () -> {
                    try {
                        return p.query(q.getValue());
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                }), q.getKey() + " after " + others);
            }
        }
    }

    /** A view and a function that ask who reads them are secure ones, which show a reader nothing of what is behind
     *  them, and no other is. */
    @org.junit.jupiter.api.Test
    void whatAsksWhoReadsItIsSecure() throws Exception {
        Project p = new Project(database(), ASKING + ", every: LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID]))");
        p.load(TRADES);
        p.deploy();
        String schema = p.database.own().toUpperCase(Locale.ROOT) + "__DESK";
        assertEquals(List.of(List.of("EVERY", "NO"), List.of("MINE", "YES"), List.of("WHO", "YES")), account().texts(
                "SELECT TABLE_NAME, IS_SECURE FROM INFORMATION_SCHEMA.VIEWS WHERE TABLE_SCHEMA = '" + schema + "' ORDER BY 1"));
        assertEquals(List.of(List.of("MINE_UP_TO", "YES"), List.of("WHO_UP_TO", "YES")), account().texts(
                "SELECT FUNCTION_NAME, IS_SECURE FROM INFORMATION_SCHEMA.FUNCTIONS WHERE FUNCTION_SCHEMA = '" + schema
                        + "' ORDER BY 1"));
    }

    /** Where Snowflake tells a view no user, a deploy of access points that ask who reads them stops before any is made
     *  and names them: the plan's own check, sent with its view answering no user as the one change. */
    @org.junit.jupiter.api.Test
    void whereAViewIsToldNoUserNoneIsDeployed() throws Exception {
        Project p = new Project(database(), ASKING);
        p.load(TRADES);
        String plan = com.legend.executionplan.PlanJson.write(com.legend.planner.AccessPointPlanner.deploy(p.ctx, p.deployment()));
        String asked = "COALESCE(SYS_CONTEXT('SNOWFLAKE$ORGANIZATION_SESSION','PRINCIPAL_NAME'),"
                + " SYS_CONTEXT('SNOWFLAKE$SESSION','PRINCIPAL_NAME'))";
        int view = plan.indexOf("LEGEND_LITE$READER");
        int question = plan.indexOf(asked, view);
        assertTrue(view > 0 && question > view && question - view < 40, "the check's view is the first text that asks");
        com.legend.executionplan.ExecutionPlan untold = com.legend.executionplan.PlanJson.read(plan.substring(0, question)
                + "CAST(NULL AS VARCHAR)" + plan.substring(question + asked.length()));
        String said = String.valueOf(org.junit.jupiter.api.Assertions.assertThrows(com.legend.error.DataError.class, () ->
                ProductRun.run(untold, com.legend.executionplan.DataStores.none(), new SignIn.Environment(environment()),
                        new Output.Csv(new java.io.StringWriter()), UUID.randomUUID(), new com.legend.base.RunControl()))
                .getMessage());
        assertEquals("the database tells a view no user here, so an access point that asks who reads it would answer"
                + " nobody's rows (" + p.point("who") + ", " + p.point("who_up_to") + ", " + p.point("mine") + ", "
                + p.point("mine_up_to") + "): none is deployed", said);
        String schema = p.database.own().toUpperCase(Locale.ROOT) + "__DESK";
        assertEquals(List.of(List.of("0", "0")), account().texts("SELECT CAST((SELECT COUNT(*) FROM INFORMATION_SCHEMA.VIEWS"
                + " WHERE TABLE_SCHEMA = '" + schema + "') AS VARCHAR), CAST((SELECT COUNT(*) FROM"
                + " INFORMATION_SCHEMA.FUNCTIONS WHERE FUNCTION_SCHEMA = '" + schema + "') AS VARCHAR)"));
    }

    @Override
    Map<String, String> strangers(String zone) {
        Map<String, String> set = new java.util.LinkedHashMap<>();
        set.put("TIMEZONE", "'" + zone + "'");
        set.put("WEEK_START", "7");
        set.put("WEEK_OF_YEAR_POLICY", "0");
        set.put("TIMESTAMP_TYPE_MAPPING", "'TIMESTAMP_LTZ'");
        set.put("TIMESTAMP_DAY_IS_ALWAYS_24H", "TRUE");
        set.put("QUOTED_IDENTIFIERS_IGNORE_CASE", "TRUE");
        set.put("DEFAULT_NULL_ORDERING", "'FIRST'");
        set.put("JSON_INDENT", "2");
        set.put("STRICT_JSON_OUTPUT", "FALSE");
        // how a session reads a date's, a time's and a document's text, and writes one
        set.put("DATE_INPUT_FORMAT", "'YYYY-DD-MM'");
        set.put("TIME_INPUT_FORMAT", "'HH12:MI:SS AM'");
        set.put("TIMESTAMP_INPUT_FORMAT", "'YYYY-DD-MM\"T\"HH24:MI:SS'");
        set.put("TWO_DIGIT_CENTURY_START", "2000");
        set.put("DATE_OUTPUT_FORMAT", "'DD/MM/YYYY'");
        set.put("TIME_OUTPUT_FORMAT", "'HH12:MI AM'");
        set.put("TIMESTAMP_OUTPUT_FORMAT", "'DD/MM/YYYY HH24:MI'");
        set.put("TIMESTAMP_NTZ_OUTPUT_FORMAT", "'DD/MM/YYYY HH24:MI'");
        set.put("TIMESTAMP_LTZ_OUTPUT_FORMAT", "'DD/MM/YYYY HH24:MI'");
        set.put("TIMESTAMP_TZ_OUTPUT_FORMAT", "'DD/MM/YYYY HH24:MI'");
        set.put("BINARY_INPUT_FORMAT", "'BASE64'");
        set.put("BINARY_OUTPUT_FORMAT", "'BASE64'");
        return set;
    }

    /** The session parameters of Snowflake's reference page (docs.snowflake.com, sql-reference/parameters), all 71. An
     *  account lists others the page does not document, which come and go with Snowflake's releases (drivers' result
     *  formats, switches of its tools and previews): those are not held here. */
    private static final List<String> DOCUMENTED = List.of("""
            ABORT_DETACHED_QUERY ACTIVE_PYTHON_PROFILER AUTOCOMMIT BINARY_INPUT_FORMAT BINARY_OUTPUT_FORMAT
            CLIENT_ENABLE_LOG_INFO_STATEMENT_PARAMETERS CLIENT_MEMORY_LIMIT CLIENT_METADATA_REQUEST_USE_CONNECTION_CTX
            CLIENT_METADATA_USE_SESSION_DATABASE CLIENT_PREFETCH_THREADS CLIENT_RESULT_CHUNK_SIZE
            CLIENT_RESULT_COLUMN_CASE_INSENSITIVE CLIENT_SESSION_KEEP_ALIVE CLIENT_SESSION_KEEP_ALIVE_HEARTBEAT_FREQUENCY
            CLIENT_TIMESTAMP_TYPE_MAPPING CSV_TIMESTAMP_FORMAT DATE_INPUT_FORMAT DATE_OUTPUT_FORMAT DEFAULT_NULL_ORDERING
            ENABLE_GET_DDL_USE_DATA_TYPE_ALIAS ENABLE_UNHANDLED_EXCEPTIONS_REPORTING ENABLE_UNLOAD_PHYSICAL_TYPE_OPTIMIZATION
            ERROR_ON_NONDETERMINISTIC_MERGE ERROR_ON_NONDETERMINISTIC_UPDATE GEOGRAPHY_OUTPUT_FORMAT GEOMETRY_OUTPUT_FORMAT
            HYBRID_TABLE_LOCK_TIMEOUT ICEBERG_TIMESTAMP_DEFAULT_PRECISION JDBC_ENABLE_PUT_GET JDBC_TREAT_DECIMAL_AS_INT
            JDBC_TREAT_TIMESTAMP_NTZ_AS_UTC JDBC_USE_SESSION_TIMEZONE JSON_INDENT JS_TREAT_INTEGER_AS_BIGINT LOCK_TIMEOUT
            LOG_LEVEL LOG_EVENT_LEVEL METRIC_LEVEL MULTI_STATEMENT_COUNT NOORDER_SEQUENCE_AS_DEFAULT ODBC_TREAT_DECIMAL_AS_INT
            OPT_OUT_ERROR_LOGGING PYTHON_PROFILER_TARGET_STAGE PYTHON_PROFILER_MODULES QUERY_TAG
            QUOTED_IDENTIFIERS_IGNORE_CASE ROWS_PER_RESULTSET S3_STAGE_VPCE_DNS_NAME SEARCH_PATH
            SIMULATED_DATA_SHARING_CONSUMER STATEMENT_QUEUED_TIMEOUT_IN_SECONDS STATEMENT_TIMEOUT_IN_SECONDS
            STRICT_JSON_OUTPUT TIMESTAMP_DAY_IS_ALWAYS_24H TIMESTAMP_INPUT_FORMAT TIMESTAMP_LTZ_OUTPUT_FORMAT
            TIMESTAMP_NTZ_OUTPUT_FORMAT TIMESTAMP_OUTPUT_FORMAT TIMESTAMP_TYPE_MAPPING TIMESTAMP_TZ_OUTPUT_FORMAT TIMEZONE
            TIME_INPUT_FORMAT TIME_OUTPUT_FORMAT TRACE_LEVEL TRANSACTION_ABORT_ON_ERROR TRANSACTION_DEFAULT_ISOLATION_LEVEL
            TWO_DIGIT_CENTURY_START UNSUPPORTED_DDL_ACTION USE_CACHED_RESULT WEEK_OF_YEAR_POLICY WEEK_START
            """.strip().split("\\s+"));

    /** {@inheritDoc} The documented ones: the stranger's own setting of each it has shows the account knows it. */
    @Override
    Map<String, String> settings(Project p) {
        Map<String, String> all = new java.util.LinkedHashMap<>();
        DOCUMENTED.forEach(name -> all.put(name, ""));
        return all;
    }

    @Override
    Map<String, List<String>> changeNoAnswer() {
        return Map.of(
                "what a client's driver does with rows, bound values and files, how many rows it is sent, and how its"
                        + " session is kept", List.of(
                        "CLIENT_ENABLE_LOG_INFO_STATEMENT_PARAMETERS", "CLIENT_MEMORY_LIMIT",
                        "CLIENT_METADATA_REQUEST_USE_CONNECTION_CTX", "CLIENT_METADATA_USE_SESSION_DATABASE",
                        "CLIENT_PREFETCH_THREADS", "CLIENT_RESULT_CHUNK_SIZE", "CLIENT_RESULT_COLUMN_CASE_INSENSITIVE",
                        "CLIENT_SESSION_KEEP_ALIVE", "CLIENT_SESSION_KEEP_ALIVE_HEARTBEAT_FREQUENCY",
                        "CLIENT_TIMESTAMP_TYPE_MAPPING", "JDBC_ENABLE_PUT_GET", "JDBC_TREAT_DECIMAL_AS_INT",
                        "JDBC_TREAT_TIMESTAMP_NTZ_AS_UTC", "JDBC_USE_SESSION_TIMEZONE", "JS_TREAT_INTEGER_AS_BIGINT",
                        "ODBC_TREAT_DECIMAL_AS_INT", "CSV_TIMESTAMP_FORMAT", "ROWS_PER_RESULTSET", "MULTI_STATEMENT_COUNT",
                        "S3_STAGE_VPCE_DNS_NAME"),
                "what a statement that changes data or makes an object does: a read does neither", List.of(
                        "AUTOCOMMIT", "ERROR_ON_NONDETERMINISTIC_MERGE", "ERROR_ON_NONDETERMINISTIC_UPDATE",
                        "NOORDER_SEQUENCE_AS_DEFAULT", "OPT_OUT_ERROR_LOGGING", "TRANSACTION_ABORT_ON_ERROR",
                        "TRANSACTION_DEFAULT_ISOLATION_LEVEL", "UNSUPPORTED_DDL_ACTION", "ICEBERG_TIMESTAMP_DEFAULT_PRECISION",
                        "ENABLE_UNLOAD_PHYSICAL_TYPE_OPTIMIZATION", "ENABLE_GET_DDL_USE_DATA_TYPE_ALIAS"),
                "whether and how long a statement runs, and what is logged or kept of it: a read answers the same or fails",
                List.of("ABORT_DETACHED_QUERY", "HYBRID_TABLE_LOCK_TIMEOUT", "LOCK_TIMEOUT",
                        "STATEMENT_QUEUED_TIMEOUT_IN_SECONDS", "STATEMENT_TIMEOUT_IN_SECONDS", "USE_CACHED_RESULT", "QUERY_TAG",
                        "LOG_LEVEL", "LOG_EVENT_LEVEL", "METRIC_LEVEL", "TRACE_LEVEL", "ENABLE_UNHANDLED_EXCEPTIONS_REPORTING",
                        "ACTIVE_PYTHON_PROFILER", "PYTHON_PROFILER_TARGET_STAGE", "PYTHON_PROFILER_MODULES"),
                "a text lite writes holds no geography and no geometry", List.of("GEOGRAPHY_OUTPUT_FORMAT",
                        "GEOMETRY_OUTPUT_FORMAT"),
                "a view's text names the schema of all it reads", List.of("SEARCH_PATH"),
                "the account a shared view is read from, which a text lite writes does not ask", List.of(
                        "SIMULATED_DATA_SHARING_CONSUMER"));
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
