// THE DOOR TO A DEPLOYMENT'S COMMANDS ON SNOWFLAKE, FROM A PAGE (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md):
// a refresh, a deploy, or a load of files that Snowflake reads where they are, asked of the planner outside any run, then
// its whole plan sent to Snowflake's SQL API as one request, by the person who is signed in. One request, since what a plan
// makes for its session lives as long as that request. The plan holds all the SQL; Snowflake's own grants say who may.

import { wholePlan, type PlanRows, type WholePlan, type WholeStatement } from '../plan-runner.ts';
import type { DeploymentSource } from '../planner-sources.ts';
import { failure } from '../raised.ts';
import type { DeploymentCommand } from '../requests.ts';
import { inRun, sending } from '../run-frame.ts';

/** A token a person is signed in to Snowflake with, and its kind as Snowflake names it. */
export interface SnowflakeToken {
  readonly token: string;
  readonly kind: 'OAUTH' | 'KEYPAIR_JWT' | 'PROGRAMMATIC_ACCESS_TOKEN';
}

/** A person's Snowflake, as a page has it: their token, asked for at each request, since one ends; and what sends the
 *  requests, the page's own `fetch` unless said. */
export interface PageSnowflake {
  signIn(): Promise<SnowflakeToken>;
  readonly fetch?: typeof globalThis.fetch;
}

/** `command` on `deployment` of `model`, planned by `planner` and run on the Snowflake account the model names. Stopped by
 *  `signal`, it asks Snowflake to stop too: what had landed by then stays. */
export async function commandOnSnowflake(on: PageSnowflake, planner: DeploymentSource, model: string, deployment: string,
  command: DeploymentCommand, signal?: AbortSignal): Promise<PlanRows> {
  const plan = wholePlan(await planner.deploymentPlan(model, deployment, command), 'Snowflake');
  return inRun("a deployment's command", () => run(on, plan, signal));
}

/** An account as the model's connection names it (ConnectionSpecification.Snowflake). */
interface Account {
  readonly accountName: string; readonly region?: string; readonly cloudType?: string; readonly accountType?: string; readonly organization?: string;
  readonly databaseName: string; readonly warehouseName: string; readonly role?: string;
}

/** What Snowflake's SQL API says of a request: what it answers, or why not. */
interface Said {
  readonly statementHandle?: string;
  readonly statementHandles?: readonly string[];
  readonly message?: string;
  readonly data?: readonly (readonly (string | null)[])[];
  readonly resultSetMetaData?: { readonly partitionInfo?: readonly unknown[] };
}

async function run(on: PageSnowflake, plan: WholePlan, signal: AbortSignal | undefined): Promise<PlanRows> {
  const account = plan.connection.specification as Account;
  const api = `https://${address(account)}/api/v2/statements`;
  const fetch = on.fetch ?? globalThis.fetch;
  const ask = async (method: 'GET' | 'POST', path: string, body?: object): Promise<{ readonly status: number; readonly said: Said }> => {
    const { token, kind } = await on.signIn();
    const answer = await fetch(api + path, { method,
      headers: { Authorization: `Bearer ${token}`, 'X-Snowflake-Authorization-Token-Type': kind, Accept: 'application/json', 'Content-Type': 'application/json' },
      ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
    return { status: answer.status, said: await answer.json() as Said };
  };
  signal?.throwIfAborted();
  sending("Snowflake's SQL API");
  let { status, said } = await ask('POST', '?async=true', { statement: together(plan.statements), database: named(account.databaseName),
    warehouse: named(account.warehouseName), ...(account.role === undefined ? {} : { role: named(account.role) }), parameters: { MULTI_STATEMENT_COUNT: '0' } });
  const handle = said.statementHandle;
  for (let wait = 200; status === 202; wait = Math.min(wait * 1.5, 5000)) {
    await rest(wait, signal);
    if (signal?.aborted) {
      await ask('POST', `/${handle}/cancel`, {});
      signal.throwIfAborted();
    }
    ({ status, said } = await ask('GET', `/${handle}`));
  }
  if (status === 200) ({ status, said } = await ask('GET', `/${said.statementHandles?.at(-1)}`));
  if (status !== 200) throw refused(said.message ?? `Snowflake answered ${status}`, plan.statements);
  if ((said.resultSetMetaData?.partitionInfo?.length ?? 1) > 1) throw new Error("a command's answer came in several parts, which a page does not read");
  return { columns: plan.columns, rows: (said.data ?? []).map((row) => row.map((text, i) => typed(plan.columns[i]!.type, text))) };
}

/** The statements as the one text a request takes. */
function together(statements: readonly WholeStatement[]): string {
  return statements.map((s) => s.sql).join('\n;\n');
}

/** A request's failure: Snowflake's own words of the statement that failed, without those of its splitter around them,
 *  which name the line of the text it begins on; a raise of lite's by that statement's own sites. */
function refused(message: string, statements: readonly WholeStatement[]): Error {
  const [, line, words] = /^JavaScript execution error: .*? \(at line (\d+), position \d+\)\.\n(.*) in SYSTEM\$MULTISTMT at '/s.exec(message) ?? [];
  let begins = 1;
  const failed = statements.find((s) => {
    const here = begins === Number(line);
    begins += s.sql.split('\n').length + 1;
    return here;
  });
  return failure(words ?? message, failed?.sql ?? together(statements), {}, failed?.sites ?? []);
}

/** Some milliseconds, fewer where `signal` ends them. */
function rest(ms: number, signal: AbortSignal | undefined): Promise<void> {
  return new Promise((done) => {
    const end = (): void => {
      clearTimeout(timer);
      signal?.removeEventListener('abort', end);
      done();
    };
    const timer = setTimeout(end, signal?.aborted ? 0 : ms);
    signal?.addEventListener('abort', end);
  });
}

/** The account's own address, its parts put together as Java's runner puts them (exec.SnowflakeConnector). The person's
 *  token goes there, so each part is a name and nothing that would make it another site's. */
function address(a: Account): string {
  const parts = a.accountType === 'VPS' ? [a.accountName, a.organization, a.region, a.cloudType, 'privatelink']
    : a.accountType === 'MultiTenant' ? [a.accountName, a.region, 'privatelink'] : [a.accountName, a.region, a.cloudType];
  const said = parts.filter((p) => p !== undefined);
  const other = said.find((p) => !/^[\w-]+(\.[\w-]+)*$/.test(p));
  if (other !== undefined) throw new Error(`'${other}' is no part of a Snowflake account's address`);
  return [...said, 'snowflakecomputing.com'].join('.');
}

/** A name as the model writes it, which the API takes in its own case alone: in capitals unless in quotes, as Snowflake reads
 *  one everywhere else. */
function named(name: string): string {
  return /^".*"$/s.test(name) ? name.slice(1, -1).replaceAll('""', '"') : name.toUpperCase();
}

/** A Boolean as the API writes one: a word where a query answers it, a digit where a script does, as every command's is. */
const BOOLEANS = new Map([['true', true], ['1', true], ['false', false], ['0', false]]);

/** How each type a command answers is read: the API writes every value as a text. */
const READ: Readonly<Record<string, (text: string) => unknown>> = {
  String: (text) => text,
  Boolean: (text) => {
    const value = BOOLEANS.get(text);
    if (value === undefined) throw new Error(`Snowflake answered '${text}' for a Boolean`);
    return value;
  },
  Integer: (text) => (Number.isSafeInteger(Number(text)) ? Number(text) : BigInt(text)),
};

function typed(type: string, text: string | null): unknown {
  const read = READ[type];
  if (read === undefined) throw new Error(`a command answers no ${type}`);
  return text === null ? null : read(text);
}
