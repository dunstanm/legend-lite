// THE DOOR TO THE HISTORIES A PAGE'S OWN DUCKDB KEEPS: each DuckDB database a deployment's connection names for its history
// is a database of its own inside the page's, made by the planner's host operations and kept for the page's life. As on a
// server, two deployments of one database share it and an edited model finds the rows loaded before; no other history,
// nor a project's Data rows, is in it. A deployment's commands (doors/deployment.ts) and queries run on its connection.

import type { FileSink } from '../model-data.ts';
import type { HostOperationsSource, TablesSource } from '../planner-sources.ts';
import { ProjectDatabases, type ProjectHost } from '../project-data.ts';
import { QueryError, type QueryEngine } from '../query-engine.ts';
import { inRun } from '../run-frame.ts';
import { sha256Hex } from '../sha256.ts';
import { IN_THIS_TAB, type PageDuckDb } from './deployment.ts';

/** The page's DuckDB as its histories need it: its connections, and where a file's bytes go in. */
export interface HistoryHost extends ProjectHost {
  readonly engine: QueryEngine;
  readonly data: Pick<FileSink, 'registerFileBuffer' | 'dropFile'>;
}

/** A deployment's history in this page. */
export interface History {
  /** Its queries: one of a table that nothing has landed in says so by the table's own name. */
  readonly queries: QueryEngine;
  /** Where its commands run (commandInTab). */
  readonly commands: PageDuckDb;
}

export class HistoryDoor {
  readonly #host: HistoryHost;
  readonly #planner: HostOperationsSource & TablesSource;
  readonly #databases: ProjectDatabases;
  /** By deployment, then by its model's text. */
  readonly #histories = new Map<string, Map<string, Promise<History>>>();

  constructor(host: HistoryHost, planner: HostOperationsSource & TablesSource) {
    this.#host = host;
    this.#planner = planner;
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

  async #opened(model: string, deployment: string): Promise<History> {
    const { databaseType, data } = this.#host;
    // asked before any run: a run of its queries asks the planner nothing
    const { tables, histories } = await this.#planner.landed(model);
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
    return {
      queries: named(engine, deployment, lands),
      commands: { engine: { databaseType, exclusive: (work) => engine.exclusive(work) }, data },
    };
  }
}

/** `engine`, where DuckDB's refusal of a table it lacks, one `deployment` lands (`lands`), says that nothing has landed in
 *  it yet: the first load or refresh makes it. */
function named(engine: QueryEngine, deployment: string, lands: readonly { readonly of: string; readonly name: string }[]): QueryEngine {
  const said = <T>(asked: Promise<T>): Promise<T> => asked.catch((e: unknown) => {
    const table = e instanceof QueryError ? /Table with name (.+?) does not exist/.exec(e.message)?.[1]?.toLowerCase() : undefined;
    const lacks = lands.filter((t) => t.name.toLowerCase() === table).map((t) => `${t.of}.${t.name}`);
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
