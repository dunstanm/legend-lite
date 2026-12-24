// SPIKE, step 0 of the curve-fit plan: a curve fit written in Pure, planned in the tab by the page's own planner (the
// WebAssembly module) and run on the tab's DuckDB. The fit is the term form: every quote is one equation
//   sum over its terms of (c0 + c1*Q) * exp(sum_j w_j * x_j) + k0 + k1*Q = 0,   x_j = -ln D(knot j)
// solved by Newton steps inside meta::legend::lite::recurse (a WITH RECURSIVE), its Jacobian inverted by a Gauss-Jordan
// that is a recursion too. The problem here is the desk's size: curves of 20 annual pillars, each pillar's quote a par
// swap rate, so a curve's equations are triangular (a bootstrap is this fit's simplest case). It answers three questions:
// does the recursion plan and run on DuckDB-WASM, is the answer right (against a bootstrap in this file), how long.

import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { openDatabase } from '#test-host';

import { DuckDbEngine } from '../../engine-client/src/duckdb.ts';
import type { ResultTable } from '../../engine-client/src/result.ts';
import { asTest, unplanned } from '../../engine-client/test/unplanned.ts';
import type { LitePlanner } from '../src/lite-planner.ts';
import { plannerFor } from './catalog-builder.ts';

const STATIC_ROUNDS = 6;

const MODEL = `
###Relational
Database e::DB
(
  Table terms ( "tid" INTEGER NOT NULL, "eq_id" INTEGER NOT NULL, "c0" DOUBLE NOT NULL, "c1" DOUBLE NOT NULL )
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
function e::relFitStatic(h0: Relation<(i:Integer[1], j:Integer[1], h:Float[1])>[1], tol: Float[1]): Relation<(s:Integer[1], k:Integer[1], it:Integer[1], done:Integer[1], v:Float[1])>[1]
{
  let r0 = #>{e::DB.seed_x}#->project(~[s: r | $r.s, k: r | $r.k, v: r | $r.v, vp: r | $r.v, pp: r | 0.0, it: r | 0, done: r | 0]);
${Array.from({ length: STATIC_ROUNDS }, (_, k) => `  let r${k + 1} = e::relStep($r${k}, $h0, $tol);`).join('\n')}
  $r${STATIC_ROUNDS}->select(~[s, k, it, done, v]);
}
###Connection
RelationalDatabaseConnection e::Conn { store: e::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
###Runtime
Runtime e::RT { mappings: [ ]; connections: [ e::DB: [ c: e::Conn ] ]; }
`;

const PILLARS = 20;
const SCENARIOS = 2;

/** A curve's zero rate at `t` years in scenario `s`: the truth the quotes are made from. */
const zero = (curve: number, s: number, t: number): number => 0.03 + 0.002 * curve + 0.0005 * s + 0.01 * (1 - Math.exp(-t / 5));

/** A curve's par swap rates, annual pillars 1..20, from its discount factors. */
function parRates(curve: number, s: number): number[] {
  let annuity = 0;
  return Array.from({ length: PILLARS }, (_, i) => {
    const d = Math.exp(-zero(curve, s, i + 1) * (i + 1));
    annuity += d;
    return (1 - d) / annuity;
  });
}

/** The bootstrap: x = -ln D at each pillar from a curve's par rates. */
function bootstrap(q: readonly number[]): number[] {
  let annuity = 0;
  return q.map((rate) => {
    const d = (1 - rate * annuity) / (1 + rate);
    annuity += d;
    return -Math.log(d);
  });
}

let engine: DuckDbEngine;
let planner: LitePlanner;
const run = async (sql: string): Promise<unknown> => asTest(engine).run(unplanned(sql), 0);
const ms = (from: number): string => (performance.now() - from).toFixed(0);

async function insert(table: string, rows: readonly string[]): Promise<void> {
  for (let i = 0; i < rows.length; i += 1000) await run(`INSERT INTO ${table} VALUES ${rows.slice(i, i + 1000).join(',')}`);
}

/** The term tables of `curves` curves: each pillar's equation  sum_{m<=i} Q*D(m) + D(i) - 1 = 0. */
async function setUp(curves: number): Promise<void> {
  for (const t of ['terms', 'term_w', 'eqs', 'scen_q', 'seed_x', 'gvec', 'h0', 'fitted_x']) await run(`DROP TABLE IF EXISTS ${t}`);
  for (const ddl of [
    'terms ("tid" INTEGER NOT NULL, "eq_id" INTEGER NOT NULL, "c0" DOUBLE NOT NULL, "c1" DOUBLE NOT NULL)',
    'term_w ("tid" INTEGER NOT NULL, "j" INTEGER NOT NULL, "w" DOUBLE NOT NULL)',
    'eqs ("eq_id" INTEGER NOT NULL, "k0" DOUBLE NOT NULL, "k1" DOUBLE NOT NULL)',
    'scen_q ("s" INTEGER NOT NULL, "eq_id" INTEGER NOT NULL, "q" DOUBLE NOT NULL)',
    'seed_x ("s" INTEGER NOT NULL, "k" INTEGER NOT NULL, "v" DOUBLE NOT NULL)',
    'gvec ("i" INTEGER NOT NULL, "g" DOUBLE NOT NULL)',
    'h0 ("i" INTEGER NOT NULL, "j" INTEGER NOT NULL, "h" DOUBLE NOT NULL)',
    'fitted_x ("s" INTEGER NOT NULL, "k" INTEGER NOT NULL, "v" DOUBLE NOT NULL)',
  ]) await run(`CREATE TABLE ${ddl}`);
  const terms: string[] = [], weights: string[] = [], eqs: string[] = [], grid: string[] = [], quotes: string[] = [], seeds: string[] = [];
  let tid = 0;
  for (let c = 0; c < curves; c++) {
    for (let i = 1; i <= PILLARS; i++) {
      const eq = c * PILLARS + i - 1;
      for (let m = 1; m <= i; m++) {
        terms.push(`(${tid},${eq},0.0,1.0)`);
        weights.push(`(${tid++},${c * PILLARS + m},-1.0)`);
      }
      terms.push(`(${tid},${eq},1.0,0.0)`);
      weights.push(`(${tid++},${c * PILLARS + i},-1.0)`);
      eqs.push(`(${eq},-1.0,0.0)`);
      grid.push(`(${eq},0.0)`);
    }
  }
  for (let s = 0; s < SCENARIOS; s++) {
    seeds.push(`(${s},0,0.0)`);
    for (let c = 0; c < curves; c++) {
      parRates(c, s).forEach((q, i) => {
        quotes.push(`(${s},${c * PILLARS + i},${q})`);
        seeds.push(`(${s},${c * PILLARS + i + 1},${0.03 * (i + 1)})`);
      });
    }
  }
  await insert('terms', terms);
  await insert('term_w', weights);
  await insert('eqs', eqs);
  await insert('gvec', grid);
  await insert('scen_q', quotes);
  await insert('seed_x', seeds);
}

async function planned(what: string, text: string): Promise<{ sql: string; table: () => Promise<ResultTable> }> {
  const t0 = performance.now();
  const plan = await planner.plan(await planner.parse(text));
  console.log(`PLAN\t${what}\t${ms(t0)} ms\t${String(plan.sql).length} chars\trecursive=${/WITH RECURSIVE/i.test(String(plan.sql))}`);
  assert.equal(plan.params?.length ?? 0, 0, 'the statement binds nothing');
  return { sql: String(plan.sql), table: () => asTest(engine).execute(plan, 0) };
}

function fitted(t: ResultTable, n: number): { x: number[][]; rounds: number; done: number[] } {
  const col = (name: string): readonly unknown[] => t.columns.find((c) => c.name === name)!.values;
  const [s, k, it, done, v] = ['s', 'k', 'it', 'done', 'v'].map(col) as [unknown[], unknown[], unknown[], unknown[], unknown[]];
  const x = Array.from({ length: SCENARIOS }, () => new Array<number>(n + 1).fill(NaN));
  let rounds = 0;
  const dones: number[] = [];
  for (let r = 0; r < t.rowCount; r++) {
    x[Number(s[r])]![Number(k[r])] = Number(v[r]);
    rounds = Math.max(rounds, Number(it[r]));
    dones.push(Number(done[r]));
  }
  return { x, rounds, done: dones };
}

function worst(x: number[][], curves: number): number {
  let w = 0;
  for (let s = 0; s < SCENARIOS; s++) {
    for (let c = 0; c < curves; c++) {
      bootstrap(parRates(c, s)).forEach((truth, i) => { w = Math.max(w, Math.abs(x[s]![c * PILLARS + i + 1]! - truth)); });
    }
  }
  return w;
}

before(async () => {
  const db = await openDatabase();
  engine = new DuckDbEngine(db.connection);
  const t0 = performance.now();
  planner = plannerFor(MODEL, 'e::RT');
  await planner.plan(await planner.parse('|#>{e::DB.eqs}#->select(~[eq_id])'));
  console.log(`PLANNER\tcold, with the model\t${ms(t0)} ms`);
  console.log(`DUCKDB\t${JSON.stringify((await asTest(engine).run(unplanned('SELECT version() AS v'), 0)))}`);
});

after(async () => engine?.close());

for (const curves of [1, 5]) {
  describe(`a fit of ${curves} curve(s) of ${PILLARS} pillars, ${SCENARIOS} markets at once, planned in the tab and run on its DuckDB`, () => {
    const n = curves * PILLARS;
    const tag = `n=${n}`;

    it('the Jacobian at the seed, inverted by a recursion', async () => {
      await setUp(curves);
      const stage = await planned(`${tag} invert`, `|e::invertFullGJ(e::evalJac0(), ${n})`);
      const t0 = performance.now();
      await run(`INSERT INTO h0 ${stage.sql}`);
      console.log(`RUN\t${tag} invert\t${ms(t0)} ms`);
    });

    it('the fit as a recursion', async () => {
      const fit = await planned(`${tag} fit recursive`, `|e::relFitRecursive(#>{e::DB.h0}#, 40, 1.0e-12)`);
      for (const pass of ['first', 'again']) {
        const t0 = performance.now();
        const got = fitted(await fit.table(), n);
        const took = ms(t0);
        const diff = worst(got.x, curves);
        console.log(`RUN\t${tag} fit recursive (${pass})\t${took} ms\trounds=${got.rounds}\tworst=${diff.toExponential(2)}`);
        assert.ok(got.done.every((d) => d === 1), 'every market converged');
        assert.ok(diff < 1e-10, `the knots are the bootstrap's: ${diff}`);
      }
      await run(`INSERT INTO fitted_x SELECT s, k, v FROM (${fit.sql}) AS fit`);
    });

    it(`the fit as ${STATIC_ROUNDS} fixed rounds, no recursion`, async () => {
      const fit = await planned(`${tag} fit static`, `|e::relFitStatic(#>{e::DB.h0}#, 1.0e-12)`);
      for (const pass of ['first', 'again']) {
        const t0 = performance.now();
        const got = fitted(await fit.table(), n);
        const took = ms(t0);
        const diff = worst(got.x, curves);
        console.log(`RUN\t${tag} fit static (${pass})\t${took} ms\trounds=${got.rounds}\tworst=${diff.toExponential(2)}`);
        // six rounds on a Jacobian held at the seed are not enough (the recursion takes 13 to 17): measured, not held
        assert.ok(diff < 1e-4, `the knots are near the bootstrap's: ${diff}`);
      }
    });

    it("every knot's move for every quote's, from the fit's own Jacobian", async () => {
      const deltas = await planned(`${tag} quote deltas`, `|e::quoteDeltas(#>{e::DB.fitted_x}#->filter(r | $r.s == 0)->select(~[k, v]), 0, ${n})`);
      const t0 = performance.now();
      const t = await deltas.table();
      console.log(`RUN\t${tag} quote deltas\t${ms(t0)} ms\trows=${t.rowCount}`);
      assert.equal(t.rowCount, n * n);
      const col = (name: string): readonly unknown[] => t.columns.find((c) => c.name === name)!.values;
      const [k, q, d] = ['k', 'q_idx', 'dx_dq'].map(col) as [unknown[], unknown[], unknown[]];
      // against the bootstrap moved both ways, quote by quote
      const h = 1e-6;
      let w = 0;
      const truth = new Map<string, number>();
      for (let c = 0; c < curves; c++) {
        const base = parRates(c, 0);
        for (let i = 0; i < PILLARS; i++) {
          const [up, down] = [h, -h].map((by) => bootstrap(base.map((r, at) => (at === i ? r + by : r)))) as [number[], number[]];
          up.forEach((u, m) => truth.set(`${c * PILLARS + m + 1}|${c * PILLARS + i}`, (u - down[m]!) / (2 * h)));
        }
      }
      for (let r = 0; r < t.rowCount; r++) w = Math.max(w, Math.abs(Number(d[r]) - (truth.get(`${Number(k[r])}|${Number(q[r])}`) ?? 0)));
      console.log(`CHECK\t${tag} quote deltas\tworst=${w.toExponential(2)}`);
      assert.ok(w < 1e-6, `the deltas are the bootstrap's: ${w}`);
    });
  });
}
