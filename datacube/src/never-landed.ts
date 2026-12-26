// A DATABASE'S REFUSAL OF A DATASET NOTHING HAS LANDED IN YET, said by the dataset's name: Postgres's own words name a table
// that the model's author never wrote. For a grid whose rows are outside the page.

import { nothingLanded } from '../../engine-client/src/nothing-landed.ts';
import type { LitePlanner } from './lite-planner.ts';

/** `e` said by the dataset of `model` that lands on `runtime`; undefined where `e` says anything else. */
export async function neverLanded(e: unknown, module: LitePlanner, model: string, runtime: string): Promise<Error | undefined> {
  const table = e instanceof Error ? /relation "(?:[^"]*\.)?([^".]+)" does not exist/.exec(e.message)?.[1] : undefined;
  if (table === undefined) return undefined;
  const lands = (await module.tables(model)).filter((t) => !t.accessPoint && t.on.includes(runtime));
  const said = lands.length === 0 ? undefined : nothingLanded(table, runtime, lands);
  return said === undefined ? undefined : new Error(said, { cause: e });
}
