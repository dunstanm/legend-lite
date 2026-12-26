// The plain grid's sort: each column in its type's own order.

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { sortedRows } from '../src/ui/sort.ts';

const sorted = (type: string, cells: readonly unknown[], dir: 1 | -1 = 1): unknown[] =>
  sortedRows(cells.map((c, i) => [i, c]), 1, type, dir).map((row) => row[1]);

describe('the plain grid sorts a column by what its cells are', () => {
  it('puts decimals, which are their text, in order as numbers', () => {
    assert.deepEqual(sorted('Decimal', ['10.5', '9.5', '-1.25', '100', '7']), ['-1.25', '7', '9.5', '10.5', '100']);
    assert.deepEqual(sorted('Decimal', ['10.5', '9.5', '-1.25', '100', '7'], -1), ['100', '10.5', '9.5', '7', '-1.25']);
  });

  it('puts whole and other numbers in order, past 2^53 too', () => {
    assert.deepEqual(sorted('Integer', [9007199254740993n, 9007199254740992, -1]), [-1, 9007199254740992, 9007199254740993n]);
    assert.deepEqual(sorted('Number', ['7.50', 7, 10.25]), [7, '7.50', 10.25]);
  });

  it('puts texts, days and truths in their own order, and an empty cell last whichever way', () => {
    assert.deepEqual(sorted('String', ['b', null, '10', '9', 'a']), ['10', '9', 'a', 'b', null]);
    assert.deepEqual(sorted('StrictDate', ['2024-01-02', '2023-12-31', null], -1), ['2024-01-02', '2023-12-31', null]);
    assert.deepEqual(sorted('Boolean', [true, false]), [false, true]);
  });
});
