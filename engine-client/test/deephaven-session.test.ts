// WHAT A DEEPHAVEN SESSION SENDS IS THE PLAN'S (docs/designs/2026-12-17-deephaven-statement-request.md; the user's
// ruling of 2026-11-16, docs/DEEPHAVEN_PLAN_2026_10_22.md): every request the session sends is one the plan declares --
// its statement's request, its target's session requests -- byte for byte, only the places it lists filled with the
// session's export ids; a table the session holds is not made again, and one let go past its keep is; a table held
// otherwise than its store declares is refused by name (DH16); a result's rows are read by the plan's declared ticket
// and by lite's own reader; a plan whose statement carries no request is refused by name, its text never sent -- and an
// engine that sends text refuses, by name, a plan that carries one. And, since the landing's phase 3 (its first unit,
// 2026-12-18): a result is published for the live reader by the plan's declared publish request, its export's id and
// the name's characters in the places listed; a reader is told a result's export before the server has answered; the
// session counts what it keeps and what it made again; and a session the server forgot is said once. A capturing
// stand-in for the server (no Deephaven here: the real-server lanes read one), under Node's run frame (frameKept): a
// send outside a run would be refused by the session's own send.

import assert from 'node:assert/strict';
import { before, describe, it } from 'node:test';

import { DeephavenMismatch, DeephavenSession } from '../src/deephaven.ts';
import { filled, planRequest, publishRequest } from '../src/deephaven-requests.ts';
import { deephavenRows } from '../src/deephaven-rows.ts';
import { DuckDbEngine, type ArrowishConnection } from '../src/duckdb.ts';
import { QueryError } from '../src/engine.ts';
import { carriedRequest, type CarriedRequest, type PlanRequest, type StatementRequest } from '../src/plan-request.ts';
import type { Plan } from '../src/relation-type.ts';
import { frameKept, inRun } from '../src/run-frame.ts';
import { WarehouseBinding, WarehouseEngine } from '../src/warehouse.ts';
import { BATCH, DO_GET, plannedRead, PUBLISH, RELEASE, server } from './deephaven-stand-in.ts';
import { unplanned } from './unplanned.ts';

describe('what a Deephaven session sends is the plan\'s', () => {
  let text: string;
  /** The request as the plan carries it, unread; and read, as the session reads it. */
  let carried: CarriedRequest;
  let request: PlanRequest;
  let step: StatementRequest;
  before(async () => {
    // the query planned as lite's API v1 plans one (deephaven-stand-in.ts `plannedRead`), its answer's one statement
    ({ text, carried, request } = await plannedRead());
    // the statement's text is the dialect's operations, the readable form: no document of steps, no bytes in it
    assert.deepEqual(Object.keys(JSON.parse(text) as object), ['ops', 'declared']);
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

  it('publishes a result by the plan\'s declared request, its export\'s id and the name\'s characters in the places listed', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9 });
    const published = (): Uint8Array[] => sent.filter((r) => r.method === PUBLISH).map((r) => r.message);
    // no plan run: no declared request to publish by
    await assert.rejects(session.publishKept(1), /has run no plan whose result it could publish/);
    assert.equal(published().length, 0);
    const kept = await session.keepAlive({ request: carried });
    const name = await session.publishKept(kept.exportId);
    // the name: the plan's prefix, then as many of [0-9a-z] as the plan leaves a place for
    const { publish } = request.session;
    assert.ok(name.startsWith(publish.namePrefix), name);
    const chars = name.slice(publish.namePrefix.length);
    assert.match(chars, new RegExp(`^[0-9a-z]{${publish.nameLength}}$`));
    assert.deepEqual(published(), [publishRequest(request.session, kept.exportId, chars)]);
    // only the listed places differ from the planner's bytes: the export's id, and the name's characters
    const planned = Buffer.from(publish.bytes, 'base64');
    const places = new Set([0, 1, 2, 3].map((i) => publish.export + i));
    for (let i = 0; i < publish.nameLength; i++) places.add(publish.name + i);
    assert.equal(published()[0]!.length, planned.length);
    for (let i = 0; i < planned.length; i++) {
      if (!places.has(i)) assert.equal(published()[0]![i], planned[i], `byte ${i}`);
    }
    assert.equal(new DataView(published()[0]!.buffer, published()[0]!.byteOffset + publish.export, 4).getInt32(0, true),
      kept.exportId);
    assert.equal(new TextDecoder().decode(published()[0]!.subarray(publish.name, publish.name + publish.nameLength)),
      chars);
    // asked again: the same name, nothing sent
    assert.equal(await session.publishKept(kept.exportId), name);
    assert.equal(published().length, 1);
    // a name the plan leaves no place for is refused by the filler, never cut or padded
    assert.throws(() => publishRequest(request.session, kept.exportId, `${chars}0`), /a published name's characters are/);
    assert.throws(() => publishRequest(request.session, kept.exportId, chars.toUpperCase().replace(/[0-9]/g, 'A')),
      /a published name's characters are/);
    kept.release();
    await session.close();
  });

  it('tells a reader a result\'s export before the server has answered, and counts what it keeps and made again', async () => {
    const { sent, fetcher } = server(() => step);
    const session = await DeephavenSession.open({ url: 'https://dh', signIn: { type: 'psk', token: 'k' } },
      { fetch: fetcher, refreshMs: 1e9, keep: 0 });
    const batches = (): number => sent.filter((r) => r.method === BATCH).length;
    assert.equal(session.kept, 0);
    // told the export as the batch is sent: no batch has reached the server when it is
    const told: { readonly exportId: number; readonly batches: number }[] = [];
    const kept = await session.keepAlive({ request: carried }, (exportId) => told.push({ exportId, batches: batches() }));
    assert.deepEqual(told, [{ exportId: kept.exportId, batches: 0 }]);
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
