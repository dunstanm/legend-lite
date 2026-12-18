// A STATEMENT'S REQUEST, AS A PLAN CARRIES IT (PlanJson v63: core's ExecutionPlan.Request and SessionRequests;
// docs/designs/2026-12-17-deephaven-statement-request.md, signed 2026-12-17). Most databases are sent a statement's
// text. One that reads a binary protocol (Deephaven) is sent the statement's `request` instead: the bytes the planner
// wrote, with the places listed where a session writes its own numbers; and its target's `requests`: what a session of
// that database sends around any statement (letting a table go, reading rows, publishing). The text stays in the plan as
// the readable form, the key a cache holds the plan by, and the query pane's text; no session sends it.
//
// This is the record, as a plan carries it: UNREAD. It reads nothing, sends nothing and encodes nothing. The session
// that sends a request reads it where it sends it, in code a page loads with that session alone, so a page that opens
// no such session carries none of the reader. No such session is on `main` yet: the tab's Deephaven session, with the
// typed shape of a request and its one reader, is the landing's next browser unit
// (docs/designs/2026-12-18-deephaven-landing-phase-2.md, unit 4), and so is the refusal by name, in the engines that
// send text, of a plan that carries a request. Until then the tab has no engine of a Deephaven connection, and the
// plan runner refuses, by name, a plan of another database's type than its session's (plan-runner.ts checkTarget).

/** What a plan's JSON carries of a statement's request, NOT YET READ: the statement's own (`sql.request`) and its
 *  target's session requests (`sql.target.requests`). A plan hands it on as it came; the session that sends it reads
 *  it. */
export interface CarriedRequest {
  readonly request?: unknown;
  readonly requests?: unknown;
}

/** What a statement of a plan's JSON carries of a request, or undefined where it carries none (a database sent text). */
export function carriedRequest(request: unknown, requests: unknown): CarriedRequest | undefined {
  return request == null && requests == null ? undefined : { request, requests };
}
