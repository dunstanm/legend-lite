// WHAT A DEEPHAVEN SESSION SENDS IS THE PLAN'S (docs/designs/2026-12-17-deephaven-statement-request.md; the user's
// ruling of 2026-11-16, docs/DEEPHAVEN_PLAN_2026_10_22.md): every request the session sends is one the plan declares --
// its statement's request, its target's session requests -- byte for byte, only the places it lists filled with the
// session's export ids; a table the session holds is not made again, and one let go past its keep is; a table held
// otherwise than its store declares is refused by name (DH16); a result's rows are read by the plan's declared ticket
// and by lite's own reader; a plan whose statement carries no request is refused by name, its text never sent -- and an
// engine that sends text refuses, by name, a plan that carries one. A capturing stand-in for the server (no Deephaven
// here: the real-server lanes read one), under Node's run frame (frameKept): a send outside a run would be refused by
// the session's own send.

import assert from 'node:assert/strict';
import { before, describe, it } from 'node:test';

import { readFileSync } from 'node:fs';

import { Field, Int32, Schema, Table, Utf8, tableToIPC } from 'apache-arrow';

import { DeephavenMismatch, DeephavenSession } from '../src/deephaven.ts';
import { filled, planRequest } from '../src/deephaven-requests.ts';
import { deephavenRows } from '../src/deephaven-rows.ts';
import { DuckDbEngine, type ArrowishConnection } from '../src/duckdb.ts';
import { QueryError } from '../src/engine.ts';
import { carriedRequest, type CarriedRequest, type PlanRequest, type StatementRequest } from '../src/plan-request.ts';
import type { Plan } from '../src/relation-type.ts';
import { frameKept, inRun } from '../src/run-frame.ts';
import { WarehouseBinding, WarehouseEngine } from '../src/warehouse.ts';
import { runfileFromEnv } from '../../tools/js/runfiles.mts';
import { loadPlannerModule } from './planner.ts';
import { unplanned } from './unplanned.ts';

const MODEL = `###Relational
Database risk::Ref
(
  Table trades (id INTEGER PRIMARY KEY, desk VARCHAR(16) NOT NULL, qty BIGINT)
)
###Connection
RelationalDatabaseConnection risk::Conn
{
  store: risk::Ref;
  type: Deephaven;
  specification: Deephaven { host: 'localhost'; port: 8443; useTls: true; };
  auth: PreSharedKey { keyVaultReference: 'deephaven.psk'; };
}
###Runtime
Runtime risk::RT
{
  mappings: [];
  connections: [ risk::Ref: [ c: risk::Conn ] ];
}`;

const BATCH = 'io.deephaven.proto.backplane.grpc.TableService/Batch';
const RELEASE = 'io.deephaven.proto.backplane.grpc.SessionService/Release';
const DO_GET = 'arrow.flight.protocol.FlightService/DoGet';

/** An answer a 42.7 server sent to Arrow Flight's DoGet (test/deephaven/doget-answer.hex: three rows, one FlightData
 *  message a line), which the stand-in answers a read of rows with. */
const ROWS = readFileSync(runfileFromEnv('DOGET_ANSWER'), 'utf8').trim().split('\n')
  .map((hex) => Uint8Array.from(hex.match(/../g) ?? [], (b) => parseInt(b, 16)));

/** A protobuf length-delimited field. */
function lengthDelimited(number: number, bytes: Uint8Array): Uint8Array {
  const out = [(number << 3) | 2];
  let n = bytes.length;
  do {
    out.push((n & 0x7f) | (n > 0x7f ? 0x80 : 0));
    n >>>= 7;
  } while (n > 0);
  return Uint8Array.from([...out, ...bytes]);
}

/** A schema message whose columns are `columns`, each with its `deephaven:type`, as the server writes one. */
function schema(columns: readonly { readonly name: string; readonly type: string }[]): Uint8Array {
  const fields = columns.map((c) => new Field(c.name, c.type === 'java.lang.String' ? new Utf8() : new Int32(), true,
    new Map([['deephaven:type', c.type]])));
  const stream = tableToIPC(new Table(new Schema(fields)), 'stream');
  return stream.subarray(0, stream.length - 8);
}

/** One `ExportedTableCreationResponse` for an operation the batch does not export: made, naming its place. */
function madeAt(op: number): Uint8Array {
  const reference = Uint8Array.from([0x10, op * 2]);
  return Uint8Array.from([...lengthDelimited(1, reference), 0x10, 0x01]);
}

/** One `ExportedTableCreationResponse`: the export `id` made, with `columns`. */
function made(id: number, columns: readonly { readonly name: string; readonly type: string }[]): Uint8Array {
  const ticket = new Uint8Array(5);
  ticket[0] = 0x65;
  new DataView(ticket.buffer).setInt32(1, id, true);
  const reference = lengthDelimited(1, lengthDelimited(1, ticket));
  return Uint8Array.from([...lengthDelimited(1, reference), 0x10, 0x01, ...lengthDelimited(4, schema(columns))]);
}

/** A gRPC-web answer: each message framed, then the status trailer. */
function answer(messages: readonly Uint8Array[]): Response {
  const parts: number[] = [];
  for (const m of messages) {
    const head = new Uint8Array(5);
    new DataView(head.buffer).setUint32(1, m.length);
    parts.push(...head, ...m);
  }
  const trailer = new TextEncoder().encode('grpc-status: 0\r\n');
  const head = new Uint8Array(5);
  head[0] = 0x80;
  new DataView(head.buffer).setUint32(1, trailer.length);
  parts.push(...head, ...trailer);
  return new Response(Uint8Array.from(parts), { status: 200, headers: { authorization: 'Bearer t' } });
}

/** A request's message, its gRPC-web frame taken off. */
function unframed(body: Uint8Array): Uint8Array {
  return body.subarray(5);
}

/** A stand-in server: each request kept by its method; a batch answered as the server answers one, once for every
 *  operation -- an exported one naming its export, as `held` says the server holds each store's column (its
 *  declaration, unless told otherwise), any other naming its place; a read of rows answered with the recorded rows. */
function server(step: () => StatementRequest, held: (name: string, type: string) => string = (_n, t) => t) {
  const sent: { readonly method: string; readonly message: Uint8Array }[] = [];
  const fetcher = (async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    const method = url.slice(url.indexOf('/', 'https://'.length) + 1);
    const message = unframed(new Uint8Array(init!.body as ArrayBuffer | Uint8Array as ArrayBuffer));
    sent.push({ method, message });
    if (method === DO_GET) return answer(ROWS);
    if (method !== BATCH) return answer([]);
    const s = step();
    const ids = s.exports.map((e) => new DataView(message.buffer, message.byteOffset + e.at, 4).getInt32(0, true));
    const byOp = new Map(s.exports.map((e, i) => [e.op, { e, id: ids[i]! }]));
    return answer(Array.from({ length: s.answers }, (_x, op) => {
      const x = byOp.get(op);
      return x === undefined ? madeAt(op) : made(x.id, x.e.declared?.columns.map((c) => ({ name: c.name,
        type: held(c.column, c.type) })) ?? []);
    }));
  }) as typeof fetch;
  return { sent, fetcher };
}

describe('what a Deephaven session sends is the plan\'s', () => {
  let text: string;
  /** The request as the plan carries it, unread; and read, as the session reads it. */
  let carried: CarriedRequest;
  let request: PlanRequest;
  let step: StatementRequest;
  before(async () => {
    // the query planned as lite's API v1 plans one (query/parse, then query/plan), its answer's one statement
    const m = await loadPlannerModule() as unknown as {
      exports: { queryParseOrError(request: string): string; queryPlanOrError(request: string): string } };
    const parsed = m.exports.queryParseOrError(JSON.stringify({
      text: "#>{risk::Ref.trades}#->filter(x|$x.desk == 'FX')->select(~[id, desk])" }));
    assert.ok(parsed.startsWith('OK\n'), parsed);
    const query = (JSON.parse(parsed.slice(3)) as { query: unknown }).query;
    const a = m.exports.queryPlanOrError(JSON.stringify({ model: MODEL, query, runtime: 'risk::RT' }));
    assert.ok(a.startsWith('OK\n'), a);
    const root = (JSON.parse(a.slice(3)) as { plan: { root: { _type: string; sql: { statement: string; request?: unknown;
      sites?: unknown; target: { requests?: unknown } } } } }).plan.root;
    assert.equal(root._type, 'tdsResult');
    text = root.sql.statement;
    // the statement's text is the dialect's operations, the readable form: no document of steps, no bytes in it
    assert.deepEqual(Object.keys(JSON.parse(text) as object), ['ops', 'declared']);
    carried = carriedRequest(root.sql.request, root.sql.target.requests)!;
    request = planRequest(carried, "the plan's statement")!;
    step = request.statement;
  });

  it('runs under the run frame here, where a send outside a run is refused', () => {
    assert.equal(frameKept, true);
  });

  it('sends the request\'s bytes with its export ids in the places listed, and nothing else differs', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    const kept = await session.keepAlive({ request: carried });
    const batches = sent.filter((r) => r.method === BATCH);
    assert.equal(batches.length, 1);
    const ids = step.exports.map((_e, i) => i + 1);
    assert.deepEqual(batches[0]!.message, filled(step.bytes, step.exports.map((e, i) => ({ at: e.at, id: ids[i]! }))));
    // only the listed places differ from the planner's bytes
    const planned = Buffer.from(step.bytes, 'base64');
    const places = new Set(step.exports.flatMap((e) => [e.at, e.at + 1, e.at + 2, e.at + 3]));
    for (let i = 0; i < planned.length; i++) {
      if (!places.has(i)) assert.equal(batches[0]!.message[i], planned[i], `byte ${i}`);
    }
    // the store's read, exported for its check alone, is let go by the plan's declared release
    const requests = request.session;
    const releases = sent.filter((r) => r.method === RELEASE).map((r) => r.message);
    assert.deepEqual(releases, ids.slice(0, -1).map((id) => filled(requests.release.bytes,
      [{ at: requests.release.export, id }])));
    assert.equal(kept.exportId, ids[ids.length - 1]);
    assert.equal(kept.sent, step.answers);
    kept.release();
    // the same plan again: its table read from the session, nothing sent
    const again = await session.keepAlive({ request: carried });
    assert.equal(sent.filter((r) => r.method === BATCH).length, 1);
    assert.equal(again.exportId, kept.exportId);
    assert.equal(again.sent, 0);
    again.release();
    await session.close();
  });

  it('refuses a store\'s table the server holds otherwise than its store declares, by name (DH16)', async () => {
    // an int where lite reads a store's whole number as a long (D14, ruled 2026-12-11): refused by name
    const { fetcher } = server(() => step, (name, type) => (name === 'id' ? 'int' : type));
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    await assert.rejects(session.keepAlive({ request: carried }), (e: unknown) => e instanceof DeephavenMismatch
      && /the server's table trades is not what its store declares: id is held as int; its store declares INTEGER \(long on Deephaven\)/
        .test(e.message));
    await session.close();
  });

  it('refuses a plan whose statement carries no request, and sends nothing: never the text in its place', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    const before = sent.length;
    await assert.rejects(session.keepAlive({}), /sends a statement's request, and this plan's statement carries\s+none/);
    assert.equal(sent.length, before);
    await session.close();
  });

  it('lets an idle table go past its keep, by the plan\'s declared release, and makes it again when it is asked', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9, keep: 0 });
    const releases = (): Uint8Array[] => sent.filter((r) => r.method === RELEASE).map((r) => r.message);
    const kept = await session.keepAlive({ request: carried });
    const before = releases().length;
    // a second reader of the same table: held, nothing sent
    const second = await session.keepAlive({ request: carried });
    assert.equal(second.sent, 0);
    assert.equal(second.exportId, kept.exportId);
    // read: pinned, so kept whatever the keep; let go twice by one reader is let go once
    kept.release();
    kept.release();
    assert.equal(releases().length, before, 'its other reader still pins it');
    // no reader, and a keep of none: let go by the plan's release, its export's id in the place the plan lists
    second.release();
    const requests = request.session;
    assert.deepEqual(releases().slice(before), [filled(requests.release.bytes,
      [{ at: requests.release.export, id: kept.exportId }])]);
    const remade = await session.keepAlive({ request: carried });
    assert.equal(sent.filter((r) => r.method === BATCH).length, 2);
    assert.equal(remade.sent, step.answers);
    assert.notEqual(remade.exportId, kept.exportId);
    remade.release();
    await session.close();
  });

  it('reads a result\'s rows by the plan\'s declared ticket, its export\'s id in the place listed, with lite\'s own reader', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    // no plan run: no declared ticket to read by
    await assert.rejects(session.rows(1), /has run no plan whose rows it could read/);
    const kept = await session.keepAlive({ request: carried });
    const rows = deephavenRows(await session.rows(kept.exportId), 4, 0);
    const requests = request.session;
    assert.deepEqual(sent.filter((r) => r.method === DO_GET).map((r) => r.message),
      [filled(requests.fetch.bytes, [{ at: requests.fetch.export, id: kept.exportId }])]);
    // the recorded answer's rows, read by deephaven-ipc.ts and deephaven-rows.ts (their own tests hold every value)
    assert.equal(rows.rowCount, 3);
    assert.equal(rows.epoch, 4);
    assert.deepEqual(rows.columns[0], { name: 'x', values: [0, 1, 2] });
    kept.release();
    await session.close();
  });

  it('an engine that sends text refuses, by name, a plan that carries a request, and sends nothing', async () => {
    // the planner's own text of the statement, handed here by the test itself
    const plan: Plan = { sql: unplanned(text), columns: [], request: carried };
    const refused = (e: unknown): boolean => e instanceof QueryError
      && e.message === 'a statement sent as its request is not sent as text' && e.sql === text;
    // the tab's DuckDB
    let sent = 0;
    const connection = new Proxy({}, { get: () => () => { sent++; throw new Error('sent'); } }) as ArrowishConnection;
    const duckdb = new DuckDbEngine(connection);
    await assert.rejects(inRun('a test', () => duckdb.execute(plan, 1)), refused);
    await assert.rejects(inRun('a test', () => duckdb.stream(plan, 1, () => assert.fail('no chunk'))), refused);
    // a warehouse
    const binding = new WarehouseBinding({ exports: { call: () => { sent++; throw new Error('sent'); } } } as never);
    const warehouse = new WarehouseEngine(binding, { baseUrl: 'https://w', token: 't', principal: 'p', expiresAt: '' },
      'main', 'DuckDB');
    await assert.rejects(inRun('a test', () => warehouse.execute(plan, 1)), refused);
    await assert.rejects(inRun('a test', () => warehouse.stream(plan, 1, () => assert.fail('no chunk'))), refused);
    assert.equal(sent, 0);
    // a plan that carries none is sent as it was: the refusal reads the request, nothing else
    const own = new DuckDbEngine(new Proxy({}, { get: () => () => { sent++; throw new Error('sent'); } }) as ArrowishConnection);
    await assert.rejects(inRun('a test', () => own.execute({ sql: plan.sql, columns: [] }, 1)), (e: unknown) => !refused(e));
    assert.equal(sent, 1);
  });

  it('is read whole or not at all: a request without its session\'s requests is refused by name, and so is the other', () => {
    const sql = { request: step, requests: request.session };
    assert.deepEqual(planRequest(sql, 'a statement'), request);
    // a statement that carries neither carries no request: a database sent its text
    assert.equal(carriedRequest(undefined, undefined), undefined);
    assert.equal(carriedRequest(null, null), undefined);
    assert.equal(planRequest(undefined, 'a statement'), undefined);
    const refused = /a statement carries its request and its target's session requests, both as the planner writes them, or neither/;
    assert.throws(() => planRequest(carriedRequest(sql.request, undefined), 'a statement'), refused);
    assert.throws(() => planRequest(carriedRequest(undefined, sql.requests), 'a statement'), refused);
    assert.throws(() => planRequest(carriedRequest(sql.request, null), 'a statement'), refused);
    assert.throws(() => planRequest({ request: { ...step, exports: [] }, requests: sql.requests }, 'a statement'), refused);
  });
});
