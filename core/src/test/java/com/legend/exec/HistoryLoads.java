// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.base.RunControl;
import com.legend.compiler.element.ModelContext;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.DataStores;
import com.legend.executionplan.ExecutionPlan;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.planner.HistoryPlanner;
import com.legend.result.Output;
import com.legend.testbackend.Fixture;
import com.legend.testing.Runfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DELIVERIES LANDED AS BATCHES on a history target, each run as a server runs one, over a model that keeps every row it
 * is given (docs/designs/2026-12-22-lakehouse-end-to-end.md, step 2): the same cases on each database lite keeps history
 * on.
 */
abstract class HistoryLoads {

    @TempDir
    Path dir;

    private int files;

    abstract DatabaseType type();

    /** A new, empty database of the test's own, as a connection's body in the model says it. */
    abstract String database() throws Exception;

    @AfterEach
    void letGo() {
        Sessions.releaseKeptFiles();
    }

    // ---- a project whose ingest lands on a database

    /** A model with one ingest of {@code datasets} deployed on {@code database}, and what a load of it does there. */
    final class Project {
        private final ModelContext ctx;
        private final ExecutionPlan.Target target;

        Project(String database, String ingest, String datasets) {
            ctx = Compiler.compileModel("""
                    ###Lakehouse
                    Ingest %s Delta<CSV> writeMode=AppendOnly %s
                    Deployment t::Deployed { deploys: [ %s ]; history: t::History keep [ appended: all ]; }

                    ###Relational
                    Database t::DB ( )

                    ###Connection
                    RelationalDatabaseConnection t::History { store: t::DB; %s }
                    """.formatted(ingest, datasets, ingest, database));
            this.ingest = ingest;
            target = ((ExecutionPlan.TdsResult) Compiler.query(ctx, "|1 + 1").executionPlan("t::Deployed").root()).sql()
                    .target();
        }

        private final String ingest;

        /** {@code delivery}'s plan: a dataset's name and its file's text, in turn. */
        Planned planned(@com.legend.base.Nullable String request, String... delivery) throws IOException {
            Map<String, DataRef> named = new HashMap<>();
            Map<String, Path> delivered = new HashMap<>();
            for (int i = 0; i < delivery.length; i += 2) {
                Path file = Files.writeString(dir.resolve(delivery[i] + "-" + ++files + ".csv"), delivery[i + 1]);
                DataRef ref = DataStores.reference(file, DataRef.Csv.DEFAULT);
                named.put(delivery[i], ref);
                delivered.put(ref.digest(), file);
            }
            return new Planned(HistoryPlanner.load(ctx, "t::Deployed", ingest, named, request), delivered);
        }

        /** What the load of {@code delivery} says it did, a line for each dataset. */
        List<String> load(@com.legend.base.Nullable String request, String... delivery) throws IOException {
            return planned(request, delivery).run(new RunControl());
        }

        /** {@code query}'s rows, as a server answers it on the deployment. */
        List<String> query(String query) throws IOException {
            StringWriter out = new StringWriter();
            Execution.runOnProjectDatabases(Compiler.query(ctx, query), "t::Deployed", new Output.Csv(out));
            return out.toString().lines().toList();
        }

        /** The database asked directly: {@code sql}'s rows, their cells joined by commas. */
        List<String> rows(String sql) {
            return answered(PlanSessions.shared().open(target), sql);
        }

        /** The database changed by hand: {@code sql}, a change that returns rows. */
        void change(String sql) {
            answered(PlanSessions.shared().openToChange(target), sql);
        }

        private List<String> answered(Sessions.Session session, String sql) {
            try (session) {
                return Fixture.on(session, type()).texts(sql).stream().map(r -> String.join(",", r.stream()
                        .map(String::valueOf).toList())).toList();
            }
        }

        /** Every table the database holds, with its every row. */
        List<String> everything() {
            List<String> all = new ArrayList<>();
            for (String table : rows("SELECT '\"' || table_schema || '\".\"' || table_name || '\"' FROM"
                    + " information_schema.tables WHERE table_schema NOT IN ('information_schema', 'pg_catalog')"
                    + " ORDER BY 1")) {
                all.add(table);
                all.addAll(rows("SELECT * FROM " + table).stream().sorted().toList());
            }
            return all;
        }
    }

    record Planned(ExecutionPlan plan, Map<String, Path> files) {
        List<String> run(RunControl control) throws IOException {
            return run(control, Map.of());
        }

        List<String> run(RunControl control, Map<String, String> environment) throws IOException {
            StringWriter out = new StringWriter();
            ProductRun.load(plan, DataStores.files(files), environment, new Output.Csv(out), UUID.randomUUID(), control);
            return out.toString().lines().skip(1).toList();
        }
    }

    // ---- the cases

    /** legend-engine's own append-only case (its loader's {@code AppendOnlyTest}): its files, a header written before
     *  each, and the rows and batches it expects. */
    @Test
    void legendEnginesAppendedCase() throws Exception {
        Project p = new Project(database(), "t::Main", "[ main( NAME: Varchar(64)[1], INCOME: BigInt,"
                + " EXPIRY_DATE: StrictDate ); ]");
        Path cases = Runfile.property("legend.engine.appended").getParent().getParent().getParent();
        for (int pass = 1; pass <= 2; pass++) {
            assertEquals(List.of("main," + pass + ",false,3,3"), p.load(null, "main", "NAME,INCOME,EXPIRY_DATE\n"
                    + Files.readString(cases.resolve("input/vanilla_case/data_pass" + pass + ".csv"))));
            assertEquals(Files.readAllLines(cases.resolve("expected/vanilla_case/expected_pass" + pass + ".csv")),
                    p.rows("SELECT name, income, expiry_date, lake_batch_id FROM main ORDER BY lake_batch_id, income"));
        }
    }

    @Test
    void everyTypeLandsAndReadsBackTheSame() throws Exception {
        Project p = new Project(database(), "t::Every", """
                datasetGroup=desk
                [
                  EVERY( ID: Varchar(20)[1], 'Free Text': String, N: BigInt, I: Int, S: SmallInt, T: TinyInt, F: Float4,
                    D: Double, P: Decimal(10,2), Q: Numeric(12,3), AT: Timestamp, DAY: StrictDate, OK: Boolean ) pk=[ ID ];
                ]
                """);
        String header = "ID,Free Text,N,I,S,T,F,D,P,Q,AT,DAY,OK";
        assertEquals(List.of("EVERY,1,false,3,3"), p.load(null, "EVERY", header + "\n"
                + "a,\"says \"\"hi\"\", twice\",9223372036854775807,-2147483648,32767,1,1.5,0.1,12.30,1.125,"
                + "2026-12-22 09:00:00.123456,2026-12-22,true\n"
                + "b,é ünï,-9223372036854775808,0,0,0,-0.25,1e3,-0.01,0,2026-12-22T09:00:00-05:00,2026-02-28,false\n"
                + "c,,,,,,,,,,,,\n"));
        assertEquals(List.of(header,
                "a,\"says \"\"hi\"\", twice\",9223372036854775807,-2147483648,32767,1,1.5,0.1,12.30,1.125,"
                        + "2026-12-22T09:00:00.123456000Z,2026-12-22,true",
                "b,é ünï,-9223372036854775808,0,0,0,-0.25,1000.0,-0.01,0.000,2026-12-22T14:00:00.000000000Z,"
                        + "2026-02-28,false",
                "c,,,,,,,,,,,,"), p.query("|#I{t::Every.EVERY}#->sort(~ID->ascending())"));
        assertEquals(List.of("EVERY,2,false,0,0"), p.load(null, "EVERY", header + "\n"), "a file of no rows");
    }

    /** What a batch says of itself, and that each ingest's batches are numbered by themselves. */
    @Test
    void aBatchIsRecorded() throws Exception {
        String database = database();
        Project p = new Project(database, "t::Two", "[ A( ID: BigInt ); B( ID: BigInt ); ]");
        Project other = new Project(database, "t::Other", "[ C( ID: BigInt ); ]");
        assertEquals(List.of("A,1,false,2,2", "B,1,false,1,1"), p.load("eod-1", "A", "ID\n1\n2\n", "B", "ID\n3\n"));
        assertEquals(List.of("C,1,false,1,1"), other.load(null, "C", "ID\n9\n"));
        assertEquals(List.of("A,2,false,1,1", "B,2,false,0,0"), p.load(null, "A", "ID\n1\n", "B", "ID\n"));
        assertEquals(List.of("t::Other,1", "t::Two,2"), p.rows("SELECT ingest, batch_id FROM batch_lock ORDER BY 1"));
        assertEquals(List.of("a,1,DONE,eod-1,t::Two,A", "a,2,DONE,64,t::Two,A", "b,1,DONE,eod-1,t::Two,B",
                        "b,2,DONE,64,t::Two,B", "c,1,DONE,64,t::Other,C"),
                p.rows("SELECT table_name, table_batch_id, batch_status, CASE WHEN length(ingest_request_id) = 64 THEN '64'"
                        + " ELSE ingest_request_id END, additional_metadata ->> 'ingest', additional_metadata ->>"
                        + " 'dataset' FROM batch_metadata ORDER BY 1, 2"));
        assertEquals(List.of("[\"A-1.csv\"],2,2,0,0,0"), p.rows("SELECT batch_source_info ->> 'file_paths',"
                + " batch_statistics ->> 'incomingRecordCount', batch_statistics ->> 'rowsInserted',"
                + " batch_statistics ->> 'rowsUpdated', batch_statistics ->> 'rowsDeleted', batch_statistics ->>"
                + " 'rowsTerminated' FROM batch_metadata WHERE table_name = 'a' AND table_batch_id = 1"));
        assertEquals(List.of("0"), p.rows("SELECT count(*) FROM a JOIN batch_metadata m ON m.table_name = 'a' AND"
                + " m.table_batch_id = lake_batch_id WHERE lake_append_time <> batch_start_ts_utc OR batch_start_ts_utc <>"
                + " batch_end_ts_utc"));
    }

    /** A delivery that comes again, by its caller's id or by its files, lands nothing and is answered with the batch it
     *  was, whatever has landed since. */
    @Test
    void theSameDeliveryLandsOnce() throws Exception {
        String database = database();
        Project p = new Project(database, "t::Two", "datasetGroup=desk [ A( ID: BigInt ); B( ID: BigInt ); ]");
        String[] named = {"A", "ID\n1\n2\n", "B", "ID\n3\n"};
        String[] unnamed = {"A", "ID\n4\n", "B", "ID\n"};
        assertEquals(List.of("A,1,false,2,2", "B,1,false,1,1"), p.load("eod's", named));
        assertEquals(List.of("A,2,false,1,1", "B,2,false,0,0"), p.load(null, unnamed));
        List<String> landed = p.everything();
        for (int again = 1; again <= 2; again++) {
            assertEquals(List.of("A,1,true,2,2", "B,1,true,1,1"), p.load("eod's", named));
            assertEquals(List.of("A,2,true,1,1", "B,2,true,0,0"), p.load(null, unnamed));
        }
        assertEquals(landed, p.everything());
        assertEquals(List.of("A,3,false,1,1", "B,3,false,0,0"), p.load("the same files, delivered again", unnamed));
        assertEquals(List.of("C,1,false,1,1"), new Project(database, "t::Other", "[ C( ID: BigInt ); ]").load("eod's", "C",
                "ID\n1\n"), "another ingest's");
    }

    @Test
    void anIdThatLandedWithOtherFilesIsRefused() throws Exception {
        String database = database();
        Project p = new Project(database, "t::Two", "[ A( ID: BigInt ); B( ID: BigInt ); ]");
        p.load("eod", "A", "ID\n1\n", "B", "ID\n2\n");
        List<String> landed = p.everything();
        String words = "the request eod has landed with other files";
        assertTrue(refused("another file", () -> p.load("eod", "A", "ID\n1\n", "B", "ID\n3\n")).contains(words));
        assertTrue(refused("each other's", () -> p.load("eod", "A", "ID\n2\n", "B", "ID\n1\n")).contains(words));
        Project more = new Project(database, "t::Two", "[ A( ID: BigInt ); B( ID: BigInt ); C( ID: BigInt ); ]");
        assertTrue(refused("one more", () -> more.load("eod", "A", "ID\n1\n", "B", "ID\n2\n", "C", "ID\n9\n"))
                .contains(words));
        assertEquals(landed, p.everything());
        assertEquals(List.of("A,2,false,1,1", "B,2,false,1,1"), p.load("eod-2", "A", "ID\n1\n", "B", "ID\n3\n"));
    }

    /** A batch that breaks leaves nothing, whichever step breaks it and whether or not one landed before: here its
     *  second file does, after the first one's rows were added. */
    @Test
    void aBatchThatBreaksLeavesNothing() throws Exception {
        String datasets = "datasetGroup=desk [ FIRST( ID: BigInt ); SECOND( ID: Varchar(8)[1], N: BigInt, AT: Timestamp )"
                + " pk=[ ID ]; ]";
        String first = "ID\n1\n";
        String[] broken = {
                "N,ID,AT\n1,a,\n", "ID,N\na,1\n", "", "ID,N,AT\na,1\n", "ID,N,AT\na,1,,x\n", "ID,N,AT\na,x,\n",
                "ID,N,AT\na,1.7,\n", "ID,N,AT\na,9223372036854775808,\n", "ID,N,AT\na,1,2026-02-30\n", "ID,N,AT\n,1,\n",
                "ID,N,AT\na,1,\na,2,\n"};
        Project empty = new Project(database(), "t::Two", datasets);
        for (String second : broken) {
            assertTrue(refused(second, () -> empty.load(null, "FIRST", first, "SECOND", second))
                    .contains("the file 'SECOND-"));
            assertEquals(List.of(), empty.everything(), second);
        }
        String database = database();
        Project p = new Project(database, "t::Two", datasets);
        p.load(null, "FIRST", first, "SECOND", "ID,N,AT\na,1,2026-12-22 09:00:00\n");
        List<String> landed = p.everything();
        for (String second : broken) {
            assertTrue(refused(second, () -> p.load(null, "FIRST", first, "SECOND", second))
                    .contains("the file 'SECOND-"));
            assertEquals(landed, p.everything(), second);
        }
        // and none of them took a number
        assertEquals(List.of("FIRST,2,false,1,1", "SECOND,2,false,0,0"), p.load(null, "FIRST", first, "SECOND", "ID,N,AT\n"));
    }

    /** A table holds one ingest's rows, however another spells its name and whatever its own batches' numbers are. */
    @Test
    void aTableIsOneIngests() throws Exception {
        String database = database();
        String columns = "( ID: BigInt ); ]";
        Project first = new Project(database, "t::First", "[ Trades" + columns);
        first.load(null, "Trades", "ID\n1\n");
        first.load(null, "Trades", "ID\n2\n");
        String schema = first.rows("SELECT table_schema FROM information_schema.tables WHERE table_name = 'batch_lock'")
                .getFirst();
        List<String> landed = first.everything();
        for (String datasets : List.of("[ Trades", "[ TRADES", "datasetGroup=" + schema + " [ trades",
                "datasetGroup=" + schema.toUpperCase(java.util.Locale.ROOT) + " [ 'TRADES'")) {
            Project other = new Project(database, "t::Other", datasets + columns);
            String name = datasets.replaceAll(".*\\[ |'", "");
            // a file of its own, and one the first ingest has landed, whose request has the same id
            for (String file : List.of("ID\n3\n", "ID\n2\n")) {
                assertTrue(refused(datasets, () -> other.load(null, name, file)).contains(
                        "the table trades holds another ingest's rows"), datasets);
                assertEquals(landed, first.everything(), datasets);
            }
        }
        // one whose own batches are past the first ingest's, when it takes a dataset of that name
        new Project(database, "t::Other", "[ Orders" + columns).load(null, "Orders", "ID\n3\n");
        Project added = new Project(database, "t::Other", "[ Orders( ID: BigInt ); Trades" + columns);
        List<String> before = first.everything();
        for (int batch = 2; batch <= 4; batch++) {
            assertTrue(refused("added", () -> added.load(null, "Orders", "ID\n", "Trades", "ID\n3\n")).contains(
                    "the table trades holds another ingest's rows"));
            assertEquals(before, first.everything());
            new Project(database, "t::Other", "[ Orders" + columns).load(null, "Orders", "ID\n" + batch + "\n");
            before = first.everything();
        }
        assertEquals(List.of("Trades,1,false,1,1"), new Project(database, "t::Other2", "datasetGroup=other [ Trades" + columns)
                .load(null, "Trades", "ID\n3\n"));
        // a table whose batches do not say whose they are, as another program would leave them
        first.change("UPDATE batch_metadata SET additional_metadata = NULL RETURNING table_name");
        assertTrue(refused("nobody's", () -> first.load(null, "Trades", "ID\n9\n")).contains(
                "the table trades holds another ingest's rows"));
    }

    /** A date or a time says its year first, in four digits: written another way, one database reads it as a day another
     *  does not, so it is refused. A time is cut to the microsecond, never rounded into the next day. */
    @Test
    void aDateSaysOneDayOnEveryDatabase() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt, DAY: StrictDate, AT: Timestamp ) pk=[ DAY, AT ]; ]");
        String header = "ID,DAY,AT\n";
        for (String when : List.of("24/01/02", "24-01-02", "01/02/24", "20261222", "today", "now", "epoch", "infinity",
                " 2026-12-22", "Dec 22 2026")) {
            for (String row : List.of("2," + when + ",2026-12-22", "2,2026-12-22," + when)) {
                String said = refused(when, () -> p.load(null, "T", header + "1,2026-12-22,2026-12-22 09:00:00\n" + row
                        + "\n"));
                assertTrue(said.contains("the file 'T-") && said.contains("its year in four digits, as 2026-12-22"), said);
            }
        }
        assertEquals(List.of(), p.everything());
        assertEquals(List.of("T,1,false,5,5"), p.load(null, "T", header
                + "1,2026-12-22,2026-12-22\n"
                + "2,2026/12/22,2026-12-22 09:00:00.1234567\n"
                + "3,2026-1-2,2026-12-22T09:00:00.123456789-05:00\n"
                + "4,9999-12-31,9999-12-31 23:59:59.9999999\n"
                + "5,0001-01-01,2026-12-22 09:00:00Z\n"));
        assertEquals(List.of("1,2026-12-22,2026-12-22 00:00:00", "2,2026-12-22,2026-12-22 09:00:00.123456",
                "3,2026-01-02,2026-12-22 14:00:00.123456", "4,9999-12-31,9999-12-31 23:59:59.999999",
                "5,0001-01-01,2026-12-22 09:00:00"), p.rows("SELECT id, CAST(\"day\" AS VARCHAR), CAST(\"at\" AS"
                        + " VARCHAR) FROM t ORDER BY id"));
        // a key is the day it says, not the text that says it
        assertTrue(refused("a key twice", () -> p.load(null, "T", header + "1,2026-12-22,2026-12-22\n"
                + "2,2026/12/22,2026-12-22 00:00\n")).contains("the file 'T-"));
    }

    private static String refused(String what, Callable<?> load) {
        return String.valueOf(assertThrows(RuntimeException.class, load::call, what).getMessage());
    }

    @Test
    void aTableWhoseColumnsAreNotTheModelsIsRefused() throws Exception {
        String database = database();
        new Project(database, "t::One", "[ T( ID: BigInt, NAME: Varchar(20) ); ]").load(null, "T", "ID,NAME\n1,a\n");
        Map<String, String> changed = Map.of(
                "ID: BigInt", "the table T has a column the model does not declare",
                "ID: BigInt, NAME: Varchar(20), QTY: Double", "the table T has no column QTY of type ",
                "ID: BigInt, TITLE: Varchar(20)", "the table T has no column TITLE of type ",
                "ID: Double, NAME: Varchar(20)", "the table T has no column ID of type ");
        changed.forEach((columns, words) -> {
            Project p = new Project(database, "t::One", "[ T( " + columns + " ); ]");
            List<String> before = p.everything();
            String said = refused(columns, () -> p.load(null, "T", columns.replaceAll(": *[A-Za-z]+(\\(\\d+\\))?", "")
                    .replace(" ", "") + "\n"));
            assertTrue(said.contains(words), words + " in: " + said);
            assertEquals(before, p.everything());
        });
    }

    @Test
    void aFileThatIsNotTheOnePlannedIsRefused() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt ); ]");
        Planned planned = p.planned(null, "T", "ID\n1\n");
        Files.writeString(planned.files().values().iterator().next(), "ID\n2\n");
        assertTrue(refused("another file", () -> planned.run(new RunControl())).contains("T-1.csv"));
        assertEquals(List.of(), p.everything());
    }

    /** A file whose every line each database reads as it is written. */
    @Test
    void aFileLandsAsItIsWritten() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( NAME: String ); ]");
        String[][] files = {
                {"NAME\r\na\r\nb\r\n", "a", "b"},
                {"NAME\na\n\"\\.\"\nb\n", "a", "\\.", "b"},
                {"NAME\n \\.\n\\.x\nb\\.\n\\\\.\n", " \\.", "\\.x", "b\\.", "\\\\."},
                {"NAME\n\"a\n\\.\nb\"\nc\n", "a\n\\.\nb", "c"},
                {"NAME\na\n\\.", "a", "\\."},
                {"NAME\n\"5\"\" pipe\"\n\"\"\"\"\n\"a,b\"\n", "5\" pipe", "\"", "a,b"}};
        for (int i = 0; i < files.length; i++) {
            p.load(null, "T", files[i][0]);
            assertEquals(List.of(files[i]).subList(1, files[i].length).stream().sorted().toList(), p.rows("SELECT name FROM"
                    + " t WHERE lake_batch_id = " + (i + 1)).stream().sorted().toList(), files[i][0]);
        }
    }

    /** A file one database's own reader takes and the other's refuses, and the rows where it is taken: a mark before the
     *  header, an empty line, an empty value past the last column, a whole number written another way, a text longer than
     *  its column, a line that is only {@code \.}, a quote inside a value that is not in quotes, a space past one's
     *  closing quote. No file lands otherwise than it is written (the register's history-target). */
    static final Map<String, List<String>> READERS_OWN = Map.of("\uFEFFID,N\na,1\n", List.of("a,1"),
            "ID,N\n\na,1\n", List.of("a,1"), "ID,N\na,1,\n", List.of("a,1"), "ID,N\na,1.0\n", List.of("a,1"),
            "ID,N\na long name,1\n", List.of("a long name,1"), "ID\na\n\\.\nb\n", List.of("a", "\\.", "b"),
            "ID\r\n\\.\r\nb\r\n", List.of("\\.", "b"), "ID,N\n5\",1\n6\",2\n", List.of("5\",1", "6\",2"),
            "ID,N\n\"a\" ,1\n", List.of("a,1"));

    final List<String> readersOwn(String file) throws Exception {
        boolean two = file.contains(",");
        Project p = new Project(database(), "t::One", two ? "[ T( ID: Varchar(3), N: BigInt ); ]" : "[ T( ID: Varchar(3) ); ]");
        p.load(null, "T", file);
        return p.rows(two ? "SELECT id, n FROM t" : "SELECT id FROM t");
    }

    /** Several loads at once, the first ever among them: each lands whole under a number of its own or is refused and
     *  leaves nothing. */
    @Test
    void loadsAtOnceNeverMix() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( LOADED: BigInt ); ]");
        List<Planned> loads = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            loads.add(p.planned(null, "T", "LOADED\n" + (i + "\n").repeat(i)));
        }
        List<String> landed = together(loads);
        landed(landed.size());
        // the batches are 1 to n, each the rows of one load
        assertEquals(landed, p.rows("SELECT 'T,' || lake_batch_id || ',false,' || count(*) || ',' || count(*) FROM t GROUP BY"
                + " lake_batch_id HAVING count(DISTINCT loaded) = 1 AND min(loaded) = count(*) ORDER BY 1"));
        assertEquals(List.of(landed.size() + "," + landed.size()), p.rows("SELECT max(table_batch_id), count(*) FROM"
                + " batch_metadata"));
    }

    /** The same delivery sent several times at once lands once, and each sending that is not refused is answered with
     *  its one batch. */
    @Test
    void theSameDeliveryAtOnceLandsOnce() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt ); ]");
        List<String> answers = together(Collections.nCopies(6, p.planned("eod", "T", "ID\n1\n")));
        landed(answers.size());
        assertEquals("T,1,false,1,1", answers.getFirst());
        assertEquals(Collections.nCopies(answers.size() - 1, "T,1,true,1,1"), answers.subList(1, answers.size()));
        assertEquals(List.of("1,1"), p.rows("SELECT count(*), max(lake_batch_id) FROM t"));
    }

    /** What {@code loads}, begun at once, each say they did, in order: nothing of one that is refused. */
    private static List<String> together(List<Planned> loads) throws Exception {
        List<Callable<List<String>>> runs = new ArrayList<>();
        for (Planned load : loads) {
            runs.add(() -> {
                try {
                    return load.run(new RunControl());
                } catch (RuntimeException refused) {
                    return List.of();
                }
            });
        }
        List<String> landed = new ArrayList<>();
        try (ExecutorService together = Executors.newFixedThreadPool(runs.size())) {
            for (var run : together.invokeAll(runs)) {
                landed.addAll(run.get());
            }
        }
        landed.sort(null);
        return landed;
    }

    /** How many of several loads at once were answered: every one where a load waits for the one before it. */
    abstract void landed(int loads);
}
