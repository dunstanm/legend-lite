// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A calendar function in a column answers its value for a row whose date the report's period holds, else nothing. */
@ExtendWith(LaneFloor.class)
class CalendarColumnIntegrationTest {

    private static final String MODEL = """
            ###Pure
            Class c::Hire { id: Integer[1]; seg: String[1]; day: StrictDate[0..1]; fte: Float[0..1]; }
            Association c::Follows { before: c::Hire[0..1]; after: c::Hire[*]; }
            ###Relational
            Database c::DB
            (
               Schema LegendCalendarSchema
               (
                  Table NY_Calendar ( date DATE, fiscalDay INTEGER, currentYear INTEGER, previousFiscalYear INTEGER )
               )
               Table HIRE ( ID INTEGER PRIMARY KEY, SEG VARCHAR(8), DAY_ DATE, FTE DOUBLE, BEFORE_ID INTEGER )
               Join Before(HIRE.BEFORE_ID = {target}.ID)
            )
            ###Mapping
            Mapping c::M
            (
               *c::Hire: Relational
               {
                  ~mainTable [c::DB]HIRE
                  id: [c::DB]HIRE.ID, seg: [c::DB]HIRE.SEG, day: [c::DB]HIRE.DAY_, fte: [c::DB]HIRE.FTE
               }
               c::Follows: Relational { AssociationMapping ( before: [c::DB]@Before, after: [c::DB]@Before ) }
            )
            ###Connection
            RelationalDatabaseConnection c::C { store: c::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime c::RT { mappings: [ c::M ]; connections: [ c::DB: [ c: c::C ] ]; }
            """;

    private static final String YTD = "ytd($x.day, 'NY', %2022-11-16, $x.fte)";
    private static final String PYTD = "pytd($x.day, 'NY', %2022-11-16, $x.fte)";
    private static final String BEFORE = "ytd($x.before.day, 'NY', %2022-11-16, $x.before.fte)";

    @Test
    @DisplayName("a calendar function in a column, alone, beside others and under a function, and in an aggregate")
    void inAColumn() {
        try (Sessions.Session connection = LaneFloor.backend().openSession(); Fixture tables = Fixture.on(connection)) {
            seed(tables);
            // 1 and 2 are this year's, 3 last year's, 4 is after the report's end, 5's day the calendar has not, 6 has none
            assertRows("[[1, 0.25, null], [2, 0.5, null], [3, null, 1.0], [4, null, null], [5, null, null], [6, null, null]]",
                    "project([x|$x.id, x|" + YTD + ", x|" + PYTD + "], ['id', 'y', 'p'])->sort(asc('id'))", connection);
            assertRows("[[1, false], [2, false], [3, true], [4, true], [5, true], [6, true]]",
                    "project([x|$x.id, x|" + YTD + "->isEmpty()], ['id', 'e'])->sort(asc('id'))", connection);
            assertRows("[[1, null], [2, 0.25], [3, 0.5], [4, null], [5, null], [6, null]]",
                    "project([x|$x.id, x|" + BEFORE + "], ['id', 'b'])->sort(asc('id'))", connection);
            assertRows("[[1, 0.25], [2, 0.5], [3, null], [4, null], [5, null], [6, null]]",
                    "project(~[id: x|$x.id, day: x|$x.day, fte: x|$x.fte])->extend(~y: x|" + YTD
                            + ")->select(~[id, y])->sort(~id->ascending())", connection);
            assertRows("[[A, 0.25], [B, 0.5]]",
                    "project([x|$x.seg, x|" + YTD + "], ['s', 'y'])->groupBy('s', agg('t', r|$r.getFloat('y'), y|$y->sum()))"
                            + "->sort(asc('s'))", connection);
            assertRows("[[A, 0.25, 1.0], [B, 0.5, null]]",
                    "groupBy([x|$x.seg], [agg(x|" + YTD + ", y|$y->sum()), agg(x|" + PYTD + ", y|$y->sum())], ['s', 'y', 'p'])"
                            + "->sort(asc('s'))", connection);
        }
    }

    @Test
    @DisplayName("in an aggregate under a function, and in a window's and a whole relation's aggregate")
    void inAggregates() {
        try (Sessions.Session connection = LaneFloor.backend().openSession(); Fixture tables = Fixture.on(connection)) {
            seed(tables);
            assertRows("[[A, 0.0], [B, 0.5]]",
                    "groupBy([x|$x.seg], [agg(x|if($x.id > 1, |" + YTD + ", |0.0), y|$y->sum())], ['s', 'v'])->sort(asc('s'))",
                    connection);
            String rows = "project(~[id: x|$x.id, seg: x|$x.seg, day: x|$x.day, fte: x|$x.fte])";
            assertRows("[[1, 0.25], [2, 0.5], [3, 0.25], [4, 0.5], [5, 0.25], [6, 0.5]]",
                    rows + "->extend(over(~seg), ~t: {p,w,x|" + YTD + "}:y|$y->sum())->select(~[id, t])->sort(~id->ascending())",
                    connection);
            assertRows("[[1, 0.75], [2, 0.75], [3, 0.75], [4, 0.75], [5, 0.75], [6, 0.75]]",
                    rows + "->extend(~t: x|" + YTD + ":y|$y->sum())->select(~[id, t])->sort(~id->ascending())", connection);
        }
    }

    @Test
    @DisplayName("a sorted relation keeps its order: over a navigation, a second calendar column, and groups")
    void keepsTheOrder() {
        // (every day of eleven years: over a calendar no larger than the hires a database may keep the order by chance)
        List<List<String>> everyDay = java.time.LocalDate.of(2015, 1, 1).datesUntil(java.time.LocalDate.of(2026, 1, 1))
                .map(d -> List.of(d.toString(), String.valueOf(d.getDayOfYear()), String.valueOf(d.getYear()),
                        String.valueOf(d.getYear() - 1))).toList();
        try (Sessions.Session connection = LaneFloor.backend().openSession(); Fixture tables = Fixture.on(connection)) {
            seed(tables, everyDay);
            String columns = "day: x|$x.day, fte: x|$x.fte])->sort(~id->descending())->extend(~y: x|" + YTD + ")";
            assertRows("[[6, null], [5, null], [4, null], [3, null], [2, 0.5], [1, 0.25]]",
                    "project(~[id: x|$x.id, b: x|$x.before.id, " + columns + "->select(~[id, y])", connection);
            assertRows("[[6, null], [5, null], [4, null], [3, 1.0], [2, null], [1, null]]",
                    "project(~[id: x|$x.id, " + columns + "->extend(~z: x|" + PYTD + ")->select(~[id, z])", connection);
            assertRows("[[B, 0.5], [A, null]]",
                    "project(~[seg: x|$x.seg, d: x|$x.day, f: x|$x.fte])->filter(x|$x.d->isNotEmpty() && ($x.d->toOne() > %2000-01-01))"
                            + "->groupBy(~seg, ~[day: x|$x.d:y|$y->min(), fte: x|$x.f:y|$y->min()])->sort(~seg->descending())"
                            + "->extend(~y: x|" + YTD + ")->select(~[seg, y])", connection);
        }
    }

    @Test
    @DisplayName("in a filter, where legend-engine fails, a calendar function is refused by name")
    void inAFilter() {
        try (Sessions.Session connection = LaneFloor.backend().openSession()) {
            RuntimeException refused = assertThrows(RuntimeException.class,
                    () -> rows("filter(x|" + YTD + " > 0.3)->project([x|$x.id], ['id'])", connection));
            assertTrue(refused.getMessage().contains("lite answers one in a column"), refused.getMessage());
        }
    }

    private static void seed(Fixture tables) {
        seed(tables, List.of(List.of("2022-01-03", "1", "2022", "2021"), List.of("2022-11-16", "221", "2022", "2021"),
                List.of("2021-06-01", "104", "2021", "2020"), List.of("2022-12-01", "231", "2022", "2021")));
    }

    private static void seed(Fixture tables, List<List<String>> calendar) {
        tables.seed(com.legend.Compiler.parseModel(MODEL).elements(), Map.of("HIRE", List.of(
                Arrays.asList("1", "A", "2022-01-03", "0.25", null), List.of("2", "B", "2022-11-16", "0.5", "1"),
                List.of("3", "A", "2021-06-01", "1.0", "2"), List.of("4", "B", "2022-12-01", "2.0", "3"),
                List.of("5", "A", "1999-01-01", "4.0", "4"), Arrays.asList("6", "B", null, "8.0", null)),
                "NY_Calendar", calendar));
    }

    private static void assertRows(String expected, String query, Sessions.Session connection) {
        assertEquals(expected, rows(query, connection), query);
    }

    private static String rows(String query, Sessions.Session connection) {
        return Lean.run(MODEL, "|c::Hire.all()->" + query, "c::RT", connection).rows().toString();
    }
}
