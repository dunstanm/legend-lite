// THE TRADING DESK'S PAGE, WRITTEN as it is opened (desk.ts), what it starts on being the market's to say: its sources
// typed by the compiler, and its first symbol, its watchlist and the like read from the rows as they are then, wherever
// DataCube runs them, on the context of its data space it is written for.

import type { PageDocument } from '../../../src/page-document.ts';
import { runOn } from '../../../src/run-on.ts';
import { localHost } from '../../../src/runner.ts';
import type { PageAsked } from '../../live-desk.ts';
import { DESK_SPACE } from './model.ts';
import { deskPage, type MarketValues, type SourceTypes } from './screens.ts';

/** The desk, written on `context` (absent: the data space's default). */
export async function written({ services, model, context }: PageAsked): Promise<PageDocument> {
  const text = await model();
  // the project's elements first: what the context's runtime runs on is read with them
  const on = contextOf(await services.engine.reading.elements(text), context);
  const rows = services.engine.rows(text, on.runtime);
  try {
    const typer = rows.runner ?? rows.planner;
    const parsed = (query: string) => typer.parse(`|${query}`);
    const types: SourceTypes = async (query) => (await typer.relationType(await parsed(query)))
      .map((c) => ({ name: c.name, type: c.type }));
    const values: MarketValues = async (query) => {
      const lambda = await parsed(query);
      // planned and run by DataCube's runner, a door (runner.ts): the rows' own host, or one over their planner and engine
      const host = rows.runner !== undefined ? rows.runner.host : localHost(rows.planner, rows.engine);
      const table = (await host.planAndRun(lambda, 1)).rows;
      const column = table.columns[0];
      return column === undefined ? [] : [...column.values].filter((v) => v !== null && v !== undefined).map(String);
    };
    return runOn(await deskPage(types, values), DESK_SPACE, on.name);
  } finally {
    rows.planner?.dispose?.();
  }
}

/** The desk's data space's context named `context` (absent: its default), and its runtime, as the elements declare it. */
function contextOf(elements: readonly unknown[], context: string | undefined): { readonly name: string; readonly runtime: string } {
  const space = elements.find((e) => {
    const o = e as { _type?: unknown; package?: unknown; name?: unknown };
    return o._type === 'dataSpace' && `${String(o.package)}::${String(o.name)}` === DESK_SPACE;
  }) as { defaultExecutionContext?: string; executionContexts?: readonly { name: string; defaultRuntime?: { path: string } }[] } | undefined;
  if (space === undefined) throw new Error(`the desk's model declares no data space ${DESK_SPACE}`);
  const name = context ?? space.defaultExecutionContext;
  const runtime = space.executionContexts?.find((c) => c.name === name)?.defaultRuntime?.path;
  if (name === undefined || runtime === undefined) throw new Error(`${DESK_SPACE} has no execution context '${name ?? ''}' with a runtime`);
  return { name, runtime };
}
