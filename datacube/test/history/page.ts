// DATACUBE OVER THE BROWSER'S OWN DUCKDB THAT KEEPS A HISTORY (history.mjs drives it): DataCube's page as the site starts
// it, over the same planner, DuckDB and services, with the door a deployment's commands go through handed to the test.

import { commandInTab, type CommandAnswer, type PageCommand } from '../../../engine-client/src/doors/deployment.ts';
import { openDuckDbInTab } from '../../../engine-client/src/doors/tab-duckdb.ts';
import type { RunAnswer } from '../../../engine-client/src/doors/command-run.ts';
import { WasmGrammar, WorkerPort } from '../../../engine-client/src/legend/wasm-grammar.ts';
import { modelText } from '../../../depot-client/src/model-text.ts';
import { demoConfiguration, loadModel, must, SOURCE, synthesizeTrades } from '../../demo/boot.ts';
import { pageConfig } from '../../demo/page-config.ts';
import { plannerFor } from '../../demo/planners.ts';
import { openDataCube } from '../../src/app/datacube-app.ts';
import { browserServices } from '../../src/services/browser.ts';
import { sourceColumns } from '../../src/source-columns.ts';

/** A command as the test writes it: a load's files by their text. */
export type SaidCommand =
  | { readonly load: { readonly ingest: string; readonly files: readonly { readonly dataset: string; readonly name: string; readonly text: string }[] } }
  | { readonly refresh: { readonly ingest: string } };

const config = await pageConfig();
const model = await loadModel();
const engine = await plannerFor('local', model);
const duck = await openDuckDbInTab(config.vendor, engine.tables);
await synthesizeTrades(duck.engine, engine.tables, model);
const services = await browserServices({
  plane: { word: 'local', planes: [], choose: () => undefined }, planner: engine, duckdb: duck, config, location,
});

const grammar = new WasmGrammar(new WorkerPort(new URL('./planner-worker.js', import.meta.url), config.vendor));
const command = async (project: { groupId: string; artifactId: string; versionId: string }, deployment: string, said: SaidCommand):
  Promise<Pick<RunAnswer<CommandAnswer>, 'rows' | 'next' | 'kept'>> => {
  const text = await modelText((await services.modelHome!.connect()).depot, project.groupId, project.artifactId, project.versionId);
  const { commands } = await (await services.engine.local!.histories()).of(text, deployment);
  const asked: PageCommand = 'load' in said
    ? { load: { ingest: said.load.ingest, files: said.load.files.map(({ dataset, name, text: t }) => ({ dataset, name, bytes: new TextEncoder().encode(t) })) } } : said;
  const { rows, next, kept } = await commandInTab(commands, grammar, text, deployment, asked);
  return { rows, next, kept };
};
Object.assign(window, { __history: { command } });

await openDataCube({
  services, host: must('app'), status: must('status'), windows: document.body,
  start: {
    kind: 'sample',
    sample: {
      snapshot: async () => ({ source: { query: SOURCE }, columns: await sourceColumns(engine.planner, SOURCE, []), derived: [], rows: ['region'], pivotOn: [], sorts: [], epoch: 1 }),
      configuration: demoConfiguration('Trades'), dimensions: [],
    },
  },
  taken: ['trades'], settled: { show: () => undefined }, examples: [],
});
