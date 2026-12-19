// THE DOOR TO A DEEPHAVEN SERVER (docs/DEEPHAVEN_RUN_SIDE_2026_11_16.md §8; main's app rule, 2026-11-17: an app
// reaches the run side through its doors alone, //tools/deps:app_runs_test). The engine is the run side's and takes no
// planner (deephaven-engine.ts): an app asks the planner for a plan and hands the plan to the engine. What an app needs
// here: the server signed in to, its live reader on the server's own library (deephaven-api.ts, this door's vendor
// load). An app names the engine's type as this door hands it (`Awaited<ReturnType<typeof openDeephaven>>`), as main's
// apps name the tab DuckDB's. (The check of what the server holds when a runtime connects is the landing's phase 4:
// 2026-12-18, phase 3's first unit.)

import { DeephavenEngine, type DeephavenEngineOptions } from '../deephaven-engine.ts';
import type { DeephavenServer } from '../deephaven.ts';
import { deephavenApi } from './deephaven-api.ts';

/** The Deephaven server at `server.url`, signed in to: its live reader on the library the server serves. */
export function openDeephaven(server: DeephavenServer, options: Omit<DeephavenEngineOptions, 'live'> = {}): Promise<DeephavenEngine> {
  return DeephavenEngine.open(server, { ...options, live: deephavenApi(server.url) });
}
