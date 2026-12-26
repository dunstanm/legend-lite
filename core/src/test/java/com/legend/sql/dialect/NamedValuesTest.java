// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.sql.dialect;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.executionplan.ExecutionPlan;
import com.legend.planner.HostPlans;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A QUERY'S PLAN AS A HOST TAKES IT ({@link HostPlans}): a statement with each value named once, on Postgres by its number, on
 * Snowflake by its name in a call, and nowhere else; and a session told what Java's driver says of itself. That each database
 * reads it so is asked of the databases, by Python and by a page ({@code test_queries_postgres.py}, {@code
 * snowflake-live.test.ts}).
 */
class NamedValuesTest {

    private static final ModelContext MODEL = Compiler.compileModel("""
            ###Relational
            Database t::DB ( Table T ( ID BIGINT PRIMARY KEY, S VARCHAR(20), DAY DATE, P DECIMAL(18, 4), F DOUBLE, "a$$'b" BIT ) )
            ###Mapping
            Mapping t::M ( )
            ###Connection
            RelationalDatabaseConnection t::P { store: t::DB; type: Postgres; specification: Static { name: 'd'; host: 'h'; port: 1; };
              auth: Test; }
            RelationalDatabaseConnection t::S { store: t::DB; type: Snowflake;
              specification: Snowflake { name: 'lake'; account: 'acme'; warehouse: 'wh'; region: 'us-east-2'; };
              auth: SnowflakePublic { publicUserName: 'u'; privateKeyVaultReference: 'K'; passPhraseVaultReference: 'P'; }; }
            RelationalDatabaseConnection t::D { store: t::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime t::Postgres { mappings: [ t::M ]; connections: [ t::DB: [ db: t::P ] ]; }
            ###Runtime
            Runtime t::Snowflake { mappings: [ t::M ]; connections: [ t::DB: [ db: t::S ] ]; }
            ###Runtime
            Runtime t::DuckDB { mappings: [ t::M ]; connections: [ t::DB: [ db: t::D ] ]; }
            """);

    /** A value of each type, beside a text and a name that hold what a value's place is written with, and quotes. */
    private static final String EACH = """
            {n: Integer[1], s: String[1], d: Decimal[1], f: Float[1], b: Boolean[1], day: StrictDate[1], at: DateTime[0..1]
            |#>{t::DB.T}#->filter(r|($r.ID > $n) && ($r.S->toOne() == ($s + 'it\\'s a ? of $1, \\\\ and :V0')) && ($r.P->toOne() < $d)
              && ($r.F->toOne() < $f) && ($r.'a$$\\'b'->toOne() == $b) && ($r.DAY->toOne() == $day))
            ->extend(~[n: r|$n, at: r|$at])->select(~[n, at])}""";
    private static final String PIVOT = """
            {n: Integer[1]|#>{t::DB.T}#->filter(r|$r.ID > $n)->select(~[S, ID, DAY])
            ->pivot(~[DAY], ~['it\\'s': r|$r.ID + $n : y|$y->sum(), n: r|$r.ID : y|$y->count()])}""";
    private static final String NUMBER = "{x: Number[1]|#>{t::DB.T}#->select(~ID)->filter(r|$r.ID > $x)}";

    private static List<ExecutionPlan.Sql> planned(String query, String on) {
        return statements(HostPlans.of(Compiler.query(MODEL, query).executionPlan("t::" + on)));
    }

    private static List<ExecutionPlan.Sql> statements(ExecutionPlan plan) {
        return switch (plan.root()) {
            case ExecutionPlan.Keyed k -> List.of(k.keys(), k.body());
            case ExecutionPlan.TdsResult t -> List.of(t.sql());
            case ExecutionPlan.Node other -> throw new AssertionError(other);
        };
    }

    private static ExecutionPlan.Named named(ExecutionPlan.Sql sql) {
        return Objects.requireNonNull(sql.named(), sql.statement());
    }

    @Test
    void eachIsThereOnceByItsNumberOrInACall() {
        ExecutionPlan.Named body = named(planned("""
                {n: Integer[1]|#>{t::DB.T}#->filter(r|$r.ID > $n)->select(~[S, ID])->pivot(~[S], ~[n: r|$r.ID : y|$y->count()])}""",
                "Postgres").getLast());
        assertEquals(List.of(new ExecutionPlan.Named.Value.Parameter("n", false), new ExecutionPlan.Named.Value.Keys(0)), body.values());
        assertEquals("""
                SELECT COUNT(CASE WHEN "t0".s = (CAST($2 AS VARCHAR[]))[1 + #] THEN "t0".id END) AS "_pk#__u0"
                FROM t AS "t0"
                WHERE "t0".id > CAST($1 AS BIGINT)""", marked(body.statement(), body.regions()));
        ExecutionPlan.Named call = named(planned("""
                {n: Integer[1], s: String[1]|#>{t::DB.T}#->select(~[ID, S])->filter(r|($r.ID > $n) && ($r.S->toOne() != $s) && ($s != 'it\\'s \\\\'))
                ->select(~ID)}""", "Snowflake").getFirst());
        assertEquals(List.of(new ExecutionPlan.Named.Value.Parameter("n", false), new ExecutionPlan.Named.Value.Parameter("s", false)), call.values());
        assertEquals("""
                WITH lite AS PROCEDURE (V0 NUMBER(38,0), V1 VARCHAR) RETURNS TABLE () LANGUAGE SQL AS '
                BEGIN
                %s;
                LET answer RESULTSET := (
                SELECT "t0"."ID" AS "ID"
                FROM "T" AS "t0"
                WHERE "t0"."ID" > :V0 AND ("t0"."S" IS DISTINCT FROM :V1) AND (:V1 IS DISTINCT FROM ''it''''s \\\\\\\\'')
                );
                RETURN TABLE(answer);
                END' CALL lite(TO_NUMBER(?, 38, 0), ?)""".formatted(new Snowflake().sessionSetup().getFirst().replace("'", "''")), call.statement());
    }

    /** What only a pivot's columns read comes last, and says so: where there is no key, nothing in the text says its number. */
    @Test
    void whatOnlyAKeysCopyReadsComesLast() {
        String query = """
                {s: String[1], n: Integer[1], x: Integer[1]|#>{t::DB.T}#->select(~[S, ID, DAY])
                ->pivot(~[S], ~[n: r|if($r.S == $s, |$r.ID + $n, |$x) : y|$y->sum()])->filter(r|$r.DAY->isEmpty() || ($n > 1))}""";
        for (String on : List.of("Postgres", "Snowflake")) {
            ExecutionPlan.Named body = named(planned(query, on).getLast());
            assertEquals(List.of(new ExecutionPlan.Named.Value.Parameter("n", false)), body.values().subList(0, 1), on);
            assertEquals(java.util.Set.of(new ExecutionPlan.Named.Value.Parameter("s", true), new ExecutionPlan.Named.Value.Parameter("x", true),
                    new ExecutionPlan.Named.Value.Keys(0)), java.util.Set.copyOf(body.values().subList(1, 4)), on);
        }
    }

    @Test
    void aStatementThatTakesNoneNamesNoneAndADuckDbIsHandedOneForEveryPlace() {
        assertNull(planned("|#>{t::DB.T}#->select(~ID)", "Postgres").getFirst().named());
        assertNull(planned(EACH, "DuckDB").getFirst().named());
        // a Number's type is its value's: Postgres's driver says it, and a call cannot
        assertEquals("""
                SELECT "t0".id AS "ID"
                FROM t AS "t0"
                WHERE "t0".id > $1""", named(planned(NUMBER, "Postgres").getFirst()).statement());
        assertNull(planned(NUMBER, "Snowflake").getFirst().named());
        // and rows that the query itself has are the plan's own value, which no host is asked for
        assertNull(planned("""
                {n: Integer[1]|sourceUrl('data:application/json,[{"ID": 1}]')->extend(~[ID: r|cast(get($r.data, 'ID'), @Integer)])
                ->select(~[ID])->filter(r|$r.ID > $n)}""", "Postgres").getFirst().named());
    }

    /** What Java's driver tells a session of Postgres, a host's is told by its plan; Java's own plan leaves it to the driver. */
    @Test
    void aSessionIsToldHowAValueIsWrittenAsText() {
        for (String query : List.of(NUMBER, PIVOT)) {
            ExecutionPlan ours = Compiler.query(MODEL, query).executionPlan("t::Postgres");
            for (ExecutionPlan.Sql sql : statements(ours)) {
                assertEquals(List.of("SET TimeZone='UTC'"), sql.target().session());
                assertNull(sql.named());
            }
            for (ExecutionPlan.Sql sql : statements(HostPlans.of(ours))) {
                assertEquals(List.of("SET TimeZone='UTC'", "SET DateStyle='ISO'", "SET extra_float_digits=3"), sql.target().session());
            }
        }
        for (String on : List.of("DuckDB", "Snowflake")) {
            ExecutionPlan ours = Compiler.query(MODEL, "|#>{t::DB.T}#->select(~ID)").executionPlan("t::" + on);
            assertEquals(ours, HostPlans.of(ours), on);
        }
    }

    /** Each name taken back to its {@code ?}, the named text is the statement's own, a copy's places too. */
    @Test
    void theTwoTextsAreOne() {
        for (String query : List.of(EACH, PIVOT)) {
            for (ExecutionPlan.Sql sql : planned(query, "Postgres")) {
                ExecutionPlan.Named by = named(sql);
                assertEquals(marked(sql.statement(), sql.regions()), marked(by.statement(), by.regions())
                        .replaceAll("\\(CAST\\(\\$\\d+ AS VARCHAR\\[]\\)\\)\\[1 \\+ #]|CAST\\(\\$\\d+ AS [A-Z ]+\\)", "?"));
                assertEquals(by.values().stream().distinct().toList(), by.values(), "each once");
            }
            for (ExecutionPlan.Sql sql : planned(query, "Snowflake")) {
                ExecutionPlan.Named by = named(sql);
                String call = marked(by.statement(), by.regions());
                String inside = call.substring(call.indexOf("RESULTSET := (\n") + 15, call.lastIndexOf("\n);\nRETURN TABLE"));
                assertEquals(marked(sql.statement(), sql.regions()), inside.replaceAll(":V\\d+\\[#]::VARCHAR|(?<!and ):V\\d+", "?")
                        .replace("''", "'").replace("\\\\", "\\"));
                assertEquals(by.values().size(), call.substring(call.lastIndexOf("END'")).chars().filter(c -> c == '?').count());
            }
        }
    }

    /** {@code text} with {@code #} at each place where a copy of a region writes its key's position. */
    private static String marked(String text, List<ExecutionPlan.Region> regions) {
        StringBuilder out = new StringBuilder(text);
        regions.stream().flatMap(r -> r.counters().stream()).sorted(Comparator.reverseOrder()).forEach(at -> out.insert(at, "#"));
        return out.toString();
    }
}
