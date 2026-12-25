// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** What a load, a refresh and a deploy go on to: the marked ingests, in their order, from the model alone. What a run of
 *  them does is each runner's (engine-client/test/fixtures/deployment-cases.json). */
class AutoTriggerTest {

    /** An ingest of a view for each of {@code reads}, a dataset or a view of another ingest. */
    private static String views(String name, String mark, String... reads) {
        StringBuilder out = new StringBuilder("Ingest t::" + name + " " + mark + "\n[\n");
        for (int i = 0; i < reads.length; i++) {
            String read = reads[i].startsWith("#") ? reads[i] : "#I{t::" + reads[i] + "}#";
            out.append("  V").append(i).append("( |").append(read).append("->select(~[ID, N])->filter(r|$r.N > 0) )")
                    .append(" pk=[ ID ] writeMode=BatchMilestoned;\n");
        }
        return out.append("]\n").toString();
    }

    private static ModelContext model(String deploys, String... ingests) {
        return Compiler.compileModel("""
                ###Lakehouse
                Ingest t::Feed Delta<CSV> writeMode=AppendOnly
                [ D( ID: BigInt[1], N: BigInt ); ]
                Ingest t::Other Delta<CSV> writeMode=AppendOnly
                [ D( ID: BigInt[1], N: BigInt ); ]
                %s
                Deployment t::On { deploys: [ t::Feed, t::Other, %s ]; history: t::History; }

                ###DataProduct
                DataProduct t::Desk
                {
                  title: 'Desk'
                  accessPoints: [ all ('All') [ first ('The first') : LH(|#I{t::First.V0}#) ] ]
                }

                ###Relational
                Database t::Lake ( include Ingest t::Feed )
                Database t::DB ( )

                ###Connection
                RelationalDatabaseConnection t::History
                { store: t::DB; type: DuckDB; specification: DuckDB { path: '/tmp/x.duckdb'; }; auth: Test; }
                """.formatted(String.join("", ingests), deploys));
    }

    private static final String MARKED = "autoTrigger=true";

    /** Named out of their order, so that what orders them is what they read. */
    private static final ModelContext CHAIN = model("t::Fourth, t::Third, t::Second, t::First, t::Beside, t::Both, t::Off,"
            + " t::Apart",
            views("First", MARKED, "Feed.D"),
            views("Second", MARKED, "First.V0", "Feed.D"),
            views("Third", "", "Second.V0"),
            views("Fourth", MARKED, "Third.V0"),
            """
            Ingest t::Both Delta<CSV> writeMode=AppendOnly autoTrigger=true
            [
              D( ID: BigInt[1], N: BigInt );
              V0( |#I{t::Both.D}#->select(~[ID, N])->filter(r|$r.N > 0) ) pk=[ ID ] writeMode=BatchMilestoned;
              V1( |#I{t::Both.V0}#->select(~[ID, N]) ) pk=[ ID ] writeMode=BatchMilestoned;
            ]
            """,
            views("Beside", MARKED, "Both.D"),
            views("Off", "autoTrigger=false", "Feed.D"),
            views("Apart", MARKED, "Other.D"),
            views("Undeployed", MARKED, "Feed.D"));

    private static DeploymentCommand load(String ingest) {
        return new DeploymentCommand.Load("t::" + ingest, Map.of(), Set.of(), null);
    }

    private static DeploymentCommand refresh(String ingest) {
        return new DeploymentCommand.Refresh("t::" + ingest, Set.of());
    }

    /** What follows {@code command}, each as its name and what it is after. */
    private static List<String> next(ModelContext ctx, DeploymentCommand command) {
        DeploymentCommand.Next next = DeploymentCommand.next(ctx, "t::On", command);
        assertNull(next.refused());
        return next.commands().stream().map(f -> {
            assertEquals(new DeploymentCommand.Refresh(f.name(), Set.of()), f.command());
            return f.name().substring(3) + " " + f.after().stream().map(a -> a.substring(3)).toList();
        }).toList();
    }

    @Test
    void aLoadGoesOnToTheMarkedIngestsWhoseViewsReadIt() {
        // the fourth through a view of the third, which is not marked: refreshed by hand, and so passed over
        assertEquals(List.of("Fourth []", "First []", "Second [First]"), next(CHAIN, load("Feed")));
        assertEquals(List.of("Apart []"), next(CHAIN, load("Other")));
        // views beside the files their ingest is fed: what reads the files alone is refreshed after them, being behind
        // once their ingest has another batch, but does not wait for them
        assertEquals(List.of("Both []", "Beside []"), next(CHAIN, load("Both")));
        assertEquals(List.of(), next(CHAIN, new DeploymentCommand.Deploy()));
    }

    @Test
    void aRefreshGoesOnToWhatReadsItsViewsAndIsNotRepeated() {
        assertEquals(List.of("Fourth []", "Second []"), next(CHAIN, refresh("First")));
        assertEquals(List.of("Fourth []"), next(CHAIN, refresh("Second")));
        assertEquals(List.of("Fourth []"), next(CHAIN, refresh("Third")));
        assertEquals(List.of(), next(CHAIN, refresh("Fourth")));
        assertEquals(List.of("Beside []"), next(CHAIN, refresh("Both")));
    }

    /** Ingests whose views read each other's have no order, though no view reads itself: named, those alone. */
    @Test
    void markedIngestsThatReadEachOtherAreRefusedByName() {
        String[] ingests = {views("Ahead", MARKED, "Feed.D"), views("Left", MARKED, "Ahead.V0", "Right.V0"),
            views("Right", MARKED, "Left.V0"), views("Behind", MARKED, "Right.V0"), views("Aside", MARKED, "Feed.D")};
        String deploys = "t::Ahead, t::Left, t::Right, t::Behind, t::Aside";
        ModelContext loop = model(deploys, ingests);
        for (DeploymentCommand reaches : List.of(load("Feed"), refresh("Ahead"), refresh("Left"), refresh("Right"))) {
            DeploymentCommand.Next next = DeploymentCommand.next(loop, "t::On", reaches);
            assertEquals(List.of(), next.commands());
            assertEquals("the ingests t::Left and t::Right are marked autoTrigger=true and read each other, so each one's"
                    + " refresh puts another behind: nothing that follows is refreshed. Take the mark off one of them,"
                    + " and refresh that one by hand", Objects.requireNonNull(next.refused()));
        }
        assertEquals(List.of(), next(loop, refresh("Behind")));
        assertEquals(List.of(), next(loop, load("Other")));

        // one of them not marked is refreshed by hand: the rest have an order
        ingests[2] = views("Right", "", "Left.V0");
        ModelContext open = model(deploys, ingests);
        assertEquals(List.of("Ahead []", "Behind []", "Aside []", "Left [Ahead]"), next(open, load("Feed")));
        assertEquals(List.of("Behind []"), next(open, refresh("Left")));
        // a refresh is repeated where one that follows puts it behind
        ModelContext again = model("t::One, t::Two, t::Hand", views("One", MARKED, "Feed.D", "Two.V0"),
                views("Two", MARKED, "Hand.V0"), views("Hand", "", "One.V0"));
        assertEquals(List.of("Two []", "One [Two]"), next(again, refresh("One")));
    }

    /** What a view reads is found wherever its function reads it: through a store, an access point and a function. */
    @Test
    void whatAViewReadsIsFoundWhereverItIsRead() {
        ModelContext ctx = model("t::First, t::Point, t::Called",
                views("First", MARKED, "#>{t::Lake.D}#"),
                views("Point", MARKED, "#P{t::Desk.first}#"),
                views("Called", MARKED, "#I{t::Other.D|metadata}#->extend(~[ID: r|$r.table_batch_id, N: r|1])"));
        assertEquals(List.of("First []", "Point [First]"), next(ctx, load("Feed")));
        assertEquals(List.of("Called []"), next(ctx, load("Other")));
    }
}
