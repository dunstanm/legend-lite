// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.legend.error.NotImplementedException;
import com.legend.exec.Sessions;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** {@code tail}, {@code init}, {@code first}, {@code last} and {@code reverse} of a class's sorted objects are Pure's
 *  (register: order-functions-over-stored-objects). */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class ClassOrderFunctionsIntegrationTest {

    private static final String MODEL = """
            ###Pure
            Class o::Person { id: Integer[1]; }
            ###Relational
            Database o::DB ( Table P (ID INTEGER PRIMARY KEY) )
            ###Mapping
            Mapping o::M ( *o::Person: Relational { ~mainTable [o::DB] P id: [o::DB] P.ID } )
            ###Connection
            RelationalDatabaseConnection o::C
            {
              store: o::DB; type: H2; auth: DefaultH2;
              specification: LocalH2 { testDataSetupCSV: 'default\\nP\\nID\\n3\\n1\\n4\\n2\\n-'; };
            }
            ###Runtime
            Runtime o::R { mappings: [ o::M ]; connections: [ o::DB: [ c: o::C ] ]; }
            """;

    private static List<String> ids(String query) {
        try (Sessions.Session session = LaneFloor.backend().openSession()) {
            return Lean.established(MODEL.replace("type: H2;", "type: " + LaneFloor.backend().type() + ";"),
                    "|o::Person.all()" + query + "->project([x|$x.id], ['id'])", "o::R", session)
                    .rows().stream().map(r -> String.valueOf(r.get(0))).toList();
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "->tail()                               | 2 3 4",
            "->init()                               | 1 2 3",
            "->first()                              | 1",
            "->last()                               | 4",
            "->reverse()                            | 4 3 2 1",
            "->reverse()->init()                    | 4 3 2",
            "->filter(x~$x.id > 1)->init()          | 2 3",
            "->init()->filter(x~$x.id > 1)          | 2 3",
            "->init()->tail()                       | 2 3",
            "->init()->init()                       | 1 2",
            "->init()->last()                       | 3",
            "->filter(x~$x.id > 9)->init()          | ''",
            "->filter(x~$x.id > 9)->tail()          | ''"})
    void overASort(String functions, String ids) {
        assertEquals(ids.isEmpty() ? List.of() : List.of(ids.split(" ")),
                ids("->sortBy(x|$x.id)" + functions.replace('~', '|')));
    }

    /** The objects by parity, each parity by id: 2 4 1 3. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "->reverse()                                  | 3 1 4 2",
            "->tail()                                     | 4 1 3",
            "->init()                                     | 2 4 1",
            "->first()                                    | 2",
            "->last()                                     | 3",
            "->filter(x~$x.id != 4)->init()               | 2 1",
            "->take(3)->last()                            | 1",
            "->take(3)->sortBy(x~$x.id > 9)->reverse()    | 1 4 2",
            "->tail()->init()                             | 4 1"})
    void overTwoSortsTheFirstDecidesAmongEquals(String functions, String ids) {
        assertEquals(List.of(ids.split(" ")),
                ids("->sortBy(x|$x.id)->sortBy(x|$x.id == 1 || $x.id == 3)" + functions.replace('~', '|')));
    }

    @Test
    void theLastOfNoOrderIsRefused() {
        assertThrows(NotImplementedException.class, () -> ids("->init()"));
    }
}
