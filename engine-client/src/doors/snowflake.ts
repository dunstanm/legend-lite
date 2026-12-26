// THE DOOR TO A DEPLOYMENT'S COMMANDS ON SNOWFLAKE, FROM A PAGE (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md):
// a refresh, a deploy, or a load of files that Snowflake reads where they are, asked of the planner outside any run, then
// its whole plan sent to Snowflake's SQL API as one request, by the person who is signed in; then each command that follows
// it, the same way. One request, since what a plan makes for its session lives as long as that request. The plan holds all
// the SQL; Snowflake's own grants say who may. Snowflake takes no file from a page: one that a person chose on their computer
// is sent to a store Snowflake reads, by a link the page is handed, and loaded from there.

import { readUnlike, wholePlan, type PlanRows, type WholePlan, type WholeStatement } from '../plan-runner.ts';
import type { DeploymentSource, FileLinesCheck } from '../planner-sources.ts';
import { failure } from '../raised.ts';
import type { DeploymentCommand } from '../requests.ts';
import { inRun, sending } from '../run-frame.ts';
import { commandRun, type RunAnswer } from './command-run.ts';
import { heldFile, type HeldFile, type PageFile } from './deployment.ts';

/** A token a person is signed in to Snowflake with, and its kind as Snowflake names it. */
export interface SnowflakeToken {
  readonly token: string;
  readonly kind: 'OAUTH' | 'KEYPAIR_JWT' | 'PROGRAMMATIC_ACCESS_TOKEN';
}

/** Where one file is sent: a link that takes it, the headers the link was signed with, and the address that Snowflake reads
 *  the file at then. The address is another each time, for the same file too: a load takes away what is there as it ends, and
 *  would take another load's. Whoever has a link can send by it, so nothing here says it to anybody. */
export interface FileLink {
  readonly link: string;
  readonly headers: Readonly<Record<string, string>>;
  readonly address: string;
}

/** A person's Snowflake, as a page has it: their token, asked for at each request, since one ends; what gives a link for a
 *  file, by its name, its size and its SHA-256, where files are sent from the page at all; and what sends the requests, the
 *  page's own `fetch` unless said. */
export interface PageSnowflake {
  signIn(): Promise<SnowflakeToken>;
  readonly link?: (file: { readonly name: string; readonly size: number; readonly digest: string }) => Promise<FileLink>;
  readonly fetch?: typeof globalThis.fetch;
}

type Load = Extract<DeploymentCommand, { readonly load: unknown }>['load'];

/** A command as a page gives it for Snowflake: a load's file by the address it has, or by its bytes, which are sent first. */
export type SnowflakeCommand =
  | { readonly load: Omit<Load, 'files'> & { readonly files: readonly (PageFile | Load['files'][number])[] } }
  | DeploymentCommand;

/** `command` on `deployment` of `model`, planned by `planner` and run on the Snowflake account the model names; then what
 *  follows it, each command the same way, a request of its own. A file it is given by its bytes is there for its load alone,
 *  which takes it away as it ends. Stopped by `signal`, the one that runs has Snowflake stop it, and is answered as ever
 *  where it had ended by then; what would follow is not sent. Where how one ended cannot be learnt, its failure says that it
 *  may have landed. */
export async function commandOnSnowflake(on: PageSnowflake, planner: DeploymentSource & FileLinesCheck, model: string, deployment: string,
  command: SnowflakeCommand, signal?: AbortSignal): Promise<RunAnswer<PlanRows>> {
  const files = 'load' in command ? await Promise.all(command.load.files.map((f) => ('bytes' in f ? linked(on, f) : f))) : [];
  const chosen = files.filter((f) => 'to' in f);
  const asked = 'load' in command ? { load: { ...command.load,
    files: files.map((f) => ('to' in f ? { dataset: f.file.dataset, address: f.to.address, digest: f.file.digest, sent: true as const } : f)) } } : command;
  return commandRun(planner, model, deployment, asked, async (planned) => {
    const plan = wholePlan(planned, 'Snowflake');
    const sent = plan.files.flatMap(({ address, format }) => chosen.filter((f) => f.to.address === address).map((f) => ({ ...f, format })));
    for (const { file, format } of sent) if (readUnlike(format) !== undefined) await planner.fileLines('Snowflake', { name: file.name, format }, file.bytes);
    for (const each of sent) await send(on, each, signal);
    return inRun("a deployment's command", () => run(on, plan, signal));
  });
}

/** A file that is on its way to its load: what is sent, and where. */
interface Chosen { readonly file: HeldFile; readonly to: FileLink }

async function linked(on: PageSnowflake, chosen: PageFile): Promise<Chosen> {
  if (on.link === undefined) throw new Error(`the file '${chosen.name}' is on this computer, and this page is given no link to send it by: name it by the address Snowflake reads it at`);
  const file = await heldFile(chosen);
  return { file, to: await on.link({ name: file.name, size: file.size, digest: file.digest }) };
}

/** `file` sent as it is, and its store held to it: nobody reads it again before Snowflake does, so the store's own answer has
 *  to say that this file is what it kept. */
async function send(on: PageSnowflake, { file, to }: Chosen, signal: AbortSignal | undefined): Promise<void> {
  const not = (why: string): Error => new Error(`the file '${file.name}' was not loaded: ${why}`);
  let answer: Response;
  let said: string;
  try {
    answer = await (on.fetch ?? globalThis.fetch)(to.link, { method: 'PUT', headers: to.headers, body: file.bytes as Uint8Array<ArrayBuffer>, redirect: 'error', ...(signal && { signal }) });
    said = await answer.text();
  } catch {
    signal?.throwIfAborted();
    // without the failure's own words, which may hold the link
    throw not('the store its link leads to could not be reached, or takes no file from this page');
  }
  if (!answer.ok) {
    // S3's code and message alone: the rest of what it says holds parts of the link
    const [code, message] = ['Code', 'Message'].map((name) => new RegExp(`<${name}>([^<]*)</${name}>`).exec(said)?.[1]);
    throw not(`its store answered ${answer.status}${code === undefined ? '' : ` ${code}`}${message === undefined ? '' : `: ${message}`}`);
  }
  const its = btoa(String.fromCharCode(...file.digest.match(/../g)!.map((byte) => Number.parseInt(byte, 16))));
  if (answer.headers.get('x-amz-checksum-sha256') !== its) throw not('its store does not answer that it kept this very file (by x-amz-checksum-sha256, which it must let a page read)');
}

/** An account as the model's connection names it (ConnectionSpecification.Snowflake). */
interface Account {
  readonly accountName: string; readonly region?: string; readonly cloudType?: string; readonly accountType?: string; readonly organization?: string;
  readonly databaseName: string; readonly warehouseName: string; readonly role?: string;
}

/** What Snowflake's SQL API says of a request: what it answers, or why not. */
interface Said {
  readonly message: string;
  readonly code?: string;
  readonly statementHandle?: string;
  readonly statementHandles?: readonly string[];
  readonly data?: readonly (readonly (string | null)[])[];
  readonly resultSetMetaData?: { readonly partitionInfo?: readonly unknown[] };
}

/** The code of a statement that ended because it was asked to. */
const STOPPED = '000604';

async function run(on: PageSnowflake, plan: WholePlan, signal: AbortSignal | undefined): Promise<PlanRows> {
  const account = plan.connection.specification as Account;
  const api = `https://${address(plan.connection.name, account)}/api/v2/statements`;
  const fetch = on.fetch ?? globalThis.fetch;
  // whether Snowflake may have the command: it then runs whether it is asked after or not
  let sent = false;
  const ask = async (method: 'GET' | 'POST', path: string, body?: object): Promise<{ readonly status: number; readonly said: Said }> => {
    try {
      const { token, kind } = await on.signIn();
      sent = true;
      // the person's token goes to the account's address alone
      const answer = await fetch(api + path, { method, redirect: 'error',
        headers: { Authorization: `Bearer ${token}`, 'X-Snowflake-Authorization-Token-Type': kind, Accept: 'application/json', 'Content-Type': 'application/json' },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }) });
      return { status: answer.status, said: { message: `Snowflake answered ${answer.status}`, ...inJson(await answer.text()) } };
    } catch (e) {
      throw sent ? notKnown(e instanceof Error ? e.message : String(e), e) : e;
    }
  };
  signal?.throwIfAborted();
  sending("Snowflake's SQL API");
  const taken = await ask('POST', '?async=true', { statement: together(plan.statements), database: named(account.databaseName),
    warehouse: named(account.warehouseName), ...(account.role === undefined ? {} : { role: named(account.role) }), parameters: { MULTI_STATEMENT_COUNT: '0' } });
  if (taken.status >= 500) throw notKnown(taken.said.message);
  if (taken.status >= 300) throw refused(taken.said.message, plan.statements);

  // the person's stop, until Snowflake has taken it
  let stop = signal;
  const ended = async (handle: string | undefined): Promise<Said> => {
    if (handle === undefined) throw notKnown('Snowflake named no statement to ask after');
    for (let wait = 200; ; wait = Math.min(wait * 1.5, 5000)) {
      const { status, said } = await ask('GET', `/${handle}`);
      if (status === 200) return said;
      if (status === 422 || status === 408) {
        if (said.code === STOPPED) signal?.throwIfAborted();
        throw refused(said.message, plan.statements);
      }
      // 429 is not done yet either: it was asked too often
      if (status !== 202 && status !== 429) throw notKnown(said.message);
      await rest(wait, stop);
      if (stop?.aborted) {
        const asked = await ask('POST', `/${handle}/cancel`, {});
        if (asked.status < 300) stop = undefined;
        // turned away: asked again, unless the command has ended by then
        else await rest(wait, undefined);
      }
    }
  };
  const { data, resultSetMetaData } = await ended((await ended(taken.said.statementHandle)).statementHandles?.at(-1));
  if (data === undefined || (resultSetMetaData?.partitionInfo?.length ?? 1) > 1) throw new Error("the command has landed, and Snowflake's answer is not in the one part a page reads");
  return { columns: plan.columns, rows: data.map((row) => row.map((text, i) => typed(plan.columns[i]!.type, text))) };
}

/** An answer's JSON; none where it is a page of whatever stands before Snowflake. */
function inJson(text: string): Partial<Said> {
  try {
    return JSON.parse(text) as Partial<Said>;
  } catch {
    return {};
  }
}

/** The failure of a command that Snowflake has, or may have, and whose end is not learnt. */
function notKnown(why: string, cause?: unknown): Error {
  return new Error(`how the command ended is not known (${why}): it may still be running, or have landed. The same command again lands nothing twice`, { cause });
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
function address(connection: string, a: Account): string {
  if (a.accountType !== undefined && a.accountType !== 'VPS' && a.accountType !== 'MultiTenant') {
    throw new Error(`connection '${connection}' names the account type ${a.accountType}: Snowflake's are VPS and MultiTenant`);
  }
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
