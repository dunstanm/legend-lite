// What a runtime runs on (src/runtime-connections.ts; docs/ONE_CONNECTION_DESK_2026_10_28.md step 5): each store a
// runtime binds and its connection, read from the model's elements -- a pointer followed -- or refused by name.

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { runtimeConnections, runtimesOf } from '../src/runtime-connections.ts';

const connection = (name: string, value: unknown): unknown => ({ _type: 'connection', package: 'p', name, connectionValue: value });
const relational = (databaseType: string, spec: unknown, auth: unknown = { _type: 'test' }): unknown =>
  ({ _type: 'RelationalDatabaseConnection', databaseType, datasourceSpecification: spec, authenticationStrategy: auth });
const runtime = (name: string, bindings: readonly (readonly [string, string])[]): unknown => ({
  _type: 'runtime', package: 'p', name,
  runtimeValue: {
    _type: 'engineRuntime', connectionStores: [], mappings: [],
    connections: bindings.map(([store, conn]) => ({
      store: { path: store }, storeConnections: [{ id: 'c', connection: { _type: 'connectionPointer', connection: conn } }],
    })),
  },
});

const elements = [
  connection('Duck', relational('DuckDB', { _type: 'duckDB' })),
  connection('Status', relational('DuckDB', { _type: 'duckDB' })),
  runtime('InTab', [['s::DB', 'p::Duck'], ['s::World', 'p::Status']]),
  runtime('Dangling', [['s::DB', 'p::Gone']]),
];

describe('what a runtime runs on', () => {
  it("reads each store's connection", () => {
    assert.deepEqual(runtimeConnections(elements, 'p::InTab'), [
      { store: 's::DB', connection: 'p::Duck', databaseType: 'DuckDB' },
      { store: 's::World', connection: 'p::Status', databaseType: 'DuckDB' },
    ]);
  });

  it('refuses, by name, a runtime the model lacks and a connection it lacks', () => {
    assert.throws(() => runtimeConnections(elements, 'p::Nope'), /the model declares no runtime p::Nope/);
    assert.throws(() => runtimeConnections(elements, 'p::Dangling'), /binds s::DB to p::Gone, which the model does not declare/);
  });

  it('says what every runtime runs on, or why it cannot run', () => {
    const all = runtimesOf(elements);
    assert.deepEqual([...all.keys()], ['p::InTab', 'p::Dangling']);
    assert.deepEqual(all.get('p::InTab'), { connections: runtimeConnections(elements, 'p::InTab') });
    const dangling = all.get('p::Dangling');
    assert.ok(dangling instanceof Error && /p::Gone/.test(dangling.message));
  });
});
