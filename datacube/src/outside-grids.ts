// THE GRIDS WHOSE ROWS ARE IN A DATABASE OUTSIDE THE PAGE, by each road, made here and fetched as one: a file of each would
// cut the page's start into more pieces, and make it larger for every page.

import { LiteServer } from '../../engine-client/src/doors/lite-server.ts';
import { runsOnServer } from '../../engine-client/src/doors/server-deployment.ts';
import { WasmGrammar } from '../../engine-client/src/legend/wasm-grammar.ts';
import { hostOf } from '../../engine-client/src/receipt.ts';
import type { LitePlanner } from './lite-planner.ts';
import { RoadGrids } from './road-grids.ts';

export { WarehouseGrids } from './warehouse-grids.ts';

/** Those through lite's server at `url`. */
export function serverGrids(module: LitePlanner, url: string): RoadGrids {
  const at = url.replace(/\/+$/, '');
  return new RoadGrids(module, runsOnServer(new LiteServer(`${at}/api`), new WasmGrammar(module.port)), `through lite's server at ${hostOf(at)}`);
}
