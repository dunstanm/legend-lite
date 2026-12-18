// A DEEPHAVEN STATEMENT'S REQUEST, AS A SESSION FILLS AND READS IT (docs/designs/2026-12-17-deephaven-statement-request.md;
// docs/DEEPHAVEN_RUN_SIDE_2026_11_16.md §4; the planner's side is core's com.legend.deephaven.DeephavenRequests). The
// planner wrote every byte a session sends -- a statement's request, and the session's own requests (plan-request.ts:
// the plan's records) -- each with the places listed where the session's numbers go: an export's id, four bytes at a
// fixed place, so filling one moves nothing. This fills those places and reads the server's answers; it encodes
// nothing, plans nothing, and never reads a statement's text. On `main` since 2026-12-18 (phase 2 of
// docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md, the browser's session); the publish request's filler since phase 3's
// first unit, the same day (the live reader opens what it publishes).

import { deephavenFields } from './deephaven-ipc.ts';
import type { CarriedRequest, DeclaredTable, PlanRequest, SessionRequests, StatementRequest } from './plan-request.ts';

/**
 * `carried`, read: a statement's request and its target's session requests, or undefined where the statement carries
 * neither. One without the other, or one that is not the planner's shape, is refused by name -- `what` names the
 * statement. The planner's own records hold every place inside its bytes (core's ExecutionPlan.Request), and a session
 * checks each place it writes (`filled`): this reads the shape, not the bytes.
 */
export function planRequest(carried: CarriedRequest | undefined, what: string): PlanRequest | undefined {
  const r = (carried?.request ?? undefined) as Partial<StatementRequest> | undefined;
  const s = (carried?.requests ?? undefined) as Partial<SessionRequests> | undefined;
  if (r === undefined && s === undefined) return undefined;
  if (typeof r?.bytes !== 'string' || !Array.isArray(r.exports) || r.exports.length === 0 || !s?.release || !s.fetch || !s.publish) {
    throw new Error(`${what} carries its request and its target's session requests, both as the planner writes them, or neither`);
  }
  return { statement: r as StatementRequest, session: s as SessionRequests };
}

/** `bytes` (base64) with each `at` place holding its id: a little-endian 32-bit number, as the planner placed it. */
export function filled(base64: string, places: readonly { readonly at: number; readonly id: number }[]): Uint8Array {
  const bytes = fromBase64(base64);
  for (const { at, id } of places) {
    if (!Number.isInteger(id) || id <= 0 || id > 0x7fffffff) throw new Error(`a Deephaven export id is positive, not ${id}`);
    if (at < 0 || at + 4 > bytes.length) throw new Error(`a place at ${at} is outside the plan's ${bytes.length} bytes`);
    new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).setInt32(at, id, true);
  }
  return bytes;
}

/** The publish request for `exportId` under `requests.publish.namePrefix + name`, `name` the characters the plan
 *  leaves a place for (`nameLength` of them). */
export function publishRequest(requests: SessionRequests, exportId: number, name: string): Uint8Array {
  const { nameLength } = requests.publish;
  if (!/^[0-9a-z]+$/.test(name) || name.length !== nameLength) {
    throw new Error(`a published name's characters are ${nameLength} of [0-9a-z], not '${name}'`);
  }
  const bytes = filled(requests.publish.bytes, [{ at: requests.publish.export, id: exportId }]);
  if (requests.publish.name + nameLength > bytes.length) {
    throw new Error(`the published name's place at ${requests.publish.name} is outside the plan's ${bytes.length} bytes`);
  }
  bytes.set(new TextEncoder().encode(name), requests.publish.name);
  return bytes;
}

/** A column of a table the server made, as its schema names it: its name and its Deephaven type (null: none). */
export interface MadeColumn {
  readonly name: string;
  readonly type: string | null;
}

/** What the server answered for one export of a batch: its id (0 when it names none), whether it was made, why not,
 *  and its columns. */
export interface Created {
  readonly exportId: number;
  readonly success: boolean;
  readonly errorInfo: string;
  readonly columns: readonly MadeColumn[];
}

/** One message of a batch's answer (`ExportedTableCreationResponse`: result_id 1, success 2, error_info 3,
 *  schema_header 4; the rest skipped by protobuf's own rule). */
export function created(message: Uint8Array): Created {
  let exportId = 0;
  let success = false;
  let errorInfo = '';
  let columns: readonly MadeColumn[] = [];
  for (const f of fields(message)) {
    if (f.number === 1 && f.bytes) exportId = exportOf(f.bytes);
    else if (f.number === 2 && f.value !== undefined) success = f.value !== 0n;
    else if (f.number === 3 && f.bytes) errorInfo = new TextDecoder().decode(f.bytes);
    else if (f.number === 4 && f.bytes && f.bytes.length > 0) columns = schemaColumns(f.bytes);
  }
  return { exportId, success, errorInfo, columns };
}

/** A request's whole answer read against it (DH16): why it failed (each null when every table was made as declared).
 *  The server answers once for EVERY operation of the batch, an operation it exported naming its export and one it did
 *  not naming none (measured on 42.7, 2026-11-17): every answer is read for its success, the exported ones matched to
 *  the request's exports by their ids. */
export function made(answers: readonly Uint8Array[], request: StatementRequest, ids: readonly number[]): {
  readonly refused: string | null;
  readonly mismatch: string | null;
} {
  let refused: string | null = answers.length === request.answers ? null
    : `the server answered ${answers.length} of the statement's ${request.answers} operations`;
  let mismatch: string | null = null;
  const byId = new Map(ids.map((id, i) => [id, request.exports[i]!]));
  const answered = new Set<number>();
  for (const answer of answers) {
    const c = created(answer);
    if (!c.success) {
      refused ??= c.errorInfo;
      continue;
    }
    // an operation the statement does not export: made, and read for nothing more
    if (c.exportId === 0) continue;
    answered.add(c.exportId);
    const e = byId.get(c.exportId);
    if (e === undefined) {
      refused ??= `the server answered for export ${c.exportId}, which the statement did not make`;
      continue;
    }
    if (e.declared !== undefined) mismatch ??= mismatchOf(e.declared, c.columns);
  }
  for (const id of ids) if (!answered.has(id)) refused ??= `the server did not answer for export ${id}`;
  return { refused, mismatch };
}

/** Why `held`, the columns the server made a store's table's read as, are not what `declared` says; null if they are. */
function mismatchOf(declared: DeclaredTable, held: readonly MadeColumn[]): string | null {
  const byName = new Map(held.map((c) => [c.name, c]));
  const wrong: string[] = [];
  for (const d of declared.columns) {
    const c = byName.get(d.name);
    if (c === undefined) wrong.push(`${d.column} is not in the table the server made`);
    else if (c.type !== d.type) {
      wrong.push(`${d.column} is held as ${c.type ?? 'no Deephaven type'}; its store declares ${d.declared} (${d.type}`
        + ' on Deephaven)');
    }
  }
  return wrong.length === 0 ? null
    : `the server's table ${declared.table} is not what its store declares: ${wrong.join('; ')}`;
}

/** The export a `TableReference` names: its ticket's id, 0 when it names none (a batch offset, a scope ticket). */
function exportOf(reference: Uint8Array): number {
  for (const f of fields(reference)) {
    if (f.number !== 1 || !f.bytes) continue;
    for (const t of fields(f.bytes)) {
      if (t.number !== 1 || !t.bytes) continue;
      const b = t.bytes;
      if (b.length !== 5 || b[0] !== 0x65) return 0;
      return new DataView(b.buffer, b.byteOffset + 1, 4).getInt32(0, true);
    }
  }
  return 0;
}

/** A schema message's columns: each field's name and its `deephaven:type`, read by lite's own loader of a Deephaven
 *  answer (deephaven-ipc.ts), which reads a run-end encoded column's field where the library's reader refuses it. */
function schemaColumns(header: Uint8Array): readonly MadeColumn[] {
  return deephavenFields(header).map((f) => ({ name: f.name, type: f.metadata.get('deephaven:type') ?? null }));
}

/** A protobuf message's fields, each its number and either its varint value or its bytes. */
function fields(message: Uint8Array): { readonly number: number; readonly value?: bigint; readonly bytes?: Uint8Array }[] {
  const out: { number: number; value?: bigint; bytes?: Uint8Array }[] = [];
  for (let at = 0; at < message.length;) {
    const [key, afterKey] = varint(message, at);
    const number = Number(key >> 3n);
    const wire = Number(key & 7n);
    if (wire === 0) {
      const [value, next] = varint(message, afterKey);
      out.push({ number, value });
      at = next;
    } else if (wire === 2) {
      const [length, start] = varint(message, afterKey);
      const end = start + Number(length);
      if (end > message.length) throw new Error('a Deephaven answer ended inside a field');
      out.push({ number, bytes: message.subarray(start, end) });
      at = end;
    } else if (wire === 1) {
      at = afterKey + 8;
    } else if (wire === 5) {
      at = afterKey + 4;
    } else {
      throw new Error(`a Deephaven answer holds wire type ${wire}, which no message lite reads uses`);
    }
  }
  return out;
}

/** A base-128 varint at `at`: its value, and where the next field starts. */
function varint(bytes: Uint8Array, at: number): [bigint, number] {
  let value = 0n;
  for (let shift = 0n, i = at; shift < 64n; shift += 7n, i++) {
    const b = bytes[i];
    if (b === undefined) throw new Error('a Deephaven answer ended inside a number');
    value |= BigInt(b & 0x7f) << shift;
    if ((b & 0x80) === 0) return [value, i + 1];
  }
  throw new Error('a Deephaven answer holds a number longer than 64 bits');
}

function fromBase64(text: string): Uint8Array {
  const binary = atob(text);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
  return out;
}
