// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A class mapped by a merge operation over relational sets. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class MergeOperationIntegrationTest {

    private static final String MODEL = """
            ###Pure
            Class g::S { k: String[1]; }
            Class g::T extends g::S { a: String[0..1]; b: String[0..1]; }
            Class g::Flat { k: String[1]; }
            Class g::Either { k: String[1]; }
            Class g::P { id: String[1]; ts: g::T[*]; }
            Class g::Q { id: String[1]; ps: g::P[*]; }
            Class g::HP { id: String[1]; ts: g::T[*]; }
            Class g::SP { id: String[1]; ss: g::S[*]; }
            Class g::Apart { id: String[1]; ts: g::T[*]; }

            ###Relational
            Database g::DB
            (
              Table A (K VARCHAR(9) PRIMARY KEY, A VARCHAR(9), B VARCHAR(9))
              Table B (K VARCHAR(9) PRIMARY KEY, A VARCHAR(9), B VARCHAR(9))
              Table P (K VARCHAR(9) PRIMARY KEY)
              Join PA(P.K = A.K)
              Join PB(P.K = B.K)
            )

            ###Mapping
            Mapping g::M
            (
              g::T[one]: Relational { ~mainTable [g::DB] A k: [g::DB] A.K, a: [g::DB] A.A }
              g::T[two]: Relational { ~mainTable [g::DB] B k: [g::DB] B.K, b: [g::DB] B.B }
              *g::T[all]: Operation
              {
                meta::pure::router::operations::merge_OperationSetImplementation_1__SetImplementation_MANY_
                ([one, two], {x: g::T[1], y: g::T[1] | $x.k == $y.k})
              }
              *g::Flat: Pure { ~src g::T k: $src.k }
              *g::S: Operation { meta::pure::router::operations::inheritance_OperationSetImplementation_1__SetImplementation_MANY_() }
              *g::P: Relational { ~mainTable [g::DB] P id: [g::DB] P.K }
              *g::Apart: Relational { ~mainTable [g::DB] P id: [g::DB] P.K, ts[one]: [g::DB] @PA, ts[two]: [g::DB] @PB }
              g::Either[merged]: Pure { ~src g::T k: $src.k }
              g::Either[plain]: Pure { ~src g::P k: $src.id }
              *g::Either[either]: Operation { meta::pure::router::operations::union_OperationSetImplementation_1__SetImplementation_MANY_(merged, plain) }
            )

            Mapping g::ByLine
            (
              *g::T[one]: Relational { ~mainTable [g::DB] A k: [g::DB] A.K, a: [g::DB] A.A }
              g::T[two]: Relational { ~mainTable [g::DB] A k: [g::DB] A.K, b: [g::DB] A.B }
              g::T[all]: Operation
              {
                meta::pure::router::operations::merge_OperationSetImplementation_1__SetImplementation_MANY_
                ([one, two], {x: g::T[1], y: g::T[1] | $x.k == $y.k})
              }
              *g::P: Relational { ~mainTable [g::DB] P id: [g::DB] P.K, ts[all]: [g::DB] @PA }
              *g::Q: Relational { ~mainTable [g::DB] B id: [g::DB] B.K, ps: [g::DB] @PB }
              *g::HP: Pure { ~src g::P id: $src.id, ts: $src.ts }
              *g::SP: Relational { ~mainTable [g::DB] P id: [g::DB] P.K, ss[all]: [g::DB] @PA }
              *g::Flat: Pure { ~src g::T k: $src.k }
            )

            ###Connection
            RelationalDatabaseConnection g::Conn { store: g::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }

            ###Runtime
            Runtime g::RT { mappings: [ g::M ]; connections: [ g::DB: [ c: g::Conn ] ]; }
            Runtime g::LineRT { mappings: [ g::ByLine ]; connections: [ g::DB: [ c: g::Conn ] ]; }
            """;

    private static final Map<String, List<List<String>>> ROWS = Map.of(
            "A", List.of(List.of("k1", "a1", "x"), Arrays.asList("k2", null, "x")),
            "B", List.of(List.of("k1", "y", "b1"), List.of("k3", "y", "b3")),
            "P", List.of(List.of("k1"), List.of("k4")));

    private Sessions.Session connection;

    @BeforeEach
    void setUp() {
        connection = LaneFloor.backend().openSession();
        try (Fixture s = Fixture.on(connection)) {
            s.seed(com.legend.Compiler.parseModel(MODEL).elements(), ROWS);
        }
    }

    @AfterEach
    void tearDown() {
        if (connection != null && !Sessions.closed(connection)) {
            connection.close();
        }
    }

    private String answer(String query) {
        return answer(query, "g::RT");
    }

    private String answer(String query, String runtime) {
        return Lean.run(MODEL, query, runtime, connection).rows().toString();
    }

    @Test
    @DisplayName("its rows are its sets', each absent where its own set maps nothing")
    void itsRowsAreItsSets() {
        assertEquals("[[k1, a1, null], [k1, null, b1], [k2, null, null], [k3, null, b3]]", answer(
                "g::T.all()->project([t|$t.k, t|$t.a, t|$t.b], ['k', 'a', 'b'])->sort([asc('k'), asc('b')])")
                .replace("[k1, null, b1], [k1, a1, null]", "[k1, a1, null], [k1, null, b1]"));
        assertEquals("[[k3]]", answer("g::T.all()->filter(t|$t.b == 'b3')->project([t|$t.k], ['k'])"));
        assertEquals("[[k1], [k1], [k2], [k3]]", answer("g::Flat.all()->project([t|$t.k], ['k'])->sort(asc('k'))"));
    }

    @Test
    @DisplayName("a graph fetch, which would make one object of those it matches, is refused, however the merge is reached")
    void aGraphFetchIsRefused() {
        // itself, through a model-to-model set, through an inheritance that reads it, and as a union's member
        for (String type : List.of("T", "Flat", "S", "Either")) {
            refused("g::" + type + ".all()", "g::" + type + "{k}", "g::RT");
        }
        // by a line that names it, where it is not its class's root
        refused("g::P.all()", "g::P{id,ts{k}}", "g::LineRT");
        // and navigated to, from its owner, through another, filtered, mapped, or handed on by a model-to-model set
        for (String from : List.of("g::P.all().ts", "g::P.all()->map(p|$p.ts)", "g::P.all()->filter(p|$p.id == 'k1').ts",
                "g::P.all().ts->filter(t|$t.k == 'k1')", "g::Q.all().ps.ts", "g::HP.all().ts")) {
            refused(from, "g::T{k,a,b}", "g::LineRT");
        }
        // and by a line of its superclass's property that names it
        refused("g::SP.all().ss", "g::S{k}", "g::LineRT");
    }

    private void refused(String from, String tree, String runtime) {
        String refusal = String.valueOf(assertThrows(RuntimeException.class, () -> answer(from + "->graphFetch(#{" + tree
                + "}#)->serialize(#{" + tree + "}#)", runtime), from).getMessage());
        assertTrue(refusal.contains("a merge operation merges"), from + ": " + refusal);
    }

    @Test
    @DisplayName("what does not read the merge is fetched as before, and the merge is projected however it is reached")
    void theOthersAnswer() {
        assertEquals("[[{\"id\":\"k1\"}], [{\"id\":\"k4\"}]]",
                answer("g::P.all()->sortBy(p|$p.id)->graphFetch(#{g::P{id}}#)->serialize(#{g::P{id}}#)"));
        assertEquals("[[{\"k\":\"k1\"}], [{\"k\":\"k2\"}]]",
                answer("g::Flat.all()->sortBy(f|$f.k)->graphFetch(#{g::Flat{k}}#)->serialize(#{g::Flat{k}}#)", "g::LineRT"));
        assertEquals("[[k1], [k1], [k2], [k3]]", answer("g::S.all()->project([s|$s.k], ['k'])->sort(asc('k'))"));
        assertEquals("[[k1, k1], [k1, k1], [k4, null]]",
                answer("g::P.all()->project([p|$p.id, p|$p.ts.k], ['id', 'k'])->sort(asc('id'))", "g::LineRT"));
    }

    @Test
    @DisplayName("a property whose lines name its sets apart reads each set's rows, fetched too, as legend-engine does")
    void linesThatNameItsSetsApart() {
        assertEquals("[[{\"id\":\"k1\",\"ts\":[{\"k\":\"k1\"},{\"k\":\"k1\"}]}], [{\"id\":\"k4\",\"ts\":[]}]]", answer(
                "g::Apart.all()->sortBy(p|$p.id)->graphFetch(#{g::Apart{id,ts{k}}}#)->serialize(#{g::Apart{id,ts{k}}}#)"));
        assertEquals("[[k1, k1], [k1, k1], [k4, null]]",
                answer("g::Apart.all()->project([p|$p.id, p|$p.ts.k], ['id', 'k'])->sort(asc('id'))"));
    }

    /** Each {@code g::P}'s id, and {@code c} after it where it breaks {@code constraint} over its merged {@code ts}. */
    private String defects(String constraint, String tree) {
        String model = MODEL.replace("g::P {", "g::P [ c: " + constraint + " ] {");
        String json = Lean.run(model, "g::P.all()->sortBy(p|$p.id)->graphFetchChecked(#{" + tree + "}#)->serialize(#{"
                + tree + "}#)", "g::LineRT", connection).json();
        StringBuilder out = new StringBuilder();
        for (Object o : (List<?>) com.legend.sql.Json.parse(json)) {
            Map<?, ?> object = (Map<?, ?>) o;
            out.append(((Map<?, ?>) object.get("value")).get("id")).append(':');
            for (Object d : (List<?>) object.get("defects")) {
                out.append(((Map<?, ?>) d).get("id"));
            }
            out.append(' ');
        }
        return out.toString().strip();
    }

    @Test
    @DisplayName("a constraint counts and asks its merged objects as its sets' rows, as legend-engine does")
    void aConstraintOverItsRows() {
        assertEquals("k1:c k4:", defects("$this.ts->size() < 2", "g::P{id}"));
        assertEquals("k1: k4:c", defects("$this.ts->exists(t|$t.k == 'k1')", "g::P{id}"));
        assertEquals("k1:c k4:", defects("$this.ts->forAll(t|$t.k != 'k1')", "g::P{id}"));
    }

    @Test
    @DisplayName("a constraint that reads what one of its sets leaves out is refused, and so is the merge fetched beside it")
    void aConstraintOverWhatASetLeavesOut() {
        String leftOut = assertThrows(RuntimeException.class,
                () -> defects("$this.ts->exists(t|$t.a->isNotEmpty() && $t.b->isNotEmpty())", "g::P{id}")).getMessage();
        assertTrue(leftOut.contains("a predicate over 'g::T' reads 'a', which its set 'two' does not map"), leftOut);
        String fetched = assertThrows(RuntimeException.class,
                () -> defects("$this.ts->size() < 2", "g::P{id,ts{k}}")).getMessage();
        assertTrue(fetched.contains("a merge operation merges"), fetched);
    }
}
