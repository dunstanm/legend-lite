// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.Compiler;
import com.legend.exec.Sessions;
import com.legend.testbackend.TestBackend;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import com.legend.testing.Runfile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Curves fitted to what a market quotes (docs/designs/2026-12-23-curves-fitted-to-quotes.md), a round a statement: a quote's
 *  contract is stated once and dated from the market's day, the pricing library rolls it out as it does a trade, and the
 *  solver finds the zero rates at which each is worth nothing at its quote. Two blocks: a dollar overnight curve alone, and
 *  a euro overnight curve with the six-month curve whose swaps are discounted on it, and the three-month curve, each
 *  point of it set by a tenor basis swap: the three-month rate and a quoted spread against the six-month rate. The
 *  dollar block holds a second curve too, the euro's under dollar collateral, set by the points of FX swaps. */
class PricingFitTest {
    private static final String MODEL = "FIT";
    private static final String MARKETS = "['NOON']";
    private static final String AT_NOON = "#>{risk_core::Store.RSK_VALUATION}#->filter(v|$v.VALUATION_ID == 'NOON')";
    private static final int CAP = 40;
    /** The rounds a fit is given here: a block seeded at its quotes takes 4 to 6. */
    private static final int ROUNDS = 10;
    /** A fit is done when its largest step is within this of a rate, and no quoted contract's own rate is further than the next from its quote. */
    private static final String TOL = "1.0e-12, 1.0e-10";

    private static final String QUOTED = AT_NOON + ", market_model::fit::quotes('" + MODEL + "')->select(~[QUOTE_ID, CSA])->distinct(), '" + MODEL + "')";
    private static final String EQUATIONS = "pricing::fit::equations(" + QUOTED;
    /** An FX swap's points as equations of the same form: each function takes the quotes it has terms for. */
    private static final String FX_EQUATIONS = "pricing::fit::fxEquations(" + QUOTED;

    private static final Lean.Held MODELS = new Lean.Held();

    /** The curve model, its quotes at noon, the quote that sets each point and where the point sits, and each quote's
     *  contract: {@code pricing/fit.csv}, which {@code pricing/quantlib-fit.py} reads too. */
    private static String fitted(java.util.function.UnaryOperator<String> altered) throws IOException {
        return altered.apply(resource("fit.csv")) + WORKING.entrySet().stream()
                .map(t -> "default\nMM_FIT_" + t.getKey() + "\n" + t.getValue() + "\n-\n").collect(Collectors.joining());
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = PricingFitTest.class.getResourceAsStream("/pricing/" + name)) {
            return new String(Objects.requireNonNull(in, name).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A file QuantLib's answers were frozen in: its rows after the header, by their columns before the last, and the last as a number. */
    private static Map<String, Double> quantLib(String name) throws IOException {
        Map<String, Double> out = new TreeMap<>();
        resource(name).lines().skip(1).forEach(l -> out.put(l.substring(0, l.lastIndexOf(',')).replace(',', '|'), Double.parseDouble(l.substring(l.lastIndexOf(',') + 1))));
        return out;
    }

    /** The fit's working tables, which start with no row. */
    private static final Map<String, String> WORKING = Map.of(
            "PART", "MODEL_ID,MARKET_ID,QUOTE_ID,F,CURVE_ID,PILLAR,C0,C1,W,WHY",
            "KNOT", "MODEL_ID,B,K,MARKET_ID,CURVE_ID,PILLAR,KNOT_DATE",
            "TERM", "MODEL_ID,B,I,MARKET_ID,QUOTE_ID",
            "WEIGHT", "MODEL_ID,B,I,F,J,C0,C1,W,QUOTE_ID",
            "INVERSE", "MODEL_ID,B,K,I,H",
            "RESULT", "MODEL_ID,B,K,VALUE,ROUNDS,DONE,STEP,RESIDUAL",
            "STATE", "MODEL_ID,B,K,V,VP,PP,IT,DONE,STEP,OUT",
            "ELIM", "MODEL_ID,B,I,J,S,N,V");

    /** {@code pricing/book.csv}'s calendars, indices, markets and valuations, with the fitted model's rows. */
    private static String seed(String fitted) throws IOException {
        String book = resource("book.csv");
        Map<String, List<String>> tables = new java.util.LinkedHashMap<>();
        for (String block : (book + fitted).split("\n-\n")) {
            List<String> lines = block.strip().lines().toList();
            List<String> held = tables.computeIfAbsent(lines.get(1), t -> new ArrayList<>(lines.subList(0, 3)));
            assertEquals(held.get(2), lines.get(2), lines.get(1) + "'s columns");
            held.addAll(lines.subList(3, lines.size()));
        }
        // no trade is priced here: the fit reads a quote's terms, not a contract's on file
        for (String name : List.of("TC_TRADE", "TC_TRADE_VERSION", "TC_TRADE_PAYMENT", "PR_TERMS", "PR_PAYOUT", "PR_RATE_PAYOUT", "PR_AMOUNT_PAYOUT", "PR_CASHFLOW")) {
            List<String> rows = tables.get(name);
            rows.subList(3, rows.size()).clear();
        }
        return tables.values().stream().map(t -> String.join("\n", t) + "\n-\n").collect(Collectors.joining());
    }

    private static String model(TestBackend backend, String seed) throws IOException {
        StringBuilder model = new StringBuilder();
        for (Path p : Runfile.envList("PRICING_PROJECT_FILES")) {
            model.append(Files.readString(p)).append('\n');
        }
        for (Map.Entry<String, String> data : Map.of("Seeded", "testDataSetupCSV: '" + seed.replace("\n", "\\n") + "';", "Kept", "").entrySet()) {
            model.append("""
                    ###Connection
                    RelationalDatabaseConnection fit::%1$sConn
                    {
                       store: pricing::Store;
                       type: %2$s;
                       specification: LocalH2 { %3$s };
                       auth: DefaultH2;
                    }
                    ###Runtime
                    Runtime fit::%1$sRuntime
                    {
                       mappings: [ pricing::Mapping ];
                       connections: [ pricing::Store: [ environment: fit::%1$sConn ] ];
                    }
                    """.formatted(data.getKey(), backend.type(), data.getValue()));
        }
        return model.toString();
    }

    /** A database that holds the seed, and the statements of a fit. */
    private static final class Desk implements AutoCloseable {
        private final Sessions.Session session;
        private final String model;

        Desk(String fitted) throws Exception {
            TestBackend backend = LaneFloor.backend();
            session = backend.openSession();
            model = model(backend, seed(fitted));
            MODELS.run(model, "|#>{core_calendar::Store.CC_CALENDAR}#->size()", "fit::SeededRuntime", session);
            run("pricing::calendarDays(%2026-06-01, %2037-06-30)->write(#>{pricing::Store.PR_CALENDAR_DAY}#)");
        }

        List<String> run(String query) {
            List<String> rows = MODELS.run(model, "|" + query, "fit::KeptRuntime", session).rows().stream()
                    .map(r -> r.stream().map(String::valueOf).collect(Collectors.joining("|"))).sorted().toList();
            return rows;
        }

        /** A working table's rows of the model replaced by a query's: the model's name is the caller's to add. */
        void fill(String table, String query) {
            run("#>{" + table + "}#->delete(r|$r.MODEL_ID == '" + MODEL + "')");
            run(query + "->extend(~MODEL_ID: r|'" + MODEL + "')->write(#>{" + table + "}#)");
        }

        /** Each fitted curve's point at its own quote, on the day its node's recipe puts it. */
        void seedKnots() {
            run("pricing::fit::seeds(" + AT_NOON + ", '" + MODEL + "')->write(#>{market_data::Store.MD_CURVE_KNOT}#)");
            fill("market_model::Store.MM_FIT_KNOT", "market_model::fit::knots('" + MODEL + "')");
        }

        /** The quotes' contracts as the solver's equations, written directly in Pure. */
        void equate() {
            fill("market_model::Store.MM_FIT_PART", EQUATIONS + "->concatenate(" + FX_EQUATIONS + ")");
            fill("market_model::Store.MM_FIT_WEIGHT", "market_model::fit::weights('" + MODEL + "')->select(~[B, I, F, J, C0, C1, W, QUOTE_ID])");
            fill("market_model::Store.MM_FIT_TERM", "#>{market_model::Store.MM_FIT_WEIGHT}#->filter(w|$w.MODEL_ID == '" + MODEL + "')->select(~[B, I, QUOTE_ID])->distinct()"
                    + "->join(#>{market_model::Store.MM_FIT_KNOT}#->filter(k|$k.MODEL_ID == '" + MODEL + "')->project(~[KB: k|$k.B, KK: k|$k.K, MARKET_ID: k|$k.MARKET_ID]), JoinKind.INNER, {t, k|($t.B == $k.KB) && ($t.I == $k.KK)})"
                    + "->select(~[B, I, MARKET_ID, QUOTE_ID])");
        }

        /** Each block's Jacobian at the knots as they stand, inverted: a pivot a statement. */
        void invert(int pivots) {
            fill("market_model::Store.MM_FIT_ELIM", "market_model::solver::unreduced(" + MARKETS + ", '" + MODEL + "')");
            for (int p = 0; p < pivots; p++) {
                run("market_model::solver::pivoted('" + MODEL + "')->extend(~MODEL_ID: r|'" + MODEL + "')->merge(#>{market_model::Store.MM_FIT_ELIM}#, ~[MODEL_ID, B, I, J])");
            }
            fill("market_model::Store.MM_FIT_INVERSE", "market_model::solver::inverseByPivots('" + MODEL + "')");
        }

        /** The fit from the knots as they stand, a round a statement; its knots kept. */
        void solve() {
            fill("market_model::Store.MM_FIT_STATE", "market_model::solver::started(" + MARKETS + ", '" + MODEL + "')");
            // a fixed number of rounds, known before any runs: a step answers no block that is done or at its cap
            for (int round = 0; round < ROUNDS; round++) {
                run("market_model::solver::round('" + MODEL + "', " + CAP + ", " + TOL + ")->extend(~MODEL_ID: r|'" + MODEL + "')->merge(#>{market_model::Store.MM_FIT_STATE}#, ~[MODEL_ID, B, K])");
            }
            fill("market_model::Store.MM_FIT_RESULT", "market_model::solver::fittedByRounds('" + MODEL + "', " + CAP + ")");
            run("market_model::solver::fittedKnots(" + MARKETS + ", '" + MODEL + "')->merge(#>{market_data::Store.MD_CURVE_KNOT}#, ~[MODEL_ID, MARKET_ID, CURVE_ID, LAYER_ID, PILLAR])");
        }

        Map<String, Double> numbers(String query) {
            Map<String, Double> out = new TreeMap<>();
            for (String r : run(query)) {
                int value = r.lastIndexOf('|');
                out.put(r.substring(0, value), Double.valueOf(r.substring(value + 1)));
            }
            return out;
        }

        Map<String, Double> knots() {
            return numbers("#>{market_data::Store.MD_CURVE_KNOT}#->filter(k|$k.MODEL_ID == '" + MODEL + "')->select(~[CURVE_ID, PILLAR, KNOT_VALUE])");
        }

        @Override
        public void close() throws Exception {
            session.close();
        }
    }

    /** What each quoted contract's own rate is from its quote, at the knots as they stand: from the equations made at them. */
    private static final String OUT_BY = "market_model::solver::parts(market_model::solver::current(" + MARKETS + ", '" + MODEL + "'), '" + MODEL + "')"
            + "->groupBy(~[B, I], ~[SUM: r|$r.PAYS * $r.D : y|$y->plus(), A: r|$r.ON_QUOTE * $r.D : y|$y->plus()])->project(~[B: r|$r.B, I: r|$r.I, OUT: r|abs($r.SUM) / abs($r.A)])";

    @Test
    void curvesAreFittedToTheirQuotesARoundAStatement() throws Exception {
        // a round is a query written to a table, and lite writes a query's rows on DuckDB, H2 and Postgres alone; the pricing
        // library's SQL is not H2's
        assumeTrue(Set.of("duckdb", "postgres").contains(LaneFloor.backend().name()), "the fit's rounds are writes");
        try (Desk desk = new Desk(fitted(s -> s))) {
            desk.seedKnots();
            assertEquals(21, desk.knots().size(), "a point for each quote, dated from the market's day");
            desk.equate();
            assertEquals(List.of(), desk.run("#>{market_model::Store.MM_FIT_PART}#->filter(p|$p.WHY->isNotEmpty() && ($p.MODEL_ID == '" + MODEL + "'))->select(~[QUOTE_ID, WHY])"), "no quote is refused");
            assertEquals(List.of(), desk.run("market_model::fit::refused('" + MODEL + "')"));
            // one block of twenty-one points: the cross-currency swaps' equations read the dollar curve, the euro overnight
            // curve and their own, so every curve is solved together
            desk.invert(21);
            desk.solve();
            assertEquals(List.of("1"), desk.run("#>{market_model::Store.MM_FIT_RESULT}#->filter(r|$r.MODEL_ID == '" + MODEL + "')->select(~[DONE])->distinct()"), "the block converged within " + ROUNDS + " rounds");
            // an overnight period that starts on a closed day is split by a share that reads its rate: the equations are made
            // again at the fit, and fitted again, until each quoted contract is at its quote
            desk.equate();
            desk.invert(21);
            desk.solve();
            desk.equate();
            Map<String, Double> out = desk.numbers(OUT_BY);
            assertEquals(21, out.size());
            assertTrue(out.values().stream().allMatch(o -> o <= 1e-9), "each quoted contract's rate is at its quote: " + out);

            // QUANTLIB'S FIT of the same quotes (pricing/quantlib-fit.py): each point on the day its node's recipe puts it, which
            // QuantLib works on its own calendar, and the zero rate its bootstrap finds there
            Map<String, Double> theirs = quantLib("quantlib-fit.csv");
            List<String> points = desk.run("#>{market_data::Store.MD_CURVE_KNOT}#->filter(k|$k.MODEL_ID == '" + MODEL + "')->select(~[MARKET_ID, CURVE_ID, PILLAR, KNOT_DATE, KNOT_VALUE])");
            assertEquals(theirs.size(), points.size());
            for (String point : points) {
                String[] p = point.split("\\|");
                String at = theirs.keySet().stream().filter(k -> k.startsWith(p[0] + "|" + p[1] + "|" + p[2] + "|" + p[3] + "|")).findFirst().orElse(null);
                assertTrue(at != null, "QuantLib puts " + p[1] + " " + p[2] + " on another day than " + p[3] + ": " + theirs.keySet());
                assertEquals(theirs.get(at), Double.parseDouble(p[4]), 1e-9, p[1] + " " + p[2] + " against QuantLib's zero rate");
            }

            // THE JACOBIAN against QuantLib's fits of each quote moved, and against a fit of a quote moved: a basis point on the dollar five-year
            desk.invert(21);
            Map<String, Double> moves = desk.numbers("market_model::solver::jacobian(" + MARKETS + ", '" + MODEL + "')->select(~[CURVE_ID, PILLAR, QUOTE_ID, MOVES])");
            assertEquals(21 * 21, moves.size(), "each point of the block by each quote of it");
            Map<String, Double> gains = quantLib("quantlib-fit-deltas.csv");
            for (Map.Entry<String, Double> m : moves.entrySet()) {
                double said = gains.getOrDefault("NOON|" + m.getKey(), 0.0);
                assertEquals(said, m.getValue(), 1e-7, m.getKey() + " against QuantLib's fit of the quote moved");
            }
            assertTrue(gains.keySet().stream().allMatch(g -> moves.containsKey(g.substring(5))), "QuantLib moves no point the Jacobian has no row for");
            Map<String, Double> before = desk.knots();
            desk.run("#>{market_data::Store.MD_QUOTE}#->update(q|$q.QUOTE_ID == 'MD~IR~USD~SOFR-SWAP@5Y', ~[QUOTE_VALUE: q|$q.QUOTE_VALUE + 0.0001])");
            desk.solve();
            Map<String, Double> after = desk.knots();
            for (String point : before.keySet()) {
                double predicted = moves.getOrDefault(point + "|MD~IR~USD~SOFR-SWAP@5Y", 0.0) * 0.0001;
                assertEquals(predicted, after.get(point) - before.get(point), 2e-8, point + " as the dollar five-year quote rises a basis point");
            }
            assertTrue(Math.abs(after.get("USD_SOFR|5Y") - before.get("USD_SOFR|5Y")) > 5e-5, "and its own point moves");
        }
    }

    /** What the fit cannot take is refused by name, and a block short of an equation is not fitted round it. */
    @Test
    void aQuoteTheFitCannotTakeIsRefusedByNameAndItsBlockIsNotFitted() throws Exception {
        assumeTrue(Set.of("duckdb", "postgres").contains(LaneFloor.backend().name()), "the fit's rounds are writes");
        // the dollar five-year's fixed leg marked with a word that is not on the list, and both the euro overnight and
        // six-month curves draw a line between discount factors, whose logs do not add: every euro quote reads EUR_OIS,
        // and the 6M swaps and 3M basis swaps read both, checking that MM_FIT_PART keeps one refusal row per quote
        String wrong = fitted(s -> s.replace("MD~IR~USD~SOFR-SWAP@5Y,FIXED,-1,FIXED_RATE,", "MD~IR~USD~SOFR-SWAP@5Y,FIXED,-1,RATE,")
                .replace("FIT,EUR_OIS,EUR,ZERO_RATE,LINEAR_ZERO,", "FIT,EUR_OIS,EUR,ZERO_RATE,LINEAR_DF,")
                .replace("FIT,EUR_6M,EUR,ZERO_RATE,LINEAR_ZERO,", "FIT,EUR_6M,EUR,ZERO_RATE,LINEAR_DF,"));
        try (Desk desk = new Desk(wrong)) {
            desk.seedKnots();
            Map<String, Double> seeded = desk.knots();
            desk.equate();
            List<String> expected = new ArrayList<>(List.of("MD~IR~USD~SOFR-SWAP@5Y|UNSUPPORTED_QUOTE",
                    "MD~FX~EURUSD~XCCY-BASIS@2Y|UNSUPPORTED_CURVE", "MD~FX~EURUSD~XCCY-BASIS@5Y|UNSUPPORTED_CURVE"));
            for (String euro : List.of("MD~IR~EUR~ESTR-SWAP", "MD~IR~EUR~EURIBOR6M-SWAP", "MD~IR~EUR~EURIBOR3M6M-BASIS")) {
                for (String tenor : List.of("1Y", "2Y", "5Y", "10Y")) {
                    expected.add(euro + "@" + tenor + "|UNSUPPORTED_CURVE");
                }
            }
            List<String> actual = desk.run("market_model::fit::refused('" + MODEL + "')->filter(r|$r.market == 'NOON')->select(~[what, why])->distinct()");
            // MM_FIT_PART.WHY holds the full "REASON: detail" message, one row per refused quote
            for (String row : actual) {
                int colon = row.indexOf(": ");
                assertTrue(colon > 0 && colon + 2 < row.length(), "expected REASON: detail, got " + row);
            }
            assertEquals(expected.size(), actual.size(), "one refusal row per quote: " + actual);
            assertEquals(expected.stream().sorted().toList(),
                    actual.stream().map(r -> r.substring(0, r.indexOf(": "))).sorted().toList());
            desk.invert(21);
            desk.solve();
            assertEquals(List.of("-2"), desk.run("#>{market_model::Store.MM_FIT_RESULT}#->filter(r|$r.MODEL_ID == '" + MODEL + "')->select(~[DONE])->distinct()"),
                    "the block has not an equation for each point, and is not fitted");
            assertEquals(seeded, desk.knots(), "a curve that is not fitted keeps the knots it had");
        }
    }

    /** A node whose rule is not on the list has no point: it is named, and its curve is fitted to the quotes that have one. */
    @Test
    void aPointItsNodeDoesNotPlaceIsNamed() throws Exception {
        assumeTrue(Set.of("duckdb", "postgres").contains(LaneFloor.backend().name()), "the fit's rounds are writes");
        String unplaced = fitted(s -> s.replace("MD~IR~USD~SOFR-SWAP@10Y,USD_SOFR,G2,TENOR,", "MD~IR~USD~SOFR-SWAP@10Y,USD_SOFR,G2,SWAP_END,"));
        try (Desk desk = new Desk(unplaced)) {
            desk.seedKnots();
            assertEquals(20, desk.knots().size());
            desk.equate();
            List<String> refused = desk.run("market_model::fit::refused('" + MODEL + "')->select(~[what, why])");
            assertEquals(1, refused.size(), refused.toString());
            assertTrue(refused.get(0).startsWith("USD_SOFR 10Y|UNPLACED_POINT: "), refused.toString());
        }
    }

    /** An equation reads the points of its own block alone: a quote whose contract reads a curve solved elsewhere is named. */
    @Test
    void aQuoteThatReadsACurveOfAnotherBlockIsNamed() throws Exception {
        assumeTrue(Set.of("duckdb", "postgres").contains(LaneFloor.backend().name()), "the fit's rounds are writes");
        // the curve for euros under dollar collateral solved apart from the dollar and euro curves its quotes read
        String apart = fitted(s -> s.replace(",USD_SOFR,G2,TENOR,,TARGET+USNY,", ",USD_SOFR,APART,TENOR,,TARGET+USNY,"));
        try (Desk desk = new Desk(apart)) {
            desk.seedKnots();
            desk.equate();
            List<String> refused = desk.run("market_model::fit::refused('" + MODEL + "')->select(~[what, why])");
            assertTrue(refused.stream().allMatch(r -> r.contains("|OUTSIDE_BLOCK: ")), refused.toString());
            assertEquals(List.of("MD~FX~EURUSD~FWD-POINTS@1Y", "MD~FX~EURUSD~FWD-POINTS@3M", "MD~FX~EURUSD~FWD-POINTS@6M", "MD~FX~EURUSD~XCCY-BASIS@2Y", "MD~FX~EURUSD~XCCY-BASIS@5Y"),
                    refused.stream().map(r -> r.substring(0, r.indexOf('|'))).distinct().sorted().toList());
            assertTrue(refused.contains("MD~FX~EURUSD~XCCY-BASIS@5Y|OUTSIDE_BLOCK: MD~FX~EURUSD~XCCY-BASIS@5Y reads EUR_OIS, which is not solved with the point it sets"), refused.toString());
        }
    }

    /**
     * Checks that a concrete-typed residual function passes through {@code stepWith}, {@code roundWith} (DuckDB and Postgres),
     * and {@code fittedWith} ({@code recurse}, DuckDB) with no {@code MM_FIT_PART}/{@code WEIGHT}/{@code TERM} rows, and that
     * {@code door.Parse} emits the {@code functionType} wire shape for the project. Only the residual is passed; the diagonal
     * approximate inverse is seeded directly in {@code MM_FIT_INVERSE} (with contraction factors 0.25 and 0.0 at the roots).
     */
    @Test
    void theGenericSolverTakesACustomResidualFunctionAndSurvivesTheProtocol() throws Exception {
        assumeTrue(Set.of("duckdb", "postgres").contains(LaneFloor.backend().name()), "the fit's rounds are writes");
        String fullModel = model(LaneFloor.backend(), "");
        assertTrue(com.legend.door.Parse.documentJson(fullModel, false).contains("\"_type\":\"functionType\""),
                "documentJson must emit lite's functionType shape");
        assertTrue(com.legend.door.Parse.elementsJson(fullModel, null).contains("\"_type\":\"functionType\""),
                "elementsJson must emit lite's functionType shape");

        String customResidual = "{at: Relation<(SB:Integer[1], SK:Integer[1], SV:Float[1])>[1] | "
                + "$at->project(~[B: r|$r.SB, I: r|$r.SK, SUM: r|exp($r.SV) - if($r.SK == 1, |1.5, |2.0), A: r|1.0])}";
        try (Desk desk = new Desk(fitted(s -> s))) {
            desk.run("#TDS\nB:Integer, K:Integer, I:Integer, H:Float\n1,1,1,0.5\n1,2,2,0.5\n#"
                    + "->extend(~MODEL_ID: r|'" + MODEL + "')->write(#>{market_model::Store.MM_FIT_INVERSE}#)");
            String start = "#TDS\nB:Integer, K:Integer, V:Float, VP:Float, PP:Float, IT:Integer, DONE:Integer, STEP:Float, OUT:Float\n"
                    + "1,1,0.2,0.2,0.0,0,0,0.0,0.0\n1,2,0.5,0.5,0.0,0,0,0.0,0.0\n#";
            desk.run(start + "->extend(~MODEL_ID: r|'" + MODEL + "')->write(#>{market_model::Store.MM_FIT_STATE}#)");
            for (int round = 0; round < 20; round++) {
                desk.run("market_model::solver::roundWith(" + customResidual + ", '" + MODEL + "', 20, 1.0e-12, 1.0e-10)"
                        + "->extend(~MODEL_ID: r|'" + MODEL + "')->merge(#>{market_model::Store.MM_FIT_STATE}#, ~[MODEL_ID, B, K])");
            }
            desk.fill("market_model::Store.MM_FIT_RESULT", "market_model::solver::fittedByRounds('" + MODEL + "', 20)");
            assertEquals(List.of("1"), desk.run("#>{market_model::Store.MM_FIT_RESULT}#->filter(r|$r.MODEL_ID == '" + MODEL + "')->select(~[DONE])->distinct()"));
            Map<String, Double> roots = desk.numbers("#>{market_model::Store.MM_FIT_RESULT}#->filter(r|$r.MODEL_ID == '" + MODEL + "')->select(~[K, VALUE])");
            assertEquals(Math.log(1.5), roots.get("1"), 1e-10);
            assertEquals(Math.log(2.0), roots.get("2"), 1e-10);

            if (LaneFloor.backend().name().equals("duckdb")) {
                Map<String, Double> recursed = desk.numbers("market_model::solver::fittedWith(" + start + ", " + customResidual
                        + ", '" + MODEL + "', 20, 1.0e-12, 1.0e-10)->select(~[K, VALUE])");
                assertEquals(roots.get("1"), recursed.get("1"), 1e-12);
                assertEquals(roots.get("2"), recursed.get("2"), 1e-12);
            }
        }
    }

    /** {@code pricing/sizes.tsv} pins the characters of the fit's statements on each database, and they only go down. */
    @Test
    void itsSqlOnlyGetsShorter() throws Exception {
        TestBackend backend = LaneFloor.backend();
        assumeTrue(!backend.name().equals("h2"), "the pricing library's SQL is not H2's");
        String pins;
        try (InputStream in = PricingFitTest.class.getResourceAsStream("/pricing/sizes.tsv")) {
            pins = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
        Map<String, String> queries = new TreeMap<>(Map.of(
                "fitEquations", EQUATIONS,
                "fitFxEquations", FX_EQUATIONS,
                "fitRound", "market_model::solver::round('" + MODEL + "', " + CAP + ", " + TOL + ")",
                "fitPivot", "market_model::solver::pivoted('" + MODEL + "')",
                "fitJacobian", "market_model::solver::jacobian(" + MARKETS + ", '" + MODEL + "')"));
        if (Set.of("duckdb", "postgres").contains(backend.name())) {
            queries.put("fitPartWrite", EQUATIONS + "->concatenate(" + FX_EQUATIONS + ")->extend(~MODEL_ID: r|'" + MODEL + "')->write(#>{market_model::Store.MM_FIT_PART}#)");
        }
        List<String> wrong = new ArrayList<>();
        var held = Compiler.compileModel(model(backend, ""));
        for (Map.Entry<String, String> query : queries.entrySet()) {
            var plan = Compiler.query(held, "|" + query.getValue()).executionPlan("fit::KeptRuntime");
            int size;
            if (query.getKey().equals("fitPartWrite")) {
                var u = (com.legend.executionplan.ExecutionPlan.Update) ((com.legend.executionplan.ExecutionPlan.Sequence) plan.root()).steps().get(0);
                String sql = u.sql().statement();
                assertTrue(sql.contains("WITH "), backend.name() + " fitPartWrite should hoist shared CTEs");
                size = sql.length();
            } else {
                size = plan.answerSql().statement().length();
            }
            int pin = pins.lines().map(l -> l.split("\t")).filter(l -> l[0].equals(backend.name()) && l[1].equals(query.getKey()))
                    .mapToInt(l -> Integer.parseInt(l[2])).findFirst().orElse(0);
            if (size > pin || size < .98 * pin) {
                wrong.add(backend.name() + "\t" + query.getKey() + "\t" + size + " (pinned at " + pin + ")");
            }
        }
        assertEquals(List.of(), wrong, "a pin only goes down, and one much too high is lowered");
    }
}
