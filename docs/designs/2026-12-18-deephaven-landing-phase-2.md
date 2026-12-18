# Deephaven's landing, phase 2: Deephaven as a database, cut from the branch onto `main` in units (2026-12-18)

**Signed off:** not yet. What the user has said that this page rests on: of the landing plan
(`docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md`, whose phase 2 this page is), 2026-12-17: "Agree on everything let's do
it"; the same day, of the two designs it builds: "1 okay" (lite's own reader) and "2 okay" (a statement's request
beside its text); of the pages' download growth in unit 4, 2026-12-18: "If the right thing to do is raise by 150 bytes
I'm okay". The decisions it still needs are listed under "Before the user".

## The problem

`main` cannot name a Deephaven server. The Deephaven line (`claude/deephaven-3-browser`, draft PR #204) plans a query
as the server's table operations, sends it from a browser tab and reads its rows with lite's own code, proven there
against a real Deephaven 43.1 server by seven CI lanes. Phase 1 lands what needs no Deephaven; this phase lands
Deephaven as a database a query runs on. Cut as one change it is about 120 files across the planner, the plan's format,
the browser's engine and CI, too large to review at once, and two of its mechanisms (the plan's statement request, the
reader of an answer) are built to designs of their own.

## The rulings it rests on

- The landing plan (the user, 2026-12-17): phase 2 is the wire, the dialect, the browser driver, lite's own reader and
  Deephaven 43; ported code is cut from the branch, built code has its own design; nothing ruled out lands (the steps
  packed into one statement's text; PR #214's parked work); no dead half lands (its section 6).
- The plan's ruling 4: ordinary reads are lite's own, over Deephaven's Apache 2.0 protocol only; users bring their own
  server; no Deephaven jar or script joins a product artifact.
- The two signed designs, on the branch until their units: `docs/designs/2026-12-17-deephaven-statement-request.md`
  and `docs/designs/2026-12-17-deephaven-answer-loader.md`.
- The register's rows the user ruled on the branch (2026-12-11): each lands with the code it records, saying what
  `main` holds after that unit.
- `AGENTS.md`: invariants 3 and 4 (the dialect owns its rendering; what has no shape is refused by name), the
  execution tenet (the database does the work), a guard's pin moves only with a dated note, no PR adds a known red.

## The approach

**Port, in five units, each its own pull request off `main` with its own CI run and independent audit.** In order:

1. **The connection type, the wire library and the dialect.** `type: Deephaven` with its `Deephaven { host; port;
   useTls; }` specification and `PreSharedKey { keyVaultReference; }` sign-in, lite's own words with lite's own JSON,
   refused by name on legend-engine's surface (S48); the registry's arm (a host runs its plans, the platform never);
   the dialect (`sql/dialect/Deephaven`, `DeephavenBatch`), which writes a query as a batch of the server's table
   operations; the wire library (`com.legend.deephaven`: lite's own protobuf encoder and Deephaven's messages, checked
   against the 43.1 protocol jar, a test input). After it a query on a Deephaven runtime plans, and nothing sends it:
   the connector refuses by name, and no reader of the wire library is on `main` (unit 2 is its first). Proof: the
   dialect's and the wire's own tests, no server.
2. **The plan's statement request** (the statement design; plan JSON version 63): a Deephaven statement keeps the
   dialect's text and gains its request, the bytes the server reads with the places a session fills; its target
   declares the session's requests. Java and Python refuse, by name, to send a statement that has a request; the tab
   carries a plan's request unread until unit 4's session reads it. Proof: the plan's round trip and the planner's
   tests. It also settles the wire library's functions no code of the branch has called since this was built there
   (`DeephavenWire.batch`, `keys`, `send`, `stored`, `created`, `made`, and `ArrowSchema`): each lands with a reader
   or is removed. As built (2026-12-18): the unit gave none of them a reader, and removes them in a commit of its own
   (question 3 below).
3. **Lite's own reader** (the reader's design): an ordinary answer read from Arrow Flight by lite's code, Deephaven
   43's run-end and dictionary encoded columns included, its rows named and typed by the plan by position. Proof: its
   tests over answers a 42.7 and a 43.1 server sent, no server here. It is stacked on unit 1 alone and reads nothing of
   unit 2. Nothing calls it but its tests until unit 4's session does. The latest instant read back as 9999-12-31 is
   not this unit's: on the branch only a live read does it (a followed table's values, phase 3), and an ordinary
   answer shows the instant as Deephaven holds it (question 6 below).
4. **The browser driver:** the tab's session, which signs in, fills a request's places, sends it, checks each made
   table against its store's declaration and reads the rows; and the browser's SQL engines' refusal by name of a plan
   that carries a request, at about 150 bytes of each of the three pages' download budgets (accepted, above). Until
   this unit a tab asked for a grid on a Deephaven runtime refuses its plan by name, as it does any plan of a database
   other than its own ("a plan of a Deephaven database is not run on this DuckDB one", `plan-runner.ts`).
5. **The real-server lanes:** the pinned 43.1 server as a test fixture, the `deephaven` lane, and the stress corpus on
   a real server. On every pull request after a few trial nights (the plan's section 2).

**Refused by name throughout the phase:** a plan parameter and a data payload (a plan's values are not sent to a
server); a file's load; the time now; a window with no shape yet (a moving median); a named schema and a temporary
table; an `ema` over any frame but the running one; a server-side session (`Connectors`).

## What it will not do

- DataCube on Deephaven (phase 3), loading data into a server (phase 4: the loader, topics, tables made at start,
  input tables as a deployment's), shared datasets (phase 5).
- DuckDB's shared-subtrees pass (the plan's section 6: re-measured first), and plan parameters on Deephaven.
- No answer of `main`'s corpus moves; no test is skipped; nothing joins a known-red suite.

## The proof

- Each unit's pull request: `gates green`, and the checks its commit message names.
- Unit 1: `DeephavenDialectTest`, `DeephavenConnectionTest`, `DeephavenWireTest`, `DeephavenMessagesTest`, and
  DataCube's `window-columns` test (every window DataCube writes plans on a Deephaven runtime, the median refused).
- Unit 5: the stress corpus's services on a real 43.1 server, as the branch's lanes pass them.

## Before the user

1. **This page.** Is cutting phase 2 into these five units, in this order, the way to land it?
2. **The 21 pieces of a request (unit 2).** A Deephaven plan says how each statement is sent in 21 small pieces of
   data. Only the browser tab reads them, and one guard (`EdgeOnlyDataTest`) refuses plan data that no Java code
   reads. Yes means the guard lists them as plan data a host reads; no means the request is designed again. Asked
   2026-12-18; unit 2 is not opened for landing until it is answered (it is built as a draft pull request, the 21
   listed in the guard as pending this answer). Recommended: yes.
3. **The wire library's unread half (unit 1).** Six functions that build and check a whole send, and the reader of an
   Arrow schema they use, have had no caller but their tests since the plan began carrying a request's bytes. Unit 1
   lands them as the branch has them. Keep them for a later sender, or remove them? Recommended: remove them in unit 2
   unless that unit gives each a reader. Unit 2 gave none a reader, and its second commit removes them, so that
   commit alone is reverted if the answer is to keep them.
4. **The register's rows that land with unit 1.** Two new rows (an instant after 2262 is written as Deephaven's
   latest; a column's null is a value there) and Deephaven's sentences in two others (S48, `ema`'s last digits) carry
   the user's rulings of 2026-12-11 from the branch, trimmed to what `main` holds. Do they stand on `main` as written?
   Recommended: yes.
5. **Data handed to a Deephaven query (unit 1).** A query whose plan carries its own rows (a test's data, a payload)
   is refused by name on Deephaven; every other database has a way to take them. The branch left this "to rule".
   Recommended: keep the refusal until phase 4 loads data into a server.

6. **An open record's end, read back (unit 3 found it).** By the user's ruling of 2026-12-11 an instant past
   Deephaven's latest (an open record's end, 9999-12-31) is written to Deephaven as its latest,
   2262-04-11T23:47:15.999999999. On the branch only a live read turns that back into 9999-12-31; an ordinary read
   shows 2262-04-11T23:47:15.999999, where DuckDB shows 9999-12-31 for the same record. Should an ordinary read turn
   it back too? It is one line in the row reader and a test, built and not ported. Recommended: yes, in unit 4, where
   rows are first read from a server.

## Tier and landing

Tier 2 (`core/`, the build, the guards, CI in unit 5). Five pull requests off `main`, one a unit, each audited at
xhigh at most and merged by the merge flow. Unit 1 follows phase 1's `ema` and lakehouse units (its dialect writes
`ema`, and its connection joins theirs); units 2 to 5 follow in order. Unit 2 is not opened for landing until the user
answers question 2. Unit 5 needs trial nights before its lane gates a pull request.
