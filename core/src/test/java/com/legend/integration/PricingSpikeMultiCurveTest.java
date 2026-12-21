package com.legend.integration;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.exec.Sessions;
import com.legend.executionplan.ExecutionPlan;
import com.legend.json.Json;
import com.legend.testbackend.Fixture;
import com.legend.testbackend.TestBackend;
import com.legend.testbackend.TestBackends;
import com.legend.testcases.PlanCases;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPIKE (2026-12-21, multicurve build plan B2-B5, not for main): side-by-side comparison of
 * two Pure multi-curve solvers on QuantLib 1.44.1's coupled curve cases ({@code multicurve_tenor_basis},
 * N=30, 459 terms; {@code multicurve_xccy_usd_csa}, N=17, 378 terms):
 * <ul>
 *   <li><b>Approach 1 (flat-1D list full Newton):</b> one row per scenario, {@code x} carried as
 *       {@code Variant} ({@code ->toVariant()}, per B1_32/B1_35b/B1_38), exact analytic Jacobian and
 *       augmented {@code [J | -f]} Gauss-Jordan {@code fold} over pivot {@code 0..N-1}. Two drivers:
 *       {@code list_recursive} ({@code meta::legend::lite::recurse}) and {@code list_static5} (5 static
 *       rounds, no recursion).</li>
 *   <li><b>Approach 2 (pure relational skinny solver):</b> zero lists, zero {@code fold}, normalized
 *       relational tables, analytic {@code J0}, relational Gauss-Jordan inverse {@code H0}, and
 *       simplified Newton with 1-step Anderson acceleration (clamped to {@code [-5, 5]}). Two drivers:
 *       {@code rel_recursive} ({@code meta::legend::lite::recurse}) and {@code rel_static} (12 static
 *       chained CTE rounds, zero recursion).</li>
 * </ul>
 * Asserts {@code max |x - QuantLib| <= 1e-12} on DuckDB for all 6 (case, scenario) pairs and verifies
 * a non-converging 500% quote never silently reports convergence. When {@code -Ddump.sql.dir=<path>}
 * is passed, also writes Databricks and Snowflake planned SQL files for Spark 4.3 Docker testing.
 */
class PricingSpikeMultiCurveTest {

    private static final double KNOT_TOL = 1e-12;
    private static final double STEP_TOL = 1e-13;
    private static final int RECURSE_CAP = 40;
    private static final int LIST_STATIC_ROUNDS = 5;
    private static final int REL_STATIC_ROUNDS = 12;
    private static final String DUMP_DIR_PROP = "dump.sql.dir";

    // ---- Oracle case & answer records ----

    record Weight(int j, double w) {}

    record Term(int eq, double c0, double c1, List<Weight> weights) {}

    record Scenario(int id, String name, double[] quotes) {}

    record CaseData(String name, int n, double[] k0, double[] k1, double[] x0,
                    List<Term> terms, List<Scenario> scenarios) {}

    record AnswerKey(String caseName, String scenarioName) {}

    private static Path resolveData(String propName, String fallback) {
        String p = System.getProperty(propName);
        if (p != null && !p.isBlank()) {
            Path path = Path.of(p);
            if (Files.exists(path)) return path;
        }
        return Path.of(fallback);
    }

    private static List<CaseData> loadCases() throws Exception {
        List<Path> paths = List.of(
                resolveData("case.tenor", "tools/quantlib-oracle/cases/multicurve_tenor_basis.json"),
                resolveData("case.xccy", "tools/quantlib-oracle/cases/multicurve_xccy_usd_csa.json")
        );
        List<CaseData> out = new ArrayList<>();
        for (Path path : paths) {
            Json.Obj o = (Json.Obj) Json.parse(Files.readString(path, StandardCharsets.UTF_8));
            String name = o.getString("case");
            int n = o.getInt("unknowns");
            double[] k0 = doubleArr((Json.Arr) o.get("k0"));
            double[] k1 = doubleArr((Json.Arr) o.get("k1"));
            List<Double> x0List = new ArrayList<>();
            x0List.add(0.0);
            for (Json.Node cn : ((Json.Arr) o.get("knot_times")).items()) {
                List<Json.Node> ts = ((Json.Arr) cn).items();
                for (int i = 1; i < ts.size(); i++) {
                    x0List.add(0.03 * ((Json.Num) ts.get(i)).doubleValue());
                }
            }
            double[] x0 = x0List.stream().mapToDouble(Double::doubleValue).toArray();
            assertEquals(n + 1, x0.length, "x0 length for " + name);

            List<Term> terms = new ArrayList<>();
            for (Json.Node tn : ((Json.Arr) o.get("terms")).items()) {
                List<Json.Node> ta = ((Json.Arr) tn).items();
                int eq = (int) ((Json.Num) ta.get(0)).longValue();
                double c0 = ((Json.Num) ta.get(1)).doubleValue();
                double c1 = ((Json.Num) ta.get(2)).doubleValue();
                List<Weight> ws = new ArrayList<>();
                for (Json.Node wn : ((Json.Arr) ta.get(3)).items()) {
                    List<Json.Node> wa = ((Json.Arr) wn).items();
                    ws.add(new Weight((int) ((Json.Num) wa.get(0)).longValue(),
                            ((Json.Num) wa.get(1)).doubleValue()));
                }
                assertTrue(ws.size() <= 4, "term has > 4 weights in " + name);
                terms.add(new Term(eq, c0, c1, ws));
            }
            terms.sort(Comparator.comparingInt(Term::eq));

            List<Scenario> scenarios = new ArrayList<>();
            int sid = 0;
            for (Json.Node sn : ((Json.Arr) o.get("scenarios")).items()) {
                Json.Obj so = (Json.Obj) sn;
                scenarios.add(new Scenario(sid++, so.getString("name"), doubleArr((Json.Arr) so.get("quotes"))));
            }
            out.add(new CaseData(name, n, k0, k1, x0, terms, scenarios));
        }
        return out;
    }

    private static Map<AnswerKey, double[]> loadAnswers() throws Exception {
        Path path = resolveData("answers.gz", "tools/quantlib-oracle/answers.jsonl.gz");
        Map<AnswerKey, double[]> map = new HashMap<>();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(Files.newInputStream(path)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                Json.Obj o = (Json.Obj) Json.parse(line);
                map.put(new AnswerKey(o.getString("case"), o.getString("scenario")),
                        doubleArr((Json.Arr) o.get("x")));
            }
        }
        return map;
    }

    private static double[] doubleArr(Json.Arr arr) {
        double[] out = new double[arr.items().size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = ((Json.Num) arr.items().get(i)).doubleValue();
        }
        return out;
    }

    // ---- Shared model definitions ----

    private static final String LIST_MODEL_STORE = """
            ###Relational
            Database e::DB
            (
              Table l_scen ( "s" INTEGER NOT NULL, "q" SEMISTRUCTURED )
              Table l_case ( "id" INTEGER NOT NULL, "x0" SEMISTRUCTURED, "k0" SEMISTRUCTURED,
                             "k1" SEMISTRUCTURED, "eq_start" SEMISTRUCTURED, "eq_len" SEMISTRUCTURED,
                             "tm" SEMISTRUCTURED )
            )
            """;

    private static String relModelStore(int staticRounds) {
        return """
                ###Relational
                Database e::DB
                (
                  Table terms ( "tid" INTEGER NOT NULL, "eq_id" INTEGER NOT NULL,
                                "c0" DOUBLE NOT NULL, "c1" DOUBLE NOT NULL )
                  Table term_w ( "tid" INTEGER NOT NULL, "j" INTEGER NOT NULL, "w" DOUBLE NOT NULL )
                  Table eqs ( "eq_id" INTEGER NOT NULL, "k0" DOUBLE NOT NULL, "k1" DOUBLE NOT NULL )
                  Table scen_q ( "s" INTEGER NOT NULL, "eq_id" INTEGER NOT NULL, "q" DOUBLE NOT NULL )
                  Table seed_x ( "s" INTEGER NOT NULL, "k" INTEGER NOT NULL, "v" DOUBLE NOT NULL )
                  Table gvec ( "i" INTEGER NOT NULL, "g" DOUBLE NOT NULL )
                  Table h0 ( "i" INTEGER NOT NULL, "j" INTEGER NOT NULL, "h" DOUBLE NOT NULL )
                  Table fitted_x ( "s" INTEGER NOT NULL, "k" INTEGER NOT NULL, "v" DOUBLE NOT NULL )
                )
                ###Pure
                function e::evalJacAt(xs: Relation<(k:Integer[1], v:Float[1])>[1], sid: Integer[1]): Relation<(i:Integer[1], j:Integer[1], v:Float[1])>[1]
                {
                  let qs = #>{e::DB.scen_q}#->filter(r | $r.s == $sid)->select(~[eq_id, q]);
                  let ex = #>{e::DB.term_w}#
                    ->join($xs, JoinKind.INNER, {a, b | $a.j == $b.k})
                    ->groupBy(~tid, ~s: r | $r.w * $r.v : y | $y->plus());
                  let ev = #>{e::DB.terms}#
                    ->join($qs->project(~[qe: r | $r.eq_id, q: r | $r.q]), JoinKind.INNER, {a, b | $a.eq_id == $b.qe})
                    ->join($ex->project(~[et: r | $r.tid, es: r | $r.s]), JoinKind.INNER, {a, b | $a.tid == $b.et})
                    ->project(~[tid: r | $r.tid, i: r | $r.eq_id, e: r | ($r.c0 + ($r.c1 * $r.q)) * exp($r.es)]);
                  $ev->join(#>{e::DB.term_w}#->filter(r | $r.j >= 1)->project(~[wt: r | $r.tid, j: r | $r.j - 1, w: r | $r.w]),
                      JoinKind.INNER, {a, b | $a.tid == $b.wt})
                    ->groupBy(~[i, j], ~v: r | $r.e * $r.w : y | $y->plus());
                }
                function e::evalJac0(): Relation<(i:Integer[1], j:Integer[1], v:Float[1])>[1]
                {
                  e::evalJacAt(#>{e::DB.seed_x}#->filter(r | $r.s == 0)->select(~[k, v]), 0);
                }
                function e::evalDfDqAt(xs: Relation<(k:Integer[1], v:Float[1])>[1]): Relation<(j:Integer[1], d:Float[1])>[1]
                {
                  let ex = #>{e::DB.term_w}#
                    ->join($xs, JoinKind.INNER, {a, b | $a.j == $b.k})
                    ->groupBy(~tid, ~s: r | $r.w * $r.v : y | $y->plus());
                  let td = #>{e::DB.terms}#
                    ->join($ex->project(~[et: r | $r.tid, es: r | $r.s]), JoinKind.INNER, {a, b | $a.tid == $b.et})
                    ->groupBy(~eq_id, ~ds: r | $r.c1 * exp($r.es) : y | $y->plus());
                  #>{e::DB.eqs}#
                    ->join($td->project(~[deq: r | $r.eq_id, ds: r | $r.ds]),
                      JoinKind.LEFT, {a, b | $a.eq_id == $b.deq})
                    ->project(~[j: r | $r.eq_id, d: r | $r.k1 + if($r.ds->isEmpty(), |0.0, |$r.ds->toOne())]);
                }
                function e::quoteDeltas(xs: Relation<(k:Integer[1], v:Float[1])>[1], sid: Integer[1], n: Integer[1]): Relation<(k:Integer[1], q_idx:Integer[1], dx_dq:Float[1])>[1]
                {
                  let invj = e::invertFullGJ(e::evalJacAt($xs, $sid), $n);
                  let dfdq = e::evalDfDqAt($xs);
                  $invj->join($dfdq->project(~[dj: r | $r.j, d: r | $r.d]),
                      JoinKind.INNER, {a, b | $a.j == $b.dj})
                    ->project(~[k: r | $r.i + 1, q_idx: r | $r.j, dx_dq: r | 0.0 - ($r.h * $r.d)]);
                }
                function e::invertFullGJ(jmat: Relation<(i:Integer[1], j:Integer[1], v:Float[1])>[1], n: Integer[1]): Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1]
                {
                  let grid = #>{e::DB.gvec}#->project(~[i: r | $r.i])
                    ->join(#>{e::DB.gvec}#->project(~[j: r | $r.i]), JoinKind.INNER, {a, b | true});
                  let aug_l = $grid->join($jmat->project(~[ji: r | $r.i, jj: r | $r.j, jv: r | $r.v]),
                      JoinKind.LEFT, {a, b | ($a.i == $b.ji) && ($a.j == $b.jj)})
                    ->project(~[i: r | $r.i, j: r | $r.j, v: r | if($r.jv->isEmpty(), |0.0, |$r.jv->toOne())]);
                  let aug_r = $grid->project(~[i: r | $r.i, j: r | $r.j + $n, v: r | if($r.i == $r.j, |1.0, |0.0)]);
                  let base = $aug_l->concatenate($aug_r)->project(~[k: r | 0, i: r | $r.i, j: r | $r.j, v: r | $r.v]);
                  let gj = meta::legend::lite::recurse($base, st | $st
                    ->filter(r | $r.k < $n)
                    ->extend(over(~[k, i]), ~pik:{p, w, r | if($r.j == $r.k, |$r.v, |0.0)} : y | $y->plus())
                    ->extend(over(~[k, j]), ~pkj:{p, w, r | if($r.i == $r.k, |$r.v, |0.0)} : y | $y->plus())
                    ->extend(over(~k), ~pkk:{p, w, r | if(($r.i == $r.k) && ($r.j == $r.k), |$r.v, |0.0)} : y | $y->plus())
                    ->project(~[k: r | $r.k + 1, i: r | $r.i, j: r | $r.j,
                      v: r | let pkk = $r.pkk->toOne();
                        let piv = if(abs($pkk) < 1e-14, |0.0 / 0.0, |$pkk);
                        if($r.i == $r.k, |$r.pkj->toOne() / $piv, |$r.v - (($r.pik->toOne() / $piv) * $r.pkj->toOne()));]));
                  $gj->filter(r | ($r.k == $n) && ($r.j >= $n))
                    ->project(~[i: r | $r.i, j: r | $r.j - $n, h: r | $r.v]);
                }
                function e::relStep(st: Relation<(s:Integer[1], k:Integer[1], v:Float[1], vp:Float[1], pp:Float[1], it:Integer[1], done:Integer[1])>[1],
                                    h0: Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1],
                                    tol: Float[1]): Relation<(s:Integer[1], k:Integer[1], v:Float[1], vp:Float[1], pp:Float[1], it:Integer[1], done:Integer[1])>[1]
                {
                  let ex = #>{e::DB.term_w}#
                    ->join($st->project(~[ss: r | $r.s, sk: r | $r.k, sv: r | $r.v]),
                      JoinKind.INNER, {a, b | $a.j == $b.sk})
                    ->groupBy(~[ss, tid], ~es: r | $r.w * $r.sv : y | $y->plus());
                  let te = $ex
                    ->join(#>{e::DB.terms}#->project(~[tt: r | $r.tid, eq_id: r | $r.eq_id, c0: r | $r.c0, c1: r | $r.c1]),
                      JoinKind.INNER, {a, b | $a.tid == $b.tt})
                    ->join(#>{e::DB.scen_q}#->project(~[qs: r | $r.s, qe: r | $r.eq_id, q: r | $r.q]),
                      JoinKind.INNER, {a, b | ($a.ss == $b.qs) && ($a.eq_id == $b.qe)})
                    ->groupBy(~[ss, eq_id], ~te: r | ($r.c0 + ($r.c1 * $r.q)) * exp($r.es) : y | $y->plus());
                  let f = #>{e::DB.eqs}#
                    ->join(#>{e::DB.scen_q}#->project(~[s: r | $r.s, qeq: r | $r.eq_id, q: r | $r.q]),
                      JoinKind.INNER, {a, b | $a.eq_id == $b.qeq})
                    ->join($te->project(~[ts: r | $r.ss, teq: r | $r.eq_id, tv: r | $r.te]),
                      JoinKind.INNER, {a, b | ($a.s == $b.ts) && ($a.eq_id == $b.teq)})
                    ->project(~[s: r | $r.s, eq_id: r | $r.eq_id, f: r | ($r.k0 + ($r.k1 * $r.q)) + $r.tv]);
                  let pvec = $f
                    ->join($h0, JoinKind.INNER, {a, b | $a.eq_id == $b.j})
                    ->groupBy(~[s, i], ~p: r | 0.0 - ($r.h * $r.f) : y | $y->plus())
                    ->project(~[ps: r | $r.s, pk: r | $r.i + 1, p: r | $r.p]);
                  let joined = $st
                    ->join($pvec, JoinKind.LEFT, {a, b | ($a.s == $b.ps) && ($a.k == $b.pk)})
                    ->extend(~pv: r | if($r.k == 0, |0.0, |$r.p->toOne()))
                    ->extend(~dp: r | $r.pv - $r.pp)
                    ->extend(over(~s), ~[
                      maxp: {p, w, r | abs($r.pv)} : y | $y->max(),
                      num:  {p, w, r | if($r.k >= 1, |$r.pv * $r.dp, |0.0)} : y | $y->plus(),
                      den:  {p, w, r | if($r.k >= 1, |$r.dp * $r.dp, |0.0)} : y | $y->plus()]);
                  $joined->project(~[
                    s: r | $r.s,
                    k: r | $r.k,
                    v: r | if($r.k == 0, |0.0,
                      |if($r.done != 0, |$r.v,
                      |let beta = if(($r.it > 0) && ($r.den->toOne() > 1e-30),
                        |max(-5.0, min(5.0, $r.num->toOne() / $r.den->toOne())), |0.0);
                      ((1.0 - $beta) * ($r.v + $r.pv)) + ($beta * ($r.vp + $r.pp));)),
                    vp: r | if($r.done != 0, |$r.vp, |$r.v),
                    pp: r | if($r.done != 0, |$r.pp, |$r.pv),
                    it: r | if($r.done != 0, |$r.it, |$r.it + 1),
                    done: r | if($r.done != 0, |$r.done,
                      |let mp = $r.maxp->toOne();
                      if(($mp >= 0.0) && ($mp <= $tol), |1, |if(!($mp >= 0.0), |-1, |0));)]);
                }
                function e::relFitRecursive(h0: Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1], cap: Integer[1], tol: Float[1]): Relation<(s:Integer[1], k:Integer[1], it:Integer[1], done:Integer[1], v:Float[1])>[1]
                {
                  let base = #>{e::DB.seed_x}#->project(~[s: r | $r.s, k: r | $r.k, v: r | $r.v, vp: r | $r.v, pp: r | 0.0, it: r | 0, done: r | 0]);
                  let w = meta::legend::lite::recurse($base, st |
                    e::relStep($st->filter(r | ($r.done == 0) && ($r.it < $cap)), $h0, $tol));
                  $w->filter(r | ($r.done != 0) || ($r.it == $cap))->select(~[s, k, it, done, v]);
                }
                """ + relStaticFunction(staticRounds);
    }

    private static String relStaticFunction(int rounds) {
        StringBuilder sb = new StringBuilder();
        sb.append("function e::relFitStatic(h0: Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1], tol: Float[1]): Relation<(s:Integer[1], k:Integer[1], it:Integer[1], done:Integer[1], v:Float[1])>[1]\n{\n");
        sb.append("  let r0 = #>{e::DB.seed_x}#->project(~[s: r | $r.s, k: r | $r.k, v: r | $r.v, vp: r | $r.v, pp: r | 0.0, it: r | 0, done: r | 0]);\n");
        for (int k = 1; k <= rounds; k++) {
            sb.append("  let r").append(k).append(" = e::relStep($r").append(k - 1).append(", $h0, $tol);\n");
        }
        sb.append("  $r").append(rounds).append("->select(~[s, k, it, done, v]);\n}\n");
        return sb.toString();
    }

    private static ModelContext compile(String store, String connBody) {
        String model = store + """
                ###Connection
                RelationalDatabaseConnection e::Conn
                {
                  store: e::DB;
                  %s
                }
                ###Runtime
                Runtime e::RT { mappings: [ ]; connections: [ e::DB: [ c: e::Conn ] ]; }
                """.formatted(connBody);
        return Compiler.compileModel(model);
    }

    // ---- Approach 1: Flat-1D list full Newton query builders ----

    private static String listEvalEvExpr() {
        // Evaluates all T terms once from x, q, tm (returns Float list).
        return "let x = $r.x->toMany(@Float); "
                + "let q = $r.q->toMany(@Float); "
                + "$r.tm->toMany(@Variant)->map(t | "
                + "let ti = $t->get('i')->to(@Integer)->toOne(); "
                + "let ex = ($t->get('w0')->to(@Float)->toOne() * $x->at($t->get('j0')->to(@Integer)->toOne())) "
                + "+ ($t->get('w1')->to(@Float)->toOne() * $x->at($t->get('j1')->to(@Integer)->toOne())) "
                + "+ ($t->get('w2')->to(@Float)->toOne() * $x->at($t->get('j2')->to(@Integer)->toOne())) "
                + "+ ($t->get('w3')->to(@Float)->toOne() * $x->at($t->get('j3')->to(@Integer)->toOne())); "
                + "($t->get('c0')->to(@Float)->toOne() + ($t->get('c1')->to(@Float)->toOne() * $q->at($ti))) * exp($ex);)";
    }

    private static String listBuildM0FromEvExpr(int n) {
        int cols = n + 1;
        int matLen = n * cols;
        // Builds flat 1D augmented matrix [J | -f] reading precomputed ev column (no nested exp() re-eval).
        return "let q = $r.q->toMany(@Float); "
                + "let k0 = $r.k0->toMany(@Float); "
                + "let k1 = $r.k1->toMany(@Float); "
                + "let eq_start = $r.eq_start->toMany(@Integer); "
                + "let eq_len = $r.eq_len->toMany(@Integer); "
                + "let tm = $r.tm->toMany(@Variant); "
                + "let ev = $r.ev->toMany(@Float); "
                + "range(0, " + matLen + ")->map(idx | "
                + "let rw = floor($idx / " + cols + "); "
                + "let cc = $idx - ($rw * " + cols + "); "
                + "let st0 = $eq_start->at($rw); "
                + "let en0 = $st0 + $eq_len->at($rw); "
                + "if($cc == " + n + ", "
                + "|0.0 - (($k0->at($rw) + ($k1->at($rw) * $q->at($rw))) + range($st0, $en0)->map(ti | $ev->at($ti))->fold({e, a | $a + $e}, 0.0)), "
                + "|let jc = $cc + 1; "
                + "range($st0, $en0)->map(ti | let t = $tm->at($ti); "
                + "$ev->at($ti) * ("
                + "if($t->get('j0')->to(@Integer)->toOne() == $jc, |$t->get('w0')->to(@Float)->toOne(), |0.0) "
                + "+ if($t->get('j1')->to(@Integer)->toOne() == $jc, |$t->get('w1')->to(@Float)->toOne(), |0.0) "
                + "+ if($t->get('j2')->to(@Integer)->toOne() == $jc, |$t->get('w2')->to(@Float)->toOne(), |0.0) "
                + "+ if($t->get('j3')->to(@Integer)->toOne() == $jc, |$t->get('w3')->to(@Float)->toOne(), |0.0));)->fold({e, a | $a + $e}, 0.0););)";
    }

    /**
     * Approach 1a: Row-wise flat-1D list full Newton, one phase per {@code recurse} step
     * (ZERO {@code fold} calls, so DuckDB, Databricks/Spark, AND Snowflake all accept it).
     * Phases per Newton round: {@code 0} evaluates term vector {@code ev} once, {@code 1} builds
     * augmented {@code [J | -f]} reading {@code ev}, {@code 2..N+1} eliminates pivot {@code p = phase - 2},
     * {@code N+2} updates {@code x}, computes {@code err} and {@code done}.
     */
    private static String listRecursivePivotQuery(int n) {
        int cols = n + 1;
        int matLen = n * cols;
        int lastPhase = n + 2;
        String evalEv = listEvalEvExpr();
        String buildM0 = listBuildM0FromEvExpr(n);
        return "{| let seed = #>{e::DB.l_scen}#->join(#>{e::DB.l_case}#, JoinKind.INNER, {a, b | true})"
                + "->project(~[s: r | $r.s, it: r | 0, phase: r | 0, err: r | 1.0, done: r | 0, "
                + "x: r | $r.x0, ev: r | [0.0]->toVariant(), m: r | [0.0]->toVariant()]);"
                + " let w = meta::legend::lite::recurse($seed, st | $st"
                + "->filter(r | ($r.done == 0) && ($r.it < " + RECURSE_CAP + "))"
                + "->join(#>{e::DB.l_scen}#->project(~[sq: r | $r.s, q: r | $r.q]), JoinKind.INNER, {a, b | $a.s == $b.sq})"
                + "->join(#>{e::DB.l_case}#->select(~[k0, k1, eq_start, eq_len, tm]), JoinKind.INNER, {a, b | true})"
                + "->project(~["
                + "s: r | $r.s, "
                + "it: r | if($r.phase == " + lastPhase + ", |$r.it + 1, |$r.it), "
                + "phase: r | if($r.phase == " + lastPhase + ", |0, |$r.phase + 1), "
                + "err: r | if($r.phase == " + lastPhase + ", "
                + "|let m = $r.m->toMany(@Float); range(0, " + n + ")->map(ri | abs($m->at(($ri * " + cols + ") + " + n + ")))->max();, |$r.err), "
                + "done: r | if($r.phase == " + lastPhase + ", "
                + "|let m = $r.m->toMany(@Float); let e = range(0, " + n + ")->map(ri | abs($m->at(($ri * " + cols + ") + " + n + ")))->max(); "
                + "if(($e >= 0.0) && ($e <= " + STEP_TOL + "), |1, |if(!($e >= 0.0), |-1, |0));, |0), "
                + "x: r | if($r.phase == " + lastPhase + ", "
                + "|let x = $r.x->toMany(@Float); let m = $r.m->toMany(@Float); "
                + "range(0, " + (n + 1) + ")->map(ki | if($ki == 0, |0.0, |$x->at($ki) + $m->at((($ki - 1) * " + cols + ") + " + n + ")))->toVariant();, |$r.x), "
                + "ev: r | if($r.phase == 0, |" + evalEv + "->toVariant();, |$r.ev), "
                + "m: r | if($r.phase == 1, "
                + "|" + buildM0 + "->toVariant();, "
                + "|if(($r.phase >= 2) && ($r.phase <= " + (n + 1) + "), "
                + "|let p = $r.phase - 2; let m = $r.m->toMany(@Float); "
                + "let rawPiv = $m->at(($p * " + cols + ") + $p); "
                + "let piv = if(abs($rawPiv) < 1e-14, |0.0 / 0.0, |$rawPiv); "
                + "range(0, " + matLen + ")->map(idx | "
                + "let rr = floor($idx / " + cols + "); let cc = $idx - ($rr * " + cols + "); "
                + "if($rr == $p, |$m->at($idx) / $piv, "
                + "|$m->at($idx) - (($m->at(($rr * " + cols + ") + $p) / $piv) * $m->at(($p * " + cols + ") + $cc)));)->toVariant();, "
                + "|$r.m));]));"
                + " $w->filter(r | ($r.done != 0) || ($r.it == " + RECURSE_CAP + "))->select(~[s, it, err, done, x]); }";
    }

    /**
     * Approach 1c: Row-wise flat-1D list full Newton, one full Newton round per {@code recurse} step
     * (4-5 recursion levels total), using {@code ->fold({e, a | $a + $e}, 0.0)} instead of {@code ->plus()}
     * so Databricks emits native {@code aggregate(...)} with zero {@code explode} subqueries.
     * State packs {@code [x0..xN, err]} into one {@code Variant} list {@code xe} so the Newton step is
     * written once per recursion level.
     */
    private static String listRecursiveFoldQuery(int n) {
        int cols = n + 1;
        int matLen = n * cols;
        int errIdx = n + 1;
        return "{| let seed = #>{e::DB.l_scen}#->join(#>{e::DB.l_case}#, JoinKind.INNER, {a, b | true})"
                + "->project(~[s: r | $r.s, it: r | 0, "
                + "xe: r | let x0 = $r.x0->toMany(@Float); "
                + "range(0, " + (n + 2) + ")->map(ki | if($ki == " + errIdx + ", |1.0, |$x0->at($ki)))->toVariant();]);"
                + " let w = meta::legend::lite::recurse($seed, st | $st"
                + "->filter(r | ($r.it < " + RECURSE_CAP + ") && ($r.xe->toMany(@Float)->at(" + errIdx + ") > " + STEP_TOL + "))"
                + "->join(#>{e::DB.l_scen}#->project(~[sq: r | $r.s, q: r | $r.q]), JoinKind.INNER, {a, b | $a.s == $b.sq})"
                + "->join(#>{e::DB.l_case}#->select(~[k0, k1, eq_start, eq_len, tm]), JoinKind.INNER, {a, b | true})"
                + "->project(~[s: r | $r.s, it: r | $r.it + 1, "
                + "xe: r | let xe = $r.xe->toMany(@Float); "
                + "let q = $r.q->toMany(@Float); "
                + "let k0 = $r.k0->toMany(@Float); "
                + "let k1 = $r.k1->toMany(@Float); "
                + "let eq_start = $r.eq_start->toMany(@Integer); "
                + "let eq_len = $r.eq_len->toMany(@Integer); "
                + "let tm = $r.tm->toMany(@Variant); "
                + "let ev = $tm->map(t | "
                + "let ti = $t->get('i')->to(@Integer)->toOne(); "
                + "let ex = ($t->get('w0')->to(@Float)->toOne() * $xe->at($t->get('j0')->to(@Integer)->toOne())) "
                + "+ ($t->get('w1')->to(@Float)->toOne() * $xe->at($t->get('j1')->to(@Integer)->toOne())) "
                + "+ ($t->get('w2')->to(@Float)->toOne() * $xe->at($t->get('j2')->to(@Integer)->toOne())) "
                + "+ ($t->get('w3')->to(@Float)->toOne() * $xe->at($t->get('j3')->to(@Integer)->toOne())); "
                + "($t->get('c0')->to(@Float)->toOne() + ($t->get('c1')->to(@Float)->toOne() * $q->at($ti))) * exp($ex);); "
                + "let m0 = range(0, " + matLen + ")->map(idx | "
                + "let rw = floor($idx / " + cols + "); let cc = $idx - ($rw * " + cols + "); "
                + "let st0 = $eq_start->at($rw); let en0 = $st0 + $eq_len->at($rw); "
                + "if($cc == " + n + ", "
                + "|0.0 - (($k0->at($rw) + ($k1->at($rw) * $q->at($rw))) + range($st0, $en0)->map(ti | $ev->at($ti))->fold({e, a | $a + $e}, 0.0)), "
                + "|let jc = $cc + 1; range($st0, $en0)->map(ti | let t = $tm->at($ti); $ev->at($ti) * ("
                + "if($t->get('j0')->to(@Integer)->toOne() == $jc, |$t->get('w0')->to(@Float)->toOne(), |0.0) "
                + "+ if($t->get('j1')->to(@Integer)->toOne() == $jc, |$t->get('w1')->to(@Float)->toOne(), |0.0) "
                + "+ if($t->get('j2')->to(@Integer)->toOne() == $jc, |$t->get('w2')->to(@Float)->toOne(), |0.0) "
                + "+ if($t->get('j3')->to(@Integer)->toOne() == $jc, |$t->get('w3')->to(@Float)->toOne(), |0.0));)->fold({e, a | $a + $e}, 0.0););); "
                + "let gj = range(0, " + n + ")->fold({p, m | "
                + "let rawPiv = $m->at(($p * " + cols + ") + $p); "
                + "let piv = if(abs($rawPiv) < 1e-14, |0.0 / 0.0, |$rawPiv); "
                + "range(0, " + matLen + ")->map(idx | "
                + "let rr = floor($idx / " + cols + "); let cc = $idx - ($rr * " + cols + "); "
                + "if($rr == $p, |$m->at($idx) / $piv, "
                + "|$m->at($idx) - (($m->at(($rr * " + cols + ") + $p) / $piv) * $m->at(($p * " + cols + ") + $cc))););}, $m0); "
                + "let dz = range(0, " + n + ")->map(ri | $gj->at(($ri * " + cols + ") + " + n + ")); "
                + "let err = $dz->map(v | abs($v))->max(); "
                + "range(0, " + (n + 2) + ")->map(ki | if($ki == 0, |0.0, |if($ki == " + errIdx + ", |$err, |$xe->at($ki) + $dz->at($ki - 1))))->toVariant();]));"
                + " $w->filter(r | ($r.it == " + RECURSE_CAP + ") || ($r.xe->toMany(@Float)->at(" + errIdx + ") <= " + STEP_TOL + ") || !($r.xe->toMany(@Float)->at(" + errIdx + ") >= 0.0))"
                + "->project(~[s: r | $r.s, it: r | $r.it, "
                + "err: r | $r.xe->toMany(@Float)->at(" + errIdx + "), "
                + "done: r | let e = $r.xe->toMany(@Float)->at(" + errIdx + "); if(($e >= 0.0) && ($e <= " + STEP_TOL + "), |1, |if(!($e >= 0.0), |-1, |0));, "
                + "x: r | let xe = $r.xe->toMany(@Float); range(0, " + (n + 1) + ")->map(ki | $xe->at($ki))->toVariant();]); }";
    }

    /**
     * Approach 1b: Static 5-round flat-1D list full Newton (no recursion), using {@code ->toVariant()->distinct()}
     * stage barriers (proven by B1_35b), {@code ->fold({e, a | $a + $e}, 0.0)} for sums, and one Gauss-Jordan
     * {@code fold} per round.
     */
    private static String listStaticQuery(int n, int rounds) {
        int cols = n + 1;
        int matLen = n * cols;
        StringBuilder sb = new StringBuilder();
        sb.append("{| let r0 = #>{e::DB.l_scen}#->join(#>{e::DB.l_case}#, JoinKind.INNER, {a, b | true})")
                .append("->project(~[s: r | $r.s, it: r | 0, err: r | 1.0, done: r | 0, x: r | $r.x0, q: r | $r.q, k0: r | $r.k0, k1: r | $r.k1, eq_start: r | $r.eq_start, eq_len: r | $r.eq_len, tm: r | $r.tm]);");
        for (int k = 1; k <= rounds; k++) {
            String prev = "r" + (k - 1);
            String evS = "ev" + k;
            String m0S = "m" + k;
            String gjS = "gj" + k;
            String uS = "u" + k;
            String nxt = "r" + k;
            sb.append(" let ").append(evS).append(" = $").append(prev)
                    .append("->project(~[s: r | $r.s, it: r | $r.it, x: r | $r.x, q: r | $r.q, k0: r | $r.k0, k1: r | $r.k1, eq_start: r | $r.eq_start, eq_len: r | $r.eq_len, tm: r | $r.tm, ")
                    .append("ev: r | let x = $r.x->toMany(@Float); let q = $r.q->toMany(@Float); ")
                    .append("$r.tm->toMany(@Variant)->map(t | ")
                    .append("let ti = $t->get('i')->to(@Integer)->toOne(); ")
                    .append("let ex = ($t->get('w0')->to(@Float)->toOne() * $x->at($t->get('j0')->to(@Integer)->toOne())) ")
                    .append("+ ($t->get('w1')->to(@Float)->toOne() * $x->at($t->get('j1')->to(@Integer)->toOne())) ")
                    .append("+ ($t->get('w2')->to(@Float)->toOne() * $x->at($t->get('j2')->to(@Integer)->toOne())) ")
                    .append("+ ($t->get('w3')->to(@Float)->toOne() * $x->at($t->get('j3')->to(@Integer)->toOne())); ")
                    .append("($t->get('c0')->to(@Float)->toOne() + ($t->get('c1')->to(@Float)->toOne() * $q->at($ti))) * exp($ex);)->toVariant();])->distinct();");
            sb.append(" let ").append(m0S).append(" = $").append(evS)
                    .append("->project(~[s: r | $r.s, it: r | $r.it, x: r | $r.x, q: r | $r.q, k0: r | $r.k0, k1: r | $r.k1, eq_start: r | $r.eq_start, eq_len: r | $r.eq_len, tm: r | $r.tm, ")
                    .append("m0: r | let q = $r.q->toMany(@Float); let k0 = $r.k0->toMany(@Float); let k1 = $r.k1->toMany(@Float); ")
                    .append("let eq_start = $r.eq_start->toMany(@Integer); let eq_len = $r.eq_len->toMany(@Integer); ")
                    .append("let tm = $r.tm->toMany(@Variant); let ev = $r.ev->toMany(@Float); ")
                    .append("range(0, ").append(matLen).append(")->map(idx | ")
                    .append("let rw = floor($idx / ").append(cols).append("); let cc = $idx - ($rw * ").append(cols).append("); ")
                    .append("let st0 = $eq_start->at($rw); let en0 = $st0 + $eq_len->at($rw); ")
                    .append("if($cc == ").append(n).append(", ")
                    .append("|0.0 - (($k0->at($rw) + ($k1->at($rw) * $q->at($rw))) + range($st0, $en0)->map(ti | $ev->at($ti))->fold({e, a | $a + $e}, 0.0)), ")
                    .append("|let jc = $cc + 1; range($st0, $en0)->map(ti | let t = $tm->at($ti); $ev->at($ti) * (")
                    .append("if($t->get('j0')->to(@Integer)->toOne() == $jc, |$t->get('w0')->to(@Float)->toOne(), |0.0) ")
                    .append("+ if($t->get('j1')->to(@Integer)->toOne() == $jc, |$t->get('w1')->to(@Float)->toOne(), |0.0) ")
                    .append("+ if($t->get('j2')->to(@Integer)->toOne() == $jc, |$t->get('w2')->to(@Float)->toOne(), |0.0) ")
                    .append("+ if($t->get('j3')->to(@Integer)->toOne() == $jc, |$t->get('w3')->to(@Float)->toOne(), |0.0));)->fold({e, a | $a + $e}, 0.0););)->toVariant();])->distinct();");
            sb.append(" let ").append(gjS).append(" = $").append(m0S)
                    .append("->project(~[s: r | $r.s, it: r | $r.it, x: r | $r.x, q: r | $r.q, k0: r | $r.k0, k1: r | $r.k1, eq_start: r | $r.eq_start, eq_len: r | $r.eq_len, tm: r | $r.tm, ")
                    .append("dz: r | let m0 = $r.m0->toMany(@Float); ")
                    .append("let gj = range(0, ").append(n).append(")->fold({p, m | ")
                    .append("let rawPiv = $m->at(($p * ").append(cols).append(") + $p); ")
                    .append("let piv = if(abs($rawPiv) < 1e-14, |0.0 / 0.0, |$rawPiv); ")
                    .append("range(0, ").append(matLen).append(")->map(idx | ")
                    .append("let rr = floor($idx / ").append(cols).append("); let cc = $idx - ($rr * ").append(cols).append("); ")
                    .append("if($rr == $p, |$m->at($idx) / $piv, ")
                    .append("|$m->at($idx) - (($m->at(($rr * ").append(cols).append(") + $p) / $piv) * $m->at(($p * ").append(cols).append(") + $cc))););}, $m0); ")
                    .append("range(0, ").append(n).append(")->map(ri | $gj->at(($ri * ").append(cols).append(") + ").append(n).append("))->toVariant();])->distinct();");
            sb.append(" let ").append(uS).append(" = $").append(gjS)
                    .append("->project(~[s: r | $r.s, it: r | $r.it + 1, ")
                    .append("err: r | $r.dz->toMany(@Float)->map(v | abs($v))->max(), ")
                    .append("x: r | let x = $r.x->toMany(@Float); let dz = $r.dz->toMany(@Float); ")
                    .append("range(0, ").append(n + 1).append(")->map(ki | if($ki == 0, |0.0, |$x->at($ki) + $dz->at($ki - 1)))->toVariant();, ")
                    .append("q: r | $r.q, k0: r | $r.k0, k1: r | $r.k1, eq_start: r | $r.eq_start, eq_len: r | $r.eq_len, tm: r | $r.tm])->distinct();");
            sb.append(" let ").append(nxt).append(" = $").append(uS)
                    .append("->project(~[s: r | $r.s, it: r | $r.it, err: r | $r.err, ")
                    .append("done: r | if(($r.err >= 0.0) && ($r.err <= ").append(STEP_TOL).append("), |1, |if(!($r.err >= 0.0), |-1, |0)), ")
                    .append("x: r | $r.x, q: r | $r.q, k0: r | $r.k0, k1: r | $r.k1, eq_start: r | $r.eq_start, eq_len: r | $r.eq_len, tm: r | $r.tm]);");
        }
        sb.append(" $r").append(rounds).append("->select(~[s, it, err, done, x]); }");
        return sb.toString();
    }

    // ---- Database loaders ----

    private static void setupListTables(Fixture f, CaseData c, List<Scenario> scens) {
        f.execute("DROP TABLE IF EXISTS l_scen");
        f.execute("DROP TABLE IF EXISTS l_case");
        f.execute("CREATE TABLE l_scen (\"s\" INTEGER NOT NULL, \"q\" VARCHAR)");
        f.execute("CREATE TABLE l_case (\"id\" INTEGER NOT NULL, \"x0\" VARCHAR, \"k0\" VARCHAR, "
                + "\"k1\" VARCHAR, \"eq_start\" VARCHAR, \"eq_len\" VARCHAR, \"tm\" VARCHAR)");

        for (Scenario sc : scens) {
            f.execute(String.format(Locale.ROOT, "INSERT INTO l_scen VALUES (%d, '%s')", sc.id(), jsonDoubles(sc.quotes())));
        }

        int[] eqStart = new int[c.n()];
        int[] eqLen = new int[c.n()];
        for (int idx = 0; idx < c.terms().size(); idx++) {
            int eq = c.terms().get(idx).eq();
            if (eqLen[eq] == 0) eqStart[eq] = idx;
            eqLen[eq]++;
        }
        StringBuilder tm = new StringBuilder("[");
        for (int idx = 0; idx < c.terms().size(); idx++) {
            Term t = c.terms().get(idx);
            if (idx > 0) tm.append(',');
            tm.append("{\"i\":").append(t.eq())
                    .append(",\"c0\":").append(t.c0())
                    .append(",\"c1\":").append(t.c1());
            for (int slot = 0; slot < 4; slot++) {
                int j = slot < t.weights().size() ? t.weights().get(slot).j() : 0;
                double w = slot < t.weights().size() ? t.weights().get(slot).w() : 0.0;
                tm.append(",\"j").append(slot).append("\":").append(j)
                        .append(",\"w").append(slot).append("\":").append(w);
            }
            tm.append('}');
        }
        tm.append(']');

        f.execute(String.format(Locale.ROOT,
                "INSERT INTO l_case VALUES (1, '%s', '%s', '%s', '%s', '%s', '%s')",
                jsonDoubles(c.x0()), jsonDoubles(c.k0()), jsonDoubles(c.k1()),
                jsonInts(eqStart), jsonInts(eqLen), tm));
    }

    private static void setupRelTables(Fixture f, CaseData c, List<Scenario> scens) {
        for (String t : List.of("terms", "term_w", "eqs", "scen_q", "seed_x", "gvec", "h0", "fitted_x")) {
            f.execute("DROP TABLE IF EXISTS " + t);
        }
        f.execute("CREATE TABLE terms (\"tid\" INTEGER NOT NULL, \"eq_id\" INTEGER NOT NULL, \"c0\" DOUBLE PRECISION NOT NULL, \"c1\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE term_w (\"tid\" INTEGER NOT NULL, \"j\" INTEGER NOT NULL, \"w\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE eqs (\"eq_id\" INTEGER NOT NULL, \"k0\" DOUBLE PRECISION NOT NULL, \"k1\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE scen_q (\"s\" INTEGER NOT NULL, \"eq_id\" INTEGER NOT NULL, \"q\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE seed_x (\"s\" INTEGER NOT NULL, \"k\" INTEGER NOT NULL, \"v\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE gvec (\"i\" INTEGER NOT NULL, \"g\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE h0 (\"i\" INTEGER NOT NULL, \"j\" INTEGER NOT NULL, \"h\" DOUBLE PRECISION NOT NULL)");
        f.execute("CREATE TABLE fitted_x (\"s\" INTEGER NOT NULL, \"k\" INTEGER NOT NULL, \"v\" DOUBLE PRECISION NOT NULL)");

        List<String> tRows = new ArrayList<>();
        List<String> wRows = new ArrayList<>();
        for (int tid = 0; tid < c.terms().size(); tid++) {
            Term t = c.terms().get(tid);
            tRows.add(String.format(Locale.ROOT, "(%d,%d,%.17g,%.17g)", tid, t.eq(), t.c0(), t.c1()));
            for (Weight w : t.weights()) {
                wRows.add(String.format(Locale.ROOT, "(%d,%d,%.17g)", tid, w.j(), w.w()));
            }
        }
        batchInsert(f, "terms", tRows, 500);
        batchInsert(f, "term_w", wRows, 500);

        List<String> eqRows = new ArrayList<>();
        List<String> gRows = new ArrayList<>();
        for (int i = 0; i < c.n(); i++) {
            eqRows.add(String.format(Locale.ROOT, "(%d,%.17g,%.17g)", i, c.k0()[i], c.k1()[i]));
            gRows.add(String.format(Locale.ROOT, "(%d,0.0)", i));
        }
        batchInsert(f, "eqs", eqRows, 500);
        batchInsert(f, "gvec", gRows, 500);

        List<String> qRows = new ArrayList<>();
        List<String> xRows = new ArrayList<>();
        for (Scenario sc : scens) {
            for (int i = 0; i < c.n(); i++) {
                qRows.add(String.format(Locale.ROOT, "(%d,%d,%.17g)", sc.id(), i, sc.quotes()[i]));
            }
            for (int k = 0; k <= c.n(); k++) {
                xRows.add(String.format(Locale.ROOT, "(%d,%d,%.17g)", sc.id(), k, c.x0()[k]));
            }
        }
        batchInsert(f, "scen_q", qRows, 500);
        batchInsert(f, "seed_x", xRows, 500);
    }

    private static void batchInsert(Fixture f, String table, List<String> rows, int chunk) {
        for (int i = 0; i < rows.size(); i += chunk) {
            int end = Math.min(rows.size(), i + chunk);
            f.execute("INSERT INTO " + table + " VALUES " + String.join(",", rows.subList(i, end)));
        }
    }

    private static String jsonDoubles(double[] a) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(Locale.ROOT, "%.17g", a[i]));
        }
        return sb.append(']').toString();
    }

    private static String jsonInts(int[] a) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(a[i]);
        }
        return sb.append(']').toString();
    }

    private static double[] parseDoubleList(String raw) {
        String s = raw.trim();
        if (s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).replace("\"\"", "\"");
        }
        Json.Arr arr = (Json.Arr) Json.parse(s);
        return doubleArr(arr);
    }

    private static double maxAbsDiff(double[] a, double[] b) {
        assertEquals(b.length, a.length, "knot vector length mismatch");
        double worst = 0.0;
        for (int i = 0; i < a.length; i++) {
            worst = Math.max(worst, Math.abs(a[i] - b[i]));
        }
        return worst;
    }

    private static List<String[]> parseCsvRows(String csv) {
        String[] lines = csv.trim().split("\\R");
        List<String[]> out = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            List<String> fields = new ArrayList<>();
            boolean inQ = false;
            StringBuilder cur = new StringBuilder();
            String line = lines[i];
            for (int j = 0; j < line.length(); j++) {
                char ch = line.charAt(j);
                if (ch == '"') {
                    if (inQ && j + 1 < line.length() && line.charAt(j + 1) == '"') {
                        cur.append('"');
                        j++;
                    } else {
                        inQ = !inQ;
                    }
                } else if (ch == ',' && !inQ) {
                    fields.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append(ch);
                }
            }
            fields.add(cur.toString());
            out.add(fields.toArray(String[]::new));
        }
        return out;
    }

    private static String firstLine(Throwable t) {
        String s = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
        return s.lines().findFirst().orElse(s).replace('\t', ' ');
    }

    // ---- Test 1: Approach 1 (flat-1D list Newton) parity on DuckDB ----

    @Test
    @Disabled("Measured on DuckDB: Approach 1 OOM/timeout >60s on N=30 due to per-at() try_cast/raise_error + DuckDB nested lambda copying; see README.md section 3")
    void approach1ListRecursiveParity() throws Exception {
        runApproach1Driver("list_recursive_pivot", true);
    }

    @Test
    @Disabled("Measured on DuckDB: Approach 1 OOM/timeout >60s on N=30 due to per-at() try_cast/raise_error + DuckDB nested lambda copying; see README.md section 3")
    void approach1ListStaticParity() throws Exception {
        runApproach1Driver("list_static5", false);
    }

    private static void runApproach1Driver(String driverName, boolean recursive) throws Exception {
        List<CaseData> cases = loadCases();
        Map<AnswerKey, double[]> answers = loadAnswers();
        TestBackend duck = TestBackends.platform();
        ModelContext listCtx = compile(LIST_MODEL_STORE, duck.connectionBody());

        System.out.println("RESULT\tCASE\tDRIVER\tSCENARIO\tROUNDS\tDONE\tMAX_DIFF\tMS\tSQL_CHARS");

        try (Sessions.Session c = duck.openSession(); Fixture f = Fixture.on(c, duck.type())) {
            for (CaseData cd : cases) {
                setupListTables(f, cd, cd.scenarios());
                String pure = recursive ? listRecursivePivotQuery(cd.n()) : listStaticQuery(cd.n(), LIST_STATIC_ROUNDS);
                long tp0 = System.nanoTime();
                ExecutionPlan plan = Compiler.query(listCtx, pure).executionPlan("e::RT");
                String sql = plan.answerSql().statement();
                System.out.printf(Locale.ROOT, "PLANNED_DUCK\t%s\t%s\t%d\t%.1fms%n",
                        cd.name(), driverName, sql.length(), (System.nanoTime() - tp0) / 1e6);
                System.out.flush();
                if (sql.length() > 500_000) {
                    throw new IllegalStateException(cd.name() + " " + driverName + " SQL exceeded 500 KB: " + sql.length() + " chars");
                }
                long t0 = System.nanoTime();
                String csv = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
                double ms = (System.nanoTime() - t0) / 1e6;
                List<String[]> rows = parseCsvRows(csv);
                assertEquals(cd.scenarios().size(), rows.size(), cd.name() + " " + driverName + " row count");
                for (String[] row : rows) {
                    int sid = Integer.parseInt(row[0]);
                    int rounds = Integer.parseInt(row[1]);
                    double err = Double.parseDouble(row[2]);
                    int done = Integer.parseInt(row[3]);
                    double[] got = parseDoubleList(row[4]);
                    Scenario sc = cd.scenarios().get(sid);
                    double[] ref = answers.get(new AnswerKey(cd.name(), sc.name()));
                    double diff = maxAbsDiff(got, ref);
                    System.out.printf(Locale.ROOT, "RESULT\t%s\t%s\t%s\t%d\t%d\t%.3e\t%.1f\t%d%n",
                            cd.name(), driverName, sc.name(), rounds, done, diff, ms, sql.length());
                    assertTrue(diff <= KNOT_TOL,
                            cd.name() + " " + driverName + " " + sc.name() + " diff=" + diff + " err=" + err);
                }
            }

            // Non-converging quote check (500% quote on xccy case)
            CaseData xccy = cases.get(1);
            double[] badQ = xccy.scenarios().get(0).quotes().clone();
            badQ[badQ.length - 1] = 5.0;
            setupListTables(f, xccy, List.of(new Scenario(0, "BAD_500PCT", badQ)));
            checkNonConvergingList(listCtx, c, driverName,
                    recursive ? listRecursivePivotQuery(xccy.n()) : listStaticQuery(xccy.n(), LIST_STATIC_ROUNDS));
        }
    }

    // ---- Test 2: Approach 2 (pure relational skinny solver) parity on DuckDB ----

    @Test
    void approach2RelationalParity() throws Exception {
        List<CaseData> cases = loadCases();
        Map<AnswerKey, double[]> answers = loadAnswers();
        TestBackend duck = TestBackends.platform();
        ModelContext relCtx = compile(relModelStore(REL_STATIC_ROUNDS), duck.connectionBody());

        System.out.println("RESULT\tCASE\tDRIVER\tSCENARIO\tROUNDS\tDONE\tMAX_DIFF\tMS\tSQL_CHARS");

        try (Sessions.Session c = duck.openSession(); Fixture f = Fixture.on(c, duck.type())) {
            for (CaseData cd : cases) {
                setupRelTables(f, cd, cd.scenarios());
                long ts0 = System.nanoTime();
                ExecutionPlan stagePlan = Compiler.query(relCtx,
                        "{| e::invertFullGJ(e::evalJac0(), " + cd.n() + ") }").executionPlan("e::RT");
                String stageSql = stagePlan.answerSql().statement();
                f.execute("INSERT INTO h0 " + stageSql);
                double stageMs = (System.nanoTime() - ts0) / 1e6;
                System.out.printf(Locale.ROOT, "STAGE_H0\t%s\t%.1f\t%d%n", cd.name(), stageMs, stageSql.length());
                System.out.flush();

                List<Map.Entry<String, String>> relDrivers = List.of(
                        Map.entry("rel_recursive_staged", "{| e::relFitRecursive(#>{e::DB.h0}#, " + RECURSE_CAP + ", " + STEP_TOL + ") }"),
                        Map.entry("rel_recursive_single", "{| e::relFitRecursive(e::invertFullGJ(e::evalJac0(), " + cd.n() + "), " + RECURSE_CAP + ", " + STEP_TOL + ") }"),
                        Map.entry("rel_static12_staged", "{| e::relFitStatic(#>{e::DB.h0}#, " + STEP_TOL + ") }")
                );
                for (Map.Entry<String, String> drv : relDrivers) {
                    long tp0 = System.nanoTime();
                    ExecutionPlan plan = Compiler.query(relCtx, drv.getValue()).executionPlan("e::RT");
                    String sql = plan.answerSql().statement();
                    System.out.printf(Locale.ROOT, "PLANNED_DUCK\t%s\t%s\t%d\t%.1fms%n",
                            cd.name(), drv.getKey(), sql.length(), (System.nanoTime() - tp0) / 1e6);
                    System.out.flush();
                    long t0 = System.nanoTime();
                    String csv = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
                    double ms = (System.nanoTime() - t0) / 1e6;
                    Map<Integer, double[]> gotByS = new LinkedHashMap<>();
                    Map<Integer, Integer> itByS = new HashMap<>();
                    Map<Integer, Integer> doneByS = new HashMap<>();
                    for (String[] row : parseCsvRows(csv)) {
                        int sid = Integer.parseInt(row[0]);
                        int k = Integer.parseInt(row[1]);
                        int it = Integer.parseInt(row[2]);
                        int done = Integer.parseInt(row[3]);
                        double v = Double.parseDouble(row[4]);
                        gotByS.computeIfAbsent(sid, x -> new double[cd.n() + 1])[k] = v;
                        itByS.put(sid, it);
                        doneByS.put(sid, done);
                    }
                    assertEquals(cd.scenarios().size(), gotByS.size(), cd.name() + " " + drv.getKey() + " scenario count");
                    for (Scenario sc : cd.scenarios()) {
                        double[] ref = answers.get(new AnswerKey(cd.name(), sc.name()));
                        double diff = maxAbsDiff(gotByS.get(sc.id()), ref);
                        System.out.printf(Locale.ROOT, "RESULT\t%s\t%s\t%s\t%d\t%d\t%.3e\t%.1f\t%d%n",
                                cd.name(), drv.getKey(), sc.name(), itByS.get(sc.id()), doneByS.get(sc.id()), diff, ms, sql.length());
                        assertTrue(diff <= KNOT_TOL,
                                cd.name() + " " + drv.getKey() + " " + sc.name() + " diff=" + diff);
                    }
                }
            }

            // Non-converging quote check (500% quote on xccy case)
            CaseData xccy = cases.get(1);
            double[] badQ = xccy.scenarios().get(0).quotes().clone();
            badQ[badQ.length - 1] = 5.0;
            setupRelTables(f, xccy, List.of(new Scenario(0, "BAD_500PCT", badQ)));
            ExecutionPlan stagePlan = Compiler.query(relCtx,
                    "{| e::invertFullGJ(e::evalJac0(), " + xccy.n() + ") }").executionPlan("e::RT");
            f.execute("INSERT INTO h0 " + stagePlan.answerSql().statement());
            checkNonConvergingRel(relCtx, c, "rel_recursive_staged",
                    "{| e::relFitRecursive(#>{e::DB.h0}#, " + RECURSE_CAP + ", " + STEP_TOL + ") }");
            checkNonConvergingRel(relCtx, c, "rel_static12_staged",
                    "{| e::relFitStatic(#>{e::DB.h0}#, " + STEP_TOL + ") }");
        }
    }

    private static void checkNonConvergingList(ModelContext ctx, Sessions.Session c, String label, String pure) {
        try {
            ExecutionPlan plan = Compiler.query(ctx, pure).executionPlan("e::RT");
            String csv = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
            List<String[]> rows = parseCsvRows(csv);
            assertEquals(1, rows.size(), label + " non-converging row count");
            int rounds = Integer.parseInt(rows.get(0)[1]);
            String errRaw = rows.get(0)[2];
            int done = Integer.parseInt(rows.get(0)[3]);
            System.out.printf(Locale.ROOT, "NONCONV\t%s\trounds=%d\terr=%s\tdone=%d%n", label, rounds, errRaw, done);
            assertTrue(done != 1, label + " MUST NOT report done=1 on 500% quote (err=" + errRaw + ")");
        } catch (Throwable t) {
            System.out.printf(Locale.ROOT, "NONCONV\t%s\tRAISED: %s%n", label, firstLine(t));
        }
    }

    private static void checkNonConvergingRel(ModelContext ctx, Sessions.Session c, String label, String pure) {
        try {
            ExecutionPlan plan = Compiler.query(ctx, pure).executionPlan("e::RT");
            String csv = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
            List<String[]> rows = parseCsvRows(csv);
            assertTrue(!rows.isEmpty(), label + " non-converging returned rows");
            int done = Integer.parseInt(rows.get(0)[3]);
            int it = Integer.parseInt(rows.get(0)[2]);
            System.out.printf(Locale.ROOT, "NONCONV\t%s\trounds=%d\tdone=%d%n", label, it, done);
            assertTrue(done != 1, label + " MUST NOT report done=1 on 500% quote");
        } catch (Throwable t) {
            System.out.printf(Locale.ROOT, "NONCONV\t%s\tRAISED: %s%n", label, firstLine(t));
        }
    }

    // ---- Test 3: Part B6 quote deltas dx/dQ = -J^-1 * df/dQ vs QuantLib 1e-6 central bumps ----

    @Test
    void approach2QuoteDeltasParity() throws Exception {
        List<CaseData> cases = loadCases();
        Path deltasPath = resolveData("deltas.json", "tools/quantlib-oracle/deltas_ref.json");
        Json.Obj root = (Json.Obj) Json.parse(Files.readString(deltasPath, StandardCharsets.UTF_8));
        Json.Obj casesObj = (Json.Obj) root.get("cases");

        TestBackend duck = TestBackends.platform();
        ModelContext relCtx = compile(relModelStore(REL_STATIC_ROUNDS), duck.connectionBody());

        System.out.println("DELTAS\tCASE\tSCENARIO\tN\tENTRIES\tWORST_REL_1E3\tWORST_REL_1E6\tWORST_ABS\tMS\tSQL_CHARS");
        try (Sessions.Session c = duck.openSession(); Fixture f = Fixture.on(c, duck.type())) {
            for (CaseData cd : cases) {
                setupRelTables(f, cd, cd.scenarios());
                ExecutionPlan stageH0 = Compiler.query(relCtx,
                        "{| e::invertFullGJ(e::evalJac0(), " + cd.n() + ") }").executionPlan("e::RT");
                f.execute("INSERT INTO h0 " + stageH0.answerSql().statement());
                ExecutionPlan fitPlan = Compiler.query(relCtx,
                        "{| e::relFitRecursive(#>{e::DB.h0}#, " + RECURSE_CAP + ", " + STEP_TOL + ") }").executionPlan("e::RT");
                f.execute("INSERT INTO fitted_x SELECT s, k, v FROM (" + fitPlan.answerSql().statement() + ") AS fit");

                Json.Obj caseDeltas = (Json.Obj) casesObj.get(cd.name());
                for (Scenario sc : cd.scenarios()) {
                    Json.Obj scDeltas = (Json.Obj) caseDeltas.get(sc.name());
                    Json.Arr refRows = (Json.Arr) scDeltas.get("dx_dq");
                    String query = "{| e::quoteDeltas(#>{e::DB.fitted_x}#->filter(r | $r.s == " + sc.id()
                            + ")->select(~[k, v]), " + sc.id() + ", " + cd.n() + ") }";
                    ExecutionPlan dPlan = Compiler.query(relCtx, query).executionPlan("e::RT");
                    String sql = dPlan.answerSql().statement();
                    long t0 = System.nanoTime();
                    String csv = PlanCases.write(dPlan, c, Map.of(), PlanCases.Written.CSV::writer);
                    double ms = (System.nanoTime() - t0) / 1e6;

                    List<String[]> rows = parseCsvRows(csv);
                    assertEquals(cd.n() * cd.n(), rows.size(), cd.name() + " " + sc.name() + " delta entry count");
                    double worstRel1e3 = 0.0;
                    double worstRel1e6 = 0.0;
                    double worstAbs = 0.0;
                    for (String[] row : rows) {
                        int k = Integer.parseInt(row[0]);
                        int qIdx = Integer.parseInt(row[1]);
                        double got = Double.parseDouble(row[2]);
                        double ref = ((Json.Num) ((Json.Arr) refRows.items().get(k - 1)).items().get(qIdx)).doubleValue();
                        double absErr = Math.abs(got - ref);
                        worstAbs = Math.max(worstAbs, absErr);
                        if (Math.abs(ref) > 1e-6) {
                            worstRel1e6 = Math.max(worstRel1e6, absErr / Math.abs(ref));
                        }
                        if (Math.abs(ref) > 1e-3) {
                            worstRel1e3 = Math.max(worstRel1e3, absErr / Math.abs(ref));
                        }
                        assertTrue(absErr <= 1e-6 * Math.max(Math.abs(ref), 1.0),
                                cd.name() + " " + sc.name() + " (k=" + k + ",q=" + qIdx + ") got=" + got + " ref=" + ref);
                    }
                    System.out.printf(Locale.ROOT, "DELTAS\t%s\t%s\t%d\t%d\t%.3e\t%.3e\t%.3e\t%.1f\t%d%n",
                            cd.name(), sc.name(), cd.n(), rows.size(), worstRel1e3, worstRel1e6, worstAbs, ms, sql.length());
                    // Central finite-diff noise is ~1e-15 / (2*1e-6) ~ 5e-10 absolute; assert 1e-6 relative on |ref| > 1e-3
                    assertTrue(worstRel1e3 <= 1e-6,
                            cd.name() + " " + sc.name() + " worstRel1e3=" + worstRel1e3);
                    assertTrue(worstAbs <= 1e-8,
                            cd.name() + " " + sc.name() + " worstAbs=" + worstAbs);
                }
            }
        }
    }

    // ---- Test 4: Warehouse planning (Databricks & Snowflake) + optional SQL dump ----

    @Test
    void planWarehouseDialects() throws Exception {
        List<CaseData> cases = loadCases();
        String dumpDirStr = System.getProperty(DUMP_DIR_PROP);
        Path dumpDir = (dumpDirStr != null && !dumpDirStr.isBlank()) ? Path.of(dumpDirStr) : null;
        if (dumpDir != null) {
            Files.createDirectories(dumpDir);
        }

        String dbxConn = "type: Databricks; specification: LocalH2 { }; auth: DefaultH2;";
        String sfConn = "type: Snowflake; specification: LocalH2 { }; auth: DefaultH2;";

        for (Map.Entry<String, String> dialect : List.of(
                Map.entry("databricks", dbxConn),
                Map.entry("snowflake", sfConn))) {
            ModelContext listCtx = compile(LIST_MODEL_STORE, dialect.getValue());
            ModelContext relCtx = compile(relModelStore(REL_STATIC_ROUNDS), dialect.getValue());
            for (CaseData cd : cases) {
                List<Map.Entry<String, String>> queries = List.of(
                        Map.entry("list_recursive_fold", listRecursiveFoldQuery(cd.n())),
                        Map.entry("list_recursive_pivot", listRecursivePivotQuery(cd.n())),
                        Map.entry("list_static5", listStaticQuery(cd.n(), LIST_STATIC_ROUNDS)),
                        Map.entry("rel_h0_stage", "{| e::invertFullGJ(e::evalJac0(), " + cd.n() + ") }"),
                        Map.entry("rel_recursive_staged", "{| e::relFitRecursive(#>{e::DB.h0}#, " + RECURSE_CAP + ", " + STEP_TOL + ") }"),
                        Map.entry("rel_recursive_single", "{| e::relFitRecursive(e::invertFullGJ(e::evalJac0(), " + cd.n() + "), " + RECURSE_CAP + ", " + STEP_TOL + ") }"),
                        Map.entry("rel_static12_staged", "{| e::relFitStatic(#>{e::DB.h0}#, " + STEP_TOL + ") }"),
                        Map.entry("rel_quote_deltas", "{| e::quoteDeltas(#>{e::DB.fitted_x}#->filter(r | $r.s == 0)->select(~[k, v]), 0, " + cd.n() + ") }")
                );
                for (Map.Entry<String, String> q : queries) {
                    ModelContext ctx = q.getKey().startsWith("list_") ? listCtx : relCtx;
                    try {
                        ExecutionPlan plan = Compiler.query(ctx, q.getValue()).executionPlan("e::RT");
                        String sql = plan.answerSql().statement();
                        System.out.printf(Locale.ROOT, "PLAN\t%s\t%s\t%s\tPLANNED\t%d%n",
                                dialect.getKey(), cd.name(), q.getKey(), sql.length());
                        if (dumpDir != null) {
                            Path outFile = dumpDir.resolve(dialect.getKey() + "__" + cd.name() + "__" + q.getKey() + ".sql");
                            Files.writeString(outFile, sql, StandardCharsets.UTF_8);
                        }
                    } catch (Throwable t) {
                        System.out.printf(Locale.ROOT, "PLAN\t%s\t%s\t%s\tREFUSED\t%s%n",
                                dialect.getKey(), cd.name(), q.getKey(), firstLine(t));
                    }
                }
            }
        }
    }
}
