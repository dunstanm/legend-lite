// THE DOOR TO A DEPLOYMENT'S COMMANDS THROUGH LITE'S SERVER (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md, "The
// server call"): a load's files sent first, each by its SHA-256, then the command, which the server plans and runs in the
// database as the person who asks, and what follows it. The page asks its own planner before it sends anything: so what the
// planner refuses costs no upload, and each command that follows is known, to be asked for again.

import { LiteRefusal } from '../lite-error.ts';
import type { DeploymentSource } from '../planner-sources.ts';
import { raiseTold } from '../raise-told.ts';
import type { Followed, RunAnswer } from './command-run.ts';
import { heldFile, type PageCommand } from './deployment.ts';
import type { CommandRows } from './history.ts';
import type { LiteServer, ServerRun } from './lite-server.ts';

export async function commandOnServer(server: Pick<LiteServer, 'deploymentFile' | 'deploymentRun'>, planner: DeploymentSource, model: string,
  deployment: string, command: PageCommand): Promise<RunAnswer<CommandRows>> {
  const files = 'load' in command ? await Promise.all(command.load.files.map(heldFile)) : [];
  const asked = 'load' in command
    ? { load: { ...command.load, files: files.map(({ dataset, name, size, digest }) => ({ dataset, name, size, digest })) } } : command;
  const { next } = await planner.deploymentPlan(model, deployment, asked);
  const follows = new Map('commands' in next ? next.commands.map((c) => [c.name, c.command]) : []);
  for (const { digest, bytes } of files) await server.deploymentFile(digest, bytes);
  const ran = await server.deploymentRun(model, deployment, asked).catch((e: unknown): never => {
    // a refusal is of a command that did not land. A server that failed says nothing of it: its database may have been lost
    // as the command landed, or something between the page and the server gave up while it ran. One that is busy ran nothing
    if (e instanceof LiteRefusal && ((e.status ?? 0) < 500 || e.kind === 'busy')) throw e.raise === undefined ? e : raiseTold(e.raise, e.message);
    throw unknown(`How the command ended is not known (${e instanceof Error ? e.message : String(e)}): it may have landed. `
      + 'The same command again lands nothing twice.', e);
  });
  return { ...table(ran.rows), next: ran.next.map((n): Followed<CommandRows> => {
    const failed = n.failed ?? '';
    if (n.name === undefined) return { failed };
    const its = follows.get(n.name);
    if (its === undefined) throw unknown(`The command landed. What followed it is not known: lite's server went on to ${n.name}, which this page's planner does not, so the page and the server are of two versions.`);
    return n.rows !== undefined ? { name: n.name, command: its, answer: table(n.rows) }
      : { name: n.name, command: its, failed, cause: n.raise === undefined ? new Error(failed) : raiseTold(n.raise, failed) };
  }) };
}

/** Why a command's outcome is not known, said whole: no refusal, and what it wrote may be there. */
const unknown = (message: string, cause?: unknown): Error => Object.assign(new Error(message, { cause }), { kind: 'OUTCOME_UNKNOWN' });

const table = (rows: ServerRun['rows']): CommandRows => {
  const names = Object.keys(rows[0] ?? {});
  return { columns: names.map((name) => ({ name })), rows: rows.map((r) => names.map((n) => r[n])) };
};
