// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.exec.HistoryLoads.Declared;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static com.legend.exec.HistoryLoads.HEADED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** DATASETS WHOSE ROWS SAY THE DATES THEY HOLD FOR, landed and asked (docs/designs/2026-12-26-bitemporal-milestoning.md). */
abstract class HistoryBusinessDates {

    private final HistoryLoads on;

    HistoryBusinessDates(HistoryLoads on) {
        this.on = on;
    }

    private static final String MODE = " writeMode=BatchMilestonedBusinessTemporal";

    private static final String POSITION = "[ POSITION( ID: Varchar(8)[1], AS_OF: StrictDate[1], QTY: Int ) pk=[ ID ]; ]";

    private HistoryLoads.Project of(String says, String datasets, String more) throws Exception {
        return on.new Project(on.database(), List.of(new Declared("t::Feed", "Delta<" + HEADED + "> " + says + MODE, datasets)),
                more);
    }

    private static final String PERIODS = "|#I{t::Feed.POSITION}#->latest()->sort([~ID->ascending(), ~LAKE_FROM->ascending()])"
            + "->select(~[ID, QTY, LAKE_FROM, LAKE_THRU])";

    /** The periods known now, each {@code key,value,from,until}, a day without its month's zeros. */
    private static List<String> known(HistoryLoads.Project p) throws Exception {
        return days(p.query(PERIODS));
    }

    private static List<String> days(List<String> rows) {
        return rows.stream().skip(1).map(r -> r.replaceAll("T00:00:00[.0]*Z?", "").replaceAll("9999-12-31T23:59:59[.0]*Z?", "on"))
                .toList();
    }

    // ---- the page's example

    @Test
    void aCorrectionIsAskedOfADayAndOfWhatWasKnown() throws Exception {
        HistoryLoads.Project p = of("businessTemporalField=AS_OF", POSITION, """
                ###Pure
                Class <<temporal.businesstemporal>> t::True { id: String[1]; qty: Integer[0..1]; }
                Class <<temporal.processingtemporal>> t::Known { id: String[1]; qty: Integer[0..1]; }
                Class <<temporal.bitemporal>> t::Both { id: String[1]; qty: Integer[0..1]; }
                Class t::Every { id: String[1]; qty: Integer[0..1]; }
                ###Relational
                Database t::Lake ( include Ingest t::Feed )
                ###Runtime
                Runtime t::RT { mappings: [ t::M ]; connections: [ t::Lake: [ c: t::History ] ]; }
                ###Mapping
                Mapping t::M
                (
                  t::True: Relational { ~mainTable [t::Lake]TABLE id: [t::Lake]TABLE.ID, qty: [t::Lake]TABLE.QTY }
                  t::Known: Relational { ~mainTable [t::Lake]TABLE id: [t::Lake]TABLE.ID, qty: [t::Lake]TABLE.QTY }
                  t::Both: Relational { ~mainTable [t::Lake]TABLE id: [t::Lake]TABLE.ID, qty: [t::Lake]TABLE.QTY }
                  t::Every: Relational { ~mainTable [t::Lake]TABLE id: [t::Lake]TABLE.ID, qty: [t::Lake]TABLE.QTY }
                )
                """.replace("TABLE.", "POSITION.").replace("]TABLE", "]POSITION"));
        assertEquals(List.of("POSITION,1,false,1,1,0,0"), p.load(null, "POSITION", "ID,AS_OF,QTY\nP1,2026-11-01,100\n"));
        assertEquals(List.of("POSITION,2,false,1,1,1,0"), p.load(null, "POSITION", "ID,AS_OF,QTY\nP1,2026-12-01,150\n"));
        assertEquals(List.of("POSITION,3,false,1,1,1,0"), p.load(null, "POSITION", "ID,AS_OF,QTY\nP1,2026-11-15,120\n"));
        assertEquals(List.of("P1,100,2026-11-01,2026-11-15", "P1,120,2026-11-15,2026-12-01", "P1,150,2026-12-01,on"), known(p));
        assertEquals(List.of("1,1,100", "2,2,100", "2,999999999,150", "3,999999999,100", "3,999999999,120"), p.rows(
                "SELECT lake_in_id, lake_out_id, qty FROM position ORDER BY 1, 2, 3"));

        String asked = "|#I{t::Feed.POSITION}#->asOf(%2026-11-25)";
        String batch2 = "->forVectorJSON('{\"t__Feed\": {\"batchId\": 2}}')";
        String shown = "->select(~[ID, QTY])";
        assertEquals(List.of("ID,QTY", "P1,120"), p.query(asked + shown));
        assertEquals(List.of("ID,QTY", "P1,100"), p.query(asked + batch2 + shown));
        assertEquals(List.of("ID,QTY"), p.query("|#I{t::Feed.POSITION}#->asOf(%2026-10-31)" + shown));
        assertEquals(List.of("ID,QTY", "P1,150"), p.query("|#I{t::Feed.POSITION}#->asOf(%2026-12-01)" + shown));

        for (int i = 1; i < 4; i++) {
            p.change("UPDATE batch_metadata SET batch_end_ts_utc = TIMESTAMP '" + List.of("2026-11-02 09:00:00",
                    "2026-11-20 09:00:00", "2026-12-05 09:00:00").get(i - 1) + "' WHERE table_batch_id = " + i);
        }
        assertEquals(List.of("P1,120"), classed(p, "t::True.all(%2026-11-25)"));
        assertEquals(List.of("P1,150"), classed(p, "t::True.all(%latest)"));
        assertEquals(List.of("P1,100"), classed(p, "t::Both.all(%2026-12-01, %2026-11-25)"));
        assertEquals(List.of("P1,120"), classed(p, "t::Both.all(%latest, %2026-11-25)"));
        assertEquals(List.of("P1,150"), classed(p, "t::Both.all(%latest, %latest)"));
        assertEquals(List.of("P1,100", "P1,150"), classed(p, "t::Known.all(%2026-12-01)"));
        assertEquals(List.of("P1,100", "P1,120", "P1,150"), classed(p, "t::True.allVersions()"), "as known now");
        assertEquals(List.of("P1,100", "P1,120"), classed(p, "t::True.all(%2026-11-10, %2026-11-20)"));
        assertEquals(5, classed(p, "t::Both.allVersions()").size(), "every row ever known");
        assertEquals(5, classed(p, "t::Every.all()").size());
    }

    private static List<String> classed(HistoryLoads.Project p, String asked) throws Exception {
        return p.query("|" + asked + "->project(~[id: x|$x.id, qty: x|$x.qty])->from(t::M, t::RT)")
                .stream().skip(1).sorted().toList();
    }

    private static String refused(HistoryLoads.Project p, String file) {
        return String.valueOf(assertThrows(RuntimeException.class, () -> p.load(null, "POSITION", file)).getMessage());
    }

    // ---- news in any order, against what is true worked out day by day

    private static final LocalDate FIRST = LocalDate.of(2026, 11, 1);

    private static String day(int n) {
        return FIRST.plusDays(n).toString();
    }

    /** What was last said of each day of a key: a value, or null where the key was said to be gone. */
    private static final class Said {
        private final Map<String, TreeMap<Integer, Integer>> of = new TreeMap<>();

        void say(String key, int day, @com.legend.base.Nullable Integer value) {
            of.computeIfAbsent(key, k -> new TreeMap<>()).put(day, value);
        }

        List<String> periods(boolean joined) {
            List<String> all = new ArrayList<>();
            of.forEach((key, days) -> {
                TreeMap<Integer, Integer> turns = new TreeMap<>();
                Integer before = null;
                boolean none = true;
                for (Map.Entry<Integer, Integer> e : days.entrySet()) {
                    boolean same = java.util.Objects.equals(before, e.getValue());
                    if (none ? e.getValue() != null : !same || e.getValue() != null && !joined) {
                        turns.put(e.getKey(), e.getValue());
                    }
                    before = e.getValue();
                    none = before == null;
                }
                turns.forEach((day, value) -> {
                    if (value != null) {
                        Integer next = turns.higherKey(day);
                        all.add(key + "," + value + "," + day(day) + "," + (next == null ? "on" : day(next)));
                    }
                });
            });
            return all;
        }
    }

    private void newsInAnyOrder(boolean joined, int seed) throws Exception {
        Random random = new Random(seed);
        String marks = "deleteIndicator=DeleteIndicator(deleteField='GONE', deleteValues=['Y'])";
        for (int run = 0; run < 3; run++) {
            HistoryLoads.Project p = of(marks + " businessTemporalField=AS_OF" + (joined
                    ? " coalesceTimelineMode=CoalesceTimeline" : ""), POSITION, "");
            Said said = new Said();
            List<List<String>> was = new ArrayList<>();
            StringBuilder told = new StringBuilder();
            for (int batch = 1; batch <= 8; batch++) {
                Map<String, Integer> news = new LinkedHashMap<>();
                for (int i = 0; i < 1 + random.nextInt(5); i++) {
                    news.put((random.nextBoolean() ? "a," : "b,") + random.nextInt(joined ? 5 : 8), random.nextInt(joined ? 3 : 4));
                }
                StringBuilder file = new StringBuilder("ID,AS_OF,QTY,GONE\n");
                news.forEach((at, value) -> {
                    String[] of = at.split(",");
                    file.append(of[0]).append(',').append(day(Integer.parseInt(of[1]))).append(',').append(value == 0 ? ",Y"
                            : value + ",N").append('\n');
                    said.say(of[0], Integer.parseInt(of[1]), value == 0 ? null : value);
                });
                told.append(file);
                String id = "r" + batch;
                p.load(id, "POSITION", file.toString());
                List<String> now = known(p);
                assertEquals(said.periods(joined), now, told + "of seed " + seed);
                long rows = Long.parseLong(p.rows("SELECT count(*) FROM position").getFirst());
                p.load(id + "-again", "POSITION", file.toString());
                assertEquals(rows, Long.parseLong(p.rows("SELECT count(*) FROM position").getFirst()), "said again, " + told);
                was.add(now);
                was.add(now);
            }
            for (int batch = 1; batch <= was.size(); batch += 3) {
                assertEquals(was.get(batch - 1), days(p.query(PERIODS.replace("->latest()", "->forVectorJSON('{\"t__Feed\":"
                        + " {\"batchId\": " + batch + "}}')"))), "as known at batch " + batch);
            }
        }
    }

    @Test
    void newsInAnyOrderLeavesWhatWasLastSaidOfEachDay() throws Exception {
        newsInAnyOrder(false, 1);
    }

    @Test
    void newsJoinedInAnyOrderLeavesWhatWasLastSaidOfEachDay() throws Exception {
        newsInAnyOrder(true, 2);
    }

    /** A key put back on the day it was said to be gone goes on as it was, and its period that had ended then is closed. */
    @Test
    void aKeyPutBackOnTheDayItEndedIsOnePeriodWhereDaysAreJoined() throws Exception {
        HistoryLoads.Project p = of("deleteIndicator=DeleteIndicator(deleteField='GONE', deleteValues=['Y'])"
                + " businessTemporalField=AS_OF coalesceTimelineMode=CoalesceTimeline", POSITION, "");
        p.load(null, "POSITION", "ID,AS_OF,QTY,GONE\na,2026-11-01,100,N\n");
        p.load(null, "POSITION", "ID,AS_OF,QTY,GONE\na,2026-11-05,,Y\n");
        assertEquals(List.of("a,100,2026-11-01,2026-11-05"), known(p));
        p.load(null, "POSITION", "ID,AS_OF,QTY,GONE\na,2026-11-05,100,N\n");
        assertEquals(List.of("a,100,2026-11-01,on"), known(p));
        // and so does one said to be another from that day on, and then to be as it was
        p.load(null, "POSITION", "ID,AS_OF,QTY,GONE\nb,2026-11-01,1,N\nb,2026-11-03,2,N\n");
        p.load(null, "POSITION", "ID,AS_OF,QTY,GONE\nb,2026-11-03,1,N\n");
        assertEquals(List.of("a,100,2026-11-01,on", "b,1,2026-11-01,on"), known(p));
    }

    /** A view that adds a dataset's incoming rows, by either name of them, has every row it ever brought. */
    @Test
    void aViewReadsTheRowsThatComeInOfADatasetThatKeepsDates() throws Exception {
        HistoryLoads.Project p = on.new Project(on.database(), List.of(new Declared("t::Feed", "Delta<" + HEADED
                + "> businessTemporalField=AS_OF" + MODE, POSITION), new Declared("t::Views", "", "[ ROWS( |#I{t::Feed.POSITION"
                        + "|incoming}#->select(~[ID, QTY, LAKE_THRU])->rename(~LAKE_THRU, ~UNTIL) ) writeMode=AppendOnly;"
                        + " VERSIONS( |#I{t::Feed.POSITION|incomingMilestoned}#->select(~[ID, QTY, LAKE_THRU])->rename("
                        + "~LAKE_THRU, ~UNTIL) ) writeMode=AppendOnly; ]")), "");
        for (String row : List.of("2026-11-01,100", "2026-12-01,150", "2026-11-15,120")) {
            p.load(null, "POSITION", "ID,AS_OF,QTY\nP1," + row + "\n");
            p.refresh("t::Views");
        }
        for (String view : List.of("ROWS", "VERSIONS")) {
            assertEquals(List.of("100,2026-11-15", "100,2026-12-01", "100,on", "120,2026-12-01", "150,on"), days(p.query(
                    "|#I{t::Views." + view + "}#->select(~[QTY, UNTIL])->sort([~QTY->ascending(), ~UNTIL->ascending()])")), view);
        }
    }

    // ---- classes, beside the same classes over an ordinary table of the same rows

    /** A class over the dataset answers as over a table that keeps the same dates; one with a business date alone as over
     *  such a table's rows known now. */
    @Test
    void aClassAnswersAsOverATableOfTheSameDates() throws Exception {
        String classes = """
                ###Pure
                Class <<temporal.bitemporal>> t::Both { id: String[1]; qty: Integer[0..1]; }
                Class <<temporal.businesstemporal>> t::True { id: String[1]; qty: Integer[0..1]; }
                Class <<temporal.businesstemporal>> t::Given { id: String[1]; qty: Integer[0..1]; }
                Class t::Trade { id: String[1]; day: StrictDate[1]; }
                Association t::TradeBoth { both: t::Both[0..1]; its: t::Trade[*]; }
                Association t::TradeTrue { is: t::True[0..1]; of: t::Trade[*]; }
                """;
        String relation = "meta::pure::metamodel::relation::Relation<Any>[1]";
        String functions = "function t::now(): " + relation + " { #I{t::Feed.POSITION}#->latest() }\n"
                + "function t::plain(): " + relation + " { #>{t::Plain.PLAIN_NOW}# }\n";
        String dated = "milestoning( processing(PROCESSING_IN = KNOWN_FROM, PROCESSING_OUT = KNOWN_UNTIL, INFINITY_DATE ="
                + " %9999-12-31T00:00:00), business(BUS_FROM = LAKE_FROM, BUS_THRU = LAKE_THRU, INFINITY_DATE ="
                + " %9999-12-31T23:59:59) ) ";
        String its = "ID VARCHAR(8), QTY INT, LAKE_FROM TIMESTAMP, LAKE_THRU TIMESTAMP";
        String joins = "Join Both(TRADE.POS = [B].ID) Join True(TRADE.POS = [T].ID)";
        String trade = "Table TRADE(ID VARCHAR(8), POS VARCHAR(8), DAY DATE) ";
        String map = """
                  t::Both: Relational { ~mainTable [S][B] id: [S][B].ID, qty: [S][B].QTY }
                  t::True: Relational { ~mainTable [S][T] id: [S][T].ID, qty: [S][T].QTY }
                  *t::Given: Relation { ~func [F]():Relation<Any>[1] id: ID, qty: QTY }
                  t::Trade: Relational { ~mainTable [S]TRADE id: [S]TRADE.ID, day: [S]TRADE.DAY }
                  t::TradeBoth: Relational { AssociationMapping ( both: [S]@Both, its: [S]@Both ) }
                  t::TradeTrue: Relational { AssociationMapping ( is: [S]@True, of: [S]@True ) }
                """;
        java.util.function.UnaryOperator<String> lake = t -> t.replace("[S]", "[t::Lake]").replace("[B]", "POSITION")
                .replace("[T]", "POSITION").replace("[F]", "t::now");
        java.util.function.UnaryOperator<String> plain = t -> t.replace("[S]", "[t::Plain]").replace("[B]", "PLAIN_ALL")
                .replace("[T]", "PLAIN_NOW").replace("[F]", "t::plain");
        String runtime = "###Runtime\nRuntime t::RT { mappings: [ t::OverTable ]; connections: [ t::Plain: [ c: t::History ] ]; }\n";
        String stores = "###Relational\nDatabase t::Lake ( include Ingest t::Feed include Ingest t::Log " + lake.apply(joins)
                + " )\nDatabase t::Plain ( " + trade + "Table PLAIN_ALL(" + dated + its
                + ", KNOWN_FROM TIMESTAMP, KNOWN_UNTIL TIMESTAMP) Table PLAIN_NOW(" + dated.replaceAll(
                        "processing\\(.*?\\), business", "business") + its + ") " + plain.apply(joins) + " )\n";
        String mappings = "###Mapping\nMapping t::OverDataset ( " + lake.apply(map) + ")\nMapping t::OverTable ( "
                + plain.apply(map) + ")\n";
        HistoryLoads.Project p = on.new Project(on.database(), List.of(new Declared("t::Feed", "Delta<" + HEADED
                + "> businessTemporalField=AS_OF deleteIndicator=DeleteIndicator(deleteField='GONE', deleteValues=['Y'])" + MODE,
                POSITION), new Declared("t::Log", "Delta<" + HEADED + "> writeMode=AppendOnly",
                        "[ TRADE( ID: Varchar(8), POS: Varchar(8), DAY: StrictDate ); ]")),
                runtime + classes + functions + stores + mappings);
        String header = "ID,AS_OF,QTY,GONE\n";
        p.load(null, "POSITION", header + "a,2026-11-01,100,N\nb,2026-11-03,10,N\n");
        p.load(null, "POSITION", header + "a,2026-12-01,150,N\nb,2026-11-20,,Y\n");
        p.load(null, "POSITION", header + "a,2026-11-15,120,N\nb,2026-11-10,12,N\n");
        List<String> times = List.of("2026-11-02 09:00:00", "2026-11-20 00:00:00", "2026-12-05 09:00:00");
        for (int i = 1; i <= times.size(); i++) {
            p.change("UPDATE batch_metadata SET batch_end_ts_utc = TIMESTAMP '" + times.get(i - 1) + "' WHERE table_name = '"
                    + p.recorded("position") + "' AND table_batch_id = " + i);
        }
        p.loadOf("t::Log", "TRADE", "ID,POS,DAY\nt1,a,2026-11-25\nt2,a,2026-12-02\nt3,b,2026-11-21\nt4,c,2026-11-21\n");
        p.change("CREATE TABLE plain_all AS SELECT r.id, r.qty, r.lake_from, r.lake_thru, i.batch_end_ts_utc AS known_from,"
                + " COALESCE(o.batch_end_ts_utc, TIMESTAMP '9999-12-31 00:00:00') AS known_until FROM position r JOIN"
                + " batch_metadata i ON i.table_name = 'position' AND i.table_batch_id = r.lake_in_id LEFT JOIN batch_metadata"
                + " o ON o.table_name = 'position' AND o.table_batch_id = r.lake_out_id + 1");
        p.change("CREATE TABLE plain_now AS SELECT id, qty, lake_from, lake_thru FROM position WHERE lake_out_id = 999999999");
        List<String> days = List.of("%2026-11-01", "%2026-11-12", "%2026-11-20", "%2026-11-25", "%2026-12-01T10:30:00", "%latest",
                "%2026-10-01");
        List<String> asked = new ArrayList<>(List.of(
                "t::True.allVersions()->project(~[id: x|$x.id, qty: x|$x.qty])",
                "t::Both.allVersions()->project(~[id: x|$x.id, qty: x|$x.qty])",
                "t::True.allVersions()->project(~[id: x|$x.id, day: x|$x.businessDate, from: x|$x.milestoning.from])",
                "t::Trade.all()->project(~[id: x|$x.id, qty: x|$x.is($x.day).qty])",
                "t::Trade.all()->filter(x|$x.is($x.day).qty > 110)->project(~[id: x|$x.id])",
                "t::Trade.all()->project(~[id: x|$x.id, qty: x|$x.both(%2026-12-01, $x.day).qty])",
                "t::True.all(%2026-11-10, %2026-11-20)->project(~[id: x|$x.id, qty: x|$x.qty])",
                "t::Given.all(%2026-11-10, %2026-11-20)->project(~[id: x|$x.id, qty: x|$x.qty])"));
        for (String day : days) {
            for (String of : List.of("t::True.all(D)", "t::Given.all(D)", "t::Both.all(%latest, D)", "t::Both.all(%2026-12-01, D)",
                    "t::Both.all(%2026-11-20, D)", "t::Both.all(%2026-11-01, D)")) {
                asked.add(of.replace("D", day) + "->project(~[id: x|$x.id, qty: x|$x.qty])");
            }
            asked.add("t::Trade.all()->project(~[id: x|$x.id, qty: x|$x.is(D).qty, was: x|$x.both(%2026-12-01, D).qty])"
                    .replace("D", day));
            asked.add("t::True.all(D)->project(~[id: x|$x.id, day: x|$x.businessDate])".replace("D", day));
        }
        List<String> wrong = new ArrayList<>();
        for (String q : asked) {
            List<String> over = answered(p, q, "t::OverDataset", "t::Deployed");
            List<String> as = answered(p, q, "t::OverTable", "t::RT");
            if (!over.equals(as)) {
                wrong.add(q + "\n  over the dataset: " + over + "\n  over the table: " + as);
            }
        }
        assertEquals("", String.join("\n", wrong));
        assertEquals(List.of("id,qty", "t1,120", "t2,150", "t3,", "t4,"), answered(p, asked.get(3), "t::OverDataset",
                "t::Deployed"), "and not both wrong alike");
        // %latest is what has no end, beside a date that is each row's own, whichever of the two it is
        String latest = "t::Trade.all()->project(~[id: x|$x.id, qty: x|$x.both(DATES).qty])";
        for (List<String> on : List.of(List.of("t::OverDataset", "t::Deployed"), List.of("t::OverTable", "t::RT"))) {
            assertEquals(List.of("id,qty", "t1,120", "t2,150", "t3,", "t4,"), answered(p, latest.replace("DATES",
                    "%latest, $x.day"), on.get(0), on.get(1)), on.get(0));
        }
        assertEquals(List.of("id,qty", "t1,150", "t2,150", "t3,", "t4,"), answered(p, latest.replace("DATES",
                "$x.day, %latest"), "t::OverTable", "t::RT"));
    }

    private static List<String> answered(HistoryLoads.Project p, String query, String mapping, String where) {
        try {
            return p.query("|" + query + "->from(" + mapping + ", t::RT)", where).stream().sorted().toList();
        } catch (Exception e) {
            return List.of("refused: " + String.valueOf(e.getMessage()).lines().findFirst().orElse(""));
        }
    }

    // ---- what the sender says

    @Test
    void bothDatesAreKeptAsTheyAreGiven() throws Exception {
        HistoryLoads.Project p = of("temporalPassThrough=TemporalPassThrough(lakeFrom='SINCE', lakeThru='UNTIL')",
                "[ POSITION( ID: Varchar(8)[1], SINCE: StrictDate[1], UNTIL: StrictDate, QTY: Int ) pk=[ ID ]; ]", "");
        String header = "ID,SINCE,UNTIL,QTY\n";
        p.load(null, "POSITION", header + "a,2026-11-01,,100\nb,2026-11-01,2026-11-10,5\nb,2026-11-20,9999-12-31,6\n");
        assertEquals(List.of("a,100,2026-11-01,on", "b,5,2026-11-01,2026-11-10", "b,6,2026-11-20,on"), known(p));
        String overlaps = refused(p, header + "a,2026-11-15,,120\n");
        assertTrue(overlaps.contains("two rows of one ID would hold on the same day"), overlaps);
        p.load(null, "POSITION", header + "a,2026-11-01,2026-11-15,100\na,2026-11-15,,120\n");
        assertEquals(List.of("a,100,2026-11-01,2026-11-15", "a,120,2026-11-15,on"), known(p).subList(0, 2));
        String backwards = refused(p, header + "c,2026-11-15,2026-11-15,1\n");
        assertTrue(backwards.contains("ends on the day it starts or before it"), backwards);
        String twice = refused(p, header + "c,2026-11-15,,1\nc,2026-11-15,2026-11-20,1\n");
        assertTrue(twice.contains("two of its rows have the same ID, SINCE") || twice.contains("2026-11-15"), twice);
        assertEquals(4, known(p).size());
    }

    /** Sent again with no id, a file whose row has another end by now is refused, not taken for one that landed. The end
     *  tells no key from another, though the model's {@code pk} names it. */
    @Test
    void anEarlierFileOfBothDatesIsRefusedOnceItsEndHasChanged() throws Exception {
        HistoryLoads.Project p = of("temporalPassThrough=TemporalPassThrough(lakeFrom='SINCE', lakeThru='UNTIL')",
                "[ POSITION( ID: Varchar(8)[1], SINCE: StrictDate[1], UNTIL: StrictDate, QTY: Int ) pk=[ ID, SINCE, UNTIL ]; ]", "");
        String first = "ID,SINCE,UNTIL,QTY\na,2026-11-01,,100\n";
        assertEquals(List.of("POSITION,1,false,1,1,0,0"), p.load(null, "POSITION", first));
        assertEquals(List.of("POSITION,1,true,1,1,0,0"), p.load(null, "POSITION", first));
        assertEquals(List.of("POSITION,2,false,2,1,1,0"), p.load(null, "POSITION",
                "ID,SINCE,UNTIL,QTY\na,2026-11-01,2026-11-15,100\na,2026-11-15,,120\n"));
        String old = refused(p, first);
        assertTrue(old.contains("landed before, and its rows or how it is read have changed since"), old);
        assertEquals(List.of("a,100,2026-11-01,2026-11-15", "a,120,2026-11-15,on"), known(p));
    }

    /** A delete that was landed stays known once the model says no more what marks one. */
    @Test
    void aDeleteStaysKnownOnceTheModelMarksNone() throws Exception {
        HistoryLoads.Project p = of("deleteIndicator=DeleteIndicator(deleteField='GONE', deleteValues=['Y'])"
                + " businessTemporalField=AS_OF", POSITION, "");
        p.load(null, "POSITION", "ID,AS_OF,QTY,GONE\na,2026-11-05,,Y\n");
        HistoryLoads.Project after = on.new Project(p.database, List.of(new Declared("t::Feed", "Delta<" + HEADED
                + "> businessTemporalField=AS_OF" + MODE, POSITION)), "");
        after.load(null, "POSITION", "ID,AS_OF,QTY\na,2026-11-01,1\n");
        assertEquals(List.of("a,1,2026-11-01,2026-11-05"), known(after));
    }

    /** Periods landed one way are not gone on with another way: what they do not say would be lost without a word. */
    @Test
    void periodsAreGoneOnWithTheWayTheyWereLanded() throws Exception {
        HistoryLoads.Project p = of("businessTemporalField=AS_OF", POSITION, "");
        p.load(null, "POSITION", "ID,AS_OF,QTY\na,2026-11-02,100\na,2026-11-05,100\n");
        HistoryLoads.Project joined = on.new Project(p.database, List.of(new Declared("t::Feed", "Delta<" + HEADED
                + "> businessTemporalField=AS_OF coalesceTimelineMode=CoalesceTimeline" + MODE, POSITION)), "");
        String refused = refused(joined, "ID,AS_OF,QTY\na,2026-11-01,100\n");
        assertTrue(refused.contains("were landed while its model said their dates another way"), refused);
        p.load(null, "POSITION", "ID,AS_OF,QTY\na,2026-11-01,120\n");
        assertEquals("a,120,2026-11-01,2026-11-02", known(p).getFirst());
    }

    /** A dataset with no day of its own takes the delivery's, which is part of what tells one from another. */
    @Test
    void aDeliverySaysTheDayOfItsRows() throws Exception {
        HistoryLoads.Project p = of("batchAttributesType=t::Info businessTemporalField=businessDate",
                "[ POSITION( ID: Varchar(8)[1], QTY: Int ) pk=[ ID ]; ]",
                "###Pure\nClass t::Info { businessDate: StrictDate[1]; note: String[0..1]; }\n");
        String same = "ID,QTY\na,100\n";
        assertEquals(List.of("POSITION,1,false,1,1,0,0"), said(p, "2026-11-02", null, same));
        assertEquals(List.of("POSITION,1,true,1,1,0,0"), said(p, "2026-11-02", null, same));
        assertEquals(List.of("POSITION,2,false,1,1,1,0"), said(p, "2026-11-04", null, same), "the same file of another day");
        assertEquals(List.of("POSITION,3,false,1,1,1,0"), said(p, "2026-11-03", null, "ID,QTY\na,120\n"));
        assertEquals(List.of("a,100,2026-11-02,2026-11-03", "a,120,2026-11-03,2026-11-04", "a,100,2026-11-04,on"), known(p));
        String none = assertThrows(RuntimeException.class, () -> p.load(null, "POSITION", same)).getMessage();
        assertTrue(none.contains("a load of t::Feed says no day: the rows of POSITION are of the businessDate"), none);
        // an old file whose day says what it says still does nothing; one whose day has been put right since is refused
        assertEquals(List.of("POSITION,1,true,1,1,0,0"), said(p, "2026-11-02", null, same));
        said(p, "2026-11-02", null, "ID,QTY\na,99\n");
        String old = assertThrows(RuntimeException.class, () -> said(p, "2026-11-02", null, same)).getMessage();
        assertTrue(old.contains("landed before, and its rows or how it is read have changed since"), old);
    }

    private static List<String> said(HistoryLoads.Project p, String day, @com.legend.base.Nullable String request, String rows)
            throws Exception {
        return p.sayingOf("POSITION", "{\"businessDate\": \"" + day + "\"}", request, rows);
    }
}
