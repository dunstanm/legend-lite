// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.exec.Sessions;
import com.legend.testbackend.TestBackend;
import com.legend.testing.Lean;
import com.legend.testing.Runfile;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The pricing projects' tables hold a small book and its market, and their classes read it back: a swap, an FRA, a
 *  deposit, the CSA rule, a scenario set with a shock, a corrected fixing. Nothing is valued. */
class PricingTablesTest extends AbstractDatabaseTest {

    /** Each table's name, its header and its rows, in the seed's CSV. */
    private static final String SEED = """
            default
            CB_BOOK
            BOOK_ID,CODE,NAME,BASE_CURRENCY,LEGAL_ENTITY_ID,IS_ACTIVE,OPEN_DATE
            B1,RATES,Rates,EUR,BANK,1,2020-01-01
            -
            default
            TC_COUNTERPARTY
            COUNTERPARTY_ID,SHORT_NAME,COUNTERPARTY_TYPE,IS_CLEARING_ELIGIBLE,IS_ACTIVE,ENTITY_ID
            C1,Client,CLIENT,1,1,CLIENT
            C2,Other,CLIENT,1,1,OTHER
            -
            default
            TC_ENTITY_CSA
            BOOKING_ENTITY_ID,COUNTERPARTY_ENTITY_ID,CSA
            BANK,CLIENT,EUR_ESTR
            -
            default
            TC_TRADE
            TRADE_ID,TRADE_VERSION,SIDE,STATUS,QUANTITY,PRICE,NOTIONAL,CURRENCY,TRADE_DATE,EXECUTION_TIME,CAPTURE_TIME,IS_BLOCK,IS_CANCELLED,INSTRUMENT_ID,BOOK_ID,COUNTERPARTY_ID,SIDE_LETTER_CSA
            DEPO,1,BUY,NEW,1,1,1,EUR,2026-12-21,2026-12-21 10:00:00,2026-12-21 10:00:00,0,0,I1,B1,C2,
            FRA,1,BUY,NEW,1,1,1,EUR,2026-12-21,2026-12-21 10:00:00,2026-12-21 10:00:00,0,0,I1,B1,C1,USD_SOFR
            SWAP,1,BUY,NEW,1,1,1,EUR,2026-12-21,2026-12-21 10:00:00,2026-12-21 10:00:00,0,0,I1,B1,C1,
            -
            default
            PR_PAYOUT
            TRADE_ID,PAYOUT_ID,PAYOUT_KIND,DIRECTION
            DEPO,INTEREST,RATE,1
            DEPO,PAID,AMOUNT,-1
            DEPO,REPAID,AMOUNT,1
            FRA,FLOAT,RATE,1
            SWAP,FIXED,RATE,-1
            SWAP,FLOAT,RATE,1
            -
            default
            PR_RATE_PAYOUT
            TRADE_ID,PAYOUT_ID,CCY,NOTIONAL,START_DATE,END_DATE,TENOR_LENGTH,TENOR_UNIT,FREQUENCY_UNIT,FREQUENCY_LENGTH,ROLL_DAY,STUB,CALENDAR_ID,BUSINESS_DAY_CONVENTION,IS_END_OF_MONTH,PAYMENT_TIMING,PAYMENT_CALENDAR_ID,PAYMENT_LAG_DAYS,DAY_COUNT,FIXED_RATE,RATE_INDEX,SPREAD
            DEPO,INTEREST,EUR,10000000,2026-12-23,2027-06-23,,,TERM,,,NONE,TARGET,MODIFIED_FOLLOWING,0,PERIOD_END,TARGET,0,ACT_360,0.022,,
            FRA,FLOAT,EUR,10000000,2027-03-23,2027-06-23,,,TERM,,,NONE,TARGET,MODIFIED_FOLLOWING,0,PERIOD_START_DISCOUNTED,TARGET,0,ACT_360,,EUR-EURIBOR-3M,-0.023
            SWAP,FIXED,EUR,10000000,2026-12-23,,120,MONTH,MONTH,12,23,NONE,TARGET,MODIFIED_FOLLOWING,0,PERIOD_END,TARGET,0,THIRTY_360,0.0245,,
            SWAP,FLOAT,EUR,10000000,2026-12-23,,120,MONTH,MONTH,3,23,NONE,TARGET,MODIFIED_FOLLOWING,0,PERIOD_END,TARGET,0,ACT_360,,EUR-EURIBOR-3M,0
            -
            default
            PR_AMOUNT_PAYOUT
            TRADE_ID,PAYOUT_ID,CCY,AMOUNT,PAY_DATE,PAYMENT_CALENDAR_ID,BUSINESS_DAY_CONVENTION
            DEPO,PAID,EUR,10000000,2026-12-23,TARGET,FOLLOWING
            DEPO,REPAID,EUR,10000000,2027-06-23,TARGET,FOLLOWING
            -
            default
            MD_RATE_INDEX
            RATE_INDEX,CCY,INDEX_KIND,TENOR_LENGTH,TENOR_UNIT,DAY_COUNT,BUSINESS_DAY_CONVENTION,IS_END_OF_MONTH,FIXING_CALENDAR_ID,FIXING_OFFSET_DAYS
            EUR-EURIBOR-3M,EUR,TERM,3,MONTH,ACT_360,MODIFIED_FOLLOWING,1,TARGET,2
            -
            default
            MD_FIXING
            RATE_INDEX,FIXING_DATE,PUBLISHED_AT,FIXING_RATE
            EUR-EURIBOR-3M,2026-12-21,2026-12-21 10:00:00,0.0205
            EUR-EURIBOR-3M,2026-12-21,2026-12-21 14:00:00,0.0206
            -
            default
            MD_CURVE
            MODEL_ID,CURVE_ID,CCY,KNOT_VALUE_KIND,INTERP_METHOD,EXTRAP_METHOD
            M1,EUR_OIS,EUR,ZERO_RATE,LOG_LINEAR_DF,FLAT_FORWARD
            -
            default
            MD_CURVE_KNOT
            MODEL_ID,MARKET_ID,CURVE_ID,LAYER_ID,PILLAR,KNOT_DATE,KNOT_VALUE
            M1,EOD,EUR_OIS,BASE,10Y,2036-12-21,0.0274123456789
            M1,EOD,EUR_OIS,BASE,1Y,2027-12-21,0.0216
            -
            default
            MD_DISCOUNT_BINDING
            MODEL_ID,CCY,CSA,DISCOUNT_CURVE_ID
            M1,EUR,EUR_ESTR,EUR_OIS
            -
            default
            RSK_RISK_FACTOR
            FACTOR_ID,FACTOR_TYPE,FACTOR_NAME,CURVE_NAME
            F1,RATES,Euro discounting,EUR_OIS
            -
            default
            RSK_STRESS_SCENARIO
            SCENARIO_ID,SCENARIO_NAME,VALUATION_DATE,VALUATION_TS,MARKET_ID
            BASE,Base,2026-12-21,2026-12-21 12:00:00,EOD
            UP,Up,2026-12-21,2026-12-21 12:00:00,EOD
            -
            default
            RSK_SCENARIO_SET
            SCENARIO_SET_ID,SET_NAME,BASE_SCENARIO_ID
            BUMPS,Bumps,BASE
            -
            default
            RSK_SCENARIO_SET_MEMBER
            SCENARIO_SET_ID,SCENARIO_ID
            BUMPS,BASE
            BUMPS,UP
            -
            default
            RSK_SCENARIO_SHOCK
            SCENARIO_ID,FACTOR_ID,PILLAR,SHOCK_TYPE,SHOCK_VALUE,SHOCK_UNIT,IS_RELATIVE
            UP,F1,10Y,ABSOLUTE,1,BP,0
            UP,F1,1Y,ABSOLUTE,1,BP,0
            """;

    private static String model(TestBackend backend) throws Exception {
        StringBuilder model = new StringBuilder();
        for (Path p : Runfile.envList("PRICING_PROJECT_FILES")) {
            model.append(Files.readString(p)).append('\n');
        }
        return model + """
                ###Connection
                RelationalDatabaseConnection pricing::TestConn
                {
                   store: pricing::Store;
                   type: %s;
                   specification: LocalH2 { testDataSetupCSV: '%s'; };
                   auth: DefaultH2;
                }
                ###Runtime
                Runtime pricing::TestRuntime
                {
                   mappings: [ pricing::Mapping ];
                   connections: [ pricing::Store: [ environment: pricing::TestConn ] ];
                }
                """.formatted(backend.type(), SEED.replace("\n", "\\n"));
    }

    /** The answer's rows, each cell's text joined by a bar; a missing value is written as null. */
    private List<String> rows(String query) throws Exception {
        TestBackend backend = backend();
        try (Sessions.Session c = backend.openSession()) {
            return Lean.run(model(backend), query, "pricing::TestRuntime", c).rows().stream()
                    .map(r -> r.stream().map(String::valueOf).collect(Collectors.joining("|"))).toList();
        }
    }

    @Test
    void aSwapAnFraAndADepositArePayouts() throws Exception {
        assertEquals(List.of(
                "DEPO|INTEREST|RATE|1|TERM|0.022|null|null|null",
                "DEPO|PAID|AMOUNT|-1|null|null|null|null|1.0E7",
                "DEPO|REPAID|AMOUNT|1|null|null|null|null|1.0E7",
                "FRA|FLOAT|RATE|1|TERM|null|-0.023|MONTH|null",
                "SWAP|FIXED|RATE|-1|MONTH|0.0245|null|null|null",
                "SWAP|FLOAT|RATE|1|MONTH|null|0.0|MONTH|null"), rows("""
                |pricing::PrPayout.all()->project(~[trade: x|$x.tradeId, payout: x|$x.payoutId, kind: x|$x.payoutKind,
                    direction: x|$x.direction, frequency: x|$x.ratePayout.frequencyUnit, fixed: x|$x.ratePayout.fixedRate,
                    spread: x|$x.ratePayout.spread, tenor: x|$x.ratePayout.index.tenorUnit, amount: x|$x.amountPayout.amount])
                  ->sort([~trade->ascending(), ~payout->ascending()])"""));
    }

    @Test
    void aTradesCsaIsItsOwnElseItsEntitiesElseNone() throws Exception {
        assertEquals(List.of("DEPO|null", "FRA|USD_SOFR", "SWAP|EUR_ESTR"), rows("""
                |#>{trade_capture::Store.TC_TRADE}#
                  ->join(#>{core_book::Store.CB_BOOK}#->project(~[B: x|$x.BOOK_ID, BE: x|$x.LEGAL_ENTITY_ID]),
                      JoinKind.INNER, {t, b|$t.BOOK_ID == $b.B})
                  ->join(#>{trade_capture::Store.TC_COUNTERPARTY}#->project(~[C: x|$x.COUNTERPARTY_ID, CE: x|$x.ENTITY_ID]),
                      JoinKind.INNER, {t, c|$t.COUNTERPARTY_ID == $c.C})
                  ->join(#>{trade_capture::Store.TC_ENTITY_CSA}#, JoinKind.LEFT,
                      {t, e|($t.BE == $e.BOOKING_ENTITY_ID) && ($t.CE == $e.COUNTERPARTY_ENTITY_ID)})
                  ->project(~[trade: x|$x.TRADE_ID, csa: x|if($x.SIDE_LETTER_CSA->isEmpty(), |$x.CSA, |$x.SIDE_LETTER_CSA)])
                  ->sort(~trade->ascending())"""));
    }

    @Test
    void aScenarioSetShocksThePillarsOfTheCurveItsFactorNames() throws Exception {
        assertEquals(List.of("BUMPS|BASE|UP|10Y|1.0|0.0274123456789|LOG_LINEAR_DF", "BUMPS|BASE|UP|1Y|1.0|0.0216|LOG_LINEAR_DF"),
                rows("""
                |risk_core::RskScenarioSetMember.all()->filter(m|$m.scenario.shocks->isNotEmpty())
                  ->project(~[set: x|$x.scenarioSetId, scenario: x|$x.scenarioId, market: x|$x.scenario.marketId])
                  ->join(risk_core::RskScenarioSet.all()->project(~[s: x|$x.scenarioSetId, base: x|$x.baseScenario.scenarioId]),
                      JoinKind.INNER, {m, s|$m.set == $s.s})
                  ->join(risk_core::RskScenarioShock.all()->project(~[sc: x|$x.scenarioId, curve: x|$x.factor.curveName,
                      pillar: x|$x.pillar, shock: x|$x.shockValue]), JoinKind.INNER, {m, k|$m.scenario == $k.sc})
                  ->join(market_data::MdCurveKnot.all()->project(~[km: x|$x.marketId, kc: x|$x.curveId, kp: x|$x.pillar,
                      value: x|$x.knotValue, method: x|$x.curve.interpMethod]), JoinKind.INNER,
                      {m, k|($m.market == $k.km) && ($m.curve == $k.kc) && ($m.pillar == $k.kp)})
                  ->project(~[set: x|$x.set, base: x|$x.base, scenario: x|$x.scenario, pillar: x|$x.pillar, shock: x|$x.shock,
                      value: x|$x.value, method: x|$x.method])
                  ->sort(~pillar->ascending())"""));
    }

    @Test
    void aFixingsCorrectionIsUnknownBeforeItIsPublished() throws Exception {
        assertEquals(List.of("BASE|0.0205", "UP|0.0205"), rows("""
                |#>{market_data::Store.MD_FIXING}#
                  ->join(#>{risk_core::Store.RSK_STRESS_SCENARIO}#->select(~[SCENARIO_ID, VALUATION_TS]), JoinKind.INNER,
                      {f, s|$f.PUBLISHED_AT <= $s.VALUATION_TS})
                  ->project(~[scenario: x|$x.SCENARIO_ID, rate: x|$x.FIXING_RATE])->sort(~scenario->ascending())"""));
    }
}
