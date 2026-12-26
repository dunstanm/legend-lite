// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.lowering;

import com.legend.Compiler;
import com.legend.database.Databases;
import com.legend.testbackend.StorelessRuntime;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A value that a query is handed, where the database compares two copies of what it is in: {@link GroupKeys},
 *  {@link Fold#takesAValue}. What such queries answer on each database, {@code PlanCases} holds. */
class GroupKeysTest {

    private static final String ROWS = "#TDS\n v:Integer, name:String\n 1, b\n 2, c\n#";
    private static final String VALUES = "(VALUES (1, 'b'), (2, 'c')) AS _tds0(v, name)";

    private static String statement(String query) {
        return Compiler.query(Compiler.compileModel(StorelessRuntime.with("", Databases.PLATFORM)), query)
                .executionPlan(StorelessRuntime.RUNTIME).answerSql().statement().replaceAll("\\s+", " ");
    }

    @Test
    void aKeyIsComputedOnce_belowItsGrouping() {
        assertEquals("SELECT t0._key0 AS k, SUM(t0.v) AS t FROM ( SELECT _tds0.v AS v, _tds0.v + ? AS _key0 FROM " + VALUES
                + " ) AS t0 GROUP BY t0._key0 ORDER BY t0._key0 NULLS LAST", statement("{n: Integer[1]|" + ROWS
                + "->extend(~k: r|$r.v + $n)->groupBy(~k, ~t: r|$r.v : y|$y->sum())->sort(~k->ascending())}"));
    }

    @Test
    void distinctRowsAreSortedByWhatTheyShow() {
        assertEquals("SELECT t0.k AS k FROM ( SELECT DISTINCT _tds0.v + ? AS k FROM " + VALUES
                + " ) AS t0 ORDER BY t0.k NULLS LAST", statement("{n: Integer[1]|" + ROWS
                + "->extend(~k: r|$r.v + $n)->select(~k)->distinct()->sort(~k->ascending())}"));
    }

    /** Two texts joined over the rows of two tables, the first's before the second's, grouped by {@code v + <added>}. */
    private static String joined(String added) {
        return ROWS + "->concatenate(#TDS\n v:Integer, name:String\n 1, a\n#)->extend(~k: r|$r.v + " + added + ")->groupBy(~k,"
                + " ~[s: r|$r.name : y|$y->joinStrings(','), t: r|$r.name + '!' : y|$y->joinStrings('[', ',', ']')])";
    }

    private static final String BOTH = "( SELECT *, 0 AS u_ord FROM " + VALUES + " UNION ALL SELECT *, 1 AS u_ord FROM"
            + " (VALUES (1, 'a')) AS _tds1(v, name) ) AS t0";

    @Test
    void aTextJoinedOverConcatenatedRowsKeepsTheirOrder_throughTheLevelThatComputesTheKey() {
        assertEquals("SELECT t1._key0 AS k, STRING_AGG(t1.name, ',' ORDER BY t1.u_ord ASC) AS s, concat('[',"
                + " STRING_AGG(concat(t1.name, '!'), ',' ORDER BY t1.u_ord ASC), ']') AS t FROM ( SELECT t0.name AS name,"
                + " t0.u_ord AS u_ord, t0.v + ? AS _key0 FROM " + BOTH + " ) AS t1 GROUP BY t1._key0",
                statement("{n: Integer[1]|" + joined("$n") + "}"));
    }

    @Test
    void eachTextJoinedOverConcatenatedRowsKeepsTheirOrder() {
        assertEquals("SELECT t0.v + 1 AS k, STRING_AGG(t0.name, ',' ORDER BY t0.u_ord ASC) AS s, concat('[',"
                + " STRING_AGG(concat(t0.name, '!'), ',' ORDER BY t0.u_ord ASC), ']') AS t FROM " + BOTH
                + " GROUP BY t0.v + 1", statement("|" + joined("1")));
    }
}
