// THE SWAPS DESK IN THE TAB (demo/swaps), run whole on a real DuckDB with the page's own planner: its project compiles, its
// tables land by their ingests, the pricing library prices its swaps from their own terms, and every query its saved page
// holds answers. That a value is right is the library's tests' to say (core's PricingValuesTest, against QuantLib); here,
// that the desk hands the library all it needs, and shows what it answers. In a browser: demo/verify-swaps-desk.mjs.

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { after, before, describe, it } from 'node:test';

import { DuckDbEngine, type ArrowishConnection } from '../../engine-client/src/duckdb.ts';
import type { NodeDuckDb } from '../../engine-client/src/node-require.ts';
import { startNodeDuckDb } from '../../engine-client/test/node-database.ts';
import { runfileFromEnv, runfilesFromEnv } from '../../tools/js/runfiles.mts';
import { openLiveSwaps, type LiveSwaps } from '../demo/swaps/live-swaps.ts';
import { SWAPS_DEPLOYMENT, SWAPS_IN_TAB, SWAPS_MODEL, SWAPS_PROJECT, SWAPS_SPACE } from '../demo/swaps/model.ts';
import { pageToJson, readPage } from '../src/page-document.ts';
import { modelShelf } from '../src/project-sources.ts';
import { localHost } from '../src/runner.ts';
import { plannerFor } from './catalog-builder.ts';

const model = SWAPS_MODEL(...(['TRADING_MODEL', 'PRICING_LIBRARY', 'SWAPS_PURE', 'SWAPS_ENVIRONMENTS'] as const)
  .map((name) => readFileSync(runfileFromEnv(name), 'utf8')) as [string, string, string, string]);
const planner = plannerFor(model, SWAPS_IN_TAB.runtime);
const deployed = planner.withModel(model, SWAPS_DEPLOYMENT);

/** The swaps on its books, how many of them it dealt this morning, and the new ones it quotes: three currencies at nine maturities. */
const SWAPS = 60;
const MORNING = 6;
const QUOTED = 27;
/** A Wednesday afternoon, the desk's day. */
const TODAY = '2026-12-23';
const START = Date.parse(`${TODAY}T14:00:00Z`);

type Row = Readonly<Record<string, unknown>>;

/** The desk's page, the saved file as it is, and what its grids read: each a saved query. */
const file = readFileSync(runfileFromEnv('SWAPS_PAGE'), 'utf8');
const page = readPage(file);
interface SavedQuery {
  readonly query: { readonly content: string; readonly groupId: string; readonly artifactId: string; readonly versionId: string; readonly executionContext: unknown };
  readonly columns: readonly { readonly name: string; readonly type: string }[];
}
const sources = new Map(page.cubes.map(({ id, cube }) => [id, cube.source as unknown as SavedQuery]));
const [BOOK, QUOTES, HISTORY] = ['swaps', 'quotes', 'history'].map((id) => sources.get(id)!.query.content) as [string, string, string];

let db: NodeDuckDb;
let desk: LiveSwaps;
let now = START;

const connect = (): DuckDbEngine => new DuckDbEngine(db.connect() as ArrowishConnection, { whole: true });

/** A query's rows, read as a grid of the page reads them: through the live desk's own reader. */
async function rows(text: string, on = planner): Promise<Row[]> {
  const reader = await desk.live.reader();
  try {
    const { rowCount, columns } = (await localHost(on, reader).planAndRun(await on.parse(`|${text}`), 1)).rows;
    return Array.from({ length: rowCount }, (_, i) => Object.fromEntries(columns.map((c) => [c.name, c.values[i]])));
  } finally {
    await reader.close();
  }
}
const number = (row: Row | undefined, column: string): number => {
  const v = row?.[column];
  assert.equal(typeof v, 'number', `${column} is ${String(v)}`);
  return v as number;
};
const near = (a: number, b: number, within: number, what: string): void => assert.ok(Math.abs(a - b) <= within, `${what}: ${a} against ${b}`);

describe('the swaps desk in the tab', () => {
  before(async () => {
    db = await startNodeDuckDb(runfilesFromEnv('DUCKDB_EXTENSIONS'), planner);
    desk = await openLiveSwaps({ connect, on: connect(), planner, model, swaps: SWAPS, clock: () => now, timer: false });
  });
  after(async () => { await desk?.close(); });

  it('prices both legs of every swap it dealt and every one it quotes: now, as the day opened, and a basis point up', async () => {
    const legs = await rows('swaps::SwapValue.all()->project(~[at: v|$v.valuationId, trade: v|$v.tradeId])');
    const trades = (at: string) => new Set(legs.filter((l) => l['at'] === at).map((l) => l['trade'])).size;
    assert.deepEqual({ now: trades('NOW'), up: trades('UP'), open: trades('OPEN'), legs: legs.length },
      { now: SWAPS + QUOTED, up: SWAPS + QUOTED, open: SWAPS + QUOTED - MORNING, legs: 2 * (3 * (SWAPS + QUOTED) - MORNING) });
  });

  it('shows every swap in its book: who it is with, what it is worth and what a basis point is', async () => {
    const book = await rows(BOOK);
    assert.equal(book.length, SWAPS);
    assert.deepEqual([...new Set(book.map((s) => s['currency']))].sort(), ['EUR', 'GBP', 'USD']);
    for (const s of book) {
      const at = String(s['trade']);
      for (const name of ['book', 'trader', 'client', 'index', 'bucket']) assert.ok(s[name], `${at} has no ${name}`);
      // paying the fixed rate is worth something where a new swap's is higher, and gains when rates rise
      const pays = s['direction'] === 'Pays fixed' ? 1 : -1;
      assert.equal(Math.sign(number(s, 'value')), pays * Math.sign(number(s, 'par') - number(s, 'rate')), at);
      if (number(s, 'years') > 2) assert.equal(Math.sign(number(s, 'point')), pays, at);
    }
    // a swap dealt today opened at nothing: all it is worth, it made today
    const today = book.filter((s) => s['today'] === true);
    assert.equal(today.length, MORNING);
    for (const s of today) {
      assert.equal(s['change'], s['value'], String(s['trade']));
      // and is worth a basis point for each its rate is away from a new swap's
      const away = (number(s, 'par') - number(s, 'rate')) * 10_000;
      near(number(s, 'value') / number(s, 'point'), away, 0.06 * Math.abs(away), String(s['trade']));
    }
  });

  it('quotes a new swap at the rate that makes it worth nothing', async () => {
    const quotes = await rows(QUOTES);
    assert.equal(quotes.length, QUOTED);
    // the world wrote each quoted swap at its own rough sum over the opening curve (world.ts dealt), of whole years: the
    // library's rate, from its every date, is within a basis point of it
    const struck = new Map((await rows("swaps::Swap.all()->filter(s|$s.book.bookType == 'QUOTES')->project(~[index: s|$s.floatingIndex, years: s|dateDiff($s.startDate, $s.maturityDate, DurationUnit.YEARS), rate: s|$s.fixedRate])"))
      .map((s) => [`${s['index']} ${s['years']}`, number(s, 'rate') * 100]));
    for (const q of quotes) near(number(q, 'opened'), struck.get(`${q['index']} ${q['years']}`)!, 0.01, `${q['index']} ${q['tenor']}`);
  });

  it('moves with the market, a client dealing every few moves', async () => {
    const before = await rows(QUOTES);
    for (let i = 0; i < 5; i++) {
      now += 60_000;
      await desk.move();
    }
    assert.deepEqual({ moves: desk.counts.moves, deals: desk.counts.deals, failed: desk.counts.lastFailure }, { moves: 5, deals: 1, failed: null });
    const book = await rows(`${BOOK}->sort(~dealt->descending())`);
    assert.equal(book.length, SWAPS + 1, 'the new swap is in the book');
    assert.deepEqual([book[0]!['today'], book[0]!['change']], [true, book[0]!['value']], 'and is the last dealt, priced');
    const after = await rows(QUOTES);
    assert.ok(after.every((q, i) => q['rate'] !== before[i]!['rate'] && q['opened'] === before[i]!['opened']), 'every rate moved, and none the day opened with');
    // the last day of each curve's past is today's, as it stands
    const days = await rows(`${HISTORY}->filter(h|$h.tenor == '10Y')->sort(~date->descending())->limit(8)`);
    assert.deepEqual(days.slice(0, 4).map((d) => String(d['date']).slice(0, 10)), [TODAY, TODAY, TODAY, TODAY]);
    assert.ok(days.slice(4).every((d) => String(d['date']) < TODAY), 'and one day of each');
  });

  it('answers its tables on its deployment, as its data product publishes them', async () => {
    const values = await rows('#P{swaps::Desk.swap_values}#', deployed);
    assert.equal(values.length, 3 * (SWAPS + QUOTED) - MORNING + 2);
    const fixings = await rows("#P{swaps::Desk.fixings_of('USD-SOFR')}#", deployed);
    assert.ok(fixings.length > 250 && fixings.every((f) => number(f, 'FIXING_RATE') > 0), `${fixings.length} fixings`);
    const tables = await planner.tables(model);
    const loaded = tables.filter((t) => t.on.includes(SWAPS_DEPLOYMENT));
    assert.ok(loaded.some((t) => !t.accessPoint && t.of === 'swaps::PricingFeed' && t.name === 'SWAP_VALUE'), loaded.map((t) => `${t.of}.${t.name}`).join(', '));
  });

  it('keeps its tables in a database of its own, so another desk in the tab has its own of the same names', async () => {
    const tabs = connect();
    try {
      await assert.rejects(localHost(planner, tabs).planAndRun(await planner.parse(`|${BOOK}`), 1), /does not exist/);
    } finally {
      await tabs.close();
    }
  });

  it('has a page saved as any is: its queries the model\'s own functions, over its data space, of the columns the compiler gives', async () => {
    assert.equal(pageToJson(page), file, 'the file is what DataCube writes: File ▸ Export Page File… makes it');
    assert.deepEqual(page.sheets.map((s) => s.name), ['Book', 'Swaps', 'Rates', 'Clients', 'History']);
    const compiled = new Map(await Promise.all([BOOK, QUOTES, HISTORY].map(async (text) =>
      [text, (await planner.relationType(await planner.parse(`|${text}`))).map((c) => ({ name: c.name, type: c.type }))] as const)));
    for (const [id, { query, columns }] of sources) {
      const { content, executionContext, groupId, artifactId, versionId } = query;
      assert.match(content, /^swaps::screens::\w+\(\)$/, id);
      assert.deepEqual({ groupId, artifactId, versionId }, SWAPS_PROJECT, id);
      assert.deepEqual(executionContext, { _type: 'dataSpaceExecutionContext', dataSpacePath: SWAPS_SPACE, executionKey: SWAPS_IN_TAB.name }, id);
      assert.deepEqual(columns, compiled.get(content), `${id}: ${content}`);
    }
  });

  it('offers its classes to a grid of a person\'s own, through its data space', async () => {
    const models = modelShelf(await planner.modelElements(model), (...of) => planner.mapped(model, ...of));
    const at = models.places.find((p) => p.title === 'Swaps desk: In this tab (DuckDB)');
    const classes = models.at(at!.id).map((o) => `${o.of}::${o.name}`);
    for (const name of ['swaps::Swap', 'swaps::SwapValue', 'curves::CurvePoint', 'counterparty::Counterparty', 'positions::Book']) {
      assert.ok(classes.includes(name), `${name} among ${classes.join(', ')}`);
    }
  });
});
