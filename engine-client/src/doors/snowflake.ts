// THE DOOR TO SNOWFLAKE, FROM A PAGE (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md and
// 2026-12-26-query-from-anywhere.md): a query, or a deployment's command (a refresh, a deploy, or a load of files that
// Snowflake reads where they are), asked of the planner outside any run, then its whole plan sent to Snowflake's SQL API by
// the person who is signed in (snowflake.ts); then each command that follows a command, the same way. The plan holds all the
// SQL; Snowflake's own grants say who may. Snowflake takes no file from a page: one that a person chose on their computer is
// sent to a store Snowflake reads, by a link the page is handed, and loaded from there.

import type { Lambda } from '../../../pure-protocol/src/index.ts';
import { stated, type LiteAnswer } from '../legend/browser-engine.ts';
import { readUnlike, runPlanRows, wholePlan, type PlanRows, type PlanSession, type WholePlan } from '../plan-runner.ts';
import type { QuerySource } from '../planner-sources.ts';
import type { DeploymentCommand, ParameterValue } from '../requests.ts';
import type { Scalar } from '../result.ts';
import { inRun } from '../run-frame.ts';
import { snowflakeRows } from '../snowflake.ts';
import type { SnowflakePerson } from '../snowflake-person.ts';
import { commandRun, type RunAnswer } from './command-run.ts';
import { heldFile, type HeldFile, type PageFile, type PagePlanner } from './deployment.ts';
import { outcomeUnknown, type LiteRuns } from './runs.ts';

export type { SignInAsked, SnowflakePerson, SnowflakeToken } from '../snowflake-person.ts';

/** Where one file is sent: a link that takes it, the headers the link was signed with, and the address that Snowflake reads
 *  the file at then. The address is another each time, for the same file too: a load takes away what is there as it ends, and
 *  would take another load's. Whoever has a link can send by it, so nothing here says it to anybody. */
export interface FileLink {
  readonly link: string;
  readonly headers: Readonly<Record<string, string>>;
  readonly address: string;
}

/** A person's Snowflake, and what gives a link for a file, by its name, its size and its SHA-256, where files are sent from
 *  the page at all. */
export interface PageSnowflake extends SnowflakePerson {
  readonly link?: (file: { readonly name: string; readonly size: number; readonly digest: string }) => Promise<FileLink>;
}

const UNASKED: PlanSession = { databaseType: 'Snowflake', run: () => Promise.reject(new Error('a value that a plan holds asks nothing')) };

type Load = Extract<DeploymentCommand, { readonly load: unknown }>['load'];

/** A command as a page gives it for Snowflake: a load's file by the address it has, or by its bytes, which are sent first. */
export type SnowflakeCommand =
  | { readonly load: Omit<Load, 'files'> & { readonly files: readonly (PageFile | Load['files'][number])[] } }
  | DeploymentCommand;

/** The Snowflake account that a model names, as the person signed in there: what runs lite's queries and commands, planned by
 *  `planner`. */
export const runsOnSnowflake = (on: PageSnowflake, planner: QuerySource & PagePlanner): SnowflakeRuns => ({
  queryRun: (...asked) => queried(on, planner, ...asked),
  deploymentRun: (...asked) => commanded(on, planner, ...asked),
});

export interface SnowflakeRuns extends LiteRuns {
  /** A query that takes parameters is refused, and so is a pivot whose columns only the data names: write their values into
   *  the query. Stopped by `signal`, it is stopped on Snowflake. */
  queryRun: LiteRuns['queryRun'];
  /** Each command that follows is a request of its own. A file given by its bytes is there for its load alone, which takes it
   *  away as it ends. Stopped by `signal`, the one that runs has Snowflake stop it, and is answered as ever where it had
   *  ended by then. */
  deploymentRun(model: string, deployment: string, command: SnowflakeCommand, signal?: AbortSignal): Promise<RunAnswer<PlanRows>>;
}

async function queried(on: SnowflakePerson, planner: QuerySource, model: string, query: Lambda, runtime: string,
  _params?: Readonly<Record<string, ParameterValue>>, signal?: AbortSignal): Promise<LiteAnswer> {
  const planned = await planner.queryPlan(model, query, runtime);
  const { shape, sql } = stated(planned);
  // a value that the plan holds itself is asked of no database
  const { columns, rows } = sql === '' ? (await runPlanRows(planned, UNASKED))! : await inRun('a query', () =>
    answered(on, wholePlan(planned, 'Snowflake'), (why, cause) => new Error(`how the query ended is not known (${why})`, { cause }), signal));
  return { shape, columns: columns.map((c) => ({ name: c.name, type: c.type })), rows };
}

async function commanded(on: PageSnowflake, planner: PagePlanner, model: string, deployment: string, command: SnowflakeCommand,
  signal?: AbortSignal): Promise<RunAnswer<PlanRows>> {
  const files = 'load' in command ? await Promise.all(command.load.files.map((f) => ('bytes' in f ? linked(on, f) : f))) : [];
  const chosen = files.filter((f) => 'to' in f);
  const asked = 'load' in command ? { load: { ...command.load,
    files: files.map((f) => ('to' in f ? { dataset: f.file.dataset, address: f.to.address, digest: f.file.digest, sent: true as const } : f)) } } : command;
  return commandRun(planner, model, deployment, asked, async (planned) => {
    const plan = wholePlan(planned, 'Snowflake');
    const sent = plan.files.flatMap(({ address, format }) => chosen.filter((f) => f.to.address === address).map((f) => ({ ...f, format })));
    for (const { file, format } of sent) if (readUnlike(format) !== undefined) await planner.fileLines('Snowflake', { name: file.name, format }, file.bytes);
    for (const each of sent) await send(on, each, signal);
    return inRun("a deployment's command", () => answered(on, plan, (why, cause) =>
      outcomeUnknown(`How the command ended is not known (${why}): it may still be running, or have landed. The same command again lands nothing twice.`, cause), signal));
  });
}

/** `plan`'s answer, whole. */
async function answered(on: SnowflakePerson, plan: WholePlan, lost: (why: string, cause?: unknown) => Error, signal: AbortSignal | undefined): Promise<PlanRows> {
  const rows: Scalar[][] = [];
  for await (const part of snowflakeRows(on, plan, lost, signal)) for (const row of part) rows.push(row);
  return { columns: plan.columns, rows };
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
