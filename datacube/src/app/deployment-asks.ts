// WHAT A PERSON MAY ASK OF A DEPLOYMENT IN THE SOURCE PICKER (ui/deployment-commands.ts), from its model, and what a command
// answers in plain words. The commands are the page's (services.ts `LocalEngine.commands`): this knows no database.

import type { DeploymentCommands } from '../../../engine-client/src/doors/history.ts';
import type { ProjectTable } from '../lite-planner.ts';
import type { AskedCommand, DeploymentAsks, SaidLine } from '../ui/deployment-commands.ts';

type Answer = Awaited<ReturnType<DeploymentCommands['run']>>;
type Rows = Pick<Answer, 'columns' | 'rows'>;

/** `deployment`'s, over the `elements` and `tables` of its model; `landed` told once a command has. */
export function deploymentAsks(deployment: string, elements: readonly unknown[], tables: readonly ProjectTable[], commands: DeploymentCommands, landed: () => void): DeploymentAsks {
  const its = tables.filter((t) => !t.accessPoint && t.on.includes(deployment));
  const ingests = (view: boolean): string[] => [...new Set(its.filter((t) => t.view === view).map((t) => t.of))];
  const all = elements as readonly { readonly _type: string; readonly package?: string; readonly name: string; readonly deploys?: readonly string[] }[];
  const path = (e: (typeof all)[number]): string => (e.package ? `${e.package}::${e.name}` : e.name);
  const products = new Set(all.filter((e) => e._type === 'dataProduct').map(path));
  return {
    loads: ingests(false).map((ingest) => ({ ingest, datasets: its.filter((t) => t.of === ingest && !t.view).map((t) => t.name) })),
    refreshes: ingests(true),
    deploys: all.find((e) => e._type === 'lakehouseDeployment' && path(e) === deployment)?.deploys?.some((d) => products.has(d)) ?? false,
    run: async (command) => {
      const answer = await commands.run(await given(command));
      landed();
      return commandSaid(answer);
    },
  };
}

async function given(command: AskedCommand): Promise<Parameters<DeploymentCommands['run']>[0]> {
  if (!('load' in command)) return command;
  const { files, ...load } = command.load;
  return { load: { ...load, files: await Promise.all(files.map(async ({ dataset, file }) => ({ dataset, name: file.name, bytes: new Uint8Array(await file.arrayBuffer()) }))) } };
}

/** What a command and all that followed it did, a line each. */
export function commandSaid(answer: Answer): SaidLine[] {
  return [
    ...rowsSaid(answer),
    ...answer.next.flatMap((n): SaidLine[] => ('answer' in n ? rowsSaid(n.answer)
      : [{ text: n.name === undefined ? `No views were refreshed after it: ${n.failed}` : `The views of ${n.name} were not refreshed: ${n.failed}`, bad: true }])),
    ...(answer.kept === undefined ? [] : [{ text: answer.kept }]),
  ];
}

function rowsSaid({ columns, rows }: Rows): SaidLine[] {
  return rows.map((row) => {
    const of = Object.fromEntries(columns.map((c, i) => [c.name, row[i]]));
    if (!('batch' in of)) return { text: `${of['access_point']} is deployed as the ${of['kind']} ${of['name']}.` };
    if (of['already_landed'] === true) return { text: `${of['dataset']} ${'read' in of ? 'was up to date' : 'had landed already'}, as batch ${of['batch']}: nothing changed.` };
    const counts = `${of['incoming']} read, ${of['inserted']} added, ${of['updated']} changed, ${of['terminated']} ended`;
    return { text: `${of['dataset']}: batch ${of['batch']} landed. Rows: ${counts}.` };
  });
}
