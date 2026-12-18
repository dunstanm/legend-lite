// A STATEMENT'S REQUEST, AS A PLAN CARRIES IT (PlanJson v63: core's ExecutionPlan.Request and SessionRequests;
// docs/designs/2026-12-17-deephaven-statement-request.md, signed 2026-12-17). Most databases are sent a statement's
// text. One that reads a binary protocol (Deephaven) is sent the statement's `request` instead: the bytes the planner
// wrote, with the places listed where a session writes its own numbers; and its target's `requests`: what a session of
// that database sends around any statement (letting a table go, reading rows, publishing). The text stays in the plan as
// the readable form, the key a cache holds the plan by, and the query pane's text; no session sends it.
//
// This is the record, as a plan carries it. It reads nothing, sends nothing and encodes nothing: the session that sends a
// request reads it where it sends it (deephaven-requests.ts `planRequest`, loaded with that session alone), so a page
// that opens no such session carries none of the reader. An engine that sends text reads no request, and refuses, by
// name, a plan that carries one (query-engine.ts `sentAsText`, 2026-12-18): a statement sent as its request is never
// sent as its text.

/** A store's table as its store declares it, read by one of a request's operations: each column's name in the made
 *  table, its name on the server, the type the server must hold it as, and the type its store declares. */
export interface DeclaredTable {
  readonly table: string;
  readonly columns: readonly { readonly name: string; readonly column: string; readonly type: string; readonly declared: string }[];
}

/** A table a request exports: the place the session's number for it is written (four bytes, little-endian), the
 *  operation it is, and the store's table it reads, if one. */
export interface RequestExport {
  readonly at: number;
  readonly op: number;
  readonly declared?: DeclaredTable;
}

/** A statement as its database reads it: its bytes (base64), the tables it exports (the last its result), how many
 *  answers the server gives for it, and the name a session holds its result by (SHA-256 of the bytes, places zeroed). */
export interface StatementRequest {
  readonly bytes: string;
  readonly exports: readonly RequestExport[];
  readonly answers: number;
  readonly identity: string;
}

/** A request of the session's own: its bytes (base64) and the place a table's number is written. */
export interface FilledRequest {
  readonly bytes: string;
  readonly export: number;
}

/** What a session sends around a plan's statements: letting a table go, the ticket a read of rows names, and
 *  publishing a table under a shared name -- `name` the place of the name's own `nameLength` characters, written after
 *  `namePrefix`, which the bytes already hold. (No session on `main` publishes yet: the live reader's, the landing's
 *  phase 3.) */
export interface SessionRequests {
  readonly release: FilledRequest;
  readonly fetch: FilledRequest;
  readonly publish: FilledRequest & { readonly name: number; readonly nameLength: number; readonly namePrefix: string };
}

/** What a session is handed for one statement: the statement's request, and its target's session requests. */
export interface PlanRequest {
  readonly statement: StatementRequest;
  readonly session: SessionRequests;
}

/** What a plan's JSON carries of a statement's request, NOT YET READ: the statement's own (`sql.request`) and its
 *  target's session requests (`sql.target.requests`). A plan hands it on as it came; the session that sends it reads it
 *  (deephaven-requests.ts `planRequest`), so a page that opens no such session carries none of the reader. */
export interface CarriedRequest {
  readonly request?: unknown;
  readonly requests?: unknown;
}

/** What a statement of a plan's JSON carries of a request, or undefined where it carries none (a database sent text). */
export function carriedRequest(request: unknown, requests: unknown): CarriedRequest | undefined {
  return request == null && requests == null ? undefined : { request, requests };
}
