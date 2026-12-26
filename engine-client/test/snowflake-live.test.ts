// A PAGE'S COMMANDS ON A SNOWFLAKE ACCOUNT (doors/snowflake.ts), by the account whose properties file the run names, as
// //core:history_loads_snowflake_test has it: a load of a file on a stage, the same again, a refresh, a deploy, and what is
// refused, each sent by the page's own door over HTTPS. Everything is made in two schemas of the test's own, dropped after.
// By hand and with the label run-cloud: a run needs the account and costs money.

import assert from 'node:assert/strict';
import { createHash, createPrivateKey, createPublicKey, randomUUID, sign } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { after, before, describe, it } from 'node:test';

import { commandOnSnowflake, type PageSnowflake } from '../src/doors/snowflake.ts';
import type { WasmGrammar } from '../src/legend/wasm-grammar.ts';
import { loadPlanner } from './planner.ts';
import { unplannedPlan } from './unplanned.ts';

// a Java properties file, which writes a colon or an equals sign after a backslash
const said = new Map(readFileSync(process.env.LEGENDLITE_PCT_CLOUD_PROPERTIES!, 'utf8').split('\n').filter((l) => !l.startsWith('#') && l.includes('='))
  .map((l) => [l.slice(0, l.indexOf('=')).trim(), l.slice(l.indexOf('=') + 1).trim().replace(/\\(.)/g, '$1')] as const));
const property = (name: string): string => said.get(name) ?? assert.fail(`the account's properties say no ${name}`);
const [, account, region, cloudType, role] = /\/\/([^.]+)\.([^.]+)\.([^.]+)\.snowflakecomputing\.com\/.*[?&]role=([^&]+)/.exec(property('snowflake.url'))
  ?? assert.fail("the account's address says its region, its cloud and a role");

/** The person signed in: the test's user, by a token its own key signs. */
function signedIn(): PageSnowflake {
  const key = createPrivateKey({ key: readFileSync(property('snowflake.property.private_key_file')), passphrase: property('snowflake.property.private_key_file_pwd') });
  const print = createHash('sha256').update(createPublicKey(key).export({ type: 'spki', format: 'der' })).digest('base64');
  const user = `${account!.toUpperCase()}.${property('snowflake.property.user').toUpperCase()}`;
  const now = Math.floor(Date.now() / 1000);
  const text = [{ alg: 'RS256', typ: 'JWT' }, { iss: `${user}.SHA256:${print}`, sub: user, iat: now, exp: now + 1800 }]
    .map((part) => Buffer.from(JSON.stringify(part)).toString('base64url')).join('.');
  const token = `${text}.${sign('RSA-SHA256', Buffer.from(text), key).toString('base64url')}`;
  return { signIn: async () => ({ token, kind: 'KEYPAIR_JWT' }) };
}

const OWN = `lite_page_${randomUUID().slice(0, 8)}`;
const MODEL = `###Lakehouse
Ingest ${OWN}::Trades Delta<CSV(parseHeader=true, quoteCharacter='"')> writeMode=AppendOnly datasetGroup=${OWN}
[ TRADE( ID: Varchar(20)[1], SYMBOL: Varchar(12)[1], QTY: BigInt[1] ) pk=[ ID ]; ]
Ingest ${OWN}::Views datasetGroup=${OWN}
[ BY_SYMBOL( |#I{${OWN}::Trades.TRADE}#->groupBy(~[SYMBOL], ~[QTY: x | $x.QTY : y | $y->sum()]) ) pk=[ SYMBOL ] writeMode=BatchMilestoned; ]
Ingest ${OWN}::Follows datasetGroup=${OWN} autoTrigger=true
[ LARGE( |#I{${OWN}::Trades.TRADE}#->filter(t|$t.QTY > 1)->select(~[ID]) ) pk=[ ID ] writeMode=BatchMilestoned; ]
Deployment ${OWN}::OnSnowflake { deploys: [ ${OWN}::Trades, ${OWN}::Views, ${OWN}::Follows, ${OWN}::Desk, ${OWN}::Risk ]; history: ${OWN}::Cloud; }
###DataProduct
DataProduct ${OWN}::Desk
{
  title: 'Desk'
  accessPoints: [ tables ('Its tables') [
    symbols ('What is held of each symbol'): LH(|#I{${OWN}::Views.BY_SYMBOL}#),
    held ('What is held of one'): LH(symbol: String[1]|#I{${OWN}::Views.BY_SYMBOL}#->filter(v|$v.SYMBOL == $symbol))
  ] ]
}
DataProduct ${OWN}::Risk
{
  title: 'Risk'
  accessPoints: [ tables ('Its tables') [ trades ('Every trade'): LH(|#I{${OWN}::Trades.TRADE}#) ] ]
}
###Relational
Database ${OWN}::DB ( )
###Connection
RelationalDatabaseConnection ${OWN}::Cloud
{
  store: ${OWN}::DB; type: Snowflake;
  specification: Snowflake { name: '${property('snowflake.database')}'; account: '${account}'; warehouse: '${property('snowflake.warehouse')}'; region: '${region}'; cloudType: '${cloudType}'; role: '${role}'; };
  auth: SnowflakePublic { publicUserName: 'u'; privateKeyVaultReference: 'K'; passPhraseVaultReference: 'P'; };
}
`;

let on: PageSnowflake;
let planner: WasmGrammar;

/** A statement of the test's own: its rows. */
async function asked(statement: string): Promise<(string | null)[][]> {
  const { token, kind } = await on.signIn();
  const answer = await fetch(`https://${account}.${region}.${cloudType}.snowflakecomputing.com/api/v2/statements`, { method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'X-Snowflake-Authorization-Token-Type': kind, Accept: 'application/json', 'Content-Type': 'application/json' },
    body: JSON.stringify({ statement, database: property('snowflake.database').toUpperCase(), warehouse: property('snowflake.warehouse').toUpperCase(), role: role!.toUpperCase() }) });
  const { data, message } = await answer.json() as { data?: (string | null)[][]; message?: string };
  assert.equal(answer.status, 200, String(message));
  return data ?? [];
}

const file = (path: string, rows: string): Promise<unknown> => asked(`COPY INTO '@${OWN}.LANDING/${path}' FROM (SELECT column1 AS ID, column2 AS SYMBOL, column3 AS QTY FROM VALUES ${rows})`
  + ` FILE_FORMAT = (TYPE = CSV COMPRESSION = NONE FIELD_OPTIONALLY_ENCLOSED_BY = '"') SINGLE = TRUE HEADER = TRUE`);

describe("a page's commands on a Snowflake account", () => {
  before(async () => {
    on = signedIn();
    planner = await loadPlanner();
    await asked(`CREATE SCHEMA ${OWN}`);
    await asked(`CREATE STAGE ${OWN}.LANDING`);
    await Promise.all([file('day/trades.csv', "('a', 'AAPL', 10), ('b', 'MSFT', 5), ('c', 'AAPL', 1)"), file('day/trades.csv_old', "('z', 'IBM', 9)")]);
  });
  after(async () => {
    for (const [, name] of await asked(`SHOW TERSE SCHEMAS LIKE '${OWN}%'`)) await asked(`DROP SCHEMA "${name}"`);
  });

  it('land a file where it is, once, refresh the views of it, and deploy them for any tool to read', async () => {
    const command = (address: string, request: string) => commandOnSnowflake(on, planner, MODEL, `${OWN}::OnSnowflake`,
      { load: { ingest: `${OWN}::Trades`, request, files: [{ dataset: 'TRADE', address }] } });
    const landed = await command('@LANDING/day/trades.csv', 'eod');
    assert.deepEqual(landed.columns.map((c) => c.name), ['dataset', 'batch', 'already_landed', 'incoming', 'inserted', 'updated', 'terminated']);
    assert.deepEqual(landed.rows, [['TRADE', 1, false, 3, 3, 0, 0]]);
    // the marked ingest that reads it follows, and is left as it is where the same load is given again
    const followed = (run: typeof landed) => run.next.map((n) => [n.name, 'answer' in n ? n.answer.rows : n.failed]);
    assert.deepEqual(followed(landed), [[`${OWN}::Follows`, [['LARGE', 1, false, 2, 2, 0, 0, `${OWN}::Trades 1`]]]]);
    const again = await command('@LANDING/day/trades.csv', 'eod');
    assert.deepEqual(again.rows, [['TRADE', 1, true, 3, 3, 0, 0]]);
    assert.deepEqual(followed(again), [[`${OWN}::Follows`, [['LARGE', 1, true, 2, 2, 0, 0, `${OWN}::Trades 1`]]]]);
    await assert.rejects(command('@LANDING/day/trades.csv_old', 'eod'), { message: 'the request eod has landed with other files: another delivery needs an id of its own' });
    await assert.rejects(command('@LANDING/day/gone.csv', 'gone'), { message: "there is no file at '@LANDING/day/gone.csv'" });
    // stopped while it runs, it lands nothing: the load's plan, with a wait before its rows are read as its one change
    const slow = { deploymentPlan: async (...asked: Parameters<WasmGrammar['deploymentPlan']>) => {
      const planned = await planner.deploymentPlan(...asked);
      return { ...planned, plan: unplannedPlan(planned.plan.replace('COPY INTO', 'CALL SYSTEM$WAIT(60); COPY INTO')) };
    } };
    await assert.rejects(commandOnSnowflake(on, slow, MODEL, `${OWN}::OnSnowflake`, { load: { ingest: `${OWN}::Trades`, request: 'stopped', files: [{ dataset: 'TRADE', address: '@LANDING/day/trades.csv' }] } },
      AbortSignal.timeout(6000)), { name: 'TimeoutError' });
    assert.deepEqual(await asked(`SELECT COUNT(*) FROM ${OWN}.TRADE`), [['3']]);
    const refreshed = await commandOnSnowflake(on, planner, MODEL, `${OWN}::OnSnowflake`, { refresh: { ingest: `${OWN}::Views` } });
    assert.deepEqual(refreshed.rows.map((r) => r.slice(0, 5)), [['BY_SYMBOL', 1, false, 2, 2]]);
    const deploy = () => commandOnSnowflake(on, planner, MODEL, `${OWN}::OnSnowflake`, { deploy: {} });
    // a name the second product needs is somebody else's: its own check says so, of the two that a deploy of two makes
    await asked(`CREATE SCHEMA ${OWN}__RISK`);
    await asked(`CREATE VIEW ${OWN}__RISK.TRADES AS SELECT 1 AS X`);
    await assert.rejects(deploy(), (e: Error) => e.message.startsWith(`the access point ${OWN}::Risk.trades is deployed as ${OWN.toUpperCase()}__RISK.TRADES, and a view or a function of that name is`));
    await asked(`DROP VIEW ${OWN}__RISK.TRADES`);
    assert.deepEqual((await deploy()).rows, [[`${OWN}::Desk.symbols`, `${OWN.toUpperCase()}__DESK.SYMBOLS`, 'view'],
      [`${OWN}::Desk.held`, `${OWN.toUpperCase()}__DESK.HELD`, 'function'], [`${OWN}::Risk.trades`, `${OWN.toUpperCase()}__RISK.TRADES`, 'view']]);
    assert.deepEqual(await asked(`SELECT SYMBOL, QTY FROM ${OWN}__DESK.SYMBOLS ORDER BY 1`), [['AAPL', '11'], ['MSFT', '5']]);
    assert.deepEqual(await asked(`SELECT QTY FROM TABLE(${OWN}__DESK.HELD('AAPL'))`), [['11']]);
  });
});
