// WHAT A DEEPHAVEN SESSION SENDS IS THE PLAN'S STATEMENT, AND ITS OWN MESSAGES
// (docs/designs/2026-12-17-deephaven-statement-request.md, amended 2026-12-18; docs/TENET_CHARTER.md A3, as amended): a
// statement is sent as the request the plan carries, byte for byte, only the places it lists filled with the session's
// export ids; the session's own messages -- a table let go, a result's rows read -- are the bytes Deephaven's
// definitions give, written by its driver; a table the session holds is not made again -- pinned in the turn it is
// asked for, so a release in that turn lets another go past the keep, never it -- and one let go past its keep is; a
// table held otherwise than its store declares is refused by name (DH16), and a batch whose answer lite cannot read
// lets every export it made go; a result's rows are read by lite's own reader; a plan whose statement carries no
// request is refused by name, its text never sent -- and an engine that sends text refuses, by name, a plan that
// carries one; an answer that ends inside a frame, a refusal whose message is not percent-encoded as gRPC sends one,
// and a status that is not a number, are refused by name. A capturing stand-in for the server (no Deephaven here: the
// real-server lanes read one), under Node's run frame (frameKept): a send outside a run would be refused by the
// session's own send.

import assert from 'node:assert/strict';
import { before, describe, it } from 'node:test';

import { readFileSync } from 'node:fs';

import { Field, Int32, Schema, Table, Utf8, tableToIPC } from 'apache-arrow';

import { DeephavenMismatch, DeephavenRefused, DeephavenSession } from '../src/deephaven.ts';
import { filled, statementRequest, type StatementRequest } from '../src/deephaven-requests.ts';
import { deephavenRows } from '../src/deephaven-rows.ts';
import { DuckDbEngine, type ArrowishConnection } from '../src/duckdb.ts';
import { QueryError } from '../src/engine.ts';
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

/** An export's ticket, as Deephaven names a session's export: `e`, then its id (32 bits, little-endian). */
function exportTicket(id: number): Uint8Array {
  const ticket = new Uint8Array(5);
  ticket[0] = 0x65;
  new DataView(ticket.buffer).setInt32(1, id, true);
  return ticket;
}

/** The session's own messages, built here from Deephaven's definitions (field numbers as core's DeephavenMessagesTest
 *  holds them: a `Ticket`'s `ticket` is 1, a `ReleaseRequest`'s `id` is 1), not from the driver's code: the release of
 *  an export, and the ticket Arrow Flight's DoGet reads -- Flight's own `Ticket`, whose definition no test reads, built
 *  as Deephaven's, which has the same shape. */
function ticketOf(id: number): Uint8Array {
  return lengthDelimited(1, exportTicket(id));
}
function releaseOf(id: number): Uint8Array {
  return lengthDelimited(1, lengthDelimited(1, exportTicket(id)));
}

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

/** A column of a table the server made: its name and its Deephaven type. */
interface Column {
  readonly name: string;
  readonly type: string;
}

/** A schema message whose columns are `columns`, each with its `deephaven:type`, as the server writes one. */
function schema(columns: readonly Column[]): Uint8Array {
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

/** One `ExportedTableCreationResponse`: the export `id` made, its columns in the schema `header`. */
function made(id: number, header: Uint8Array): Uint8Array {
  const ticket = new Uint8Array(5);
  ticket[0] = 0x65;
  new DataView(ticket.buffer).setInt32(1, id, true);
  const reference = lengthDelimited(1, lengthDelimited(1, ticket));
  return Uint8Array.from([...lengthDelimited(1, reference), 0x10, 0x01, ...lengthDelimited(4, header)]);
}

/** A gRPC-web answer: each message framed, then the status trailer, its lines `status` (status 0, unless told
 *  otherwise); `cut`, the trailer's frame declaring a byte more than the answer holds. */
function answer(messages: readonly Uint8Array[],
  told: { readonly status?: string; readonly cut?: boolean } = {}): Response {
  const parts: number[] = [];
  for (const m of messages) {
    const head = new Uint8Array(5);
    new DataView(head.buffer).setUint32(1, m.length);
    parts.push(...head, ...m);
  }
  const trailer = new TextEncoder().encode(told.status ?? 'grpc-status: 0\r\n');
  const head = new Uint8Array(5);
  head[0] = 0x80;
  new DataView(head.buffer).setUint32(1, trailer.length + (told.cut === true ? 1 : 0));
  parts.push(...head, ...trailer);
  return new Response(Uint8Array.from(parts), { status: 200, headers: { authorization: 'Bearer t' } });
}

/** A request's message, its gRPC-web frame taken off. */
function unframed(body: Uint8Array): Uint8Array {
  return body.subarray(5);
}

/** A stand-in server: each request kept by its method; a batch answered as the server answers one, once for every
 *  operation -- an exported one naming its export, as `held` says the server holds each store's column (its
 *  declaration, unless told otherwise), in the schema header `header` writes (the server's, unless told otherwise), any
 *  other naming its place; a read of rows answered with the recorded rows. */
function server(step: () => StatementRequest, told: {
  readonly held?: (name: string, type: string) => string;
  readonly header?: (columns: readonly Column[]) => Uint8Array;
} = {}) {
  const held = told.held ?? ((_n: string, t: string) => t);
  const header = told.header ?? schema;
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
      return x === undefined ? madeAt(op) : made(x.id, header(x.e.declared?.columns.map((c) => ({ name: c.name,
        type: held(c.column, c.type) })) ?? []));
    }));
  }) as typeof fetch;
  return { sent, fetcher };
}

describe('what a Deephaven session sends is the plan\'s', () => {
  let text: string;
  /** The request as the plan carries it, unread; and read, as the session reads it. */
  let carried: unknown;
  let step: StatementRequest;
  /** Another query's request, as its plan carries it: a second table, held by the session under its own identity. */
  let other: unknown;
  before(async () => {
    const m = await loadPlannerModule() as unknown as {
      exports: { queryParseOrError(request: string): string; queryPlanOrError(request: string): string } };
    // a query planned as lite's API v1 plans one (query/parse, then query/plan), its answer's one statement
    const planned = (source: string) => {
      const parsed = m.exports.queryParseOrError(JSON.stringify({ text: source }));
      assert.ok(parsed.startsWith('OK\n'), parsed);
      const query = (JSON.parse(parsed.slice(3)) as { query: unknown }).query;
      const a = m.exports.queryPlanOrError(JSON.stringify({ model: MODEL, query, runtime: 'risk::RT' }));
      assert.ok(a.startsWith('OK\n'), a);
      return (JSON.parse(a.slice(3)) as { plan: { root: { _type: string; sql: { statement: string; request?: unknown;
        sites?: unknown; target: object } } } }).plan.root;
    };
    const root = planned("#>{risk::Ref.trades}#->filter(x|$x.desk == 'FX')->select(~[id, desk])");
    assert.equal(root._type, 'tdsResult');
    text = root.sql.statement;
    // the statement's text is the dialect's operations, the readable form: no document of steps, no bytes in it
    assert.deepEqual(Object.keys(JSON.parse(text) as object), ['ops', 'declared']);
    // the plan carries the statement's request and nothing of the session's own (the design's amendment)
    assert.equal('requests' in root.sql.target, false);
    carried = root.sql.request;
    step = statementRequest(carried, "the plan's statement")!;
    other = planned("#>{risk::Ref.trades}#->filter(x|$x.desk == 'EQ')->select(~[id, desk])").sql.request;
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
    // the store's read, exported for its check alone, is let go by the driver's own release
    const releases = sent.filter((r) => r.method === RELEASE).map((r) => r.message);
    assert.deepEqual(releases, ids.slice(0, -1).map(releaseOf));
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
    const { fetcher } = server(() => step, { held: (name, type) => (name === 'id' ? 'int' : type) });
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    await assert.rejects(session.keepAlive({ request: carried }), (e: unknown) => e instanceof DeephavenMismatch
      && /the server's table trades is not what its store declares: id is held as int; its store declares INTEGER \(long on Deephaven\)/
        .test(e.message));
    await session.close();
  });

  it('lets every export of a batch go, by the driver\'s own release, when its answer cannot be read', async () => {
    // each made table's schema header cut inside its message, which lite's reader refuses by name
    const { sent, fetcher } = server(() => step, { header: (columns) => schema(columns).subarray(0, -8) });
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    try {
      await assert.rejects(session.keepAlive({ request: carried }), (e: unknown) => e instanceof Error
        && e.message === "a Deephaven table's schema ends inside its message");
      // every export the batch made, its result's too: none left on the server for a table the session does not hold
      const ids = step.exports.map((_e, i) => i + 1);
      assert.deepEqual(sent.filter((r) => r.method === RELEASE).map((r) => r.message), ids.map(releaseOf));
    } finally {
      await session.close();
    }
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

  it('lets an idle table go past its keep, by the driver\'s own release, and makes it again when it is asked', async () => {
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
    // no reader, and a keep of none: let go by the driver's release of its export
    second.release();
    assert.deepEqual(releases().slice(before), [releaseOf(kept.exportId)]);
    const remade = await session.keepAlive({ request: carried });
    assert.equal(sent.filter((r) => r.method === BATCH).length, 2);
    assert.equal(remade.sent, step.answers);
    assert.notEqual(remade.exportId, kept.exportId);
    remade.release();
    await session.close();
  });

  it('pins a table it holds in the turn it is asked for: a release then lets another go, never it', async () => {
    const second = statementRequest(other, "the second plan's statement")!;
    assert.notEqual(second.identity, step.identity);
    // the batches answered in the order the case sends them: the second query's, then the first's
    const order = [second, step];
    const { sent, fetcher } = server(() => order.shift()!);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9, keep: 1 });
    try {
      const releases = (): Uint8Array[] => sent.filter((r) => r.method === RELEASE).map((r) => r.message);
      // a keep of one: the second query's table made and let go, idle; the first's made and read by A
      const idle = await session.keepAlive({ request: other });
      idle.release();
      const a = await session.keepAlive({ request: carried });
      const before = releases().length;
      // in one turn B asks for the idle table and A lets its own go: two tables idle, past the keep, were B's not
      // pinned in the turn it is found
      const asked = session.keepAlive({ request: other });
      a.release();
      const b = await asked;
      assert.equal(b.sent, 0);
      assert.equal(b.exportId, idle.exportId);
      // B's table is still held, and its rows are read
      assert.equal(deephavenRows(await session.rows(b.exportId), 4, 0).rowCount, 3);
      // nothing was let go: A's table is the keep's one idle table
      assert.deepEqual(releases().slice(before), []);
      // B lets its own go: the least recently read idle table, A's, goes past the keep
      b.release();
      assert.deepEqual(releases().slice(before), [releaseOf(a.exportId)]);
    } finally {
      await session.close();
    }
  });

  it('reads a result\'s rows by its export\'s ticket, which the driver writes, with lite\'s own reader', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    // a table the session does not hold: refused by name, nothing sent
    const before = sent.length;
    await assert.rejects(session.rows(1), /the Deephaven session holds no table exported as 1/);
    assert.equal(sent.length, before);
    const kept = await session.keepAlive({ request: carried });
    const rows = deephavenRows(await session.rows(kept.exportId), 4, 0);
    assert.deepEqual(sent.filter((r) => r.method === DO_GET).map((r) => r.message), [ticketOf(kept.exportId)]);
    // the recorded answer's rows, read by deephaven-ipc.ts and deephaven-rows.ts (their own tests hold every value)
    assert.equal(rows.rowCount, 3);
    assert.equal(rows.epoch, 4);
    assert.deepEqual(rows.columns[0], { name: 'x', values: [0, 1, 2] });
    kept.release();
    await session.close();
  });

  it('refuses, by name, an answer that ends inside a frame: never read short', async () => {
    const { fetcher } = server(() => step);
    // a read of rows answered with its last frame, the status's, declaring a byte more than the answer holds
    const cut = (async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> =>
      (String(input).endsWith(DO_GET) ? answer(ROWS, { cut: true }) : fetcher(input, init))) as typeof fetch;
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: cut, refreshMs: 1e9 });
    try {
      const kept = await session.keepAlive({ request: carried });
      await assert.rejects(session.rows(kept.exportId), (e: unknown) => e instanceof DeephavenRefused
        && e.message === 'Deephaven refused DoGet (status 13): the answer ended inside a frame');
      kept.release();
    } finally {
      await session.close();
    }
  });

  it('refuses, by name, a refusal whose message is not percent-encoded, as gRPC sends one', async () => {
    // the sign-in refused, its message as gRPC sends one (percent-encoded): its words, decoded
    const refusing = (message: string) => (async (): Promise<Response> =>
      answer([], { status: `grpc-status: 16\r\ngrpc-message: ${message}\r\n` })) as typeof fetch;
    const signIn = { url: 'https://dh', signIn: { type: 'psk', token: 'k' } };
    await assert.rejects(DeephavenSession.open(signIn, { fetch: refusing('no%20such%20key'), refreshMs: 1e9 }),
      (e: unknown) => e instanceof DeephavenRefused && e.status === 16
        && e.message === 'Deephaven refused GetConfigurationConstants (status 16): no such key');
    // a percent sign with no two hex digits after it: refused by name, its status kept, its message as sent
    const notEncoded = 'Deephaven refused GetConfigurationConstants (status 16): its message is not percent-encoded,'
      + ' as gRPC sends one: no%2such key';
    await assert.rejects(DeephavenSession.open(signIn, { fetch: refusing('no%2such key'), refreshMs: 1e9 }),
      (e: unknown) => e instanceof DeephavenRefused && e.status === 16 && e.message === notEncoded);
    // a status that is not a number: refused by name, as sent, never reported as NaN (PR #348's audit, nit 3)
    const unnumbered = (async (): Promise<Response> =>
      answer([], { status: 'grpc-status: sixteen\r\ngrpc-message: no%20such%20key\r\n' })) as typeof fetch;
    await assert.rejects(DeephavenSession.open(signIn, { fetch: unnumbered, refreshMs: 1e9 }),
      (e: unknown) => e instanceof DeephavenRefused && e.status === 13
        && e.message === "Deephaven refused GetConfigurationConstants (status 13): the answer's status is not a number:"
          + ' sixteen');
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

  it('reads a request of the planner\'s shape, and refuses another by name', () => {
    assert.deepEqual(statementRequest(carried, 'a statement'), step);
    // a statement that carries none: a database sent its text
    assert.equal(statementRequest(undefined, 'a statement'), undefined);
    assert.equal(statementRequest(null, 'a statement'), undefined);
    const refused = /a statement carries a request that is not the planner's: its bytes, exports, answers and identity/;
    assert.throws(() => statementRequest({ ...step, exports: [] }, 'a statement'), refused);
    assert.throws(() => statementRequest({ ...step, bytes: undefined }, 'a statement'), refused);
    assert.throws(() => statementRequest({ ...step, answers: '3' }, 'a statement'), refused);
    assert.throws(() => statementRequest({ ...step, identity: undefined }, 'a statement'), refused);
    assert.throws(() => statementRequest('bytes', 'a statement'), refused);
  });

  it('writes its own messages as Deephaven\'s definitions give them: the bytes it sends', async () => {
    // a keep of none: the batch's two exports, the store's read and the result, each let go by the driver's release,
    // and the result's rows read by its ticket
    assert.equal(step.exports.length, 2);
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9, keep: 0 });
    try {
      const kept = await session.keepAlive({ request: carried });
      await session.rows(kept.exportId);
      kept.release();
    } finally {
      await session.close();
    }
    const hex = (method: string): string[] => sent.filter((r) => r.method === method)
      .map((r) => Buffer.from(r.message).toString('hex'));
    // the releases of exports 1 and 2 and the ticket that reads 2, as the driver sent them: each as core's encoder
    // wrote it from its table of the definitions until the amendment moved these messages to the driver (on the
    // Deephaven branch, its real-server lanes sent both to a 43.1 server, and read rows by the ticket)
    assert.deepEqual(hex(RELEASE), ['0a070a056501000000', '0a070a056502000000']);
    assert.deepEqual(hex(DO_GET), ['0a056502000000']);
  });
});
