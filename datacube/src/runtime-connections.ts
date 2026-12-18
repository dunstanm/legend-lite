// WHAT A RUNTIME RUNS ON (docs/ONE_CONNECTION_DESK_2026_10_28.md, step 5): read from the model's elements, which DataCube
// reads before it asks for a grid's rows (a saved query's data space, a class's tree) -- knowledge, never a question of
// its own. A runtime binds each store to a connection, by name (or written in place); a connection says its database
// type, lite's own words among them as lite's own JSON (D1). Every runtime runs in the tab today (runtime-engines.ts:
// on the live engine where a source has made its stores live, else on the tab's DuckDB); a runtime on a server of its
// own is read here when that server lands (docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md, phase 3).

/** One store a runtime binds, and the connection it binds it to. */
export interface StoreConnection {
  readonly store: string;
  /** The connection's path, or `''` for one written in place in the runtime. */
  readonly connection: string;
  /** Its database type (a relational connection's), or the connection's own kind (a model's JSON connection: its
   *  `_type`). */
  readonly databaseType: string;
}

type Json = Readonly<Record<string, unknown>>;

const isObject = (v: unknown): v is Json => typeof v === 'object' && v !== null && !Array.isArray(v);
const list = (v: unknown): readonly unknown[] => (Array.isArray(v) ? v : []);
const pathOf = (e: Json): string => (typeof e['package'] === 'string' && e['package'] !== ''
  ? `${e['package']}::${String(e['name'])}` : String(e['name']));

/** Every store `runtime` binds and its connection; a runtime or a connection the elements lack is refused by name. */
export function runtimeConnections(elements: readonly unknown[], runtime: string): readonly StoreConnection[] {
  const found = elements.find((e): e is Json => isObject(e) && e['_type'] === 'runtime' && pathOf(e) === runtime);
  if (found === undefined) throw new Error(`the model declares no runtime ${runtime}`);
  const value = found['runtimeValue'];
  if (!isObject(value)) throw new Error(`the runtime ${runtime} has no value`);
  const out: StoreConnection[] = [];
  // a store's connections (`connections: [ store: [ id: connection ] ]`)
  for (const sc of list(value['connections'])) {
    if (!isObject(sc) || !isObject(sc['store'])) continue;
    const store = String(sc['store']['path']);
    for (const ic of list(sc['storeConnections'])) {
      if (isObject(ic)) out.push(connectionOf(elements, runtime, store, ic['connection']));
    }
  }
  // a connection's stores (`connectionStores: [ connection: [ store, ... ] ]`)
  for (const cs of list(value['connectionStores'])) {
    if (!isObject(cs)) continue;
    for (const sp of list(cs['storePointers'])) {
      if (isObject(sp)) out.push(connectionOf(elements, runtime, String(sp['path']), cs['connectionPointer']));
    }
  }
  return out;
}

/** The connection `value` binds `store` to: a pointer followed to the model's connection, or one written in place. */
function connectionOf(elements: readonly unknown[], runtime: string, store: string, value: unknown): StoreConnection {
  if (!isObject(value)) throw new Error(`the runtime ${runtime} binds ${store} to no connection`);
  let path = '';
  let connection: Json = value;
  if (value['_type'] === 'connectionPointer') {
    path = String(value['connection']);
    const element = elements.find((e): e is Json => isObject(e) && e['_type'] === 'connection' && pathOf(e) === path);
    if (element === undefined || !isObject(element['connectionValue'])) {
      throw new Error(`the runtime ${runtime} binds ${store} to ${path}, which the model does not declare`);
    }
    connection = element['connectionValue'];
  }
  if (connection['_type'] !== 'RelationalDatabaseConnection') {
    return { store, connection: path, databaseType: String(connection['_type']) };
  }
  return { store, connection: path, databaseType: String(connection['databaseType']) };
}

/** What a runtime runs on: each store's connection. */
export interface RuntimeOn {
  readonly connections: readonly StoreConnection[];
}

/** What every runtime the elements declare runs on, by its path -- or why it cannot run, said when its rows are asked. */
export function runtimesOf(elements: readonly unknown[]): ReadonlyMap<string, RuntimeOn | Error> {
  const out = new Map<string, RuntimeOn | Error>();
  for (const e of elements) {
    if (!isObject(e) || e['_type'] !== 'runtime') continue;
    const runtime = pathOf(e);
    try {
      out.set(runtime, { connections: runtimeConnections(elements, runtime) });
    } catch (error) {
      out.set(runtime, error instanceof Error ? error : new Error(String(error)));
    }
  }
  return out;
}
