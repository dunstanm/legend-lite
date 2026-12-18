// LITE'S OWN LOADER OF A DEEPHAVEN ANSWER (deephaven-ipc.ts; docs/designs/2026-12-17-deephaven-answer-loader.md), read
// against two other readers of the same bytes, no server here:
//  - the answer the pinned 42.7 server sent (test/deephaven/doget-answer.hex, recorded 2026-10-23: plain columns of
//    every kind lite reads) against the apache-arrow library's own reader, value by value;
//  - three answers a 43.1 server sent (test/deephaven/answer-43-*.hex, recorded 2026-12-17 from the stress corpus's
//    lane, each the Arrow stream a session laid out) -- run-end encoded columns, dictionary-encoded columns, and runs
//    whose values are a dictionary's entries, none of which the library reads -- against the values pyarrow reads
//    (Apache Arrow's C++ reader; the .json beside each, its runs expanded from the array's own parts).
// And what the loader refuses, by name.

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';

import { Dictionary, Int32, makeData, Table, tableFromIPC, tableToIPC, Utf8, Vector, vectorFromArray } from 'apache-arrow';

import { deephavenAnswer, deephavenFields, ipcStream } from '../src/deephaven-ipc.ts';
import type { ArrowishVector } from '../src/duckdb.ts';
import { runfileFromEnv } from '../../tools/js/runfiles.mts';

const bytesOf = (hex: string): Uint8Array => Uint8Array.from(hex.match(/../g) ?? [], (b) => parseInt(b, 16));
/** A recorded 43.1 answer: the stream its .hex holds (its expected values the .json beside it). */
const recorded = (env: string): Uint8Array => bytesOf(readFileSync(runfileFromEnv(env), 'utf8').trim());
/** A stream's first message, its schema's, and the rest. */
const split = (stream: Uint8Array): [Uint8Array, Uint8Array] => {
  const length = new DataView(stream.buffer, stream.byteOffset).getInt32(4, true);
  return [stream.subarray(0, 8 + length), stream.subarray(8 + length)];
};

/** A value as the fixtures write it: a 64-bit integer as its digits (JSON holds no such number), any other as it is. */
const written = (v: unknown): unknown => (typeof v === 'bigint' ? String(v) : v === undefined ? null : v);
const raw = (vector: ArrowishVector, place: number): unknown => written(vector.get(place));

interface Golden {
  readonly reader: string;
  readonly numRows: number;
  readonly columns: readonly { readonly name: string; readonly type: string; readonly encoded: readonly string[]; readonly values: readonly unknown[] }[];
}

describe("a Deephaven answer's Arrow stream, read by lite's own loader", () => {
  it('the pinned 42.7 server\'s answer: every column as the Arrow library reads it', () => {
    const stream = ipcStream(readFileSync(runfileFromEnv('DOGET_ANSWER'), 'utf8').trim().split('\n').map(bytesOf));
    const answer = deephavenAnswer(stream);
    const library = tableFromIPC(stream);
    assert.equal(answer.numRows, library.numRows);
    assert.deepEqual(answer.columns.map((c) => c.name), library.schema.fields.map((f) => f.name));
    assert.deepEqual(answer.columns.map((c) => String(c.type)), library.schema.fields.map((f) => String(f.type)));
    for (const [c, column] of answer.columns.entries()) {
      const theirs = library.getChildAt(c) as unknown as ArrowishVector;
      assert.deepEqual(column.read(raw), Array.from({ length: library.numRows }, (_, r) => raw(theirs, r)), column.name);
      assert.deepEqual([...column.metadata], [...(library.schema.fields[c]?.metadata ?? [])], column.name);
    }
  });

  for (const [env, what, encodings] of [
    ['ANSWER_43_RUNS', 'run-end encoded columns', ['runs']],
    ['ANSWER_43_DICTIONARIES', 'dictionary-encoded columns, alone and as runs\' values', ['dictionary', 'dictionary,runs']],
    ['ANSWER_43_RUNS_OF_DICTIONARY', 'runs of a Boolean dictionary\'s entries', ['runs', 'dictionary,runs']],
  ] as const) {
    it(`a 43.1 server's answer with ${what}: every value as pyarrow reads it`, () => {
      const golden = JSON.parse(readFileSync(runfileFromEnv(env).replace(/\.hex$/, '.json'), 'utf8')) as Golden;
      const answer = deephavenAnswer(recorded(env));
      // the fixture holds what the test says it holds
      for (const e of encodings) assert.ok(golden.columns.some((c) => c.encoded.join(',') === e), `no column encoded as ${e}`);
      assert.equal(answer.numRows, golden.numRows);
      assert.deepEqual(answer.columns.map((c) => `${c.name}:${String(c.type)}`), golden.columns.map((c) => `${c.name}:${c.type}`));
      for (const [c, column] of answer.columns.entries()) {
        assert.deepEqual(column.read(raw), golden.columns[c]?.values, column.name);
      }
    });
  }

  it("a made table's schema, with a run-end encoded column: its fields, named and typed as its rows are read", () => {
    // the first message of an answer is the schema message a made table's `schema_header` holds
    const [framed] = split(recorded('ANSWER_43_RUNS'));
    const expected = ['id:Utf8', 'd:Date64<MILLISECOND>', 'n:Float64', 'w:Int64'];
    assert.deepEqual(deephavenFields(framed).map((f) => `${f.name}:${String(f.type)}`), expected);
    assert.deepEqual(deephavenFields(framed.subarray(8)).map((f) => `${f.name}:${String(f.type)}`), expected);
  });

  // Deephaven's answers above each send a dictionary once; Arrow lets a stream add to one (a delta) or replace it, and
  // these two streams, written by the library's own writer, do
  const places = (dictionary: Vector, at: number[]): Table => new Table({
    s: new Vector([makeData({ type: new Dictionary(new Utf8(), new Int32(), 0), length: at.length, nullCount: 0,
      data: Int32Array.from(at), dictionary })]),
  });

  it('a dictionary a later message adds to: read whole, as the library reads it', () => {
    // a dictionary of two chunks is written as a dictionary batch and a delta
    const stream = tableToIPC(places(vectorFromArray(['a', 'b'], new Utf8()).concat(vectorFromArray(['c'], new Utf8())), [0, 2, 1, 2]), 'stream');
    const answer = deephavenAnswer(stream);
    assert.deepEqual(answer.columns.map((c) => `${c.name}:${String(c.type)}`), ['s:Utf8']);
    assert.deepEqual(answer.columns[0]?.read(raw), ['a', 'c', 'b', 'c']);
    assert.deepEqual(answer.columns[0]?.read(raw), Array.from(tableFromIPC(stream).getChildAt(0) ?? []));
  });

  it('a dictionary a later message replaces: each batch reads it as it stood', () => {
    // two streams of one schema, the second's dictionary and rows put after the first's: its dictionary replaces
    const first = tableToIPC(places(vectorFromArray(['a', 'b'], new Utf8()), [0, 1, 0, 0]), 'stream');
    const second = tableToIPC(places(vectorFromArray(['x', 'y', 'z'], new Utf8()), [2, 0, 1]), 'stream');
    const stream = new Uint8Array([...first.subarray(0, first.length - 8), ...split(second)[1]]);
    assert.deepEqual(deephavenAnswer(stream).columns[0]?.read(raw), ['a', 'b', 'a', 'a', 'z', 'x', 'y']);
  });

  it('what it does not read is refused by name', () => {
    const stream = recorded('ANSWER_43_RUNS');
    const [schema, rest] = split(stream);
    assert.throws(() => deephavenAnswer(stream.subarray(4)), /not an Arrow stream/);
    assert.throws(() => deephavenAnswer(stream.subarray(0, stream.length - 40)), /ends inside a message/);
    assert.throws(() => deephavenAnswer(new Uint8Array([0xff, 0xff, 0xff, 0xff, 0, 0, 0, 0])), /holds no schema/);
    assert.throws(() => deephavenAnswer(new Uint8Array([...schema, ...schema, ...rest])), /holds two schemas/);
    assert.throws(() => deephavenAnswer(rest), /rows before its schema/);
    // a batch of another schema: the rows of the answer with dictionaries, after this one's schema
    assert.throws(() => deephavenAnswer(new Uint8Array([...schema, ...split(recorded('ANSWER_43_RUNS_OF_DICTIONARY'))[1]])),
      /which no column of its schema reads|declares \d+ arrays/);
  });
});
