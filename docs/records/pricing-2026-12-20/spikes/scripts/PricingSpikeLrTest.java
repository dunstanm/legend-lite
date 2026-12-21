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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
    };

    private static final String[] TABLES = {"cals", "holiday", "knots", "curves", "legs", "indices", "fras", "deposits"};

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

    /** The calendars, the schedules, the coupons, the curves: every let the queries share. */
    static String lib() {
        return String.join("",
                "let vd = %2026-12-21;\n",
                // calendar days, business days numbered by a running count, keyed by calendar number
                "let cd = #>{e::DB.cals}#->lateral(t|range(0, 8500)->flatten(~k))\n",
                "  ->project(~[cal:x|$x.cal, ci:x|$x.ci, k:x|$x.k->toOne(), d:x|adjust(%2026-12-01, $x.k->toOne(), " + DAYS + ")])\n",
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
                "     beom:x|if($x.nf->isEmpty(), |0, |if(monthNumber($x.nf->toOne()) == monthNumber($x.d), |0, |1))]);\n",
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
                "let raw = $lg->lateral(t|range(1, 131)->flatten(~k))\n",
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
                "  ->extend(~yf:x|" + yf("dc", "s", "e") + ");\n",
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
                "let grid = #>{e::DB.curves}#->lateral(t|range(0, 8200)->flatten(~k))\n",
                "  ->project(~[gc:x|$x.curve, gkey:x|($x.cid * 100000) + $x.k->toOne(), t:x|$x.k->toOne()->toFloat() / 365.0])\n",
                "  ->join($seg, JoinKind.INNER, {a,b|((($a.gc == $b.sc) && ($a.t >= $b.a)) && ($a.t <= $b.b)) && (($a.t > $b.a) || ($b.a == 0.0))})\n",
                "  ->project(~[gkey:x|$x.gkey, df:x|exp(0.0 - if($x.kind == 'E', |$x.ya + ($x.sl * ($x.t - $x.a)),\n",
                "     |if($x.interp == 'LINEAR_ZERO', |($x.za + (($x.zb - $x.za) * (($x.t - $x.a) / ($x.b - $x.a)))) * $x.t,\n",
                "     |$x.ya + (($x.yb - $x.ya) * (($x.t - $x.a) / ($x.b - $x.a))))))]);\n",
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
                "let od = $oc->join($bd->project(~[di:x|$x.bkey, dv:x|$x.bt]), JoinKind.INNER,"
                        + " {a,b|($b.di >= $a.ilo) && ($b.di <= $a.ihi)})\n",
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

    private static void setUp(Fixture f, DatabaseType type) throws Exception {
        for (String t : TABLES) {
            f.execute("DROP TABLE IF EXISTS " + t);
        }
        for (String d : DDL) {
            f.execute(type == DatabaseType.SQLite ? d.replace(" DOUBLE", " REAL") : d);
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

    static void run(TestBackend backend, int repeats) throws Exception {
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
        String label = "SPIKE " + backend.type() + " LR";
        ExecutionPlan cpPlan;
        ExecutionPlan npvPlan;
        try {
            cpPlan = Compiler.query(ctx, couponsQuery()).executionPlan("e::RT");
            npvPlan = Compiler.query(ctx, npvQuery()).executionPlan("e::RT");
        } catch (Throwable t) {
            System.out.println(label + ": PLAN REFUSED: " + t);
            return;
        }
        String sql = npvPlan.answerSql().statement();
        System.out.println(label + ": npv SQL " + sql.length() + " chars; coupons SQL "
                + cpPlan.answerSql().statement().length() + " chars");
        try (Sessions.Session c = backend.openSession(); Fixture f = Fixture.on(c, backend.type())) {
            setUp(f, backend.type());
            // coupon by coupon, against QuantLib, linear zero rates with a flat forward after the last knot
            setCurves(f, "LINEAR_ZERO", "FLAT_FWD");
            String csv;
            try {
                csv = PlanCases.write(cpPlan, c, Map.of(), PlanCases.Written.CSV::writer);
            } catch (Throwable t) {
                System.out.println(label + ": RUN REFUSED: " + String.valueOf(t).lines().findFirst().orElse(""));
                if (backend.type() == DatabaseType.DuckDB) {
                    System.out.println("SQL_BEGIN\n" + cpPlan.answerSql().statement() + "\nSQL_END");
                }
                return;
            }
            Map<String, String[]> ql = new LinkedHashMap<>();
            for (String l : Files.readAllLines(dir().resolve("lr_coupons.txt"))) {
                if (!l.isBlank()) {
                    String[] p = l.split(",");
                    ql.put(p[0] + "|" + p[1] + "|" + p[2], p);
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
                String[] p = q.getValue();
                if (r == null) {
                    if (bad++ < 30) {
                        System.out.println(label + " MISSING coupon " + String.join(",", p));
                    }
                    continue;
                }
                double a = Double.parseDouble(r[5]);
                double want = Double.parseDouble(p[5]);
                boolean datesOk = r[3].equals(p[3]) && r[4].equals(p[4]);
                double rel = Math.abs(a - want) / Math.max(1.0, Math.abs(want));
                if (!datesOk || rel > 1e-9) {
                    if (bad++ < 30) {
                        System.out.println(label + " DIFF " + q.getKey() + ": lite e=" + r[3] + " pay=" + r[4] + " amount="
                                + r[5] + " | QuantLib e=" + p[3] + " pay=" + p[4] + " amount=" + p[5]);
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
                    String[] p = l.split(",");
                    want.put(p[0] + "|" + p[1] + "|" + p[2], Double.parseDouble(p[3]));
                }
            }
            for (String[] cfg : CONFIGS) {
                setCurves(f, cfg[0], cfg[1]);
                long best = Long.MAX_VALUE;
                String out = null;
                for (int i = 0; i < repeats; i++) {
                    long t0 = System.nanoTime();
                    out = PlanCases.write(npvPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                    best = Math.min(best, System.nanoTime() - t0);
                }
                double worstAbs = 0;
                StringBuilder detail = new StringBuilder();
                for (String[] r : rows(out)) {
                    Double w = want.get(cfg[0] + "|" + cfg[1] + "|" + r[0]);
                    double v = Double.parseDouble(r[1]);
                    double d = w == null ? Double.NaN : v - w;
                    worstAbs = Math.max(worstAbs, Math.abs(d));
                    detail.append(String.format(Locale.ROOT, " %s:%.2e", r[0], d));
                }
                System.out.printf(Locale.ROOT, "%s %s/%s: best %.1f ms, worst |lite - QuantLib| %.2e on notionals 1e6-2e7;%s%n",
                        label, cfg[0], cfg[1], best / 1e6, worstAbs, detail);
            }
        }
        if (backend.type() == DatabaseType.DuckDB) {
            System.out.println("SQL_BEGIN npv\n" + sql + "\nSQL_END");
        }
    }

    @Test
    void spike() throws Exception {
        String only = System.getenv("SPIKE_ONLY");
        if ("Postgres".equals(only)) {
            run(TestBackends.of(DatabaseType.Postgres), 1);
            return;
        }
        run(TestBackends.platform(), 3);
        if (only == null) {
            run(TestBackends.of(DatabaseType.SQLite), 1);
            run(TestBackends.of(DatabaseType.H2), 1);
        }
    }
}
