// WHAT A DEEPHAVEN SESSION SENDS IS THE PLAN'S STATEMENT, AND ITS OWN MESSAGES
// (docs/designs/2026-12-17-deephaven-statement-request.md, amended 2026-12-18; docs/TENET_CHARTER.md A3, as amended): a
// statement is sent as the request the plan carries, byte for byte, only the places it lists filled with the session's
// export ids; the session's own messages -- a table let go, a result's rows read, a result published -- are the bytes
// Deephaven's definitions give, written by its driver; a table the session holds is not made again -- pinned in the
// turn it is asked for, so a release in that turn lets another go past the keep, never it -- and one let go past its
// keep is; a table held otherwise than its store declares is refused by name (DH16), and a batch whose answer lite
// cannot read lets every export it made go; a result's rows are read by lite's own reader; a plan whose statement
// carries no request is refused by name, its text never sent -- and an engine that sends text refuses, by name, a plan
// that carries one; an answer that ends inside a frame, a refusal whose message is not percent-encoded as gRPC sends
// one, and a status that is not a number, are refused by name. And, since the landing's phase 3 (its first unit,
// 2026-12-18): a result is published for the live reader under a fresh shared name; a reader is told a result's export
// before the server has answered, and may read or publish it then; the session counts what it keeps and what it made
// again; and a session the server forgot is said once. And (2026-12-19) a batch's answer short of the statement's
// operations, one for an export the statement did not make, and one that leaves an export unanswered are each refused
// by name (`made`, read alone). A capturing stand-in for the server (deephaven-stand-in.ts; no Deephaven here: the
// real-server lanes read one), under Node's run frame (frameKept): a send outside a run would be refused by the
// session's own send.

import assert from 'node:assert/strict';
import { before, describe, it } from 'node:test';

import { DeephavenMismatch, DeephavenRefused, DeephavenSession } from '../src/deephaven.ts';
import { filled, made, statementRequest, type StatementRequest } from '../src/deephaven-requests.ts';
import { deephavenRows } from '../src/deephaven-rows.ts';
import { DuckDbEngine, type ArrowishConnection } from '../src/duckdb.ts';
import { QueryError } from '../src/engine.ts';
import type { Plan } from '../src/relation-type.ts';
import { frameKept, inRun } from '../src/run-frame.ts';
import { WarehouseBinding, WarehouseEngine } from '../src/warehouse.ts';
import {
  answer, BATCH, DO_GET, exportTicket, lengthDelimited, plannedRead, PUBLISH, publishOf, RELEASE, releaseOf, ROWS,
  schema, server, ticketOf,
} from './deephaven-stand-in.ts';
import { unplanned } from './unplanned.ts';

describe('what a Deephaven session sends is the plan\'s', () => {
  let text: string;
  /** The request as the plan carries it, unread; and read, as the session reads it. */
  let carried: unknown;
  let step: StatementRequest;
  /** Another query's request, as its plan carries it: a second table, held by the session under its own identity. */
  let other: unknown;
  before(async () => {
    // the query planned as lite's API v1 plans one (deephaven-stand-in.ts `plannedRead`), its answer's one statement:
    // its request, and nothing of the session's own
    ({ text, carried, request: step } = await plannedRead());
    // the statement's text is the dialect's operations, the readable form: no document of steps, no bytes in it
    assert.deepEqual(Object.keys(JSON.parse(text) as object), ['ops', 'declared']);
    ({ carried: other } = await plannedRead('EQ'));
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

  it('publishes a result under a fresh shared name, by a message of the driver\'s own', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9, keep: 0 });
    const published = (): Uint8Array[] => sent.filter((r) => r.method === PUBLISH).map((r) => r.message);
    // a table the session does not hold: refused by name, nothing sent
    await assert.rejects(session.publishKept(1), /the Deephaven session holds no table exported as 1/);
    assert.equal(published().length, 0);
    const kept = await session.keepAlive({ request: carried });
    const name = await session.publishKept(kept.exportId);
    // the name: lite's prefix, then 24 of [0-9a-z]; the request: Deephaven's PublishRequest of the export under it
    assert.match(name, /^legend-[0-9a-z]{24}$/);
    assert.deepEqual(published(), [publishOf(kept.exportId, name)]);
    // asked again: the same name, nothing sent
    assert.equal(await session.publishKept(kept.exportId), name);
    assert.equal(published().length, 1);
    // let go past a keep of none, its name goes with it: the table made again is published under a new one
    kept.release();
    const again = await session.keepAlive({ request: carried });
    const renamed = await session.publishKept(again.exportId);
    assert.notEqual(renamed, name);
    assert.deepEqual(published(), [publishOf(kept.exportId, name), publishOf(again.exportId, renamed)]);
    again.release();
    await session.close();
  });

  it('tells a reader a result\'s export before the server has answered, and counts what it keeps and made again', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9, keep: 0 });
    const batches = (): number => sent.filter((r) => r.method === BATCH).length;
    assert.equal(session.kept, 0);
    // told the export as the batch is sent: no batch has reached the server when it is; a read and a publish asked
    // then are the session's to send (the server answers them once it has made the table), never refused
    const told: { readonly exportId: number; readonly batches: number }[] = [];
    let reading: Promise<Uint8Array> | undefined;
    let publishing: Promise<string> | undefined;
    const kept = await session.keepAlive({ request: carried }, (exportId) => {
      told.push({ exportId, batches: batches() });
      reading = session.rows(exportId);
      publishing = session.publishKept(exportId);
    });
    assert.deepEqual(told, [{ exportId: kept.exportId, batches: 0 }]);
    assert.equal(deephavenRows(await reading!, 4, 0).rowCount, 3);
    assert.match(await publishing!, /^legend-[0-9a-z]{24}$/);
    assert.equal(kept.ops, step.answers);
    assert.equal(session.kept, 1);
    assert.equal(session.remade, 0);
    // a table the session holds: told its export again, nothing sent
    const second = await session.keepAlive({ request: carried }, (exportId) => told.push({ exportId, batches: batches() }));
    assert.deepEqual(told[1], { exportId: kept.exportId, batches: 1 });
    assert.equal(second.sent, 0);
    assert.equal(second.ops, step.answers);
    // let go past a keep of none, then asked again: made again, and counted
    kept.release();
    second.release();
    assert.equal(session.kept, 0);
    const again = await session.keepAlive({ request: carried });
    assert.equal(batches(), 2);
    assert.equal(session.remade, 1);
    assert.equal(session.kept, 1);
    again.release();
    await session.close();
  });

  it('says once that the server forgot the session, and never at sign-in', async () => {
    const { fetcher } = server(() => step);
    // a server that answers every batch as one that no longer knows the session (gRPC's UNAUTHENTICATED, 16)
    let forget = false;
    const forgetful = (async (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
      if (forget && String(input).endsWith(BATCH)) {
        return new Response(new Uint8Array(0), { status: 200,
          headers: { 'grpc-status': '16', 'grpc-message': 'no%20session' } });
      }
      return fetcher(input, init);
    }) as typeof fetch;
    const said: string[] = [];
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: forgetful, refreshMs: 1e9, onForgotten: (why) => said.push(why) });
    assert.equal(said.length, 0);
    forget = true;
    await assert.rejects(session.keepAlive({ request: carried }), /no session/);
    await assert.rejects(session.keepAlive({ request: carried }), /no session/);
    assert.deepEqual(said, ['the Deephaven server no longer knows this session (no session)']);
    await session.close();
    // a credential the server refuses at sign-in is the opener's to say: the host is told nothing
    const refusing = (async (): Promise<Response> => new Response(new Uint8Array(0), { status: 200,
      headers: { 'grpc-status': '16', 'grpc-message': 'bad%20key' } })) as typeof fetch;
    await assert.rejects(DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: refusing, refreshMs: 1e9, onForgotten: (why) => said.push(why) }), /bad key/);
    assert.equal(said.length, 1);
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
    // and the stand-in's builder of the publish of export 7 under the name abc (phase 3: the live reader's), as core's
    // encoder wrote it, which the publishing case above holds the driver's bytes to
    assert.equal(Buffer.from(publishOf(7, 'abc')).toString('hex'), '0a070a05650700000012070a05682f616263');
  });
});

// A BATCH'S ANSWER, READ AGAINST THE STATEMENT'S REQUEST (deephaven-requests.ts `made`, read alone; 2026-12-19): the
// server answers once for every operation of the batch, an exported one naming its export and any other its place in
// the batch; an answer short of the statement's operations, one for an export the statement did not make, and one that
// leaves an export unanswered are each refused by name, the words the session refuses the batch with (deephaven.ts).
describe('a batch\'s answer, read against the statement\'s request', () => {
  // a statement of three operations, the first and the last exported, as 1 and 2 (made reads only its operations and
  // its exports)
  const statement: StatementRequest = {
    bytes: '', exports: [{ at: 0, op: 0 }, { at: 4, op: 2 }], answers: 3, identity: '',
  };
  /** An operation's answer (`ExportedTableCreationResponse`: result_id 1, success 2), made as the export `id`. */
  const exported = (id: number): Uint8Array =>
    Uint8Array.from([...lengthDelimited(1, lengthDelimited(1, lengthDelimited(1, exportTicket(id)))), 0x10, 0x01]);
  /** An operation's answer, made and named by its place `op` in the batch (a `TableReference`'s batch_offset, 2). */
  const placed = (op: number): Uint8Array =>
    Uint8Array.from([...lengthDelimited(1, Uint8Array.from([0x10, op * 2])), 0x10, 0x01]);

  it('reads a whole answer as every table made, and refuses, by name, one short of the statement\'s operations', () => {
    assert.deepEqual(made([exported(1), placed(1), exported(2)], statement, [1, 2]), { refused: null, mismatch: null });
    // both exports answered, the operation between them not
    assert.deepEqual(made([exported(1), exported(2)], statement, [1, 2]),
      { refused: "the server answered 2 of the statement's 3 operations", mismatch: null });
  });

  it('refuses, by name, an answer for an export the statement did not make', () => {
    // the operation between the exports answered as an export of 9
    assert.deepEqual(made([exported(1), exported(9), exported(2)], statement, [1, 2]),
      { refused: 'the server answered for export 9, which the statement did not make', mismatch: null });
  });

  it('refuses, by name, an answer that leaves one of the statement\'s exports unanswered', () => {
    // the last operation answered by its place in the batch, never as export 2
    assert.deepEqual(made([exported(1), placed(1), placed(2)], statement, [1, 2]),
      { refused: 'the server did not answer for export 2', mismatch: null });
  });
});
