package com.legend.integration;

import com.legend.Compiler;
import com.legend.exec.Sessions;
import com.legend.executionplan.ExecutionPlan;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackend;
import com.legend.testbackend.TestBackends;
import com.legend.testcases.PlanCases;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** SPIKE (2026-12-21, pricing spikes, not for main): linear rates built properly, in lite's Pure, against QuantLib.
 *  Business-day calendars from holiday lists (business days numbered by a running sum, so every adjustment and
 *  every advance is an equi-join); QuantLib's backward schedule rule with end-of-month; payment lags on another
 *  calendar; five day counts; fixed, term-rate (indexed) and overnight (compounded, lookback, lockout) coupons; an
 *  FRA and a deposit; four curve set-ups (linear zero or log-linear discount factors, flat forward or flat zero after
 *  the last knot) as a daily discount-factor grid. Reports only. */
class PricingSpikeLrTest {

    private static final String DAYS = "meta::pure::functions::date::DurationUnit.DAYS";
    private static final String MONTHS = "meta::pure::functions::date::DurationUnit.MONTHS";

    private static final String STORE = """
            ###Relational
            Database e::DB
            (
              Table cals ( "cal" VARCHAR(10) NOT NULL, "ci" INTEGER NOT NULL )
              Table holiday ( "hcal" VARCHAR(10) NOT NULL, "hd" DATE NOT NULL )
              Table knots ( "curve" VARCHAR(10) NOT NULL, "pillar" VARCHAR(5) NOT NULL, "kd" DATE NOT NULL, "z" DOUBLE NOT NULL )
              Table curves ( "curve" VARCHAR(10) NOT NULL, "cid" INTEGER NOT NULL, "interp" VARCHAR(20) NOT NULL, "extrap" VARCHAR(20) NOT NULL )
              Table legs ( "trade" INTEGER NOT NULL, "leg" INTEGER NOT NULL, "dir" INTEGER NOT NULL, "kind" VARCHAR(8) NOT NULL,
                "ccy" VARCHAR(3) NOT NULL, "notional" DOUBLE NOT NULL, "start_d" DATE NOT NULL, "end_d" DATE NOT NULL,
                "months" INTEGER NOT NULL, "cal" VARCHAR(10) NOT NULL, "bdc" VARCHAR(4) NOT NULL, "eom" INTEGER NOT NULL,
                "paycal" VARCHAR(10) NOT NULL, "paylag" INTEGER NOT NULL, "dc" VARCHAR(10) NOT NULL, "rate" DOUBLE NOT NULL,
                "idx" VARCHAR(10) NOT NULL, "lookback" INTEGER NOT NULL, "lockout" INTEGER NOT NULL, "shift" INTEGER NOT NULL )
              Table indices ( "idx" VARCHAR(10) NOT NULL, "tenor" INTEGER NOT NULL, "fixdays" INTEGER NOT NULL,
                "icl" VARCHAR(10) NOT NULL, "ibdc" VARCHAR(4) NOT NULL, "ieom" INTEGER NOT NULL, "idc" VARCHAR(10) NOT NULL,
                "pcurve" VARCHAR(10) NOT NULL )
              Table fras ( "trade" INTEGER NOT NULL, "fidx" VARCHAR(10) NOT NULL, "fv" DATE NOT NULL, "fm" DATE NOT NULL,
                "k" DOUBLE NOT NULL, "notional" DOUBLE NOT NULL, "dir" INTEGER NOT NULL )
              Table deposits ( "trade" INTEGER NOT NULL, "ccy" VARCHAR(3) NOT NULL, "notional" DOUBLE NOT NULL,
                "ds" DATE NOT NULL, "de" DATE NOT NULL, "k" DOUBLE NOT NULL, "dc" VARCHAR(10) NOT NULL )
              Table days ( "n" INTEGER NOT NULL )
              Table bdt ( "bkey" BIGINT NOT NULL, "bt" DATE NOT NULL )
              Table adjt ( "akey" BIGINT NOT NULL, "biz" INTEGER NOT NULL, "bk" BIGINT NOT NULL, "fol" DATE NOT NULL,
                "pre" DATE NOT NULL, "mf" DATE NOT NULL, "eomb" DATE NOT NULL, "beom" INTEGER NOT NULL )
              Table gridt ( "gkey" BIGINT NOT NULL, "df" DOUBLE NOT NULL )
            )
            """;

    private static final String[] DDL = {
            "CREATE TABLE cals (\"cal\" VARCHAR(10) NOT NULL, \"ci\" INTEGER NOT NULL)",
            "CREATE TABLE holiday (\"hcal\" VARCHAR(10) NOT NULL, \"hd\" DATE NOT NULL)",
            "CREATE TABLE knots (\"curve\" VARCHAR(10) NOT NULL, \"pillar\" VARCHAR(5) NOT NULL, \"kd\" DATE NOT NULL,"
                    + " \"z\" DOUBLE NOT NULL)",
            "CREATE TABLE curves (\"curve\" VARCHAR(10) NOT NULL, \"cid\" INTEGER NOT NULL, \"interp\" VARCHAR(20) NOT NULL,"
                    + " \"extrap\" VARCHAR(20) NOT NULL)",
            "CREATE TABLE legs (\"trade\" INTEGER NOT NULL, \"leg\" INTEGER NOT NULL, \"dir\" INTEGER NOT NULL,"
                    + " \"kind\" VARCHAR(8) NOT NULL, \"ccy\" VARCHAR(3) NOT NULL, \"notional\" DOUBLE NOT NULL,"
                    + " \"start_d\" DATE NOT NULL, \"end_d\" DATE NOT NULL, \"months\" INTEGER NOT NULL,"
                    + " \"cal\" VARCHAR(10) NOT NULL, \"bdc\" VARCHAR(4) NOT NULL, \"eom\" INTEGER NOT NULL,"
                    + " \"paycal\" VARCHAR(10) NOT NULL, \"paylag\" INTEGER NOT NULL, \"dc\" VARCHAR(10) NOT NULL,"
                    + " \"rate\" DOUBLE NOT NULL, \"idx\" VARCHAR(10) NOT NULL, \"lookback\" INTEGER NOT NULL,"
                    + " \"lockout\" INTEGER NOT NULL, \"shift\" INTEGER NOT NULL)",
            "CREATE TABLE indices (\"idx\" VARCHAR(10) NOT NULL, \"tenor\" INTEGER NOT NULL, \"fixdays\" INTEGER NOT NULL,"
                    + " \"icl\" VARCHAR(10) NOT NULL, \"ibdc\" VARCHAR(4) NOT NULL, \"ieom\" INTEGER NOT NULL,"
                    + " \"idc\" VARCHAR(10) NOT NULL, \"pcurve\" VARCHAR(10) NOT NULL)",
            "CREATE TABLE fras (\"trade\" INTEGER NOT NULL, \"fidx\" VARCHAR(10) NOT NULL, \"fv\" DATE NOT NULL,"
                    + " \"fm\" DATE NOT NULL, \"k\" DOUBLE NOT NULL, \"notional\" DOUBLE NOT NULL, \"dir\" INTEGER NOT NULL)",
            "CREATE TABLE deposits (\"trade\" INTEGER NOT NULL, \"ccy\" VARCHAR(3) NOT NULL, \"notional\" DOUBLE NOT NULL,"
                    + " \"ds\" DATE NOT NULL, \"de\" DATE NOT NULL, \"k\" DOUBLE NOT NULL, \"dc\" VARCHAR(10) NOT NULL)",
            "CREATE TABLE days (\"n\" INTEGER NOT NULL)",
    };

    private static final String[] TABLES = {"cals", "holiday", "knots", "curves", "legs", "indices", "fras", "deposits",
            "legs_base", "days", "bdt", "adjt", "gridt"};

    /** Join the adjustment table on the day key of (the left's calendar-number column, the left's date column):
     *  calendar number * 100000 + days since 2026-12-01, one integer, so no two lookups share a weak key. Brings the
     *  named columns prefixed by p: biz, bk (the business-day key: calendar number * 100000 + business days counted
     *  to the day), fol, pre, mf, eomb (the month's last business day), beom (1 on or after it). */
    static String adj(String ci, String date, String p, String... cols) {
        StringBuilder s = new StringBuilder("->extend(~" + p + "_key:x|($x." + ci + " * 100000) + dateDiff(%2026-12-01, $x."
                + date + ", " + DAYS + "))\n->join($adj->project(~[" + p + "_k:x|$x.akey");
        for (String c : cols) {
            s.append(", ").append(p).append("_").append(c).append(":x|$x.").append(c);
        }
        return s + "]), JoinKind.INNER, {a,b|$a." + p + "_key == $b." + p + "_k})\n";
    }

    /** Join the business days on a business-day key (an expression over $a), bringing the date as p. */
    static String bd(String key, String p) {
        return "->join($bd->project(~[" + p + "_n:x|$x.bkey, " + p + ":x|$x.bt]), JoinKind.INNER, {a,b|$b." + p + "_n == "
                + key + "})\n";
    }

    /** Join the discount-factor grid on (the left's curve-number column, the left's date column), bringing the
     *  factor as p. */
    static String df(String cid, String date, String p) {
        return "->extend(~" + p + "_key:x|($x." + cid + " * 100000) + dateDiff(%2026-12-21, $x." + date + ", " + DAYS
                + "))\n->join($grid->project(~[" + p + "_k:x|$x.gkey, " + p + ":x|$x.df]), JoinKind.INNER, {a,b|$a." + p
                + "_key == $b." + p + "_k})\n";
    }

    /** The date a business-day convention column picks among a lookup's fol, pre and mf. */
    static String pick(String bdc, String p) {
        return "if($x." + bdc + " == 'F', |$x." + p + "_fol, |if($x." + bdc + " == 'P', |$x." + p + "_pre, |$x." + p + "_mf))";
    }

    /** The year fraction of a day count column between two date columns. */
    static String yf(String dc, String s, String e) {
        String y1 = "year($x." + s + ")", y2 = "year($x." + e + ")";
        String m1 = "monthNumber($x." + s + ")", m2 = "monthNumber($x." + e + ")";
        String d1 = "dayOfMonth($x." + s + ")", d2 = "dayOfMonth($x." + e + ")";
        String d1b = "if(" + d1 + " == 31, |30, |" + d1 + ")";
        String thirty = "((360 * (" + y2 + " - " + y1 + ")) + (30 * (" + m2 + " - " + m1 + ")))";
        String bond = "((" + thirty + " + (if((" + d2 + " == 31) && (" + d1b + " == 30), |30, |" + d2 + ") - " + d1b
                + "))->toFloat() / 360.0)";
        String eu = "((" + thirty + " + (if(" + d2 + " == 31, |30, |" + d2 + ") - " + d1b + "))->toFloat() / 360.0)";
        String act = "dateDiff($x." + s + ", $x." + e + ", " + DAYS + ")->toFloat()";
        String actact = "((((" + y2 + " - " + y1 + ") - 1)->toFloat() + (dateDiff($x." + s + ", date(" + y1
                + " + 1, 1, 1), " + DAYS + ")->toFloat() / dateDiff(date(" + y1 + ", 1, 1), date(" + y1 + " + 1, 1, 1), "
                + DAYS + ")->toFloat())) + (dateDiff(date(" + y2 + ", 1, 1), $x." + e + ", " + DAYS
                + ")->toFloat() / dateDiff(date(" + y2 + ", 1, 1), date(" + y2 + " + 1, 1, 1), " + DAYS
                + ")->toFloat()))";
        return "if($x." + dc + " == 'ACT_360', |" + act + " / 360.0, |if($x." + dc + " == 'ACT_365F', |" + act
                + " / 365.0, |if($x." + dc + " == '30_360', |" + bond + ", |if($x." + dc + " == '30E_360', |" + eu + ", |"
                + actact + "))))";
    }

    private static final String INDICES = "#>{e::DB.indices}#"
            + "->join(#>{e::DB.cals}#->project(~[ixc:x|$x.cal, ici:x|$x.ci]), JoinKind.INNER, {a,b|$a.icl == $b.ixc})"
            + "->join(#>{e::DB.curves}#->project(~[ixp:x|$x.curve, pcid:x|$x.cid]), JoinKind.INNER, {a,b|$a.pcurve == $b.ixp})"
            + "->project(~[ix:x|$x.idx, tenor:x|$x.tenor, ici:x|$x.ici, ibdc:x|$x.ibdc, ieom:x|$x.ieom, pcid:x|$x.pcid])";

    private static final String DCID = "->join(#>{e::DB.curves}#->project(~[dcn:x|$x.curve, dcid:x|$x.cid]), JoinKind.INNER,"
            + " {a,b|$b.dcn == if($a.ccy == 'EUR', |'EUR_D', |'USD_D')})\n";

    /** Whether the calendar's and the grid's days come from lite's range in the query, not from the stored table of
     *  day numbers (SPIKE_CAL=table). */
    static final boolean RANGE = !"table".equals(System.getenv("SPIKE_CAL"));

    /** The calendars: the valuation date, calendar days, business days, the adjustment table. */
    static String libCal() {
        return String.join("",
                "let vd = %2026-12-21;\n",
                // calendar days, business days numbered by a running count, keyed by calendar number
                RANGE
                        ? "let cd = #>{e::DB.cals}#->lateral(t|range(0, 9000)->flatten(~k))\n"
                        + "  ->project(~[cal:x|$x.cal, ci:x|$x.ci, k:x|$x.k->toOne(), d:x|adjust(%2026-12-01, $x.k->toOne(), "
                        + DAYS + ")])\n"
                        : "let cd = #>{e::DB.cals}#->join(#>{e::DB.days}#->filter(x|$x.n < 9000), JoinKind.INNER, {a,b|true})\n"
                        + "  ->project(~[cal:x|$x.cal, ci:x|$x.ci, k:x|$x.n, d:x|adjust(%2026-12-01, $x.n, " + DAYS + ")])\n",
                "  ->join(#>{e::DB.holiday}#, JoinKind.LEFT, {a,b|($a.cal == $b.hcal) && ($a.d == $b.hd)})\n",
                "  ->project(~[ci:x|$x.ci, k:x|$x.k, d:x|$x.d, biz:x|if((dayOfWeekNumber($x.d) <= 5) && $x.hd->isEmpty(), |1, |0)])\n",
                "  ->extend(over(~ci, ~k->ascending()), ~bn:{p,w,r|$r.biz}:y|$y->plus())\n",
                "  ->project(~[ci:x|$x.ci, k:x|$x.k, d:x|$x.d, biz:x|$x.biz, ym:x|(year($x.d) * 12) + monthNumber($x.d),\n",
                "     dk:x|($x.ci * 100000) + $x.k, bk:x|($x.ci * 100000) + $x.bn->toOne()]);\n",
                "let bd = $cd->filter(x|$x.biz == 1)->project(~[bkey:x|$x.bk, bt:x|$x.d]);\n",
                "let adj = $cd->extend(over(~[ci, ym]), ~mbk:{p,w,r|$r.bk}:y|$y->max())\n",
                "  ->join($bd->project(~[fkey:x|$x.bkey, fol:x|$x.bt]), JoinKind.INNER, {a,b|$b.fkey == (($a.bk + 1) - $a.biz)})\n",
                "  ->join($bd->project(~[pkey:x|$x.bkey, pre:x|$x.bt]), JoinKind.INNER, {a,b|$b.pkey == $a.bk})\n",
                "  ->join($bd->project(~[ekey:x|$x.bkey, eomb:x|$x.bt]), JoinKind.INNER, {a,b|$b.ekey == $a.mbk->toOne()})\n",
                "  ->extend(over(~ci, ~k->ascending()), ~nf:{p,w,r|$p->lead($r).fol})\n",
                "  ->project(~[akey:x|$x.dk, biz:x|$x.biz, bk:x|$x.bk, fol:x|$x.fol, pre:x|$x.pre,\n",
                "     mf:x|if(monthNumber($x.fol) == monthNumber($x.d), |$x.fol, |$x.pre), eomb:x|$x.eomb,\n",
                "     beom:x|if($x.nf->isEmpty(), |0, |if(monthNumber($x.nf->toOne()) == monthNumber($x.d), |0, |1))]);\n");
    }

    /** The legs, their schedules and coupon periods. */
    static String libLegs() {
        return String.join("",
                // legs: calendar and curve numbers, the adjusted start and end, end-of-month flags
                "let lg = #>{e::DB.legs}#\n",
                "  ->join(#>{e::DB.cals}#->project(~[lc1:x|$x.cal, ci:x|$x.ci]), JoinKind.INNER, {a,b|$a.cal == $b.lc1})\n",
                "  ->join(#>{e::DB.cals}#->project(~[lc2:x|$x.cal, pci:x|$x.ci]), JoinKind.INNER, {a,b|$a.paycal == $b.lc2})\n",
                DCID,
                adj("ci", "start_d", "s", "fol", "pre", "mf"),
                adj("ci", "end_d", "t", "fol", "pre", "mf", "beom"),
                "  ->project(~[trade:x|$x.trade, leg:x|$x.leg, dir:x|$x.dir, kind:x|$x.kind, ccy:x|$x.ccy, notional:x|$x.notional,\n",
                "     start_d:x|$x.start_d, end_d:x|$x.end_d, months:x|$x.months, ci:x|$x.ci, bdc:x|$x.bdc, eom:x|$x.eom,\n",
                "     pci:x|$x.pci, paylag:x|$x.paylag, dc:x|$x.dc, rate:x|$x.rate, idx:x|$x.idx, lookback:x|$x.lookback,\n",
                "     lockout:x|$x.lockout, dcid:x|$x.dcid, sa:x|" + pick("bdc", "s") + ", ta:x|" + pick("bdc", "t")
                        + ", tbeom:x|$x.t_beom,\n",
                "     ceom:x|if(monthNumber(adjust($x.end_d, 1, " + DAYS + ")) == monthNumber($x.end_d), |0, |1)]);\n",
                // QuantLib's backward rule: raw dates back from the end, on a null calendar, end of month kept
                "let raw = $lg->extend(~nk:x|floor((((year($x.end_d) - year($x.start_d)) * 12) + (monthNumber($x.end_d)"
                        + " - monthNumber($x.start_d)))->toFloat() / $x.months->toFloat()) + 2)\n",
                "  ->lateral(t|range(1, $t.nk + 1)->flatten(~k))\n",
                "  ->extend(~kk:x|$x.k->toOne())\n",
                "  ->extend(~r0:x|adjust($x.end_d, 0 - ($x.kk * $x.months), " + MONTHS + "))\n",
                "  ->extend(~rd:x|if(($x.eom == 1) && ($x.ceom == 1), |adjust(adjust(firstDayOfMonth($x.r0), 1, " + MONTHS
                        + "), -1, " + DAYS + "), |$x.r0))\n",
                "  ->filter(x|$x.rd >= $x.start_d)\n",
                "  ->extend(~re:x|adjust(adjust(firstDayOfMonth($x.rd), 1, " + MONTHS + "), -1, " + DAYS + "))\n",
                adj("ci", "rd", "r", "fol", "pre", "mf"),
                adj("ci", "re", "q", "fol", "pre", "mf"),
                "  ->extend(~ra:x|" + pick("bdc", "r") + ")\n",
                "  ->extend(~sd:x|if(($x.eom == 1) && ($x.tbeom == 1), |" + pick("bdc", "q") + ", |$x.ra))\n",
                "  ->extend(over(~[trade, leg]), ~km:{p,w,r|$r.kk}:y|$y->max())\n",
                "  ->filter(x|($x.kk < $x.km->toOne()) || ($x.ra != $x.sa));\n",
                // the schedule: interior dates, the adjusted end, the adjusted start; periods by lead
                "let sch = $raw->project(~[trade:x|$x.trade, leg:x|$x.leg, sd:x|$x.sd])\n",
                "  ->concatenate($lg->project(~[trade:x|$x.trade, leg:x|$x.leg, sd:x|$x.ta]))\n",
                "  ->concatenate($lg->project(~[trade:x|$x.trade, leg:x|$x.leg, sd:x|$x.sa]))\n",
                "  ->extend(over(~[trade, leg], ~sd->ascending()), ~ed:{p,w,r|$p->lead($r).sd})\n",
                "  ->filter(x|$x.ed->isNotEmpty())\n",
                "  ->project(~[st:x|$x.trade, sl:x|$x.leg, s:x|$x.sd, e:x|$x.ed->toOne()]);\n",
                // coupons with their leg, payment date (lag on the payment calendar) and year fraction
                "let cp = $sch->join($lg, JoinKind.INNER, {a,b|($a.st == $b.trade) && ($a.sl == $b.leg)})\n",
                adj("pci", "e", "p", "bk", "fol", "pre", "mf"),
                bd("($a.p_bk + $a.paylag)", "pl"),
                "  ->extend(~pay:x|if($x.paylag == 0, |" + pick("bdc", "p") + ", |$x.pl))\n",
                "  ->extend(~yf:x|" + yf("dc", "s", "e") + ");\n");
    }

    /** The curves: knots, segments, the daily discount-factor grid. */
    static String libCurve() {
        return String.join("",
                // curves: knots plus a node at the valuation date; segments; the extrapolation segment
                "let kn = #>{e::DB.knots}#->project(~[curve:x|$x.curve, kd:x|$x.kd, z:x|$x.z])\n",
                "  ->concatenate(#>{e::DB.knots}#->filter(x|$x.pillar == '1W')->project(~[curve:x|$x.curve, kd:x|$vd, z:x|$x.z]))\n",
                "  ->join(#>{e::DB.curves}#->project(~[cc:x|$x.curve, interp:x|$x.interp, extrap:x|$x.extrap]), JoinKind.INNER, {a,b|$a.curve == $b.cc})\n",
                "  ->extend(~t:x|dateDiff($vd, $x.kd, " + DAYS + ")->toFloat() / 365.0)\n",
                "  ->extend(~y:x|$x.z * $x.t)\n",
                "  ->extend(over(~curve, ~t->ascending()), ~[t0:{p,w,r|$p->lag($r).t}, z0:{p,w,r|$p->lag($r).z},"
                        + " y0:{p,w,r|$p->lag($r).y}, tn:{p,w,r|$p->lead($r).t}]);\n",
                "let seg = $kn->filter(x|$x.t0->isNotEmpty())\n",
                "  ->project(~[sc:x|$x.curve, interp:x|$x.interp, kind:x|'I', a:x|$x.t0->toOne(), b:x|$x.t, za:x|$x.z0->toOne(),"
                        + " zb:x|$x.z, ya:x|$x.y0->toOne(), yb:x|$x.y, sl:x|0.0])\n",
                "  ->concatenate($kn->filter(x|$x.tn->isEmpty())->project(~[sc:x|$x.curve, interp:x|$x.interp, kind:x|'E',"
                        + " a:x|$x.t, b:x|1000000.0, za:x|$x.z, zb:x|$x.z, ya:x|$x.y, yb:x|$x.y,\n",
                "     sl:x|if($x.extrap == 'FLAT_ZERO', |$x.z, |if($x.interp == 'LINEAR_ZERO',"
                        + " |$x.z + ($x.t * (($x.z - $x.z0->toOne()) / ($x.t - $x.t0->toOne()))),"
                        + " |($x.y - $x.y0->toOne()) / ($x.t - $x.t0->toOne())))]));\n",
                RANGE
                        ? "let grid = #>{e::DB.curves}#->lateral(t|range(0, 8600)->flatten(~k))\n"
                        + "  ->project(~[gc:x|$x.curve, gkey:x|($x.cid * 100000) + $x.k->toOne(), t:x|$x.k->toOne()->toFloat() / 365.0])\n"
                        : "let grid = #>{e::DB.curves}#->join(#>{e::DB.days}#->filter(x|$x.n < 8600), JoinKind.INNER, {a,b|true})\n"
                        + "  ->project(~[gc:x|$x.curve, gkey:x|($x.cid * 100000) + $x.n, t:x|$x.n->toFloat() / 365.0])\n",
                "  ->join($seg, JoinKind.INNER, {a,b|((($a.gc == $b.sc) && ($a.t >= $b.a)) && ($a.t <= $b.b)) && (($a.t > $b.a) || ($b.a == 0.0))})\n",
                "  ->project(~[gkey:x|$x.gkey, df:x|exp(0.0 - if($x.kind == 'E', |$x.ya + ($x.sl * ($x.t - $x.a)),\n",
                "     |if($x.interp == 'LINEAR_ZERO', |($x.za + (($x.zb - $x.za) * (($x.t - $x.a) / ($x.b - $x.a)))) * $x.t,\n",
                "     |$x.ya + (($x.yb - $x.ya) * (($x.t - $x.a) / ($x.b - $x.a))))))]);\n");
    }

    /** The coupons' amounts, the FRA and the deposit. */
    static String libPrice() {
        return String.join("",
                // fixed coupons
                "let fx = $cp->filter(x|$x.kind == 'FIXED')->project(~[trade:x|$x.st, leg:x|$x.sl, dir:x|$x.dir, s:x|$x.s,"
                        + " e:x|$x.e, pay:x|$x.pay, dcid:x|$x.dcid, amount:x|($x.notional * $x.rate) * $x.yf]);\n",
                // term-rate coupons, indexed: value date, the index's maturity (end of month kept), the forward
                "let ib = $cp->filter(x|$x.kind == 'IBOR')->join(" + INDICES + ", JoinKind.INNER, {a,b|$a.idx == $b.ix})\n",
                adj("ici", "s", "i", "fol"),
                "  ->extend(~v:x|$x.i_fol)\n",
                "  ->extend(~v3:x|adjust($x.v, $x.tenor, " + MONTHS + "))\n",
                adj("ici", "v", "j", "beom"),
                adj("ici", "v3", "m", "fol", "pre", "mf", "eomb"),
                "  ->extend(~mat:x|if(($x.ieom == 1) && ($x.j_beom == 1), |$x.m_eomb, |" + pick("ibdc", "m") + "))\n",
                df("pcid", "v", "qv"),
                df("pcid", "mat", "qm"),
                "  ->project(~[trade:x|$x.st, leg:x|$x.sl, dir:x|$x.dir, s:x|$x.s, e:x|$x.e, pay:x|$x.pay, dcid:x|$x.dcid,\n",
                "     amount:x|($x.notional * (((($x.qv / $x.qm) - 1.0) / (dateDiff($x.v, $x.mat, " + DAYS
                        + ")->toFloat() / 360.0)) + $x.rate)) * $x.yf]);\n",
                // overnight coupons: value dates are the index calendar's business days; the telescopic part by
                // two discount factors, lookback and lockout days one row each
                "let oc = $cp->filter(x|$x.kind == 'OIS')->join(" + INDICES + ", JoinKind.INNER, {a,b|$a.idx == $b.ix})\n",
                adj("ici", "s", "os", "bk"),
                adj("ici", "e", "oe", "bk", "biz"),
                "  ->extend(~n:x|(($x.oe_bk + 1) - $x.oe_biz) - $x.os_bk)\n",
                "  ->extend(~ilo:x|if($x.lookback == 0, |$x.os_bk + ($x.n - $x.lockout), |$x.os_bk))\n",
                "  ->extend(~ihi:x|$x.os_bk + ($x.n - 1))\n",
                bd("$a.os_bk", "v0"),
                bd("($a.os_bk + ($a.n - $a.lockout))", "vt"),
                df("pcid", "v0", "p0"),
                df("pcid", "vt", "pt"),
                "  ->extend(~tf:x|if($x.lookback == 0, |$x.p0 / $x.pt, |1.0));\n",
                // (a lite gap: on DuckDB an Integer window sum is a HUGEINT, which range refuses; the bounds go through a
                // Float, exact below 2^53)
                "let od = $oc->lateral(t|range(floor($t.ilo->toFloat()), floor($t.ihi->toFloat()) + 1)->flatten(~dd))\n",
                "  ->extend(~di:x|$x.dd->toOne())\n",
                bd("$a.di", "dv"),
                "  ->extend(~i:x|$x.di - $x.os_bk)\n",
                bd("($a.di + 1)", "dn"),
                "  ->extend(~fi:x|($x.os_bk + if($x.i < (($x.n - 1) - $x.lockout), |$x.i, |($x.n - 1) - $x.lockout)) - $x.lookback)\n",
                bd("$a.fi", "fd"),
                bd("($a.fi + 1)", "fn"),
                df("pcid", "fd", "pfd"),
                df("pcid", "fn", "pfn"),
                "  ->extend(~g:x|log(1.0 + (((($x.pfd / $x.pfn) - 1.0) / (dateDiff($x.fd, $x.fn, " + DAYS
                        + ")->toFloat() / 360.0)) * (dateDiff(if($x.i == 0, |$x.s, |$x.dv), if(($x.i + 1) == $x.n, |$x.e,"
                        + " |$x.dn), " + DAYS + ")->toFloat() / 360.0))))\n",
                "  ->groupBy(~[st, sl, s], ~[gs:x|$x.g:y|$y->plus()]);\n",
                "let os = $oc->join($od->project(~[gt:x|$x.st, gl:x|$x.sl, gss:x|$x.s, gs:x|$x.gs]), JoinKind.LEFT,"
                        + " {a,b|(($a.st == $b.gt) && ($a.sl == $b.gl)) && ($a.s == $b.gss)})\n",
                "  ->project(~[trade:x|$x.st, leg:x|$x.sl, dir:x|$x.dir, s:x|$x.s, e:x|$x.e, pay:x|$x.pay, dcid:x|$x.dcid,\n",
                "     amount:x|($x.notional * (((($x.tf * exp(if($x.gs->isEmpty(), |0.0, |$x.gs->toOne()))) - 1.0) / (dateDiff($x.s,"
                        + " $x.e, " + DAYS + ")->toFloat() / 360.0)) + $x.rate)) * $x.yf]);\n",
                "let cpn = $fx->concatenate($ib)->concatenate($os);\n",
                // the FRA (par approximation over the index's dates) and the deposit
                "let fra = #>{e::DB.fras}#->join(" + INDICES + ", JoinKind.INNER, {a,b|$a.fidx == $b.ix})\n",
                "  ->extend(~ccy:x|'EUR')\n",
                DCID,
                adj("ici", "fm", "fz", "fol", "pre", "mf"),
                "  ->extend(~mat:x|" + pick("ibdc", "fz") + ")\n",
                df("pcid", "fv", "qv"),
                df("pcid", "mat", "qm"),
                df("dcid", "fv", "qd"),
                "  ->extend(~tt:x|dateDiff($x.fv, $x.mat, " + DAYS + ")->toFloat() / 360.0)\n",
                "  ->extend(~ff:x|(($x.qv / $x.qm) - 1.0) / $x.tt)\n",
                "  ->project(~[trade:x|$x.trade, pv:x|(((($x.notional * $x.dir->toFloat()) * ($x.ff - $x.k)) * $x.tt) / (1.0 + ($x.ff * $x.tt))) * $x.qd]);\n",
                "let dep = #>{e::DB.deposits}#\n",
                DCID,
                df("dcid", "ds", "qs"),
                df("dcid", "de", "qe"),
                "  ->project(~[trade:x|$x.trade, pv:x|($x.notional * ((1.0 + ($x.k * (dateDiff($x.ds, $x.de, " + DAYS
                        + ")->toFloat() / 360.0))) * $x.qe)) - ($x.notional * $x.qs)]);\n");
    }

    /** Whether the calendars and the grid are reference tables made before the pricing query (SPIKE_REF=staged:
     *  each made by its own lite query, stored by the harness with CREATE TABLE AS its statement, as a materialised
     *  let would be), not lets inside it. */
    static final boolean STAGED = "staged".equals(System.getenv("SPIKE_REF"));

    /** The calendars, the schedules, the coupons, the curves: every let the queries share. */
    static String lib() {
        return STAGED
                ? "let vd = %2026-12-21;\nlet bd = #>{e::DB.bdt}#;\nlet adj = #>{e::DB.adjt}#;\nlet grid = #>{e::DB.gridt}#;\n"
                        + libLegs() + libPrice()
                : libCal() + libLegs() + libCurve() + libPrice();
    }

    /** A reference table's own query: the calendar and curve lets, answering one of them. */
    static String stageQuery(String let) {
        return "{|" + libCal() + libCurve() + "$" + let + ";}";
    }

    static String couponsQuery() {
        return "{|" + lib() + "$cpn" + df("dcid", "pay", "pd")
                + "->project(~[trade:x|$x.trade, leg:x|$x.leg, s:x|$x.s, e:x|$x.e, pay:x|$x.pay, amount:x|$x.amount, df:x|$x.pd])"
                + "->sort([~trade->ascending(), ~leg->ascending(), ~s->ascending()]);}";
    }

    static String npvQuery() {
        return "{|" + lib() + "$cpn->filter(x|$x.pay > $vd)" + df("dcid", "pay", "pd")
                + "->project(~[trade:x|$x.trade, pv:x|($x.dir->toFloat() * $x.amount) * $x.pd])"
                + "->concatenate($fra)->concatenate($dep)"
                + "->groupBy(~[trade], ~[npv:x|$x.pv:y|$y->plus()])->sort(~trade->ascending());}";
    }

    private static final String[][] CONFIGS = {
            {"LINEAR_ZERO", "FLAT_FWD"}, {"LINEAR_ZERO", "FLAT_ZERO"}, {"LOGLINEAR_DF", "FLAT_FWD"},
            {"LOGLINEAR_DF", "FLAT_ZERO"}};

    private static Path dir() {
        return Path.of(System.getProperty("spike.dir"));
    }

    /** A DDL statement as each database spells it: SQLite's REAL, Databricks's backticks (a double quote is a string
     *  there). Snowflake folds the bare table names to upper case, as lite's dialect names them. */
    private static String ddl(String d, DatabaseType type) {
        return switch (type) {
            case SQLite -> d.replace(" DOUBLE", " REAL");
            case Databricks -> d.replace('"', '`');
            default -> d;
        };
    }

    private static void setUp(Fixture f, DatabaseType type) throws Exception {
        for (String t : TABLES) {
            f.execute("DROP TABLE IF EXISTS " + t);
        }
        for (String d : DDL) {
            f.execute(ddl(d, type));
        }
        for (String line : Files.readAllLines(dir().resolve("lr_data.sql"))) {
            String st = line.trim();
            if (st.isEmpty()) {
                continue;
            }
            st = st.substring(0, st.length() - 1);
            if (type == DatabaseType.SQLite) {
                st = st.replace("DATE '", "'");
            }
            f.execute(st);
        }
        f.execute("CREATE TABLE legs_base AS SELECT * FROM legs");
        f.execute(switch (type) {
            case DuckDB -> "INSERT INTO days SELECT range FROM range(0, 10000)";
            case Postgres -> "INSERT INTO days SELECT generate_series(0, 9999)";
            case Snowflake -> "INSERT INTO days SELECT ROW_NUMBER() OVER (ORDER BY SEQ4()) - 1 FROM TABLE(GENERATOR(ROWCOUNT => 10000))";
            case Databricks -> "INSERT INTO days SELECT id FROM range(0, 10000)";
            default -> throw new IllegalStateException("no day numbers on " + type);
        });
    }

    /** The scaled book: copies g = 0 .. copies - 1 of the base book's swaps, those whose g mod shards is shard. Copy g
     *  of trade t is trade t + 100 g, its notional times 1 + (g mod 7) / 8, its rate plus (g mod 11) * 2^-14, its start
     *  and end (g mod 97) days later: every step exact in binary, so each database prices the inputs QuantLib was
     *  given (lr_ref.py's shifted). Copy 0 is the base book. The FRA and the deposit stay on shard 0 alone. */
    private static void book(Fixture f, DatabaseType type, int copies, int shards, int shard) {
        f.execute("DELETE FROM legs");
        f.execute(switch (type) {
            case DuckDB -> "INSERT INTO legs SELECT \"trade\" + 100 * g, \"leg\", \"dir\", \"kind\", \"ccy\","
                    + " \"notional\" * (1 + (g % 7) * 0.125), \"start_d\" + CAST(g % 97 AS INTEGER),"
                    + " \"end_d\" + CAST(g % 97 AS INTEGER), \"months\", \"cal\", \"bdc\", \"eom\", \"paycal\", \"paylag\","
                    + " \"dc\", \"rate\" + CAST(g % 11 AS DOUBLE) * 0.00006103515625, \"idx\", \"lookback\", \"lockout\","
                    + " \"shift\" FROM legs_base, range(0, " + copies + ") t(g) WHERE g % " + shards + " = " + shard;
            case Snowflake -> "INSERT INTO legs SELECT \"trade\" + 100 * g, \"leg\", \"dir\", \"kind\", \"ccy\","
                    + " \"notional\" * (1 + MOD(g, 7) * 0.125), DATEADD(day, MOD(g, 97), \"start_d\"),"
                    + " DATEADD(day, MOD(g, 97), \"end_d\"), \"months\", \"cal\", \"bdc\", \"eom\", \"paycal\", \"paylag\","
                    + " \"dc\", \"rate\" + MOD(g, 11) * 0.00006103515625, \"idx\", \"lookback\", \"lockout\", \"shift\""
                    + " FROM legs_base, (SELECT ROW_NUMBER() OVER (ORDER BY SEQ4()) - 1 AS g FROM TABLE(GENERATOR("
                    + "ROWCOUNT => " + copies + "))) WHERE MOD(g, " + shards + ") = " + shard;
            case Databricks -> "INSERT INTO legs SELECT CAST(`trade` + 100 * g AS INT), `leg`, `dir`, `kind`, `ccy`,"
                    + " `notional` * (1 + (g % 7) * 0.125), date_add(`start_d`, CAST(g % 97 AS INT)),"
                    + " date_add(`end_d`, CAST(g % 97 AS INT)), `months`, `cal`, `bdc`, `eom`, `paycal`, `paylag`, `dc`,"
                    + " `rate` + CAST(g % 11 AS DOUBLE) * CAST(0.00006103515625 AS DOUBLE), `idx`, `lookback`, `lockout`,"
                    + " `shift` FROM legs_base CROSS JOIN (SELECT id AS g FROM range(0, " + copies + ")) gen WHERE g % "
                    + shards + " = " + shard;
            default -> throw new IllegalStateException("no scaled book on " + type);
        });
        if (shard != 0) {
            f.execute("DELETE FROM fras");
            f.execute("DELETE FROM deposits");
        }
    }

    private static void setCurves(Fixture f, String interp, String extrap) {
        f.execute("DELETE FROM curves");
        f.execute("INSERT INTO curves VALUES ('EUR_D', 1, '" + interp + "', '" + extrap + "'), ('EUR_3M', 2, '" + interp
                + "', '" + extrap + "'), ('USD_D', 3, '" + interp + "', '" + extrap + "')");
    }

    private static List<String[]> rows(String csv) {
        List<String[]> out = new ArrayList<>();
        csv.lines().skip(1).filter(l -> !l.isBlank()).forEach(l -> out.add(l.replace("\"", "").split(",", -1)));
        return out;
    }

    /** Both queries' plans on one backend, and the reference tables' own (staged mode). */
    record Plans(ExecutionPlan coupons, ExecutionPlan npv, ExecutionPlan bdStage, ExecutionPlan adjStage,
            ExecutionPlan gridStage) {
    }

    static Plans plans(TestBackend backend) {
        String model = STORE + """
                ###Connection
                RelationalDatabaseConnection e::Conn
                {
                  store: e::DB;
                  %s
                }
                ###Runtime
                Runtime e::RT { mappings: [ ]; connections: [ e::DB: [ c: e::Conn ] ]; }
                """.formatted(backend.connectionBody());
        com.legend.compiler.element.ModelContext ctx = Compiler.compileModel(model);
        return new Plans(Compiler.query(ctx, couponsQuery()).executionPlan("e::RT"),
                Compiler.query(ctx, npvQuery()).executionPlan("e::RT"),
                Compiler.query(ctx, stageQuery("bd")).executionPlan("e::RT"),
                Compiler.query(ctx, stageQuery("adj")).executionPlan("e::RT"),
                Compiler.query(ctx, stageQuery("grid")).executionPlan("e::RT"));
    }

    /** Staged mode: the reference tables made from their own queries' statements, stored with CREATE TABLE AS (lite has
     *  no materialised let; the harness stands in for one). The calendars once, the grid at each curve set-up. A plan
     *  runs first, so the session carries its session statements (the week's first day, the time zone). */
    static void stage(Fixture f, Sessions.Session c, Plans p, boolean calendars) throws Exception {
        if (!STAGED) {
            return;
        }
        long t0 = System.nanoTime();
        PlanCases.write(p.bdStage(), c, Map.of(), PlanCases.Written.CSV::writer);
        List<String[]> made = new ArrayList<>();
        if (calendars) {
            made.add(new String[] {"bdt", p.bdStage().answerSql().statement()});
            made.add(new String[] {"adjt", p.adjStage().answerSql().statement()});
        }
        made.add(new String[] {"gridt", p.gridStage().answerSql().statement()});
        for (String[] m : made) {
            f.execute("DROP TABLE IF EXISTS " + m[0]);
            f.execute("CREATE TABLE " + m[0] + " AS " + m[1]);
        }
        System.out.printf(Locale.ROOT, "SPIKE staged %s in %.0f ms%n", calendars ? "calendars and grid" : "grid",
                (System.nanoTime() - t0) / 1e6);
    }

    /** The curves' set-up, and in staged mode the grid made again. */
    static void curves(Fixture f, Sessions.Session c, Plans p, String interp, String extrap) throws Exception {
        setCurves(f, interp, extrap);
        stage(f, c, p, false);
    }

    /** One run's best time and its answer. */
    record Timed(double ms, String csv) {
    }

    static Timed time(ExecutionPlan plan, Sessions.Session c, int repeats) throws Exception {
        long best = Long.MAX_VALUE;
        String out = null;
        for (int i = 0; i < repeats; i++) {
            long t0 = System.nanoTime();
            out = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
            best = Math.min(best, System.nanoTime() - t0);
        }
        return new Timed(best / 1e6, out);
    }

    /** An NPV answer by trade. */
    static Map<Integer, Double> npvs(String csv) {
        Map<Integer, Double> out = new HashMap<>();
        for (String[] r : rows(csv)) {
            out.put(Integer.parseInt(r[0]), Double.parseDouble(r[1]));
        }
        return out;
    }

    /** QuantLib's NPVs of the scaled book's copies it priced (lr_ref.py), linear zero rates with a flat forward. */
    static Map<Integer, Double> scaledRefs() throws Exception {
        Map<Integer, Double> m = new HashMap<>();
        for (String l : Files.readAllLines(dir().resolve("lr_expected.txt"))) {
            String[] p = l.split(",");
            if (p.length == 4 && p[0].equals("LINEAR_ZERO") && p[1].equals("FLAT_FWD")) {
                m.put(Integer.parseInt(p[2]), Double.parseDouble(p[3]));
            }
        }
        for (String l : Files.readAllLines(dir().resolve("lr_scaled_expected.txt"))) {
            if (!l.isBlank()) {
                String[] p = l.split(",");
                m.put(Integer.parseInt(p[0]), Double.parseDouble(p[1]));
            }
        }
        return m;
    }

    /** The answer's trades QuantLib priced, and the worst difference. */
    static String vsQuantLib(Map<Integer, Double> lite, Map<Integer, Double> refs) {
        int n = 0;
        double worst = 0;
        for (Map.Entry<Integer, Double> e : refs.entrySet()) {
            Double v = lite.get(e.getKey());
            if (v != null) {
                n++;
                worst = Math.max(worst, Math.abs(v - e.getValue()));
            }
        }
        return String.format(Locale.ROOT, "%d trades against QuantLib, worst |diff| %.2e", n, worst);
    }

    /** Whether two answers price the same trades, and how close. */
    static String same(Map<Integer, Double> a, Map<Integer, Double> b) {
        if (!a.keySet().equals(b.keySet())) {
            return "DIFFERENT TRADES: " + a.size() + " against " + b.size();
        }
        int exact = 0;
        double worst = 0;
        for (Map.Entry<Integer, Double> e : a.entrySet()) {
            double x = e.getValue();
            double y = b.get(e.getKey());
            if (Double.compare(x, y) == 0) {
                exact++;
            }
            worst = Math.max(worst, Math.abs(x - y) / Math.max(1.0, Math.abs(y)));
        }
        return String.format(Locale.ROOT, "the same %d trades, %d bit for bit, worst relative difference %.1e",
                a.size(), exact, worst);
    }

    /** The base book on an open session: coupon by coupon against QuantLib, then the NPVs under four curve set-ups. */
    static void base(String label, Plans p, Sessions.Session c, Fixture f, int repeats) throws Exception {
        // coupon by coupon, against QuantLib, linear zero rates with a flat forward after the last knot
        curves(f, c, p, "LINEAR_ZERO", "FLAT_FWD");
        String csv;
        try {
            csv = PlanCases.write(p.coupons(), c, Map.of(), PlanCases.Written.CSV::writer);
        } catch (Throwable t) {
            System.out.println(label + ": RUN REFUSED: " + String.valueOf(t).lines().findFirst().orElse(""));
            System.out.println("SQL_BEGIN\n" + p.coupons().answerSql().statement() + "\nSQL_END");
            throw t;
        }
        Map<String, String[]> ql = new LinkedHashMap<>();
        for (String l : Files.readAllLines(dir().resolve("lr_coupons.txt"))) {
            if (!l.isBlank()) {
                String[] q = l.split(",");
                ql.put(q[0] + "|" + q[1] + "|" + q[2], q);
            }
        }
        int matched = 0;
        int bad = 0;
        double worst = 0;
        Map<String, String[]> lite = new LinkedHashMap<>();
        for (String[] r : rows(csv)) {
            lite.put(r[0] + "|" + r[1] + "|" + r[2], r);
        }
        for (Map.Entry<String, String[]> q : ql.entrySet()) {
            String[] r = lite.get(q.getKey());
            String[] w = q.getValue();
            if (r == null) {
                if (bad++ < 30) {
                    System.out.println(label + " MISSING coupon " + String.join(",", w));
                }
                continue;
            }
            double a = Double.parseDouble(r[5]);
            double want = Double.parseDouble(w[5]);
            boolean datesOk = r[3].equals(w[3]) && r[4].equals(w[4]);
            double rel = Math.abs(a - want) / Math.max(1.0, Math.abs(want));
            if (!datesOk || rel > 1e-9) {
                if (bad++ < 30) {
                    System.out.println(label + " DIFF " + q.getKey() + ": lite e=" + r[3] + " pay=" + r[4] + " amount="
                            + r[5] + " | QuantLib e=" + w[3] + " pay=" + w[4] + " amount=" + w[5]);
                }
            } else {
                matched++;
            }
            worst = Math.max(worst, rel);
        }
        for (String k : lite.keySet()) {
            if (!ql.containsKey(k) && bad++ < 30) {
                System.out.println(label + " EXTRA coupon " + String.join(",", lite.get(k)));
            }
        }
        System.out.printf(Locale.ROOT, "%s coupons: %d of %d match QuantLib (dates exact, amounts worst %.1e rel)%n",
                label, matched, ql.size(), worst);
        // NPVs, four curve set-ups
        Map<String, Double> want = new LinkedHashMap<>();
        for (String l : Files.readAllLines(dir().resolve("lr_expected.txt"))) {
            if (!l.isBlank()) {
                String[] q = l.split(",");
                want.put(q[0] + "|" + q[1] + "|" + q[2], Double.parseDouble(q[3]));
            }
        }
        for (String[] cfg : CONFIGS) {
            curves(f, c, p, cfg[0], cfg[1]);
            Timed t = time(p.npv(), c, repeats);
            double worstAbs = 0;
            StringBuilder detail = new StringBuilder();
            for (String[] r : rows(t.csv())) {
                Double w = want.get(cfg[0] + "|" + cfg[1] + "|" + r[0]);
                double v = Double.parseDouble(r[1]);
                double d = w == null ? Double.NaN : v - w;
                worstAbs = Math.max(worstAbs, Math.abs(d));
                detail.append(String.format(Locale.ROOT, " %s:%.2e", r[0], d));
            }
            System.out.printf(Locale.ROOT, "%s %s/%s: best %.1f ms, worst |lite - QuantLib| %.2e on notionals 1e6-2e7;%s%n",
                    label, cfg[0], cfg[1], t.ms(), worstAbs, detail);
        }
    }

    static void run(TestBackend backend, int repeats) throws Exception {
        String label = "SPIKE " + backend.type() + " LR";
        Plans p;
        try {
            p = plans(backend);
        } catch (Throwable t) {
            System.out.println(label + ": PLAN REFUSED: " + t);
            return;
        }
        System.out.println(label + ": npv SQL " + p.npv().answerSql().statement().length() + " chars; coupons SQL "
                + p.coupons().answerSql().statement().length() + " chars");
        try (Sessions.Session c = backend.openSession(); Fixture f = Fixture.on(c, backend.type())) {
            setUp(f, backend.type());
            stage(f, c, p, true);
            base(label, p, c, f, repeats);
        }
        if (backend.type() == DatabaseType.DuckDB) {
            System.out.println("SQL_BEGIN npv\n" + p.npv().answerSql().statement() + "\nSQL_END");
        }
    }

    static int copies() {
        String c = System.getenv("SPIKE_COPIES");
        return c == null ? 14286 : Integer.parseInt(c);
    }

    /** The scaled book on DuckDB: one database at growing sizes, then the whole book split across 2 and 4 databases
     *  pricing at once, each answer checked against the one database's and QuantLib's. */
    static void scale() throws Exception {
        TestBackend duck = TestBackends.platform();
        Plans p = plans(duck);
        int copies = copies();
        Map<Integer, Double> refs = scaledRefs();
        String label = "SPIKE SCALE " + duck.type();
        Map<Integer, Double> single = null;
        try (Sessions.Session c = duck.openSession(); Fixture f = Fixture.on(c, duck.type())) {
            setUp(f, duck.type());
            stage(f, c, p, true);
            curves(f, c, p, "LINEAR_ZERO", "FLAT_FWD");
            for (int n : new int[] {1, copies / 8, copies / 4, copies / 2, copies}) {
                long t0 = System.nanoTime();
                book(f, duck.type(), n, 1, 0);
                double made = (System.nanoTime() - t0) / 1e6;
                Timed t = time(p.npv(), c, n == 1 ? 3 : 2);
                Map<Integer, Double> got = npvs(t.csv());
                int swaps = got.size() - 2;
                System.out.printf(Locale.ROOT, "%s one DuckDB, 4 threads: %d swaps: best %.0f ms, %.1f us a swap (book made"
                        + " in %.0f ms); %s%n", label, swaps, t.ms(), t.ms() * 1000 / swaps, made, vsQuantLib(got, refs));
                if (n == copies) {
                    single = got;
                }
            }
        }
        for (int k : new int[] {2, 4}) {
            shards(duck, p, copies, k, single, refs, label);
        }
    }

    /** The book split by copy across k DuckDBs, each its own in-memory database with 4 / k threads, all pricing at
     *  once; the best of two waves. */
    static void shards(TestBackend duck, Plans p, int copies, int k, Map<Integer, Double> single,
            Map<Integer, Double> refs, String label) throws Exception {
        List<Sessions.Session> sessions = new ArrayList<>();
        List<Fixture> fixtures = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(k);
        try {
            for (int i = 0; i < k; i++) {
                Sessions.Session c = duck.openSession();
                sessions.add(c);
                Fixture f = Fixture.on(c, duck.type());
                fixtures.add(f);
                f.execute("SET threads = " + (4 / k));
                f.execute("SET memory_limit = '" + (12 / k) + "GB'");
                setUp(f, duck.type());
                stage(f, c, p, true);
                curves(f, c, p, "LINEAR_ZERO", "FLAT_FWD");
                book(f, duck.type(), copies, k, i);
            }
            double bestWall = Double.MAX_VALUE;
            Map<Integer, Double> union = null;
            double[] each = null;
            for (int wave = 0; wave < 2; wave++) {
                List<Future<Timed>> runs = new ArrayList<>();
                long t0 = System.nanoTime();
                for (int i = 0; i < k; i++) {
                    Sessions.Session c = sessions.get(i);
                    runs.add(pool.submit(() -> time(p.npv(), c, 1)));
                }
                Map<Integer, Double> u = new HashMap<>();
                double[] e = new double[k];
                for (int i = 0; i < k; i++) {
                    Timed t = runs.get(i).get();
                    e[i] = t.ms();
                    u.putAll(npvs(t.csv()));
                }
                double wall = (System.nanoTime() - t0) / 1e6;
                if (wall < bestWall) {
                    bestWall = wall;
                    union = u;
                    each = e;
                }
            }
            StringBuilder shardMs = new StringBuilder();
            for (double e : each) {
                shardMs.append(shardMs.length() == 0 ? "" : ", ").append(Math.round(e));
            }
            System.out.printf(Locale.ROOT, "%s %d DuckDBs at once, %d threads each: %d swaps: wall %.0f ms (each shard"
                    + " %s ms); against one DuckDB: %s; %s%n", label, k, 4 / k, union.size() - 2, bestWall, shardMs,
                    single == null ? "(not run)" : same(union, single), vsQuantLib(union, refs));
        } finally {
            pool.shutdownNow();
            for (Fixture f : fixtures) {
                f.close();
            }
            for (Sessions.Session c : sessions) {
                c.close();
            }
        }
    }

    /** The base book and then the scaled book on a cloud warehouse at its present size, against QuantLib and against
     *  DuckDB's answer for the whole book. The result cache is off in the harness's session, so each run computes. */
    static void cloud(DatabaseType type) throws Exception {
        int copies = copies();
        Map<Integer, Double> refs = scaledRefs();
        TestBackend duck = TestBackends.platform();
        Plans dp = plans(duck);
        Map<Integer, Double> duckAnswer;
        try (Sessions.Session c = duck.openSession(); Fixture f = Fixture.on(c, duck.type())) {
            setUp(f, duck.type());
            stage(f, c, dp, true);
            curves(f, c, dp, "LINEAR_ZERO", "FLAT_FWD");
            book(f, duck.type(), copies, 1, 0);
            Timed t = time(dp.npv(), c, 1);
            duckAnswer = npvs(t.csv());
            System.out.printf(Locale.ROOT, "SPIKE CLOUD DuckDB reference: %d swaps in %.0f ms%n", duckAnswer.size() - 2,
                    t.ms());
        }
        TestBackend backend = TestBackends.of(type);
        String label = "SPIKE " + type + " LR";
        Plans p;
        try {
            p = plans(backend);
        } catch (Throwable t) {
            System.out.println(label + ": PLAN REFUSED: " + t);
            return;
        }
        System.out.println(label + ": npv SQL " + p.npv().answerSql().statement().length() + " chars; coupons SQL "
                + p.coupons().answerSql().statement().length() + " chars");
        try (Sessions.Session c = type == DatabaseType.Snowflake ? backend.openWorkspaceSession() : backend.openSession();
                Fixture f = Fixture.on(c, type)) {
            String schema = null;
            try {
                if (type == DatabaseType.Databricks) {
                    schema = "lite_spike_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                    f.execute("CREATE SCHEMA " + schema);
                    f.execute("USE SCHEMA " + schema);
                }
                f.execute(type == DatabaseType.Snowflake ? "ALTER SESSION SET USE_CACHED_RESULT = FALSE"
                        : "SET use_cached_result = false");
                long t0 = System.nanoTime();
                setUp(f, type);
                System.out.printf(Locale.ROOT, "%s: tables made and loaded in %.0f ms%n", label,
                        (System.nanoTime() - t0) / 1e6);
                stage(f, c, p, true);
                base(label, p, c, f, 1);
                curves(f, c, p, "LINEAR_ZERO", "FLAT_FWD");
                t0 = System.nanoTime();
                book(f, type, copies, 1, 0);
                System.out.printf(Locale.ROOT, "%s: the scaled book made in %.0f ms%n", label,
                        (System.nanoTime() - t0) / 1e6);
                for (int run = 1; run <= 2; run++) {
                    Timed t;
                    try {
                        t = time(p.npv(), c, 1);
                    } catch (Throwable e) {
                        System.out.println(label + ": SCALED RUN REFUSED: " + String.valueOf(e).lines().findFirst()
                                .orElse(""));
                        throw e;
                    }
                    Map<Integer, Double> got = npvs(t.csv());
                    if (type == DatabaseType.Snowflake) {
                        try (Fixture.Read r = f.read("SELECT compilation_time, execution_time FROM TABLE("
                                + "INFORMATION_SCHEMA.QUERY_HISTORY_BY_SESSION(RESULT_LIMIT => 20)) WHERE query_text LIKE 'WITH%'"
                                + " ORDER BY start_time DESC LIMIT 1")) {
                            System.out.println(label + " scaled book, run " + run + ": Snowflake compiled in "
                                    + r.rows().get(0).get(0) + " ms, executed in " + r.rows().get(0).get(1) + " ms");
                        }
                    }
                    System.out.printf(Locale.ROOT, "%s scaled book, run %d: %d swaps in %.0f ms, %.1f us a swap; %s;"
                            + " against DuckDB: %s%n", label, run, got.size() - 2, t.ms(), t.ms() * 1000 / (got.size() - 2),
                            vsQuantLib(got, refs), same(got, duckAnswer));
                }
            } finally {
                if (schema != null) {
                    f.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
                }
            }
        }
    }

    @Test
    void spike() throws Exception {
        String only = System.getenv("SPIKE_ONLY");
        if (only == null) {
            run(TestBackends.platform(), 3);
            return;
        }
        switch (only) {
            case "Postgres" -> run(TestBackends.of(DatabaseType.Postgres), 1);
            case "Scale" -> scale();
            case "Snowflake" -> cloud(DatabaseType.Snowflake);
            case "Databricks" -> cloud(DatabaseType.Databricks);
            default -> throw new IllegalStateException("SPIKE_ONLY is Postgres, Scale, Snowflake or Databricks, not "
                    + only);
        }
    }
}
