// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.testbackend.TestBackend;
import com.legend.testing.Lean;
import com.legend.testing.Runfile;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end 3-lane execution test for {@code projects/pricing}:
 * <ul>
 *   <li>Reads {@code //projects:pricing_files} strictly from Bazel runfiles (zero home-dir fallback).</li>
 *   <li>Seeds declared pricing tables through {@code testDataSetupCSV} ({@code Establish.DECLARED_SETUP}).</li>
 *   <li>Verifies exact knot DFs, off-knot closed-form interpolation across {@code LOG_LINEAR_DF},
 *       {@code LINEAR_ZERO}, and {@code LINEAR_DF}, after-last-knot extrapolation, and duplicate target
 *       deduplication (never returning {@code DF^2}).</li>
 *   <li>Verifies par swaps repriced to 0 through Pure, exact real-date dual-curve swap NPVs, past
 *       cashflow exclusion, and multi-model / multi-CSA evaluation over shared scenarios.</li>
 *   <li>Verifies every named {@code fail('CODE')} refusal after a positive baseline, plus measured
 *       SQL byte-size pins and FROM-clause scan ceilings per database (DuckDB, H2, SQLite).</li>
 * </ul>
 */
public class PricingIntegrationTest extends AbstractDatabaseTest {

    private static final LocalDate VAL_DATE = LocalDate.of(2026, 1, 2);
    private static final Map<String, String> TABLE_HEADERS = initHeaders();

    private static Map<String, String> initHeaders() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("PR_SCENARIO", "SCENARIO_ID,VALUATION_DATE,VALUATION_TS,MARKET_ID");
        m.put("MM_CURVE_KNOT", "MODEL_ID,MARKET_ID,CURVE_ID,LAYER_ID,KNOT_IDX,KNOT_DATE,ZERO_RATE,INTERP_METHOD");
        m.put("MM_DISCOUNT_BINDING", "MODEL_ID,CCY,CSA,DISCOUNT_CURVE_ID");
        m.put("MM_INDEX_BINDING", "MODEL_ID,RATE_INDEX,PROJ_CURVE_ID");
        m.put("PR_CASHFLOW",
                "TRADE_ID,LEG_ID,CF_IDX,CCY,CSA,COUPON_TYPE,RATE_INDEX,"
                        + "ACCRUAL_START_DATE,ACCRUAL_END_DATE,FIXING_DATE,OBS_START_DATE,OBS_END_DATE,PAY_DATE,"
                        + "DCF,OBS_DCF,NOTIONAL,FIXED_RATE,SPREAD,PAY_RECEIVE");
        m.put("PR_DF_TARGET", "MODEL_ID,SCENARIO_ID,CURVE_ID,TARGET_DATE");
        m.put("MD_FIXING", "RATE_INDEX,FIXING_DATE,FIXING_RATE");
        m.put("MD_FIXING_TIME", "RATE_INDEX,FIXING_DATE,FIXING_TS,FIXING_REQUIRED_TS");
        m.put("PR_OIS_OBS",
                "TRADE_ID,LEG_ID,CF_IDX,OBS_IDX,ACCRUAL_START_DATE,ACCRUAL_END_DATE,FIXING_DATE,WEIGHT_DCF");
        m.put("MM_FX_TODAY", "MODEL_ID,MARKET_ID,CCY,TODAY_VALUE");
        m.put("MM_CONVEXITY_ADJ", "MODEL_ID,MARKET_ID,RATE_INDEX,START_DATE,END_DATE,ADJ");
        m.put("PR_SWAPTION",
                "TRADE_ID,CCY,CSA,RATE_INDEX,EXPIRY_TS,SETTLE_DATE,SWAP_TENOR_MONTHS,"
                        + "CASH_FREQ,N_PERIODS,SETTLEMENT_TYPE,STRIKE,NOTIONAL,IS_PAYER,PAY_RECEIVE");
        m.put("PR_EXERCISE_EVENT", "TRADE_ID,EVENT_TS,DECISION,SETTLEMENT_RATE");
        m.put("PR_SWAPTION_LEG",
                "TRADE_ID,LEG_ID,CF_IDX,CCY,CSA,COUPON_TYPE,RATE_INDEX,"
                        + "ACCRUAL_START_DATE,ACCRUAL_END_DATE,FIXING_DATE,OBS_START_DATE,OBS_END_DATE,PAY_DATE,"
                        + "DCF,OBS_DCF,NOTIONAL,FIXED_RATE,SPREAD");
        m.put("MM_VOL_BINDING", "MODEL_ID,CCY,RATE_INDEX,VOL_MODEL,VOL_SURFACE_ID");
        m.put("MM_VOL_POINT", "MODEL_ID,MARKET_ID,VOL_SURFACE_ID,POINT_IDX,EXPIRY_TS,TENOR_MONTHS,VOL,SHIFT");
        m.put("MM_VOL_CLOCK_KNOT", "MODEL_ID,MARKET_ID,VOL_SURFACE_ID,LAYER_ID,KNOT_IDX,KNOT_TS,CUM_EFF_YEARS,SLOPE_PER_YEAR");
        m.put("MM_SABR_POINT", "MODEL_ID,MARKET_ID,VOL_SURFACE_ID,POINT_IDX,EXPIRY_TS,TENOR_MONTHS,ALPHA,BETA,RHO,NU");
        m.put("PR_SABR_QUOTE", "SCENARIO_ID,QUOTE_ID,FWD_RATE,STRIKE,EFF_EXPIRY_T,ALPHA,BETA,RHO,NU");
        return m;
    }

    private static String loadBasePure() throws Exception {
        StringBuilder sb = new StringBuilder();
        List<Path> files = Runfile.envList("PRICING_PROJECT_FILES").stream()
                .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                .toList();
        if (files.isEmpty()) {
            throw new IllegalStateException("PRICING_PROJECT_FILES must be provided by Bazel runfiles");
        }
        for (Path p : files) {
            sb.append(Files.readString(p)).append('\n');
        }
        return sb.toString();
    }

    private static String loadProjectPure(TestBackend backend) throws Exception {
        return loadBasePure() + """
                ###Connection
                RelationalDatabaseConnection pricing::TestConn
                {
                   %s
                }
                ###Runtime
                Runtime pricing::TestRuntime
                {
                   mappings: [ pricing::Mapping ];
                   connections: [ pricing::Store: [ environment: pricing::TestConn ] ];
                }
                """.formatted(backend.connectionBody());
    }

    private static String csvBlocks(Map<String, String> tableRows) {
        List<String> blocks = new ArrayList<>();
        for (var entry : TABLE_HEADERS.entrySet()) {
            String rows = tableRows.getOrDefault(entry.getKey(), "").strip();
            String block = "default\n" + entry.getKey() + "\n" + entry.getValue()
                    + (rows.isEmpty() ? "\n" : "\n" + rows + "\n");
            blocks.add(block);
        }
        return String.join("-\n", blocks);
    }

    /** MD_FIXING_TIME for a seed that gives none: one row per (index, fixing date) its coupons and daily observations
     *  name, by the date rule these fixtures were written to (their scenarios are valued at midnight UTC): a term fixing
     *  is known, and required, from the start of its fixing date; an overnight one from the start of the next day. The
     *  product's own times come from each index's convention (python: pricing.market.fixing_times). */
    private static Map<String, String> withFixingTimes(Map<String, String> tableRows) {
        if (tableRows.containsKey("MD_FIXING_TIME") || !tableRows.containsKey("PR_CASHFLOW")) {
            return tableRows;
        }
        Map<String, String> indexOf = new LinkedHashMap<>();
        java.util.TreeSet<String> rows = new java.util.TreeSet<>();
        for (String line : tableRows.get("PR_CASHFLOW").lines().map(String::trim).filter(l -> !l.isEmpty()).toList()) {
            String[] c = line.split(",", -1);
            if (c.length < 10 || c[6].isEmpty()) {
                continue;
            }
            indexOf.put(c[0] + "|" + c[1] + "|" + c[2], c[6]);
            if (c[9].matches("\\d{4}-\\d{2}-\\d{2}")) {
                rows.add(c[6] + "," + c[9] + "," + c[9] + " 00:00:00," + c[9] + " 00:00:00");
            }
        }
        for (String line : tableRows.getOrDefault("PR_OIS_OBS", "").lines().map(String::trim).filter(l -> !l.isEmpty()).toList()) {
            String[] o = line.split(",", -1);
            String index = o.length < 7 ? null : indexOf.get(o[0] + "|" + o[1] + "|" + o[2]);
            if (index == null || !o[6].matches("\\d{4}-\\d{2}-\\d{2}")) {
                continue;
            }
            String next = LocalDate.parse(o[6]).plusDays(1).toString();
            rows.add(index + "," + o[6] + "," + next + " 00:00:00," + next + " 00:00:00");
        }
        Map<String, String> seeded = new LinkedHashMap<>(tableRows);
        seeded.put("MD_FIXING_TIME", rows.isEmpty() ? "" : String.join("\n", rows) + "\n");
        return seeded;
    }

    /** PR_EXERCISE_EVENT for a seed whose swaption rows still carry a decision as their last column (how these
     *  fixtures were written): the decision becomes an event at the swaption's expiry, and the column is dropped. */
    private static Map<String, String> withExerciseEvents(Map<String, String> tableRows) {
        if (tableRows.containsKey("PR_EXERCISE_EVENT") || !tableRows.containsKey("PR_SWAPTION")) {
            return tableRows;
        }
        List<String> swaptions = new ArrayList<>();
        List<String> events = new ArrayList<>();
        for (String line : tableRows.get("PR_SWAPTION").lines().map(String::trim).filter(l -> !l.isEmpty()).toList()) {
            String[] c = line.split(",", -1);
            if (c.length != 15) {
                swaptions.add(line);
                continue;
            }
            swaptions.add(String.join(",", java.util.Arrays.copyOf(c, 14)));
            if (!c[14].isEmpty()) {
                events.add(c[0] + "," + c[4] + "," + c[14] + ",");
            }
        }
        Map<String, String> seeded = new LinkedHashMap<>(tableRows);
        seeded.put("PR_SWAPTION", swaptions.isEmpty() ? "" : String.join("\n", swaptions) + "\n");
        seeded.put("PR_EXERCISE_EVENT", events.isEmpty() ? "" : String.join("\n", events) + "\n");
        return seeded;
    }

    private static Lean.Result runSeeded(String basePure, TestBackend backend, Map<String, String> tableRows,
            String query) throws Exception {
        String escaped = csvBlocks(withExerciseEvents(withFixingTimes(tableRows))).replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n");
        String fullModel = basePure + """
                ###Connection
                RelationalDatabaseConnection pricing::TestConn
                {
                   store: pricing::Store;
                   type: %s;
                   specification: LocalH2
                   {
                      testDataSetupCSV: '%s';
                   };
                   auth: DefaultH2;
                }
                ###Runtime
                Runtime pricing::TestRuntime
                {
                   mappings: [ pricing::Mapping ];
                   connections: [ pricing::Store: [ environment: pricing::TestConn ] ];
                }
                """.formatted(backend.type(), escaped);
        try (Connection conn = backend.open()) {
            return Lean.run(fullModel, query, "pricing::TestRuntime", conn);
        }
    }

    @Test
    void testExactCurvesAntiDuplicationParSwapsMultiModelSharedScenariosAndCsa() throws Exception {
        TestBackend backend = backend();
        String basePure = loadBasePure();
        String fullModel = loadProjectPure(backend);

        assertTrue(com.legend.Compiler.compileErrors(fullModel).isEmpty(),
                () -> "projects/pricing must have zero compileErrors: " + com.legend.Compiler.compileErrors(fullModel));

        var ctx = com.legend.Compiler.compileModel(fullModel);
        String cfSql = com.legend.Compiler.query(ctx, "|pricing::cashflowPvs()")
                .executionPlan("pricing::TestRuntime").answerSql().statement();
        // Measured 2026-12-01 (DuckDB / SQLite / H2): 38,304 B / 40,341 B / 46,774 B; table names counted (a refusal's
        // message names PR_CASHFLOW once): PR_CASHFLOW=5, MM_CURVE_KNOT=4, PR_SCENARIO=7, PR_OIS_OBS=3. Down from
        // 68,000 B and 7/9/12/3 (a shrink): one set of discount-factor lookups, the lookups reading only a coupon's
        // last observed day and the coupon's value its whole history.
        // 2026-12-03, the fixing rule (the owner's ruling: a fixing is read from its time, required from the following
        // day): each fixing's time is joined for term coupons and for daily observations, the last observed day is
        // found by that rule (it reads PR_CASHFLOW for the coupon's index, in the lookups, which the query writes
        // twice: 5 to 7), and one more discount factor is looked up for days accrued but not yet published; the size
        // and the PR_CASHFLOW pins move up with it
        // 2026-12-04, one pin per database; it was 63,000 B for all three. DuckDB down to 54,500, SQLite
        // unchanged, H2 UP to 66,500: its statement measures 65,631 B on the H2 lane, where this test runs again
        // from that day (its line left the lane's floor).
        // Each pin is its database's measured size (2026-12-04), rounded up.
        assertSizePin(cfSql, backend, Map.of("DuckDB", 54_500, "SQLite", 63_000, "H2", 66_500));
        // 2026-12-03, pricing::discountFactorFacts: how many times the statement reads each table, a ceiling per
        // database at the measured count. A scan is the table's name directly after FROM or JOIN: a refusal's text that
        // names the table, or a column qualified by it, is not one (the earlier pins counted the name anywhere). The
        // lookup reads curves by MARKET_ID, so the statement reads PR_SCENARIO once less (9 to 8).
        // The size pin moves with it, 59,500 to 63,000: the cashflow keys are counted before the lookup and each refusal is
        // carried as text to where it is raised (measured DuckDB 52,628 to 53,481 B, SQLite 58,868 to 62,081 B).
        assertScanCeiling(cfSql, backend, "PR_CASHFLOW", Map.of("DuckDB", 6, "SQLite", 6, "H2", 6));
        assertScanCeiling(cfSql, backend, "MM_CURVE_KNOT", Map.of("DuckDB", 4, "SQLite", 4, "H2", 4));
        assertScanCeiling(cfSql, backend, "PR_SCENARIO", Map.of("DuckDB", 8, "SQLite", 8, "H2", 8));
        assertScanCeiling(cfSql, backend, "PR_OIS_OBS", Map.of("DuckDB", 3, "SQLite", 3, "H2", 3));
        assertEquals(2, fromClauseScans("select a.PR_T from s.PR_T a join \"PR_T\" b on a.x = b.PR_T where 'PR_T' = PR_T.y", "PR_T"),
                "a scan is the name after FROM or JOIN, never a column, a literal or a qualifier");

        // Two shared scenarios: BASE and UP_10BP
        String scenCsv = """
                BASE,2026-01-02,2026-01-02 00:00:00,BASE
                UP_10BP,2026-01-02,2026-01-02 00:00:00,UP_10BP""";

        // Knot dates: 6M (2026-07-03, t=182/365), 1Y (2027-01-02, t=1.0), 2Y (2028-01-02, t=2.0)
        LocalDate[] knotDates = {
                LocalDate.of(2026, 7, 3),
                LocalDate.of(2027, 1, 2),
                LocalDate.of(2028, 1, 2)
        };
        double[] usdOisBase = {0.040, 0.045, 0.050};
        double[] usdOisUp = {0.041, 0.046, 0.051};
        double[] usdEurCsaBase = {0.036, 0.041, 0.046};
        double[] usdEurCsaUp = {0.037, 0.042, 0.047};
        double[] usd3mBase = {0.043, 0.048, 0.053};
        double[] usd3mUp = {0.044, 0.049, 0.054};

        StringBuilder knots = new StringBuilder();
        StringBuilder dBind = new StringBuilder();
        StringBuilder iBind = new StringBuilder();
        for (String[] m : new String[][]{
                {"M_LOGLIN", "LOG_LINEAR_DF"},
                {"M_LINZERO", "LINEAR_ZERO"},
                {"M_LINDF", "LINEAR_DF"}
        }) {
            String mid = m[0];
            String method = m[1];
            appendCurve(knots, mid, "BASE", "USD_OIS", method, knotDates, usdOisBase);
            appendCurve(knots, mid, "UP_10BP", "USD_OIS", method, knotDates, usdOisUp);
            appendCurve(knots, mid, "BASE", "USD_DISC_EUR", method, knotDates, usdEurCsaBase);
            appendCurve(knots, mid, "UP_10BP", "USD_DISC_EUR", method, knotDates, usdEurCsaUp);
            appendCurve(knots, mid, "BASE", "USD_3M", method, knotDates, usd3mBase);
            appendCurve(knots, mid, "UP_10BP", "USD_3M", method, knotDates, usd3mUp);
            dBind.append(mid).append(",USD,USD,USD_OIS\n");
            dBind.append(mid).append(",USD,EUR,USD_DISC_EUR\n");
            iBind.append(mid).append(",USD-TERM-3M,USD_3M\n");
        }

        // Exact 1Y annual swap (par rate computed analytically per model on BASE) + dual-curve real-date swap + past coupon
        // Swap T_REAL: 2026-01-02 -> 2027-01-04 (ACT/360 fixed + 3M-like term index with obs lag & 25bp spread) + past settled coupon on 2025-12-31
        LocalDate d0 = LocalDate.of(2026, 1, 2);
        LocalDate d1 = LocalDate.of(2026, 7, 3);
        LocalDate d2 = LocalDate.of(2027, 1, 2);
        double dcf1 = 182.0 / 360.0;
        double dcf2 = 183.0 / 360.0;
        double obsDcf1 = 182.0 / 360.0;
        double obsDcf2 = 183.0 / 360.0;

        // Par fixed rate for 1Y semi-annual swap under M_LOGLIN BASE (USD/USD discount, USD_3M projection, 0 spread)
        double pPay1 = refDf(VAL_DATE, knotDates, usdOisBase, "LOG_LINEAR_DF", d1);
        double pPay2 = refDf(VAL_DATE, knotDates, usdOisBase, "LOG_LINEAR_DF", d2);
        double pProj0 = 1.0;
        double pProj1 = refDf(VAL_DATE, knotDates, usd3mBase, "LOG_LINEAR_DF", d1);
        double pProj2 = refDf(VAL_DATE, knotDates, usd3mBase, "LOG_LINEAR_DF", d2);
        double floatLegLogLin = 1_000_000.0 * (((pProj0 / pProj1 - 1.0) / obsDcf1) * dcf1 * pPay1
                + ((pProj1 / pProj2 - 1.0) / obsDcf2) * dcf2 * pPay2);
        double annuityLogLin = 1_000_000.0 * (dcf1 * pPay1 + dcf2 * pPay2);
        double parRateLogLin = floatLegLogLin / annuityLogLin;

        String cfsCsv = String.format(Locale.ROOT, """
                SWAP_PAR_LOGLIN,FIXED,0,USD,USD,FIXED,,2026-01-02,2026-07-03,,,,2026-07-03,%.16f,,1000000.0,%.16f,0.0,-1.0
                SWAP_PAR_LOGLIN,FIXED,1,USD,USD,FIXED,,2026-07-03,2027-01-02,,,,2027-01-02,%.16f,,1000000.0,%.16f,0.0,-1.0
                SWAP_PAR_LOGLIN,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2026-01-02,2026-07-03,2026-01-05,2026-01-02,2026-07-03,2026-07-03,%.16f,%.16f,1000000.0,0.0,0.0,1.0
                SWAP_PAR_LOGLIN,FLOAT,1,USD,USD,TERM_INDEX,USD-TERM-3M,2026-07-03,2027-01-02,2026-07-01,2026-07-03,2027-01-02,2027-01-02,%.16f,%.16f,1000000.0,0.0,0.0,1.0
                SWAP_DUAL_USD,FIXED,0,USD,USD,FIXED,,2025-10-02,2025-12-31,,,,2025-12-31,0.25,,1000000.0,0.99,0.0,-1.0
                SWAP_DUAL_USD,FIXED,1,USD,USD,FIXED,,2026-01-02,2026-10-02,,,,2026-10-02,0.75,,1000000.0,0.042,0.0,-1.0
                SWAP_DUAL_USD,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2026-01-02,2026-10-02,2026-01-05,2026-01-02,2026-10-02,2026-10-02,0.75,0.75,1000000.0,0.0,0.0025,1.0
                SWAP_DUAL_EURCSA,FIXED,0,USD,EUR,FIXED,,2026-01-02,2026-10-02,,,,2026-10-02,0.75,,1000000.0,0.042,0.0,-1.0
                SWAP_DUAL_EURCSA,FLOAT,0,USD,EUR,TERM_INDEX,USD-TERM-3M,2026-01-02,2026-10-02,2026-01-05,2026-01-02,2026-10-02,2026-10-02,0.75,0.75,1000000.0,0.0,0.0025,1.0
                """, dcf1, parRateLogLin, dcf2, parRateLogLin, dcf1, obsDcf1, dcf2, obsDcf2);

        Map<String, String> seeded = Map.of(
                "PR_SCENARIO", scenCsv,
                "MM_CURVE_KNOT", knots.toString(),
                "MM_DISCOUNT_BINDING", dBind.toString(),
                "MM_INDEX_BINDING", iBind.toString(),
                "PR_CASHFLOW", cfsCsv);

        // 1) Exact knot DFs, off-knot interpolation (9M = 2026-10-02), and after-last-knot extrapolation (3Y = 2029-01-02)
        //    AND duplicate target deduplication check (passing 2026-10-02 twice must yield DF, NOT DF^2).
        String dfTargetsQuery = """
                |#TDS{modelId, scenarioId, curveId, dStr
                M_LOGLIN, BASE, USD_OIS, 2026-07-03
                M_LOGLIN, BASE, USD_OIS, 2026-10-02
                M_LOGLIN, BASE, USD_OIS, 2026-10-02
                M_LOGLIN, BASE, USD_OIS, 2029-01-02
                M_LINZERO, BASE, USD_OIS, 2026-10-02
                M_LINDF, BASE, USD_OIS, 2026-10-02
                }#
                  ->project(~[modelId: r | $r.modelId, scenarioId: r | $r.scenarioId, curveId: r | $r.curveId, d: r | $r.dStr->parseDate()->cast(@StrictDate)])
                  ->pricing::curveDiscountFactors()
                  ->sort([~modelId->ascending(), ~d->ascending()])
                """;
        var dfRows = runSeeded(basePure, backend, seeded, dfTargetsQuery).rows();
        assertEquals(6, dfRows.size());
        // M_LINDF 9M
        assertEquals(refDf(VAL_DATE, knotDates, usdOisBase, "LINEAR_DF", LocalDate.of(2026, 10, 2)),
                ((Number) dfRows.get(0).get(4)).doubleValue(), 1e-13, "LINEAR_DF 9M off-knot");
        // M_LINZERO 9M
        assertEquals(refDf(VAL_DATE, knotDates, usdOisBase, "LINEAR_ZERO", LocalDate.of(2026, 10, 2)),
                ((Number) dfRows.get(1).get(4)).doubleValue(), 1e-13, "LINEAR_ZERO 9M off-knot");
        // M_LOGLIN 6M exact knot
        assertEquals(Math.exp(-0.040 * (182.0 / 365.0)),
                ((Number) dfRows.get(2).get(4)).doubleValue(), 1e-14, "LOG_LINEAR_DF exact knot");
        // M_LOGLIN 9M duplicated twice -> both rows equal exact DF (not DF^2!)
        double expected9mLogLin = refDf(VAL_DATE, knotDates, usdOisBase, "LOG_LINEAR_DF", LocalDate.of(2026, 10, 2));
        assertEquals(expected9mLogLin, ((Number) dfRows.get(3).get(4)).doubleValue(), 1e-13, "Duplicate target row 1");
        assertEquals(expected9mLogLin, ((Number) dfRows.get(4).get(4)).doubleValue(), 1e-13, "Duplicate target row 2 (not DF^2)");
        // M_LOGLIN 3Y after-last-knot flat zero extrapolation (1096 / 365 days at r=0.050)
        assertEquals(refDf(VAL_DATE, knotDates, usdOisBase, "LOG_LINEAR_DF", LocalDate.of(2029, 1, 2)),
                ((Number) dfRows.get(5).get(4)).doubleValue(), 1e-13, "3Y after-last-knot extrapolation");

        // 2) Full portfolio cashflowPvs() across 3 models x 2 shared scenarios x 3 trades
        var pvRows = runSeeded(basePure, backend, seeded,
                "pricing::cashflowPvs()->sort([~modelId->ascending(), ~scenarioId->ascending(), ~tradeId->ascending()])")
                .rows();
        assertEquals(18, pvRows.size(), "3 models x 2 scenarios x 3 trades = 18 rows");

        Map<String, Double> pvMap = new LinkedHashMap<>();
        for (var r : pvRows) {
            String key = r.get(0) + "|" + r.get(1) + "|" + r.get(2) + "|" + r.get(3) + "|" + r.get(4);
            pvMap.put(key, ((Number) r.get(5)).doubleValue());
        }

        // Par swap reprices to 0 under M_LOGLIN BASE
        assertEquals(0.0, pvMap.get("M_LOGLIN|BASE|SWAP_PAR_LOGLIN|USD|USD"), 1e-9, "Par swap repriced to 0");

        // Exact closed-form check for SWAP_DUAL_USD (past 2025-12-31 coupon excluded!) and SWAP_DUAL_EURCSA across all 3 models & both scenarios
        LocalDate pay9m = LocalDate.of(2026, 10, 2);
        for (String[] m : new String[][]{
                {"M_LOGLIN", "LOG_LINEAR_DF"},
                {"M_LINZERO", "LINEAR_ZERO"},
                {"M_LINDF", "LINEAR_DF"}
        }) {
            String mid = m[0];
            String method = m[1];
            for (String scen : List.of("BASE", "UP_10BP")) {
                double[] ois = scen.equals("BASE") ? usdOisBase : usdOisUp;
                double[] eurCsa = scen.equals("BASE") ? usdEurCsaBase : usdEurCsaUp;
                double[] proj = scen.equals("BASE") ? usd3mBase : usd3mUp;

                double pDiscUsd = refDf(VAL_DATE, knotDates, ois, method, pay9m);
                double pDiscEur = refDf(VAL_DATE, knotDates, eurCsa, method, pay9m);
                double pProj9m = refDf(VAL_DATE, knotDates, proj, method, pay9m);
                double fwd9m = (1.0 / pProj9m - 1.0) / 0.75;
                double couponDiff = 1_000_000.0 * ((fwd9m + 0.0025) - 0.042) * 0.75;

                assertEquals(couponDiff * pDiscUsd,
                        pvMap.get(mid + "|" + scen + "|SWAP_DUAL_USD|USD|USD"), 1e-8,
                        mid + " " + scen + " USD/USD");
                assertEquals(couponDiff * pDiscEur,
                        pvMap.get(mid + "|" + scen + "|SWAP_DUAL_EURCSA|USD|EUR"), 1e-8,
                        mid + " " + scen + " USD/EUR CSA");
            }
        }

        // Verify different curve models on the SAME scenario produce distinct NPVs (M_LOGLIN != M_LINDF)
        assertTrue(Math.abs(pvMap.get("M_LOGLIN|BASE|SWAP_DUAL_USD|USD|USD")
                - pvMap.get("M_LINDF|BASE|SWAP_DUAL_USD|USD|USD")) > 1e-3,
                "Challenger models over shared scenario must yield distinct NPVs");
    }

    @Test
    void testNamedRefusalsWithPositiveBaselineAcrossAllLanes() throws Exception {
        TestBackend backend = backend();
        String basePure = loadBasePure();

        String okScen = "BASE,2026-01-02,2026-01-02 00:00:00,BASE\n";
        String okKnots = """
                M1,BASE,USD_OIS,BASE,0,2026-07-03,0.040,LOG_LINEAR_DF
                M1,BASE,USD_OIS,BASE,1,2027-01-02,0.045,LOG_LINEAR_DF""";
        String okDBind = "M1,USD,USD,USD_OIS\n";
        String okIBind = "M1,USD-TERM-3M,USD_OIS\n";
        String okCf = "T1,FIXED,0,USD,USD,FIXED,,2026-01-02,2027-01-02,,,,2027-01-02,1.0,,1000000.0,0.04,0.0,-1.0\n";

        Map<String, String> okSeed = Map.of(
                "PR_SCENARIO", okScen,
                "MM_CURVE_KNOT", okKnots,
                "MM_DISCOUNT_BINDING", okDBind,
                "MM_INDEX_BINDING", okIBind,
                "PR_CASHFLOW", okCf);

        // Positive baseline
        var okRows = runSeeded(basePure, backend, okSeed, "pricing::cashflowPvs()").rows();
        assertEquals(1, okRows.size());
        assertEquals(-1_000_000.0 * 0.04 * Math.exp(-0.045), ((Number) okRows.get(0).get(5)).doubleValue(), 1e-9);

        // 1) MISSING_SCENARIO (querying BASE via curveDiscountFactors when BASE is absent from PR_SCENARIO)
        Map<String, String> missingScen = new LinkedHashMap<>(okSeed);
        missingScen.put("PR_SCENARIO", "OTHER,2026-01-02,2026-01-02 00:00:00,OTHER\n");
        assertRefused(() -> runSeeded(basePure, backend, missingScen,
                "|#TDS{modelId, scenarioId, curveId, dStr\nM1, BASE, USD_OIS, 2027-01-02\n}#->project(~[modelId: r | $r.modelId, scenarioId: r | $r.scenarioId, curveId: r | $r.curveId, d: r | $r.dStr->parseDate()->cast(@StrictDate)])->pricing::curveDiscountFactors()"),
                "MISSING_SCENARIO");

        // 2) MISSING_CURVE_KNOTS (scenario exists in PR_SCENARIO, knots absent for UP_10BP)
        Map<String, String> missingKnots = new LinkedHashMap<>(okSeed);
        missingKnots.put("PR_SCENARIO", "BASE,2026-01-02,2026-01-02 00:00:00,BASE\nUP_10BP,2026-01-02,2026-01-02 00:00:00,UP_10BP\n");
        assertRefused(() -> runSeeded(basePure, backend, missingKnots, "pricing::cashflowPvs()"),
                "MISSING_CURVE_KNOTS: model M1, scenario UP_10BP, curve USD_OIS, for T1/FIXED/0");

        // 2b) the lookup itself never fails: asked a good key, an unknown scenario and an unknown curve in one call,
        // it answers all three, each with its discount factor or its named refusal as data
        var facts = runSeeded(basePure, backend, okSeed, """
                |#TDS{modelId, scenarioId, curveId, dStr
                M1, BASE, USD_OIS, 2027-01-02
                M1, NOWHERE, USD_OIS, 2027-01-02
                M1, BASE, NO_CURVE, 2027-01-02
                }#->project(~[modelId: r | $r.modelId, scenarioId: r | $r.scenarioId, curveId: r | $r.curveId, d: r | $r.dStr->parseDate()->cast(@StrictDate)])
                ->pricing::discountFactorFacts()""").rows();
        assertEquals(3, facts.size());
        Map<String, List<Object>> factsByKey = new LinkedHashMap<>();
        for (var row : facts) {
            factsByKey.put(row.get(1) + "/" + row.get(2), row);
        }
        assertEquals(Math.exp(-0.045), ((Number) factsByKey.get("BASE/USD_OIS").get(4)).doubleValue(), 1e-12);
        assertEquals(null, factsByKey.get("BASE/USD_OIS").get(5));
        assertEquals(null, factsByKey.get("NOWHERE/USD_OIS").get(4));
        assertEquals("MISSING_SCENARIO: scenario NOWHERE", factsByKey.get("NOWHERE/USD_OIS").get(5));
        assertEquals(null, factsByKey.get("BASE/NO_CURVE").get(4));
        assertEquals("MISSING_CURVE_KNOTS: model M1, scenario BASE, curve NO_CURVE", factsByKey.get("BASE/NO_CURVE").get(5));

        // 3) CURVE_KNOT_INVALID: knotDate <= valuationDate, duplicate knotDate
        Map<String, String> pastKnot = new LinkedHashMap<>(okSeed);
        pastKnot.put("MM_CURVE_KNOT", "M1,BASE,USD_OIS,BASE,0,2026-01-02,0.040,LOG_LINEAR_DF\n");
        assertRefused(() -> runSeeded(basePure, backend, pastKnot, "pricing::cashflowPvs()"), "CURVE_KNOT_INVALID");

        Map<String, String> dupKnotDate = new LinkedHashMap<>(okSeed);
        dupKnotDate.put("MM_CURVE_KNOT", """
                M1,BASE,USD_OIS,BASE,0,2026-07-03,0.040,LOG_LINEAR_DF
                M1,BASE,USD_OIS,BASE,1,2026-07-03,0.045,LOG_LINEAR_DF""");
        assertRefused(() -> runSeeded(basePure, backend, dupKnotDate, "pricing::cashflowPvs()"), "CURVE_KNOT_INVALID");


        // 4) MISSING_DISCOUNT_BINDING (wrong currency binding, empty bindings with knots, empty bindings & knots, second model without binding)
        Map<String, String> missingDBind = new LinkedHashMap<>(okSeed);
        missingDBind.put("MM_DISCOUNT_BINDING", "M1,EUR,EUR,EUR_OIS\n");
        assertRefused(() -> runSeeded(basePure, backend, missingDBind, "pricing::cashflowPvs()"),
                "MISSING_DISCOUNT_BINDING");

        Map<String, String> emptyDBindWithKnots = new LinkedHashMap<>(okSeed);
        emptyDBindWithKnots.put("MM_DISCOUNT_BINDING", "");
        assertRefused(() -> runSeeded(basePure, backend, emptyDBindWithKnots, "pricing::cashflowPvs()"),
                "MISSING_DISCOUNT_BINDING");

        Map<String, String> emptyDBindNoKnots = new LinkedHashMap<>(okSeed);
        emptyDBindNoKnots.put("MM_DISCOUNT_BINDING", "");
        emptyDBindNoKnots.put("MM_CURVE_KNOT", "");
        emptyDBindNoKnots.put("MM_INDEX_BINDING", "");
        assertRefused(() -> runSeeded(basePure, backend, emptyDBindNoKnots, "pricing::cashflowPvs()"),
                "MISSING_DISCOUNT_BINDING");

        Map<String, String> secondModelNoDBind = new LinkedHashMap<>(okSeed);
        secondModelNoDBind.put("MM_CURVE_KNOT", okKnots + "\nM2,BASE,USD_OIS,BASE,0,2026-07-03,0.042,LOG_LINEAR_DF\n");
        assertRefused(() -> runSeeded(basePure, backend, secondModelNoDBind, "pricing::cashflowPvs()"),
                "MISSING_DISCOUNT_BINDING");

        // 5) MISSING_INDEX_BINDING
        Map<String, String> missingIBind = new LinkedHashMap<>(okSeed);
        missingIBind.put("PR_CASHFLOW",
                "T1,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2026-01-02,2027-01-02,2026-01-05,2026-01-02,2027-01-02,2027-01-02,1.0,1.0,1000000.0,0.0,0.0,1.0\n");
        missingIBind.put("MM_INDEX_BINDING", "");
        assertRefused(() -> runSeeded(basePure, backend, missingIBind, "pricing::cashflowPvs()"),
                "MISSING_INDEX_BINDING");

        // 6) MISSING_FIXING (seasoned TERM_INDEX with fixingDate <= valuationDate)
        Map<String, String> seasonedFloat = new LinkedHashMap<>(okSeed);
        seasonedFloat.put("PR_CASHFLOW",
                "T1,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2025-10-02,2026-04-02,2025-10-01,2025-10-02,2026-04-02,2026-04-02,0.5,0.5,1000000.0,0.0,0.0,1.0\n");
        assertRefused(() -> runSeeded(basePure, backend, seasonedFloat, "pricing::cashflowPvs()"), "MISSING_FIXING");

        // 6b) INVALID_CASHFLOW (unseasoned TERM_INDEX whose observation period started before valuationDate)
        Map<String, String> pastStartUnseasonedFloat = new LinkedHashMap<>(okSeed);
        pastStartUnseasonedFloat.put("PR_CASHFLOW",
                "T1,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2025-12-01,2026-03-01,2026-01-10,2025-12-01,2026-03-01,2026-03-01,0.25,0.25,1000000.0,0.0,0.0,1.0\n");
        assertRefused(() -> runSeeded(basePure, backend, pastStartUnseasonedFloat, "pricing::cashflowPvs()"),
                "INVALID_CASHFLOW");

        // 6c) INVALID_CASHFLOW (unseasoned FRA whose observation period started before valuationDate; never priced at 0)
        Map<String, String> pastStartUnseasonedFra = new LinkedHashMap<>(okSeed);
        pastStartUnseasonedFra.put("PR_CASHFLOW",
                "T1,FRA,0,USD,USD,FRA,USD-TERM-3M,2025-12-01,2026-03-01,2026-01-10,2025-12-01,2026-03-01,2026-03-01,0.25,0.25,1000000.0,0.04,0.0,1.0\n");
        assertRefused(() -> runSeeded(basePure, backend, pastStartUnseasonedFra, "pricing::cashflowPvs()"),
                "INVALID_CASHFLOW");

        // 7) INVALID_CASHFLOW (non-positive dcf)
        Map<String, String> badCf = new LinkedHashMap<>(okSeed);
        badCf.put("PR_CASHFLOW", "T1,FIXED,0,USD,USD,FIXED,,2026-01-02,2027-01-02,,,,2027-01-02,0.0,,1000000.0,0.04,0.0,-1.0\n");
        assertRefused(() -> runSeeded(basePure, backend, badCf, "pricing::cashflowPvs()"), "INVALID_CASHFLOW");

        // 8) Unknown enum codes (INTERP_METHOD / COUPON_TYPE) refused by EnumerationMapping
        Map<String, String> badInterp = new LinkedHashMap<>(okSeed);
        badInterp.put("MM_CURVE_KNOT", "M1,BASE,USD_OIS,BASE,0,2026-07-03,0.040,LOGLINEAR\n");
        assertThrows(Exception.class, () -> runSeeded(basePure, backend, badInterp, "pricing::cashflowPvs()"),
                "Unknown INTERP_METHOD must fail");

        Map<String, String> badCoupon = new LinkedHashMap<>(okSeed);
        badCoupon.put("PR_CASHFLOW", "T1,FIXED,0,USD,USD,UNKNOWN_CPN,,2026-01-02,2027-01-02,,,,2027-01-02,1.0,,1000000.0,0.04,0.0,-1.0\n");
        assertThrows(Exception.class, () -> runSeeded(basePure, backend, badCoupon, "pricing::cashflowPvs()"),
                "Unknown COUPON_TYPE must fail");

        // 9) INVALID_CASHFLOW for payReceive != +/-1 (0.0 and 2.0)
        for (String badPayRec : List.of("0.0", "2.0")) {
            Map<String, String> badPr = new LinkedHashMap<>(okSeed);
            badPr.put("PR_CASHFLOW",
                    "T1,FIXED,0,USD,USD,FIXED,,2026-01-02,2027-01-02,,,,2027-01-02,1.0,,1000000.0,0.04,0.0," + badPayRec + "\n");
            assertRefused(() -> runSeeded(basePure, backend, badPr, "pricing::cashflowPvs()"), "INVALID_CASHFLOW");
        }

        // 10) Duplicate PK rows refused across all PR_* tables (DDL PK violation on SQL tables or DUPLICATE_KEY / CURVE_KNOT_INVALID in Pure)
        Map<String, String> dupCf = new LinkedHashMap<>(okSeed);
        dupCf.put("PR_CASHFLOW", okCf + okCf);
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupCf, "pricing::cashflowPvs()"));

        Map<String, String> dupDBind = new LinkedHashMap<>(okSeed);
        dupDBind.put("MM_DISCOUNT_BINDING", okDBind + "M1,USD,USD,USD_OTHER\n");
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupDBind, "pricing::cashflowPvs()"));

        Map<String, String> dupIBind = new LinkedHashMap<>(okSeed);
        dupIBind.put("PR_CASHFLOW",
                "T1,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2026-01-02,2027-01-02,2026-01-05,2026-01-02,2027-01-02,2027-01-02,1.0,1.0,1000000.0,0.0,0.0,1.0\n");
        dupIBind.put("MM_INDEX_BINDING", okIBind + "M1,USD-TERM-3M,USD_OIS\n");
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupIBind, "pricing::cashflowPvs()"));

        Map<String, String> dupScen = new LinkedHashMap<>(okSeed);
        dupScen.put("PR_SCENARIO", okScen + okScen);
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupScen, "pricing::cashflowPvs()"));

        Map<String, String> dupKnotIdx = new LinkedHashMap<>(okSeed);
        dupKnotIdx.put("MM_CURVE_KNOT", """
                M1,BASE,USD_OIS,BASE,0,2026-07-03,0.040,LOG_LINEAR_DF
                M1,BASE,USD_OIS,BASE,0,2027-01-02,0.045,LOG_LINEAR_DF""");
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupKnotIdx, "pricing::cashflowPvs()"));

        // 11) Hand-computed fixed + floating swap on a flat 5% continuous zero curve (exact exp(-0.05 * days/365))
        Map<String, String> handSeed = new LinkedHashMap<>();
        handSeed.put("PR_SCENARIO", "BASE,2026-01-02,2026-01-02 00:00:00,BASE\n");
        handSeed.put("MM_CURVE_KNOT", """
                M1,BASE,USD_OIS,BASE,0,2026-07-03,0.05,LOG_LINEAR_DF
                M1,BASE,USD_OIS,BASE,1,2027-01-02,0.05,LOG_LINEAR_DF""");
        handSeed.put("MM_DISCOUNT_BINDING", okDBind);
        handSeed.put("MM_INDEX_BINDING", okIBind);
        handSeed.put("PR_CASHFLOW", """
                HAND_SWAP,FIXED,0,USD,USD,FIXED,,2026-01-02,2027-01-02,,,,2027-01-02,1.0,,1000000.0,0.045,0.0,-1.0
                HAND_SWAP,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2026-01-02,2027-01-02,2026-01-05,2026-01-02,2027-01-02,2027-01-02,1.0,1.0,1000000.0,0.0,0.002,1.0
                """);
        var handRows = runSeeded(basePure, backend, handSeed, "pricing::cashflowPvs()").rows();
        assertEquals(1, handRows.size());
        double p1y = Math.exp(-0.05 * 365.0 / 365.0);
        double floatRate = (1.0 / p1y - 1.0) + 0.002;
        double expectedHandNpv = 1_000_000.0 * (floatRate - 0.045) * 1.0 * p1y;
        assertEquals(expectedHandNpv, ((Number) handRows.get(0).get(5)).doubleValue(), 1e-8);
    }

    @Test
    void testSeasonedFixingsAndOisCompoundingAcrossAllLanes() throws Exception {
        TestBackend backend = backend();
        String basePure = loadBasePure();

        LocalDate[] knotDates = {LocalDate.of(2026, 7, 3), LocalDate.of(2027, 1, 2)};
        double[] rates = {0.040, 0.045};
        StringBuilder knots = new StringBuilder();
        appendCurve(knots, "M1", "BASE", "USD_OIS", "LOG_LINEAR_DF", knotDates, rates);

        String fixingsCsv = """
                USD-TERM-3M,2025-12-30,0.0425
                USD-SOFR,2025-12-31,0.0410
                USD-SOFR,2026-01-01,0.0415
                """;
        // the coupon's whole daily schedule (observation rows are contract facts; a missing one is MISSING_FIXING):
        // 2025-12-31 -> 2026-04-02, fixing on the accrual day, weekends only
        String oisObsCsv = String.join("\n",
                oisScheduleRows("OIS_PARTIAL", "FLOAT", 0, LocalDate.of(2025, 12, 31), LocalDate.of(2026, 4, 2), 0, Set.of())) + "\n";
        // T1: seasoned TERM_INDEX (fixingDate 2025-12-30 <= valDate 2026-01-02), spread +0.001
        // T2: purely future OIS_COMPOUNDED (obsStart 2026-01-02 -> 2026-07-03), telescopes (dfStart/dfEnd - 1)/obsDcf
        // T3: partially seasoned OIS_COMPOUNDED (obsStart 2025-12-31 < valDate 2026-01-02 < obsEnd 2026-04-02)
        String cfsCsv = """
                TERM_SEAS,FLOAT,0,USD,USD,TERM_INDEX,USD-TERM-3M,2026-01-02,2026-04-02,2025-12-30,2026-01-02,2026-04-02,2026-04-02,0.25,0.25,1000000.0,0.0,0.001,1.0
                OIS_FUT,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-01-02,2026-07-03,,2026-01-02,2026-07-03,2026-07-03,0.5,0.5,1000000.0,0.0,0.0,1.0
                OIS_PARTIAL,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2025-12-31,2026-04-02,,2025-12-31,2026-04-02,2026-04-02,0.2555555555555556,0.2555555555555556,1000000.0,0.0,0.0005,1.0
                """;

        Map<String, String> seeded = new LinkedHashMap<>();
        seeded.put("PR_SCENARIO", "BASE,2026-01-02,2026-01-02 00:00:00,BASE\n");
        seeded.put("MM_CURVE_KNOT", knots.toString());
        seeded.put("MM_DISCOUNT_BINDING", "M1,USD,USD,USD_OIS\n");
        seeded.put("MM_INDEX_BINDING", "M1,USD-TERM-3M,USD_OIS\nM1,USD-SOFR,USD_OIS\n");
        seeded.put("PR_CASHFLOW", cfsCsv);
        seeded.put("MD_FIXING", fixingsCsv);
        seeded.put("PR_OIS_OBS", oisObsCsv);

        var rows = runSeeded(basePure, backend, seeded, "pricing::cashflowPvs()").rows();
        Map<String, Double> pvByTrade = new LinkedHashMap<>();
        for (var r : rows) {
            pvByTrade.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }

        double pApr2 = refDf(VAL_DATE, knotDates, rates, "LOG_LINEAR_DF", LocalDate.of(2026, 4, 2));
        double pJul3 = refDf(VAL_DATE, knotDates, rates, "LOG_LINEAR_DF", LocalDate.of(2026, 7, 3));

        double expectedTermSeas = 1_000_000.0 * (0.0425 + 0.001) * 0.25 * pApr2;
        double expectedOisFut = 1_000_000.0 * (((1.0 / pJul3) - 1.0) / 0.5) * 0.5 * pJul3;
        double realized = (1.0 + 0.0410 / 360.0) * (1.0 + 0.0415 / 360.0);
        double obsDcfP = 92.0 / 360.0;
        double expectedOisPartial = 1_000_000.0 * (((realized * (1.0 / pApr2) - 1.0) / obsDcfP) + 0.0005) * obsDcfP * pApr2;

        assertEquals(expectedTermSeas, pvByTrade.get("TERM_SEAS"), 1e-8);
        assertEquals(expectedOisFut, pvByTrade.get("OIS_FUT"), 1e-8);
        assertEquals(expectedOisPartial, pvByTrade.get("OIS_PARTIAL"), 1e-8);

        // Missing historical OIS fixing must fail loudly with MISSING_FIXING
        Map<String, String> missingOisFixing = new LinkedHashMap<>(seeded);
        missingOisFixing.put("MD_FIXING", "USD-TERM-3M,2025-12-30,0.0425\nUSD-SOFR,2025-12-31,0.0410\n");
        assertRefused(() -> runSeeded(basePure, backend, missingOisFixing, "pricing::cashflowPvs()"), "MISSING_FIXING");

        // Seasoned OIS with zero historical PR_OIS_OBS rows (< valuationDate) must fail loudly with MISSING_FIXING
        Map<String, String> missingOisObs = new LinkedHashMap<>(seeded);
        missingOisObs.put("PR_OIS_OBS", "");
        assertRefused(() -> runSeeded(basePure, backend, missingOisObs, "pricing::cashflowPvs()"), "MISSING_FIXING");

        // O1 (lookback without shift, stubStart > valDate), O1 (lockout inside window -> F_proj = 1.0),
        // O2 (Saturday valuation across long weekend), O3 (deleted first/middle/last realized obs row),
        // and P2 (duplicate MD_FIXING / PR_OIS_OBS).
        LocalDate valLookback = LocalDate.of(2026, 1, 8);
        LocalDate[] lbKnots = {LocalDate.of(2026, 7, 8), LocalDate.of(2027, 1, 8)};
        StringBuilder lbKnotCsv = new StringBuilder();
        appendCurve(lbKnotCsv, "M1", "BASE", "USD_OIS", "LOG_LINEAR_DF", lbKnots, rates);

        String lbFixings = """
                USD-SOFR,2025-12-30,0.0410
                USD-SOFR,2025-12-31,0.0415
                USD-SOFR,2026-01-02,0.0420
                USD-SOFR,2026-01-05,0.0425
                USD-SOFR,2026-01-06,0.0430
                USD-SOFR,2026-01-07,0.0435
                """;
        // OIS_LB: 2026-01-05 -> 2026-04-06 with lookback-no-shift extending accrualEnd to 2026-01-12 (> valDate 2026-01-08)
        // OIS_LOCK: 2026-01-05 -> 2026-01-12 with lockout so all 5 rows fix <= 2026-01-07 (< valDate 2026-01-08), stubStart == obsEnd
        List<String> lbSchedule = oisScheduleRows("OIS_LB", "FLOAT", 0, LocalDate.of(2026, 1, 5), LocalDate.of(2026, 4, 6), 3,
                Set.of(LocalDate.of(2026, 1, 1)));
        String lbObs = String.join("\n", lbSchedule) + "\n" + """
                OIS_LOCK,FLOAT,0,0,2026-01-05,2026-01-06,2026-01-05,0.002777777777777778
                OIS_LOCK,FLOAT,0,1,2026-01-06,2026-01-07,2026-01-06,0.002777777777777778
                OIS_LOCK,FLOAT,0,2,2026-01-07,2026-01-08,2026-01-07,0.002777777777777778
                OIS_LOCK,FLOAT,0,3,2026-01-08,2026-01-09,2026-01-07,0.002777777777777778
                OIS_LOCK,FLOAT,0,4,2026-01-09,2026-01-12,2026-01-07,0.008333333333333333
                """;
        String lbCfs = """
                OIS_LB,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-01-05,2026-04-06,,2026-01-05,2026-04-06,2026-04-06,0.2527777777777778,0.2527777777777778,1000000.0,0.0,0.0,1.0
                OIS_LOCK,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-01-05,2026-01-12,,2026-01-05,2026-01-12,2026-01-12,0.019444444444444445,0.019444444444444445,1000000.0,0.0,0.0,1.0
                """;
        Map<String, String> lbSeed = new LinkedHashMap<>();
        lbSeed.put("PR_SCENARIO", "BASE,2026-01-08,2026-01-08 00:00:00,BASE\n");
        lbSeed.put("MM_CURVE_KNOT", lbKnotCsv.toString());
        lbSeed.put("MM_DISCOUNT_BINDING", "M1,USD,USD,USD_OIS\n");
        lbSeed.put("MM_INDEX_BINDING", "M1,USD-SOFR,USD_OIS\n");
        lbSeed.put("PR_CASHFLOW", lbCfs);
        lbSeed.put("MD_FIXING", lbFixings);
        lbSeed.put("PR_OIS_OBS", lbObs);

        var lbRows = runSeeded(basePure, backend, lbSeed, "pricing::cashflowPvs()").rows();
        Map<String, Double> lbMap = new LinkedHashMap<>();
        for (var r : lbRows) {
            lbMap.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }
        double pJan12 = refDf(valLookback, lbKnots, rates, "LOG_LINEAR_DF", LocalDate.of(2026, 1, 12));
        double pJan13 = refDf(valLookback, lbKnots, rates, "LOG_LINEAR_DF", LocalDate.of(2026, 1, 13));
        double pApr6 = refDf(valLookback, lbKnots, rates, "LOG_LINEAR_DF", LocalDate.of(2026, 4, 6));
        // realised through 2026-01-13: the 01-12 -> 01-13 accrual fixed on 01-07 (0.0435), before the valuation date;
        // the old fixture left that row out and the curve projected it (review S3, 2026-12-01)
        double lbReal = (1.0 + 0.0410 / 360.0) * (1.0 + 0.0415 / 360.0) * (1.0 + 0.0420 / 360.0)
                * (1.0 + 0.0425 / 360.0) * (1.0 + 0.0430 * 3.0 / 360.0) * (1.0 + 0.0435 / 360.0);
        double expectedLb = 1_000_000.0 * (lbReal * (pJan13 / pApr6) - 1.0) * pApr6;
        double lockReal = (1.0 + 0.0425 / 360.0) * (1.0 + 0.0430 / 360.0) * (1.0 + 0.0435 / 360.0)
                * (1.0 + 0.0435 / 360.0) * (1.0 + 0.0435 * 3.0 / 360.0);
        double expectedLock = 1_000_000.0 * (lockReal - 1.0) * pJan12;
        assertEquals(expectedLb, lbMap.get("OIS_LB"), 1e-7);
        assertEquals(expectedLock, lbMap.get("OIS_LOCK"), 1e-7);

        // O2: Saturday valuation (2026-01-17) over MLK weekend [2026-01-16, 2026-01-20)
        LocalDate valSat = LocalDate.of(2026, 1, 17);
        LocalDate[] satKnots = {LocalDate.of(2026, 7, 17), LocalDate.of(2027, 1, 17)};
        StringBuilder satKnotCsv = new StringBuilder();
        appendCurve(satKnotCsv, "M1", "BASE", "USD_OIS", "LOG_LINEAR_DF", satKnots, rates);
        Map<String, String> satSeed = new LinkedHashMap<>(lbSeed);
        satSeed.put("PR_SCENARIO", "BASE,2026-01-17,2026-01-17 00:00:00,BASE\n");
        satSeed.put("MM_CURVE_KNOT", satKnotCsv.toString());
        satSeed.put("MD_FIXING", "USD-SOFR,2026-01-15,0.0410\nUSD-SOFR,2026-01-16,0.0420\n");
        satSeed.put("PR_OIS_OBS", String.join("\n",
                oisScheduleRows("OIS_SAT", "FLOAT", 0, LocalDate.of(2026, 1, 15), LocalDate.of(2026, 4, 15), 0,
                        Set.of(LocalDate.of(2026, 1, 19)))) + "\n");
        satSeed.put("PR_CASHFLOW",
                "OIS_SAT,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-01-15,2026-04-15,,2026-01-15,2026-04-15,2026-04-15,0.25,0.25,1000000.0,0.0,0.0,1.0\n");
        var satRows = runSeeded(basePure, backend, satSeed, "pricing::cashflowPvs()").rows();
        assertEquals(1, satRows.size());
        double pJan20 = refDf(valSat, satKnots, rates, "LOG_LINEAR_DF", LocalDate.of(2026, 1, 20));
        double pApr15 = refDf(valSat, satKnots, rates, "LOG_LINEAR_DF", LocalDate.of(2026, 4, 15));
        double satReal = (1.0 + 0.0410 / 360.0) * (1.0 + 0.0420 * 4.0 / 360.0);
        double expectedSat = 1_000_000.0 * (satReal * (pJan20 / pApr15) - 1.0) * pApr15;
        assertEquals(expectedSat, ((Number) satRows.get(0).get(5)).doubleValue(), 1e-7);

        // O3 and S3: a schedule with any row missing fails with MISSING_FIXING -- the first, a middle or the last
        // realised row (0, 1, 5: 01-12 -> 01-13 fixes 01-07), and a future row too (10), whose fixing is not known yet
        for (int dropIdx : new int[]{0, 1, 5, 10}) {
            StringBuilder kept = new StringBuilder();
            for (int k = 0; k < lbSchedule.size(); k++) {
                if (k != dropIdx) {
                    kept.append(lbSchedule.get(k)).append('\n');
                }
            }
            Map<String, String> dropped = new LinkedHashMap<>(lbSeed);
            dropped.put("PR_OIS_OBS", kept.toString() + String.join("\n", lbObs.lines().filter(l -> l.trim().startsWith("OIS_LOCK")).toList()) + "\n");
            assertRefused(() -> runSeeded(basePure, backend, dropped, "pricing::cashflowPvs()"), "MISSING_FIXING");
        }

        // P2: duplicate MD_FIXING / PR_OIS_OBS PK refused
        Map<String, String> dupFix = new LinkedHashMap<>(satSeed);
        dupFix.put("MD_FIXING", satSeed.get("MD_FIXING") + "USD-SOFR,2026-01-15,0.0999\n");
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupFix, "pricing::cashflowPvs()"));
        Map<String, String> dupObs = new LinkedHashMap<>(satSeed);
        dupObs.put("PR_OIS_OBS", satSeed.get("PR_OIS_OBS")
                + "OIS_SAT,FLOAT,0,0,2026-01-15,2026-01-16,2026-01-15,0.002777777777777778\n");
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupObs, "pricing::cashflowPvs()"));
    }

    @Test
    void testFraNotionalExchangeAndXccyReportingCcyAcrossAllLanes() throws Exception {
        TestBackend backend = backend();
        String basePure = loadBasePure();

        LocalDate[] knotDates = {LocalDate.of(2026, 7, 3), LocalDate.of(2027, 1, 2)};
        double[] usdRates = {0.042, 0.045};
        double[] eurDiscUsdRates = {0.028, 0.030};
        double[] eurEstRates = {0.031, 0.033};
        StringBuilder knots = new StringBuilder();
        appendCurve(knots, "M1", "BASE", "USD_OIS", "LOG_LINEAR_DF", knotDates, usdRates);
        appendCurve(knots, "M1", "BASE", "EUR_DISC_USD", "LOG_LINEAR_DF", knotDates, eurDiscUsdRates);
        appendCurve(knots, "M1", "BASE", "EUR_ESTR", "LOG_LINEAR_DF", knotDates, eurEstRates);

        // 1) Unseasoned FRA: 2026-04-02 -> 2026-07-03 (advance payDate 2026-04-02)
        // 2) Seasoned advance-settled FRA: fixingDate 2025-12-31 <= valDate 2026-01-02, accrualStart=payDate=2026-01-06, fixing=0.048
        // 3) USD/EUR dual-CSA XCCY swap (csa=USD): initial/final NOTIONAL_EXCHANGE + coupons (with USD spread +15bp), converted to USD
        String cfsCsv = """
                FRA_FUT,FRA,0,USD,USD,FRA,USD-TERM-3M,2026-04-02,2026-07-03,2026-03-31,2026-04-02,2026-07-03,2026-04-02,0.2555555555555556,0.2555555555555556,1000000.0,0.040,0.0,1.0
                FRA_SEAS,FRA,0,USD,USD,FRA,USD-TERM-3M,2026-01-06,2026-04-06,2025-12-31,2026-01-06,2026-04-06,2026-01-06,0.25,0.25,1000000.0,0.040,0.0,1.0
                XCCY_1,NOTIONAL_X_INIT_USD,0,USD,USD,NOTIONAL_EXCHANGE,,2026-01-06,2026-01-06,,,,2026-01-06,0.0,,1080000.0,0.0,0.0,-1.0
                XCCY_1,NOTIONAL_X_MAT_USD,1,USD,USD,NOTIONAL_EXCHANGE,,2027-01-02,2027-01-02,,,,2027-01-02,0.0,,1080000.0,0.0,0.0,1.0
                XCCY_1,USD_OIS,2,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-01-06,2027-01-02,,2026-01-06,2027-01-02,2027-01-02,1.0,1.0,1080000.0,0.0,0.0015,1.0
                XCCY_1,NOTIONAL_X_INIT_EUR,3,EUR,USD,NOTIONAL_EXCHANGE,,2026-01-06,2026-01-06,,,,2026-01-06,0.0,,1000000.0,0.0,0.0,1.0
                XCCY_1,NOTIONAL_X_MAT_EUR,4,EUR,USD,NOTIONAL_EXCHANGE,,2027-01-02,2027-01-02,,,,2027-01-02,0.0,,1000000.0,0.0,0.0,-1.0
                XCCY_1,EUR_OIS,5,EUR,USD,OIS_COMPOUNDED,EUR-ESTR,2026-01-06,2027-01-02,,2026-01-06,2027-01-02,2027-01-02,1.0,1.0,1000000.0,0.0,0.002,-1.0
                """;

        Map<String, String> seeded = new LinkedHashMap<>();
        seeded.put("PR_SCENARIO", "BASE,2026-01-02,2026-01-02 00:00:00,BASE\n");
        seeded.put("MM_CURVE_KNOT", knots.toString());
        seeded.put("MM_DISCOUNT_BINDING", "M1,USD,USD,USD_OIS\nM1,EUR,USD,EUR_DISC_USD\n");
        seeded.put("MM_INDEX_BINDING", "M1,USD-TERM-3M,USD_OIS\nM1,USD-SOFR,USD_OIS\nM1,EUR-ESTR,EUR_ESTR\n");
        seeded.put("MD_FIXING", "USD-TERM-3M,2025-12-31,0.048\n");
        seeded.put("MM_FX_TODAY", "M1,BASE,EUR,1.08\nM1,BASE,USD,1.0\n");
        seeded.put("PR_CASHFLOW", cfsCsv);

        var ccyRows = runSeeded(basePure, backend, seeded, "pricing::tradePvsInCcy('USD')").rows();
        Map<String, Double> npvMap = new LinkedHashMap<>();
        for (var r : ccyRows) {
            npvMap.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }

        double pApr2 = refDf(VAL_DATE, knotDates, usdRates, "LOG_LINEAR_DF", LocalDate.of(2026, 4, 2));
        double pJul3 = refDf(VAL_DATE, knotDates, usdRates, "LOG_LINEAR_DF", LocalDate.of(2026, 7, 3));
        double pJan6 = refDf(VAL_DATE, knotDates, usdRates, "LOG_LINEAR_DF", LocalDate.of(2026, 1, 6));
        double pMat = refDf(VAL_DATE, knotDates, usdRates, "LOG_LINEAR_DF", LocalDate.of(2027, 1, 2));

        double fraDcf = 0.2555555555555556;
        double fwdFra = ((pApr2 / pJul3) - 1.0) / fraDcf;
        double expectedFraFut = 1_000_000.0 * ((fwdFra - 0.040) * fraDcf / (1.0 + fwdFra * fraDcf)) * pApr2;
        double expectedFraSeas = 1_000_000.0 * ((0.048 - 0.040) * 0.25 / (1.0 + 0.048 * 0.25)) * pJan6;

        double pEurInit = refDf(VAL_DATE, knotDates, eurDiscUsdRates, "LOG_LINEAR_DF", LocalDate.of(2026, 1, 6));
        double pEurMat = refDf(VAL_DATE, knotDates, eurDiscUsdRates, "LOG_LINEAR_DF", LocalDate.of(2027, 1, 2));
        double pEurEstS = refDf(VAL_DATE, knotDates, eurEstRates, "LOG_LINEAR_DF", LocalDate.of(2026, 1, 6));
        double pEurEstE = refDf(VAL_DATE, knotDates, eurEstRates, "LOG_LINEAR_DF", LocalDate.of(2027, 1, 2));

        double usdOisRate = ((pJan6 / pMat) - 1.0) + 0.0015;
        double usdLeg = 1_080_000.0 * (-pJan6 + pMat + usdOisRate * pMat);
        double eurOisRate = (pEurEstS / pEurEstE - 1.0) + 0.002;
        double eurLeg = 1_000_000.0 * (pEurInit - pEurMat - eurOisRate * pEurMat);
        assertTrue(Math.abs(usdLeg) > 1000.0, "USD XCCY leg must be non-trivial, got " + usdLeg);
        assertTrue(Math.abs(eurLeg) > 1000.0, "EUR XCCY leg must be non-trivial, got " + eurLeg);
        double expectedXccyUsd = usdLeg + 1.08 * eurLeg;

        assertEquals(expectedFraFut, npvMap.get("FRA_FUT"), 1e-8);
        assertEquals(expectedFraSeas, npvMap.get("FRA_SEAS"), 1e-8);
        assertEquals(expectedXccyUsd, npvMap.get("XCCY_1"), 1e-8);

        // F1: Non-advance-settled FRA (payDate != accrualStartDate) must fail loudly with INVALID_CASHFLOW
        Map<String, String> badFraPay = new LinkedHashMap<>(seeded);
        badFraPay.put("PR_CASHFLOW",
                "FRA_BAD_PAY,FRA,0,USD,USD,FRA,USD-TERM-3M,2026-04-02,2026-07-03,2026-03-31,2026-04-02,2026-07-03,2026-07-03,0.2555555555555556,0.2555555555555556,1000000.0,0.040,0.0,1.0\n");
        assertRefused(() -> runSeeded(basePure, backend, badFraPay, "pricing::tradePvsInCcy('USD')"), "INVALID_CASHFLOW");

        // P2: Duplicate MM_FX_TODAY PK refused
        Map<String, String> dupFx = new LinkedHashMap<>(seeded);
        dupFx.put("MM_FX_TODAY", "M1,BASE,EUR,1.08\nM1,BASE,EUR,1.09\nM1,BASE,USD,1.0\n");
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupFx, "pricing::tradePvsInCcy('USD')"));

        // A currency with no value today must fail loudly with MISSING_FX_TODAY
        Map<String, String> missingFx = new LinkedHashMap<>(seeded);
        missingFx.put("MM_FX_TODAY", "M1,BASE,USD,1.0\n");
        assertRefused(() -> runSeeded(basePure, backend, missingFx, "pricing::tradePvsInCcy('USD')"), "MISSING_FX_TODAY");
    }

    /** A coupon's daily OIS observation schedule as PR_OIS_OBS rows: one accrual per business day (Monday to Friday
     *  less {@code holidays}) from {@code start} to {@code end}, the fixing {@code lookbackBdays} business days before
     *  the accrual start, the weight ACT/360. The rows are contract facts, so every period is rolled. */
    private static List<String> oisScheduleRows(String tradeId, String legId, int cfIdx, LocalDate start, LocalDate end,
            int lookbackBdays, Set<LocalDate> holidays) {
        List<String> rows = new ArrayList<>();
        LocalDate d = start;
        int idx = 0;
        while (d.isBefore(end)) {
            LocalDate next = nextBusinessDay(d, holidays);
            if (next.isAfter(end)) {
                next = end;
            }
            LocalDate fixing = d;
            for (int i = 0; i < lookbackBdays; i++) {
                fixing = previousBusinessDay(fixing, holidays);
            }
            double weight = ChronoUnit.DAYS.between(d, next) / 360.0;
            rows.add(String.format(Locale.ROOT, "%s,%s,%d,%d,%s,%s,%s,%.18f", tradeId, legId, cfIdx, idx++, d, next, fixing, weight));
            d = next;
        }
        return rows;
    }

    private static boolean isBusinessDay(LocalDate d, Set<LocalDate> holidays) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(d);
    }

    private static LocalDate nextBusinessDay(LocalDate d, Set<LocalDate> holidays) {
        LocalDate n = d.plusDays(1);
        while (!isBusinessDay(n, holidays)) {
            n = n.plusDays(1);
        }
        return n;
    }

    private static LocalDate previousBusinessDay(LocalDate d, Set<LocalDate> holidays) {
        LocalDate n = d.minusDays(1);
        while (!isBusinessDay(n, holidays)) {
            n = n.minusDays(1);
        }
        return n;
    }

    @Test
    void testCurveLayersAndOisFutureConvexity() throws Exception {
        TestBackend backend = backend();
        String basePure = loadBasePure();

        // BASE layer: QUAD_LOCAL knots at 2026-07-03 (4.0%) and 2027-01-02 (4.5%, t = 1). Its first segment starts at
        // slope r0 and meets 0.045 * 1.0; past the last knot the forward is flat at the last chord's slope. Jump layer:
        // MPC_JUMPS, +25bp from 2026-09-01 (t = 242/365), as LOG_LINEAR_DF knots: I = 0 at the jump date, and a closing
        // knot 100 years later, so the last segment carries the step (past the last knot the zero rate is flat)
        double t0 = ChronoUnit.DAYS.between(VAL_DATE, LocalDate.of(2026, 7, 3)) / 365.0;
        double h = 1.0 - t0;
        double curv = (0.045 - 0.040 * t0 - 0.040 * h) / (h * h);
        double tJump = 242.0 / 365.0;
        double tClose = ChronoUnit.DAYS.between(VAL_DATE, LocalDate.of(2126, 9, 1)) / 365.0;
        String layeredKnots = String.format(Locale.ROOT, """
                M1,BASE,USD_OIS,BASE,0,2026-07-03,0.040,QUAD_LOCAL
                M1,BASE,USD_OIS,BASE,1,2027-01-02,0.045,QUAD_LOCAL
                M1,BASE,USD_OIS,MPC_JUMPS,0,2026-09-01,0.0,LOG_LINEAR_DF
                M1,BASE,USD_OIS,MPC_JUMPS,1,2126-09-01,%.17g,LOG_LINEAR_DF""", 0.0025 * (tClose - tJump) / tClose);
        // IMM 3M OIS future [2026-03-18, 2026-06-17]; SEG_MID pays inside the quadratic segment (2026-10-02, t = 273/365);
        // LATE_ZC pays at t = 2, past the last knot of both layers
        String cfs = """
                SEG_ZC,FIXED,0,USD,USD,FIXED,,2026-01-02,2027-01-02,,,,2027-01-02,1.0,,1000000.0,0.05,0.0,1.0
                SEG_MID,FIXED,0,USD,USD,FIXED,,2026-01-02,2026-10-02,,,,2026-10-02,1.0,,1000000.0,0.05,0.0,1.0
                LATE_ZC,FIXED,0,USD,USD,FIXED,,2026-01-02,2028-01-02,,,,2028-01-02,1.0,,1000000.0,0.05,0.0,1.0
                OIS_FUT_1,OIS_FUT,0,USD,USD,OIS_FUTURE,USD-SOFR,2026-03-18,2026-06-17,,2026-03-18,2026-06-17,2026-06-17,0.25,0.2527777777777778,1000000.0,0.044,0.0,1.0""";
        Map<String, String> seeded = new LinkedHashMap<>();
        seeded.put("PR_SCENARIO", "BASE,2026-01-02,2026-01-02 00:00:00,BASE\n");
        seeded.put("MM_CURVE_KNOT", layeredKnots);
        seeded.put("MM_DISCOUNT_BINDING", "M1,USD,USD,USD_OIS\n");
        seeded.put("MM_INDEX_BINDING", "M1,USD-SOFR,USD_OIS\n");
        seeded.put("MM_CONVEXITY_ADJ", "M1,BASE,USD-SOFR,2026-03-18,2026-06-17,0.00015\n");
        seeded.put("PR_CASHFLOW", cfs);

        var rows = runSeeded(basePure, backend, seeded, "pricing::cashflowPvs()").rows();
        Map<String, Double> npvs = new LinkedHashMap<>();
        for (var r : rows) {
            npvs.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }
        double df1Y = Math.exp(-(0.045 * 1.0 + 0.0025 * (123.0 / 365.0)));
        assertEquals(1_000_000.0 * 0.05 * df1Y, npvs.get("SEG_ZC"), 1e-7);
        double tMid = ChronoUnit.DAYS.between(VAL_DATE, LocalDate.of(2026, 10, 2)) / 365.0;
        double tauMid = tMid - t0;
        double iMid = 0.040 * t0 + tauMid * (0.040 + tauMid * curv) + 0.0025 * (tMid - tJump);
        assertEquals(1_000_000.0 * 0.05 * Math.exp(-iMid), npvs.get("SEG_MID"), 1e-7);
        double chord = (0.045 - 0.040 * t0) / h;
        double iLate = 0.045 + chord * 1.0 + 0.0025 * (2.0 - tJump);
        assertEquals(1_000_000.0 * 0.05 * Math.exp(-iLate), npvs.get("LATE_ZC"), 1e-7);

        double dfMar18 = Math.exp(-0.040 * (75.0 / 365.0));
        double dfJun17 = Math.exp(-0.040 * (166.0 / 365.0));
        double fwdOis = ((dfMar18 / dfJun17) - 1.0) / 0.2527777777777778;
        double expectedFut = 1_000_000.0 * (0.044 - (fwdOis + 0.00015)) * 0.25;
        assertEquals(expectedFut, npvs.get("OIS_FUT_1"), 1e-8);

        // Missing convexity adjustment fails loudly with MISSING_CONVEXITY_ADJ
        Map<String, String> missingConv = new LinkedHashMap<>(seeded);
        missingConv.put("MM_CONVEXITY_ADJ", "");
        assertRefused(() -> runSeeded(basePure, backend, missingConv, "pricing::cashflowPvs()"), "MISSING_CONVEXITY_ADJ");

        // Duplicate convexity adjustment row refused
        Map<String, String> dupConv = new LinkedHashMap<>(seeded);
        dupConv.put("MM_CONVEXITY_ADJ", seeded.get("MM_CONVEXITY_ADJ") + seeded.get("MM_CONVEXITY_ADJ"));
        assertDuplicatePkRefused(() -> runSeeded(basePure, backend, dupConv, "pricing::cashflowPvs()"));
    }

    @Test
    void testSwaptionsBachelierShiftedBlackAndVolClock() throws Exception {
        TestBackend backend = backend();
        String basePure = loadBasePure();

        LocalDate[] knotDates = {LocalDate.of(2026, 7, 3), LocalDate.of(2027, 7, 6), LocalDate.of(2028, 7, 6)};
        double[] flatRates = {0.04, 0.04, 0.04};
        StringBuilder knots = new StringBuilder();
        appendCurve(knots, "M1", "BASE", "USD_OIS", "LOG_LINEAR_DF", knotDates, flatRates);

        String swaptions = """
                SWP_PHYS_NORM,USD,USD,USD-SOFR,2026-07-02 14:00:00,2026-07-06,12,1,1,PHYSICAL,0.042,1000000.0,true,1.0,
                SWP_CASH_NORM,USD,USD,USD-SOFR,2026-07-02 14:00:00,2026-07-06,12,1,1,CASH,0.042,1000000.0,true,1.0,
                SWP_EXP,USD,USD,USD-SOFR,2026-01-02 14:00:00,2026-01-06,12,1,1,PHYSICAL,0.040,1000000.0,true,1.0,EXPIRED
                SWP_EXER,USD,USD,USD-SOFR,2026-01-02 14:00:00,2026-01-06,12,1,1,PHYSICAL,0.035,1000000.0,true,1.0,EXERCISED""";
        String legs = """
                SWP_PHYS_NORM,FIXED,0,USD,USD,FIXED,,2026-07-06,2027-07-06,,,,2027-07-06,1.0,,1000000.0,0.042,0.0
                SWP_PHYS_NORM,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-07-06,2027-07-06,,2026-07-06,2027-07-06,2027-07-06,1.0,1.0,1000000.0,0.0,0.0
                SWP_CASH_NORM,FIXED,0,USD,USD,FIXED,,2026-07-06,2027-07-06,,,,2027-07-06,1.0,,1000000.0,0.042,0.0
                SWP_CASH_NORM,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-07-06,2027-07-06,,2026-07-06,2027-07-06,2027-07-06,1.0,1.0,1000000.0,0.0,0.0
                SWP_EXP,FIXED,0,USD,USD,FIXED,,2026-01-06,2027-01-06,,,,2027-01-06,1.0,,1000000.0,0.040,0.0
                SWP_EXP,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-01-06,2027-01-06,,2026-01-06,2027-01-06,2027-01-06,1.0,1.0,1000000.0,0.0,0.0
                SWP_EXER,FIXED,0,USD,USD,FIXED,,2026-01-06,2027-01-06,,,,2027-01-06,1.0,,1000000.0,0.035,0.0
                SWP_EXER,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-01-06,2027-01-06,,2026-01-06,2027-01-06,2027-01-06,1.0,1.0,1000000.0,0.0,0.0""";
        String volPtsNorm = """
                M1,BASE,USD_SURF,0,2026-07-02 14:00:00,12,0.0080,0.0
                M1,BASE,USD_SURF,1,2026-07-02 14:00:00,24,0.0080,0.0
                M1,BASE,USD_SURF,2,2027-01-04 15:00:00,12,0.0080,0.0
                M1,BASE,USD_SURF,3,2027-01-04 15:00:00,24,0.0080,0.0""";
        // BASE slope=1.0 plus an intraday +1.75 day FOMC event jump in effective variance time
        String clockKnots = """
                M1,BASE,USD_SURF,BASE,0,2026-01-02 15:00:00,0.0,1.0
                M1,BASE,USD_SURF,EVENTS,0,2026-01-02 15:00:00,0.0,0.0
                M1,BASE,USD_SURF,EVENTS,1,2026-03-18 18:00:00,0.004794520547945206,0.0""";

        Map<String, String> seeded = new LinkedHashMap<>();
        seeded.put("PR_SCENARIO", "BASE,2026-01-02,2026-01-02 15:00:00,BASE\n");
        seeded.put("MM_CURVE_KNOT", knots.toString());
        seeded.put("MM_DISCOUNT_BINDING", "M1,USD,USD,USD_OIS\n");
        seeded.put("MM_INDEX_BINDING", "M1,USD-SOFR,USD_OIS\n");
        seeded.put("PR_SWAPTION", swaptions);
        seeded.put("PR_SWAPTION_LEG", legs);
        seeded.put("MM_VOL_BINDING", "M1,USD,USD-SOFR,NORMAL,USD_SURF\n");
        seeded.put("MM_VOL_POINT", volPtsNorm);
        seeded.put("MM_VOL_CLOCK_KNOT", clockKnots);
        seeded.put("MM_FX_TODAY", "M1,BASE,USD,1.0\nM1,BASE,EUR,1.0869565217391304\n");

        var rows = runSeeded(basePure, backend, seeded, "pricing::swaptionPvs()").rows();
        Map<String, Double> pvs = new LinkedHashMap<>();
        for (var r : rows) {
            pvs.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }
        assertEquals(0.0, pvs.get("SWP_EXP"), 1e-12);
        assertTrue(pvs.get("SWP_EXER") > 0.0, "Exercised payer swaption must have positive intrinsic PV");
        assertTrue(pvs.get("SWP_PHYS_NORM") > 0.0, "Physical normal swaption must have positive time value");
        assertTrue(pvs.get("SWP_CASH_NORM") > 0.0, "Cash-settled normal swaption must have positive time value");

        // C7: one Bachelier value pinned from outside the code. Flat 4% LOG_LINEAR_DF gives DF(t) = exp(-0.04 t); the
        // forward is floatPv / physAnnuity = DF(2026-07-06) / DF(2027-07-06) - 1; the physical annuity is 1.0 * DF(pay);
        // variance time is the BASE clock (slope 1 from 2026-01-02 15:00 UTC to 2026-07-02 14:00 UTC) plus the EVENTS
        // layer's 0.004794520547945206 jump on 2026-03-18; the grid is flat at a normal vol of 0.0080.
        double dfStart = Math.exp(-0.04 * ChronoUnit.DAYS.between(VAL_DATE, LocalDate.of(2026, 7, 6)) / 365.0);
        double dfEnd = Math.exp(-0.04 * ChronoUnit.DAYS.between(VAL_DATE, LocalDate.of(2027, 7, 6)) / 365.0);
        double fwd = dfStart / dfEnd - 1.0;
        double annuity = 1.0 * dfEnd;
        double effT = (181.0 * 86400.0 - 3600.0) / (365.0 * 86400.0) + 0.004794520547945206;
        double strike = 0.042;
        double sigmaN = 0.0080;
        double sd = sigmaN * Math.sqrt(effT);
        double dN = (fwd - strike) / sd;
        double bachelier = 1_000_000.0 * annuity * ((fwd - strike) * normCdf(dN) + sd * Math.exp(-0.5 * dN * dN) / Math.sqrt(2.0 * Math.PI));
        assertEquals(bachelier, pvs.get("SWP_PHYS_NORM"), 1e-5, "Bachelier payer swaption, hand-computed");

        // Reporting ccy conversion reuses FX path
        var eurRows = runSeeded(basePure, backend, seeded, "pricing::swaptionPvsInCcy('EUR')").rows();
        Map<String, Double> eurPvs = new LinkedHashMap<>();
        for (var r : eurRows) {
            eurPvs.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }
        assertEquals(0.92 * pvs.get("SWP_PHYS_NORM"), eurPvs.get("SWP_PHYS_NORM"), 1e-6);

        // Shifted Black-76 binding check
        Map<String, String> sbSeed = new LinkedHashMap<>(seeded);
        sbSeed.put("MM_VOL_BINDING", "M1,USD,USD-SOFR,SHIFTED_BLACK,USD_SURF\n");
        sbSeed.put("MM_VOL_POINT", """
                M1,BASE,USD_SURF,0,2026-07-02 14:00:00,12,0.20,0.03
                M1,BASE,USD_SURF,1,2026-07-02 14:00:00,24,0.20,0.03
                M1,BASE,USD_SURF,2,2027-01-04 15:00:00,12,0.20,0.03
                M1,BASE,USD_SURF,3,2027-01-04 15:00:00,24,0.20,0.03""");
        var sbRows = runSeeded(basePure, backend, sbSeed, "pricing::swaptionPvs()").rows();
        Map<String, Double> sbPvs = new LinkedHashMap<>();
        for (var r : sbRows) {
            sbPvs.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }
        assertTrue(sbPvs.get("SWP_PHYS_NORM") > 0.0, "Shifted Black swaption PV must be positive");
        // C7: the shifted Black-76 value pinned from outside the code (sigma 0.20, shift 0.03)
        double shift = 0.03;
        double sigmaB = 0.20;
        double sdB = sigmaB * Math.sqrt(effT);
        double d1 = (Math.log((fwd + shift) / (strike + shift)) + 0.5 * sdB * sdB) / sdB;
        double d2 = d1 - sdB;
        double shiftedBlack = 1_000_000.0 * annuity * ((fwd + shift) * normCdf(d1) - (strike + shift) * normCdf(d2));
        assertEquals(shiftedBlack, sbPvs.get("SWP_PHYS_NORM"), 1e-5, "shifted Black-76 payer swaption, hand-computed");

        // C5: an exercised CASH swaption pays the rate fixed at expiry, which the store does not hold: refused by name
        Map<String, String> cashExercised = new LinkedHashMap<>(seeded);
        cashExercised.put("PR_SWAPTION", swaptions.replace(
                "SWP_EXER,USD,USD,USD-SOFR,2026-01-02 14:00:00,2026-01-06,12,1,1,PHYSICAL",
                "SWP_EXER,USD,USD,USD-SOFR,2026-01-02 14:00:00,2026-01-06,12,1,1,CASH"));
        assertRefused(() -> runSeeded(basePure, backend, cashExercised, "pricing::swaptionPvs()"), "MISSING_SETTLEMENT_RATE");

        // Refusal: missing vol binding fails loudly with MISSING_VOL_BINDING
        Map<String, String> noVb = new LinkedHashMap<>(seeded);
        noVb.put("MM_VOL_BINDING", "");
        assertRefused(() -> runSeeded(basePure, backend, noVb, "pricing::swaptionPvs()"), "MISSING_VOL_BINDING");
    }

    @Test
    void testSabrNormalSwaptions() throws Exception {
        TestBackend backend = backend();
        String basePure = loadBasePure();

        LocalDate[] knotDates = {LocalDate.of(2026, 7, 3), LocalDate.of(2027, 7, 6)};
        double[] flatRates = {0.04, 0.04};
        StringBuilder knots = new StringBuilder();
        appendCurve(knots, "M1", "BASE", "USD_OIS", "LOG_LINEAR_DF", knotDates, flatRates);

        String swaptions = """
                SABR_WING,USD,USD,USD-SOFR,2026-07-02 14:00:00,2026-07-06,12,1,1,PHYSICAL,0.055,1000000.0,true,1.0,
                SABR_NEG,USD,USD,USD-SOFR,2026-07-02 14:00:00,2026-07-06,12,1,1,PHYSICAL,-0.005,1000000.0,false,1.0,""";
        String legs = """
                SABR_WING,FIXED,0,USD,USD,FIXED,,2026-07-06,2027-07-06,,,,2027-07-06,1.0,,1000000.0,0.055,0.0
                SABR_WING,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-07-06,2027-07-06,,2026-07-06,2027-07-06,2027-07-06,1.0,1.0,1000000.0,0.0,0.0
                SABR_NEG,FIXED,0,USD,USD,FIXED,,2026-07-06,2027-07-06,,,,2027-07-06,1.0,,1000000.0,-0.005,0.0
                SABR_NEG,FLOAT,0,USD,USD,OIS_COMPOUNDED,USD-SOFR,2026-07-06,2027-07-06,,2026-07-06,2027-07-06,2027-07-06,1.0,1.0,1000000.0,0.0,0.0""";
        String sabrBeta0 = """
                M1,BASE,USD_SABR,0,2026-07-02 14:00:00,12,0.0080,0.0,-0.20,0.35
                M1,BASE,USD_SABR,1,2027-01-04 15:00:00,12,0.0085,0.0,-0.18,0.32""";

        Map<String, String> seeded = new LinkedHashMap<>();
        seeded.put("PR_SCENARIO", "BASE,2026-01-02,2026-01-02 15:00:00,BASE\n");
        seeded.put("MM_CURVE_KNOT", knots.toString());
        seeded.put("MM_DISCOUNT_BINDING", "M1,USD,USD,USD_OIS\n");
        seeded.put("MM_INDEX_BINDING", "M1,USD-SOFR,USD_OIS\n");
        seeded.put("PR_SWAPTION", swaptions);
        seeded.put("PR_SWAPTION_LEG", legs);
        seeded.put("MM_VOL_BINDING", "M1,USD,USD-SOFR,SABR,USD_SABR\n");
        seeded.put("MM_SABR_POINT", sabrBeta0);
        // calendar variance time is one explicit clock row; a surface with none is refused (MISSING_VOL_CLOCK, C3)
        seeded.put("MM_VOL_CLOCK_KNOT", "M1,BASE,USD_SABR,BASE,0,2026-01-02 15:00:00,0.0,1.0\n");

        var rows = runSeeded(basePure, backend, seeded, "pricing::swaptionPvs()").rows();
        Map<String, Double> pvs = new LinkedHashMap<>();
        for (var r : rows) {
            pvs.put(String.valueOf(r.get(2)), ((Number) r.get(5)).doubleValue());
        }
        assertTrue(pvs.get("SABR_WING") > 0.0, "SABR wing payer swaption must have positive option value");
        assertTrue(pvs.get("SABR_NEG") > 0.0, "SABR beta=0 must support negative strikes with positive time value");

        // CEV beta=0.5 refuses negative strike with VOL_DOMAIN_INVALID
        Map<String, String> beta05 = new LinkedHashMap<>(seeded);
        beta05.put("MM_SABR_POINT", """
                M1,BASE,USD_SABR,0,2026-07-02 14:00:00,12,0.040,0.5,-0.20,0.35
                M1,BASE,USD_SABR,1,2027-01-04 15:00:00,12,0.042,0.5,-0.18,0.32""");
        assertRefused(() -> runSeeded(basePure, backend, beta05, "pricing::swaptionPvs()"), "VOL_DOMAIN_INVALID");
    }

    /** The standard normal CDF through erf by Simpson's rule (n = 4000 over [0, |x|]: within 1e-15 of the true value for
     *  |x| below 6), so a swaption pin depends on no code under test. */
    private static double normCdf(double x) {
        double a = Math.abs(x) / Math.sqrt(2.0);
        int n = 4000;
        double h = a / n;
        double sum = 1.0 + Math.exp(-a * a);
        for (int i = 1; i < n; i++) {
            double t = i * h;
            sum += (i % 2 == 0 ? 2.0 : 4.0) * Math.exp(-t * t);
        }
        double erf = 2.0 / Math.sqrt(Math.PI) * sum * h / 3.0;
        return x >= 0 ? 0.5 * (1.0 + erf) : 0.5 * (1.0 - erf);
    }

    private static void appendCurve(StringBuilder sb, String modelId, String scenId, String curveId,
            String method, LocalDate[] dates, double[] rates) {
        for (int i = 0; i < dates.length; i++) {
            sb.append(String.format(Locale.ROOT, "%s,%s,%s,BASE,%d,%s,%.16f,%s\n",
                    modelId, scenId, curveId, i, dates[i], rates[i], method));
        }
    }

    private static double refDf(LocalDate valDate, LocalDate[] dates, double[] rates, String method, LocalDate d) {
        double t = ChronoUnit.DAYS.between(valDate, d) / 365.0;
        if (t <= 0.0) {
            return 1.0;
        }
        double[] ts = new double[dates.length];
        for (int i = 0; i < dates.length; i++) {
            ts[i] = ChronoUnit.DAYS.between(valDate, dates[i]) / 365.0;
        }
        if (t <= ts[0]) {
            return Math.exp(-rates[0] * t);
        }
        if (t >= ts[ts.length - 1]) {
            return Math.exp(-rates[ts.length - 1] * t);
        }
        for (int i = 0; i < ts.length - 1; i++) {
            if (t >= ts[i] && t <= ts[i + 1]) {
                double w = (t - ts[i]) / (ts[i + 1] - ts[i]);
                return switch (method) {
                    case "LOG_LINEAR_DF" -> Math.exp(-(rates[i] * ts[i] + w * (rates[i + 1] * ts[i + 1] - rates[i] * ts[i])));
                    case "LINEAR_DF" -> (1.0 - w) * Math.exp(-rates[i] * ts[i]) + w * Math.exp(-rates[i + 1] * ts[i + 1]);
                    case "LINEAR_ZERO" -> Math.exp(-((1.0 - w) * rates[i] + w * rates[i + 1]) * t);
                    default -> throw new IllegalArgumentException("Unknown method: " + method);
                };
            }
        }
        throw new IllegalStateException();
    }

    private static void assertRefused(org.junit.jupiter.api.function.Executable action, String expectedCode) {
        Exception ex = assertThrows(Exception.class, action);
        String msg = String.valueOf(ex.getMessage());
        assertTrue(msg.contains(expectedCode),
                () -> "Expected refusal containing '" + expectedCode + "', got: " + msg);
    }

    private static void assertDuplicatePkRefused(org.junit.jupiter.api.function.Executable action) {
        Exception ex = assertThrows(Exception.class, action);
        String upper = String.valueOf(ex.getMessage()).toUpperCase(Locale.ROOT);
        assertTrue(upper.contains("PRIMARY KEY") || upper.contains("UNIQUE")
                        || upper.contains("DUPLICATE_KEY") || upper.contains("CURVE_KNOT_INVALID"),
                () -> "Expected duplicate PK refusal, got: " + ex.getMessage());
    }

    /** How many times a statement reads a table: its name directly after FROM or JOIN, schema-qualified or quoted. */
    private static int fromClauseScans(String sql, String table) {
        var m = java.util.regex.Pattern
                .compile("\\b(?:FROM|JOIN)\\s+(?:[\\w\"`]+\\.)*[\"`]?" + java.util.regex.Pattern.quote(table) + "[\"`]?(?![\\w\"`])",
                        java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(sql);
        int count = 0;
        while (m.find()) {
            count++;
        }
        return count;
    }

    /** The statement is shorter than this database's pin; a database with no pin is refused. */
    private static void assertSizePin(String sql, TestBackend backend, Map<String, Integer> pins) {
        Integer pin = pins.get(backend.type().name());
        assertTrue(pin != null, () -> "No cashflowPvs SQL size pin for " + backend.type());
        assertTrue(sql.length() < pin,
                () -> "Expected compact cashflowPvs SQL (< " + pin + " B) on " + backend.type() + ", got " + sql.length());
    }

    /** The table is read, and within this database's ceiling (a count of none means the count stopped matching); a database with no ceiling is refused. */
    private static void assertScanCeiling(String sql, TestBackend backend, String table, Map<String, Integer> ceilings) {
        Integer ceiling = ceilings.get(backend.type().name());
        assertTrue(ceiling != null, () -> "No " + table + " scan ceiling for " + backend.type());
        int scans = fromClauseScans(sql, table);
        assertTrue(scans >= 1 && scans <= ceiling,
                () -> "Expected 1 to " + ceiling + " " + table + " scans on " + backend.type() + ", got " + scans);
    }
}
