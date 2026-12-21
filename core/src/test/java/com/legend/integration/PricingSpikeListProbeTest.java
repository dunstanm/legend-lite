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

import java.util.List;
import java.util.Locale;
import java.util.Map;

/** SPIKE (2026-12-21, multicurve build plan B1, not for main): probes what legend-lite plans and runs for
 *  row-wise list, struct, fold, and matrix operations on DuckDB (executed and checked), Databricks (planned),
 *  and Snowflake (planned), both standalone, inside {@code meta::legend::lite::recurse}, and as a 2-step
 *  non-recursive chain. Reports every refusal verbatim; asserts expected values on DuckDB probes that run. */
class PricingSpikeListProbeTest {

    private static final String MODEL_BODY = """
            Class e::Term
            {
              i: Integer[1];
              c0: Float[1];
              w0: Float[1];
              w1: Float[1];
            }
            ###Relational
            Database e::DB
            (
              Table vecs ( "id" INTEGER NOT NULL, "xs" SEMISTRUCTURED, "ys" SEMISTRUCTURED )
              Table terms_json ( "tid" INTEGER NOT NULL, "tm" SEMISTRUCTURED )
              Table mat2 ( "id" INTEGER NOT NULL, "m" SEMISTRUCTURED )
              Table j3 ( "i" INTEGER NOT NULL, "j" INTEGER NOT NULL, "v" DOUBLE NOT NULL )
            )
            ###Connection
            RelationalDatabaseConnection e::Conn
            {
              store: e::DB;
              %s
            }
            ###Runtime
            Runtime e::RT { mappings: [ ]; connections: [ e::DB: [ c: e::Conn ] ]; }
            """;

    private record Probe(String id, String desc, String pure, String expectedCsv) {}

    private static List<Probe> probes() {
        String xs = "$r.xs->toMany(@Float)";
        String ys = "$r.ys->toMany(@Float)";
        String mat = "$r.m->toMany(@Variant)->map(rw | $rw->toMany(@Float))";
        String gjStep = "range(0, 2)->fold({p, m | "
                + "let piv = $m->at($p)->at($p); "
                + "let prow = $m->at($p); "
                + "range(0, 2)->map(rr | "
                + "if($rr == $p, "
                + "|$prow->map(v | $v / $piv), "
                + "|let factor = $m->at($rr)->at($p) / $piv; "
                + "range(0, 3)->map(cc | $m->at($rr)->at($cc) - ($factor * $prow->at($cc)))))}, $m0)";
        String gjStepNoLet = "range(0, 2)->fold({p, m | "
                + "range(0, 2)->map(rr | "
                + "if($rr == $p, "
                + "|$m->at($p)->map(v | $v / $m->at($p)->at($p)), "
                + "|range(0, 3)->map(cc | $m->at($rr)->at($cc) - (($m->at($rr)->at($p) / $m->at($p)->at($p)) * $m->at($p)->at($cc)))))}, $m0)";
        String evalTermsJson = "$r.tm->toMany(@Variant)->map(t | "
                + "($t->get('c0')->to(@Float)->toOne()) * exp("
                + "($t->get('w0')->to(@Float)->toOne() * $x->at(0)) + "
                + "($t->get('w1')->to(@Float)->toOne() * $x->at(1))))"
                + "->fold({e, a | $a + $e}, 0.0)";
        String evalTermsClass = "[^e::Term(i=0, c0=1.0, w0=0.5, w1=0.5), ^e::Term(i=1, c0=2.0, w0=1.0, w1=0.0)]"
                + "->map(t | $t.c0 * exp(($t.w0 * $x->at(0)) + ($t.w1 * $x->at(1))))"
                + "->fold({e, a | $a + $e}, 0.0)";

        return List.of(
                // Standalone list / struct / fold probes
                new Probe("B1_01_map_col", "map over Float list column",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | " + xs + "->map(v | $v * 2.0)->fold({e, a | $a + $e}, 0.0)]) }",
                        "1,12.0"),
                new Probe("B1_02_filter_col", "filter over Float list column",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | " + xs + "->filter(v | $v > 1.5)->fold({e, a | $a + $e}, 0.0)]) }",
                        "1,5.0"),
                new Probe("B1_03_fold_col_scalar", "fold over Float list column (scalar acc)",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | " + xs + "->fold({e, a | $a + $e}, 0.0)]) }",
                        "1,6.0"),
                new Probe("B1_04_zip_lists", "zip of two Float lists",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | " + xs + "->zip(" + ys + ")->map(p | $p.first * $p.second)->fold({e, a | $a + $e}, 0.0)]) }",
                        "1,32.0"),
                new Probe("B1_05_range_at_dot", "range + at dot product (zip workaround)",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | range(0, 3)->map(k | " + xs + "->at($k) * " + ys + "->at($k))->fold({e, a | $a + $e}, 0.0)]) }",
                        "1,32.0"),
                new Probe("B1_06_range_at_sum", "range(0, 3) + at(k)",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | range(0, 3)->map(k | " + xs + "->at($k))->fold({e, a | $a + $e}, 0.0)]) }",
                        "1,6.0"),
                new Probe("B1_07_at_index_zero_vs_one", "literal list->at(1) indexing check",
                        "{| [10.0, 20.0, 30.0]->at(1) }",
                        "20.0"),
                new Probe("B1_08_struct_list_class", "list of Pure class instances mapped and folded",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | let x = " + xs + "; " + evalTermsClass + ";]) }",
                        "1," + (Math.exp(0.5 * 1.0 + 0.5 * 2.0) + 2.0 * Math.exp(1.0))),
                new Probe("B1_09_struct_list_json_table", "list of JSON structs from static table mapped and folded",
                        "{| #>{e::DB.vecs}#->join(#>{e::DB.terms_json}#, JoinKind.INNER, {a, b | true})"
                                + "->project(~[id: r | $r.id, s: r | let x = " + xs + "; " + evalTermsJson + ";]) }",
                        "1," + (Math.exp(0.5 * 1.0 + 0.5 * 2.0) + 2.0 * Math.exp(1.0))),
                new Probe("B1_10_matrix_list_fold_let", "2x2 Gauss-Jordan fold over list-of-lists (with lets)",
                        "{| #>{e::DB.mat2}#->project(~[id: r | $r.id, "
                                + "sol: r | let m0 = " + mat + "; let mf = "
                                + "range(0, 2)->fold({p, m | let piv = $m->at($p)->at($p); let prow = $m->at($p); "
                                + "range(0, 2)->map(rr | if($rr == $p, |$prow->map(v | $v / $piv), "
                                + "|let factor = $m->at($rr)->at($p) / $piv; "
                                + "range(0, 3)->map(cc | $m->at($rr)->at($cc) - ($factor * $prow->at($cc)));));}, $m0); "
                                + "$mf->at(0)->at(2) + (10.0 * $mf->at(1)->at(2));]) }",
                        "1,12.0"),
                new Probe("B1_11_matrix_list_fold_nolet", "2x2 Gauss-Jordan fold over list-of-lists (no lets, captured outer)",
                        "{| #>{e::DB.mat2}#->project(~[id: r | $r.id, "
                                + "sol: r | let m0 = " + mat + "; let mf = " + gjStepNoLet + "; $mf->at(0)->at(2) + (10.0 * $mf->at(1)->at(2));]) }",
                        "1,12.0"),
                new Probe("B1_12_matrix_lit_fold", "2x2 Gauss-Jordan fold over literal [[Float]]",
                        "{| let m0 = [[2.0, 1.0, 5.0], [1.0, 3.0, 5.0]]; let mf = " + gjStepNoLet + "; $mf->at(0)->at(2) + (10.0 * $mf->at(1)->at(2)); }",
                        "12.0"),
                // Inside recurse (2 rounds)
                new Probe("B1_13_recurse_map_filter_fold", "recurse updating Float list with map/filter/fold",
                        "{| let s0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, it: r | 0, x: r | " + xs + "]);"
                                + " let w = meta::legend::lite::recurse($s0, st | $st->filter(r | $r.it < 2)"
                                + "->project(~[id: r | $r.id, it: r | $r.it + 1, x: r | $r.x->map(v | $v + 1.0)]));"
                                + " $w->filter(r | $r.it == 2)->project(~[id: r | $r.id, s: r | $r.x->filter(v | $v > 3.5)->fold({e, a | $a + $e}, 0.0)]); }",
                        "1,9.0"),
                new Probe("B1_14_recurse_range_at", "recurse with range + at + fold",
                        "{| let s0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, it: r | 0, x: r | " + xs + ", y: r | " + ys + "]);"
                                + " let w = meta::legend::lite::recurse($s0, st | $st->filter(r | $r.it < 2)"
                                + "->project(~[id: r | $r.id, it: r | $r.it + 1, x: r | range(0, 3)->map(k | $r.x->at($k) + $r.y->at($k)), y: r | $r.y]));"
                                + " $w->filter(r | $r.it == 2)->project(~[id: r | $r.id, s: r | $r.x->fold({e, a | $a + $e}, 0.0)]); }",
                        "1,30.0"),
                new Probe("B1_15_recurse_struct_terms", "recurse evaluating JSON struct terms",
                        "{| let s0 = #>{e::DB.vecs}#->join(#>{e::DB.terms_json}#, JoinKind.INNER, {a, b | true})"
                                + "->project(~[id: r | $r.id, it: r | 0, s: r | 0.0, x: r | " + xs + ", tm: r | $r.tm]);"
                                + " let w = meta::legend::lite::recurse($s0, st | $st->filter(r | $r.it < 2)"
                                + "->project(~[id: r | $r.id, it: r | $r.it + 1, s: r | let x = $r.x; " + evalTermsJson + ";, x: r | $r.x, tm: r | $r.tm]));"
                                + " $w->filter(r | $r.it == 2)->select(~[id, s]); }",
                        "1," + (Math.exp(0.5 * 1.0 + 0.5 * 2.0) + 2.0 * Math.exp(1.0))),
                new Probe("B1_16_recurse_matrix_gj", "recurse running 2x2 Gauss-Jordan fold",
                        "{| let s0 = #>{e::DB.mat2}#->project(~[id: r | $r.id, it: r | 0, m: r | " + mat + "]);"
                                + " let w = meta::legend::lite::recurse($s0, st | $st->filter(r | $r.it < 2)"
                                + "->project(~[id: r | $r.id, it: r | $r.it + 1, m: r | let m0 = $r.m; " + gjStepNoLet + ";]));"
                                + " $w->filter(r | $r.it == 2)->project(~[id: r | $r.id, sol: r | $r.m->at(0)->at(2) + (10.0 * $r.m->at(1)->at(2))]); }",
                        "1,12.0"),
                // Non-recursive 2-step static chains (no recurse)
                new Probe("B1_17_static2_map_fold", "static 2-step list map/filter/fold (no recurse)",
                        "{| let r0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, x: r | " + xs + "]);"
                                + " let r1 = $r0->project(~[id: r | $r.id, x: r | $r.x->map(v | $v + 1.0)]);"
                                + " let r2 = $r1->project(~[id: r | $r.id, x: r | $r.x->map(v | $v + 1.0)]);"
                                + " $r2->project(~[id: r | $r.id, s: r | $r.x->filter(v | $v > 3.5)->fold({e, a | $a + $e}, 0.0)]); }",
                        "1,9.0"),
                new Probe("B1_18_static2_struct_terms", "static 2-step JSON struct term evaluation (no recurse)",
                        "{| let r0 = #>{e::DB.vecs}#->join(#>{e::DB.terms_json}#, JoinKind.INNER, {a, b | true})"
                                + "->project(~[id: r | $r.id, x: r | " + xs + ", tm: r | $r.tm]);"
                                + " let r1 = $r0->project(~[id: r | $r.id, s1: r | let x = $r.x; " + evalTermsJson + ";, x: r | $r.x, tm: r | $r.tm]);"
                                + " $r1->project(~[id: r | $r.id, s2: r | let x = $r.x; " + evalTermsJson + ";]); }",
                        "1," + (Math.exp(0.5 * 1.0 + 0.5 * 2.0) + 2.0 * Math.exp(1.0))),
                new Probe("B1_19_static2_matrix_gj", "static 2-step 2x2 Gauss-Jordan fold (no recurse)",
                        "{| let r0 = #>{e::DB.mat2}#->project(~[id: r | $r.id, m: r | " + mat + "]);"
                                + " let r1 = $r0->project(~[id: r | $r.id, m: r | let m0 = $r.m; " + gjStepNoLet + ";]);"
                                + " let r2 = $r1->project(~[id: r | $r.id, m: r | let m0 = $r.m; " + gjStepNoLet + ";]);"
                                + " $r2->project(~[id: r | $r.id, sol: r | $r.m->at(0)->at(2) + (10.0 * $r.m->at(1)->at(2))]); }",
                        "1,12.0"),
                // Extra probes: literal Float fold & plus() vs fold() on Snowflake
                new Probe("B1_20_fold_lit_float", "fold over literal Float list",
                        "{| [1.0, 2.0, 3.0]->fold({e, a | $a + $e}, 0.0) }",
                        "6.0"),
                new Probe("B1_21_list_plus_col", "sum (plus()) over Float list column (fold alternative)",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | " + xs + "->plus()]) }",
                        "1,6.0"),
                // Workaround probes: flat 1D matrix, plus() instead of fold(), max(), distinct() for stamp check
                new Probe("B1_22_max_list_col", "max() over Float list column (for err = max |dx|)",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | " + xs + "->map(v | abs($v))->max()]) }",
                        "1,3.0"),
                new Probe("B1_23_range_at_plus_dot", "range + at dot product with plus() (no fold)",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, s: r | range(0, 3)->map(k | " + xs + "->at($k) * " + ys + "->at($k))->plus()]) }",
                        "1,32.0"),
                new Probe("B1_24_struct_list_json_plus", "JSON struct terms mapped and summed with plus() (no fold)",
                        "{| #>{e::DB.vecs}#->join(#>{e::DB.terms_json}#, JoinKind.INNER, {a, b | true})"
                                + "->project(~[id: r | $r.id, s: r | let x = " + xs + "; "
                                + "$r.tm->toMany(@Variant)->map(t | ($t->get('c0')->to(@Float)->toOne()) * exp("
                                + "($t->get('w0')->to(@Float)->toOne() * $x->at(0)) + "
                                + "($t->get('w1')->to(@Float)->toOne() * $x->at(1))))->plus();]) }",
                        "1," + (Math.exp(0.5 * 1.0 + 0.5 * 2.0) + 2.0 * Math.exp(1.0))),
                new Probe("B1_25_flat_matrix_fold_2x2", "2x2 Gauss-Jordan fold over FLAT 1D Float list",
                        "{| let m0 = [2.0, 1.0, 5.0, 1.0, 3.0, 5.0];"
                                + " let mf = range(0, 2)->fold({p, m | "
                                + "range(0, 6)->map(idx | "
                                + "let rr = floor($idx / 3); let cc = $idx - ($rr * 3); "
                                + "if($rr == $p, |$m->at($idx) / $m->at(($p * 3) + $p), "
                                + "|$m->at($idx) - (($m->at(($rr * 3) + $p) / $m->at(($p * 3) + $p)) * $m->at(($p * 3) + $cc)));)}, $m0);"
                                + " $mf->at(2) + (10.0 * $mf->at(5)); }",
                        "12.0"),
                new Probe("B1_26_flat_matrix_col_fold", "2x2 Gauss-Jordan fold over FLAT 1D Float list column",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, sol: r | let m0 = [2.0, 1.0, 5.0, 1.0, 3.0, 5.0];"
                                + " let mf = range(0, 2)->fold({p, m | "
                                + "range(0, 6)->map(idx | "
                                + "let rr = floor($idx / 3); let cc = $idx - ($rr * 3); "
                                + "if($rr == $p, |$m->at($idx) / $m->at(($p * 3) + $p), "
                                + "|$m->at($idx) - (($m->at(($rr * 3) + $p) / $m->at(($p * 3) + $p)) * $m->at(($p * 3) + $cc)));)}, $m0);"
                                + " $mf->at(2) + (10.0 * $mf->at(5));]) }",
                        "1,12.0"),
                new Probe("B1_27_recurse_flat_list_plus", "recurse with SEMISTRUCTURED list + toMany + plus()",
                        "{| let s0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, it: r | 0, x: r | " + xs + "]);"
                                + " let w = meta::legend::lite::recurse($s0, st | $st->filter(r | $r.it < 2)"
                                + "->project(~[id: r | $r.id, it: r | $r.it + 1, x: r | $r.x->map(v | $v + 1.0)]));"
                                + " $w->filter(r | $r.it == 2)->project(~[id: r | $r.id, s: r | $r.x->plus()]); }",
                        "1,12.0"),
                new Probe("B1_28_static2_list_distinct", "static 2-step list map + plus() with distinct() barrier",
                        "{| let r0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, x: r | " + xs + "])->distinct();"
                                + " let r1 = $r0->project(~[id: r | $r.id, x: r | $r.x->map(v | $v + 1.0)])->distinct();"
                                + " $r1->project(~[id: r | $r.id, s: r | $r.x->map(v | $v + 1.0)->plus()]); }",
                        "1,12.0"),
                new Probe("B1_29_static2_flat_matrix_gj", "static 2-step FLAT 1D 2x2 Gauss-Jordan (unrolled pivot, no fold)",
                        "{| let m0 = [2.0, 1.0, 5.0, 1.0, 3.0, 5.0];"
                                + " let m1 = range(0, 6)->map(idx | let rr = floor($idx / 3); let cc = $idx - ($rr * 3); "
                                + "if($rr == 0, |$m0->at($idx) / $m0->at(0), |$m0->at($idx) - (($m0->at($rr * 3) / $m0->at(0)) * $m0->at($cc))););"
                                + " let m2 = range(0, 6)->map(idx | let rr = floor($idx / 3); let cc = $idx - ($rr * 3); "
                                + "if($rr == 1, |$m1->at($idx) / $m1->at(4), |$m1->at($idx) - (($m1->at(($rr * 3) + 1) / $m1->at(4)) * $m1->at(3 + $cc))););"
                                + " $m2->at(2) + (10.0 * $m2->at(5)); }",
                        "12.0"),
                new Probe("B1_30_flat_matrix_fold_int", "2x2 Gauss-Jordan fold over FLAT 1D Float list (if-row, no div)",
                        "{| let m0 = [2.0, 1.0, 5.0, 1.0, 3.0, 5.0];"
                                + " let mf = range(0, 2)->fold({p, m | "
                                + "range(0, 6)->map(idx | "
                                + "let rr = if($idx < 3, |0, |1); let cc = $idx - ($rr * 3); "
                                + "if($rr == $p, |$m->at($idx) / $m->at(($p * 3) + $p), "
                                + "|$m->at($idx) - (($m->at(($rr * 3) + $p) / $m->at(($p * 3) + $p)) * $m->at(($p * 3) + $cc)));)}, $m0);"
                                + " $mf->at(2) + (10.0 * $mf->at(5)); }",
                        "12.0"),
                new Probe("B1_31_static2_flat_matrix_int", "static 2-step FLAT 1D 2x2 Gauss-Jordan (if-row, no fold)",
                        "{| let m0 = [2.0, 1.0, 5.0, 1.0, 3.0, 5.0];"
                                + " let m1 = range(0, 6)->map(idx | let rr = if($idx < 3, |0, |1); let cc = $idx - ($rr * 3); "
                                + "if($rr == 0, |$m0->at($idx) / $m0->at(0), |$m0->at($idx) - (($m0->at($rr * 3) / $m0->at(0)) * $m0->at($cc))););"
                                + " let m2 = range(0, 6)->map(idx | let rr = if($idx < 3, |0, |1); let cc = $idx - ($rr * 3); "
                                + "if($rr == 1, |$m1->at($idx) / $m1->at(4), |$m1->at($idx) - (($m1->at(($rr * 3) + 1) / $m1->at(4)) * $m1->at(3 + $cc))););"
                                + " $m2->at(2) + (10.0 * $m2->at(5)); }",
                        "12.0"),
                // Step 1 sub-probes (2026-12-21): lock down Approach 1 (flat-1D list) and Approach 2 (relational) carriers
                new Probe("B1_32_static2_toVariant", "static 2-step list carried via toVariant (no distinct)",
                        "{| let r0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, x: r | " + xs + "->toVariant()]);"
                                + " let r1 = $r0->project(~[id: r | $r.id, x: r | $r.x->toMany(@Float)->map(v | $v + 1.0)->toVariant()]);"
                                + " let r2 = $r1->project(~[id: r | $r.id, x: r | $r.x->toMany(@Float)->map(v | $v + 1.0)->toVariant()]);"
                                + " $r2->project(~[id: r | $r.id, s: r | $r.x->toMany(@Float)->plus()]); }",
                        "1,12.0"),
                new Probe("B1_33_recurse_toVariant_gj", "recurse carrying flat 1D matrix as Variant (1 GJ pivot/step, no fold)",
                        "{| let s0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, it: r | 0, m: r | [2.0, 1.0, 5.0, 1.0, 3.0, 5.0]->toVariant()]);"
                                + " let w = meta::legend::lite::recurse($s0, st | $st->filter(r | $r.it < 2)"
                                + "->project(~[id: r | $r.id, it: r | $r.it + 1, "
                                + "m: r | let p = $r.it; let m = $r.m->toMany(@Float); "
                                + "range(0, 6)->map(idx | let rr = floor($idx / 3); let cc = $idx - ($rr * 3); "
                                + "if($rr == $p, |$m->at($idx) / $m->at(($p * 3) + $p), "
                                + "|$m->at($idx) - (($m->at(($rr * 3) + $p) / $m->at(($p * 3) + $p)) * $m->at(($p * 3) + $cc)));)->toVariant();]));"
                                + " $w->filter(r | $r.it == 2)->project(~[id: r | $r.id, sol: r | let mf = $r.m->toMany(@Float); $mf->at(2) + (10.0 * $mf->at(5));]); }",
                        "1,12.0"),
                new Probe("B1_34_static5_single_fold", "range(0, 5)->fold running 2x2 flat-1D GJ inside one project",
                        "{| #>{e::DB.vecs}#->project(~[id: r | $r.id, sol: r | "
                                + "let m0 = [2.0, 1.0, 5.0, 1.0, 3.0, 5.0];"
                                + " let mf = range(0, 5)->fold({rd, prev | "
                                + "let d = $prev->at(0) * 0.0; "
                                + "range(0, 2)->fold({p, m | "
                                + "range(0, 6)->map(idx | let rr = floor($idx / 3); let cc = $idx - ($rr * 3); "
                                + "if($rr == $p, |$m->at($idx) / $m->at(($p * 3) + $p), "
                                + "|$m->at($idx) - (($m->at(($rr * 3) + $p) / $m->at(($p * 3) + $p)) * $m->at(($p * 3) + $cc)));)}, "
                                + "[2.0, 1.0, 5.0, 1.0, 3.0, 5.0]->map(v | $v + $d));}, $m0);"
                                + " $mf->at(2) + (10.0 * $mf->at(5));]) }",
                        "1,12.0"),
                new Probe("B1_38_recurse_toVariant_full_gj", "recurse carrying flat 1D matrix as Variant (full 2x2 GJ fold/step)",
                        "{| let s0 = #>{e::DB.vecs}#->project(~[id: r | $r.id, it: r | 0, m: r | [2.0, 1.0, 5.0, 1.0, 3.0, 5.0]->toVariant()]);"
                                + " let w = meta::legend::lite::recurse($s0, st | $st->filter(r | $r.it < 2)"
                                + "->project(~[id: r | $r.id, it: r | $r.it + 1, "
                                + "m: r | let m0 = $r.m->toMany(@Float); "
                                + "range(0, 2)->fold({p, m | "
                                + "range(0, 6)->map(idx | let rr = floor($idx / 3); let cc = $idx - ($rr * 3); "
                                + "if($rr == $p, |$m->at($idx) / $m->at(($p * 3) + $p), "
                                + "|$m->at($idx) - (($m->at(($rr * 3) + $p) / $m->at(($p * 3) + $p)) * $m->at(($p * 3) + $cc)));)}, $m0)->toVariant();]));"
                                + " $w->filter(r | $r.it == 2)->project(~[id: r | $r.id, sol: r | let mf = $r.m->toMany(@Float); $mf->at(2) + (10.0 * $mf->at(5));]); }",
                        "1,12.0"),
                new Probe("B1_35a_stage_barrier_nodist", "2-stage project reading toVariant list twice (no distinct)",
                        "{| let s1 = #>{e::DB.vecs}#->project(~[id: r | $r.id, ev: r | " + xs + "->map(v | $v * 2.0)->toVariant()]);"
                                + " $s1->project(~[id: r | $r.id, s: r | let e = $r.ev->toMany(@Float); "
                                + "range(0, 3)->map(k | $e->at($k) + $e->at($k))->plus();]); }",
                        "1,24.0"),
                new Probe("B1_35b_stage_barrier_dist", "2-stage project reading toVariant list twice (with distinct)",
                        "{| let s1 = #>{e::DB.vecs}#->project(~[id: r | $r.id, ev: r | " + xs + "->map(v | $v * 2.0)->toVariant()])->distinct();"
                                + " $s1->project(~[id: r | $r.id, s: r | let e = $r.ev->toMany(@Float); "
                                + "range(0, 3)->map(k | $e->at($k) + $e->at($k))->plus();]); }",
                        "1,24.0"),
                new Probe("B1_36_rel_static_gj_3x3", "3x3 relational static Gauss-Jordan (3 chained CTEs, no recurse/lists/fold)",
                        "{| let g = #>{e::DB.j3}#->project(~[k: r | 0, i: r | $r.i, j: r | $r.j, v: r | $r.v]);"
                                + " let s1 = $g->extend(over(~[k, i]), ~pik:{p,w,r|if($r.j == 0, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~[k, j]), ~pkj:{p,w,r|if($r.i == 0, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~k), ~pkk:{p,w,r|if(($r.i == 0) && ($r.j == 0), |$r.v, |0.0)}:y|$y->plus())"
                                + "->project(~[k: r | $r.k, i: r | $r.i, j: r | $r.j, v: r | if($r.i == 0, |$r.pkj->toOne() / $r.pkk->toOne(), |$r.v - (($r.pik->toOne() / $r.pkk->toOne()) * $r.pkj->toOne()))]);"
                                + " let s2 = $s1->extend(over(~[k, i]), ~pik:{p,w,r|if($r.j == 1, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~[k, j]), ~pkj:{p,w,r|if($r.i == 1, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~k), ~pkk:{p,w,r|if(($r.i == 1) && ($r.j == 1), |$r.v, |0.0)}:y|$y->plus())"
                                + "->project(~[k: r | $r.k, i: r | $r.i, j: r | $r.j, v: r | if($r.i == 1, |$r.pkj->toOne() / $r.pkk->toOne(), |$r.v - (($r.pik->toOne() / $r.pkk->toOne()) * $r.pkj->toOne()))]);"
                                + " let s3 = $s2->extend(over(~[k, i]), ~pik:{p,w,r|if($r.j == 2, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~[k, j]), ~pkj:{p,w,r|if($r.i == 2, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~k), ~pkk:{p,w,r|if(($r.i == 2) && ($r.j == 2), |$r.v, |0.0)}:y|$y->plus())"
                                + "->project(~[k: r | $r.k, i: r | $r.i, j: r | $r.j, v: r | if($r.i == 2, |$r.pkj->toOne() / $r.pkk->toOne(), |$r.v - (($r.pik->toOne() / $r.pkk->toOne()) * $r.pkj->toOne()))]);"
                                + " $s3->filter(r | $r.j == 3)->groupBy(~k, ~sol: r | if($r.i == 0, |$r.v, |if($r.i == 1, |10.0 * $r.v, |100.0 * $r.v)): y | $y->plus())->select(~sol); }",
                        "321.0"),
                new Probe("B1_37_rel_recurse_gj_3x3", "3x3 relational recurse Gauss-Jordan (no lists/fold)",
                        "{| let base = #>{e::DB.j3}#->project(~[k: r | 0, i: r | $r.i, j: r | $r.j, v: r | $r.v]);"
                                + " let gj = meta::legend::lite::recurse($base, st | $st->filter(r | $r.k < 3)"
                                + "->extend(over(~[k, i]), ~pik:{p,w,r|if($r.j == $r.k, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~[k, j]), ~pkj:{p,w,r|if($r.i == $r.k, |$r.v, |0.0)}:y|$y->plus())"
                                + "->extend(over(~k), ~pkk:{p,w,r|if(($r.i == $r.k) && ($r.j == $r.k), |$r.v, |0.0)}:y|$y->plus())"
                                + "->project(~[k: r | $r.k + 1, i: r | $r.i, j: r | $r.j, v: r | if($r.i == $r.k, |$r.pkj->toOne() / $r.pkk->toOne(), |$r.v - (($r.pik->toOne() / $r.pkk->toOne()) * $r.pkj->toOne()))]));"
                                + " $gj->filter(r | ($r.k == 3) && ($r.j == 3))->groupBy(~[], ~sol: r | if($r.i == 0, |$r.v, |if($r.i == 1, |10.0 * $r.v, |100.0 * $r.v)): y | $y->plus()); }",
                        "321.0")
        );
    }

    private static String firstLine(Throwable t) {
        String s = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
        return s.lines().findFirst().orElse(s).replace('\t', ' ');
    }

    @Test
    void probeAllDialects() throws Exception {
        TestBackend duck = TestBackends.platform();
        ModelContext duckCtx = Compiler.compileModel(MODEL_BODY.formatted(duck.connectionBody()));
        ModelContext dbxCtx = Compiler.compileModel(MODEL_BODY.formatted(
                "type: Databricks; specification: LocalH2 { }; auth: DefaultH2;"));
        ModelContext sfCtx = Compiler.compileModel(MODEL_BODY.formatted(
                "type: Snowflake; specification: LocalH2 { }; auth: DefaultH2;"));

        try (Sessions.Session c = duck.openSession(); Fixture f = Fixture.on(c, duck.type())) {
            f.execute("DROP TABLE IF EXISTS vecs");
            f.execute("DROP TABLE IF EXISTS terms_json");
            f.execute("DROP TABLE IF EXISTS mat2");
            f.execute("DROP TABLE IF EXISTS j3");
            f.execute("CREATE TABLE vecs (\"id\" INTEGER NOT NULL, \"xs\" VARCHAR, \"ys\" VARCHAR)");
            f.execute("INSERT INTO vecs VALUES (1, '[1.0, 2.0, 3.0]', '[4.0, 5.0, 6.0]')");
            f.execute("CREATE TABLE terms_json (\"tid\" INTEGER NOT NULL, \"tm\" VARCHAR)");
            f.execute("INSERT INTO terms_json VALUES (1, '[{\"i\":0,\"c0\":1.0,\"w0\":0.5,\"w1\":0.5},{\"i\":1,\"c0\":2.0,\"w0\":1.0,\"w1\":0.0}]')");
            f.execute("CREATE TABLE mat2 (\"id\" INTEGER NOT NULL, \"m\" VARCHAR)");
            f.execute("INSERT INTO mat2 VALUES (1, '[[2.0, 1.0, 5.0], [1.0, 3.0, 5.0]]')");
            // 3x3 system with exact solution x=1, y=2, z=3 -> 1 + 20 + 300 = 321:
            //   2x +  y +  z =  7
            //    x + 3y +  z = 10
            //    x +  y + 4z = 15
            f.execute("CREATE TABLE j3 (\"i\" INTEGER NOT NULL, \"j\" INTEGER NOT NULL, \"v\" DOUBLE PRECISION NOT NULL)");
            f.execute("INSERT INTO j3 VALUES "
                    + "(0,0,2.0),(0,1,1.0),(0,2,1.0),(0,3,7.0),"
                    + "(1,0,1.0),(1,1,3.0),(1,2,1.0),(1,3,10.0),"
                    + "(2,0,1.0),(2,1,1.0),(2,2,4.0),(2,3,15.0)");

            System.out.println("PROBE\tDUCKDB\tDATABRICKS\tSNOWFLAKE\tDESC");
            for (Probe p : probes()) {
                String dRes = runDuck(duckCtx, c, p);
                String dbxRes = planOnly(dbxCtx, p.pure());
                String sfRes = planOnly(sfCtx, p.pure());
                System.out.printf(Locale.ROOT, "B1\t%s\t%s\t%s\t%s%n", p.id() + "=" + dRes, dbxRes, sfRes, p.desc());
            }
        }
    }

    private static String runDuck(ModelContext ctx, Sessions.Session c, Probe p) {
        try {
            ExecutionPlan plan = Compiler.query(ctx, p.pure()).executionPlan("e::RT");
            String sql = plan.answerSql().statement();
            String csv = PlanCases.write(plan, c, Map.of(), PlanCases.Written.CSV::writer);
            String[] lines = csv.trim().split("\\R");
            String got = lines.length > 1 ? lines[1].replace("\"", "").trim() : "<empty>";
            boolean ok = valuesMatch(got, p.expectedCsv());
            return (ok ? "PASS" : "DIFF(got=" + got + ",exp=" + p.expectedCsv() + ")") + "(" + sql.length() + "c)";
        } catch (Throwable t) {
            return "REFUSED: " + firstLine(t);
        }
    }

    private static String planOnly(ModelContext ctx, String pure) {
        try {
            ExecutionPlan plan = Compiler.query(ctx, pure).executionPlan("e::RT");
            return "PLANNED(" + plan.answerSql().statement().length() + "c)";
        } catch (Throwable t) {
            return "REFUSED: " + firstLine(t);
        }
    }

    private static boolean valuesMatch(String got, String exp) {
        String[] g = got.split(",");
        String[] e = exp.split(",");
        if (g.length != e.length) return false;
        for (int i = 0; i < g.length; i++) {
            try {
                if (Math.abs(Double.parseDouble(g[i]) - Double.parseDouble(e[i])) > 1e-12) return false;
            } catch (NumberFormatException nfe) {
                if (!g[i].equals(e[i])) return false;
            }
        }
        return true;
    }
}
