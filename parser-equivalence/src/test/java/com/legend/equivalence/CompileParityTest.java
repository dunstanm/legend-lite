package com.legend.equivalence;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.legend.edge.PureV1Routes;
import com.legend.server.LiteV1Api;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.finos.legend.engine.language.pure.compiler.Compiler;
import org.finos.legend.engine.language.pure.grammar.from.PureGrammarParser;
import org.finos.legend.engine.protocol.pure.v1.model.context.PureModelContextData;
import org.finos.legend.engine.shared.core.deployment.DeploymentMode;
import org.finos.legend.engine.shared.core.operational.errorManagement.EngineException;
import org.junit.jupiter.api.Test;

/**
 * COMPILE PARITY (2026-12-19): every model legend-engine's own compile tests compile, asked of lite's legend-engine
 * route, and the two verdicts compared.
 *
 * <p>The models are the fixture snapshot's rows a compile test gave ({@link Corpus#engineFixtureRows()}: the harvest
 * recorded each text {@code TestCompilationFromGrammar.test} was called with, some 960 of 25 test classes). The
 * referee is legend-engine itself, live, as in every parity class here: the text parsed and compiled
 * ({@code Compiler.compile}, as its compile route does). Its verdict is what it does, never what the harvest's
 * {@code kind} says: a test that catches its own error records {@code compile} for a model the engine refuses. Lite's
 * verdict is its answer at {@code /api/pure/v1/compilation/compile}, the route Studio asks.
 *
 * <p>A difference is one of three kinds:
 * <ul>
 *   <li>{@code missing-check}: legend-engine refuses the model and lite compiles it;</li>
 *   <li>{@code turned-away}: legend-engine compiles the model and lite refuses it;</li>
 *   <li>{@code crash}: lite answers neither (a 5xx, or a throw).</li>
 * </ul>
 * Every difference is a row of {@code docs/compile-parity-ledger.tsv}, and the ledger holds nothing else: the file
 * is this test's measure, byte for byte. A fix removes its rows (the test fails until it does: "parity reached"). A
 * row that appears is a new difference from legend-engine, which is brought to the user unmerged (AGENTS.md, landing
 * a change). Whether the two say the same sentence where both refuse is not judged here yet.
 *
 * <p>The three counts are pinned and only go down ({@code tools/guards/shrink_only.py} watches them): one raised needs
 * a dated note here naming the task. It runs in {@code //parser-equivalence:parser_parity} with the other parity
 * classes (gate 8 selects them by package): measured alone, 30 s and a heap under 400 MB.
 */
final class CompileParityTest {

    /** Models legend-engine refuses and lite compiles. Down-only. */
    private static final int MISSING_CHECKS = 145;

    /** Models legend-engine compiles and lite refuses. Down-only. */
    private static final int TURNED_AWAY = 67;

    /** Models lite answers with a 5xx or a throw. Down-only. */
    private static final int CRASHES = 5;

    /** The fewest models judged: a harvest that lost its compile tests fails here, never reads as parity. */
    private static final int JUDGED_FLOOR = 900;

    private static final String LEDGER = "compile-parity-ledger";

    private static final LiteV1Api.Runner NO_RUN = (query, runtime, output) -> {
        throw new IllegalStateException("the compile route runs nothing");
    };

    private record Difference(String id, String kind, String origin, String engine) {
        String row() {
            return id + "\t" + kind + "\t" + origin + "\t" + engine;
        }
    }

    @Test
    void liteAnswersLegendEnginesCompileTestsAsItDoes() throws Exception {
        PureGrammarParser referee = PureGrammarParser.newInstance();
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        List<Difference> measured = new ArrayList<>();
        int judged = 0;
        for (Corpus.Fixture f : Corpus.engineFixtureRows()) {
            if (!f.kind().startsWith("compile")) {
                continue;
            }
            PureModelContextData parsed;
            try {
                parsed = referee.parseModel(f.text());
            } catch (RuntimeException notAModel) {
                // a test of a parser error, or of another grammar: no compile to compare
                continue;
            }
            // any other throw of the referee's is its own failure, and fails this test as it stands
            String refusal = null;
            try {
                Compiler.compile(parsed, DeploymentMode.TEST, null);
            } catch (EngineException e) {
                refusal = oneLine(EngineException.buildPrettyErrorMessage(
                        e.getMessage(), e.getSourceInformation(), e.getErrorType()));
            }
            judged++;
            String lite = lite(json.createObjectNode().put("_type", "text").put("code", f.text()).toString());
            String kind = lite.equals("crash") ? "crash"
                    : refusal != null && lite.equals("compiles") ? "missing-check"
                    : refusal == null && lite.equals("refuses") ? "turned-away"
                    : null;
            if (kind != null) {
                measured.add(new Difference(f.id(), kind, origin(f.origin()), refusal == null ? "compiles" : refusal));
            }
        }
        measured.sort(Comparator.comparing(Difference::origin).thenComparing(Difference::id));

        Map<String, String> committed = new LinkedHashMap<>();
        for (String line : Files.readAllLines(com.legend.testing.ProgramPaths.file("ledger." + LEDGER))) {
            if (!line.startsWith("#") && !line.isBlank()) {
                committed.put(line.split("\t", 2)[0], line);
            }
        }
        Map<String, String> now = new LinkedHashMap<>();
        measured.forEach(d -> now.put(d.id(), d.row()));
        // the whole measured ledger, to copy over the committed one when a fix has removed rows
        Files.writeString(com.legend.testing.TestOutputs.file(LEDGER + ".tsv"),
                String.join("\n", now.values()) + "\n", StandardCharsets.UTF_8);

        List<String> fixed = new TreeSet<>(committed.keySet()).stream().filter(id -> !now.containsKey(id))
                .map(committed::get).toList();
        List<String> appeared = now.keySet().stream().filter(id -> !committed.containsKey(id)).map(now::get).toList();
        List<String> changed = now.keySet().stream()
                .filter(id -> committed.containsKey(id) && !committed.get(id).equals(now.get(id)))
                .map(now::get).toList();
        int finalJudged = judged;
        assertAll(
                () -> assertTrue(finalJudged >= JUDGED_FLOOR, "only " + finalJudged + " compile tests judged: the"
                        + " fixture snapshot lost them"),
                () -> assertEquals(List.of(), appeared, "new differences from legend-engine (fix them, or bring them"
                        + " to the user before they are rows of docs/" + LEDGER + ".tsv)"),
                () -> assertEquals(List.of(), fixed, "parity reached: remove these rows from docs/" + LEDGER
                        + ".tsv and lower the pin"),
                () -> assertEquals(List.of(), changed, "rows of docs/" + LEDGER + ".tsv that no longer say what is"
                        + " measured (the kind, the test or legend-engine's answer): rewrite them as below"),
                () -> assertEquals(MISSING_CHECKS, count(measured, "missing-check"), "missing checks: re-pin (down"
                        + " only)"),
                () -> assertEquals(TURNED_AWAY, count(measured, "turned-away"), "valid models turned away: re-pin"
                        + " (down only)"),
                () -> assertEquals(CRASHES, count(measured, "crash"), "crashes: re-pin (down only)"));
    }

    /** Lite's verdict on a compile request: {@code compiles}, {@code refuses} or {@code crash}. */
    private static String lite(String body) {
        LiteV1Api.Answer answer;
        try {
            answer = PureV1Routes.route("/api/pure/v1/compilation/compile", null, body, NO_RUN);
        } catch (RuntimeException | StackOverflowError e) {
            return "crash";
        }
        return answer.status() == 200 ? "compiles" : answer.status() >= 500 ? "crash" : "refuses";
    }

    private static int count(List<Difference> differences, String kind) {
        return (int) differences.stream().filter(d -> d.kind().equals(kind)).count();
    }

    /** The engine test a fixture came from, as {@code Class#method} without its package. */
    private static String origin(String recorded) {
        int hash = recorded.indexOf('#');
        int dot = recorded.lastIndexOf('.', hash < 0 ? recorded.length() : hash);
        return recorded.substring(dot + 1);
    }

    private static String oneLine(String text) {
        return text.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }
}
