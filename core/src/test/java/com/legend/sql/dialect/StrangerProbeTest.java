package com.legend.sql.dialect;
import com.legend.*;
import com.legend.compiler.element.ModelContext;
import com.legend.exec.Sessions;
import com.legend.json.Json;
import com.legend.leansql.LeanSqlBaseline;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.planner.KeptProbeRead;
import com.legend.sql.*;
import com.legend.testbackend.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
/** Scratch probe, never committed: what the deploy's list refuses, deployed all the same and read by a session of other settings. */
class StrangerProbeTest {
    static final Map<String,String> PG = Map.of("TimeZone","'Pacific/Kiritimati'","DateStyle","'German, DMY'","IntervalStyle","'sql_standard'","timezone_abbreviations","'India'","extra_float_digits","-3","bytea_output","'escape'","search_path","pg_temp");
    static String msg(Throwable e) { while (e.getCause() != null) e = e.getCause(); String m = String.valueOf(e.getMessage()).replaceAll("\\s+"," "); return e.getClass().getSimpleName() + ": " + m.substring(0, Math.min(170, m.length())); }
    @Test void probe() throws Exception {
        System.setProperty("probe.all", "true");
        String db = System.getProperty("probe.db"); boolean duck = db.equals("DuckDB");
        Path file = Files.createTempDirectory("probe").resolve("p.duckdb");
        java.util.function.Supplier<Sessions.Session> open = () -> duck ? TestBackends.platformFileSession(file)
                : TestBackends.postgresAt("jdbc:postgresql://127.0.0.1:" + com.legend.testing.EmbeddedPostgres.shared().port() + "/postgres?user=postgres");
        AnsiSqlRenderer d = (AnsiSqlRenderer) com.legend.database.Databases.dialect(DatabaseType.valueOf(db));
        record Case(int i, String q, List<String> beyond) { }
        List<Case> made = new ArrayList<>(); Map<String,Integer> n = new TreeMap<>(); List<String> said = new ArrayList<>(); Map<String,Integer> mv = new TreeMap<>();
        Map<String,ModelContext> by = new HashMap<>(); int i = 0;
        try (Sessions.Session s = open.get()) {
            Fixture own = Fixture.on(s, DatabaseType.valueOf(db));
            d.sessionSetup().forEach(own::execute);
            String control = duck ? "SELECT CAST(TIMESTAMPTZ '2024-01-02 00:00:00+00' AS VARCHAR) AS x" : "SELECT CAST(DATE '2024-01-02' AS text) AS x, CAST(0.1::float8 + 0.2::float8 AS text) AS y";
            own.execute("CREATE TABLE o_0 AS " + control); own.execute("CREATE VIEW v_0 AS " + control); made.add(new Case(0, "CONTROL", List.of("CONTROL")));
            for (String line : Files.readAllLines(com.legend.testing.Runfile.property("legend.lean_sql.channel_a"))) {
                if (line.isBlank()) continue;
                Json.Obj c = Json.parseObject(line); String m = ((Json.Str) c.get("model")).value(); String q = ((Json.Str) c.get("expression")).value().replaceAll("[ \\t]+"," ");
                KeptProbeRead.R r;
                try {
                    ModelContext ctx = by.get(m);
                    if (ctx == null) { ctx = Compiler.compileModel(LeanSqlBaseline.withRuntimeForProbe(m, DatabaseType.valueOf(db))); by.put(m, ctx); }
                    r = KeptProbeRead.read(Compiler.query(ctx, ((Json.Str) c.get("expression")).value()), StorelessRuntime.RUNTIME);
                } catch (RuntimeException e) { continue; }
                if (!r.relation() || r.statement() == null) continue;
                n.merge("a tables", 1, Integer::sum);
                String no = KeptProbeRead.matview(r.statement());
                mv.merge(no == null ? "taken" : no.replaceAll("'[^']*'","'..'"), 1, Integer::sum);
                List<String> beyond = KeptForms.of(r.statement()).beyond(d.keptForms());
                String g = beyond.isEmpty() ? "b on the list" : "c refused by the list"; n.merge(g, 1, Integer::sum);
                i++;
                try { own.execute("CREATE TABLE o_" + i + " AS " + d.renderStatement(r.statement()).sql()); }
                catch (RuntimeException e) { n.merge(g + ": lite's own statement fails or is no table", 1, Integer::sum); said.add("OWN " + msg(e) + " | " + beyond); continue; }
                try {
                    SqlDialect f = d.ofAFunction();
                    List<SqlDdl.Worded> words = f.renderStatement(r.statement()).sites().stream().map(x -> new SqlDdl.Worded(x.kind(), x.operands(), "x")).toList();
                    own.execute("CREATE VIEW v_" + i + " AS " + d.keptText(r.statement(), List.of(), words).sql());
                    made.add(new Case(i, q, beyond));
                } catch (RuntimeException e) { n.merge(g + ": not written as a view", 1, Integer::sum); said.add("VIEW " + msg(e) + " | " + beyond + " | " + q.replaceAll("\\s+"," ").substring(0, Math.min(200, q.length() - 1))); }
            }
        }
        Set<Integer> failed = new HashSet<>();
        Sessions.releaseKeptFiles();
        try (Sessions.Session s = open.get()) {
            Fixture st = Fixture.on(s, DatabaseType.valueOf(db));
            if (duck) { st.execute("CREATE SCHEMA IF NOT EXISTS elsewhere"); for (String x : List.of("TimeZone='Pacific/Kiritimati'","Calendar='japanese'","schema='elsewhere'","search_path='elsewhere'")) st.execute("SET " + x); }
            for (Case c : made) try {
                String make = duck ? "CREATE TABLE main.r_" + c.i() + " AS SELECT * FROM main.v_" + c.i() : "CREATE TABLE public.r_" + c.i() + " AS SELECT * FROM public.v_" + c.i();
                if (duck) st.execute(make);
                else { st.execute("CREATE FUNCTION s_" + c.i() + "() RETURNS void LANGUAGE plpgsql" + PG.entrySet().stream().map(e -> " SET " + e.getKey() + " = " + e.getValue()).collect(Collectors.joining()) + " AS $f$ BEGIN " + make + "; END $f$"); st.texts("SELECT s_" + c.i() + "()::text"); }
            } catch (RuntimeException e) { failed.add(c.i()); said.add("READ " + msg(e) + " | " + c.beyond()); }
        }
        Sessions.releaseKeptFiles();
        try (Sessions.Session s = open.get()) {
            Fixture own = Fixture.on(s, DatabaseType.valueOf(db)); d.sessionSetup().forEach(own::execute);
            for (Case c : made) {
                String g = c.beyond().isEmpty() ? "b on the list" : "c refused by the list";
                if (failed.contains(c.i())) { n.merge(g + ": THE READ FAILS", 1, Integer::sum); continue; }
                List<String> a, b;
                try { a = own.texts("SELECT * FROM o_" + c.i()).stream().map(String::valueOf).sorted().toList(); b = own.texts("SELECT * FROM r_" + c.i()).stream().map(String::valueOf).sorted().toList(); }
                catch (RuntimeException e) { n.merge(g + ": not compared", 1, Integer::sum); said.add("CMP " + msg(e)); continue; }
                boolean same = a.equals(b); n.merge(g + (same ? ": reads the same" : ": READS OTHERWISE"), 1, Integer::sum);
                if (!same) said.add("DIFF " + c.beyond() + " | " + c.q().replaceAll("\\s+"," ") + "\nPROBE         lite " + a + "\nPROBE         them " + b);
            }
        }
        n.forEach((k, v) -> System.out.println("PROBE " + db + " " + v + "  " + k)); mv.forEach((k, v) -> System.out.println("PROBE " + db + " matview " + v + "  " + k));
        said.forEach(x -> System.out.println("PROBE - " + x.substring(0, Math.min(900, x.length()))));
    }
}
