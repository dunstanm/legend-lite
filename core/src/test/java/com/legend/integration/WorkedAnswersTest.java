// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.Compiler;
import com.legend.compiler.spec.edition.Edition;
import com.legend.exec.Sessions;
import com.legend.testbackend.Fixture;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Queries whose answers were worked out from the rows by Pure's rules, apart from any run. Each file of
 * {@code worked-answers/} holds models ({@code @@model <name>}), the rows of their tables ({@code @@seed <name>}: a
 * table, then a row's cells, {@code |} between them), and queries ({@code @@q <model> <name> <runtime>}, then the value
 * of each date the query is given, {@code <parameter>=<date>}) each with its answer ({@code @@a}): its rows, a line each,
 * sorted as text, or as they come ({@code @@a in order}). Over tables a sum and a join of no values are no value, as
 * legend-engine's SQL answers them; over a JSON document they are {@code 0} and the empty text, as in Pure. The files
 * {@code mapped-*} ask classes mapped in Pure, over classes over tables, and {@code json-*} those over a JSON document.
 * The queries after {@code @@from <file>} are asked of the models of that file.
 *
 * <p>A lane's floor names a query by its place in {@link #FILES}' order ({@code answers[#N]}), so a new query goes at
 * the end of the last file, or in a new file after it.
 */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class WorkedAnswersTest {

    private static final List<String> FILES = List.of("other-objects", "inside-a-list", "list-functions",
            "through-tables", "groups-and-quoted-names", "one-value", "dated-steps", "one-at-most", "cuts", "two-dates",
            "mapped-keys", "mapped-dated", "mapped-chains", "mapped-lists", "mapped-kinds", "mapped-more",
            "mapped-unmapped", "mapped-once-refused", "mapped-computed", "mapped-read-on", "mapped-computed-lists",
            "kept-row", "mapped-names", "behind-a-step", "mapped-fetched", "mapped-unions", "mapped-links",
            "mapped-filters", "mapped-unlined", "mapped-left-out", "mapped-features", "mapped-ways",
            "mapped-unsupported", "mapped-truths", "json-objects", "json-lists", "json-ways", "json-functions",
            "fetched-behind", "json-column", "first-of-a-list", "table-column", "first-read-through",
            "relation-column");

    /** {@code from}: the file that has the model. */
    private record Asked(String file, String from, String model, String name, String runtime,
            Map<String, LocalDate> dates, String query, String answer, boolean inOrder) {
        @Override
        public String toString() {
            return file + ": " + model + "/" + name;
        }
    }

    private record Read(Map<String, String> models, Map<String, Map<String, List<List<String>>>> seeds,
            List<Asked> asked) {}

    private static final Map<String, Read> READ = new LinkedHashMap<>();
    private static String open;
    private static Sessions.Session session;

    private static Read read(String file) {
        return READ.computeIfAbsent(file, WorkedAnswersTest::parse);
    }

    private static Read parse(String file) {
        Map<String, String> models = new LinkedHashMap<>();
        Map<String, Map<String, List<List<String>>>> seeds = new LinkedHashMap<>();
        List<Asked> asked = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        try (InputStream in = WorkedAnswersTest.class.getResourceAsStream("/worked-answers/" + file + ".txt")) {
            new BufferedReader(new InputStreamReader(Objects.requireNonNull(in, file), StandardCharsets.UTF_8)).lines()
                    .forEach(lines::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        lines.add("@@end");
        String from = file;
        String[] head = null;
        String[] query = null;
        String text = null;
        StringBuilder body = new StringBuilder();
        for (String line : lines) {
            if (!line.startsWith("@@")) {
                body.append(line).append('\n');
                continue;
            }
            if (head != null) {
                switch (head[0]) {
                    case "model" -> models.put(head[1], body.toString());
                    case "seed" -> seeds.put(head[1], rows(body.toString()));
                    case "q" -> {
                        query = head;
                        text = body.toString().trim();
                    }
                    case "from" -> from = head[1];
                    case "a" -> asked.add(new Asked(file, from, Objects.requireNonNull(query)[1], query[2], query[3],
                            dates(query), text, body.toString().trim(), head.length > 1));
                    default -> throw new IllegalStateException(file + ": @@" + head[0]);
                }
            }
            body.setLength(0);
            head = line.substring(2).split(" +");
        }
        return new Read(models, seeds, asked);
    }

    private static Map<String, LocalDate> dates(String[] query) {
        Map<String, LocalDate> dates = new LinkedHashMap<>();
        for (int i = 4; i < query.length; i++) {
            String[] given = query[i].split("=");
            dates.put(given[0], LocalDate.parse(given[1]));
        }
        return dates;
    }

    private static Map<String, List<List<String>>> rows(String text) {
        Map<String, List<List<String>>> rows = new LinkedHashMap<>();
        for (String row : text.split("\n")) {
            if (row.isBlank()) {
                continue;
            }
            String[] cells = row.split("\\|", -1);
            List<List<String>> of = rows.computeIfAbsent(cells[0].trim(), k -> new ArrayList<>());
            if (cells.length > 1) {
                List<String> values = new ArrayList<>();
                for (int i = 1; i < cells.length; i++) {
                    String c = cells[i].trim();
                    values.add(c.equals("null") ? null : c);
                }
                of.add(values);
            }
        }
        return rows;
    }

    static Stream<Arguments> asked() {
        return FILES.stream().flatMap(f -> read(f).asked().stream()).map(Arguments::of);
    }

    /** One database a model: its tables are made and filled when its first query is asked. */
    private static Sessions.Session sessionOf(Asked a) {
        String key = a.from() + "/" + a.model();
        if (!key.equals(open)) {
            close();
            session = LaneFloor.backend().openSession();
            open = key;
            Read read = read(a.from());
            Map<String, List<List<String>>> rows = read.seeds().get(a.model());
            if (rows != null) {
                String model = read.models().get(a.model());
                String store = model.substring(model.indexOf("###Relational"));
                int end = store.indexOf("###", 5);
                try (Fixture f = Fixture.on(session)) {
                    f.seed(Compiler.parseModel(end < 0 ? store : store.substring(0, end)).elements(), rows);
                }
            }
        }
        return session;
    }

    @AfterAll
    static void close() {
        if (session != null) {
            session.close();
            session = null;
            open = null;
        }
    }

    /** A line lite does not write yet fails no compile, in any kind of set. */
    @Test
    void anUnsupportedLineFailsNoCompile() {
        read("mapped-unsupported").models().values().forEach(model -> assertEquals(List.of(),
                Compiler.compileFailures(model, Edition.LITE)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("asked")
    void answers(Asked a) {
        String model = read(a.from()).models().get(a.model());
        String said;
        try {
            Stream<String> rows = Lean.run(model, a.query(), a.runtime(), sessionOf(a), a.dates()).rows().stream()
                    .map(Object::toString);
            said = (a.inOrder() ? rows : rows.sorted()).collect(Collectors.joining("\n"));
        } catch (com.legend.error.DataError raised) {
            said = "!! DataError: " + String.valueOf(raised.getMessage()).replaceAll("\\s+", " ");
        } catch (RuntimeException refused) {
            said = "!! " + refused.getClass().getSimpleName() + ": "
                    + String.valueOf(refused.getMessage()).replaceAll("\\s+", " ");
        }
        // a lane's floor holds a failure by the start of its message: what was said, before the query
        String told = said;
        assertEquals(a.answer(), said, () -> a + " answers " + (told.length() > 90 ? told.substring(0, 90) : told)
                + " to " + a.query());
    }
}
