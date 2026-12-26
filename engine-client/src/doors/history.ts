// THE DOOR TO THE HISTORIES A PAGE'S OWN DUCKDB KEEPS: each DuckDB database a deployment's connection names for its history
// is a database of its own inside the page's, made by the planner's host operations and kept for the page's life. As on a
// server, two deployments of one database share it and an edited model finds the rows loaded before; no other history,
// nor a project's Data rows, is in it. A deployment's commands (doors/deployment.ts) and queries run on its connection.

import type { FileSink } from '../model-data.ts';
import type { PlanRows } from '../plan-runner.ts';
import type { DeploymentSource, FileLinesCheck, HostOperationsSource, TablesSource } from '../planner-sources.ts';
import { ProjectDatabases, type ProjectHost } from '../project-data.ts';
import { QueryError, type QueryEngine } from '../query-engine.ts';
import { inRun } from '../run-frame.ts';
import { sha256Hex } from '../sha256.ts';
import type { RunAnswer } from './command-run.ts';
import { commandInTab, IN_THIS_TAB, type PageCommand, type PageDuckDb } from './deployment.ts';

/** The page's DuckDB as its histories need it: its connections, and where a file's bytes go in. */
export interface HistoryHost extends ProjectHost {
  readonly engine: QueryEngine;
  readonly data: Pick<FileSink, 'registerFileBuffer' | 'dropFile'>;
}

/** A deployment's commands as a page gives them, whichever database is behind them. */
export interface DeploymentCommands {
  /** The command, all of it or none, then what follows it; `kept`, how long its database keeps what it wrote, where that
   *  needs saying. */
  run(command: PageCommand): Promise<RunAnswer<PlanRows & { readonly kept?: string }>>;
}

/** What a history asks of the planner. */
export type HistoryPlanner = HostOperationsSource & DeploymentSource & FileLinesCheck;

/** A deployment's history in this page. */
export interface History extends DeploymentCommands {
  /** Its queries: one of a table that nothing has landed in says so by the table's own name. */
  readonly queries: QueryEngine;
}

export class HistoryDoor {
  readonly #host: HistoryHost;
  readonly #planner: HistoryPlanner;
  readonly #tables: TablesSource;
  readonly #databases: ProjectDatabases;
  /** By deployment, then by its model's text. */
  readonly #histories = new Map<string, Map<string, Promise<History>>>();

  constructor(host: HistoryHost, planner: HistoryPlanner, tables: TablesSource) {
    this.#host = host;
    this.#planner = planner;
    this.#tables = tables;
    this.#databases = new ProjectDatabases(host);
  }

  /** The history `deployment` of `model` is read from here, its database made when it is first asked for. */
  of(model: string, deployment: string): Promise<History> {
    let models = this.#histories.get(deployment);
    if (models === undefined) this.#histories.set(deployment, models = new Map());
    let history = models.get(model);
    if (history === undefined) {
      history = this.#opened(model, deployment);
      models.set(model, history);
      history.catch(() => models.delete(model));
    }
    return history;
  }

  /** `deployment`'s commands, where `model` has it keep a history a page reads; its database made at the first of them. */
  async commands(model: string, deployment: string): Promise<DeploymentCommands | undefined> {
    const { histories } = await this.#tables.landed(model);
    return histories[deployment] === undefined ? undefined : { run: async (command) => (await this.of(model, deployment)).run(command) };
  }

  async #opened(model: string, deployment: string): Promise<History> {
    const { databaseType, data } = this.#host;
    // asked before any run: a run of its queries asks the planner nothing
    const { tables, histories } = await this.#tables.landed(model);
    const database = histories[deployment];
    if (database === undefined) throw new Error(`the deployment ${deployment} keeps no history a page reads`);
    const name = `__history_${sha256Hex(database).slice(0, 16)}`;
    const [open, use, close] = await this.#planner.hostOperations(databaseType,
      (['open', 'use', 'close'] as const).map((step) => ({ op: 'ownDatabase', step, name })));
    if (open === undefined || use === undefined || close === undefined) throw new Error("a history's database lacks an operation");
    const lands = tables.filter((t) => !t.accessPoint && t.on.includes(deployment));
    const { held } = await inRun("a deployment's history", () =>
      this.#databases.engineFor(name, { name, open, use, close }, this.#host.engine, undefined, { own: true }));
    const engine = held!;
    const tab: PageDuckDb = { engine: { databaseType, exclusive: (work) => engine.exclusive(work) }, data };
    return {
      queries: named(engine, deployment, lands),
      run: (command) => commandInTab(tab, this.#planner, model, deployment, command),
    };
  }
}

/** The table a history records its batches in (HistoryPlanner.METADATA), which `|metadata` reads: made by the first of them. */
const RECORD = 'batch_metadata';

/** `engine`, where DuckDB's refusal of a table it lacks, one `deployment` lands (`lands`), says that nothing has landed in
 *  it yet: the first load or refresh makes it. */
function named(engine: QueryEngine, deployment: string, lands: readonly { readonly of: string; readonly name: string }[]): QueryEngine {
  const said = <T>(asked: Promise<T>): Promise<T> => asked.catch((e: unknown) => {
    const table = e instanceof QueryError ? /Table with name (.+?) does not exist/.exec(e.message)?.[1]?.toLowerCase() : undefined;
    const lacks = table === RECORD ? [deployment] : lands.filter((t) => t.name.toLowerCase() === table).map((t) => `${t.of}.${t.name}`);
    if (lacks.length === 0) throw e;
    throw new QueryError(`${lacks.join(' or ')} holds nothing yet: no load or refresh of ${deployment} has landed in it. ${IN_THIS_TAB}`,
      (e as QueryError).sql, { cause: e });
  });
  return {
    name: engine.name,
    execute: (...args) => said(engine.execute(...args)),
    stream: (...args) => said(engine.stream(...args)),
    run: (...args) => said(engine.run(...args)),
    close: () => engine.close(),
  };
}
