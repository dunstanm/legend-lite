// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A MATERIALIZED VIEW AND A DATA PRODUCT READ WHAT LITE LOADS, AND NOTHING ELSE, whichever way their function comes to a
 *  table: one that no ingest of the model makes is refused by name, and the same function over one that an ingest makes is
 *  not. */
class OnlyLoadedTablesTest {

    /** Each way to come to the table {@code [T]}, as a function of one column. */
    private static final Map<String, String> WAYS = new LinkedHashMap<>();

    static {
        WAYS.put("written", "|#>{t::Store.[T]}#->select(~[ID])");
        WAYS.put("a view of the store", "|#>{t::Store.[T]_SEEN}#->select(~[ID])");
        WAYS.put("SQL", "|#SQL{select \"ID\" from tb('t::Store.[T]')}#");
        WAYS.put("a function", "|t::rowsOf[T]()");
        WAYS.put("another access point", "|#P{t::Others.[T]}#");
        WAYS.put("a class", "|t::Of[T].all()->project(~[ID: x|$x.id])->from(t::Map, t::RT)");
        WAYS.put("a class of a function's rows", "|t::Rows[T].all()->project(~[ID: x|$x.id])->from(t::Map, t::RT)");
        WAYS.put("a link", "|t::Head.all()->filter(x|$x.of[T].id == 'a')->project(~[ID: x|$x.id])->from(t::Map, t::RT)");
        WAYS.put("a function that reads a class", "|t::classOf[T]()");
    }

    private static final String LOADED = "TRADE";
    private static final String LOOSE = "BOOK";

    private static String model(String function) {
        return """
                ###Lakehouse
                Ingest t::Feed Delta<CSV> writeMode=BatchMilestoned
                [ TRADE( ID: Varchar(12)[1] ) pk=[ ID ]; HEAD( ID: Varchar(12)[1] ) pk=[ ID ]; ]
                Ingest t::Views
                [ V( FUNCTION ) pk=[ ID ] writeMode=BatchMilestoned; ]
                Deployment t::Products { deploys: [ t::Desk ]; history: t::Lake; }
                Deployment t::Kept { deploys: [ t::Feed, t::Views ]; history: t::Lake; }
                ###DataProduct
                DataProduct t::Desk { accessPoints: [ Its [ it: LH(FUNCTION) ] ] }
                DataProduct t::Others { accessPoints: [ Its [ BOOK: LH(|#>{t::Store.BOOK}#->select(~[ID])),
                    TRADE: LH(|#>{t::Store.TRADE}#->select(~[ID])) ] ] }
                """.replace("FUNCTION", function) + """
                ###Relational
                Database t::Store ( include Ingest t::Feed Table BOOK(ID VARCHAR(12) PRIMARY KEY)\
                """ + each(" View [T]_SEEN(ID: [T].ID PRIMARY KEY) Join Head[T](HEAD.ID = [T].ID)") + """
                 )
                ###Pure
                Class t::Head { id: String[1]; }
                """ + each("""
                Class t::Of[T] { id: String[1]; }
                Class t::Rows[T] { id: String[1]; }
                Association t::Head[T] { of[T]: t::Of[T][0..1]; heads[T]: t::Head[0..1]; }
                function t::rowsOf[T](): meta::pure::metamodel::relation::Relation<(ID: String[1])>[1]
                { #>{t::Store.[T]}#->select(~[ID]) }
                function t::classOf[T](): meta::pure::metamodel::relation::Relation<(ID: String[1])>[1]
                { t::Of[T].all()->project(~[ID: x|$x.id])->from(t::Map, t::RT) }
                """) + """
                ###Mapping
                Mapping t::Map
                (
                  *t::Head: Relational { ~mainTable [t::Store]HEAD id: [t::Store]HEAD.ID }
                """ + each("""
                  *t::Of[T]: Relational { ~mainTable [t::Store][T] id: [t::Store][T].ID }
                  *t::Rows[T]: Relation { ~func t::rowsOf[T]():Relation<Any>[1] id: ID }
                  t::Head[T]: Relational { AssociationMapping ( of[T]: [t::Store]@Head[T], heads[T]: [t::Store]@Head[T] ) }
                """) + """
                )
                ###Runtime
                Runtime t::RT { mappings: [ t::Map ]; connections: [ t::Store: [ c: t::Lake ] ]; }
                ###Connection
                RelationalDatabaseConnection t::Lake
                { store: t::Store; type: DuckDB; specification: DuckDB { path: 'lake.duckdb'; }; auth: Test; }
                """;
    }

    private static String each(String text) {
        return text.replace("[T]", LOADED) + text.replace("[T]", LOOSE);
    }

    /** What is asked of a data product and of a view, by the words it is told in. */
    private static Map<String, Executable> asked(ModelContext ctx) {
        Map<String, Executable> asked = new LinkedHashMap<>();
        asked.put("the data product read", () -> Compiler.query(ctx, "|#P{t::Desk.it}#").plan("t::Products").sql());
        asked.put("the data product deployed", () -> AccessPointPlanner.deploy(ctx, "t::Products"));
        asked.put("the view read", () -> Compiler.query(ctx, "|#I{t::Views.V}#->latest()").plan("t::Kept").sql());
        asked.put("the view refreshed", () -> HistoryPlanner.refresh(ctx, "t::Kept", "t::Views", Set.of()));
        return asked;
    }

    @Test
    void aTableThatNoIngestMakesIsRefusedHoweverItIsReached() {
        for (Map.Entry<String, String> way : WAYS.entrySet()) {
            ModelContext ctx = Compiler.compileModel(model(way.getValue().replace("[T]", LOOSE)));
            assertEquals(List.of("the deployment t::Products's data product t::Desk reads the table BOOK of t::Store, which no"
                    + " ingest makes"), DeploymentPlanner.validate(ctx, "t::Products"), way.getKey());
            asked(ctx).forEach((what, ask) -> {
                String said = String.valueOf(assertThrows(RuntimeException.class, ask, way.getKey() + ": " + what)
                        .getMessage());
                assertTrue(said.replace("'", "").contains("the table BOOK of t::Store, which no ingest makes"),
                        way.getKey() + ": " + what + ": " + said);
            });
        }
    }

    /** And it is the table that is refused, never the way: a deployment that names the data product alone loads what the
     *  same functions read of an ingest. */
    @Test
    void aTableThatAnIngestMakesIsReadHoweverItIsReached() throws Throwable {
        for (Map.Entry<String, String> way : WAYS.entrySet()) {
            ModelContext ctx = Compiler.compileModel(model(way.getValue().replace("[T]", LOADED)));
            assertEquals(List.of(), DeploymentPlanner.validate(ctx, "t::Products"), way.getKey());
            for (Map.Entry<String, Executable> ask : asked(ctx).entrySet()) {
                try {
                    ask.getValue().execute();
                } catch (RuntimeException e) {
                    throw new AssertionError(way.getKey() + ": " + ask.getKey(), e);
                }
            }
        }
    }
}
