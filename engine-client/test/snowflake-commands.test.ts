// A PAGE'S COMMANDS ON SNOWFLAKE (doors/snowflake.ts), offline: the whole plan sent as one request to a stand-in for
// Snowflake's SQL API, which answers as the real one was seen to (test/snowflake-live.test.ts asks the real one). The
// planner is the page's own.

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { before, describe, it } from 'node:test';

import { runfileFromEnv } from '../../tools/js/runfiles.mts';
import { commandOnSnowflake, type PageSnowflake } from '../src/doors/snowflake.ts';
import { RAISE } from '../src/generated/lite-raise.ts';
import type { WasmGrammar } from '../src/legend/wasm-grammar.ts';
import { PlanRefusal } from '../src/plan-runner.ts';
import type { DeploymentCommand } from '../src/requests.ts';
import { loadPlanner } from './planner.ts';

const FIXTURE = JSON.parse(readFileSync(runfileFromEnv('DEPLOYMENT_CASES'), 'utf8')) as { readonly model: string; readonly deployment: string };
const on = (connection: string): string => FIXTURE.model.replace('{CONNECTION}', connection);
const cloud = (specification: string): string => on(`type: Snowflake; specification: Snowflake { ${specification} };`
  + " auth: SnowflakePublic { publicUserName: 'u'; privateKeyVaultReference: 'K'; passPhraseVaultReference: 'P'; };");
const MODEL = cloud("name: 'lake'; account: 'my_org-acme'; warehouse: 'load_wh'; region: 'us-east-2'; cloudType: 'aws'; role: '\"Loader\"';");
const AT: DeploymentCommand = { load: { ingest: 'feed::Trades', request: 'eod-2026-12-22', files: [{ dataset: 'TRADE', address: '@LANDING/2026-12-22/trades.csv' }] } };

let planner: WasmGrammar;
before(async () => { planner = await loadPlanner(); });

interface Asked { readonly method: string; readonly url: string; readonly headers: Readonly<Record<string, string>>; readonly body?: { readonly statement: string } }

/** Snowflake as this test has it: a request taken, `waits` times not done yet, then its answer. */
function standIn(waits: number, ends: { readonly rows?: readonly (readonly (string | null)[])[]; readonly refused?: string; readonly status?: number }): { readonly on: PageSnowflake; readonly asked: Asked[] } {
  const asked: Asked[] = [];
  let left = waits;
  let signedIn = 0;
  let stopped = false;
  const running = { status: 202, body: { statementHandle: 'whole', message: 'Asynchronous execution in progress.' } };
  const said = (method: string, path: string): { readonly status: number; readonly body: object } => {
    if (method === 'POST' && path.endsWith('/cancel')) {
      stopped = true;
      return { status: 200, body: { message: 'successfully canceled execution' } };
    }
    if (stopped) return { status: 422, body: { code: '000604', message: 'SQL execution canceled' } };
    if (method === 'POST' && ends.status !== undefined) return { status: ends.status, body: { message: ends.refused } };
    if (method === 'POST' || (path === '/whole' && left-- > 0)) return running;
    if (ends.refused !== undefined) return { status: 422, body: { message: ends.refused } };
    if (path === '/whole') return { status: 200, body: { statementHandles: ['first', 'last'], data: [['Multiple statements executed successfully.']] } };
    assert.equal(path, '/last', "the plan's answer is its last statement's");
    return { status: 200, body: { data: ends.rows, resultSetMetaData: { partitionInfo: [{ rowCount: ends.rows?.length }] } } };
  };
  return { asked, on: {
    signIn: async () => ({ token: `token-${++signedIn}`, kind: 'OAUTH' }),
    fetch: async (input, init) => {
      const url = String(input);
      asked.push({ method: init!.method!, url, headers: init!.headers as Record<string, string>, ...(init!.body ? { body: JSON.parse(String(init!.body)) as Asked['body'] } : {}) } as Asked);
      const { status, body } = said(init!.method!, url.replace(/^.*\/api\/v2\/statements/, '').replace(/\?.*/, ''));
      return new Response(JSON.stringify(body), { status });
    },
  } };
}

/** Snowflake as it answers each request in turn: a status, and a body as JSON unless it is a text. */
function inTurn(...answers: readonly (readonly [number, object | string])[]): { readonly on: PageSnowflake; readonly asked: string[] } {
  const asked: string[] = [];
  return { asked, on: {
    signIn: async () => ({ token: 't', kind: 'OAUTH' }),
    fetch: async (input, init) => {
      const [status, body] = answers[asked.push(`${init!.method} ${String(input).replace(/^.*\/statements/, '')}`) - 1]!;
      return new Response(typeof body === 'string' ? body : JSON.stringify(body), { status });
    },
  } };
}
const TAKEN = [202, { statementHandle: 'whole' }] as const;
const DONE = [200, { statementHandles: ['first', 'last'] }] as const;
const ROWS = [200, { data: [['TRADE', '1', '0', '2', '2', '0', '0']] }] as const;

/** A failure of the statement that begins on `line`, among several, as Snowflake's splitter words it: a load's own is the
 *  third, each before it on one line and what parts them on one of its own. */
const among = (own: string, line = 5): string => 'JavaScript execution error: Uncaught Execution of multiple statements failed on statement "DECLARE n INTEGER; ..."'
  + ` (at line ${line}, position 0).\n${own} in SYSTEM$MULTISTMT at '    throw \`Execution of multiple statements failed\`' position 4\nstackstrace: \nSYSTEM$MULTISTMT line: 10`;

describe("a page's commands on Snowflake", () => {
  it('go as one request, the plan whole, by the person signed in, and answer its rows by their types', async () => {
    // a script's Booleans are digits, as the account answered them
    const { on: snowflake, asked } = standIn(2, { rows: [['TRADE', '1', '0', '2', '2', '0', '9007199254740993'], ['FILL', '1', '1', null, null, null, null]] });
    const answered = await commandOnSnowflake(snowflake, planner, MODEL, FIXTURE.deployment, AT);
    assert.deepEqual(answered.columns.map((c) => c.name), ['dataset', 'batch', 'already_landed', 'incoming', 'inserted', 'updated', 'terminated']);
    assert.deepEqual(answered.rows, [['TRADE', 1, false, 2, 2, 0, 9007199254740993n], ['FILL', 1, true, null, null, null, null]]);
    await assert.rejects(commandOnSnowflake(standIn(0, { rows: [['TRADE', '1', 'Y']] }).on, planner, MODEL, FIXTURE.deployment, AT), { message: "Snowflake answered 'Y' for a Boolean" });
    const at = 'https://my_org-acme.us-east-2.aws.snowflakecomputing.com/api/v2/statements';
    assert.deepEqual(asked.map((a) => `${a.method} ${a.url}`), [`POST ${at}?async=true`, `GET ${at}/whole`, `GET ${at}/whole`, `GET ${at}/whole`, `GET ${at}/last`]);
    assert.deepEqual(asked.map((a) => [a.headers.Authorization, a.headers['X-Snowflake-Authorization-Token-Type']]), [1, 2, 3, 4, 5].map((n) => [`Bearer token-${n}`, 'OAUTH']));
    // every statement of the plan, in its order, and nothing else; the names as Snowflake reads them where they are written
    const plan = JSON.parse((await planner.deploymentPlan(MODEL, FIXTURE.deployment, AT)).plan) as { root: { steps: { steps?: { _type: string; sql?: string }[]; sql?: { statement: string; target: { session: string[] } } }[] } };
    const [load, answers] = plan.root.steps;
    assert.deepEqual(load!.steps!.map((s) => s._type), ['statement', 'located']);
    const { statement, ...where } = asked[0]!.body!;
    assert.deepEqual(statement.split('\n;\n'), [...answers!.sql!.target.session, load!.steps![0]!.sql, answers!.sql!.statement]);
    assert.deepEqual(where, { database: 'LAKE', warehouse: 'LOAD_WH', role: 'Loader', parameters: { MULTI_STATEMENT_COUNT: '0' } });
  });

  it('refresh and deploy as they load', async () => {
    for (const command of [{ refresh: { ingest: 'feed::Views' } }, { deploy: {} }] as const) {
      const { on: snowflake, asked } = standIn(0, { rows: [] });
      assert.deepEqual((await commandOnSnowflake(snowflake, planner, MODEL, FIXTURE.deployment, command)).rows, []);
      assert.match(asked[0]!.body!.statement, 'refresh' in command ? /BY_SYMBOL/ : /CREATE OR REPLACE VIEW/);
    }
  });

  it('go on to what follows them, each a request of its own, until one is stopped', async () => {
    const moved: DeploymentCommand = { load: { ingest: 'feed::Moves', request: 'moves-1', files: [{ dataset: 'MOVE', address: '@LANDING/moves.csv' }] } };
    // each request answers its number, but for those `ends` says
    const following = (ends: Readonly<Record<number, () => Response>>): { readonly on: PageSnowflake; readonly sent: string[] } => {
      const sent: string[] = [];
      return { sent, on: {
        signIn: async () => ({ token: 't', kind: 'OAUTH' }),
        fetch: async (input, init) => {
          const [, whole, last] = /\/statements\/(?:whole(\d+)|last(\d+))/.exec(String(input)) ?? [];
          if (whole !== undefined) return ends[Number(whole)]?.() ?? new Response(JSON.stringify({ statementHandles: [`last${whole}`] }));
          if (last !== undefined) return new Response(JSON.stringify({ data: [[`of ${last}`]] }));
          sent.push((JSON.parse(String(init!.body)) as { readonly statement: string }).statement);
          return new Response(JSON.stringify({ statementHandle: `whole${sent.length}` }), { status: 202 });
        },
      } };
    };
    const went = async (on: PageSnowflake, signal?: AbortSignal): Promise<unknown> => {
      const { rows, next } = await commandOnSnowflake(on, planner, MODEL, FIXTURE.deployment, moved, signal);
      return [rows[0]![0], ...next.map((n) => [n.name, 'answer' in n ? n.answer.rows[0]![0] : n.failed])];
    };
    const { on: snowflake, sent } = following({ 3: () => new Response(JSON.stringify({ message: 'LOW is locked' }), { status: 422 }) });
    assert.deepEqual(await went(snowflake), ['of 1', ['feed::Moves', 'of 2'], ['feed::Low', 'LOW is locked'], ['feed::Busy', 'of 4'],
      ['feed::Calls', 'it reads the views of feed::Low, not refreshed']]);
    const plan = async (command: DeploymentCommand): Promise<string> => (await planner.deploymentPlan(MODEL, FIXTURE.deployment, command)).plan;
    for (const [i, ingest] of ['feed::Moves', 'feed::Low', 'feed::Busy'].entries()) {
      const { root } = JSON.parse(await plan({ refresh: { ingest } })) as { readonly root: { readonly steps: readonly { readonly sql: { readonly statement: string } }[] } };
      assert.ok(sent[i + 1]!.endsWith(root.steps.at(-1)!.sql.statement), `${ingest}'s own plan is sent`);
    }
    const stop = new AbortController();
    const { on: stopped, sent: before } = following({ 2: () => {
      if (stop.signal.aborted) return new Response(JSON.stringify({ code: '000604', message: 'SQL execution canceled' }), { status: 422 });
      stop.abort(new Error('the person stopped it'));
      return new Response('{}', { status: 202 });
    } });
    assert.deepEqual(await went(stopped, stop.signal), ['of 1', ['feed::Moves', 'the person stopped it'], ['feed::Low', 'it reads the views of feed::Moves, not refreshed'],
      ['feed::Busy', 'the person stopped it'], ['feed::Calls', 'it reads the views of feed::Low, not refreshed']]);
    assert.equal(before.length, 2, 'nothing is sent after the stop');
  });

  it("say a refusal in lite's words by the plan's own meaning, and any other failure in Snowflake's", async () => {
    const refused = (message: string, status?: number): Promise<unknown> =>
      commandOnSnowflake(standIn(1, { refused: message, ...(status === undefined ? {} : { status }) }).on, planner, MODEL, FIXTURE.deployment, AT);
    await assert.rejects(refused(among(`Uncaught exception of type 'STATEMENT_ERROR' on line 4 at position 6 : Numeric value '${RAISE.SENTINEL}${RAISE.TOKEN}1${RAISE.SENTINEL}' is not recognized`)),
      { message: "there is no file at '@LANDING/2026-12-22/trades.csv'" });
    await assert.rejects(refused(among("SQL compilation error:\nStage 'LANDING' does not exist or not authorized.")),
      { message: "SQL compilation error:\nStage 'LANDING' does not exist or not authorized." });
    await assert.rejects(refused('JWT token is invalid.', 401), { message: 'JWT token is invalid.' });
  });

  it("say which of a deploy's checks refused, by the line Snowflake says its statement begins on", async () => {
    const two = MODEL.replace('feed::desk ]; history', 'feed::desk, feed::Risk ]; history').replace('###Relational', `DataProduct feed::Risk
{ title: 'Risk' accessPoints: [ tables ('Its tables') [ quotes ('Every quote'): LH(|#I{feed::Quotes.QUOTE}#) ] ] }
###Relational`);
    const plan = JSON.parse((await planner.deploymentPlan(two, FIXTURE.deployment, { deploy: {} })).plan) as { root: { steps: { _type: string; sql: { statement: string; target: { session: string[] } } }[] } };
    let line = 1 + plan.root.steps[0]!.sql.target.session.reduce((lines, s) => lines + s.split('\n').length + 1, 0);
    const said: string[] = [];
    for (const step of plan.root.steps) {
      if (step._type === 'check') {
        const { on: snowflake } = standIn(0, { refused: among(`Uncaught exception of type 'STATEMENT_ERROR' on line 1 at position 9 : Numeric value '${RAISE.SENTINEL}${RAISE.TOKEN}1${RAISE.SENTINEL}' is not recognized`, line) });
        said.push(await commandOnSnowflake(snowflake, planner, two, FIXTURE.deployment, { deploy: {} }).then(() => 'deployed', (e: Error) => e.message));
      }
      line += step.sql.statement.split('\n').length + 1;
    }
    assert.deepEqual(said.map((words) => /^the access point (\S+) is deployed as (\S+), and a view or a function of that name is/.exec(words)?.slice(1)),
      [['feed::desk.trades', 'FEED__DESK.TRADES'], ['feed::Risk.quotes', 'FEED__RISK.QUOTES']]);
  });

  it('are stopped in Snowflake too where the page stops them', async () => {
    const { on: snowflake, asked } = standIn(Infinity, {});
    const stop = new AbortController();
    const running = commandOnSnowflake(snowflake, planner, MODEL, FIXTURE.deployment, AT, stop.signal);
    setTimeout(() => stop.abort(new Error('the person stopped it')), 300);
    await assert.rejects(running, { message: 'the person stopped it' });
    assert.deepEqual(asked.slice(-2).map((a) => `${a.method} ${a.url.replace(/^.*\/statements/, '')}`), ['POST /whole/cancel', 'GET /whole'], 'asked to stop, and asked whether it did');
    // one that had ended by then is answered: it has landed
    const late = new AbortController();
    const { on: ending, asked: requests } = inTurn(TAKEN, [202, {}], [422, { message: 'it has ended' }], DONE, ROWS);
    setTimeout(() => late.abort(new Error('too late')), 50);
    assert.deepEqual((await commandOnSnowflake(ending, planner, MODEL, FIXTURE.deployment, AT, late.signal)).rows, [['TRADE', 1, false, 2, 2, 0, 0]]);
    assert.equal(requests[2], 'POST /whole/cancel');
    // and one that Snowflake was too busy to take is asked again
    const again = new AbortController();
    const { on: busy, asked: more } = inTurn(TAKEN, [202, {}], [429, { message: 'Too many requests' }], [202, {}], [200, {}], [422, { code: '000604', message: 'SQL execution canceled' }]);
    setTimeout(() => again.abort(new Error('stopped')), 50);
    await assert.rejects(commandOnSnowflake(busy, planner, MODEL, FIXTURE.deployment, AT, again.signal), { message: 'stopped' });
    assert.deepEqual(more.slice(1), ['GET /whole', 'POST /whole/cancel', 'GET /whole', 'POST /whole/cancel', 'GET /whole']);
    const early = standIn(0, { rows: [] });
    await assert.rejects(commandOnSnowflake(early.on, planner, MODEL, FIXTURE.deployment, AT, AbortSignal.abort(new Error('before it began'))), { message: 'before it began' });
    assert.deepEqual(early.asked, []);
  });

  it('are waited for where Snowflake answers that it is asked too often', async () => {
    const busy = [429, { message: 'Too many requests' }] as const;
    const { on: snowflake, asked } = inTurn(TAKEN, busy, DONE, busy, ROWS);
    assert.deepEqual((await commandOnSnowflake(snowflake, planner, MODEL, FIXTURE.deployment, AT)).rows, [['TRADE', 1, false, 2, 2, 0, 0]]);
    assert.deepEqual(asked, ['POST ?async=true', 'GET /whole', 'GET /whole', 'GET /last', 'GET /last']);
    await assert.rejects(commandOnSnowflake(inTurn(busy).on, planner, MODEL, FIXTURE.deployment, AT), { message: 'Too many requests' }, 'one not taken is a refusal');
  });

  it('say that they may have landed where how they ended is not learnt, and that they are refused where they were not taken', async () => {
    const said = (on: PageSnowflake): Promise<string> => commandOnSnowflake(on, planner, MODEL, FIXTURE.deployment, AT).then(() => 'answered', (e: Error) => e.message);
    const notKnown = (why: string): string => `how the command ended is not known (${why}): it may still be running, or have landed. The same command again lands nothing twice`;
    assert.equal(await said(inTurn(TAKEN, [503, '<html>busy</html>']).on), notKnown('Snowflake answered 503'));
    assert.equal(await said(inTurn([504, '<html>slow</html>']).on), notKnown('Snowflake answered 504'));
    assert.equal(await said(inTurn(TAKEN, [401, { message: 'JWT token is invalid.' }]).on), notKnown('JWT token is invalid.'));
    let asked = 0;
    const signedOut = { ...inTurn(TAKEN).on, signIn: async () => (asked++ === 0 ? { token: 't', kind: 'OAUTH' as const } : assert.fail('signed out')) };
    assert.equal(await said(signedOut), notKnown('signed out'));
    assert.equal(await said({ signIn: () => Promise.reject(new Error('nobody signed in')) }), 'nobody signed in', 'nothing was sent');
    assert.equal(await said(inTurn([404, '<html>no such account</html>']).on), 'Snowflake answered 404');
  });

  it('are refused by name, before anybody is signed in, where a page cannot run them', async () => {
    const nobody: PageSnowflake = { signIn: () => assert.fail('no token is asked for'), fetch: () => assert.fail('nothing is sent') };
    const held: DeploymentCommand = { load: { ingest: 'feed::Trades', files: [{ dataset: 'TRADE', name: 'trades.csv', size: 1, digest: 'a'.repeat(64) }] } };
    await assert.rejects(commandOnSnowflake(nobody, planner, MODEL, FIXTURE.deployment, held), (e: unknown) => e instanceof PlanRefusal
      && e.message === "the file 'trades.csv' is sent to its database by its runner, and a page sends this one none: name it by the address its database reads it at");
    await assert.rejects(commandOnSnowflake(nobody, planner, on("type: DuckDB; specification: DuckDB { path: 'h.duckdb'; }; auth: Test;"), FIXTURE.deployment, { deploy: {} }),
      { message: 'a plan of a DuckDB database is not run on this Snowflake one' });
    // the token goes to the account's address: a model that would send it elsewhere is refused
    for (const account of ['evil.example/x?', 'evil.example#', 'u@evil.example', 'evil.example:443/']) {
      await assert.rejects(commandOnSnowflake(nobody, planner, cloud(`name: 'l'; account: '${account}'; warehouse: 'w'; region: 'r';`), FIXTURE.deployment, { deploy: {} }),
        { message: `'${account}' is no part of a Snowflake account's address` });
    }
    await assert.rejects(commandOnSnowflake(nobody, planner, cloud("name: 'l'; account: 'a'; warehouse: 'w'; region: 'r'; accountType: Private;"), FIXTURE.deployment, { deploy: {} }),
      { message: "connection 'feed::History' names the account type Private: Snowflake's are VPS and MultiTenant" });
  });
});
