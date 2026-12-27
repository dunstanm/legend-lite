// An answer's exact numbers. A module apart from values.ts, which every grid fetches at its start: only what runs a query of a
// person's own reads this.

import { ofDecimals, ofNumbers } from './types.ts';
import { exactInteger } from './values.ts';

/** `rows` of `columns`, each exact number what its column says. A Decimal is its text: one of no digits after its point is read
 *  as a whole number, since a sum of whole numbers is a decimal to some databases. A whole Number is a whole number: one whose
 *  database says no digits of it comes as text. */
export function exactNumbers(columns: readonly { readonly type: string }[], rows: readonly (readonly unknown[])[]): readonly (readonly unknown[])[] {
  const as = columns.map(({ type }) => (ofDecimals(type) ? String : ofNumbers(type) ? whole : undefined));
  return as.some(Boolean) ? rows.map((row) => row.map((v, i) => (v === null ? v : as[i]?.(v) ?? v))) : rows;
}

const whole = (v: unknown): unknown => (typeof v === 'string' && /^-?\d+$/.test(v) ? exactInteger(BigInt(v)) : v);
