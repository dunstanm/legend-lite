// THE RUNNERS' SHARED CASES, by the page's runner (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md): each
// command of test/fixtures/deployment-cases.json given to the page's door (doors/deployment.ts) as a page gives it, on
// the tab's own DuckDB, opened as the tab's door opens it. Java's runner passes the same file
// (//core:deployment_cases_test).

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { before, describe, it } from 'node:test';
import type { AsyncDuckDB } from '@duckdb/duckdb-wasm';

import { runfileFromEnv, runfilesFromEnv } from '../../tools/js/runfiles.mts';
import type { RunAnswer } from '../src/doors/command-run.ts';
import { commandInTab, heldFile, runInTab, type CommandAnswer, type PageCommand, type PageFile } from '../src/doors/deployment.ts';
import { HistoryDoor } from '../src/doors/history.ts';
import { openedInTab } from '../src/doors/tab-duckdb.ts';
import { connectDuckDbInTab, type DuckDbInTab } from '../src/duckdb-tab.ts';
import { TabEngine } from '../src/legend/browser-engine.ts';
import { unfold, WasmGrammar } from '../src/legend/wasm-grammar.ts';
import type { TablesSource } from '../src/planner-sources.ts';
import { PlanRefusal, runPlanRows } from '../src/plan-runner.ts';
import { startNodeDuckDb } from './node-database.ts';
import { loadPlannerPort } from './planner.ts';
import { asTest, unplanned } from './unplanned.ts';

interface CaseFile { readonly dataset: string; readonly name: string; readonly text?: string; readonly base64?: string; readonly handed?: string }
interface Step {
  readonly says: string;
  readonly command: { readonly load: { readonly files: readonly CaseFile[]; readonly ingest: string } } | { readonly refresh: { readonly ingest: string } } | { readonly deploy: Record<string, never> };
  readonly answer?: readonly (readonly unknown[])[];
  readonly refused?: string;
  readonly next?: readonly { readonly name?: string; readonly answer?: readonly (readonly unknown[])[]; readonly refused?: string }[];
  readonly failed?: true;
  readonly tables: readonly { readonly sql: string; readonly rows: readonly (readonly unknown[])[] }[];
}
interface Fixture {
  readonly model: string;
  readonly deployment: string;
  readonly cases: readonly { readonly name: string; readonly deployment?: string; readonly steps: readonly Step[] }[];
}

const FIXTURE = JSON.parse(readFileSync(runfileFromEnv('DEPLOYMENT_CASES'), 'utf8')) as Fixture;
const on = (connection: string): string => FIXTURE.model.replace('{CONNECTION}', connection);
const MODEL = on("type: DuckDB; specification: DuckDB { path: 'history.duckdb'; }; auth: Test;");

let planner: WasmGrammar;
let tables: TablesSource['tables'];

/** A tab's own DuckDB, empty, and the names of the files registered in it now. */
async function opened(): Promise<{ readonly tab: DuckDbInTab; readonly registered: ReadonlySet<string> }> {
  const registered = new Set<string>();
  const tab = await openedInTab(async () => ({ db: await startNodeDuckDb(runfilesFromEnv('DUCKDB_EXTENSIONS'), planner) as unknown as AsyncDuckDB }),
    'https://site/vendor/duckdb-extensions', planner, connectDuckDbInTab);
  return {
    registered,
    tab: {
      ...tab,
      data: {
        // the buffer handed over, as the browser's DuckDB takes it: the view it came from is empty after
        registerFileBuffer: async (name, bytes) => {
          registered.add(name);
          await tab.data.registerFileBuffer(name, structuredClone(bytes, { transfer: [bytes.buffer] }));
        },
        dropFile: async (name) => {
          registered.delete(name);
          await tab.data.dropFile!(name);
        },
      },
    },
  };
}

const bytesOf = (f: CaseFile, text = f.text): Uint8Array =>
  (text === undefined ? new Uint8Array(Buffer.from(f.base64!, 'base64')) : new TextEncoder().encode(text));

/** What the step's command answers, given to the door as a page gives it. */
async function answer(tab: DuckDbInTab, deployment: string, command: Step['command']): Promise<RunAnswer<CommandAnswer>> {
  if (!('load' in command)) return commandInTab(tab, planner, MODEL, deployment, command);
  const files: PageFile[] = command.load.files.map((f) => ({ dataset: f.dataset, name: f.name, bytes: bytesOf(f) }));
  if (command.load.files.every((f) => f.handed === undefined)) {
    return commandInTab(tab, planner, MODEL, deployment, { load: { ...command.load, files } });
  }
  // the run handed another file than its plan names: the door plans what it hands, so its two halves are asked apart
  const said = await Promise.all(files.map(heldFile));
  const { plan } = await planner.deploymentPlan(MODEL, deployment, {
    load: { ...command.load, files: said.map(({ dataset, name, size, digest }) => ({ dataset, name, size, digest })) },
  });
  return { ...await runInTab(tab, planner, plan, await Promise.all(command.load.files.map((f) => heldFile({ dataset: f.dataset, name: f.name, bytes: bytesOf(f, f.handed ?? f.text) })))), next: [] };
}

/** What the run went on to is what the step says: what each answered, or words its failure holds. */
function wentOn(went: RunAnswer<CommandAnswer>['next'], step: Step): void {
  assert.deepEqual(went.map((n) => n.name), (step.next ?? []).map((n) => n.name), step.says);
  for (const [i, n] of went.entries()) {
    const says = step.next![i]!;
    if ('answer' in n) assert.deepEqual(n.answer.rows, says.answer, `${step.says}: ${n.name}`);
    else assert.ok(says.refused !== undefined && n.failed.includes(says.refused), `${step.says}: ${n.name}: ${n.failed}`);
  }
  assert.equal(went.some((n) => 'failed' in n), step.failed ?? false, step.says);
}

async function rows(tab: DuckDbInTab, sql: string): Promise<unknown[][]> {
  const t = await asTest(tab.engine).run(unplanned(sql), 0);
  return Array.from({ length: t.rowCount }, (_, r) => t.columns.map((c) => c.values[r]));
}

before(async () => {
  const port = await loadPlannerPort();
  planner = new WasmGrammar(port);
  tables = async (model) => (JSON.parse(unfold(await port.ask({ kind: 'deephaven', op: 'tables', args: JSON.stringify({ model }) }))) as { tables: Awaited<ReturnType<typeof tables>> }).tables;
});

describe("the shared cases, by the page's runner", () => {
  assert.ok(FIXTURE.cases.length > 0, 'the file holds cases');
  for (const one of FIXTURE.cases) {
    it(one.name, async () => {
      const deployment = one.deployment ?? FIXTURE.deployment;
      const { tab, registered } = await opened();
      for (const step of one.steps) {
        if (step.refused !== undefined) {
          await assert.rejects(answer(tab, deployment, step.command), (e: Error) => {
            assert.ok(e.message.includes(step.refused!), `${step.says}: ${e.message}`);
            return true;
          });
        } else {
          const answered = await answer(tab, deployment, step.command);
          assert.deepEqual(answered.rows, step.answer, step.says);
          wentOn(answered.next, step);
        }
        for (const t of step.tables) assert.deepEqual(await rows(tab, t.sql), t.rows, `${step.says}: ${t.sql}`);
        assert.deepEqual([...registered], [], `${step.says}: no file is left registered`);
      }
    });
  }
});

describe("a deployment's commands on the page's own DuckDB", () => {
  const trades = (text: string): PageCommand =>
    ({ load: { ingest: 'feed::Trades', files: [{ dataset: 'TRADE', name: 'trades.csv', bytes: new TextEncoder().encode(text) }] } });
  const TWO = 'ID,SYMBOL,QTY,PX,AT\na,AAPL,10,190.25,\nb,MSFT,5,,\n';

  it('says that the history ends with the tab, and a query on the deployment reads what has landed', async () => {
    const { tab } = await opened();
    const landed = await commandInTab(tab, planner, MODEL, FIXTURE.deployment, trades(TWO));
    assert.deepEqual(landed.columns.map((c) => c.name), ['dataset', 'batch', 'already_landed', 'incoming', 'inserted', 'updated', 'terminated']);
    assert.match(landed.kept, /in this tab's memory: it is gone when the tab is closed or reloaded/);
    const lite = new TabEngine(planner, tab.engine, tab.engine.databaseType);
    const read = await lite.queryRun(MODEL, await planner.queryParse('|#I{feed::Trades.TRADE}#->select(~[ID, QTY])->sort(~ID->ascending())'), FIXTURE.deployment);
    assert.deepEqual(read.rows, [['a', 10], ['b', 5]]);
  });

  it('reads each version it keeps, the current ones, and a table as it stood at an earlier batch', async () => {
    const { tab } = await opened();
    const quote = (bid: string): PageCommand => ({ load: { ingest: 'feed::Quotes', files: [{ dataset: 'QUOTE', name: 'quotes.json',
      bytes: new TextEncoder().encode(`{"SYMBOL": "A", "BID": ${bid}, "OPEN": true, "GONE": "N"}\n`) }] } });
    await commandInTab(tab, planner, MODEL, FIXTURE.deployment, quote('1.5'));
    await commandInTab(tab, planner, MODEL, FIXTURE.deployment, quote('2.5'));
    const lite = new TabEngine(planner, tab.engine, tab.engine.databaseType);
    const read = async (query: string): Promise<unknown> =>
      (await lite.queryRun(MODEL, await planner.queryParse(`|#I{feed::Quotes.QUOTE}#${query}`), FIXTURE.deployment)).rows;
    assert.deepEqual(await read('->select(~[BID, LAKE_IN_ID, LAKE_OUT_ID])->sort(~LAKE_IN_ID->ascending())'), [['1.5000', 1, 1], ['2.5000', 2, 999999999]]);
    assert.deepEqual(await read('->latest()->select(~[BID])'), [['2.5000']]);
    assert.deepEqual(await read(`->latest()->forVectorJSON('{"feed__Quotes": {"batchId": 1}}')->select(~[BID])`), [['1.5000']]);
  });

  it("leaves the caller's bytes as they were: the same file is loaded again", async () => {
    const { tab } = await opened();
    const again = trades(TWO);
    assert.deepEqual((await commandInTab(tab, planner, MODEL, FIXTURE.deployment, again)).rows, [['TRADE', 1, false, 2, 2, 0, 0]]);
    assert.deepEqual((await commandInTab(tab, planner, MODEL, FIXTURE.deployment, again)).rows, [['TRADE', 1, true, 2, 2, 0, 0]]);
  });

  it('refuses by name what it does not run: another database, and, of a host that checks no lines, a file whose lines databases do not all read alike', async () => {
    const { tab, registered } = await opened();
    const server = on("type: Postgres; specification: Static { name: 'd'; host: 'h'; port: 5432; }; auth: UserNamePassword { baseVaultReference: 'LAKE_'; userNameVaultReference: 'USER'; passwordVaultReference: 'PASSWORD'; };");
    await assert.rejects(commandInTab(tab, planner, server, FIXTURE.deployment, trades(TWO)),
      new PlanRefusal('a plan of a Postgres database is not run on this DuckDB one'));
    const [csv] = MODEL.match(/CSV\([^)]*\)/)!;
    for (const [format, why] of [["CSV(quoteCharacter='\"', escapeCharacter='\\\\', parseHeader=true)", 'names an escape character'],
      ["CSV(quoteCharacter='\"', headerRowsToSkipCount=2)", 'leaves lines out at its top']] as const) {
      const { plan } = await planner.deploymentPlan(MODEL.replace(csv, format), FIXTURE.deployment, { load: { ingest: 'feed::Trades', files: [{ dataset: 'TRADE', name: 'trades.csv', size: 1, digest: 'a'.repeat(64) }] } });
      await assert.rejects(runPlanRows(plan, { databaseType: 'DuckDB', run: async () => assert.fail('nothing is sent') }, { files: { located: async () => 'a file' } }),
        new PlanRefusal(`the file 'trades.csv': its format ${why}, and this runner does not check such lines: the load command does`));
    }
    assert.deepEqual(await rows(tab, "SELECT table_name FROM information_schema.tables WHERE table_schema = 'main'"), []);
    assert.deepEqual([...registered], []);
  });
});

describe("the histories a page's own DuckDB keeps", () => {
  const TWIN = `${MODEL}\n###Lakehouse\nDeployment feed::Twin { deploys: [ feed::Trades ]; history: feed::History; }\n`;
  const trade = (id: string): PageCommand =>
    ({ load: { ingest: 'feed::Trades', files: [{ dataset: 'TRADE', name: 'trades.csv', bytes: new TextEncoder().encode(`ID,SYMBOL,QTY,PX,AT\n${id},AAPL,10,190.25,\n`) }] } });

  it('each in a database of its own: two deployments of one ingest share no table, nor with the page\'s own', async () => {
    const { tab, registered } = await opened();
    const door = new HistoryDoor({ databaseType: tab.engine.databaseType, engine: tab.engine, connect: tab.connect, data: tab.data },
      { hostOperations: (type, ops) => planner.hostOperations(type, ops), tables });
    const [one, twin] = await Promise.all([door.of(TWIN, FIXTURE.deployment), door.of(TWIN, 'feed::Twin')]);
    const read = async (on: 'feed::Twin' | 'feed::Deployed', query: string): Promise<unknown> =>
      (await new TabEngine(planner, (on === 'feed::Twin' ? twin : one).queries, 'DuckDB').queryRun(TWIN, await planner.queryParse(query), on)).rows;
    await commandInTab(one.commands, planner, TWIN, FIXTURE.deployment, trade('a'));
    assert.deepEqual(await read('feed::Deployed', '|#I{feed::Trades.TRADE}#->select(~[ID])'), [['a']]);
    // nothing has landed in the other's, and neither a view nor an access point answers DuckDB's words
    for (const [on, query, table] of [['feed::Twin', '|#I{feed::Trades.TRADE}#', 'feed::Trades.TRADE'], ['feed::Deployed', '|#I{feed::Views.BY_SYMBOL}#', 'feed::Views.BY_SYMBOL'],
      ['feed::Twin', "|#P{feed::desk.trades}#", 'feed::Trades.TRADE']] as const) {
      await assert.rejects(read(on, query), (e: Error) => {
        assert.equal(e.message, `${table} holds nothing yet: no load or refresh of ${on} has landed in it. This history is in this tab's memory: it is gone when the tab is closed or reloaded.`);
        return true;
      });
    }
    await commandInTab(twin.commands, planner, TWIN, 'feed::Twin', trade('b'));
    assert.deepEqual(await read('feed::Twin', '|#I{feed::Trades.TRADE}#->select(~[ID])'), [['b']]);
    assert.deepEqual(await read('feed::Deployed', '|#I{feed::Trades.TRADE}#->select(~[ID])'), [['a']]);
    assert.deepEqual(await rows(tab, "SELECT table_name FROM information_schema.tables WHERE table_schema = 'main' AND table_catalog = current_database()"), []);
    assert.equal(await door.of(TWIN, 'feed::Twin'), twin, 'kept: asked again, the same');
    assert.deepEqual([...registered], []);
  });
});
