// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testbackend.StorelessRuntime;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A reduce that computes with its reducers: {@code y|$y->sum() + 1}, {@code y|$y->isEmpty()}. */
@ExtendWith(LaneFloor.class)
class AggregateUnderAScalarIntegrationTest {

    private static final String ROWS = "|#TDS\n  s:String, v:Integer\n  A, 1\n  A, 4\n  B, null\n  C, 7\n#";

    @Test
    @DisplayName("arithmetic over reducers, plus among it")
    void arithmetic() {
        for (var asked : List.of(List.of("$y->sum() + 1", "[[A, 6], [B, null], [C, 8]]"),
                List.of("1 + $y->count()", "[[A, 3], [B, 1], [C, 2]]"),
                List.of("$y->max()->toOne() - $y->min()->toOne() + 1", "[[A, 4], [B, null], [C, 1]]"),
                List.of("$y->sum() - $y->min()->toOne()", "[[A, 4], [B, null], [C, 0]]"),
                List.of("$y->sum() * 2", "[[A, 10], [B, null], [C, 14]]"),
                List.of("$y->plus()", "[[A, 5], [B, null], [C, 7]]"))) {
            assertEquals(asked.get(1), grouped(asked.get(0)), asked.get(0));
        }
    }

    @Test
    @DisplayName("whether a group holds a value")
    void emptiness() {
        assertEquals("[[A, false], [B, true], [C, false]]", grouped("$y->isEmpty()"));
        assertEquals("[[A, true], [B, false], [C, true]]", grouped("$y->isNotEmpty()"));
        assertEquals("[[A, 5], [B, 0], [C, 7]]", grouped("if($y->isEmpty(), |0, |$y->sum())"));
    }

    @Test
    @DisplayName("over a window and a whole relation")
    void overAWindow() {
        assertEquals("[[A, 1, 6], [A, 4, 6], [C, 7, 8]]", rows("->filter(r|$r.v->isNotEmpty())"
                + "->extend(over(~s), ~w: {p,w,r|$r.v}:y|$y->sum() + 1)->sort([~s->ascending(), ~v->ascending()])"));
        assertEquals("[[13]]", rows("->aggregate(~w: x|$x.v:y|$y->sum() + 1)"));
    }

    private static String grouped(String reduce) {
        return rows("->groupBy(~s, ~w: x|$x.v:y|" + reduce + ")->sort(~s->ascending())");
    }

    private static String rows(String query) {
        var backend = LaneFloor.backend();
        try (Sessions.Session connection = backend.openSession()) {
            return Lean.run(backend.withStorelessRuntime(""), ROWS + query, StorelessRuntime.RUNTIME, connection).rows().toString();
        }
    }
}
