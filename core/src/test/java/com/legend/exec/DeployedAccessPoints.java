// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.base.RunControl;
import com.legend.caller.SignIn;
import com.legend.compiler.element.ModelContext;
import com.legend.error.DataError;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.DataStores;
import com.legend.executionplan.ExecutionPlan;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.planner.AccessPointPlanner;
import com.legend.planner.DeploymentCommand;
import com.legend.planner.HistoryPlanner;
import com.legend.result.Output;
import com.legend.testbackend.Fixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A DEPLOYMENT'S ACCESS POINTS DEPLOYED AS VIEWS AND FUNCTIONS on its history target, each run as the server's command
 * runs one and then read as any tool reads a database, by a session that is none of lite's
 * (docs/designs/2026-12-23-access-points-as-views.md): the same cases on each database lite deploys them on.
 */
abstract class DeployedAccessPoints {

    @TempDir
    Path dir;

    private int files;

    abstract DatabaseType type();

    /** A new, empty database of the test's own. */
    abstract Db database() throws Exception;

    /** A database, which a connection's {@code body} in the model says; {@code own}: the package of the test's model,
     *  which no other test has where all are on one database; {@code group}: the schema its tables are in, or null for
     *  the database's own. */
    record Db(String body, String own, @com.legend.base.Nullable String group) {
    }

    /** What a deploy's environment holds. */
    Map<String, String> environment() throws IOException {
        return Map.of();
    }

    /** {@code query} answered on the deployment, as a server answers it. */
    void answer(Project p, String query, Output output) throws IOException {
        Execution.runOnProjectDatabases(Compiler.query(p.ctx, query), p.deployment(), output);
    }

    /** A session on {@code p}'s database, to change it by hand. */
    Sessions.Session session(Project p) {
        return PlanSessions.shared().openToChange(p.target);
    }

    /** {@code sql}'s rows, their cells joined by commas, read by a session of its own whose time zone is {@code zone}
     *  and which begins a week on a Sunday, where a session says such a thing. */
    abstract List<String> read(Project p, String zone, String sql);

    /** A read of the function {@code name} with {@code arguments} in their order, each written as its database writes a
     *  value. */
    String called(String name, String... arguments) {
        return name + "(" + String.join(", ", arguments) + ")";
    }

    /** The argument {@code value} given for the parameter {@code name}. */
    abstract String named(String name, String value);

    /** A Float, and no value where a text may be, as an argument. */
    String floating(String digits) {
        return digits;
    }

    String noText() {
        return "NULL";
    }

    /** {@code columns} of {@code from}, each a text, in the order of the first, read by the stranger: a session that has
     *  every one of {@link #strangers} as it says. */
    abstract List<String> readAsAStranger(Project p, String zone, List<String> columns, String from);

    /** What the stranger's session has set, each setting by its database's name for it with the value it is given:
     *  another than a session of lite's has, and than a session that sets nothing has. */
    abstract Map<String, String> strangers(String zone);

    /** Every setting a session of this database can have, by the database's own list of them, each with the group its
     *  database files it under ("" where it has none). */
    abstract Map<String, String> settings(Project p) throws Exception;

    /** The settings, and the groups of them, that change no answer of a text lite writes: each list of names under why. */
    abstract Map<String, List<String>> changeNoAnswer();

    /** The settings a view's text follows its reader in, each with what the register's row says of it. */
    Map<String, String> theReadersOwn() {
        return Map.of();
    }

    /** A reader's session is not lite's: whatever its database lets a session set, an account, a database or a user's
     *  profile may have set for it. So every setting the database itself lists is one the stranger has another way (and
     *  each view the stranger reads answers as lite does), one that changes no answer, or one the register says a view
     *  follows its reader in; a setting the database gains is on none of the three, and fails here until it is. */
    @Test
    void everySettingAReaderCanHaveIsAccountedFor() throws Exception {
        Map<String, String> all = settings(new Project(database(), FIRST));
        Set<String> noAnswer = new java.util.LinkedHashSet<>();
        changeNoAnswer().values().forEach(noAnswer::addAll);
        Set<String> stranger = strangers(UTC).keySet();
        Set<String> own = theReadersOwn().keySet();
        List<String> unsaid = new java.util.ArrayList<>();
        all.forEach((name, group) -> {
            int said = (stranger.contains(name) ? 1 : 0) + (own.contains(name) ? 1 : 0)
                    + (noAnswer.contains(name) || noAnswer.contains(group) ? 1 : 0);
            if (said != 1) {
                unsaid.add(name + (group.isEmpty() ? "" : " (" + group + ")") + (said == 0 ? "" : ", said more than once"));
            }
        });
        assertEquals(List.of(), unsaid, "a setting a reader's session can have: say that the stranger has it another way,"
                + " that it changes no answer of a text lite writes and why, or that a view follows its reader in it");
        Set<String> known = new java.util.LinkedHashSet<>(all.keySet());
        known.addAll(all.values());
        Set<String> named = new java.util.LinkedHashSet<>(noAnswer);
        named.addAll(stranger);
        named.addAll(own);
        assertEquals(Set.of(), difference(named, known), "a setting named here that the database does not list");
    }

    /** A reader's own text of the time {@code column} with every digit its database keeps. */
    String everyDigit(String column) {
        return column;
    }

    /** Whether a deploy that breaks leaves nothing. */
    boolean whole() {
        return true;
    }

    @AfterEach
    void letGo() {
        Sessions.releaseKeptFiles();
    }

    static final String UTC = "UTC";
    /** Two zones, one of which is always on another day than UTC. */
    static final List<String> ZONES = List.of("Pacific/Kiritimati", "Etc/GMT+12");

    // ---- a project whose data product is deployed on a database

    /** The access points of the first deploy: a view over each kind of column, a function whose parameter is named as
     *  a column of the table it filters, one of every type a parameter takes, one the model later drops, one that later
     *  takes a parameter, and one served by another engine. */
    static final String FIRST = """
            trades ('Every trade, as it is now'): LH(|#I{%1$s::Trades.TRADE}#->latest()
              ->select(~[ID, VENUE, QTY, DAY, PX, SEEN, OK])
              ->extend(~[TODAY: t|today(), MONDAY: t|$t.DAY->toOne()->firstDayOfWeek(),
                DAYTEXT: t|$t.DAY->toOne()->toString()])),
            at ('The trades of a venue since a day'): LH({VENUE: String[0..1], since: StrictDate[1]|
              #I{%1$s::Trades.TRADE}#->latest()->filter(t|($t.VENUE == $VENUE) && ($t.DAY >= $since))
                ->select(~[ID, VENUE, DAY])}),
            every ('A parameter of each type'): LH({n: Integer[1], f: Float[1], ok: Boolean[1], from: DateTime[1]|
              #I{%1$s::Trades.TRADE}#->latest()
                ->filter(t|($t.ID >= $n) && ($t.QTY > $f) && ($t.OK == $ok) && ($t.SEEN >= $from))
                ->extend(~[SHARE: t|$t.ID / $n])->select(~[ID, SHARE])}),
            old ('One the model drops'): LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID])),
            plain ('One that takes a parameter later'): LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID, VENUE])),
            ticking ('Served by another engine'): LH(Deephaven, |#I{%1$s::Trades.TRADE}#->latest()->select(~[ID]))
            """;

    /** The second deploy's: a view of other columns, a function of another parameter and filter, a view where a function
     *  was, a function where a view was, and one fewer. */
    static final String SECOND = """
            trades ('Every trade, as it is now'): LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID, QTY])),
            at ('The trades of a venue since a day, up to an id'): LH({VENUE: String[0..1], since: StrictDate[1],
              most: Integer[1]|#I{%1$s::Trades.TRADE}#->latest()
                ->filter(t|($t.VENUE == $VENUE) && ($t.DAY >= $since) && ($t.ID <= $most))->select(~[ID, VENUE, DAY])}),
            every ('No parameter any more'): LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID])),
            plain ('One that takes a parameter now'): LH(most: Integer[1]|
              #I{%1$s::Trades.TRADE}#->latest()->filter(t|$t.ID <= $most)->select(~[ID, VENUE])),
            ticking ('Served by another engine'): LH(Deephaven, |#I{%1$s::Trades.TRADE}#->latest()->select(~[ID]))
            """;

    static final String TRADES = """
            ID,VENUE,QTY,DAY,PX,SEEN,OK
            1,XLON,2.5,2026-12-24,1.5,2026-12-24 10:00:00,true
            2,XNYS,3.5,2026-12-23,2.25,2026-12-23 11:30:00,false
            3,,4.5,2026-12-20,3,2026-12-20 09:00:00,true
            """;

    /** A model whose data product has {@code points}, deployed on {@code database}, and what a deploy of it does. */
    final class Project {
        final ModelContext ctx;
        final Db database;
        final ExecutionPlan.Target target;

        Project(Db database, String points) {
            this(database, points, null);
        }

        /** {@code side}: the access points of a second data product the deployment deploys, or null for none. */
        Project(Db database, String points, @com.legend.base.Nullable String side) {
            ctx = Compiler.compileModel("""
                    ###Lakehouse
                    Ingest %1$s::Trades Snapshot<CSV(parseHeader=true, quoteCharacter='"')> writeMode=BatchMilestoned %2$s
                    [ TRADE( ID: BigInt[1], VENUE: Varchar(8), QTY: Double, DAY: StrictDate, PX: Decimal(18,4), SEEN: Timestamp,
                        OK: Boolean ) pk=[ ID ]; ]
                    Ingest %1$s::Ticks Snapshot<CSV(parseHeader=true, quoteCharacter='"')> writeMode=BatchMilestoned %2$s
                    [ TICK( TS: Timestamp[1], SYMBOL: Varchar(8)[1], DATA: Variant ) pk=[ TS, SYMBOL ]; ]
                    Ingest %1$s::Positions Delta<CSV(parseHeader=true, quoteCharacter='"')> businessTemporalField=AS_OF
                      writeMode=BatchMilestonedBusinessTemporal %2$s
                    [ POSITION( ID: Varchar(12)[1], AS_OF: StrictDate[1], QTY: Int ) pk=[ ID ]; ]
                    Deployment %1$s::On
                    { deploys: [ %1$s::Desk%5$s ]; history: %1$s::History keep [ appended: all, milestoned: versions ]; }

                    ###DataProduct
                    DataProduct %1$s::Desk
                    {
                      title: 'Desk'
                      accessPoints: [
                        tables ('Its tables') [
                          %3$s
                        ]
                      ]
                    }
                    %6$s

                    ###Relational
                    Database %1$s::DB ( )

                    ###Connection
                    RelationalDatabaseConnection %1$s::History { store: %1$s::DB; %4$s }
                    """.formatted(database.own(), database.group() == null ? "" : "datasetGroup=" + database.group(),
                    points.formatted(database.own()).strip(), database.body(), side == null ? "" : ", " + database.own()
                            + "::Side", side == null ? "" : "DataProduct " + database.own() + "::Side { title: 'Side'"
                            + " accessPoints: [ tables ('Its tables') [ " + side.formatted(database.own()).strip()
                            + " ] ] }"));
            this.database = database;
            target = ((ExecutionPlan.TdsResult) Compiler.query(ctx, "|1 + 1").executionPlan(deployment()).root()).sql()
                    .target();
        }

        String deployment() {
            return database.own() + "::On";
        }

        /** The access point {@code id}, as a query names it. */
        String point(String id) {
            return database.own() + "::Desk." + id;
        }

        /** The view or the function of the access point {@code id}, as any reader names it. */
        String deployed(String id) {
            return database.own() + "__desk." + id;
        }

        /** The trades landed as the ingest's next batch. */
        void load(String trades) throws IOException {
            load("Trades", "TRADE", trades);
        }

        /** {@code rows} landed as the next batch of {@code ingest}, whose one dataset is {@code dataset}. */
        void load(String ingest, String dataset, String rows) throws IOException {
            Path file = Files.writeString(dir.resolve(dataset + "-" + ++files + ".csv"), rows);
            DataRef ref = DataStores.reference(file, DataRef.Csv.DEFAULT);
            ProductRun.run(HistoryPlanner.load(ctx, deployment(), database.own() + "::" + ingest, Map.of(dataset,
                    new DeploymentCommand.DatasetFile.Handed(ref)), Set.of(), null), DataStores.files(Map.of(ref.digest(), file)),
                    new SignIn.Environment(environment()), new Output.Csv(new StringWriter()), UUID.randomUUID(), new RunControl());
        }

        /** What the deploy says it did, a line for each access point, any name in small letters. */
        List<String> deploy() throws IOException {
            StringWriter out = new StringWriter();
            ProductRun.run(AccessPointPlanner.deploy(ctx, deployment()), DataStores.none(),
                    new SignIn.Environment(environment()), new Output.Csv(out), UUID.randomUUID(), new RunControl());
            return out.toString().lines().skip(1).map(l -> l.toLowerCase(Locale.ROOT)).toList();
        }

        /** {@code query}'s rows, as lite answers it on the deployment. */
        List<String> query(String query) throws IOException {
            StringWriter out = new StringWriter();
            answer(this, query, new Output.Csv(out));
            return out.toString().lines().skip(1).toList();
        }

        /** The database changed by hand. */
        void change(String... statements) {
            try (Sessions.Session session = session(this)) {
                for (String sql : statements) {
                    Fixture.on(session, type()).execute(sql);
                }
            }
        }

        /** {@code columns} of {@code from}, a view or a call of a function, as a reader in {@code zone} reads them: each
         *  as a text, in the order of the first. */
        List<String> read(String zone, String columns, String from) {
            return DeployedAccessPoints.this.read(this, zone, "SELECT " + String.join(", ", List.of(columns.split(", "))
                    .stream().map(c -> "COALESCE(CAST(" + c + " AS VARCHAR), '')").toList()) + " FROM " + from + " ORDER BY 1");
        }

        List<String> lines(String... deployed) {
            return List.of(deployed).stream().map(l -> l.formatted(database.own()).toLowerCase(Locale.ROOT)).toList();
        }
    }

    static final String[] FIRST_SAID = {"%1$s::desk.trades,%1$s__desk.trades,view", "%1$s::desk.at,%1$s__desk.at,function",
        "%1$s::desk.every,%1$s__desk.every,function", "%1$s::desk.old,%1$s__desk.old,view",
        "%1$s::desk.plain,%1$s__desk.plain,view", "%1$s::desk.ticking,,left out: its target is deephaven"};

    // ---- the cases

    /** Each kind of access point gives a reader the rows lite gives, whatever the reader's time zone, the schema it is in
     *  and the day its weeks begin on. */
    @Test
    void aReaderInAnyZoneReadsTheRowsLiteAnswers() throws Exception {
        Project p = new Project(database(), FIRST);
        p.load(TRADES);
        assertEquals(p.lines(FIRST_SAID), p.deploy());
        String columns = "ID, VENUE, DAY, TODAY, MONDAY, DAYTEXT";
        List<String> lites = p.query("|#P{" + p.point("trades") + "}#->select(~[" + columns + "])->sort(ascending(~ID))");
        assertEquals(3, lites.size());
        String today = lites.getFirst().split(",")[3];
        assertEquals("1,XLON,2026-12-24," + today + ",2026-12-21,2026-12-24", lites.getFirst());
        boolean anotherDay = false;
        for (String zone : ZONES) {
            assertEquals(lites, p.read(zone, columns, p.deployed("trades")), zone);
            anotherDay |= !read(p, zone, "SELECT CAST(CURRENT_DATE AS VARCHAR)").equals(List.of(today));
        }
        assertTrue(anotherDay, "one of the readers is on another day than UTC");
        // every column of the view, of each kind of type, is there to read
        assertEquals(List.of("3"), read(p, UTC, "SELECT CAST(COUNT(*) AS VARCHAR) FROM " + p.deployed("trades")
                + " WHERE QTY > 2 AND PX > 1 AND SEEN IS NOT NULL AND OK IS NOT NULL"));
    }

    /** A parameter named as a column of the table it filters is the argument, called by place and by name; one that
     *  may have no value takes none. */
    @Test
    void aFunctionTakesItsArgumentsByPlaceAndByName() throws Exception {
        Project p = new Project(database(), FIRST);
        p.load(TRADES);
        p.deploy();
        String at = p.deployed("at");
        List<String> xlon = p.query("|#P{" + p.point("at") + "('XLON', %2026-01-01)}#->sort(ascending(~ID))");
        assertEquals(List.of("1,XLON,2026-12-24"), xlon);
        for (String zone : ZONES) {
            assertEquals(xlon, p.read(zone, "ID, VENUE, DAY", called(at, "'XLON'", "DATE '2026-01-01'")));
        }
        assertEquals(xlon, p.read(UTC, "ID, VENUE, DAY", called(at, named("since", "DATE '2026-01-01'"),
                named("VENUE", "'XLON'"))));
        assertEquals(List.of(), p.read(UTC, "ID, VENUE, DAY", called(at, "'XLON'", "DATE '2026-12-25'")));
        assertEquals(p.query("|#P{" + p.point("at") + "([], %2026-01-01)}#"), p.read(UTC, "ID, VENUE, DAY", called(at,
                noText(), "DATE '2026-01-01'")));
        // a parameter of each type
        String every = p.deployed("every");
        assertEquals(p.query("|#P{" + p.point("every") + "(1, 3.0, true, %2026-12-20T09:00:00)}#->select(~[ID])"),
                p.read(UTC, "ID", called(every, "1", floating("3.0"), "TRUE", "TIMESTAMP '2026-12-20 09:00:00'")));
        assertEquals(List.of("3"), p.read(UTC, "ID", called(every, "1", floating("3.0"), "TRUE",
                "TIMESTAMP '2026-12-20 09:00:00'") + " WHERE SHARE = 3"));
    }

    /** A function that takes the day gives any reader what was true on it, as lite answers it. */
    @Test
    void aFunctionGivesWhatWasTrueOnADay() throws Exception {
        Project p = new Project(database(),
                "positionsOn: LH({day: StrictDate[1]|#I{%1$s::Positions.POSITION}#->asOf($day)})");
        for (String told : List.of("2026-11-01,100", "2026-12-01,150", "2026-11-15,120")) {
            p.load("Positions", "POSITION", "ID,AS_OF,QTY\nP1," + told + "\n");
        }
        assertEquals(p.lines("%1$s::desk.positionson,%1$s__desk.positionson,function"), p.deploy());
        Map<String, List<String>> held = Map.of("2026-10-31", List.of(), "2026-11-10", List.of("P1,100"), "2026-11-15",
                List.of("P1,120"), "2026-11-25", List.of("P1,120"), "2026-12-01", List.of("P1,150"));
        held.forEach((day, rows) -> {
            for (String zone : ZONES) {
                assertEquals(rows, p.read(zone, "ID, QTY", called(p.deployed("positionsOn"), "DATE '" + day + "'")), day);
            }
        });
        for (String day : List.of("2026-11-10", "2026-11-25")) {
            assertEquals(held.get(day), p.query("|#P{" + p.point("positionsOn") + "(%" + day + ")}#->select(~[ID, QTY])"), day);
        }
    }

    /** A view's reader has no plan to read a raise's number in: the text says lite's own words. */
    @Test
    void aRaiseSaysItsWordsToAnyReader() throws Exception {
        Project p = new Project(database(), FIRST);
        p.load(TRADES);
        p.deploy();
        String lites = String.valueOf(assertThrows(DataError.class, () -> p.query("|#P{" + p.point("every")
                + "(0, 3.0, true, %2026-12-20T09:00:00)}#")).getMessage());
        String said = String.valueOf(assertThrows(DataError.class, () -> p.read(UTC, "ID, SHARE", called(p.deployed("every"),
                "0", floating("3.0"), "TRUE", "TIMESTAMP '2026-12-20 09:00:00'"))).getMessage());
        assertTrue(!lites.isBlank() && said.contains(lites), said + " says " + lites);
    }

    /** Deployed twice, and changed: each is replaced, a function of other parameters too and one of the other kind, and
     *  one the model no longer has stays, and is listed. */
    @Test
    void deployedAgainEachIsReplaced_andOneTakenOutIsListed() throws Exception {
        Db database = database();
        Project first = new Project(database, FIRST);
        first.load(TRADES);
        assertEquals(first.lines(FIRST_SAID), first.deploy());
        assertEquals(first.lines(FIRST_SAID), first.deploy());
        assertEquals(List.of("1,XLON"), first.read(UTC, "ID, VENUE", first.deployed("trades") + " WHERE ID = 1"));

        Project p = new Project(database, SECOND);
        assertEquals(p.lines("%1$s::desk.trades,%1$s__desk.trades,view", "%1$s::desk.at,%1$s__desk.at,function",
                "%1$s::desk.every,%1$s__desk.every,view", "%1$s::desk.plain,%1$s__desk.plain,function",
                "%1$s::desk.ticking,,left out: its target is deephaven", "%1$s::desk.old,%1$s__desk.old,left over view"),
                p.deploy());
        // a view of other columns
        assertEquals(List.of("1,2.5"), p.read(UTC, "ID, QTY", p.deployed("trades") + " WHERE ID = 1"));
        assertThrows(DataError.class, () -> p.read(UTC, "ID, VENUE", p.deployed("trades")));
        // a function of another parameter and filter, and the one before it gone
        String at = p.deployed("at");
        assertEquals(List.of("1,XLON,2026-12-24"), p.read(UTC, "ID, VENUE, DAY", called(at, "'XLON'", "DATE '2026-01-01'",
                "5")));
        assertEquals(List.of(), p.read(UTC, "ID, VENUE, DAY", called(at, "'XLON'", "DATE '2026-01-01'", "0")));
        assertThrows(DataError.class, () -> p.read(UTC, "ID, VENUE, DAY", called(at, "'XLON'", "DATE '2026-01-01'")));
        // a view where a function was, and a function where a view was
        assertEquals(List.of("1", "2", "3"), p.read(UTC, "ID", p.deployed("every")));
        assertThrows(DataError.class, () -> p.read(UTC, "ID", called(p.deployed("every"), "1", floating("3.0"), "TRUE",
                "TIMESTAMP '2026-12-20 09:00:00'")));
        assertEquals(List.of("1,XLON", "2,XNYS"), p.read(UTC, "ID, VENUE", called(p.deployed("plain"), "2")));
        assertThrows(DataError.class, () -> p.read(UTC, "ID, VENUE", p.deployed("plain")));
        // the one taken out is as it was
        assertEquals(List.of("1", "2", "3"), p.read(UTC, "ID", p.deployed("old")));
        assertEquals(p.deploy(), p.deploy());
    }

    /** What an earlier deploy made for a product whose access points are all left out now is listed too, and a product
     *  that never had one made here has no schema to look in. */
    @Test
    void whatAProductNoLongerMakesHereIsListed() throws Exception {
        String one = "one: LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID]))";
        Db database = database();
        Project first = new Project(database, one, "only: LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID, VENUE]))");
        first.load(TRADES);
        assertEquals(first.lines("%1$s::desk.one,%1$s__desk.one,view", "%1$s::side.only,%1$s__side.only,view"),
                first.deploy());
        String elsewhere = "only: LH(Deephaven, |#I{%1$s::Trades.TRADE}#->latest()->select(~[ID, VENUE]))";
        Project p = new Project(database, one, elsewhere);
        assertEquals(p.lines("%1$s::desk.one,%1$s__desk.one,view", "%1$s::side.only,,left out: its target is deephaven",
                "%1$s::side.only,%1$s__side.only,left over view"), p.deploy());
        assertEquals(List.of("1,XLON"), p.read(UTC, "ID, VENUE", database.own() + "__side.only WHERE ID = 1"));

        Project never = new Project(database(), one, elsewhere);
        never.load(TRADES);
        assertEquals(never.lines("%1$s::desk.one,%1$s__desk.one,view", "%1$s::side.only,,left out: its target is deephaven"),
                never.deploy());
    }

    /** A document and a time of every digit its database keeps are read through a view and a function as lite answers
     *  them. */
    @Test
    void aDocumentAndATimeOfEveryDigitAreRead() throws Exception {
        int digits = com.legend.database.Databases.dialect(type()).timestampColumnDigits();
        String at = "2026-12-22 09:30:00." + "123456789".substring(0, digits - 1) + "1";
        String later = "2026-12-22 09:30:00." + "123456789".substring(0, digits - 1) + "2";
        Project p = new Project(database(), """
                ticks: LH(|#I{%1$s::Ticks.TICK}#->latest()->select(~[TS, SYMBOL, DATA])
                  ->extend(~[PX: t|$t.DATA->get('px')->to(@Float)])),
                since: LH(from: DateTime[1]|#I{%1$s::Ticks.TICK}#->latest()->filter(t|$t.TS >= $from)
                  ->select(~[TS, SYMBOL, DATA]))
                """);
        p.load("Ticks", "TICK", "TS,SYMBOL,DATA\n" + at + ",AB,\"{\"\"px\"\":1.5}\"\n" + later + ",CD,\"{\"\"px\"\":2.5}\"\n");
        p.deploy();
        List<String> lites = p.query("|#P{" + p.point("ticks") + "}#->select(~[TS, SYMBOL, PX])->sort(ascending(~TS))");
        assertEquals(List.of(at.replace(' ', 'T') + "0".repeat(9 - digits) + "Z,AB,1.5", later.replace(' ', 'T')
                + "0".repeat(9 - digits) + "Z,CD,2.5"), lites);
        for (String zone : ZONES) {
            assertEquals(List.of(at + ",AB,1.5", later + ",CD,2.5"), p.read(zone, everyDigit("TS") + ", SYMBOL, PX",
                    p.deployed("ticks")), zone);
        }
        assertEquals(List.of("2"), read(p, UTC, "SELECT CAST(COUNT(*) AS VARCHAR) FROM " + p.deployed("ticks")
                + " WHERE DATA IS NOT NULL"));
        // a function's argument is a time of the digits its database keeps: the later tick alone is at or after it
        assertEquals(List.of(later + ",CD"), p.read(UTC, everyDigit("TS") + ", SYMBOL", called(p.deployed("since"),
                "TIMESTAMP '" + later + "'")));
        assertEquals(2, p.read(UTC, "TS, SYMBOL", called(p.deployed("since"), "TIMESTAMP '" + at + "'")).size());
    }

    /** The columns the stranger reads of the trades, by name: each a text made inside the view, so that a reader's own
     *  writing of a value decides nothing. What a view's text may hold is what these, and the access points of
     *  {@link #read}, hold. */
    private static Map<String, String> columns() {
        String day = "$t.DAY->toOne()";
        String seen = "$t.SEEN->toOne()";
        String venue = "$t.VENUE->toOne()";
        String qty = "$t.QTY->toOne()";
        String id = "$t.ID->toOne()";
        String px = "$t.PX->toOne()";
        String ok = "$t.OK->toOne()";
        return ordered(
                // the clock, a date's parts, its arithmetic and its text
                "TODAY_TEXT", "today()->toString()",
                "NOW_IS_TODAY", "dateDiff(now()->datePart(), today(), DurationUnit.DAYS)->toString()",
                "Y", day + "->year()->toString()", "MO", day + "->monthNumber()->toString()",
                "D", day + "->dayOfMonth()->toString()", "H", seen + "->hour()->toString()",
                "MI", seen + "->minute()->toString()", "S", seen + "->second()->toString()",
                "W", day + "->weekOfYear()->toString()", "DOW", day + "->dayOfWeekNumber()->toString()",
                "Q", day + "->quarterNumber()->toString()", "DOY", day + "->dayOfYear()->toString()",
                "ON_DAY", seen + "->datePart()->toString()", "MONTH_1", day + "->firstDayOfMonth()->toString()",
                "YEAR_1", day + "->firstDayOfYear()->toString()", "QUARTER_1", day + "->firstDayOfQuarter()->toString()",
                "WEEK_1", day + "->firstDayOfWeek()->toString()", "HOUR_0", seen + "->firstHourOfDay()->toString()",
                "PLUS_DAY", day + "->adjust(1, DurationUnit.DAYS)->toString()",
                "PLUS_HOUR", seen + "->adjust(1, DurationUnit.HOURS)->toString()",
                "PLUS_WEEK", day + "->adjust(1, DurationUnit.WEEKS)->toString()",
                "PLUS_MONTH", day + "->adjust(1, DurationUnit.MONTHS)->toString()",
                "PLUS_YEAR", day + "->adjust(1, DurationUnit.YEARS)->toString()",
                "PLUS_MINUTE", seen + "->adjust(1, DurationUnit.MINUTES)->toString()",
                "PLUS_SECOND", seen + "->adjust(1, DurationUnit.SECONDS)->toString()",
                "DAYS_TO", "dateDiff(" + day + ", %2026-12-31, DurationUnit.DAYS)->toString()",
                "WEEKS_TO", "dateDiff(" + day + ", %2026-12-31, DurationUnit.WEEKS)->toString()",
                "MONTHS_TO", "dateDiff(" + day + ", %2026-12-31, DurationUnit.MONTHS)->toString()",
                "HOURS_TO", "dateDiff(" + seen + ", %2026-12-31T00:00:00, DurationUnit.HOURS)->toString()",
                "YEARS_TO", "dateDiff(" + day + ", %2028-01-01, DurationUnit.YEARS)->toString()",
                "MINUTES_TO", "dateDiff(" + seen + ", %2026-12-31T00:00:00, DurationUnit.MINUTES)->toString()",
                "SECONDS_TO", "dateDiff(" + seen + ", %2026-12-31T00:00:00, DurationUnit.SECONDS)->toString()",
                "SINCE_1970", seen + "->toEpochValue()->toString()",
                "IN_2_DAYS", seen + "->timeBucket(2, DurationUnit.DAYS)->toString()",
                "IN_2_HOURS", seen + "->timeBucket(2, DurationUnit.HOURS)->toString()",
                "IN_30_MINUTES", seen + "->timeBucket(30, DurationUnit.MINUTES)->toString()",
                "MADE", "date(" + id + " + 2000, 1, 2)->toString()",
                "MADE_AT", "date(" + id + " + 2000, 1, 2, 3, 4, 5)->toString()",
                "SEEN_TEXT", seen + "->toString()", "DAY_NAME", day + "->dayOfWeek()->toString()",
                "MONTH_NAME", day + "->month()->toString()", "DAY_TEXT", day + "->toString()",
                "AFTER", "(" + seen + " > %2026-12-20T09:00:00.5)->toString()",
                "FROM_DAY", "(" + day + " >= %2026-12-23)->toString()",
                // a text
                "UPPER_V", venue + "->toUpper()", "LOWER_V", venue + "->toLower()", "LEN_V", venue + "->length()->toString()",
                "SUB_V", venue + "->substring(0, 2)", "TRIMMED_V", venue + "->trim()", "REPLACED_V", venue + "->replace('X', 'Y')",
                "STARTS_X", "(" + venue + "->startsWith('X'))->toString()", "ENDS_N", "(" + venue + "->endsWith('N'))->toString()",
                "HOLDS_LO", "(" + venue + "->contains('LO'))->toString()", "JOINED_V", venue + " + '-' + " + venue,
                "AT_L", venue + "->indexOf('L')->toString()", "BACK_V", venue + "->reverseString()",
                "LEFT_PAD", venue + "->lpad(6, '*')", "RIGHT_PAD", venue + "->rpad(6, '*')",
                "OR_X", venue + "->coalesce('x')", "IS_LON", "(" + venue + " == 'XLON')->toString()",
                "PAST_XM", "(" + venue + " > 'XM')->toString()", "ONE_OF", "(" + venue + "->in(['XLON', 'XPAR']))->toString()",
                "SAME_VENUE", "($t.VENUE == $t.VENUE)->toString()", "NO_VENUE", "$t.VENUE->isEmpty()->toString()", "A_VENUE", "$t.VENUE->isNotEmpty()->toString()",
                "WHICH_V", "if($t.VENUE->isEmpty(), |'none', |" + venue + ")",
                // a number and a truth
                "QTY_TEXT", qty + "->toString()", "ID_TEXT", id + "->toString()", "PX_TEXT", px + "->toString()",
                "OK_TEXT", ok + "->toString()", "ABS_QTY", "(" + qty + "->abs())->toString()",
                "ROUNDED_QTY", "(" + qty + "->round())->toString()", "CEIL_QTY", "(" + qty + "->ceiling())->toString()",
                "FLOOR_QTY", "(" + qty + "->floor())->toString()", "ROOT_QTY", "(" + qty + "->sqrt())->toString()",
                "SQUARED_QTY", "(" + qty + "->pow(2))->toString()", "EXP_QTY", "(" + qty + "->exp())->toString()",
                "LN_QTY", "(" + qty + "->log())->toString()", "LOG10_QTY", "(" + qty + "->log10())->toString()",
                "SIGN_QTY", "(" + qty + "->sign())->toString()", "MOD_2", "(" + id + "->mod(2))->toString()",
                "REM_2", "(" + id + "->rem(2))->toString()", "PLUS_1", "(" + id + " + 1)->toString()",
                "LESS_1", "(" + id + " - 1)->toString()", "TWICE_ID", "(" + id + " * 2)->toString()",
                "HALF_ID", "(" + id + " / 2)->toString()", "THIRD_QTY", "(" + qty + " / 3)->toString()",
                "NEGATED_ID", "(-" + id + ")->toString()", "AS_FLOAT", id + "->toFloat()->toString()",
                "PX_TWICE", "(" + px + " * 2)->toString()", "PX_PLUS", "(" + px + " + 1.5)->toString()",
                "OVER_1", "(" + id + " > 1)->toString()", "FROM_1", "(" + id + " >= 1)->toString()",
                "UNDER_2", "(" + id + " < 2)->toString()", "TO_2", "(" + id + " <= 2)->toString()",
                "IS_2", "(" + id + " == 2)->toString()", "NOT_2", "(" + id + " != 2)->toString()",
                "BIG_QTY", "(" + qty + " > 3.0)->toString()", "BOTH_SO", "((" + id + " > 1) && " + ok + ")->toString()",
                "EITHER_SO", "((" + id + " > 1) || " + ok + ")->toString()", "NOT_OK", "(!" + ok + ")->toString()",
                "SIZE_WORD", "if(" + id + " > 1, |'big', |'small')");
    }

    private static Map<String, String> ordered(String... pairs) {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put(pairs[i], pairs[i + 1]);
        }
        return out;
    }

    /** The access points the stranger reads, each with the columns it reads of it: every trade with every column of
     *  {@link #columns}; groups with a count, a sum, an average, the least and the most; the trades told apart; a sort
     *  with a limit, by a day and by a venue that one trade has none of; a function of one argument; a member of a
     *  document a column holds; every column of a table with one more, none of them named; and two tables joined. */
    static Map<String, List<String>> read() {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        out.put("each", new java.util.ArrayList<>(columns().keySet()));
        out.put("grouped", List.of("OK_TEXT", "N_TEXT", "SUM_TEXT", "MEAN_TEXT", "LEAST_TEXT", "MOST_TEXT"));
        out.put("apart", List.of("OK_TEXT"));
        out.put("earliest", List.of("ID_TEXT"));
        out.put("first_venue", List.of("ID_TEXT"));
        out.put("up_to", List.of("ID_TEXT", "PLUS_N"));
        out.put("picked", List.of("SYMBOL", "PX_TEXT"));
        out.put("whole", List.of("ID_TEXT"));
        out.put("joined", List.of("PAIR"));
        return out;
    }

    static String points() {
        String trades = "#I{%1$s::Trades.TRADE}#->latest()";
        String text = "->extend(~[ID_TEXT: t|$t.ID->toOne()->toString()])->select(~[ID_TEXT])";
        return ("each: LH(|" + trades + "->select(~[ID, VENUE, QTY, DAY, PX, SEEN, OK])->extend(~["
                // a date written in the model begins with the sign a model's own package is put in by
                + String.join(", ", columns().entrySet().stream().map(c -> c.getKey() + ": t|" + c.getValue()).toList())
                        .replace("%", "%%") + "])->select(~[" + String.join(", ", columns().keySet()) + "])),"
                + " grouped: LH(|" + trades + "->groupBy(~[OK], ~[COUNTED: t|$t.ID : y|$y->count(), SUMMED: t|$t.QTY : y|$y->sum(),"
                + " AVERAGED: t|$t.QTY : y|$y->average(), LOWEST: t|$t.QTY : y|$y->min(), HIGHEST: t|$t.QTY : y|$y->max()])"
                + "->extend(~[OK_TEXT: g|$g.OK->toOne()->toString(), N_TEXT: g|$g.COUNTED->toOne()->toString(),"
                + " SUM_TEXT: g|$g.SUMMED->toOne()->toString(), MEAN_TEXT: g|$g.AVERAGED->toOne()->toString(),"
                + " LEAST_TEXT: g|$g.LOWEST->toOne()->toString(), MOST_TEXT: g|$g.HIGHEST->toOne()->toString()])"
                + "->select(~[OK_TEXT, N_TEXT, SUM_TEXT, MEAN_TEXT, LEAST_TEXT, MOST_TEXT])),"
                + " apart: LH(|" + trades + "->select(~[OK])->distinct()->extend(~[OK_TEXT: t|$t.OK->toOne()->toString()])"
                + "->select(~[OK_TEXT])),"
                + " earliest: LH(|" + trades + "->sort(ascending(~DAY))->limit(1)" + text + "),"
                + " first_venue: LH(|" + trades + "->sort(ascending(~VENUE))->limit(1)" + text + "),"
                + " up_to: LH(n: Integer[1]|" + trades + "->filter(t|$t.ID <= $n)->extend(~[ID_TEXT: t|$t.ID->toOne()->toString(),"
                + " PLUS_N: t|($t.ID->toOne() + $n)->toString()])->select(~[ID_TEXT, PLUS_N])),"
                + " picked: LH(|#I{%1$s::Ticks.TICK}#->latest()->extend(~[PX_TEXT: t|$t.DATA->get('px')->to(@Float)->toOne()"
                + "->toString()])->select(~[SYMBOL, PX_TEXT])),"
                + " whole: LH(|" + trades + "->extend(~[ID_TEXT: t|$t.ID->toOne()->toString()])),"
                + " joined: LH(|" + trades + "->select(~[ID, VENUE])->join(" + trades + "->select(~[ID, QTY])->rename(~ID, ~ID2),"
                + " JoinKind.INNER, {a, b|$a.ID == $b.ID2})->extend(~[PAIR: t|$t.VENUE->toOne() + ':' + $t.QTY->toOne()"
                + "->toString()])->select(~[PAIR]))");
    }

    /** What a view's text may hold is what the stranger reads, and the stranger reads it as lite does. The stranger has
     *  every setting of {@link #strangers}; each access point of {@link #read} is deployed, and each of its columns read
     *  through lite and by the stranger. The forms its database's dialect lets a view's text hold are then no more than
     *  those these access points hold: a form nobody has read this way is refused when a view is made
     *  ({@link com.legend.sql.dialect.KeptForms}). */
    @Test
    void whatAViewsTextMayHoldIsReadTheSameByAStranger() throws Exception {
        Project p = new Project(database(), points());
        p.load(TRADES);
        p.load("Ticks", "TICK", "TS,SYMBOL,DATA\n2026-12-22 09:30:00,AB,\"{\"\"px\"\":1.5}\"\n2026-12-22 09:31:00,CD,"
                + "\"{\"\"px\"\":0.8333333333333334}\"\n");
        p.deploy();
        List<com.legend.sql.dialect.KeptForms> held = new java.util.ArrayList<>();
        for (Map.Entry<String, List<String>> point : read().entrySet()) {
            boolean function = point.getKey().equals("up_to");
            String its = "|#P{" + p.point(point.getKey()) + (function ? "(2)" : "") + "}#";
            held.add(com.legend.sql.dialect.KeptForms.of(java.util.Objects.requireNonNull(((ExecutionPlan.TdsResult)
                    Compiler.query(p.ctx, its).plan(p.deployment()).plan().root()).sql().tree())));
            List<String> lites = inOrder(p.query(its + "->select(~[" + String.join(", ", point.getValue()) + "])"));
            assertTrue(!lites.isEmpty(), point.getKey());
            String from = function ? called(p.deployed(point.getKey()), "2") : p.deployed(point.getKey());
            for (String zone : ZONES) {
                assertEquals(lites, inOrder(readAsAStranger(p, zone, point.getValue().stream().map(n -> "COALESCE(CAST(" + n
                        + " AS VARCHAR), '')").toList(), from)), point.getKey() + " in " + zone);
            }
        }
        // lite's own answer, of the first trade: a Thursday in the last week of 2026, seen at ten
        String first = p.query("|#P{" + p.point("each") + "}#->filter(t|$t.ID_TEXT == '1')").getFirst();
        for (String expected : List.of(",2026,12,24,10,0,0,52,4,4,358,2026-12-24,2026-12-01,2026-01-01,2026-10-01,2026-12-21,",
                ",2026-12-25,", ",7,1,0,", ",2001-01-02,", ",Thursday,December,2026-12-24,true,true,XLON,xlon,4,XL,")) {
            assertTrue(first.contains(expected), expected + " in " + first);
        }
        com.legend.sql.dialect.KeptForms may = java.util.Objects.requireNonNull(com.legend.database.Databases.dialect(type())
                .deployedViews()).mayHold();
        Set<Object> read = new java.util.LinkedHashSet<>();
        // a function's argument stands, in its text, where the read through lite has the value given for it
        read.add(com.legend.sql.SqlExpr.PlanParam.class);
        held.forEach(forms -> read.addAll(all(forms)));
        assertEquals(Set.of(), difference(all(may), read), "a form a view's text may hold that no stranger reads here");
    }

    /** Each form of {@code forms}. */
    static Set<Object> all(com.legend.sql.dialect.KeptForms forms) {
        Set<Object> out = new java.util.LinkedHashSet<>(forms.functions());
        out.addAll(forms.aggregates());
        out.addAll(forms.kinds());
        out.addAll(forms.casts());
        out.addAll(forms.units());
        out.addAll(forms.shapes());
        return out;
    }

    private static List<String> inOrder(List<String> rows) {
        List<String> out = new java.util.ArrayList<>(rows);
        java.util.Collections.sort(out);
        return out;
    }

    static <T> Set<T> difference(Set<T> of, Set<T> less) {
        Set<T> out = new java.util.LinkedHashSet<>(of);
        out.removeAll(less);
        return out;
    }

    /** The access points that ask who is querying: every row with its reader, and the rows whose venue is the reader's
     *  name, each as a view and as a function. */
    static final String ASKING = """
            who: LH(|#I{%1$s::Trades.TRADE}#->latest()->select(~[ID])->extend(~[WHO: t|currentUserId()])),
            who_up_to: LH(n: Integer[1]|#I{%1$s::Trades.TRADE}#->latest()->filter(t|$t.ID <= $n)->select(~[ID])
              ->extend(~[WHO: t|currentUserId()])),
            mine: LH(|#I{%1$s::Trades.TRADE}#->latest()->filter(t|$t.VENUE == currentUserId())->select(~[ID, VENUE])),
            mine_up_to: LH(n: Integer[1]|#I{%1$s::Trades.TRADE}#->latest()
              ->filter(t|($t.VENUE == currentUserId()) && ($t.ID <= $n))->select(~[ID, VENUE]))
            """;

    /** The user a query is run by is its session's: on one connection, lite's own read of an access point, its view and
     *  its function all answer that connection's user. The forms its database's dialect says answer their reader are no
     *  more than these access points hold. */
    @Test
    void aReadAViewAndAFunctionAnswerTheUserWhoIsQuerying() throws Exception {
        Project p = new Project(database(), ASKING);
        p.load(TRADES);
        p.deploy();
        com.legend.plan.QueryPlan lites = Compiler.query(p.ctx, "|#P{" + p.point("who") + "}#").plan(p.deployment());
        try (Sessions.Session one = session(p)) {
            Fixture asked = Fixture.on(one, type());
            List<List<String>> read = asked.texts(lites.sql());
            assertEquals(3, read.size());
            String user = read.getFirst().get(1);
            assertTrue(!user.isBlank() && read.stream().allMatch(r -> r.get(1).equals(user)), read.toString());
            assertEquals(List.of(List.of(user)), asked.texts("SELECT DISTINCT CAST(WHO AS VARCHAR) FROM " + p.deployed("who")));
            assertEquals(List.of(List.of(user)), asked.texts("SELECT DISTINCT CAST(WHO AS VARCHAR) FROM " + called(
                    p.deployed("who_up_to"), "3")));
        }
        assertEquals(Set.of(), difference(java.util.Objects.requireNonNull(com.legend.database.Databases.dialect(type())
                .deployedViews()).mayHold().ofItsReader(), com.legend.sql.dialect.KeptForms.of(java.util.Objects.requireNonNull(
                        ((ExecutionPlan.TdsResult) lites.plan().root()).sql().tree())).functions()),
                "a form said to answer its reader that no reader reads here");
    }

    /** A view of an access point's name that lite did not deploy is somebody else's: refused by name, and as it was. */
    @Test
    void somebodyElsesViewIsRefused_andIsAsItWas() throws Exception {
        Project p = new Project(database(), FIRST);
        p.load(TRADES);
        p.change("CREATE SCHEMA " + p.database.own() + "__desk", "CREATE VIEW " + p.deployed("plain") + " AS SELECT 7 AS x");
        String said = String.valueOf(assertThrows(DataError.class, p::deploy).getMessage()).toLowerCase(Locale.ROOT);
        assertEquals(("the access point " + p.point("plain") + " is deployed as " + p.deployed("plain") + ", and a view or a"
                + " function of that name is there that legend-lite did not deploy for it: it is left as it was")
                .toLowerCase(Locale.ROOT), said);
        assertEquals(List.of("7"), p.read(UTC, "x", p.deployed("plain")));
        assertThrows(DataError.class, () -> p.read(UTC, "ID", p.deployed("trades")));
        // and so is a function: one of lite's own name, with no word of lite's on it
        Project again = new Project(p.database, SECOND);
        p.change("DROP VIEW " + p.deployed("plain"));
        p.deploy();
        p.change(unmarked(p.deployed("at")));
        assertTrue(String.valueOf(assertThrows(DataError.class, again::deploy).getMessage()).toLowerCase(Locale.ROOT)
                .startsWith("the access point " + p.point("at").toLowerCase(Locale.ROOT) + " is deployed as "));
        assertEquals(List.of("1,XLON"), p.read(UTC, "ID, VENUE", p.deployed("plain") + " WHERE ID = 1"));
    }

    /** The statement that takes lite's comment off the function {@code name}, of a text and a date. */
    abstract String unmarked(String name);

    /** A deploy the database refuses part of the way leaves nothing where the database undoes it, and what was made
     *  before it where each statement stands by itself: running it again finishes it. */
    @Test
    void aDeployThatBreaksLeavesNothing_orWhatWasMadeBeforeIt() throws Exception {
        Project p = new Project(database(), FIRST);
        p.load(TRADES);
        p.change("CREATE SCHEMA " + p.database.own() + "__desk", "CREATE TABLE " + p.deployed("old") + " (x INTEGER)");
        assertThrows(DataError.class, p::deploy);
        if (whole()) {
            assertThrows(DataError.class, () -> p.read(UTC, "ID", p.deployed("trades")));
        } else {
            assertEquals(List.of("1", "2", "3"), p.read(UTC, "ID", p.deployed("trades")));
            assertThrows(DataError.class, () -> p.read(UTC, "ID, VENUE", p.deployed("plain")));
        }
        p.change("DROP TABLE " + p.deployed("old"));
        assertEquals(p.lines(FIRST_SAID), p.deploy());
        assertNotEquals(List.of(), p.read(UTC, "ID, VENUE", p.deployed("plain")));
    }
}
