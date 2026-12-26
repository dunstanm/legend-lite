// The page's runner of a deployment's commands on the tab's own DuckDB (doors/deployment.ts;
// docs/designs/2026-12-25-load-and-refresh-from-anywhere.md), opened as the tab's door opens it: the runners' shared cases
// (deployment-cases.ts), and what is the tab's own.

import assert from 'node:assert/strict';
import { before, describe, it } from 'node:test';
import type { AsyncDuckDB } from '@duckdb/duckdb-wasm';

import { runfilesFromEnv } from '../../tools/js/runfiles.mts';
import { commandInTab, runInTab } from '../src/doors/deployment.ts';
import { openedInTab } from '../src/doors/tab-duckdb.ts';
import { connectDuckDbInTab, type DuckDbInTab } from '../src/duckdb-tab.ts';
import { TabEngine } from '../src/legend/browser-engine.ts';
import type { WasmGrammar } from '../src/legend/wasm-grammar.ts';
import { PlanRefusal, runPlanRows } from '../src/plan-runner.ts';
import { DEPLOYMENT, MODEL, modelOn, sharedCases, trades, TWO } from './deployment-cases.ts';
import { startNodeDuckDb } from './node-database.ts';
import { loadPlanner } from './planner.ts';
import { asTest, unplanned } from './unplanned.ts';

let planner: WasmGrammar;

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

async function rows(tab: DuckDbInTab, sql: string): Promise<unknown[][]> {
  const t = await asTest(tab.engine).run(unplanned(sql), 0);
  return Array.from({ length: t.rowCount }, (_, r) => t.columns.map((c) => c.values[r]));
}

before(async () => {
  planner = await loadPlanner();
});

sharedCases("the page's runner on its own DuckDB", () => planner, async () => {
  const { tab, registered } = await opened();
  return {
    command: (deployment, command) => commandInTab(tab, planner, MODEL, deployment, command),
    run: (plan, files) => runInTab(tab, planner, plan, files),
    rows: (sql) => rows(tab, sql),
    kept: () => [...registered],
  };
});

describe("a deployment's commands on the page's own DuckDB", () => {
  it('says that the history ends with the tab, and a query on the deployment reads what has landed', async () => {
    const { tab } = await opened();
    const landed = await commandInTab(tab, planner, MODEL, DEPLOYMENT, trades(TWO));
    assert.deepEqual(landed.columns.map((c) => c.name), ['dataset', 'batch', 'already_landed', 'incoming', 'inserted', 'updated', 'terminated']);
    assert.match(landed.kept, /in this tab's memory: it is gone when the tab is closed or reloaded/);
    const lite = new TabEngine(planner, tab.engine, tab.engine.databaseType);
    const read = await lite.queryRun(MODEL, await planner.queryParse('|#I{feed::Trades.TRADE}#->select(~[ID, QTY])->sort(~ID->ascending())'), DEPLOYMENT);
    assert.deepEqual(read.rows, [['a', 10], ['b', 5]]);
  });

  it("leaves the caller's bytes as they were: the same file is loaded again", async () => {
    const { tab } = await opened();
    const again = trades(TWO);
    assert.deepEqual((await commandInTab(tab, planner, MODEL, DEPLOYMENT, again)).rows, [['TRADE', 1, false, 2, 2, 0, 0]]);
    assert.deepEqual((await commandInTab(tab, planner, MODEL, DEPLOYMENT, again)).rows, [['TRADE', 1, true, 2, 2, 0, 0]]);
  });

  it('refuses by name what it does not run: another database, and, of a host that checks no lines, a file whose lines databases do not all read alike', async () => {
    const { tab, registered } = await opened();
    const server = modelOn("type: Postgres; specification: Static { name: 'd'; host: 'h'; port: 5432; }; auth: UserNamePassword { baseVaultReference: 'LAKE_'; userNameVaultReference: 'USER'; passwordVaultReference: 'PASSWORD'; };");
    await assert.rejects(commandInTab(tab, planner, server, DEPLOYMENT, trades(TWO)),
      new PlanRefusal('a plan of a Postgres database is not run on this DuckDB one'));
    const [csv] = MODEL.match(/CSV\([^)]*\)/)!;
    for (const [format, why] of [["CSV(quoteCharacter='\"', escapeCharacter='\\\\', parseHeader=true)", 'names an escape character'],
      ["CSV(quoteCharacter='\"', headerRowsToSkipCount=2)", 'leaves lines out at its top']] as const) {
      const { plan } = await planner.deploymentPlan(MODEL.replace(csv, format), DEPLOYMENT, { load: { ingest: 'feed::Trades', files: [{ dataset: 'TRADE', name: 'trades.csv', size: 1, digest: 'a'.repeat(64) }] } });
      await assert.rejects(runPlanRows(plan, { databaseType: 'DuckDB', run: async () => assert.fail('nothing is sent') }, { files: { located: async () => 'a file' } }),
        new PlanRefusal(`the file 'trades.csv': its format ${why}, and this runner does not check such lines: the load command does`));
    }
    assert.deepEqual(await rows(tab, "SELECT table_name FROM information_schema.tables WHERE table_schema = 'main'"), []);
    assert.deepEqual([...registered], []);
  });
});
