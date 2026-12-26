// A page's commands through lite's server (doors/server-deployment.ts): what is sent and in which order, and what of the
// server's answer a page is told. That the server runs the shared cases is //core:kerberos_deployment_test's.

import assert from 'node:assert/strict';
import { before, describe, it } from 'node:test';

import type { PageCommand } from '../src/doors/deployment.ts';
import { LiteServer } from '../src/doors/lite-server.ts';
import { runsOnServer } from '../src/doors/server-deployment.ts';
import type { WasmGrammar } from '../src/legend/wasm-grammar.ts';
import { sha256Hex } from '../src/plan-runner.ts';
import { loadPlanner } from './planner.ts';

const MODEL = `###Lakehouse
Ingest feed::Stock Snapshot<CSV(parseHeader=true)> writeMode=BatchMilestoned [ STOCK( ID: Varchar(8)[1], N: BigInt[1] ) pk=[ ID ]; ]
Ingest feed::Held autoTrigger=true [ HELD( |#I{feed::Stock.STOCK}#->latest()->select(~[ID, N]) ) pk=[ ID ] writeMode=BatchMilestoned; ]
Deployment feed::D { deploys: [ feed::Stock, feed::Held ]; history: feed::Lake; }
###Relational
Database feed::DB ( )
###Connection
RelationalDatabaseConnection feed::Lake { store: feed::DB; type: Postgres; specification: Static { name: 'lake'; host: 'lake.test'; port: 5432; }; auth: DelegatedKerberos; }
`;
const bytes = new TextEncoder().encode('ID,N\na,9\n');
const load = { load: { ingest: 'feed::Stock', files: [{ dataset: 'STOCK', name: 'stock.csv', bytes }] } };
const ROW = { dataset: 'STOCK', batch: 1, already_landed: false, incoming: 1, inserted: 1, updated: 0, terminated: 0 };

let planner: WasmGrammar;
before(async () => { planner = await loadPlanner(); });

/** Lite's server as it answers each request in turn, and what it was asked. */
function inTurn(...answers: readonly (readonly [number, object] | Error)[]): { readonly server: LiteServer; readonly asked: { to: string; method: string; body: unknown }[] } {
  const asked: { to: string; method: string; body: unknown }[] = [];
  return { asked, server: new LiteServer('http://lite.test/api', async (to, init) => {
    asked.push({ to: String(to).slice('http://lite.test/api/lite/v1/'.length), method: init!.method!, body: init!.body });
    const answer = answers[asked.length - 1]!;
    if (answer instanceof Error) throw answer;
    return new Response(JSON.stringify(answer[1]), { status: answer[0] });
  }) };
}
const run = (server: LiteServer, command: PageCommand = load) => runsOnServer(server, planner).deploymentRun(MODEL, 'feed::D', command);
const refusal = (command: Promise<unknown>): Promise<Error & { kind?: string; operands?: unknown }> =>
  command.then(() => assert.fail('it landed'), (e: Error) => e);

describe("a deployment's commands through lite's server", () => {
  it('sends the file by its SHA-256, then the command, and says what it and what followed it answered', async () => {
    const few = 'the snapshot of HELD would leave 1 of the 4 rows it has now, and its ingest keeps at least 50%: say that it may (--may-be-empty HELD)';
    const { server, asked } = inTurn([200, {}], [200, { rows: [ROW], next: [{ name: 'feed::Held', failed: few, raise: 'snapshotTooSmall' }] }]);
    const answer = await run(server);
    const digest = await sha256Hex(bytes);
    assert.deepEqual(asked.map((a) => `${a.method} ${a.to}`), [`PUT deployment/files/${digest}`, 'POST deployment/run']);
    assert.deepEqual(asked[0]!.body, bytes);
    assert.deepEqual(JSON.parse(String(asked[1]!.body)), { model: MODEL, deployment: 'feed::D',
      command: { load: { ingest: 'feed::Stock', files: [{ dataset: 'STOCK', name: 'stock.csv', size: bytes.length, digest }] } } });
    assert.deepEqual(answer.columns.map((c) => c.name), Object.keys(ROW));
    assert.deepEqual(answer.rows, [Object.values(ROW)]);
    const [held] = answer.next;
    assert.ok(held !== undefined && 'cause' in held);
    assert.deepEqual([held.name, held.failed, 'refresh' in held.command && held.command.refresh.ingest], ['feed::Held', few, 'feed::Held']);
    const { kind, operands } = held.cause as { kind: string; operands: unknown[] };
    assert.deepEqual([kind, operands[0]], ['SNAPSHOT_TOO_SMALL', { string: 'HELD' }]);
  });

  it("tells a refusal's raise as the page's own runner does, any other in the server's words, and nothing of one that never ended", async () => {
    const empty = 'the snapshot of STOCK is empty: say that it may be (--may-be-empty STOCK)';
    const raised = await refusal(run(inTurn([200, {}], [422, { kind: 'data', message: empty, raise: 'snapshotEmpty' }]).server));
    assert.deepEqual([raised.message, raised.kind, raised.operands], [empty, 'SNAPSHOT_EMPTY', [{ string: 'STOCK' }]]);
    assert.equal((await refusal(run(inTurn([200, {}], [422, { kind: 'data', message: 'ERROR: permission denied for table stock' }]).server))).message,
      'ERROR: permission denied for table stock');
    // no answer, something between them that gave up, and a server whose database was lost: the command may have landed
    for (const [ended, why] of [[new TypeError('fetch failed'), "lite's server .* did not answer: fetch failed"],
      [[504, {}], '.*504.*'], [[500, { kind: 'internal', message: 'the connection was lost' }], 'the connection was lost']] as const) {
      const lost = await refusal(run(inTurn([200, {}], ended).server));
      assert.equal(lost.kind, 'OUTCOME_UNKNOWN');
      assert.match(lost.message, new RegExp(`^How the command ended is not known \\(${why}\\): it may have landed\\. The same command again lands nothing twice\\.$`));
    }
    assert.deepEqual([(await refusal(run(inTurn([200, {}], [503, { kind: 'busy', message: 'in use' }]).server))).message], ['in use']);
    const other = await refusal(run(inTurn([200, {}], [200, { rows: [ROW], next: [{ name: 'feed::New', rows: [] }] }]).server));
    assert.deepEqual([other.kind, /^The command landed\. What followed it is not known/.test(other.message)], ['OUTCOME_UNKNOWN', true]);
    // a file larger than the server takes
    assert.match((await refusal(run(inTurn([413, {}]).server))).message, /^lite's server takes no file as large as this one, of 1 MiB: its --max-body/);
    // a file that did not arrive: nothing ran
    assert.match((await refusal(run(inTurn(new TypeError('fetch failed')).server))).message, /^lite's server .* did not answer: fetch failed$/);
  });

  it('sends nothing once it is stopped, and does not know how one ended that is stopped while it runs', async () => {
    const none = inTurn();
    const stopped = await refusal(runsOnServer(none.server, planner).deploymentRun(MODEL, 'feed::D', { refresh: { ingest: 'feed::Held' } }, AbortSignal.abort(new Error('stopped'))));
    assert.deepEqual([stopped.message, stopped.kind, none.asked], ['stopped', undefined, []]);
    const stop = new AbortController();
    const running = new LiteServer('http://lite.test/api', async () => { stop.abort(new Error('stopped')); throw stop.signal.reason; });
    const lost = await refusal(runsOnServer(running, planner).deploymentRun(MODEL, 'feed::D', { refresh: { ingest: 'feed::Held' } }, stop.signal));
    assert.equal(lost.kind, 'OUTCOME_UNKNOWN');
  });

  it('says why a run went on to nothing, and sends nothing that the planner refuses', async () => {
    const { next } = await run(inTurn([200, { rows: [ROW], next: [{ failed: 'they read each other' }] }]).server, { refresh: { ingest: 'feed::Held' } });
    assert.deepEqual(next, [{ failed: 'they read each other' }]);
    const none = inTurn();
    await refusal(run(none.server, { load: { ...load.load, ingest: 'feed::Held' } }));
    assert.deepEqual(none.asked, []);
  });
});
