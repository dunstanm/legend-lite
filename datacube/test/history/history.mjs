// A DEPLOYMENT THAT KEEPS ITS HISTORY IN THE BROWSER'S OWN DUCKDB, opened in DataCube (//datacube:browser_history_test):
// a file loaded and then a correction, a full and an incremental view refreshed, and the tables opened as a person opens
// them -- from the picker, from saved queries and from a saved page -- in the pinned Chromium, on the site DataCube is
// served from with the test's page (page.ts) in its bundle's place. The commands go through the page's door itself.

// first: points Playwright at the Chromium Bazel fetched
import '../../../tools/browser/pinned-chromium.mjs';
import { readFile } from 'node:fs/promises';
import { chromium } from 'playwright';

import { runfileFromEnv } from '../../../tools/js/runfiles.mts';
import { checks, outPath, serve, siteRoot } from '../../demo/harness.mjs';

const MODEL = `###Lakehouse
Ingest desk::Trades Delta<CSV(parseHeader=true, quoteCharacter='"')> writeMode=BatchMilestoned
[ TRADE( ID: Varchar(8)[1], SYMBOL: Varchar(8)[1], QTY: BigInt[1] ) pk=[ ID ]; ]

Ingest desk::Views
[
  BY_SYMBOL( |#I{desk::Trades.TRADE}#->latest()->groupBy(~[SYMBOL], ~[QTY: x | $x.QTY : y | $y->sum()]) ) pk=[ SYMBOL ] writeMode=BatchMilestoned;
  SEEN( |#I{desk::Trades.TRADE|incoming}#->select(~[ID, SYMBOL, QTY]) ) pk=[ ID ] writeMode=BatchMilestoned;
]

Deployment desk::Kept { deploys: [ desk::Trades, desk::Views, desk::Desk ]; history: desk::History; }
Deployment desk::Other { deploys: [ desk::Trades ]; history: desk::Elsewhere; }

###DataProduct
DataProduct desk::Desk
{ title: 'Desk' accessPoints: [ tables ('Its tables') [ current ('The trades as they are now'): LH(|#I{desk::Trades.TRADE}#->latest()) ] ] }

###Relational
Database desk::DB ( )

###Connection
RelationalDatabaseConnection desk::History { store: desk::DB; type: DuckDB; specification: DuckDB { path: 'history.duckdb'; }; auth: Test; }
RelationalDatabaseConnection desk::Elsewhere { store: desk::DB; type: DuckDB; specification: DuckDB { path: 'elsewhere.duckdb'; }; auth: Test; }
`;
const PROJECT = { groupId: 'test', artifactId: 'history', versionId: '1.0.0' };
const OPEN = 999999999;
const ingest = { _type: 'ingestExecutionContext', ingestDefinitionPath: 'desk::Trades', dataSet: 'TRADE' };
const QUERIES = [
  { ...PROJECT, id: 'now', name: 'Trades now', content: '|#I{desk::Trades.TRADE}#->latest()', executionContext: ingest },
  { ...PROJECT, id: 'then', name: 'Trades at batch 1', content: `|#I{desk::Trades.TRADE}#->latest()->forVectorJSON('{"desk__Trades": {"batchId": 1}}')`, executionContext: ingest },
];

const bundle = await readFile(runfileFromEnv('HISTORY_PAGE'));
const json = (res, value) => { res.writeHead(200, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(value)); };
const { origin, close } = await serve(siteRoot(), {
  route: (_req, res, url) => {
    switch (url.pathname) {
      case '/demo/bundle.js': res.writeHead(200, { 'Content-Type': 'text/javascript' }); res.end(bundle); return true;
      case '/demo/config.json':
        json(res, { queryStore: `${origin}/api`, user: 'me', depot: { sdlc: 'page', releases: './releases/' }, vendor: './vendor/' });
        return true;
      case '/demo/releases/index.json': json(res, { versions: [{ ...PROJECT, title: 'History', files: ['history/model.pure'] }] }); return true;
      case '/demo/releases/history/model.pure': res.writeHead(200, { 'Content-Type': 'text/plain' }); res.end(MODEL); return true;
      default: {
        if (!url.pathname.startsWith('/api/lite/v1/queries/')) return false;
        const asked = url.pathname.split('/').pop(); // portable: an HTTP path, compared
        json(res, asked === 'search' ? QUERIES : QUERIES.find((q) => q.id === asked));
        return true;
      }
    }
  },
});

const said = checks();
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1400, height: 900 } });
page.on('pageerror', (e) => said.check('no error of the page\'s', false, e.message));
page.on('console', (m) => { if (m.type() === 'error') console.log(`console: ${m.text()}`); });
page.on('dialog', (d) => void (d.type() === 'beforeunload' ? d.accept() : d.dismiss()));

const until = async (test, what, ms = 60_000) => {
  const end = Date.now() + ms;
  for (;;) {
    const got = await test();
    if (got) return got;
    if (Date.now() > end) throw new Error(`not ${what} in ${ms / 1000} s: ${await page.evaluate(() => document.body.innerText.slice(0, 2000))}`);
    await page.waitForTimeout(100);
  }
};
const item = (label) => page.locator(`.dc-menu-item:has(> .dc-menu-label:text-is("${label}"))`).first();
const menu = async (label, under = 'File') => {
  await page.click('.dc-titlebar-menu');
  if (!(await item(label).isVisible())) await item(under).hover();
  await item(label).click();
};
const tiles = () => page.evaluate(() => [...document.querySelectorAll('[data-tile]')].map((t) => t.getAttribute('data-tile')));
/** A grid's rows, sorted, `columns` of them; null before its first view. */
const rowsOf = (tile, columns) => page.evaluate(([t, names]) => {
  const v = window.__dataPage?.grid(t)?.view;
  if (!v) return null;
  const cols = names.map((n) => v.rows.columns.find((c) => c.name === n));
  return Array.from({ length: v.rows.rowCount }, (_, i) => cols.map((c) => String(c?.values[i])).join(' ')).sort();
}, [tile, columns]);
const filled = (tile, columns) => until(async () => { const r = await rowsOf(tile, columns); return r?.length > 0 ? r : null; }, `${tile} filled`);
const same = (what, got, want) => said.check(what, JSON.stringify(got) === JSON.stringify(want), JSON.stringify(got));
/** What `choose` opens in the picker's `section`: the grid it adds to the page. */
const added = async (section, choose) => {
  const before = await tiles();
  await menu('Data Source…', 'Create');
  await page.locator(`.dc-picker-tab[data-section="${section}"]`).click();
  await choose();
  await until(async () => {
    const refused = page.locator('.dc-picker-status.dc-failed');
    if (await refused.count() > 0) throw new Error(await refused.first().textContent());
    return (await page.locator('.dc-picker').count()) === 0;
  }, 'opened');
  return until(async () => (await tiles()).find((t) => !before.includes(t)), 'on the page');
};
const table = (offer, deployment = 'desk::Kept') => added('tables', async () => {
  const select = (n) => page.locator('.dc-picker select').nth(n);
  await until(() => select(0).evaluate((s) => [...s.options].some((o) => o.textContent === 'History')), 'the project offered');
  await select(0).selectOption({ label: 'History' });
  await until(() => select(1).evaluate((s) => !s.disabled), 'the deployments offered');
  await select(1).selectOption({ label: deployment });
  await page.locator(`.dc-picker-row[data-offer="${offer}"]`).click();
});
const query = (id) => added('saved', async () => {
  await page.locator(`.dc-picker-row[data-query="${id}"]`).click();
  await page.locator('.dc-picker-row[data-deployment="desk::Kept"]').click();
});
const command = (what) => page.evaluate(([project, on, c]) => window.__history.command(project, on, c), [PROJECT, 'desk::Kept', what]);
const load = (text) => command({ load: { ingest: 'desk::Trades', files: [{ dataset: 'TRADE', name: 'trades.csv', text }] } });

const EVERY = ['ID', 'QTY', 'LAKE_IN_ID', 'LAKE_OUT_ID'];
const VERSIONS = [`a 10 1 1`, `a 15 2 ${OPEN}`, `b 5 1 ${OPEN}`];

try {
  await page.goto(`${origin}/demo/index.html`);
  await until(() => page.evaluate(() => window.__history !== undefined && document.querySelectorAll('.dc-row').length > 0), 'started', 120_000);
  await menu('New Page');

  const empty = await table('desk::Trades::TRADE');
  const words = "desk::Trades.TRADE holds nothing yet: no load or refresh of desk::Kept has landed in it. This history is in this tab's memory: it is gone when the tab is closed or reloaded.";
  await until(() => page.evaluate((w) => document.body.innerText.includes(w), words), `saying: ${words}`);
  said.check('a table nothing has landed in says so, by its name', true);
  await page.screenshot({ path: outPath('nothing-landed.png') });

  same('file 1 lands', (await load('ID,SYMBOL,QTY\na,AAPL,10\nb,MSFT,5\n')).rows, [['TRADE', 1, false, 2, 2, 0, 0]]);
  await command({ refresh: { ingest: 'desk::Views' } });
  const second = await load('ID,SYMBOL,QTY\na,AAPL,15\n');
  same('file 2 corrects it', second.rows, [['TRADE', 2, false, 1, 0, 1, 0]]);
  said.check('and says where it is kept', second.kept === "This history is in this tab's memory: it is gone when the tab is closed or reloaded.", second.kept);
  await command({ refresh: { ingest: 'desk::Views' } });

  const trades = await table('desk::Trades::TRADE');
  same('every version, from the picker', await filled(trades, EVERY), VERSIONS);
  same('a full view', await filled(await table('desk::Views::BY_SYMBOL'), ['SYMBOL', 'QTY', 'LAKE_IN_ID', 'LAKE_OUT_ID']),
    ['AAPL 10 1 1', `AAPL 15 2 ${OPEN}`, `MSFT 5 1 ${OPEN}`]);
  same('an incremental view', await filled(await table('desk::Views::SEEN'), EVERY), VERSIONS);
  same('an access point', await filled(await table('desk::Desk::current'), ['ID', 'QTY']), ['a 15', 'b 5']);
  const now = await query('now');
  same('the current rows, from a saved query', await filled(now, ['ID', 'QTY']), ['a 15', 'b 5']);
  const then = await query('then');
  same('the table as of batch 1', await filled(then, ['ID', 'QTY']), ['a 10', 'b 5']);
  await page.screenshot({ path: outPath('history.png') });

  await table('desk::Trades::TRADE', 'desk::Other');
  await until(() => page.evaluate(() => document.body.innerText.includes('no load or refresh of desk::Other has landed in it')), 'the other deployment empty');
  said.check('a deployment that keeps its history in another file shares none of it', true);

  await menu('Save As…');
  await page.fill('.dc-save-input', 'The history');
  await page.locator('.dc-save-foot .dc-primary').click();
  await page.locator('.dc-save').waitFor({ state: 'detached' });
  await menu('New Page');
  await menu('Open…');
  await page.locator('#cubelib .dc-lib-row', { hasText: 'The history' }).locator('.dc-lib-button', { hasText: 'Open' }).click();
  same('a saved page reads them again: every version', await filled(trades, EVERY), VERSIONS);
  same('and as of batch 1', await filled(then, ['ID', 'QTY']), ['a 10', 'b 5']);
  same('and what was empty, now loaded', await filled(empty, EVERY), VERSIONS);
} catch (e) {
  said.check('the page did what a person asks of it', false, e instanceof Error ? e.stack : String(e));
  await page.screenshot({ path: outPath('failed.png') });
} finally {
  await browser.close();
  await close();
}
said.done();
