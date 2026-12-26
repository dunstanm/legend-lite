// A DATABASE'S REFUSAL OF A DATASET NOTHING HAS LANDED IN YET, said by the dataset's name: Postgres's own words name a table
// that the model's author never wrote. Snowflake has one wording for what is not there and what a person may not read, and
// the same for a schema, so there both are said. For a grid whose rows are outside the page.

import { nothingLanded } from '../../engine-client/src/nothing-landed.ts';
import type { LitePlanner } from './lite-planner.ts';

/** `e` said by the dataset of `model` that lands on `runtime`; undefined where `e` says anything else. */
export async function neverLanded(e: unknown, module: LitePlanner, model: string, runtime: string): Promise<Error | undefined> {
  const words = e instanceof Error ? e.message : '';
  const postgres = /relation "(?:[^"]*\.)?([^".]+)" does not exist/.exec(words);
  const snowflake = /(Object|Schema) '(?:[^']*\.)?([^'.]+)' does not exist or not authorized/.exec(words);
  if (postgres === null && snowflake === null) return undefined;
  const lands = (await module.tables(model)).filter((t) => !t.accessPoint && t.on.includes(runtime));
  if (lands.length === 0) return undefined;
  const said = nothingLanded(postgres ? postgres[1] : snowflake![1] === 'Schema' ? undefined : snowflake![2], runtime, lands);
  return said === undefined ? undefined : new Error(postgres ? said : `${said} Or you may not read it. Snowflake says: ${words}`, { cause: e });
}
