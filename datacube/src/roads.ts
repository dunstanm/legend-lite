// THE PAGE'S ROAD TO A DATABASE OUTSIDE IT (docs/decisions/roads-rule.md), decided here alone, from the page's settings:
// what a grid there runs by (runtime-engines.ts), and what a person who chooses one is told.

import type { Roads } from './app/services.ts';
import { runtimesOf } from './runtime-connections.ts';

/** The page's road to a `database` outside it: lite's server at `url`; or why it has none. */
export type Road = { readonly url: string; readonly why?: undefined } | { readonly url?: undefined; readonly why: string };

/** The road `roads` says for a `database`, else the only one the page has. A page that has two and does not say which has
 *  none: lite never picks. */
export function roadTo(database: string, { legendLite, warehouse, by }: Roads): Road {
  const none = (why: string): Road => ({ why: `${database} is not reached from this page: ${why}` });
  const said = by[database];
  if (said !== undefined && said !== 'server' && said !== 'warehouse') {
    return none(`config.json's roads say '${said}', and it goes by 'server' or by 'warehouse'`);
  }
  if (said === undefined && legendLite && warehouse) {
    return none("config.json names both lite's server (legendLite) and lite's warehouse (warehouse), and its roads do not say which one to go by");
  }
  if (said === 'warehouse' || (said === undefined && !legendLite && warehouse)) {
    return none("through lite's warehouse a page opens the database's own tables, and no project's yet; it needs lite's server (config.json legendLite)");
  }
  if (!legendLite) return none("it goes through lite's server, and config.json names none (legendLite)");
  return { url: legendLite };
}

/** The database `path` of a model with these `elements` runs in, a runtime or a deployment, as a person reads it, and why
 *  nothing opens there. A runtime that runs in this page says no database, nor does a host that has no `roads`: it runs its
 *  grids itself. */
export function whereRuns(elements: readonly unknown[], roads: Roads | undefined): (path: string) => { readonly on?: string; readonly why?: string } {
  if (roads === undefined) return () => ({});
  const runtimes = runtimesOf(elements);
  return (path) => {
    const at = runtimes.get(path);
    if (at === undefined || at instanceof Error) return {};
    if (at.engine.kind === 'reached') {
      const { why } = roadTo(at.engine.database, roads);
      return why === undefined ? { on: `${at.engine.database}, through lite's server` } : { why };
    }
    return at.loads === undefined ? {} : { on: [...new Set(at.connections.map((c) => c.databaseType))].join(', ') };
  };
}
