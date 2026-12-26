// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A class over an ingest's datasets asked with its dates (register: lakehouse-dated-classes): how a processing date's
 *  batch is looked up, and what is refused by name. What each answers is {@code exec.HistoryDates}'s. */
class DatedClassTest {

    private static final String TEXT = """
            ###Lakehouse
            Ingest t::Feed Snapshot<CSV(parseHeader=true, quoteCharacter='"')> writeMode=BatchMilestoned
            [ POSITION( ID: Varchar(8)[1], QTY: Int ) pk=[ ID ]; TRADE( ID: Varchar(8)[1], POS: Varchar(8), BOOKED: Timestamp ) pk=[ ID ]; ]
            Ingest t::Views [ OPEN( |#I{t::Feed.POSITION}#->latest()->select(~[ID, QTY]) ) pk=[ ID ] writeMode=BatchMilestoned; ]
            Deployment t::OnDuckDb { deploys: [ t::Feed, t::Views ]; history: t::Duck keep [ milestoned: versions ]; }
            Deployment t::OnBigQuery { deploys: [ t::Feed ]; history: t::Big keep [ milestoned: versions ]; }
            Deployment t::Live { deploys: [ t::Feed ]; sources: [ t::World: [ t::Feed ] ]; live: t::Tab keep [ milestoned: current ]; }

            ###Relational
            Database t::DB ( include Ingest t::Feed Join TradePosition(TRADE.POS = POSITION.ID) )

            ###Connection
            RelationalDatabaseConnection t::Duck { store: t::DB; type: DuckDB; specification: DuckDB { path: '/t.duckdb'; }; auth: Test; }
            RelationalDatabaseConnection t::Tab { store: t::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            RelationalDatabaseConnection t::World { store: t::Feed; type: Simulated; specification: Simulated { world: 'market'; }; auth: Test; }
            RelationalDatabaseConnection t::Big
            { store: t::DB; type: BigQuery; specification: BigQuery { projectId: 'p'; defaultDataset: 'd'; };
              auth: GCPApplicationDefaultCredentials; }

            ###Pure
            Class <<temporal.processingtemporal>> t::Position { id: String[1]; qty: Integer[0..1]; }
            Class <<temporal.processingtemporal>> t::AtABatch { id: String[1]; }
            Class <<temporal.processingtemporal>> t::OfAView { id: String[0..1]; }
            Class <<temporal.businesstemporal>> t::True { id: String[1]; }
            Class <<temporal.bitemporal>> t::Both { id: String[1]; }
            Class t::Undated { id: String[1]; }
            Class t::Trade { id: String[1]; booked: DateTime[1]; }
            Association t::TradePosition { position: t::Position[0..1]; trades: t::Trade[*]; }
            Association t::TradeTrue { fact: t::True[0..1]; its: t::Trade[*]; }
            function t::open(): meta::pure::metamodel::relation::Relation<Any>[1] { #I{t::Views.OPEN}# }
            function t::first(): meta::pure::metamodel::relation::Relation<Any>[1]
            { #I{t::Feed.POSITION}#->forVectorJSON('{"t__Feed": {"batchId": 1}}') }

            ###Mapping
            Mapping t::M
            (
              t::Position: Relational { ~mainTable [t::DB]POSITION id: [t::DB]POSITION.ID, qty: [t::DB]POSITION.QTY }
              *t::AtABatch: Relation { ~func t::first():Relation<Any>[1] id: ID }
              *t::OfAView: Relation { ~func t::open():Relation<Any>[1] id: ID }
              t::True: Relational { ~mainTable [t::DB]POSITION id: [t::DB]POSITION.ID }
              t::Both: Relational { ~mainTable [t::DB]POSITION id: [t::DB]POSITION.ID }
              t::Undated: Relational { ~mainTable [t::DB]POSITION id: [t::DB]POSITION.ID }
              t::Trade: Relational { ~mainTable [t::DB]TRADE id: [t::DB]TRADE.ID, booked: [t::DB]TRADE.BOOKED }
              t::TradePosition: Relational { AssociationMapping ( position: [t::DB]@TradePosition, trades: [t::DB]@TradePosition ) }
              t::TradeTrue: Relational { AssociationMapping ( fact: [t::DB]@TradePosition, its: [t::DB]@TradePosition ) }
            )

            ###Runtime
            Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ c: t::Duck ] ]; }
            """;

    private static final ModelContext MODEL = Compiler.compileModel(TEXT);

    private static String planned(String query, String where) {
        return Compiler.query(MODEL, "|" + query + "->from(t::M, t::RT)").plan(where).sql();
    }

    private static void refused(String query, String where, String why) {
        String said = String.valueOf(assertThrows(RuntimeException.class, () -> planned(query, where), query)
                .getMessage());
        assertTrue(said.contains(why), query + ": " + said);
    }

    private static final String ID = "->project(~[id: x|$x.id])";

    /** Snowflake passes over the files of a table that a batch leaves out where the lookup is a value by itself, and
     *  reads every one where something is worked out around it. */
    @Test
    void theBatchIsLookedUpOnceAndStandsByItself() {
        String sql = planned("t::Position.all(%2026-12-01)" + ID, "t::OnDuckDb");
        assertEquals(1, sql.split("FROM batch_metadata", -1).length - 1, sql);
        assertTrue(sql.contains("LAKE_IN_ID <= (SELECT * FROM __let0") && sql.contains("LAKE_OUT_ID >= (SELECT * FROM __let0"),
                sql);
        String latest = planned("t::Position.all(%latest)" + ID, "t::OnDuckDb");
        assertFalse(latest.contains("batch_metadata"), latest);
        assertTrue(latest.contains("LAKE_OUT_ID = 999999999"), latest);
        for (String every : new String[]{"t::Undated.all()", "t::Position.allVersions()"}) {
            assertFalse(planned(every + ID, "t::OnDuckDb").contains("WHERE"), every);
            assertFalse(planned(every + ID, "t::Live").contains("WHERE"), every);
        }
    }

    /** A function's own join is of the rows its class is mapped to, whatever is made of them after it: each dataset is
     *  read at the date, once. */
    @Test
    void aFunctionsJoinIsReadAtTheDate() {
        String join = "#I{t::Feed.POSITION}#->select(~[ID, QTY])->join(#I{t::Feed.TRADE}#->latest()->select(~[POS]),"
                + " JoinKind.INNER, {a, b|$a.ID == $b.POS})";
        for (String after : new String[]{"", "->extend(~N: r|$r.QTY->toOne() + 1)", "->rename(~QTY, ~N)", "->sort(~ID->ascending())",
                "->limit(3)", "->extend(over(~ID), ~N: {p, w, r|$p->rowNumber($r)})"}) {
            ModelContext model = Compiler.compileModel(TEXT.replace("#I{t::Views.OPEN}# }", join + after + " }"));
            for (String date : new String[]{"%2026-12-01", "%latest", "%2026-12-01, %2026-12-02"}) {
                String sql = Compiler.query(model, "|t::OfAView.all(" + date + ")" + ID + "->from(t::M, t::RT)").plan(
                        "t::OnDuckDb").sql();
                assertTrue(sql.split("LAKE_OUT_ID (>=|=) ", -1).length > 2, after + ", " + date + ": " + sql);
            }
        }
    }

    /** What a table's columns hold is what it declares, whatever they are called. */
    @Test
    void aTableOfTimesKeepsThemUnderTheBatchesNames() {
        ModelContext model = Compiler.compileModel("""
                ###Relational
                Database t::DB ( Table OWN ( milestoning( processing(PROCESSING_IN = LAKE_IN_ID, PROCESSING_OUT = LAKE_OUT_ID) )
                  ID VARCHAR(8) PRIMARY KEY, LAKE_IN_ID TIMESTAMP, LAKE_OUT_ID TIMESTAMP ) )
                ###Connection
                RelationalDatabaseConnection t::C { store: t::DB; type: DuckDB; specification: DuckDB { path: '/t.duckdb'; }; auth: Test; }
                ###Pure
                Class <<temporal.processingtemporal>> t::Own { id: String[1]; }
                ###Mapping
                Mapping t::M ( t::Own: Relational { ~mainTable [t::DB]OWN id: [t::DB]OWN.ID } )
                ###Runtime
                Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ c: t::C ] ]; }
                """);
        for (String asked : new String[]{"t::Own.all(%2026-12-01)->project(~[i: x|$x.milestoning.in])",
                "t::Own.allVersions()->project(~[i: x|$x.processingDate])"}) {
            String sql = Compiler.query(model, "|" + asked + "->from(t::M, t::RT)").plan("t::RT").sql();
            assertTrue(sql.contains("LAKE_IN_ID AS i"), sql);
        }
    }

    /** Along a link as at the class itself, {@code %latest} of a table that does not say what it writes for no end is
     *  refused, whichever of the two dates it is and whatever the other. */
    @Test
    void latestOfATableThatDeclaresNoEndIsRefused() {
        ModelContext model = Compiler.compileModel("""
                ###Relational
                Database t::DB ( Table OWN ( milestoning( processing(PROCESSING_IN = I, PROCESSING_OUT = O), business(BUS_FROM = F, BUS_THRU = T) )
                  ID VARCHAR(8) PRIMARY KEY, I TIMESTAMP, O TIMESTAMP, F TIMESTAMP, T TIMESTAMP )
                  Table TRADE ( ID VARCHAR(8) PRIMARY KEY, OWN VARCHAR(8), DAY DATE ) Join Its(TRADE.OWN = OWN.ID) )
                ###Connection
                RelationalDatabaseConnection t::C { store: t::DB; type: DuckDB; specification: DuckDB { path: '/t.duckdb'; }; auth: Test; }
                ###Pure
                Class <<temporal.bitemporal>> t::Own { id: String[1]; }
                Class t::Trade { id: String[1]; day: StrictDate[1]; }
                Association t::Its { own: t::Own[0..1]; trades: t::Trade[*]; }
                ###Mapping
                Mapping t::M ( t::Own: Relational { ~mainTable [t::DB]OWN id: [t::DB]OWN.ID }
                  t::Trade: Relational { ~mainTable [t::DB]TRADE id: [t::DB]TRADE.ID, day: [t::DB]TRADE.DAY }
                  t::Its: Relational { AssociationMapping ( own: [t::DB]@Its, trades: [t::DB]@Its ) } )
                ###Runtime
                Runtime t::RT { mappings: [ t::M ]; connections: [ t::DB: [ c: t::C ] ]; }
                """);
        for (String asked : new String[]{"t::Trade.all()->project(~[i: x|$x.own(%latest, $x.day).id])",
                "t::Trade.all()->project(~[i: x|$x.own($x.day, %latest).id])", "t::Own.all(%latest, %2026-12-01)" + ID}) {
            String said = String.valueOf(assertThrows(RuntimeException.class, () -> Compiler.query(model, "|" + asked
                    + "->from(t::M, t::RT)").plan("t::RT"), asked).getMessage());
            assertTrue(said.contains("requires table 'OWN' to specify a milestoning 'INFINITY_DATE'"), asked + ": " + said);
        }
    }

    @Test
    void aViewIsReadAtItsOwnIngestsBatch() {
        String sql = planned("t::OfAView.all(%2026-12-01)" + ID, "t::OnDuckDb");
        assertTrue(sql.contains("= 't::Views'") && sql.contains("LAKE_IN_ID <= "), sql);
        refused("t::OfAView.all(%2026-12-01)->project(~[id: x|$x.milestoning.in])", "t::OnDuckDb", "'in' of ");
    }

    @Test
    void aBusinessDateIsRefused() {
        String why = "is asked with a business date, and the dataset POSITION of t::DB keeps none";
        refused("t::True.all(%2026-12-01)" + ID, "t::OnDuckDb", why);
        refused("t::True.all(%latest)" + ID, "t::OnDuckDb", why);
        refused("t::True.all(%2026-12-01, %2026-12-02)" + ID, "t::OnDuckDb", why);
        refused("t::Both.all(%2026-12-01, %2026-12-02)" + ID, "t::OnDuckDb", why);
        refused("t::Trade.all()->project(~[id: x|$x.fact(%2026-12-01).id])", "t::OnDuckDb", why);
        refused("t::Trade.all()->project(~[id: x|$x.fact($x.booked).id])", "t::OnDuckDb", "keeps none");
    }

    @Test
    void aDateOfEachRowsOwnIsRefused() {
        String why = "a processing date that is each row's own is not read yet from the dataset POSITION of t::DB";
        refused("t::Trade.all()->project(~[id: x|$x.position($x.booked).id])", "t::OnDuckDb", why);
        refused("t::Trade.all()->filter(x|$x.position($x.booked).qty > 1)->project(~[id: x|$x.id])", "t::OnDuckDb", why);
        refused("t::Trade.all()->project(~[id: x|$x.position($x.booked->adjust(1, DurationUnit.DAYS)).id])", "t::OnDuckDb", why);
    }

    @Test
    void theTimesARowWasKnownAreRefused() {
        refused("t::Position.all(%2026-12-01)->project(~[id: x|$x.milestoning.in])", "t::OnDuckDb", "'in' of ");
        refused("t::Position.allVersions()->project(~[id: x|$x.milestoning.out])", "t::OnDuckDb", "'out' of ");
        refused("t::Position.allVersions()->project(~[id: x|$x.processingDate])", "t::OnDuckDb", "'processingDate' of ");
        refused("t::Trade.all()->project(~[id: x|$x.position(%latest).milestoning.in])", "t::OnDuckDb", "'in' of ");
        assertTrue(planned("t::Position.all(%2026-12-01)->project(~[id: x|$x.processingDate])", "t::OnDuckDb").contains(
                "2026-12-01"), "the date asked is the object's");
    }

    @Test
    void whatIsNotReadAtADateIsRefused() {
        refused("t::Position.all(%2026-12)" + ID, "t::OnDuckDb", "names no day");
        refused("t::Position.all(%2026-12-01, %latest)" + ID, "t::OnDuckDb", "%latest");
        refused("t::AtABatch.all(%2026-12-01)" + ID, "t::OnDuckDb", "reads the dataset POSITION of t::Feed as of a batch");
    }

    /** Only a history target holds a dataset's batches; and nothing of it is tried on BigQuery. */
    @Test
    void onlyAHistoryTargetAnswers() {
        for (String date : new String[]{"%2026-12-01", "%latest"}) {
            String asked = "t::Position.all(" + date + ")" + ID;
            refused(asked, "t::Live", "which keeps the current rows alone");
            refused(asked, "t::RT", "'t::RT' is no deployment");
            refused(asked, "t::OnBigQuery", "which lite does not do on BigQuery yet");
        }
    }
}
