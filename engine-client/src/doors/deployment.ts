// THE DOOR TO A DEPLOYMENT'S COMMANDS IN A PAGE (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md): a load, a
// refresh or a deploy asked of the planner outside any run, then its plan run on the page's own DuckDB, the files a load
// delivers from the page's memory; then each command that follows it, the same way. The plan holds all the SQL; this
// hands it a connection and its files.

import type { DuckDbEngine } from '../duckdb.ts';
import type { FileSink } from '../model-data.ts';
import { runPlanRows, sha256Hex, type PlanRows } from '../plan-runner.ts';
import type { PlanText } from '../planned-sql.ts';
import type { DeploymentSource } from '../planner-sources.ts';
import type { DeploymentCommand, PlannedCommand } from '../requests.ts';
import { inRun } from '../run-frame.ts';

type Load = Extract<DeploymentCommand, { readonly load: unknown }>['load'];
type Handed = Extract<Load['files'][number], { readonly name: string }>;

/** A file a load delivers, as the page holds it: one a person chose is its name and its bytes. */
export interface PageFile {
  readonly dataset: string;
  readonly name: string;
  readonly bytes: Uint8Array;
}

/** A command as a page gives it: a load's files by their bytes, whose size and SHA-256 are worked out here. */
export type PageCommand =
  | { readonly load: Omit<Load, 'files'> & { readonly files: readonly PageFile[] } }
  | Exclude<DeploymentCommand, { readonly load: unknown }>;

/** A page's own DuckDB (duckdb-tab.ts DuckDbInTab is one): its connection, and where a file's bytes go in. */
export interface PageDuckDb {
  readonly engine: Pick<DuckDbEngine, 'databaseType' | 'exclusive'>;
  readonly data: Pick<FileSink, 'registerFileBuffer' | 'dropFile'>;
}

/** What a command answers: a row for each dataset, view or access point, and what to say of where it is kept. */
export interface CommandAnswer extends PlanRows {
  /** How long the database keeps what the command wrote: shown wherever its answer is. */
  readonly kept: string;
}

/** What a run answers: its command's own answer, then what it went on to. */
export interface RunAnswer extends CommandAnswer {
  /** Each command that followed, in its turn: its name with what it answered or why it failed; where the run could go on
   *  to none, why, and no name. The run ended as failed where one `failed`: what landed stays landed. */
  readonly next: readonly ({ readonly name: string; readonly answer: CommandAnswer } | { readonly name?: string; readonly failed: string })[];
}

const IN_THIS_TAB = "This history is in this tab's memory: it is gone when the tab is closed or reloaded.";

/** A file ready for the run that loads it: its bytes, and the name, size and SHA-256 its plan names it by. */
export type HeldFile = Handed & { readonly bytes: Uint8Array };

export async function heldFile(file: PageFile): Promise<HeldFile> {
  return { dataset: file.dataset, name: file.name, size: file.bytes.length, digest: await sha256Hex(file.bytes), bytes: file.bytes };
}

/** `command` on `deployment` of `model`, planned by `planner` and run on the page's own DuckDB, all of it or none; then
 *  what follows it, each command the same way. */
export async function commandInTab(on: PageDuckDb, planner: DeploymentSource, model: string, deployment: string,
  command: PageCommand): Promise<RunAnswer> {
  const files = 'load' in command ? await Promise.all(command.load.files.map(heldFile)) : [];
  const said = files.map(({ dataset, name, size, digest }) => ({ dataset, name, size, digest }));
  const { plan, next } = await planner.deploymentPlan(model, deployment, 'load' in command ? { load: { ...command.load, files: said } } : command);
  const landed = await runInTab(on, plan, files);
  return { ...landed, next: await goOn(next, async (c) => runInTab(on, (await planner.deploymentPlan(model, deployment, c)).plan, [])) };
}

/** `next`'s commands run in turn. One that fails undoes nothing: what reads its views is passed by, and the rest run. */
async function goOn(next: PlannedCommand['next'], run: (command: DeploymentCommand) => Promise<CommandAnswer>): Promise<RunAnswer['next']> {
  if ('refused' in next) return [{ failed: next.refused }];
  const went: RunAnswer['next'][number][] = [];
  const behind = new Set<string>();
  for (const { name, command, after } of next.commands) {
    const reads = after.filter((a) => behind.has(a));
    try {
      if (reads.length > 0) throw new Error(`it reads the views of ${reads.join(' and ')}, not refreshed`);
      went.push({ name, answer: await run(command) });
    } catch (e) {
      behind.add(name);
      went.push({ name, failed: e instanceof Error ? e.message : String(e) });
    }
  }
  return went;
}

/** A command's `plan` run on the page's own DuckDB, each file it loads found among `files` by its SHA-256. */
export async function runInTab(on: PageDuckDb, plan: PlanText, files: readonly HeldFile[]): Promise<CommandAnswer> {
  return inRun("a deployment's command", async () => {
    // each under a name of this run's own: DuckDB reads a name as a pattern, and two runs may load one file at once
    const registered = new Map(files.map((f) => [f.digest, { at: `load-${globalThis.crypto.randomUUID()}`, bytes: f.bytes }]));
    try {
      // a copy of each: DuckDB takes the buffer it is given
      for (const { at, bytes } of registered.values()) await on.data.registerFileBuffer(at, bytes.slice());
      const answered = await on.engine.exclusive((held) => runPlanRows(plan, {
        databaseType: on.engine.databaseType,
        run: async (sql, params, sites) => {
          if (params.length > 0) return held.rows(sql, params, sites);
          const { columns, rowCount } = await held.table(sql, sites);
          return Array.from({ length: rowCount }, (_, r) => columns.map((c) => c.values[r]));
        },
      }, { files: { located: async (ref) => registered.get(ref.digest)?.at ?? anotherFile(ref, files.find((f) => f.name === ref.name)) } }));
      if (answered === undefined) throw new Error("a deployment's command answers rows, and this plan answered none");
      return { ...answered, kept: IN_THIS_TAB };
    } finally {
      // read or refused, no file is read again; a drop that fails hides neither
      for (const { at } of registered.values()) await on.data.dropFile?.(at).catch(() => undefined);
    }
  });
}

/** The refusal of a file the plan names by a SHA-256 that no file handed to its run has; `other`, one of its name. */
function anotherFile(ref: { readonly name: string; readonly digest: string; readonly size: number }, other: HeldFile | undefined): never {
  throw new Error(`the plan's data '${ref.name}' ${other === undefined ? 'is not among the files this run was given'
    : `is not the data it was planned against: ${other.size} bytes of digest ${other.digest}, where the plan names ${ref.size} bytes of digest ${ref.digest}`}`);
}
