package com.legend.sql.dialect;
import com.legend.*;
import com.legend.compiler.element.ModelContext;
import com.legend.json.Json;
import com.legend.leansql.LeanSqlBaseline;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.planner.KeptProbeRead;
import com.legend.sql.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
/** Scratch probe, never committed. */
class KeptProbeTest {
    static final class Tally { int n, taken, same, beyond, other; Map<String,Integer> forms = new TreeMap<>(), alone = new TreeMap<>(), others = new TreeMap<>(); Map<String,String> eg = new TreeMap<>(); }
    final Map<String, Tally> out = new TreeMap<>();
    void ask(String set, ModelContext ctx, String query, String runtime) {
        KeptProbeRead.R r;
        try { r = KeptProbeRead.read(Compiler.query(ctx, query), runtime.isEmpty() ? null : runtime); }
        catch (RuntimeException e) { return; }
        if (!r.relation() || r.statement() == null || !Set.of("DuckDB","Postgres","Snowflake").contains(r.database())) return;
        Tally t = out.computeIfAbsent(set + " " + r.database(), k -> new Tally());
        AnsiSqlRenderer d = (AnsiSqlRenderer) com.legend.database.Databases.dialect(DatabaseType.valueOf(r.database()));
        t.n++;
        { List<String> b0 = KeptForms.of(r.statement()).beyond(d.keptForms()); boolean typed = b0.contains("a Values") || b0.contains("a SourceUrl") || b0.contains("a Dual");
          String mv = KeptProbeRead.matview(r.statement());
          t.others.merge((typed ? "rows typed in the query or a JSON source" : "over tables") + ": " + (b0.isEmpty() ? "on the list" : "refused") + ", matview " + (mv == null ? "takes" : "refuses " + mv.replaceAll("'[^']*'", "..")), 1, Integer::sum); }
        List<String> beyond = KeptForms.of(r.statement()).beyond(d.keptForms());
        if (!beyond.isEmpty()) {
            t.beyond++;
            for (String b : beyond) { t.forms.merge(b, 1, Integer::sum); t.eg.putIfAbsent(b, query.replaceAll("\\s+", " ")); }
            if (beyond.size() == 1) t.alone.merge(beyond.get(0), 1, Integer::sum);
            return;
        }
        try {
            SqlDialect f = d.ofAFunction();
            List<SqlDdl.Worded> words = f.renderStatement(r.statement()).sites().stream().map(s -> new SqlDdl.Worded(s.kind(), s.operands(), "x")).toList();
            String kept = d.keptText(r.statement(), List.of(), words).sql();
            t.taken++;
            if (flat(kept).equals(flat(d.renderStatement(r.statement()).sql()))) t.same++;
        } catch (RuntimeException e) { t.other++; t.others.merge(e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replaceAll("\\s+"," ").substring(0, Math.min(110, String.valueOf(e.getMessage()).length())), 1, Integer::sum); }
    }
    static String flat(String s) { return s.replaceAll("\\s+"," ").replaceAll("\"?\\b(main|public)\\b\"?\\.", "").replace("\"","").replace(" ASC",""); }
    @Test void probe() throws Exception {
        Map<Long,String> models = new HashMap<>(); Map<Long,ModelContext> done = new HashMap<>();
        for (String line : Files.readAllLines(com.legend.testing.Runfile.property("legend.lean_sql.core"))) {
            if (line.isBlank()) continue;
            Json.Obj c = Json.parseObject(line); long id = ((Json.Num) c.get("model_id")).longValue();
            if (c.has("model")) { models.put(id, ((Json.Str) c.get("model")).value()); continue; }
            ModelContext ctx = done.get(id);
            if (ctx == null) { try { ctx = Compiler.compileModel(models.get(id)); } catch (RuntimeException e) { continue; } done.put(id, ctx); }
            ask("core", ctx, ((Json.Str) c.get("query")).value(), ((Json.Str) c.get("runtime")).value());
        }
        for (String db : List.of("DuckDB","Postgres","Snowflake")) {
            Map<String,ModelContext> by = new HashMap<>();
            for (String line : Files.readAllLines(com.legend.testing.Runfile.property("legend.lean_sql.channel_a"))) {
                if (line.isBlank()) continue;
                Json.Obj c = Json.parseObject(line); String m = ((Json.Str) c.get("model")).value();
                ModelContext ctx = by.get(m);
                if (ctx == null) { try { ctx = Compiler.compileModel(LeanSqlBaseline.withRuntimeForProbe(m, DatabaseType.valueOf(db))); } catch (RuntimeException e) { continue; } by.put(m, ctx); }
                ask("pct", ctx, ((Json.Str) c.get("expression")).value(), com.legend.testbackend.StorelessRuntime.RUNTIME);
            }
        }
        out.forEach((k, t) -> {
            System.out.println("PROBE == " + k + ": tables " + t.n + ", deployable " + t.taken + " (same text " + t.same + "), refused by the list " + t.beyond + ", refused otherwise " + t.other);
            t.forms.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(45).forEach(e -> System.out.println("PROBE    " + e.getValue() + " (alone " + t.alone.getOrDefault(e.getKey(), 0) + ")  " + e.getKey() + "   e.g. " + t.eg.get(e.getKey()).substring(0, Math.min(150, t.eg.get(e.getKey()).length()))));
            t.others.forEach((w, n) -> System.out.println("PROBE    other " + n + " " + w));
        });
    }
}
