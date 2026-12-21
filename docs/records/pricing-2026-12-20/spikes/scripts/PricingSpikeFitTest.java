package com.legend.integration;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.exec.Sessions;
import com.legend.executionplan.ExecutionPlan;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackend;
import com.legend.testbackend.TestBackends;
import com.legend.testcases.PlanCases;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** SPIKE (2026-12-21, pricing spikes, not for main): joint multi-curve calibration and adjoint quote risk
 *  inside the database using {@code meta::legend::lite::recurse}, with named Pure functions:
 *  <ul>
 *    <li>{@code e::skinnyJac(rates)} -- exact analytic skinny Jacobian ({@code LIN_ZERO});</li>
 *    <li>{@code e::invertLowerTriFrom(jmat, n)} -- 1-window forward substitution for {@code L0^-1};</li>
 *    <li>{@code e::invertFullGJFrom(jmat, n)} -- 2-window dense Gauss-Jordan for {@code J0^-1};</li>
 *    <li>{@code e::fitCurvesWithH(h0, cap, tol)} / {@code e::fitCurvesFrozenWithH(h0, cap, tol)} -- simplified
 *        Newton with frozen starting inverse, with and without 1-step Anderson acceleration (clamped to [-5, 5]);</li>
 *    <li>{@code e::fitCurves(n, cap, tol)} -- single self-contained Pure function computing {@code J0},
 *        {@code L0^-1}, and the iterative fit end to end;</li>
 *    <li>{@code e::adjointBackSubLT(n)}, {@code e::adjointDefectLT(n, maxSweeps, tol)}, and
 *        {@code e::adjointFromInvJ(n)} -- in-database adjoint quote deltas ({@code J*^T lambda = g})
 *        with no Java iteration loops.</li>
 *  </ul>
 *  Intermediate tables ({@code jmat}, {@code h0}, {@code fitted}) are staged directly in SQL via
 *  {@code INSERT INTO ... SELECT}. Reports measurements against {@code fit_ref.py} data; asserts nothing. */
class PricingSpikeFitTest {

    // ---- Dataset loader (matches fit_ref.py output, LIN_ZERO) ----

    record InstDef(int id, String kind, double start, double tenor, double blendAlpha,
                   int discCurve, int projCurve, int discCurve2, int projCurve2,
                   double fixedFreq, double floatFreq) {
        int kindCode() {
            return switch (kind) {
                case "OIS" -> 0;
                case "IRS" -> 1;
                case "BLEND" -> 2;
                case "FXFWD" -> 3;
                case "XCCY" -> 4;
                default -> throw new IllegalArgumentException("Unknown kind " + kind);
            };
        }
    }

    record ScenData(int id, String label, double[] quotes, double[] init, double[] refRates) {}

    record Dataset(
            String name,
            String interp,
            List<double[]> curveTenors,
            int[] curveOffsets,
            int[] instCurve,
            List<InstDef> insts,
            List<ScenData> scens,
            double[][] jacBase,
            double[][] invBase,
            double[] portfolioG,
            double[] lambdaRef,
            Map<String, String> meta
    ) {
        int n() { return insts.size(); }
    }

    // LIN_ZERO exponent weights: -ln D(t) = w0*r[k] + wp*r[k+1].
    // Wider or less-local interpolation stencils extend the same table by adding neighbor weights.
    record Weights(int curveId, int k, double w0, double wp) {}

    private static Dataset load(String file) throws Exception {
        Path p = Path.of(System.getProperty("spike.dir"), file);
        String interp = "LIN_ZERO";
        int nScen = 0;
        Map<Integer, double[]> ctMap = new LinkedHashMap<>();
        List<InstDef> insts = new ArrayList<>();
        Map<Integer, String> labels = new LinkedHashMap<>();
        Map<Integer, double[]> quotes = new HashMap<>(), inits = new HashMap<>(), refs = new HashMap<>();
        Map<Integer, String> jacLines = new HashMap<>(), invLines = new HashMap<>();
        double[] gVec = null, lamVec = null;
        Map<String, String> meta = new LinkedHashMap<>();
        for (String raw : Files.readAllLines(p)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] tok = line.split("\\s+");
            switch (tok[0]) {
                case "INTERP" -> interp = tok[1];
                case "N_SCEN" -> nScen = Integer.parseInt(tok[1]);
                case "META" -> meta.put(tok[1], tok[2]);
                case "CURVE_TENORS" -> ctMap.put(Integer.parseInt(tok[1]), parseDoubles(tok, 2));
                case "INST" -> insts.add(new InstDef(
                        Integer.parseInt(tok[1]), tok[2],
                        Double.parseDouble(tok[3]), Double.parseDouble(tok[4]), Double.parseDouble(tok[5]),
                        Integer.parseInt(tok[6]), Integer.parseInt(tok[7]),
                        Integer.parseInt(tok[8]), Integer.parseInt(tok[9]),
                        Double.parseDouble(tok[10]), Double.parseDouble(tok[11])));
                case "SCEN" -> labels.put(Integer.parseInt(tok[1]), tok[2]);
                case "QUOTES" -> quotes.put(Integer.parseInt(tok[1]), parseDoubles(tok, 2));
                case "INIT" -> inits.put(Integer.parseInt(tok[1]), parseDoubles(tok, 2));
                case "RATES" -> refs.put(Integer.parseInt(tok[1]), parseDoubles(tok, 2));
                case "JAC0" -> jacLines.put(Integer.parseInt(tok[1]), line);
                case "INV0" -> invLines.put(Integer.parseInt(tok[1]), line);
                case "PORTFOLIO_G" -> gVec = parseDoubles(tok, 1);
                case "LAMBDA_REF" -> lamVec = parseDoubles(tok, 1);
                default -> { }
            }
        }
        List<double[]> curveTenors = new ArrayList<>();
        int[] curveOffsets = new int[ctMap.size()];
        int acc = 0;
        for (int cid = 0; cid < ctMap.size(); cid++) {
            curveOffsets[cid] = acc;
            double[] ct = ctMap.get(cid);
            curveTenors.add(ct);
            acc += ct.length;
        }
        int[] instCurve = new int[acc];
        for (int cid = 0; cid < curveTenors.size(); cid++) {
            for (int j = 0; j < curveTenors.get(cid).length; j++) {
                instCurve[curveOffsets[cid] + j] = cid;
            }
        }
        int n = insts.size();
        List<ScenData> scens = new ArrayList<>();
        for (int s = 0; s < nScen; s++) {
            scens.add(new ScenData(s, labels.get(s), quotes.get(s), inits.get(s), refs.get(s)));
        }
        double[][] jacBase = null;
        if (!jacLines.isEmpty()) {
            jacBase = new double[n][n];
            for (var e : jacLines.entrySet()) {
                String[] tok = e.getValue().split("\\s+");
                for (int idx = 2; idx < tok.length; idx++) {
                    String[] kv = tok[idx].split(":");
                    jacBase[e.getKey()][Integer.parseInt(kv[0])] = Double.parseDouble(kv[1]);
                }
            }
        }
        double[][] invBase = null;
        if (!invLines.isEmpty()) {
            invBase = new double[n][n];
            for (var e : invLines.entrySet()) {
                invBase[e.getKey()] = parseDoubles(e.getValue().split("\\s+"), 2);
            }
        }
        return new Dataset(file, interp, curveTenors, curveOffsets, instCurve, insts, scens, jacBase, invBase, gVec, lamVec, meta);
    }

    private static double[] parseDoubles(String[] tok, int from) {
        double[] out = new double[tok.length - from];
        for (int i = from; i < tok.length; i++) out[i - from] = Double.parseDouble(tok[i]);
        return out;
    }

    private static List<double[]> coupons(double start, double tenor, double step) {
        List<Double> pts = new ArrayList<>();
        double end = Math.round((start + tenor) * 1e10) / 1e10;
        double startR = Math.round(start * 1e10) / 1e10;
        double t = end;
        while (t > startR + 1e-9) {
            pts.add(Math.round(t * 1e10) / 1e10);
            t -= step;
        }
        pts.add(startR);
        pts.sort(Double::compareTo);
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < pts.size() - 1; i++) {
            double ts = pts.get(i), te = pts.get(i + 1);
            out.add(new double[] {ts, te, Math.round((te - ts) * 1e10) / 1e10});
        }
        return out;
    }

    private static Weights evalWeights(Dataset d, int curveId, double t) {
        if (!"LIN_ZERO".equals(d.interp)) {
            throw new IllegalArgumentException("Unsupported interp: " + d.interp);
        }
        double[] tenors = d.curveTenors.get(curveId);
        int off = d.curveOffsets[curveId];
        int n = tenors.length;
        if (t <= 0.0) return new Weights(curveId, off, 0.0, 0.0);
        if (t <= tenors[0]) return new Weights(curveId, off, t, 0.0);
        if (t >= tenors[n - 1]) return new Weights(curveId, off + n - 1, t, 0.0);
        for (int k = 0; k < n - 1; k++) {
            if (tenors[k] <= t && t <= tenors[k + 1]) {
                if (Math.abs(t - tenors[k]) < 1e-12) return new Weights(curveId, off + k, t, 0.0);
                if (Math.abs(t - tenors[k + 1]) < 1e-12) return new Weights(curveId, off + k + 1, t, 0.0);
                double w = (t - tenors[k]) / (tenors[k + 1] - tenors[k]);
                return new Weights(curveId, off + k, t * (1.0 - w), t * w);
            }
        }
        return new Weights(curveId, off + n - 1, t, 0.0);
    }

    // ---- Shared Pure expressions for par rates & chain-rule sensitivities ----

    private static final String PAR_EXPR =
            "if($x.kind->toOne() == 0, |$x.p_ois,"
            + " |if($x.kind->toOne() == 1, |$x.p_irs,"
            + " |if($x.kind->toOne() == 2, |((1.0 - $x.alpha->toOne()) * $x.p_ois) + ($x.alpha->toOne() * $x.p_irs),"
            + " |if($x.kind->toOne() == 3, |$x.p_fx,"
            + " |$x.p_xccy))))";

    private static final String SENS_EXPR = String.join("\n",
            "if($x.role == 8, |if($x.kind == 3, |0.0, |(0.0 - ($x.ipar * $x.dt)) / if($x.iann > 0.0, |$x.iann, |1.0)),",
            "|if($x.role == 0, |($x.w_f * if($x.cpe > 0.0, |($x.cps / $x.cpe) - 1.0, |0.0)) / if($x.iann > 0.0, |$x.iann, |1.0),",
            "|if($x.role == 1, |($x.w_f * if($x.cpe > 0.0, |$x.cdd / $x.cpe, |0.0)) / if($x.iann > 0.0, |$x.iann, |1.0),",
            "|if($x.role == 2, |(0.0 - ($x.w_f * if($x.cpe > 0.0, |($x.cdd * $x.cps) / ($x.cpe * $x.cpe), |0.0))) / if($x.iann > 0.0, |$x.iann, |1.0),",
            "|if($x.role == 3, |if($x.kind == 3, |1.0 / if($x.ime > 0.0, |$x.ime, |1.0), |$x.w_m / if($x.iann > 0.0, |$x.iann, |1.0)),",
            "|if($x.role == 4, |if($x.kind == 3, |(0.0 - $x.ims) / if($x.ime > 0.0, |$x.ime * $x.ime, |1.0), |(0.0 - $x.w_m) / if($x.iann > 0.0, |$x.iann, |1.0)),",
            "|if($x.role == 5, |if($x.kind == 4, |if($x.cupe > 0.0, |($x.cups / $x.cupe) - 1.0, |0.0) / if($x.iann > 0.0, |$x.iann, |1.0), |0.0),",
            "|if($x.role == 6, |if($x.kind == 4, |if($x.cupe > 0.0, |$x.cud / $x.cupe, |0.0) / if($x.iann > 0.0, |$x.iann, |1.0), |0.0),",
            "|if($x.kind == 4, |(0.0 - if($x.cupe > 0.0, |($x.cud * $x.cups) / ($x.cupe * $x.cupe), |0.0)) / if($x.iann > 0.0, |$x.iann, |1.0), |0.0)))))))))");

    private static String fitFunctionBody(boolean useAA) {
        String aaBlock = useAA
                ? String.join("\n",
                "    ->extend(~dp:x|$x.p - $x.pprev)",
                "    ->extend(over(~scen), ~[",
                "      aanum:{p,w,r|$r.p * ($r.p - $r.pprev)}:y|$y->plus(),",
                "      aaden:{p,w,r|($r.p - $r.pprev) * ($r.p - $r.pprev)}:y|$y->plus()])",
                "    ->extend(~gamma:x|if(($x.it > 0) && ($x.aaden > 1e-30), |max(0.0 - 5.0, min(5.0, $x.aanum / $x.aaden)), |0.0))",
                "    ->extend(~rnew:x|if($x.conv == 1, |$x.r, |($x.r + $x.p) - ($x.gamma * (($x.r - $x.rprev) + $x.dp))))")
                : "    ->extend(~rnew:x|if($x.conv == 1, |$x.r, |$x.r + $x.p))";
        return String.join("\n",
                "  let u_cpn = #>{e::DB.cpn_eval}#->project(~[tag:x|0, inst:x|$x.inst, kind:x|$x.kind, cpn:x|$x.cpn,",
                "    role:x|$x.role, uk:x|$x.k, ucurve:x|$x.curve, w0:x|$x.w0, wp:x|$x.wp, dt:x|$x.dt, alpha:x|$x.alpha]);",
                "  let u_st = #>{e::DB.inst_meta}#->project(~[tag:x|1, inst:x|$x.inst, kind:x|-1, cpn:x|-99,",
                "    role:x|-1, uk:x|$x.inst, ucurve:x|$x.curve, w0:x|0.0, wp:x|0.0, dt:x|0.0, alpha:x|0.0]);",
                "  let u_all = $u_cpn->concatenate($u_st);",
                "  let s0 = #>{e::DB.state0}#->project(~[scen:x|$x.scen, k:x|$x.k, curve:x|$x.curve,",
                "    r:x|$x.r, q:x|$x.q, rprev:x|$x.r, pprev:x|0.0, it:x|0, done:x|0]);",
                "  let w = meta::legend::lite::recurse($s0, st|$st",
                "    ->filter(x|($x.done == 0) && ($x.it < $cap))",
                "    ->extend(over(~[scen, curve], ~k->ascending()), ~rn:{p,w,x|$p->lead($x).r})",
                "    ->join($u_all, JoinKind.INNER, {a,b|($a.k == $b.uk) && ($a.curve == $b.ucurve)})",
                "    ->extend(~neglog:x|if($x.tag == 1, |0.0, |($x.w0 * $x.r) + if($x.wp == 0.0, |0.0, |$x.wp * $x.rn->toOne())))",
                "    ->extend(~df:x|if($x.tag == 1, |0.0, |exp(0.0 - $x.neglog)))",
                "    ->groupBy(~[scen, inst, cpn], ~[",
                "      kind:x|$x.kind:y|$y->max(),",
                "      dt:x|$x.dt:y|$y->max(),",
                "      alpha:x|$x.alpha:y|$y->max(),",
                "      sc:x|if($x.tag == 1, |$x.curve, |0):y|$y->max(),",
                "      sr:x|if($x.tag == 1, |$x.r, |0.0):y|$y->plus(),",
                "      sq:x|if($x.tag == 1, |$x.q, |0.0):y|$y->plus(),",
                "      srp:x|if($x.tag == 1, |$x.rprev, |0.0):y|$y->plus(),",
                "      spp:x|if($x.tag == 1, |$x.pprev, |0.0):y|$y->plus(),",
                "      sit:x|if($x.tag == 1, |$x.it, |0):y|$y->max(),",
                "      dd:x|if($x.role == 0, |$x.df, |0.0):y|$y->plus(),",
                "      ps:x|if($x.role == 1, |$x.df, |0.0):y|$y->plus(),",
                "      pe:x|if($x.role == 2, |$x.df, |0.0):y|$y->plus(),",
                "      ms:x|if($x.role == 3, |$x.df, |0.0):y|$y->plus(),",
                "      me:x|if($x.role == 4, |$x.df, |0.0):y|$y->plus(),",
                "      ud:x|if($x.role == 5, |$x.df, |0.0):y|$y->plus(),",
                "      ups:x|if($x.role == 6, |$x.df, |0.0):y|$y->plus(),",
                "      upe:x|if($x.role == 7, |$x.df, |0.0):y|$y->plus(),",
                "      da:x|if($x.role == 8, |$x.df, |0.0):y|$y->plus()])",
                "    ->groupBy(~[scen, inst], ~[",
                "      kind:x|$x.kind->toOne():y|$y->max(),",
                "      alpha:x|$x.alpha->toOne():y|$y->max(),",
                "      sc:x|$x.sc->toOne():y|$y->max(),",
                "      sr:x|$x.sr:y|$y->plus(),",
                "      sq:x|$x.sq:y|$y->plus(),",
                "      srp:x|$x.srp:y|$y->plus(),",
                "      spp:x|$x.spp:y|$y->plus(),",
                "      sit:x|$x.sit->toOne():y|$y->max(),",
                "      ann:x|$x.dt->toOne() * $x.da:y|$y->plus(),",
                "      num_irs:x|if((($x.kind->toOne() == 1) || ($x.kind->toOne() == 2) || ($x.kind->toOne() == 4)) && ($x.pe > 0.0), |(($x.ps / $x.pe) - 1.0) * $x.dd, |0.0):y|$y->plus(),",
                "      num_dom:x|if(($x.kind->toOne() == 4) && ($x.upe > 0.0), |(($x.ups / $x.upe) - 1.0) * $x.ud, |0.0):y|$y->plus(),",
                "      ms_s:x|$x.ms:y|$y->plus(),",
                "      me_s:x|$x.me:y|$y->plus()])",
                "    ->extend(~ann_s:x|if($x.ann > 0.0, |$x.ann, |1.0))",
                "    ->extend(~p_ois:x|($x.ms_s - $x.me_s) / $x.ann_s)",
                "    ->extend(~p_irs:x|$x.num_irs / $x.ann_s)",
                "    ->extend(~p_fx:x|if($x.me_s > 0.0, |($x.ms_s / $x.me_s) - 1.0, |0.0))",
                "    ->extend(~p_xccy:x|(($x.num_dom + $x.ms_s) - ($x.num_irs + $x.me_s)) / $x.ann_s)",
                "    ->extend(~par:x|" + PAR_EXPR + ")",
                "    ->extend(~f:x|$x.par - $x.sq)",
                "    ->join($h0, JoinKind.INNER, {a,b|$a.inst == $b.j})",
                "    ->groupBy(~[scen, i], ~[",
                "      p:x|0.0 - ($x.h * $x.f):y|$y->plus(),",
                "      f_i:x|if($x.i == $x.inst, |$x.f, |0.0):y|$y->plus(),",
                "      curve:x|if($x.i == $x.inst, |$x.sc->toOne(), |0):y|$y->max(),",
                "      r:x|if($x.i == $x.inst, |$x.sr, |0.0):y|$y->plus(),",
                "      q:x|if($x.i == $x.inst, |$x.sq, |0.0):y|$y->plus(),",
                "      rprev:x|if($x.i == $x.inst, |$x.srp, |0.0):y|$y->plus(),",
                "      pprev:x|if($x.i == $x.inst, |$x.spp, |0.0):y|$y->plus(),",
                "      it:x|if($x.i == $x.inst, |$x.sit->toOne(), |0):y|$y->max()])",
                "    ->extend(over(~scen), ~maxf:{p,w,r|abs($r.f_i)}:y|$y->max())",
                "    ->extend(~conv:x|if($x.maxf->toOne() <= $tol, |1, |0))",
                aaBlock,
                "    ->project(~[scen:x|$x.scen, k:x|$x.i, curve:x|$x.curve->toOne(),",
                "      r:x|$x.rnew, q:x|$x.q,",
                "      rprev:x|if($x.conv == 1, |$x.rprev, |$x.r),",
                "      pprev:x|if($x.conv == 1, |$x.pprev, |$x.p),",
                "      it:x|if($x.conv == 1, |$x.it->toOne(), |$x.it->toOne() + 1),",
                "      done:x|$x.conv]));",
                "  $w->filter(x|($x.done == 1) || ($x.it == $cap))->select(~[scen, k, it, done, r]);");
    }

    // ---- Model & Pure library ----

    private static final String SKINNY_STORE = """
            ###Relational
            Database e::DB
            (
              Table state0 ( "scen" INTEGER NOT NULL, "k" INTEGER NOT NULL, "curve" INTEGER NOT NULL,
                             "r" DOUBLE NOT NULL, "q" DOUBLE NOT NULL )
              Table cpn_eval ( "inst" INTEGER NOT NULL, "kind" INTEGER NOT NULL, "cpn" INTEGER NOT NULL,
                               "role" INTEGER NOT NULL, "k" INTEGER NOT NULL, "curve" INTEGER NOT NULL,
                               "w0" DOUBLE NOT NULL, "wp" DOUBLE NOT NULL,
                               "dt" DOUBLE NOT NULL, "alpha" DOUBLE NOT NULL )
              Table inst_meta ( "inst" INTEGER NOT NULL, "curve" INTEGER NOT NULL, "kind" INTEGER NOT NULL, "alpha" DOUBLE NOT NULL )
              Table h0 ( "i" INTEGER NOT NULL, "j" INTEGER NOT NULL, "h" DOUBLE NOT NULL )
              Table jmat ( "i" INTEGER NOT NULL, "j" INTEGER NOT NULL, "v" DOUBLE NOT NULL )
              Table gvec ( "i" INTEGER NOT NULL, "g" DOUBLE NOT NULL )
              Table fitted ( "scen" INTEGER NOT NULL, "k" INTEGER NOT NULL, "it" INTEGER NOT NULL,
                             "done" INTEGER NOT NULL, "r" DOUBLE NOT NULL )
            )
            ###Pure
            function e::skinnyJac(rates: Relation<(k:Integer[1], curve:Integer[1], r:Float[1])>[1]): Relation<(i:Integer[1], j:Integer[1], v:Float[1])>[1]
            {
              let rseg = $rates
                ->extend(over(~curve, ~k->ascending()), ~rn:{p,w,x|$p->lead($x).r})
                ->select(~[k, curve, r, rn]);
              let pts = #>{e::DB.cpn_eval}#
                ->join($rseg->project(~[sk:x|$x.k, scurve:x|$x.curve, sr:x|$x.r, srn:x|$x.rn]),
                  JoinKind.INNER, {a,b|($a.k == $b.sk) && ($a.curve == $b.scurve)})
                ->extend(~neglog:x|($x.w0 * $x.sr) + if($x.wp == 0.0, |0.0, |$x.wp * $x.srn->toOne()))
                ->extend(~df:x|exp(0.0 - $x.neglog))
                ->extend(~d0:x|(0.0 - $x.w0) * $x.df)
                ->extend(~dP:x|(0.0 - $x.wp) * $x.df);
              let cpn_piv = $pts
                ->groupBy(~[inst, kind, cpn, dt, alpha], ~[
                  dd:x|if($x.role == 0, |$x.df, |0.0):y|$y->plus(),
                  ps:x|if($x.role == 1, |$x.df, |0.0):y|$y->plus(),
                  pe:x|if($x.role == 2, |$x.df, |0.0):y|$y->plus(),
                  ms:x|if($x.role == 3, |$x.df, |0.0):y|$y->plus(),
                  me:x|if($x.role == 4, |$x.df, |0.0):y|$y->plus(),
                  ud:x|if($x.role == 5, |$x.df, |0.0):y|$y->plus(),
                  ups:x|if($x.role == 6, |$x.df, |0.0):y|$y->plus(),
                  upe:x|if($x.role == 7, |$x.df, |0.0):y|$y->plus(),
                  da:x|if($x.role == 8, |$x.df, |0.0):y|$y->plus()]);
              let ipar = $cpn_piv
                ->groupBy(~[inst, kind, alpha], ~[
                  ann:x|$x.dt * $x.da:y|$y->plus(),
                  num_irs:x|if((($x.kind == 1) || ($x.kind == 2) || ($x.kind == 4)) && ($x.pe > 0.0), |(($x.ps / $x.pe) - 1.0) * $x.dd, |0.0):y|$y->plus(),
                  num_dom:x|if(($x.kind == 4) && ($x.upe > 0.0), |(($x.ups / $x.upe) - 1.0) * $x.ud, |0.0):y|$y->plus(),
                  ms_s:x|$x.ms:y|$y->plus(),
                  me_s:x|$x.me:y|$y->plus()])
                ->extend(~ann_s:x|if($x.ann > 0.0, |$x.ann, |1.0))
                ->extend(~p_ois:x|($x.ms_s - $x.me_s) / $x.ann_s)
                ->extend(~p_irs:x|$x.num_irs / $x.ann_s)
                ->extend(~p_fx:x|if($x.me_s > 0.0, |($x.ms_s / $x.me_s) - 1.0, |0.0))
                ->extend(~p_xccy:x|(($x.num_dom + $x.ms_s) - ($x.num_irs + $x.me_s)) / $x.ann_s)
                ->extend(~par:x|""" + PAR_EXPR + """
                );
              let dp_ddf = $pts
                ->join($cpn_piv->project(~[ci:x|$x.inst, cc:x|$x.cpn, cdd:x|$x.dd, cps:x|$x.ps, cpe:x|$x.pe, cud:x|$x.ud, cups:x|$x.ups, cupe:x|$x.upe]),
                  JoinKind.INNER, {a,b|($a.inst == $b.ci) && ($a.cpn == $b.cc)})
                ->join($ipar->project(~[ii:x|$x.inst, iann:x|$x.ann, ipar:x|$x.par, ims:x|$x.ms_s, ime:x|$x.me_s]),
                  JoinKind.INNER, {a,b|$a.inst == $b.ii})
                ->extend(~w_m:x|if(($x.kind == 0) || ($x.kind == 4), |1.0, |if($x.kind == 2, |1.0 - $x.alpha, |0.0)))
                ->extend(~w_f:x|if($x.kind == 1, |1.0, |if($x.kind == 2, |$x.alpha, |if($x.kind == 4, |0.0 - 1.0, |0.0))))
                ->extend(~sens:x|""" + SENS_EXPR + """
                )
                ->select(~[inst, k, w0, wp, sens, d0, dP]);
              let c0 = $dp_ddf->filter(x|$x.w0 != 0.0)->project(~[i:x|$x.inst, j:x|$x.k, v:x|$x.sens * $x.d0]);
              let cP = $dp_ddf->filter(x|$x.wp != 0.0)->project(~[i:x|$x.inst, j:x|$x.k + 1, v:x|$x.sens * $x.dP]);
              $c0->concatenate($cP)->groupBy(~[i, j], ~v:x|$x.v:y|$y->plus())->filter(x|abs($x.v) > 0.0);
            }
            function e::invertFullGJFrom(jmat: Relation<(i:Integer[1], j:Integer[1], v:Float[1])>[1], n: Integer[1]): Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1]
            {
              let grid = #>{e::DB.gvec}#->project(~[i:x|$x.i])->join(#>{e::DB.gvec}#->project(~[j:x|$x.i]), JoinKind.INNER, {a,b|true});
              let aug_l = $grid->join($jmat->project(~[ji:x|$x.i, jj:x|$x.j, jv:x|$x.v]),
                JoinKind.LEFT, {a,b|($a.i == $b.ji) && ($a.j == $b.jj)})
                ->project(~[i:x|$x.i, j:x|$x.j, v:x|if($x.jv->isEmpty(), |0.0, |$x.jv->toOne())]);
              let aug_r = $grid->project(~[i:x|$x.i, j:x|$x.j + $n, v:x|if($x.i == $x.j, |1.0, |0.0)]);
              let base = $aug_l->concatenate($aug_r)->project(~[k:x|0, i:x|$x.i, j:x|$x.j, v:x|$x.v]);
              let gj = meta::legend::lite::recurse($base, st|$st
                ->filter(x|$x.k < $n)
                ->extend(over(~[k, i]), ~pik:{p,w,r|if($r.j == $r.k, |$r.v, |0.0)}:y|$y->plus())
                ->extend(over(~[k, j]), ~pkj:{p,w,r|if($r.i == $r.k, |$r.v, |0.0)}:y|$y->plus())
                ->extend(over(~k), ~pkk:{p,w,r|if(($r.i == $r.k) && ($r.j == $r.k), |$r.v, |0.0)}:y|$y->plus())
                ->project(~[k:x|$x.k + 1, i:x|$x.i, j:x|$x.j,
                  v:x|if($x.i == $x.k, |$x.pkj / $x.pkk, |$x.v - (($x.pik / $x.pkk) * $x.pkj))]));
              $gj->filter(x|(($x.k == $n) && ($x.j >= $n)) && (abs($x.v) > 0.0))
                ->project(~[i:x|$x.i, j:x|$x.j - $n, h:x|$x.v]);
            }
            function e::invertLowerTriFrom(jmat: Relation<(i:Integer[1], j:Integer[1], v:Float[1])>[1], n: Integer[1]): Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1]
            {
              let base = #>{e::DB.gvec}#->project(~[i:x|$x.i])->join(#>{e::DB.gvec}#->project(~[j:x|$x.i]), JoinKind.INNER, {a,b|$a.i >= $b.j})
                ->project(~[k:x|0, i:x|$x.i, j:x|$x.j, r:x|if($x.i == $x.j, |1.0, |0.0), h:x|0.0]);
              let lt = $jmat->filter(x|$x.i >= $x.j);
              let diag = $lt->filter(x|$x.i == $x.j)->project(~[dk:x|$x.i, dv:x|$x.v]);
              let solve = meta::legend::lite::recurse($base, st|$st
                ->filter(x|$x.k < $n)
                ->join($diag, JoinKind.INNER, {a,b|$a.k == $b.dk})
                ->extend(over(~j), ~hkj:{p,w,r|if($r.i == $r.k, |$r.r / $r.dv, |0.0)}:y|$y->plus())
                ->join($lt->project(~[li:x|$x.i, lj:x|$x.j, lv:x|$x.v]), JoinKind.LEFT, {a,b|($a.i == $b.li) && ($a.k == $b.lj)})
                ->project(~[k:x|$x.k + 1, i:x|$x.i, j:x|$x.j,
                  r:x|if($x.i > $x.k, |$x.r - (if($x.lv->isEmpty(), |0.0, |$x.lv->toOne()) * $x.hkj), |$x.r),
                  h:x|if($x.i == $x.k, |$x.hkj, |$x.h)]));
              $solve->filter(x|($x.k == $n) && (abs($x.h) > 0.0))->select(~[i, j, h]);
            }
            function e::fitCurvesFrozenWithH(h0: Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1], cap: Integer[1], tol: Float[1]): Relation<(scen:Integer[1], k:Integer[1], it:Integer[1], done:Integer[1], r:Float[1])>[1]
            {
            """ + fitFunctionBody(false) + """

            }
            function e::fitCurvesWithH(h0: Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1], cap: Integer[1], tol: Float[1]): Relation<(scen:Integer[1], k:Integer[1], it:Integer[1], done:Integer[1], r:Float[1])>[1]
            {
            """ + fitFunctionBody(true) + """

            }
            function e::fitCurves(n: Integer[1], cap: Integer[1], tol: Float[1]): Relation<(scen:Integer[1], k:Integer[1], it:Integer[1], done:Integer[1], r:Float[1])>[1]
            {
              let r0 = #>{e::DB.state0}#->filter(x|$x.scen == 0)->select(~[k, curve, r]);
              let j0 = e::skinnyJac($r0);
              let h0 = e::invertLowerTriFrom($j0, $n);
              e::fitCurvesWithH($h0, $cap, $tol);
            }
            function e::adjointBackSubLT(n: Integer[1]): Relation<(i:Integer[1], lam:Float[1])>[1]
            {
              let lt = #>{e::DB.jmat}#->filter(x|$x.i >= $x.j);
              let diag = $lt->filter(x|$x.i == $x.j)->project(~[dk:x|$x.i, dv:x|$x.v]);
              let base = #>{e::DB.gvec}#->project(~[k:x|$n - 1, i:x|$x.i, r:x|$x.g, lam:x|0.0]);
              let back = meta::legend::lite::recurse($base, st|$st
                ->filter(x|$x.k >= 0)
                ->join($diag, JoinKind.INNER, {a,b|$a.k == $b.dk})
                ->extend(over(~k), ~lamk:{p,w,r|if($r.i == $r.k, |$r.r / $r.dv, |0.0)}:y|$y->plus())
                ->join($lt->project(~[li:x|$x.i, lj:x|$x.j, lv:x|$x.v]), JoinKind.LEFT, {a,b|($a.k == $b.li) && ($a.i == $b.lj)})
                ->project(~[k:x|$x.k - 1, i:x|$x.i,
                  r:x|if($x.i < $x.k, |$x.r - (if($x.lv->isEmpty(), |0.0, |$x.lv->toOne()) * $x.lamk), |$x.r),
                  lam:x|if($x.i == $x.k, |$x.lamk, |$x.lam)]));
              $back->filter(x|$x.k == -1)->select(~[i, lam]);
            }
            function e::adjointDefectLT(n: Integer[1], maxSweeps: Integer[1], tol: Float[1]): Relation<(i:Integer[1], lam:Float[1], sweeps:Integer[1])>[1]
            {
              let lt = #>{e::DB.jmat}#->filter(x|$x.i >= $x.j);
              let diag = $lt->filter(x|$x.i == $x.j)->project(~[dk:x|$x.i, dv:x|$x.v]);
              let u_stay = #>{e::DB.gvec}#->project(~[tag:x|0, uj:x|$x.i, ti:x|$x.i, uv:x|0.0, gt:x|$x.g]);
              let u_edge = #>{e::DB.jmat}#->filter(x|$x.j > $x.i)->project(~[tag:x|1, uj:x|$x.i, ti:x|$x.j, uv:x|$x.v, gt:x|0.0]);
              let u_step = $u_stay->concatenate($u_edge);
              let base = #>{e::DB.gvec}#->project(~[sw:x|0, k:x|$n - 1, i:x|$x.i, r:x|$x.g, lam:x|0.0, lprev:x|0.0, done:x|0]);
              let back = meta::legend::lite::recurse($base, st|$st
                ->filter(x|$x.done == 0)
                ->join($diag, JoinKind.LEFT, {a,b|$a.k == $b.dk})
                ->extend(over(~[sw, k]), ~lamk:{p,w,r|if(($r.k >= 0) && ($r.i == $r.k), |if($r.dv->isEmpty(), |0.0, |$r.r / $r.dv->toOne()), |0.0)}:y|$y->plus())
                ->join($lt->project(~[li:x|$x.i, lj:x|$x.j, lv:x|$x.v]), JoinKind.LEFT, {a,b|($a.k == $b.li) && ($a.i == $b.lj)})
                ->extend(~r_bs:x|if(($x.k >= 0) && ($x.i < $x.k), |$x.r - (if($x.lv->isEmpty(), |0.0, |$x.lv->toOne()) * $x.lamk), |$x.r))
                ->extend(~lam_bs:x|if(($x.k >= 0) && ($x.i == $x.k), |$x.lamk, |$x.lam))
                ->join($u_step, JoinKind.INNER, {a,b|$a.i == $b.uj})
                ->filter(x|($x.tag == 0) || ($x.k == -1))
                ->groupBy(~[sw, k, ti], ~[
                  r_keep:x|if($x.tag == 0, |$x.r_bs, |0.0):y|$y->plus(),
                  lam_keep:x|if($x.tag == 0, |$x.lam_bs, |0.0):y|$y->plus(),
                  lprev_keep:x|if($x.tag == 0, |$x.lprev, |0.0):y|$y->plus(),
                  g_keep:x|if($x.tag == 0, |$x.gt, |0.0):y|$y->plus(),
                  u_lam:x|if($x.tag == 1, |$x.uv * $x.lam_bs, |0.0):y|$y->plus()])
                ->extend(over(~[sw, k]), ~[
                  maxd:{p,w,r|abs($r.lam_keep - $r.lprev_keep)}:y|$y->max(),
                  maxl:{p,w,r|abs($r.lam_keep)}:y|$y->max(),
                  maxu:{p,w,r|abs($r.u_lam)}:y|$y->max()])
                ->extend(~stop:x|if(($x.k == -1) && ((($x.sw == 0) && ($x.maxu->toOne() == 0.0)) || (($x.sw > 0) && ($x.maxd->toOne() <= ($tol * max(1.0, $x.maxl->toOne())))) || (($x.sw + 1) >= $maxSweeps)), |1, |0))
                ->project(~[
                  sw:x|if($x.k >= 0, |$x.sw, |$x.sw + 1),
                  k:x|if($x.stop == 1, |-1, |if($x.k >= 0, |$x.k - 1, |$n - 1)),
                  i:x|$x.ti,
                  r:x|if($x.stop == 1, |$x.r_keep, |if($x.k >= 0, |$x.r_keep, |$x.g_keep - $x.u_lam)),
                  lam:x|if($x.stop == 1, |$x.lam_keep, |if($x.k >= 0, |$x.lam_keep, |0.0)),
                  lprev:x|if($x.stop == 1, |$x.lprev_keep, |if($x.k >= 0, |$x.lprev_keep, |$x.lam_keep)),
                  done:x|$x.stop]));
              $back->filter(x|$x.done == 1)->project(~[i:x|$x.i, lam:x|$x.lam, sweeps:x|$x.sw]);
            }
            function e::adjointFromInvJ(n: Integer[1]): Relation<(i:Integer[1], lam:Float[1])>[1]
            {
              let h = e::invertFullGJFrom(#>{e::DB.jmat}#, $n);
              $h->join(#>{e::DB.gvec}#->project(~[gi:x|$x.i, g:x|$x.g]), JoinKind.INNER, {a,b|$a.i == $b.gi})
                ->groupBy(~j, ~lam:x|$x.h * $x.g:y|$y->plus())
                ->project(~[i:x|$x.j, lam:x|$x.lam]);
            }
            """;

    private static final String WIDE3_STORE = """
            ###Relational
            Database e::DB
            (
              Table wide3 ( "scen" INTEGER NOT NULL, "q0" DOUBLE NOT NULL, "q1" DOUBLE NOT NULL, "q2" DOUBLE NOT NULL,
                            "r0" DOUBLE NOT NULL, "r1" DOUBLE NOT NULL, "r2" DOUBLE NOT NULL )
            )
            """;

    private static ModelContext compile(TestBackend backend, String store) {
        String model = store + """
                ###Connection
                RelationalDatabaseConnection e::Conn
                {
                  store: e::DB;
                  %s
                }
                ###Runtime
                Runtime e::RT { mappings: [ ]; connections: [ e::DB: [ c: e::Conn ] ]; }
                """.formatted(backend.connectionBody());
        return Compiler.compileModel(model);
    }

    private static void setupSkinnyTables(Fixture f, Dataset d) {
        for (String t : List.of("state0", "cpn_eval", "inst_meta", "h0", "jmat", "gvec", "fitted")) {
            f.execute("DROP TABLE IF EXISTS " + t);
        }
        f.execute("CREATE TABLE state0 (\"scen\" INTEGER NOT NULL, \"k\" INTEGER NOT NULL, \"curve\" INTEGER NOT NULL,"
                + " \"r\" DOUBLE PRECISION NOT NULL, \"q\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE cpn_eval (\"inst\" INTEGER NOT NULL, \"kind\" INTEGER NOT NULL, \"cpn\" INTEGER NOT NULL,"
                + " \"role\" INTEGER NOT NULL, \"k\" INTEGER NOT NULL, \"curve\" INTEGER NOT NULL,"
                + " \"w0\" DOUBLE PRECISION NOT NULL, \"wp\" DOUBLE PRECISION NOT NULL,"
                + " \"dt\" DOUBLE PRECISION NOT NULL, \"alpha\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE inst_meta (\"inst\" INTEGER NOT NULL, \"curve\" INTEGER NOT NULL,"
                + " \"kind\" INTEGER NOT NULL, \"alpha\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE h0 (\"i\" INTEGER NOT NULL, \"j\" INTEGER NOT NULL, \"h\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE jmat (\"i\" INTEGER NOT NULL, \"j\" INTEGER NOT NULL, \"v\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE gvec (\"i\" INTEGER NOT NULL, \"g\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE fitted (\"scen\" INTEGER NOT NULL, \"k\" INTEGER NOT NULL, \"it\" INTEGER NOT NULL,"
                + " \"done\" INTEGER NOT NULL, \"r\" DOUBLE PRECISION NOT NULL)");

        List<String> sRows = new ArrayList<>();
        for (ScenData s : d.scens) {
            for (int k = 0; k < d.n(); k++) {
                sRows.add(String.format(Locale.ROOT, "(%d,%d,%d,%.17g,%.17g)", s.id, k, d.instCurve[k], s.init[k], s.quotes[k]));
            }
        }
        batchInsert(f, "state0", sRows, 500);

        // Unified role codes (0..8):
        //   0: dd   (primary/foreign float-leg discount)    1: ps  (primary/foreign proj start)    2: pe  (proj end)
        //   3: ms   (OIS/BLEND start; FXFWD/XCCY dom T)     4: me  (OIS/BLEND end; FXFWD/XCCY for T)
        //   5: ud   (XCCY domestic float-leg discount)      6: ups (XCCY dom proj start)           7: upe (dom proj end)
        //   8: da   (annuity discount, weighted by dt)
        List<String> cRows = new ArrayList<>();
        List<String> mRows = new ArrayList<>();
        for (InstDef inst : d.insts) {
            int kc = inst.kindCode();
            double tEnd = Math.round((inst.start + inst.tenor) * 1e10) / 1e10;
            mRows.add(String.format(Locale.ROOT, "(%d,%d,%d,%.17g)", inst.id, d.instCurve[inst.id], kc, inst.blendAlpha));

            if (kc == 0 || kc == 1 || kc == 2) {
                List<double[]> fixCpns = coupons(inst.start, inst.tenor, inst.fixedFreq);
                for (int c = 0; c < fixCpns.size(); c++) {
                    double te = fixCpns.get(c)[1], dt = fixCpns.get(c)[2];
                    cRows.add(evalRow(inst.id, kc, 1000 + c, 8, evalWeights(d, inst.discCurve, te), dt, inst.blendAlpha));
                }
            }
            if (kc == 1 || kc == 2) {
                List<double[]> fltCpns = coupons(inst.start, inst.tenor, inst.floatFreq);
                for (int c = 0; c < fltCpns.size(); c++) {
                    double ts = fltCpns.get(c)[0], te = fltCpns.get(c)[1];
                    cRows.add(evalRow(inst.id, kc, c, 0, evalWeights(d, inst.discCurve, te), 0.0, inst.blendAlpha));
                    cRows.add(evalRow(inst.id, kc, c, 1, evalWeights(d, inst.projCurve, ts), 0.0, inst.blendAlpha));
                    cRows.add(evalRow(inst.id, kc, c, 2, evalWeights(d, inst.projCurve, te), 0.0, inst.blendAlpha));
                }
            }
            if (kc == 0 || kc == 2) {
                cRows.add(evalRow(inst.id, kc, -1, 3, evalWeights(d, inst.discCurve, inst.start), 0.0, inst.blendAlpha));
                cRows.add(evalRow(inst.id, kc, -1, 4, evalWeights(d, inst.discCurve, tEnd), 0.0, inst.blendAlpha));
            }
            if (kc == 3) {
                cRows.add(evalRow(inst.id, kc, -1, 3, evalWeights(d, inst.discCurve2, tEnd), 0.0, 0.0));
                cRows.add(evalRow(inst.id, kc, -1, 4, evalWeights(d, inst.discCurve, tEnd), 0.0, 0.0));
            }
            if (kc == 4) {
                List<double[]> xCpns = coupons(inst.start, inst.tenor, inst.floatFreq);
                for (int c = 0; c < xCpns.size(); c++) {
                    double ts = xCpns.get(c)[0], te = xCpns.get(c)[1], dt = xCpns.get(c)[2];
                    cRows.add(evalRow(inst.id, kc, 1000 + c, 8, evalWeights(d, inst.discCurve, te), dt, 0.0));
                    cRows.add(evalRow(inst.id, kc, c, 0, evalWeights(d, inst.discCurve, te), 0.0, 0.0));
                    cRows.add(evalRow(inst.id, kc, c, 1, evalWeights(d, inst.projCurve, ts), 0.0, 0.0));
                    cRows.add(evalRow(inst.id, kc, c, 2, evalWeights(d, inst.projCurve, te), 0.0, 0.0));
                    cRows.add(evalRow(inst.id, kc, c, 5, evalWeights(d, inst.discCurve2, te), 0.0, 0.0));
                    cRows.add(evalRow(inst.id, kc, c, 6, evalWeights(d, inst.projCurve2, ts), 0.0, 0.0));
                    cRows.add(evalRow(inst.id, kc, c, 7, evalWeights(d, inst.projCurve2, te), 0.0, 0.0));
                }
                cRows.add(evalRow(inst.id, kc, -1, 3, evalWeights(d, inst.discCurve2, tEnd), 0.0, 0.0));
                cRows.add(evalRow(inst.id, kc, -1, 4, evalWeights(d, inst.discCurve, tEnd), 0.0, 0.0));
            }
        }
        batchInsert(f, "inst_meta", mRows, 500);
        batchInsert(f, "cpn_eval", cRows, 500);

        if (d.portfolioG != null) {
            List<String> gRows = new ArrayList<>();
            for (int i = 0; i < d.n(); i++) {
                gRows.add(String.format(Locale.ROOT, "(%d,%.17g)", i, d.portfolioG[i]));
            }
            batchInsert(f, "gvec", gRows, 500);
        }
    }

    private static String evalRow(int inst, int kc, int cpn, int role, Weights w, double dt, double alpha) {
        return String.format(Locale.ROOT, "(%d,%d,%d,%d,%d,%d,%.17g,%.17g,%.17g,%.17g)",
                inst, kc, cpn, role, w.k, w.curveId, w.w0, w.wp, dt, alpha);
    }

    private static void batchInsert(Fixture f, String table, List<String> rows, int batchSize) {
        for (int i = 0; i < rows.size(); i += batchSize) {
            int end = Math.min(rows.size(), i + batchSize);
            f.execute("INSERT INTO " + table + " VALUES " + String.join(", ", rows.subList(i, end)));
        }
    }

    private static String stripSemicolon(String sql) {
        String s = sql.trim();
        while (s.endsWith(";")) s = s.substring(0, s.length() - 1).trim();
        return s;
    }

    private static ExecutionPlan tryPlan(ModelContext ctx, String pure, String label) {
        try {
            return Compiler.query(ctx, pure).executionPlan("e::RT");
        } catch (Throwable t) {
            System.out.println("FIT " + label + ": PLAN REFUSED: " + firstLine(t));
            return null;
        }
    }

    private static String firstLine(Throwable t) {
        return String.valueOf(t).lines().findFirst().orElse(t.getClass().getSimpleName());
    }

    private static List<String[]> parseCsv(String csv) {
        List<String[]> out = new ArrayList<>();
        for (String line : csv.split("\\R")) {
            if (line.isEmpty()) continue;
            out.add(line.replace("\"", "").split(",", -1));
        }
        return out;
    }

    // ---- Wide-row unrolled baseline on fit_coupled_3 (PR #96 style inside recurse) ----

    static String wide3ExactNewton(int cap, double tol) {
        return String.join("\n",
                "{|let s0 = #>{e::DB.wide3}#->project(~[scen:x|$x.scen, q0:x|$x.q0, q1:x|$x.q1, q2:x|$x.q2,",
                "  r0:x|$x.r0, r1:x|$x.r1, r2:x|$x.r2, it:x|0, done:x|0]);",
                "let w = meta::legend::lite::recurse($s0, st|$st",
                "  ->filter(x|($x.done == 0) && ($x.it < " + cap + "))",
                "  ->extend(~d05:x|exp(0.0 - (0.5 * $x.r0)))",
                "  ->extend(~d10:x|exp(0.0 - (1.0 * $x.r0)))",
                "  ->extend(~d15:x|exp(0.0 - (1.5 * $x.r1)))",
                "  ->extend(~d20:x|exp(0.0 - (2.0 * (((2.0 / 3.0) * $x.r1) + ((1.0 / 3.0) * $x.r2)))))",
                "  ->extend(~d30:x|exp(0.0 - (3.0 * $x.r2)))",
                "  ->extend(~a0:x|$x.d10)",
                "  ->extend(~a1:x|(0.5 * $x.d05) + (1.0 * $x.d15))",
                "  ->extend(~a2:x|$x.d10 + ($x.d20 + $x.d30))",
                "  ->extend(~p0:x|(1.0 - $x.d10) / $x.a0)",
                "  ->extend(~p1:x|(1.0 - $x.d15) / $x.a1)",
                "  ->extend(~p2:x|(1.0 - $x.d30) / $x.a2)",
                "  ->extend(~f0:x|$x.q0 - $x.p0)->extend(~f1:x|$x.q1 - $x.p1)->extend(~f2:x|$x.q2 - $x.p2)",
                "  ->extend(~maxf:x|max(max(abs($x.f0), abs($x.f1)), abs($x.f2)))",
                "  ->extend(~conv:x|if($x.maxf <= " + tol + ", |1, |0))",
                "  ->extend(~j00:x|($x.d10 + ($x.p0 * $x.d10)) / $x.a0)",
                "  ->extend(~j10:x|($x.p1 * (0.25 * $x.d05)) / $x.a1)",
                "  ->extend(~j11:x|((1.5 * $x.d15) + ($x.p1 * (1.5 * $x.d15))) / $x.a1)",
                "  ->extend(~j20:x|($x.p2 * $x.d10) / $x.a2)",
                "  ->extend(~j21:x|($x.p2 * ((4.0 / 3.0) * $x.d20)) / $x.a2)",
                "  ->extend(~j22:x|((3.0 * $x.d30) + ($x.p2 * (((2.0 / 3.0) * $x.d20) + (3.0 * $x.d30)))) / $x.a2)",
                "  ->extend(~dr0:x|$x.f0 / $x.j00)",
                "  ->extend(~dr1:x|($x.f1 - ($x.j10 * $x.dr0)) / $x.j11)",
                "  ->extend(~dr2:x|(($x.f2 - ($x.j20 * $x.dr0)) - ($x.j21 * $x.dr1)) / $x.j22)",
                "  ->project(~[scen:x|$x.scen, q0:x|$x.q0, q1:x|$x.q1, q2:x|$x.q2,",
                "    r0:x|if($x.conv == 1, |$x.r0, |$x.r0 + $x.dr0),",
                "    r1:x|if($x.conv == 1, |$x.r1, |$x.r1 + $x.dr1),",
                "    r2:x|if($x.conv == 1, |$x.r2, |$x.r2 + $x.dr2),",
                "    it:x|if($x.conv == 1, |$x.it, |$x.it + 1),",
                "    done:x|$x.conv]));",
                "$w->filter(x|($x.done == 1) || ($x.it == " + cap + "))",
                "  ->select(~[scen, it, done, r0, r1, r2])->sort(~scen->ascending());}");
    }

    static String wide3FullGaussJordan(int cap, double tol) {
        return String.join("\n",
                "{|let s0 = #>{e::DB.wide3}#->project(~[scen:x|$x.scen, q0:x|$x.q0, q1:x|$x.q1, q2:x|$x.q2,",
                "  r0:x|$x.r0, r1:x|$x.r1, r2:x|$x.r2, it:x|0, done:x|0]);",
                "let w = meta::legend::lite::recurse($s0, st|$st",
                "  ->filter(x|($x.done == 0) && ($x.it < " + cap + "))",
                "  ->extend(~d05:x|exp(0.0 - (0.5 * $x.r0)))",
                "  ->extend(~d10:x|exp(0.0 - (1.0 * $x.r0)))",
                "  ->extend(~d15:x|exp(0.0 - (1.5 * $x.r1)))",
                "  ->extend(~d20:x|exp(0.0 - (2.0 * (((2.0 / 3.0) * $x.r1) + ((1.0 / 3.0) * $x.r2)))))",
                "  ->extend(~d30:x|exp(0.0 - (3.0 * $x.r2)))",
                "  ->extend(~a0:x|$x.d10)",
                "  ->extend(~a1:x|(0.5 * $x.d05) + (1.0 * $x.d15))",
                "  ->extend(~a2:x|$x.d10 + ($x.d20 + $x.d30))",
                "  ->extend(~p0:x|(1.0 - $x.d10) / $x.a0)",
                "  ->extend(~p1:x|(1.0 - $x.d15) / $x.a1)",
                "  ->extend(~p2:x|(1.0 - $x.d30) / $x.a2)",
                "  ->extend(~f0:x|$x.q0 - $x.p0)->extend(~f1:x|$x.q1 - $x.p1)->extend(~f2:x|$x.q2 - $x.p2)",
                "  ->extend(~maxf:x|max(max(abs($x.f0), abs($x.f1)), abs($x.f2)))",
                "  ->extend(~conv:x|if($x.maxf <= " + tol + ", |1, |0))",
                "  ->extend(~a00:x|($x.d10 + ($x.p0 * $x.d10)) / $x.a0)->extend(~a01:x|0.0)->extend(~a02:x|0.0)",
                "  ->extend(~a10:x|($x.p1 * (0.25 * $x.d05)) / $x.a1)->extend(~a11:x|((1.5 * $x.d15) + ($x.p1 * (1.5 * $x.d15))) / $x.a1)->extend(~a12:x|0.0)",
                "  ->extend(~a20:x|($x.p2 * $x.d10) / $x.a2)->extend(~a21:x|($x.p2 * ((4.0 / 3.0) * $x.d20)) / $x.a2)",
                "  ->extend(~a22:x|((3.0 * $x.d30) + ($x.p2 * (((2.0 / 3.0) * $x.d20) + (3.0 * $x.d30)))) / $x.a2)",
                "  ->extend(~b01:x|$x.a01 / $x.a00)->extend(~b02:x|$x.a02 / $x.a00)->extend(~bf0:x|$x.f0 / $x.a00)",
                "  ->extend(~b11:x|$x.a11 - ($x.a10 * $x.b01))->extend(~b12:x|$x.a12 - ($x.a10 * $x.b02))->extend(~bf1:x|$x.f1 - ($x.a10 * $x.bf0))",
                "  ->extend(~b21:x|$x.a21 - ($x.a20 * $x.b01))->extend(~b22:x|$x.a22 - ($x.a20 * $x.b02))->extend(~bf2:x|$x.f2 - ($x.a20 * $x.bf0))",
                "  ->extend(~c12:x|$x.b12 / $x.b11)->extend(~cf1:x|$x.bf1 / $x.b11)",
                "  ->extend(~c02:x|$x.b02 - ($x.b01 * $x.c12))->extend(~cf0:x|$x.bf0 - ($x.b01 * $x.cf1))",
                "  ->extend(~c22:x|$x.b22 - ($x.b21 * $x.c12))->extend(~cf2:x|$x.bf2 - ($x.b21 * $x.cf1))",
                "  ->extend(~dr2:x|$x.cf2 / $x.c22)->extend(~dr1:x|$x.cf1 - ($x.c12 * $x.dr2))->extend(~dr0:x|$x.cf0 - ($x.c02 * $x.dr2))",
                "  ->project(~[scen:x|$x.scen, q0:x|$x.q0, q1:x|$x.q1, q2:x|$x.q2,",
                "    r0:x|if($x.conv == 1, |$x.r0, |$x.r0 + $x.dr0),",
                "    r1:x|if($x.conv == 1, |$x.r1, |$x.r1 + $x.dr1),",
                "    r2:x|if($x.conv == 1, |$x.r2, |$x.r2 + $x.dr2),",
                "    it:x|if($x.conv == 1, |$x.it, |$x.it + 1),",
                "    done:x|$x.conv]));",
                "$w->filter(x|($x.done == 1) || ($x.it == " + cap + "))",
                "  ->select(~[scen, it, done, r0, r1, r2])->sort(~scen->ascending());}");
    }

    // ---- Runners ----

    private static void runWide3(TestBackend backend, Dataset d, boolean fullGJ) throws Exception {
        String label = backend.type() + " wide3 " + (fullGJ ? "fullGJ" : "triGJ") + " (3 scens)";
        ModelContext ctx = compile(backend, WIDE3_STORE);
        String pure = fullGJ ? wide3FullGaussJordan(30, 1e-13) : wide3ExactNewton(30, 1e-13);
        ExecutionPlan plan = tryPlan(ctx, pure, label);
        if (plan == null) return;
        String sql = plan.answerSql().statement();
        try (Sessions.Session c = backend.openSession(); Fixture f = Fixture.on(c, backend.type())) {
            f.execute("DROP TABLE IF EXISTS wide3");
            f.execute("CREATE TABLE wide3 (\"scen\" INTEGER NOT NULL, \"q0\" DOUBLE PRECISION NOT NULL,"
                    + " \"q1\" DOUBLE PRECISION NOT NULL, \"q2\" DOUBLE PRECISION NOT NULL,"
                    + " \"r0\" DOUBLE PRECISION NOT NULL, \"r1\" DOUBLE PRECISION NOT NULL, \"r2\" DOUBLE PRECISION NOT NULL)");
            List<String> rows = new ArrayList<>();
            for (ScenData s : d.scens) {
                rows.add(String.format(Locale.ROOT, "(%d,%.17g,%.17g,%.17g,%.17g,%.17g,%.17g)",
                        s.id, s.quotes[0], s.quotes[1], s.quotes[2], s.init[0], s.init[1], s.init[2]));
            }
            f.execute("INSERT INTO wide3 VALUES " + String.join(", ", rows));
            long best = Long.MAX_VALUE;
            String csv = null;
            for (int rep = 0; rep < 3; rep++) {
                long t0 = System.nanoTime();
                try {
                    csv = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
                } catch (Throwable t) {
                    System.out.printf(Locale.ROOT, "FIT %s: RUN REFUSED (%d chars): %s%n", label, sql.length(), firstLine(t));
                    return;
                }
                best = Math.min(best, System.nanoTime() - t0);
            }
            List<String[]> parsed = parseCsv(csv);
            double worst = 0.0;
            int unsolved = 0;
            StringBuilder iters = new StringBuilder();
            for (int idx = 1; idx < parsed.size(); idx++) {
                String[] row = parsed.get(idx);
                int s = Integer.parseInt(row[0]), it = Integer.parseInt(row[1]), done = Integer.parseInt(row[2]);
                if (done != 1) unsolved++;
                iters.append(d.scens.get(s).label).append('=').append(it).append(' ');
                for (int k = 0; k < 3; k++) {
                    worst = Math.max(worst, Math.abs(Double.parseDouble(row[3 + k]) - d.scens.get(s).refRates[k]));
                }
            }
            System.out.printf(Locale.ROOT,
                    "FIT %s: %d chars, best %.1f ms, max|dr|=%.2e, unsolved=%d, rounds=[%s]%n",
                    label, sql.length(), best / 1e6, worst, unsolved, iters.toString().trim());
        }
    }

    private static void runSkinnySuite(TestBackend backend, Dataset d, boolean runFullGJ, boolean runLowerTri,
                                       boolean runAdjoint, int cap, int repeats, int maxDefectSweeps) throws Exception {
        ModelContext ctx = compile(backend, SKINNY_STORE);
        try (Sessions.Session c = backend.openSession(); Fixture f = Fixture.on(c, backend.type())) {
            setupSkinnyTables(f, d);

            // Stage J0 directly in the database (no Java CSV re-insertion)
            String jPure = "{| e::skinnyJac(#>{e::DB.state0}#->filter(x|$x.scen == 0)->select(~[k, curve, r]))->sort([~i->ascending(), ~j->ascending()]) }";
            String jLabel = backend.type() + " " + d.name + " skinnyJac(N=" + d.n() + ")";
            ExecutionPlan jPlan = tryPlan(ctx, jPure, jLabel);
            if (jPlan == null) return;
            String jSql = jPlan.answerSql().statement();
            long jBest = Long.MAX_VALUE;
            String jCsv = null;
            for (int r = 0; r < repeats; r++) {
                long t0 = System.nanoTime();
                try {
                    jCsv = PlanCases.write(jPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                } catch (Throwable t) {
                    System.out.printf(Locale.ROOT, "FIT %s: RUN REFUSED (%d chars): %s%n", jLabel, jSql.length(), firstLine(t));
                    return;
                }
                jBest = Math.min(jBest, System.nanoTime() - t0);
            }
            List<String[]> jRows = parseCsv(jCsv);
            double[][] j0Mat = new double[d.n()][d.n()];
            for (int idx = 1; idx < jRows.size(); idx++) {
                String[] row = jRows.get(idx);
                j0Mat[Integer.parseInt(row[0])][Integer.parseInt(row[1])] = Double.parseDouble(row[2]);
            }
            try {
                f.execute("DELETE FROM jmat");
                f.execute("INSERT INTO jmat " + stripSemicolon(jSql));
            } catch (Throwable t) {
                System.out.printf(Locale.ROOT, "FIT %s: IN-DB STAGE REFUSED: %s%n", jLabel, firstLine(t));
                return;
            }
            System.out.printf(Locale.ROOT, "FIT %s: %d chars, best %.1f ms, nnz=%d%n",
                    jLabel, jSql.length(), jBest / 1e6, jRows.size() - 1);

            List<String> modes = new ArrayList<>();
            if (runFullGJ) modes.add("J0");
            if (runLowerTri) modes.add("L0");

            ExecutionPlan lastFitPlan = null;
            for (String mode : modes) {
                String invLabel = backend.type() + " " + d.name + " inv(" + mode + ",N=" + d.n() + ")";
                String invPure = "J0".equals(mode)
                        ? "{| e::invertFullGJFrom(#>{e::DB.jmat}#, " + d.n() + ")->sort([~i->ascending(), ~j->ascending()]) }"
                        : "{| e::invertLowerTriFrom(#>{e::DB.jmat}#, " + d.n() + ")->sort([~i->ascending(), ~j->ascending()]) }";
                ExecutionPlan invPlan = tryPlan(ctx, invPure, invLabel);
                if (invPlan == null) continue;
                String invSql = invPlan.answerSql().statement();
                long invBest = Long.MAX_VALUE;
                String invCsv = null;
                boolean ok = true;
                for (int r = 0; r < repeats; r++) {
                    long t0 = System.nanoTime();
                    try {
                        invCsv = PlanCases.write(invPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                    } catch (Throwable t) {
                        System.out.printf(Locale.ROOT, "FIT %s: RUN REFUSED (%d chars): %s%n", invLabel, invSql.length(), firstLine(t));
                        ok = false;
                        break;
                    }
                    invBest = Math.min(invBest, System.nanoTime() - t0);
                }
                if (!ok) continue;
                List<String[]> hRows = parseCsv(invCsv);
                double[][] hMat = new double[d.n()][d.n()];
                for (int idx = 1; idx < hRows.size(); idx++) {
                    String[] row = hRows.get(idx);
                    hMat[Integer.parseInt(row[0])][Integer.parseInt(row[1])] = Double.parseDouble(row[2]);
                }
                double invRes = 0.0;
                for (int i = 0; i < d.n(); i++) {
                    for (int j = 0; j < d.n(); j++) {
                        double s = 0.0;
                        for (int k = 0; k < d.n(); k++) {
                            double mk = ("J0".equals(mode) || i >= k) ? j0Mat[i][k] : 0.0;
                            s += mk * hMat[k][j];
                        }
                        invRes = Math.max(invRes, Math.abs(s - (i == j ? 1.0 : 0.0)));
                    }
                }
                f.execute("DELETE FROM h0");
                f.execute("INSERT INTO h0 " + stripSemicolon(invSql));
                System.out.printf(Locale.ROOT, "FIT %s: %d chars, best %.1f ms, nnz=%d, max|MH-I|=%.2e%n",
                        invLabel, invSql.length(), invBest / 1e6, hRows.size() - 1, invRes);

                for (boolean useAA : new boolean[] {false, true}) {
                    String fLabel = backend.type() + " " + d.name + " skinnyFit(" + mode + (useAA ? "+AA1" : "") + ")";
                    String fPure = (useAA
                            ? "{| e::fitCurvesWithH(#>{e::DB.h0}#, " + cap + ", 1e-13)"
                            : "{| e::fitCurvesFrozenWithH(#>{e::DB.h0}#, " + cap + ", 1e-13)")
                            + "->sort([~scen->ascending(), ~k->ascending()]) }";
                    ExecutionPlan fPlan = tryPlan(ctx, fPure, fLabel);
                    if (fPlan == null) continue;
                    String fSql = fPlan.answerSql().statement();
                    long fBest = Long.MAX_VALUE;
                    String fCsv = null;
                    boolean fOk = true;
                    for (int r = 0; r < repeats; r++) {
                        long t0 = System.nanoTime();
                        try {
                            fCsv = PlanCases.write(fPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                        } catch (Throwable t) {
                            System.out.printf(Locale.ROOT, "FIT %s: RUN REFUSED (%d chars): %s%n", fLabel, fSql.length(), firstLine(t));
                            fOk = false;
                            break;
                        }
                        fBest = Math.min(fBest, System.nanoTime() - t0);
                    }
                    if (!fOk) continue;
                    lastFitPlan = fPlan;
                    List<String[]> out = parseCsv(fCsv);
                    double worst = 0.0;
                    int[] scenIt = new int[d.scens.size()];
                    int[] scenDone = new int[d.scens.size()];
                    for (int idx = 1; idx < out.size(); idx++) {
                        String[] row = out.get(idx);
                        int s = Integer.parseInt(row[0]), k = Integer.parseInt(row[1]);
                        int it = Integer.parseInt(row[2]), done = Integer.parseInt(row[3]);
                        scenIt[s] = Math.max(scenIt[s], it);
                        scenDone[s] = done;
                        worst = Math.max(worst, Math.abs(Double.parseDouble(row[4]) - d.scens.get(s).refRates[k]));
                    }
                    int unsolved = 0;
                    StringBuilder sb = new StringBuilder();
                    for (int s = 0; s < d.scens.size(); s++) {
                        if (scenDone[s] != 1) unsolved++;
                        sb.append(d.scens.get(s).label).append('=').append(scenIt[s]).append(' ');
                    }
                    System.out.printf(Locale.ROOT,
                            "FIT %s: %d chars, best %.1f ms, max|dr|=%.2e, unsolved=%d, rounds=[%s]%n",
                            fLabel, fSql.length(), fBest / 1e6, worst, unsolved, sb.toString().trim());
                }
            }

            if (runAdjoint && d.lambdaRef != null && lastFitPlan != null) {
                // Stage fitted rates and J* directly in the database (zero Java re-insertion)
                f.execute("DELETE FROM fitted");
                f.execute("INSERT INTO fitted " + stripSemicolon(lastFitPlan.answerSql().statement()));
                String jStarPure = "{| e::skinnyJac(#>{e::DB.fitted}#->filter(x|$x.scen == 0)"
                        + "->join(#>{e::DB.inst_meta}#->project(~[ik:x|$x.inst, curve:x|$x.curve]), JoinKind.INNER, {a,b|$a.k == $b.ik})"
                        + "->select(~[k, curve, r]))->sort([~i->ascending(), ~j->ascending()]) }";
                ExecutionPlan jStarPlan = tryPlan(ctx, jStarPure, backend.type() + " " + d.name + " J*");
                if (jStarPlan == null) return;
                String jStarSql = jStarPlan.answerSql().statement();
                f.execute("DELETE FROM jmat");
                f.execute("INSERT INTO jmat " + stripSemicolon(jStarSql));
                String jStarCsv = PlanCases.write(jStarPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                List<String[]> jsRows = parseCsv(jStarCsv);
                double maxU = 0.0;
                double[][] gotJ = new double[d.n()][d.n()];
                for (int idx = 1; idx < jsRows.size(); idx++) {
                    String[] row = jsRows.get(idx);
                    int ri = Integer.parseInt(row[0]), rj = Integer.parseInt(row[1]);
                    double rv = Double.parseDouble(row[2]);
                    gotJ[ri][rj] = rv;
                    if (rj > ri) maxU = Math.max(maxU, Math.abs(rv));
                }
                if (d.jacBase != null) {
                    double worstJ = 0.0;
                    for (int i = 0; i < d.n(); i++) {
                        for (int j = 0; j < d.n(); j++) {
                            worstJ = Math.max(worstJ, Math.abs(gotJ[i][j] - d.jacBase[i][j]));
                        }
                    }
                    System.out.printf(Locale.ROOT, "FIT %s %s J* check vs fit_ref: max|dJ|=%.2e, max|U*|=%.2e%n",
                            backend.type(), d.name, worstJ, maxU);
                }

                double maxLamRef = Arrays.stream(d.lambdaRef).map(Math::abs).max().orElse(1.0);

                // Option 1: 1-sweep backward substitution on L*^T (exact when U* == 0)
                if (maxU == 0.0) {
                    String bsLabel = backend.type() + " " + d.name + " adjointBackSubLT(N=" + d.n() + ")";
                    ExecutionPlan bsPlan = tryPlan(ctx, "{| e::adjointBackSubLT(" + d.n() + ")->sort(~i->ascending()) }", bsLabel);
                    if (bsPlan != null) {
                        String bsSql = bsPlan.answerSql().statement();
                        long best = Long.MAX_VALUE;
                        String csv = null;
                        for (int r = 0; r < repeats; r++) {
                            long t0 = System.nanoTime();
                            csv = PlanCases.write(bsPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                            best = Math.min(best, System.nanoTime() - t0);
                        }
                        double[] lamGot = readLam(csv, d.n());
                        double worst = maxAbsDiff(lamGot, d.lambdaRef);
                        System.out.printf(Locale.ROOT, "FIT %s: %d chars, best %.1f ms, max|dlam|=%.2e (rel %.2e)%n",
                                bsLabel, bsSql.length(), best / 1e6, worst, worst / maxLamRef);
                    }
                }

                // Option 2: Fused in-DB defect-correction recurse (zero Java loop, no J^-1)
                if (d.n() <= 60) {
                    String defLabel = backend.type() + " " + d.name + " adjointDefectLT(N=" + d.n() + ")";
                    ExecutionPlan defPlan = tryPlan(ctx,
                            "{| e::adjointDefectLT(" + d.n() + ", " + maxDefectSweeps + ", 1e-13)->sort(~i->ascending()) }", defLabel);
                    if (defPlan != null) {
                        String defSql = defPlan.answerSql().statement();
                        long best = Long.MAX_VALUE;
                        String csv = null;
                        boolean dOk = true;
                        for (int r = 0; r < repeats; r++) {
                            long t0 = System.nanoTime();
                            try {
                                csv = PlanCases.write(defPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                            } catch (Throwable t) {
                                System.out.printf(Locale.ROOT, "FIT %s: RUN REFUSED (%d chars): %s%n", defLabel, defSql.length(), firstLine(t));
                                dOk = false;
                                break;
                            }
                            best = Math.min(best, System.nanoTime() - t0);
                        }
                        if (dOk) {
                            List<String[]> rows = parseCsv(csv);
                            double[] lamGot = new double[d.n()];
                            int sweeps = 0;
                            for (int idx = 1; idx < rows.size(); idx++) {
                                lamGot[Integer.parseInt(rows.get(idx)[0])] = Double.parseDouble(rows.get(idx)[1]);
                                sweeps = Math.max(sweeps, Integer.parseInt(rows.get(idx)[2]));
                            }
                            double worst = maxAbsDiff(lamGot, d.lambdaRef);
                            System.out.printf(Locale.ROOT, "FIT %s: %d chars, %d sweep(s), best %.1f ms, max|dlam|=%.2e (rel %.2e)%n",
                                    defLabel, defSql.length(), sweeps, best / 1e6, worst, worst / maxLamRef);
                        }
                    }
                }

                // Option 3: In-DB inv(J*) transpose matvec (zero Java loop)
                if (maxU > 0.0) {
                    String invAdjLabel = backend.type() + " " + d.name + " adjointFromInvJ(N=" + d.n() + ")";
                    ExecutionPlan invAdjPlan = tryPlan(ctx,
                            "{| e::adjointFromInvJ(" + d.n() + ")->sort(~i->ascending()) }", invAdjLabel);
                    if (invAdjPlan != null) {
                        String invAdjSql = invAdjPlan.answerSql().statement();
                        long best = Long.MAX_VALUE;
                        String csv = null;
                        boolean aOk = true;
                        for (int r = 0; r < repeats; r++) {
                            long t0 = System.nanoTime();
                            try {
                                csv = PlanCases.write(invAdjPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                            } catch (Throwable t) {
                                System.out.printf(Locale.ROOT, "FIT %s: RUN REFUSED (%d chars): %s%n", invAdjLabel, invAdjSql.length(), firstLine(t));
                                aOk = false;
                                break;
                            }
                            best = Math.min(best, System.nanoTime() - t0);
                        }
                        if (aOk) {
                            double[] lamGot = readLam(csv, d.n());
                            double worst = maxAbsDiff(lamGot, d.lambdaRef);
                            System.out.printf(Locale.ROOT, "FIT %s: %d chars, best %.1f ms, max|dlam|=%.2e (rel %.2e)%n",
                                    invAdjLabel, invAdjSql.length(), best / 1e6, worst, worst / maxLamRef);
                        }
                    }
                }
            }
        }
    }

    private static double[] readLam(String csv, int n) {
        List<String[]> rows = parseCsv(csv);
        double[] out = new double[n];
        for (int idx = 1; idx < rows.size(); idx++) {
            out[Integer.parseInt(rows.get(idx)[0])] = Double.parseDouble(rows.get(idx)[1]);
        }
        return out;
    }

    private static void runSingleFunction(TestBackend backend, Dataset d, int cap) throws Exception {
        String label = backend.type() + " " + d.name + " e::fitCurves(N=" + d.n() + ")";
        ModelContext ctx = compile(backend, SKINNY_STORE);
        try (Sessions.Session c = backend.openSession(); Fixture f = Fixture.on(c, backend.type())) {
            setupSkinnyTables(f, d);
            String pure = "{| e::fitCurves(" + d.n() + ", " + cap + ", 1e-13)->sort([~scen->ascending(), ~k->ascending()]) }";
            ExecutionPlan plan = tryPlan(ctx, pure, label);
            if (plan == null) return;
            String sql = plan.answerSql().statement();
            long best = Long.MAX_VALUE;
            String csv = null;
            for (int r = 0; r < 2; r++) {
                long t0 = System.nanoTime();
                try {
                    csv = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
                } catch (Throwable t) {
                    System.out.printf(Locale.ROOT, "FIT %s: RUN REFUSED (%d chars): %s%n", label, sql.length(), firstLine(t));
                    return;
                }
                best = Math.min(best, System.nanoTime() - t0);
            }
            List<String[]> out = parseCsv(csv);
            double worst = 0.0;
            int unsolved = 0;
            int[] scenIt = new int[d.scens.size()];
            for (int idx = 1; idx < out.size(); idx++) {
                String[] row = out.get(idx);
                int s = Integer.parseInt(row[0]), k = Integer.parseInt(row[1]);
                scenIt[s] = Math.max(scenIt[s], Integer.parseInt(row[2]));
                if (Integer.parseInt(row[3]) != 1) unsolved++;
                worst = Math.max(worst, Math.abs(Double.parseDouble(row[4]) - d.scens.get(s).refRates[k]));
            }
            StringBuilder sb = new StringBuilder();
            for (int s = 0; s < d.scens.size(); s++) sb.append(d.scens.get(s).label).append('=').append(scenIt[s]).append(' ');
            System.out.printf(Locale.ROOT, "FIT %s: %d chars, best %.1f ms, max|dr|=%.2e, unsolved=%d, rounds=[%s]%n",
                    label, sql.length(), best / 1e6, worst, unsolved, sb.toString().trim());
        }
    }

    private static double maxAbsDiff(double[] a, double[] b) {
        double w = 0.0;
        for (int i = 0; i < a.length; i++) w = Math.max(w, Math.abs(a[i] - b[i]));
        return w;
    }

    @Test
    void spike() throws Exception {
        Dataset d3 = load("fit_coupled_3.txt");
        Dataset d10 = load("fit_two_curve_10x10.txt");
        Dataset dg = load("fit_global_coupled.txt");
        Dataset d100 = load("fit_two_curve_100x100.txt");
        Dataset dxLin = load("fit_xccy_4curve_lin.txt");

        System.out.println("=== Stage A: Dialect matrix on fit_coupled_3 (wide + skinny) ===");
        for (TestBackend b : TestBackends.inProcess()) {
            runWide3(b, d3, false);
            runWide3(b, d3, true);
            runSkinnySuite(b, d3, true, false, false, 30, 1, 1);
        }

        TestBackend duck = TestBackends.platform();
        System.out.println("=== Stage B: fit_two_curve_10x10 (5 scens, 5-cpn gaps, LIN_ZERO, U=0) ===");
        runSkinnySuite(duck, d10, true, true, true, 40, 3, 20);

        System.out.println("=== Stage C: fit_global_coupled (3 scens, U!=0, nnz(U)=" + dg.meta.get("NNZ_U")
                + ", rho=" + dg.meta.get("RHO_L_INV_U_0") + ") ===");
        runSkinnySuite(duck, dg, true, true, true, 40, 3, 25);

        System.out.println("=== Stage D: fit_two_curve_100x100 (4 scens, 200 coupled params, LIN_ZERO) ===");
        runSkinnySuite(duck, d100, false, true, true, 40, 2, 1);

        System.out.println("=== Stage E: fit_xccy_4curve_lin (4-curve USD/EUR XCCY, N=40, LIN_ZERO, nnz(U)="
                + dxLin.meta.get("NNZ_U") + ", rho=" + dxLin.meta.get("RHO_L_INV_U_0") + ") ===");
        runSkinnySuite(duck, dxLin, true, true, true, 40, 3, 25);

        System.out.println("=== Stage F: Single self-contained Pure function e::fitCurves ===");
        runSingleFunction(duck, d10, 40);
        runSingleFunction(duck, dxLin, 40);
    }
}
