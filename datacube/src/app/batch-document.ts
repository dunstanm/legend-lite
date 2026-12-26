// WHAT A BATCH SAYS OF ITSELF, AS A PERSON GIVES IT: the fields of the class an ingest names for it (batchAttributesType),
// each asked for in a line by its type, and the document they make. The planner reads it by the class again and says what
// is wrong with it.

import { className, pathOf, supertypesOf, type ClassElement } from '../class-tree.ts';
import type { DocumentField, DocumentForm } from '../ui/deployment-commands.ts';

/** How a value of each primitive is asked for; any other type is not. */
const ASKED: Readonly<Record<string, DocumentField['as']>> = {
  String: 'text', StrictDate: 'date', Date: 'date', DateTime: 'datetime-local', Integer: 'integer', Float: 'number', Decimal: 'number', Number: 'number', Boolean: 'choice',
};

/** The form of a document of the class `cls`. */
export function documentForm(elements: readonly unknown[], cls: string): DocumentForm {
  const all = elements as readonly (ClassElement & { readonly values?: readonly { readonly value: string }[] })[];
  const classes = new Map(all.filter((e) => e._type === 'class').map((e) => [pathOf(e), e]));
  const enumerations = new Map(all.filter((e) => e._type === 'Enumeration').map((e) => [pathOf(e), e]));
  const fields: DocumentField[] = [];
  const left: { name: string; why: string; required: boolean }[] = [];
  const seen = new Set<string>();
  for (const p of [cls, ...supertypesOf(all, cls)].flatMap((c) => classes.get(c)?.properties ?? [])) {
    if (seen.has(p.name)) continue;
    seen.add(p.name);
    const raw = p.genericType.rawType;
    const type = raw._type === 'packageableType' ? raw.fullPath ?? '' : '';
    const required = p.multiplicity.lowerBound > 0;
    const values = enumerations.get(type)?.values?.map((v) => v.value);
    const as = values ? 'choice' : ASKED[type];
    if (p.multiplicity.upperBound !== 1) left.push({ name: p.name, why: 'holds many values', required });
    else if (as === undefined) left.push({ name: p.name, why: `is a ${className(type)}`, required });
    else fields.push({ name: p.name, type: className(type), as, required, ...(as === 'choice' ? { choices: values ?? ['true', 'false'] } : {}) });
  }
  const said = left.map((l) => `${l.name} ${l.why}`).join(', ');
  return {
    fields,
    ...(left.length === 0 ? {} : { left: left.some((l) => l.required)
      ? { blocks: true, text: `This window cannot ask for all that a ${className(cls)} must say: ${said}. Give it with the command line's --attributes, or from Python.` }
      : { blocks: false, text: `Not asked for here: ${said}. The command line's --attributes takes it, and so does Python.` } }),
  };
}

/** The document the values typed make, by their fields' names; undefined where none says anything. */
export function documentOf(fields: readonly DocumentField[], typed: ReadonlyMap<string, string>): Readonly<Record<string, unknown>> | undefined {
  const said = fields.flatMap((f) => {
    const text = typed.get(f.name) ?? '';
    return text === '' ? [] : [[f.name, valueOf(f, text)] as const];
  });
  return said.length === 0 ? undefined : Object.fromEntries(said);
}

function valueOf(f: DocumentField, text: string): unknown {
  if (f.type === 'Boolean') return text === 'true';
  if (f.as === 'integer') return /^-?\d+$/.test(text) ? BigInt(text) : Number(text);
  if (f.as !== 'number') return text;
  // a double holds fifteen digits of any number typed: one of more would be sent as another
  if (text.replace(/e.*$/i, '').replace(/[^0-9]/g, '').replace(/^0+/, '').length > 15) throw new Error(`${f.name} has more digits than a batch's record keeps: ${text}`);
  return Number(text);
}
