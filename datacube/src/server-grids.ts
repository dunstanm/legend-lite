// A GRID'S ROWS THROUGH LITE'S SERVER (docs/designs/2026-12-26-query-from-anywhere.md): each query sent as Pure with its
// model, planned and run there in the database as the person who asks, typed rows answered. The page's own planner types
// a grid's columns, refuses what no grid runs before anything is sent, and shows the SQL: the server's compiler is the
// same one. A deployment's load, refresh and deploy are asked of it too. Fetched when a model whose rows are reached so is first read.

import type { DeploymentCommands } from '../../engine-client/src/doors/history.ts';
import { LiteServer } from '../../engine-client/src/doors/lite-server.ts';
import { commandOnServer } from '../../engine-client/src/doors/server-deployment.ts';
import { WasmGrammar } from '../../engine-client/src/legend/wasm-grammar.ts';
import { nothingLanded } from '../../engine-client/src/nothing-landed.ts';
import { typedByPlan } from '../../engine-client/src/query-engine.ts';
import { hostOf, type Receipt } from '../../engine-client/src/receipt.ts';
import type { Plan } from '../../engine-client/src/relation-type.ts';
import type { ResultTable, Scalar } from '../../engine-client/src/result.ts';
import type { Lambda } from '../../pure-protocol/src/index.ts';
import type { GridRows } from './app/services.ts';
import type { LitePlanner } from './lite-planner.ts';
import type { ModelOptions } from './planner.ts';
import { callsLibrary, loadLibrary, withLibrary } from './pure-library.ts';
import { PlanAndRun, QueryFailure } from './runner.ts';

export class ServerGrids {
  readonly #module: LitePlanner;
  readonly #url: string;
  readonly #server: LiteServer;
  /** The planners of the models read here, by how each is read and its text: a page's grids over one share it. */
  readonly #planners = new Map<string, Map<string, LitePlanner>>();

  constructor(module: LitePlanner, url: string) {
    this.#module = module;
    this.#url = url.replace(/\/+$/, '');
    this.#server = new LiteServer(`${this.#url}/api`);
  }

  /** The rows of a grid over `model` on `runtime`, whose database is a `database`. */
  rows(database: string, model: string, runtime: string, how: ModelOptions = {}): Extract<GridRows, { readonly runner: object }> {
    const planner = this.#planner(model, runtime, how);
    const receipt: Receipt = { plane: 'engine', where: `${database}, through lite's server at ${hostOf(this.#url)}` };
    const planAndRun = async (query: Lambda, epoch: number, signal?: AbortSignal): Promise<{ plan: Plan; rows: ResultTable }> => {
      let plan: Plan | undefined;
      try {
        plan = await planner.plan(query, signal);
        const text = callsLibrary(query) ? withLibrary(model, await loadLibrary()) : model;
        const started = performance.now();
        const answer = await this.#server.queryRun(text, planner.sent(query), runtime, {}, signal);
        return { plan, rows: typedByPlan({
          columns: answer.columns.map((c, i) => ({ name: c.name, values: answer.rows.map((r) => r[i] as Scalar) })),
          rowCount: answer.rows.length, epoch, elapsedMs: performance.now() - started, receipt,
        }, plan) };
      } catch (e) {
        if (signal?.aborted) throw e;
        throw new QueryFailure(await this.#empty(e, model, runtime) ?? e, query, plan?.sql);
      }
    };
    return {
      capped: true,
      runner: new PlanAndRun({
        name: "plan+lite's server",
        planner,
        planAndRun,
        stream: async (query, epoch, onChunk, signal) => { onChunk((await planAndRun(query, epoch, signal)).rows); },
      }),
    };
  }

  /** What a person asks of `deployment` of `model` beside its queries, run there as they are. */
  commands(model: string, deployment: string): DeploymentCommands {
    return { run: (command) => commandOnServer(this.#server, new WasmGrammar(this.#module.port), model, deployment, command) };
  }

  /** Postgres's refusal `e` of a table that nothing has landed in yet, said by the dataset's name. */
  async #empty(e: unknown, model: string, runtime: string): Promise<Error | undefined> {
    const table = e instanceof Error ? /relation "(?:[^"]*\.)?([^".]+)" does not exist/.exec(e.message)?.[1] : undefined;
    if (table === undefined) return undefined;
    const lands = (await this.#module.tables(model)).filter((t) => !t.accessPoint && t.on.includes(runtime));
    const said = lands.length === 0 ? undefined : nothingLanded(table, runtime, lands);
    return said === undefined ? undefined : new Error(said, { cause: e });
  }

  #planner(model: string, runtime: string, how: ModelOptions): LitePlanner {
    const { overLibrary } = how;
    const key = JSON.stringify([runtime, how.mapping, how.enumerations, overLibrary !== undefined]);
    let of = this.#planners.get(key);
    if (of === undefined) this.#planners.set(key, of = new Map());
    let planner = of.get(model);
    if (planner === undefined) {
      of.set(model, planner = this.#module.withModel(overLibrary ? withLibrary(model, overLibrary.library) : model, runtime, how));
    }
    return planner;
  }
}
