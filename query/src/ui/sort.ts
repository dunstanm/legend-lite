// How the plain grid sorts the rows it shows.

import { byNumber } from '../../../engine-client/src/values.ts';
import { isNumericFamily, primitiveFamily, standardPrimitive } from '../model/graph.ts';

/** `rows` in the order of their cells at `column`, each of `type`, an empty one last whichever way. A number is put by what it
 *  is: a Decimal is its text, and texts are in another order. */
export function sortedRows(rows: readonly (readonly unknown[])[], column: number, type: string | undefined, dir: 1 | -1): (readonly unknown[])[] {
  const byText = (a: unknown, b: unknown): number => ((a as string) < (b as string) ? -1 : 1);
  const inOrder = isNumericFamily(primitiveFamily(standardPrimitive(type ?? ''))) ? byNumber : byText;
  return [...rows].sort((a, b) => {
    const x = a[column], y = b[column];
    if (x === y) return 0;
    if (x === null || x === undefined) return 1;
    if (y === null || y === undefined) return -1;
    return inOrder(x, y) * dir;
  });
}
