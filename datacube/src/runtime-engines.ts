// WHERE A GRID'S ROWS RUN, by its runtime (docs/ONE_CONNECTION_DESK_2026_10_28.md step 5): from a model's elements,
// what each of its runtimes runs on (runtime-connections.ts `runtimesOf`) -- one a source has made live in this tab on
// the live engine (live-in-tab.ts); any other on the tab's DuckDB, as the page plans and runs every grid
// (services/browser.ts). This code is a chunk of its own, fetched with the first model the page reads. A runtime on a
// server of its own is routed here when that server lands (docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md, phase 3).

import type { GridRows } from './app/services.ts';
import { liveRows, type LiveSource } from './live-in-tab.ts';
import { runtimesOf } from './runtime-connections.ts';

export interface RuntimeEnginesOptions {
  /** The runtimes sources have made live in this tab (services/browser.ts `live.serve`), by their path. */
  readonly served: ReadonlyMap<string, LiveSource>;
}

/** A model's runtimes, read: a grid's rows where its runtime runs elsewhere than on the tab's DuckDB; undefined where it
 *  runs there. A runtime the model does not declare, or cannot run (runtime-connections.ts), is refused by name. */
export type ModelEngines = (model: string, runtime: string) => GridRows | undefined;

export class RuntimeEngines {
  readonly #o: RuntimeEnginesOptions;

  constructor(o: RuntimeEnginesOptions) {
    this.#o = o;
  }

  /** What each runtime of a model with these `elements` runs on. */
  read(elements: readonly unknown[]): ModelEngines {
    const runtimes = runtimesOf(elements);
    return (model, runtime) => {
      const on = runtimes.get(runtime);
      if (on === undefined) throw new Error(`the model declares no runtime ${runtime}`);
      if (on instanceof Error) throw on;
      const source = this.#o.served.get(runtime);
      return source === undefined ? undefined : liveRows(source, model);
    };
  }
}
