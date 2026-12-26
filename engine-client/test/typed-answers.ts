// THE VALUES THAT EVERY RUNNER OF A QUERY ANSWERS ALIKE (test/fixtures/typed-answers.json), and what a page has for each.

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

import { runfileFromEnv } from '../../tools/js/runfiles.mts';
import type { LiteAnswer } from '../src/legend/browser-engine.ts';
import type { SnowflakeColumn } from '../src/snowflake.ts';
import { isBoolean, isNumeric, isVariant, plainType } from '../src/types.ts';
import { parseExact } from '../src/exact-json.ts';
import { exactInteger } from '../src/values.ts';

export interface TypedCase {
  readonly name: string;
  readonly query: string;
  readonly shape: LiteAnswer['shape'];
  readonly columns: readonly (readonly [name: string, type: string])[];
  readonly rows: readonly (readonly (string | null)[])[];
  /** None where the plan holds the answer itself, and no database is asked. */
  readonly snowflake: { readonly rowType: readonly SnowflakeColumn[]; readonly data: readonly (readonly (string | null)[])[] } | null;
}

const TYPED = JSON.parse(readFileSync(runfileFromEnv('TYPED_ANSWERS'), 'utf8')) as { readonly model: string; readonly runtime: string; readonly cases: readonly TypedCase[] };
export const { cases, runtime } = TYPED;
/** The cases' model, its database the one that `connection` says. */
export const modelOn = (connection: string): string => TYPED.model.replace('{CONNECTION}', connection);

/** `answer` held to `its`: a document by what it holds, since databases write one each in their own way. */
export function holds(its: TypedCase, answer: LiteAnswer): void {
  assert.equal(answer.shape, its.shape);
  assert.deepEqual(answer.columns.map((c) => [c.name, c.type]), its.columns);
  const types = its.columns.map(([, type]) => type);
  assert.deepEqual(answer.rows.map((row) => row.map((v, i) => (isVariant(types[i]) ? parseExact(v as string) : v))),
    its.rows.map((row) => row.map((text, i) => (text === null ? null : value(types[i]!, text)))));
}

function value(type: string, text: string): unknown {
  if (isVariant(type)) return parseExact(text);
  if (isBoolean(type)) return text === 'true';
  if (!isNumeric(type) || plainType(type) === 'Decimal') return text;
  return plainType(type) === 'Integer' ? exactInteger(BigInt(text)) : Number(text);
}
