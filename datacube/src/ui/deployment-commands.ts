// A DEPLOYMENT'S COMMANDS IN THE SOURCE PICKER'S TABLES (ui/project-sections.ts), where the deployment chosen runs them:
// Load a file, Refresh and Deploy, each asked for in the section's own list, and what it did said there. What a command
// does, and which database it runs on, is the host's.

import type { PickerParts } from './source-picker.ts';

/** A command as a person gives it. */
export type AskedCommand =
  | { readonly load: { readonly ingest: string; readonly files: readonly { readonly dataset: string; readonly file: File }[]; readonly request?: string } }
  | { readonly refresh: { readonly ingest: string } }
  | { readonly deploy: Readonly<Record<string, never>> };

/** A line of what a command did; `bad`: something it did not do. */
export interface SaidLine {
  readonly text: string;
  readonly bad?: true;
}

/** What a person may ask of a deployment, and how it is done. */
export interface DeploymentAsks {
  /** Its ingests a delivery is loaded into, each with the datasets a delivery brings a file for. */
  readonly loads: readonly { readonly ingest: string; readonly datasets: readonly string[] }[];
  /** Its ingests with materialized views. */
  readonly refreshes: readonly string[];
  /** Whether it deploys a data product. */
  readonly deploys: boolean;
  /** Done, and what to say of it; refused, nothing of it landed. */
  run(command: AskedCommand): Promise<readonly SaidLine[]>;
}

/** The buttons of what `asks` offers, in `bar`; each asks and answers in `list`, `taken` told as it takes it, and `back`
 *  shows the section's own again. */
export function commandButtons(p: Pick<PickerParts<unknown>, 'doc' | 'button' | 'field'>, bar: HTMLElement, list: HTMLElement, asks: DeploymentAsks, taken: () => void, back: () => void): void {
  const { doc } = p;
  const add = <K extends keyof HTMLElementTagNameMap>(parent: HTMLElement, tag: K, cls: string, text = ''): HTMLElementTagNameMap[K] => {
    const e = doc.createElement(tag);
    e.className = cls;
    e.textContent = text;
    parent.append(e);
    return e;
  };
  const buttons: HTMLButtonElement[] = [];
  const offer = (text: string, click: () => void): void => {
    const b = p.button(bar, text, 'dc-quiet');
    b.addEventListener('click', click);
    buttons.push(b);
  };

  /** `command` run, `doing` said meanwhile; what it did in place of what asked for it, or why not beneath it. */
  const run = async (command: AskedCommand, doing: string, form?: HTMLElement): Promise<void> => {
    // what is in the list now: a person who chose another deployment meanwhile is told nothing of this one
    const at = form ?? add(list, 'div', 'dc-picker-form');
    if (form === undefined) {
      taken();
      list.replaceChildren(at);
    }
    at.querySelector('.dc-picker-note')?.remove();
    const controls = [...buttons, ...at.querySelectorAll<HTMLButtonElement | HTMLInputElement | HTMLSelectElement>('button, input, select')];
    for (const c of controls) c.disabled = true;
    const now = add(at, 'p', 'dc-picker-fine', doing);
    now.setAttribute('role', 'status');
    let lines: readonly SaidLine[];
    let done = true;
    try {
      lines = await asks.run(command);
    } catch (e) {
      done = false;
      lines = [{ text: `Nothing landed: ${e instanceof Error ? e.message : String(e)}`, bad: true }];
    }
    now.remove();
    for (const c of controls) c.disabled = false;
    if (!at.isConnected) return;
    if (done) at.replaceChildren();
    for (const l of lines) add(at, 'div', `dc-picker-note${l.bad ? ' dc-bad' : ''}`, l.text);
    if (done || form === undefined) p.button(add(at, 'div', 'dc-picker-actions'), 'Back', 'dc-quiet').addEventListener('click', back);
  };

  /** A form in the list: `fields` painted for the ingest chosen among `ingests`; `go` told of it. */
  const form = (title: string, ingests: readonly string[], fields: (host: HTMLElement, ingest: string) => void, go: (ingest: string, form: HTMLElement) => void): void => {
    taken();
    list.replaceChildren();
    const f = add(list, 'form', 'dc-picker-form');
    add(f, 'span', 'dc-picker-row-name', title);
    const field = add(f, 'label', 'dc-picker-field');
    add(field, 'span', 'dc-picker-field-label', 'Ingest');
    const ingest = add(field, 'select', 'dc-picker-input');
    for (const i of ingests) add(ingest, 'option', '', i).value = i;
    const its = add(f, 'div', 'dc-picker-form');
    const paint = (): void => { its.replaceChildren(); fields(its, ingest.value); };
    ingest.addEventListener('change', paint);
    paint();
    const actions = add(f, 'div', 'dc-picker-actions');
    p.button(actions, title.split(' ')[0]!, 'dc-primary').type = 'submit';
    p.button(actions, 'Back', 'dc-quiet').addEventListener('click', back);
    f.addEventListener('submit', (e) => { e.preventDefault(); go(ingest.value, f); });
    ingest.focus();
  };

  if (asks.loads.length > 0) {
    offer('Load a file…', () => {
      let files: { readonly dataset: string; readonly input: HTMLInputElement }[] = [];
      let request: HTMLInputElement;
      form('Load a file', asks.loads.map((l) => l.ingest), (host, ingest) => {
        files = asks.loads.find((l) => l.ingest === ingest)!.datasets.map((dataset) => {
          const input = p.field(host, `File for ${dataset}`, 'file');
          input.required = true;
          return { dataset, input };
        });
        request = p.field(host, 'Delivery id');
        request.placeholder = 'blank: made from the files';
      }, (ingest, f) => {
        const id = request.value.trim();
        void run({ load: { ingest, files: files.map(({ dataset, input }) => ({ dataset, file: input.files![0]! })), ...(id === '' ? {} : { request: id }) } },
          `Loading into ${ingest}…`, f);
      });
    });
  }
  if (asks.refreshes.length > 0) {
    offer('Refresh…', () => form('Refresh views', asks.refreshes, () => undefined, (ingest, f) => void run({ refresh: { ingest } }, `Refreshing ${ingest}…`, f)));
  }
  if (asks.deploys) offer('Deploy', () => void run({ deploy: {} }, 'Deploying its data products…'));
}
