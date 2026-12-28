// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.base.RunControl;
import com.legend.caller.SignIn;
import com.legend.executionplan.ExecutionPlan;
import com.legend.executionplan.PlanJson;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.result.Output;
import com.legend.testbackend.Fixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link HistoryLoads} by DuckDB, into Iceberg tables in a Polaris catalog of this machine's ({@link Polaris}). */
class HistoryLoadsDuckDbIcebergTest extends HistoryLoads {

    static {
        DuckDbExtensions.given();
    }

    /** A name that follows one of these words is a table's. */
    private static final Pattern TABLES = Pattern.compile("(?i)\\b(FROM|JOIN|INTO|UPDATE|TABLE) +(\\w+)");

    private final Map<Db, String> warehouses = new ConcurrentHashMap<>();
    /** The session a question by hand is asked on. */
    private final ThreadLocal<Fixture> asking = new ThreadLocal<>();
    /** The file's own name there. */
    private final ThreadLocal<String> file = new ThreadLocal<>();

    @Override
    DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    /** {@inheritDoc} A file, and a catalog of its own. */
    @Override
    Db database() throws Exception {
        String its = "history-" + (warehouses.size() + 1);
        Db database = new Db("type: DuckDB; specification: DuckDB { path: '" + dir.resolve(its + ".duckdb").toString()
                .replace('\\', '/') + "'; }; auth: Test;", null);
        warehouses.put(database, Polaris.warehouse(dir.resolve(its)));
        return database;
    }

    @Override
    String tables() {
        return " as Iceberg(catalog=t::InCatalog, namespace='main')";
    }

    @Override
    String beside(Db database) {
        return "RelationalDatabaseConnection t::InCatalog { store: t::DB; type: Iceberg; specification: Iceberg { uri: '"
                + Polaris.uri() + "'; warehouse: '" + warehouses.get(database) + "'; }; auth: UserNamePassword {"
                + " userNameVaultReference: 'LAKE_ID'; passwordVaultReference: 'LAKE_SECRET'; }; }\n";
    }

    @Override
    Map<String, String> environment() {
        return Map.of("LAKE_ID", Polaris.ID, "LAKE_SECRET", Polaris.SECRET);
    }

    @Override
    void answer(Project p, String query, String runtime, Output output) throws IOException {
        Execution.runOnProjectDatabases(Compiler.query(p.ctx, query), runtime, null, Map.of(), new SignIn.Environment(
                environment()), output, new RunControl());
    }

    /** {@inheritDoc} In the catalog, where a name that says no more is one of its own. */
    @Override
    Sessions.Session session(Project p, boolean toChange) {
        PlanSessions.Source all = PlanSessions.shared(new SignIn.Environment(environment()));
        Sessions.Session session = toChange ? all.openToChange(p.target) : all.open(p.target);
        String name = ((ExecutionPlan.Database.Declared) p.target.database()).connection().catalogs().getFirst().name();
        Fixture own = Fixture.on(session, type());
        file.set(own.texts("SELECT current_database()").getFirst().getFirst());
        asking.set(own);
        own.texts("SELECT schema_name FROM information_schema.schemata WHERE catalog_name = '" + name + "' ORDER BY"
                + " schema_name <> 'main' LIMIT 1").forEach(schema -> own.execute("USE \"" + name + "\"." + schema.getFirst()));
        return session;
    }

    /** {@inheritDoc} Its names are in lower case and are found in no other, and each ingest has a record of its own. A plain
     *  table to compare with is in the file, which the connection finds by itself. */
    @Override
    String asked(String sql) {
        // the records of its ingests, which these tests' own words call one
        List<String> its = !sql.contains("batch_metadata") ? List.of() : asking.get().texts("SELECT table_name FROM"
                + " information_schema.tables WHERE table_schema = 'main' AND table_name LIKE 'batch_metadata_%' ORDER BY 1")
                .stream().map(List::getFirst).toList();
        if (sql.startsWith("UPDATE batch_metadata ")) {
            return its.stream().map(r -> sql.replaceFirst("batch_metadata", r)).collect(Collectors.joining("; "));
        }
        return TABLES.matcher(sql).replaceAll(m -> m.group(1) + " " + (!m.group(2).equalsIgnoreCase("batch_metadata")
                ? (m.group(2).startsWith("plain_") ? "\"" + file.get() + "\".main." : "") + m.group(2).toLowerCase(Locale.ROOT)
                : its.size() == 1 ? its.getFirst()
                        : its.stream().map(r -> "SELECT * FROM " + r).collect(Collectors.joining(" UNION ALL ", "(", ")"))));
    }

    /** {@inheritDoc} A table once made stays, so a batch refused after leaves those it made, with no rows. */
    @Override
    List<String> held(String table, List<String> rows) {
        return rows.isEmpty() ? List.of() : super.held(table, rows);
    }

    /** {@inheritDoc} An ingest's record is its own, and says nothing of whose the rows are that it did not bring. */
    @Override
    String anothers(String table) {
        return "the table " + table + " holds rows that no batch in ";
    }

    @Override
    String record(String ingest) {
        return "batch_metadata_" + ingest.replace("::", "__").toLowerCase(Locale.ROOT);
    }

    /** {@inheritDoc} Iceberg changes no column's places: its values go into another, which takes its name. */
    @Override
    List<String> widens(String table, String column, String type) {
        String change = "ALTER TABLE " + table;
        String written = column.toUpperCase(Locale.ROOT);
        return List.of(change + " ADD COLUMN wider " + type, "UPDATE " + table + " SET wider = " + written,
                change + " DROP COLUMN " + written, change + " RENAME COLUMN wider TO " + written);
    }

    /** Whoever runs a load signs in, by the names the model says: a plan has no secret, nor has a refusal or what DuckDB says
     *  of those it was told; and lite's server, which answers whoever asks, signs in to no catalog yet. */
    @Test
    void nothingSaysASecret() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt ) pk=[ ID ]; ]");
        Planned load = p.planned(null, "T", "ID\n1\n");
        String plan = PlanJson.write(load.plan());
        assertTrue(plan.contains("LAKE_SECRET") && !plan.contains(Polaris.SECRET), plan);
        assertEquals("connection 't::InCatalog' signs in with the environment variable LAKE_SECRET, which is not set",
                refused("no secret", () -> load.run(new RunControl(), Map.of("LAKE_ID", Polaris.ID))));
        String wrong = refused("a wrong one", () -> load.run(new RunControl(), Map.of("LAKE_ID", Polaris.ID, "LAKE_SECRET",
                "of-somebody-else")));
        assertTrue(wrong.contains(Polaris.uri()) && !wrong.contains("of-somebody-else"), wrong);
        assertEquals(List.of("T,1,false,1,1,0,0"), load.run(new RunControl()));
        String told = String.join("\n", p.rows("SELECT secret_string FROM duckdb_secrets()"));
        assertTrue(told.contains("client_secret=redacted") && !told.contains(Polaris.SECRET), told);
        String asked = refused("lite's server", () -> {
            super.answer(p, "|#I{t::One.T}#", "t::Deployed", new Output.Csv(new StringWriter()));
            return null;
        });
        assertTrue(asked.contains("the catalog t::InCatalog") && asked.contains("lite's server does not yet"), asked);
    }

    /** A question's tables are read as of the batches it asked for first: a load that lands between the two is in none. */
    @Test
    void aLoadThatLandsWhileAQuestionIsAskedIsInNoneOfItsTables() throws Exception {
        Project p = new Project(database(), "t::Two", "Snapshot<" + HEADED + "> writeMode=BatchMilestoned", "[ A( ID: BigInt[1], N: BigInt )"
                + " pk=[ ID ]; B( ID: BigInt[1], N: BigInt ) pk=[ ID ]; ]", "");
        p.load(null, "A", "ID,N\n1,1\n", "B", "ID,N\n1,1\n2,1\n");
        String question = "|#I{t::Two.A}#->concatenate(#I{t::Two.B}#)->select(~[ID, N])->sort([ascending(~N), ascending(~ID)])";
        ExecutionPlan.Sql sent = ((ExecutionPlan.TdsResult) Compiler.query(p.ctx, question).executionPlan("t::Deployed").root())
                .sql();
        try (Sessions.Session asks = session(p, false)) {
            Fixture its = asking.get();
            sent.before().forEach(its::execute);
            p.load(null, "A", "ID,N\n1,2\n", "B", "ID,N\n1,2\n");
            assertEquals(List.of(List.of("1", "1"), List.of("1", "1"), List.of("2", "1")), texts(asks, sent.statement()));
        }
        assertEquals(List.of("ID,N", "1,2", "1,2"), p.query(question));
    }

    /** A load adds a file or two to each table it changes. They are joined once twenty have gathered, so a table that takes a
     *  hundred loads has few, and the rows it had. */
    @Test
    void aHundredLoadsLeaveEachTableWithFewFiles() throws Exception {
        Project p = new Project(database(), "t::One", "Delta<" + HEADED + "> writeMode=BatchMilestoned", "[ T( ID: BigInt[1],"
                + " N: BigInt ) pk=[ ID ]; ]", "");
        for (int i = 1; i <= 100; i++) {
            assertEquals(List.of("T," + i + ",false,2," + (i == 1 ? "2,0,0" : "1,1,0")), p.load(null, "T", "ID,N\n0," + i + "\n"
                    + i + ",0\n"));
        }
        assertEquals(List.of("101,100,0", "99,0,0"), p.rows("SELECT count(*), sum(n), min(id) FROM t WHERE lake_out_id = 999999999"
                + " UNION ALL SELECT count(*), 0, min(id) FROM t WHERE lake_out_id <> 999999999 ORDER BY 1 DESC"));
        for (String table : List.of("t", "batch_metadata_t__one", "batch_lock_t__one")) {
            int files = Integer.parseInt(p.rows("SELECT count(*) FROM iceberg_files('" + table + "')").getFirst());
            assertTrue(files <= 40, table + " has " + files);
        }
    }

    /** A whole number past its column's range is refused, though an Iceberg table's column holds a wider one. */
    @Test
    void aWholeNumberPastItsColumnsRangeIsRefused() throws Exception {
        Project p = new Project(database(), "t::One", "[ T( ID: BigInt, S: SmallInt, B: TinyInt ); ]");
        for (String past : List.of("1,32768,1", "1,1,128")) {
            String why = refused(past, () -> p.load(null, "T", "ID,S,B\n" + past + "\n"));
            assertTrue(why.contains("128") || why.contains("32768"), why);
        }
        assertEquals(List.of("T,1,false,1,1,0,0"), p.load(null, "T", "ID,S,B\n1,32767,-128\n"));
        assertEquals(List.of("ID,S,B", "1,32767,-128"), p.query("|#I{t::One.T}#"));
    }

    @Test
    void aTablesKeyIsToldByItsColumnsNames() throws Exception {
        aKeyIsToldByItsColumnsNames();
    }

    @Test
    void everyReadOfADocumentReadsItsJson() throws Exception {
        Project p = aDocumentIsReadAsItsJson();
        String texts = "->filter(r|$r.V->get(0)->isNotEmpty())->extend(~[A: r|$r.V->toMany(@String)->joinStrings('|')])";
        for (String made : List.of("->pivot(~K, ~[N: x|$x.ID: y|$y->sum()])", "->groupBy(~[V], ~[N: x|$x.ID: y|$y->sum()])")) {
            assertEquals(List.of("A", "caf\u00e9|a\tb"), p.query("|#I{t::Added.A}#" + made + texts + "->select(~[A])"), made);
        }
        assertEquals(List.of("K,1__|__N,2__|__N,3__|__N,4__|__N", "b,,\"x\"\"y\",,", "a,,,,"), p.query("|#I{t::Added.A}#->pivot("
                + "~ID, ~[N: x|$x.V->get('l')->get(0)->to(@String): y|$y->joinStrings('')])->sort(~K->descending())"));
    }

    @Override
    boolean itsConnectionFindsThem() {
        return false;
    }

    @Override
    void landed(int loads) {
        assertTrue(loads >= 1, "one of them at least");
    }

    @Override
    boolean readsPastAByteOrderMark() {
        return true;
    }

    @Override
    boolean keepsADocumentsText() {
        return true;
    }

    @Override
    boolean takesALooseDocument() {
        return true;
    }

    @Override
    boolean holdsRowsToAKey() {
        return false;
    }

    @Override
    List<String> last(Project p, String... ingests) {
        return Arrays.stream(ingests).sorted().flatMap(i -> p.rows("SELECT ingest, batch_id FROM batch_lock_"
                + i.replace("::", "__")).stream()).toList();
    }
}
