// A SERVER'S MATERIALIZED VIEWS, READ (//datacube:deephaven_views_test;
// docs/designs/2026-12-24-materialized-views-and-availability.md, "The tab and Deephaven"): the page holds the test's
// model with the WebAssembly planner and a session of its own on the server, never the loader's, and answers the driver
// (views.mjs): a query's rows on the runtime bound to the server, and what the check on connect finds missing.

import { DeephavenSession, type DeephavenServer } from '../../../engine-client/src/deephaven.ts';
import { LiveClient, type Followed, type FollowedRows } from '../../../engine-client/src/deephaven-live.ts';
import { deephavenApi } from '../../../engine-client/src/doors/deephaven-api.ts';
import { followedTable } from '../../../engine-client/src/deephaven-rows.ts';
import { checkHeld, DeephavenNotHeld, heldTablesOf } from '../../../engine-client/src/deephaven-held.ts';
// @ts-ignore the module's runtime, served beside the page from //wasm:planner
import { load } from './wasm-gc-module-runtime.js';
import { plannedHeld } from './held-plan.ts';

const RUNTIME = 't::OnServer';
const sleep = (ms: number): Promise<void> => new Promise((r) => setTimeout(r, ms));

const views: {
  ready: boolean;
  setupError?: string;
  /** A query's rows on the runtime, its first snapshot, each value as text. */
  rows?: (query: string) => Promise<string[][]>;
  /** The check on connect over what the runtime's server must hold: each table it finds missing, and why. */
  missing?: () => Promise<{ table: string; deployment: string; why: string }[]>;
  /** Every table the check on connect asks the server for. */
  asked?: () => string[];
} = { ready: false };
(window as unknown as { __views: typeof views }).__views = views;

try {
  const config = await (await fetch('config.json')).json() as { url: string; psk: string };
  const server: DeephavenServer = {
    url: config.url,
    signIn: { type: 'io.deephaven.authentication.psk.PskAuthenticationHandler', token: config.psk },
  };
  const model = await (await fetch('model.pure')).text();
  const teavm = await load('classes.wasm', { stackDeobfuscator: { enabled: false } });
  const exports = teavm.exports as {
    holdModelOrError(model: string): string;
    queryParseOrError(request: string): string;
    queryPlanHeldOrError(handle: number, request: string): string;
    deephavenOrError(op: string, args: string): string;
  };
  const held = exports.holdModelOrError(model);
  if (!held.startsWith('OK\n')) throw new Error(`the model did not compile: ${held.replace(/\n/g, ' | ')}`);
  const handle = Number(held.slice(3));
  const session = await DeephavenSession.open(server);
  const live = await LiveClient.open(server, (why) => { views.setupError ??= `the live reader ended: ${why}`; },
    deephavenApi(server.url));
  const tables = () => heldTablesOf(exports.deephavenOrError('holds', JSON.stringify({ model, runtime: RUNTIME })));

  views.rows = async (query) => {
    const plan = plannedHeld(exports, handle, query, RUNTIME);
    const kept = await session.keepAlive(plan);
    try {
      const name = await session.publishKept(kept.exportId);
      let first: string[][] | null = null;
      let failed: unknown = null;
      const followed: Followed = await live.follow(name, (r: FollowedRows) => {
        try {
          const table = followedTable(r, plan, 0, 0);
          first ??= Array.from({ length: table.rowCount }, (_, i) => table.columns.map((c) => String(c.values[i])));
        } catch (e) {
          failed ??= e;
        }
      }, (e) => { failed ??= e; });
      for (let i = 0; i < 200 && first === null && failed === null; i++) await sleep(50);
      followed.close();
      if (failed !== null) throw failed;
      if (first === null) throw new Error(`no rows in 10 s for ${query}`);
      return first;
    } finally {
      kept.release();
    }
  };
  views.asked = () => tables().map((t) => t.table);
  views.missing = async () => {
    const refused = await checkHeld(tables(), (table) => session.keepAlive(table)).then(() => null, (e: unknown) => e);
    if (refused === null) return [];
    if (!(refused instanceof DeephavenNotHeld)) throw refused;
    return refused.missing.map((m) => ({ table: m.table, deployment: m.deployment, why: m.why }));
  };
  views.ready = true;
} catch (e) {
  views.setupError = String((e as Error)?.stack ?? e);
}
