// EACH GRID'S BASE A `let` ON THE DESK'S SERVER (phase 5 of docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md, its third unit,
// over its second: docs/designs/2026-12-18-deephaven-landing-phase-5.md, approach point 1): the cube's and the board's
// pages run each grid's queries as DataCube's grids on a Deephaven runtime run theirs (src/deephaven-grids.ts
// `OnServer`): the model's planner and the grid's reader, each query's base -- its source and calculated columns,
// query.ts `sourceWithDerived` -- read as a `let` (`letBased`), which the planner keeps on Deephaven as a statement of
// its own: made once on the session, read by every query, grid and chart over it (the engine's counts: `bases`,
// `reads`). The line's bases' runner (server-base.ts) is not ported.

import type { Lambda } from '../../../pure-protocol/src/index.ts';
import { letBased } from '../../src/deephaven-grids.ts';
import { sourceWithDerived } from '../../src/query.ts';
import { PlanAndRun, localHost, type QueryRunner, type RunWindow } from '../../src/runner.ts';
import type { CubeSnapshot } from '../../src/snapshot.ts';

/** `query` as the grid sends it: its base, `snapshot`'s, read as a `let` (deephaven-grids.ts OnServer `#based`). */
const based = (query: Lambda, snapshot: CubeSnapshot): Lambda => letBased(query, sourceWithDerived(snapshot).node);

/**
 * A grid's runner on the server: DataCube's door (runner.ts PlanAndRun over `localHost`: the model's planner and the
 * grid's reader), each query of its rows handed to it with its base read as a `let`; what else it asks (a relation's
 * type) asked as written, as OnServer's is. It runs nothing of its own: each method is the door's, the query based.
 */
export class BasedRun extends PlanAndRun {
  override readonly window: RunWindow | undefined;

  constructor(...[planner, engine]: Parameters<typeof localHost>) {
    super(localHost(planner, engine));
    // the door's own window over the same host (PlanAndRun's), handed the query based
    const door = new PlanAndRun(this.host).window;
    this.window = door === undefined ? undefined
      : (query, snapshot, window, signal) => door(based(query, snapshot), snapshot, window, signal);
  }

  override run(...[query, snapshot, scope, signal]: Parameters<QueryRunner['run']>): ReturnType<QueryRunner['run']> {
    return super.run(based(query, snapshot), snapshot, scope, signal);
  }

  override stream(...[query, snapshot, onChunk, signal]: Parameters<QueryRunner['stream']>): Promise<void> {
    return super.stream(based(query, snapshot), snapshot, onChunk, signal);
  }

  override compile(...[query, snapshot, signal]: Parameters<QueryRunner['compile']>): Promise<void> {
    return super.compile(based(query, snapshot), snapshot, signal);
  }
}
