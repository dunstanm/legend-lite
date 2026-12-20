// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.parser;

import com.legend.Compiler;
import com.legend.exec.Sessions;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.protocol.ProtocolEmitter;
import com.legend.protocol.ProtocolReader;
import com.legend.protocol.PureComposer;
import com.legend.protocol.SourceInformation;
import com.legend.protocol.spec.DataProductAccessor;
import com.legend.testbackend.TestBackend;
import com.legend.testbackend.TestBackends;
import com.legend.testing.Lean;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A data product's access point read as a relation, {@code #P{product.accessPoint}#}
 * (docs/designs/2026-12-18-querying-data-products.md, item 1 and the proof's core part; register:
 * data-product-shape): parsed at every door, legend-pure's legacy graph fetch rooted at a class named {@code P}
 * unchanged at the platform door; compiled and run on DuckDB, its rows its function's and a query on it composed as on
 * the function's relation, in the same SQL; an access point with a target served only on a runtime of that engine;
 * what is no access point's read refused by name; legend-studio's JSON read, and the engine's form of it written back
 * byte for byte (Studio's {@code multiplicity} key, [1], is read and not written back).
 */
class DataProductAccessorTest {

    private static final TestBackend DUCKDB = TestBackends.of(DatabaseType.DuckDB);

    private static final String MODEL = """
            ###Relational
            Database m::DB ( Table T (ID INTEGER PRIMARY KEY, NAME VARCHAR(10), N INTEGER) )

            ###Connection
            RelationalDatabaseConnection m::Conn
            {
              store: m::DB; type: DuckDB;
              specification: LocalH2 { testDataSetupCSV: 'default\\nT\\nID,NAME,N\\n1,a,1\\n2,b,5\\n3,c,7\\n'; };
              auth: DefaultH2;
            }
            RelationalDatabaseConnection m::Empty { store: m::DB; %s }

            ###Pure
            function m::viaF(): meta::pure::metamodel::relation::Relation<Any>[1]
            {
              #P{m::Product.loop}#
            }

            ###Runtime
            Runtime m::RT { mappings: []; connections: [ m::DB: [ c: m::Conn ] ]; }
            Runtime m::Unlanded { mappings: []; connections: [ m::DB: [ c: m::Empty ] ]; }

            ###DataProduct
            DataProduct m::Product
            {
              accessPoints: [
                big ('Rows with N above 1') [
                  everyone: LH(|#>{m::DB.T}#->filter(r|$r.N > 1))
                ],
                served [
                  onDuckDb: LH(DuckDB, |#>{m::DB.T}#->select(~[ID, NAME])),
                  onDeephaven: LH(Deephaven, |#>{m::DB.T}#)
                ],
                odd [
                  notARelation: LH(|1),
                  itself: LH(|#P{m::Product.itself}#->limit(1)),
                  composed: LH(|#P{m::Product.everyone}#->select(~[ID])),
                  loop: LH(|m::viaF()->limit(1)),
                  x: LH(|#>{m::DB.T}#->filter(r|$r.N > 5))
                ],
                again [
                  x: LH(|#>{m::DB.T}#->filter(r|$r.N > 1))
                ]
              ]
            }
            """;

    private static String model() {
        return MODEL.formatted(DUCKDB.connectionBody());
    }

    /** {@code query} run on DuckDB: on {@code m::RT}, whose connection declares {@code T}'s three rows, landed on the
     *  session as the model declares them; else on {@code m::Unlanded}, whose connection lands nothing. */
    private static List<List<Object>> run(String query, boolean landed) {
        try (Sessions.Session session = DUCKDB.openSession()) {
            return Lean.established(model(), query, landed ? "m::RT" : "m::Unlanded", session).rows();
        }
    }

    private static String sql(String query) {
        return Compiler.query(Compiler.compileModel(model()), query).plan("m::RT").sql();
    }

    private static RuntimeException refusal(String query) {
        return assertThrows(RuntimeException.class, () -> run(query, true), query);
    }

    private static void says(RuntimeException e, String... words) {
        for (String word : words) {
            assertTrue(String.valueOf(e.getMessage()).contains(word), word + " in: " + e.getMessage());
        }
    }

    @Test
    void theAccessorParsesAtEveryDoor() {
        for (GrammarLevel door : GrammarLevel.values()) {
            assertEquals(new DataProductAccessor("a::b::Product", "daily", null),
                    SpecParser.parse("#P{a::b::Product.daily}#", door), door.name());
            assertEquals(new DataProductAccessor("Product", "daily", null),
                    SpecParser.parse("#P{Product.daily}#", door), door.name());
        }
    }

    /** legend-pure's legacy graph fetch rooted at a class named P holds a tree of properties, never a name with a '.':
     *  at the platform door it parses as it did, as the modern spelling, and as any class's legacy tree does. */
    @Test
    void theLegacyGraphFetchIsUnchangedAtThePlatformDoor() {
        assertEquals(SpecParser.parse("#{P{name, address{street}}}#", GrammarLevel.LEGEND_PLATFORM),
                SpecParser.parse("#P{name, address{street}}#", GrammarLevel.LEGEND_PLATFORM));
        assertEquals(SpecParser.parse("#{a::P{name}}#", GrammarLevel.LEGEND_PLATFORM),
                SpecParser.parse("#a::P{name}#", GrammarLevel.LEGEND_PLATFORM));
        assertEquals(SpecParser.parse("#{Person{name}}#", GrammarLevel.LEGEND_PLATFORM),
                SpecParser.parse("#Person{name}#", GrammarLevel.LEGEND_PLATFORM));
    }

    /** At the lite and engine doors a #P{...}# that is no access point's read is refused by name, naming the form. */
    @Test
    void whatIsNoAccessPointsReadIsRefusedByName() {
        for (GrammarLevel door : List.of(GrammarLevel.LEGEND_LITE, GrammarLevel.LEGEND_ENGINE)) {
            for (String island : List.of("#P{name}#", "#P{name, address{street}}#", "#P{a::Product.}#",
                    "#P{.daily}#")) {
                ParseException e = assertThrows(ParseException.class, () -> SpecParser.parse(island, door), island);
                assertTrue(e.getMessage().contains("#P{product.accessPoint}#"), island + " at " + door + ": "
                        + e.getMessage());
            }
        }
        // legend-studio writes an access point that takes parameters with them: a read passes none, at every door
        for (GrammarLevel door : GrammarLevel.values()) {
            ParseException e = assertThrows(ParseException.class,
                    () -> SpecParser.parse("#P{a::Product.daily(1, 'x')}#", door));
            assertTrue(e.getMessage().contains("passes parameters"), e.getMessage());
        }
    }

    /** The read is its function's relation: its rows, and a query on it composed as on the function's relation, in
     *  the same SQL (no new SQL: what the function reads lowers as it does in any query). */
    @Test
    void anAccessPointsRowsAreItsFunctions() {
        assertEquals(List.of(List.of(2L, "b", 5L), List.of(3L, "c", 7L)),
                run("|#P{m::Product.everyone}#->sort(~ID->ascending())", true));
        String composed = "|#P{m::Product.everyone}#->filter(r|$r.ID < 3)->select(~[ID, NAME])";
        String inline = "|#>{m::DB.T}#->filter(r|$r.N > 1)->filter(r|$r.ID < 3)->select(~[ID, NAME])";
        assertEquals(List.of(List.of(2L, "b")), run(composed, true));
        assertEquals(run(inline, true), run(composed, true));
        assertEquals(sql(inline), sql(composed));
        // an access point read inside another's function, and one with a target on a runtime of that engine
        assertEquals(List.of(List.of(2L), List.of(3L)),
                run("|#P{m::Product.composed}#->sort(~ID->ascending())", true));
        assertEquals(List.of(List.of(1L, "a")), run("|#P{m::Product.onDuckDb}#->filter(r|$r.ID == 1)", true));
    }

    /** What it reads is there where a deployment landed it; on any other database a read of a table nobody landed
     *  fails as a query of that table fails, naming it. */
    @Test
    void anAccessPointReadWhereItsTablesWereNeverLandedFailsAsAQueryOfThemFails() {
        RuntimeException direct = assertThrows(RuntimeException.class,
                () -> run("|#>{m::DB.T}#->filter(r|$r.N > 1)", false));
        RuntimeException read = assertThrows(RuntimeException.class, () -> run("|#P{m::Product.everyone}#", false));
        assertEquals(direct.getClass(), read.getClass());
        assertEquals(direct.getMessage(), read.getMessage());
        assertTrue(read.getMessage().contains("Table with name T does not exist"), read.getMessage());
    }

    @Test
    void anAccessPointWithATargetIsRefusedByNameOnAnotherEngine() {
        says(refusal("|#P{m::Product.onDeephaven}#->limit(1)"),
                "m::Product.onDeephaven", "Deephaven", "m::RT", "DuckDB");
        // on the SQL text's road as on the run's
        RuntimeException e = assertThrows(RuntimeException.class, () -> sql("|#P{m::Product.onDeephaven}#"));
        says(e, "m::Product.onDeephaven", "Deephaven", "DuckDB");
    }

    @Test
    void anUnknownProductOrAccessPointIsRefusedByName() {
        says(refusal("|#P{m::Nope.everyone}#"), "m::Nope", "does not declare");
        says(refusal("|#P{m::Product.nope}#"), "m::Product", "'nope'", "everyone", "onDuckDb", "composed");
        says(refusal("|#P{m::Product.notARelation}#"), "m::Product.notARelation", "not a relation");
        says(refusal("|#P{m::Product.itself}#"), "m::Product.itself", "reads itself");
        // read again through a function of the model, refused by name where phase G½ meets it inside itself
        says(refusal("|#P{m::Product.loop}#"), "m::Product.loop", "reads itself");
        // an id two groups hold names no one access point: both groups named, never the last taken
        says(refusal("|#P{m::Product.x}#"), "m::Product", "'x'", "'odd'", "'again'", "names no one access point");
    }

    /** legend-studio's JSON ({@code V1_DataProductAccessor}: a classInstance of type P, its path the product's full
     *  name then the access point's id, its parameters), read, and the engine's form (no {@code multiplicity} key)
     *  written back byte for byte: Studio's {@code multiplicity} [1] is read and not written back; printed as
     *  legend-cube's IRPrinter writes it. */
    @Test
    void legendStudiosJsonReadsAndWritesBack() {
        String json = "{\"_type\":\"lambda\",\"body\":[{\"_type\":\"classInstance\",\"type\":\"P\",\"value\":"
                + "{\"path\":[\"demo::Product\",\"trades\"],\"parameters\":[]}}],\"parameters\":[]}";
        assertEquals(json, ProtocolEmitter.emitLambda(ProtocolReader.lambda(json)));
        assertEquals(new DataProductAccessor("demo::Product", "trades", null),
                ProtocolReader.lambda(json).body().get(0));
        assertEquals("|#P{demo::Product.trades}#", PureComposer.lambda(json, PureComposer.Style.STANDARD));
        // Studio's own JSON, its multiplicity [1] on the classInstance, read as the same read
        String studio = json.replace("\"type\":\"P\",", "\"multiplicity\":{\"lowerBound\":1,\"upperBound\":1},"
                + "\"type\":\"P\",");
        assertEquals(new DataProductAccessor("demo::Product", "trades", null),
                ProtocolReader.lambda(studio).body().get(0));
        // text to JSON and back, its spans kept
        String parsed = ProtocolEmitter.emitLambda(SpecParser.parseLambda("|#P{demo::Product.trades}#->limit(11)"));
        assertTrue(parsed.contains("\"type\":\"P\",\"value\":{\"path\":[\"demo::Product\",\"trades\"],"
                + "\"parameters\":[]}"), parsed);
        assertEquals(parsed, ProtocolEmitter.emitLambda(ProtocolReader.lambda(parsed)));
        assertEquals(SourceInformation.stripAll(parsed),
                ProtocolEmitter.emitLambda(ProtocolReader.lambda(SourceInformation.stripAll(parsed))));
        // an access point read with parameters, and a path of another shape, refused by name
        for (String value : List.of("{\"path\":[\"demo::Product\",\"trades\"],\"parameters\":[\"1\"]}",
                "{\"path\":[\"demo::Product\"],\"parameters\":[]}", "{\"path\":[\"demo::Product\",\"trades\"]}")) {
            String bad = json.replace("{\"path\":[\"demo::Product\",\"trades\"],\"parameters\":[]}", value);
            assertInstanceOf(IllegalArgumentException.class,
                    assertThrows(RuntimeException.class, () -> ProtocolReader.lambda(bad)), value);
        }
    }
}
