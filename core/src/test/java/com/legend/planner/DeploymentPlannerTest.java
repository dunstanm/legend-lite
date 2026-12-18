// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A DEPLOYMENT, CHECKED (docs/DEPLOYMENT_DESIGN_2026_11_14.md §8 and §9, step 1 and step 5; its grammar and JSON:
 * {@code parser.LakehouseDeploymentTest}): its checks, each refused by name, and what a live target keeps of each
 * dataset. The live target is a tab's own DuckDB, landing from the world simulated in it; a server whose tables a plan
 * makes at its start is phase 4 of docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md, and its tests come with it.
 */
class DeploymentPlannerTest {

    private static final String STORES = """
            ###Relational
            Database t::Topics
            (
                Table "tp.trades.v1" (ID VARCHAR(20) PRIMARY KEY, AT TIMESTAMP, PX DOUBLE, DAY DATE)
                Table "tp.quotes.v1" (SYM VARCHAR(8) PRIMARY KEY, BID DOUBLE)
                Table "tp.books.v1" (BOOK VARCHAR(8) PRIMARY KEY, OWNER VARCHAR(20), OP VARCHAR(1))
                Table "tp.news.v1" (STORY VARCHAR(20) PRIMARY KEY, TEXT VARCHAR(200))
            )
            Database t::Ref
            (
                Table SECURITY (SYM VARCHAR(8) PRIMARY KEY, NAME VARCHAR(80))
            )

            ###Lakehouse
            Ingest t::Feed Delta<JSON>
            [
              TRADES( |#>{t::Topics."tp.trades.v1"}# ) pk=[ ID ] writeMode=AppendOnly;
              QUOTES( |#>{t::Topics."tp.quotes.v1"}# ) pk=[ SYM ] writeMode=BatchMilestoned;
            ]
            Ingest t::Books Delta<JSON> deleteIndicator=DeleteIndicator(deleteField='OP', deleteValues=['D', 'X'])
            [
              BOOKS( |#>{t::Topics."tp.books.v1"}# ) pk=[ BOOK ] writeMode=BatchMilestoned;
            ]
            Ingest t::News Delta<JSON>
            [
              NEWS( |#>{t::Topics."tp.news.v1"}# ) pk=[ STORY ] writeMode=AppendOnly;
            ]
            Ingest t::RefLoad Snapshot writeMode=BatchMilestoned schedule=Daily('06:00', 'America/New_York')
            [
              SECURITY( |#>{t::Ref.SECURITY}# ) pk=[ SYM ];
            ]

            ###Relational
            Database t::DB
            (
              include Ingest t::Feed
              include Ingest t::Books
              include Ingest t::News
            )

            ###Connection
            RelationalDatabaseConnection t::InTab
            {
              store: t::DB;
              type: DuckDB;
              specification: DuckDB { };
              auth: Test;
            }
            RelationalDatabaseConnection t::Brokers
            {
              store: t::Topics;
              type: Kafka;
              specification: Kafka { bootstrapServers: '127.0.0.1:19092'; };
              auth: Test;
            }
            RelationalDatabaseConnection t::World
            {
              store: t::Topics;
              type: Simulated;
              specification: Simulated { world: 'market'; };
              auth: Test;
            }
            """;


    private static final String DEPLOYMENT = """
            ###Lakehouse
            Deployment t::InTabDeployment
            {
              deploys: [ t::Feed, t::News ];
              sources: [ t::World: [ t::Topics ] ];
              live: t::InTab keep [ appended: LastRows(500), milestoned: current, NEWS: LastRows(40) ];
            }
            """;

    @Test
    void aTabKeepsWhatItsDeploymentSays() {
        com.legend.compiler.element.ModelContext ctx = Compiler.compileModel(STORES + DEPLOYMENT);
        assertEquals(List.of(), DeploymentPlanner.validate(ctx, "t::InTabDeployment"));
        com.legend.model.IngestDefinition feed = ctx.findIngest("t::Feed").orElseThrow();
        // an appended dataset its scope's rule, a named one its own, a milestoned one its current version (no rows)
        assertEquals(500L, DeploymentPlanner.keptRows(ctx, "t::InTabDeployment", feed, "TRADES"));
        assertEquals(40L, DeploymentPlanner.keptRows(ctx, "t::InTabDeployment",
                ctx.findIngest("t::News").orElseThrow(), "NEWS"));
        assertEquals(null, DeploymentPlanner.keptRows(ctx, "t::InTabDeployment", feed, "QUOTES"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> DeploymentPlanner.keptRows(ctx,
                "t::InTabDeployment", ctx.findIngest("t::Books").orElseThrow(), "BOOKS")).getMessage()
                .contains("lands no dataset BOOKS of t::Books"));
    }

    /** A data product over the stores: its model group's mapping maps classes onto QUOTES and NEWS; its access point
     *  reads TRADES. Deployed, it lands exactly those three datasets -- upstream's dependencyDatasets. */
    private static final String PRODUCT = """
            ###Pure
            Class t::Quote { sym: String[1]; }
            Class t::Story { id: String[1]; }

            ###Mapping
            Mapping t::M
            (
              t::Quote: Relational { ~mainTable [t::DB] QUOTES sym: [t::DB] QUOTES.SYM }
              t::Story: Relational { ~mainTable [t::DB] NEWS id: [t::DB] NEWS.STORY }
            )

            ###DataProduct
            DataProduct t::Product
            {
              accessPoints: [
                model ('The classes') Model { mapping: t::M; } [
                  tape: LH(|#>{t::DB.TRADES}#)
                ]
              ]
            }
            """;

    private static String deploysTheProduct() {
        return """
                ###Lakehouse
                Deployment t::InTabDeployment
                {
                  deploys: [ t::Product ];
                  sources: [ t::World: [ t::Topics ] ];
                  live: t::InTab keep [ appended: LastRows(500), milestoned: current ];
                }
                """;
    }

    @Test
    void aDeployedDataProductLandsTheDatasetsItReads() {
        com.legend.compiler.element.ModelContext ctx = Compiler.compileModel(STORES + PRODUCT + deploysTheProduct());
        assertEquals(List.of(), DeploymentPlanner.validate(ctx, "t::InTabDeployment"));
        // TRADES (its access point), QUOTES and NEWS (its mapping's main tables) are landed; BOOKS is not read
        assertEquals(500L, DeploymentPlanner.keptRows(ctx, "t::InTabDeployment",
                ctx.findIngest("t::Feed").orElseThrow(), "TRADES"));
        assertEquals(null, DeploymentPlanner.keptRows(ctx, "t::InTabDeployment",
                ctx.findIngest("t::Feed").orElseThrow(), "QUOTES"));
        assertEquals(500L, DeploymentPlanner.keptRows(ctx, "t::InTabDeployment",
                ctx.findIngest("t::News").orElseThrow(), "NEWS"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> DeploymentPlanner.keptRows(ctx,
                "t::InTabDeployment", ctx.findIngest("t::Books").orElseThrow(), "BOOKS")).getMessage()
                .contains("lands no dataset BOOKS of t::Books"));
        // a table the product reads that no ingest makes is named: nothing would land it
        List<String> found = DeploymentPlanner.validate(Compiler.compileModel(STORES + PRODUCT.replace(
                "LH(|#>{t::DB.TRADES}#)", "LH(|#>{t::Ref.SECURITY}#)") + deploysTheProduct()), "t::InTabDeployment");
        assertTrue(found.stream().anyMatch(p -> p.contains("data product t::Product reads the table SECURITY of t::Ref,"
                + " which no ingest makes")), found.toString());
        // wherever the read is written: in a column's lambda, and in a function of the model the access point calls
        for (String func : List.of("LH(|#>{t::DB.TRADES}#->extend(~n: r|#>{t::Ref.SECURITY}#->size()))",
                "LH(|t::securities())")) {
            List<String> named = DeploymentPlanner.validate(Compiler.compileModel(STORES + SECURITIES + PRODUCT.replace(
                    "LH(|#>{t::DB.TRADES}#)", func) + deploysTheProduct()), "t::InTabDeployment");
            assertTrue(named.stream().anyMatch(p -> p.contains("data product t::Product reads the table SECURITY of"
                    + " t::Ref, which no ingest makes")), func + " -> " + named);
        }
    }

    /** A function of the model that reads a table no ingest makes: an access point that calls it reads that table. */
    private static final String SECURITIES = """
            ###Pure
            function t::securities(): meta::pure::metamodel::relation::Relation<Any>[1]
            {
              #>{t::Ref.SECURITY}#
            }
            """;

    private static List<String> problems(String deployment) {
        return DeploymentPlanner.validate(Compiler.compileModel(STORES + deployment), "t::InTabDeployment");
    }

    private static void refused(String body, String message) {
        String deployment = "###Lakehouse\nDeployment t::InTabDeployment\n{\n" + body + "\n}\n";
        List<String> found = problems(deployment);
        assertTrue(found.stream().anyMatch(p -> p.contains(message)), body + " -> " + found);
        com.legend.compiler.element.ModelContext ctx = Compiler.compileModel(STORES + deployment);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> DeploymentPlanner.keptRows(ctx,
                "t::InTabDeployment", ctx.findIngest("t::Feed").orElseThrow(), "TRADES"));
        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    /** A source is read by its specification and a target by its type: a connection written with one kind's type and
     *  another's specification is named, as a runtime's is (database.Databases). */
    @Test
    void aSourceOrATargetOfTwoKindsIsNamed() {
        List<String> source = DeploymentPlanner.validate(Compiler.compileModel(
                STORES.replace("type: Simulated;", "type: DuckDB;") + DEPLOYMENT), "t::InTabDeployment");
        assertTrue(source.stream().anyMatch(p -> p.contains("'s source: ") && p.contains("connection 't::World' is"
                + " declared 'type: DuckDB' with a Simulated specification")), source.toString());
        List<String> target = DeploymentPlanner.validate(Compiler.compileModel(
                STORES.replace("specification: DuckDB { };", "specification: Simulated { world: 'market'; };")
                        + DEPLOYMENT), "t::InTabDeployment");
        assertTrue(target.stream().anyMatch(p -> p.contains("'s live target: ") && p.contains("connection 't::InTab' is"
                + " declared 'type: DuckDB' with a Simulated specification")), target.toString());
    }

    @Test
    void eachCheckIsRefusedByName() {
        String sources = "sources: [ t::World: [ t::Topics ] ];";
        String keep = "live: t::InTab keep [ appended: LastRows(500), milestoned: current ];";
        refused("deploys: [ t::Feed, t::DB ]; " + sources + keep, "deploys t::DB, which is no Ingest or DataProduct");
        // a tab's own DuckDB lands from the world simulated in it: its sources Simulated, never a cluster's brokers
        refused("deploys: [ t::Feed ]; " + keep,
                "bind to no Simulated connection: a tab lands from the world simulated in it");
        refused("deploys: [ t::Feed ]; sources: [ t::Brokers: [ t::Topics ] ]; " + keep,
                "bind to no Simulated connection: a tab lands from the world simulated in it");
        refused("deploys: [ t::Feed ]; sources: [ t::World: [ t::Topics ], t::World: [ t::Topics ] ]; " + keep,
                "2 Simulated connections");
        refused("deploys: [ t::Feed ]; sources: [ t::Nope: [ t::Topics ] ]; " + keep,
                "source t::Nope is no connection");
        refused("deploys: [ t::Feed ]; sources: [ t::World: [ t::Nowhere ] ]; " + keep,
                "feeds t::Nowhere, which is no Database or Ingest");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ milestoned: current ];",
                "TRADES keeps nothing on the live target");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ appended: all ];",
                "QUOTES keeps nothing on the live target");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ appended: all, QUOTES: LastRows(9) ];",
                "QUOTES is milestoned and keeps LastRows(9)");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ appended: all, TRADES: current,"
                + " milestoned: current ];", "TRADES is appended and keeps current");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ appended: all, milestoned: versions ];",
                "every version is the history tier's");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ appended: Last('PT8H'),"
                + " milestoned: current ];", "a span of time is not kept on a live target yet");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ appended: current, milestoned: current ];",
                "keeps appended datasets by a rule of the other write mode");
        refused("deploys: [ t::Feed ]; " + sources + " live: t::InTab keep [ appended: all, milestoned: current,"
                + " ELSEWHERE: all ];", "keeps ELSEWHERE, which is no dataset of an ingest it deploys");
        refused("deploys: [ t::Feed ]; " + sources + " " + keep + " history: t::InTab keep [ appended: all ];",
                "lands a history tier");
        // a live target is a database lite runs a host's loads on: a topic store's brokers are none
        refused("deploys: [ t::Feed ]; " + sources + " live: t::Brokers keep [ appended: all, milestoned: current ];",
                "live target t::Brokers is a Kafka connection");
        refused("deploys: [ t::Feed, t::RefLoad ]; sources: [ t::World: [ t::Topics, t::Ref ] ]; " + keep,
                "lands by Snapshot on a schedule, which a live target does not land yet");
        assertThrows(IllegalArgumentException.class, () -> DeploymentPlanner.validate(Compiler.compileModel(STORES),
                "t::Missing"));
    }
}
