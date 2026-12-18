# Deephaven's landing, phase 2: Deephaven as a database, cut from the branch onto `main` in units (2026-12-18)

**Signed off:** not yet. What the user has said that this page rests on: of the landing plan
(`docs/DEEPHAVEN_LANDING_PLAN_2026_12_17.md`, whose phase 2 this page is), 2026-12-17: "Agree on everything let's do
it"; the same day, of the two designs it builds: "1 okay" (lite's own reader) and "2 okay" (a statement's request
beside its text); of the pages' download growth in unit 4, 2026-12-18: "If the right thing to do is raise by 150 bytes
I'm okay" (as built, no budget moved: unit 4 below). The decisions it still needs are listed under "Before the user".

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
   table against its store's declaration, reads the rows with unit 3's reader and lets a table go; and the refusal,
   by name, of a plan that carries a request by the browser's engines that send text. As built (2026-12-18):
   - **What it adds is the session, and no page opens one yet.** A tab asked for a grid on a Deephaven runtime still
     refuses its plan by name, as it does any plan of a database other than its own ("a plan of a Deephaven database
     is not run on this DuckDB one", `plan-runner.ts`): the engine a connection chooses is phase 3. Until then the
     session's callers are its witness (`engine-client/test/deephaven-session.test.ts`: what it sends is the plan's
     bytes, byte for byte) and unit 5's real-server pages.
   - **Cut from the branch's session, each for the phase that calls it:** publishing a result under a shared name,
     a read begun while its table is made, the engine's counts, and signing in again when the server forgets a
     session (all phase 3: the engine and the live reader). Two pieces nothing on the branch read are not brought (a
     kept result's columns, the session's `ping`).
   - **The refusal cost 57 bytes on the grid page and nothing on the other two** (measured gzipped, with and
     without it: grid 450,579 to 450,636 of 450,700; engine 435,095 to 435,096 of 435,250; the notebook's module
     464,157 to 464,153 of 464,300). No budget moved; the 150 bytes the user accepted were not needed.
   - **The one-sentence rule for a runtime whose requests are not SQL text** (the user's ruling of 2026-11-16) lands
     with the runtime it rules: a paragraph of `docs/TENET_CHARTER.md` A3 and an amendment of
     `docs/decisions/the-invariants.md`, as the branch words them (question 7 below).
5. **The real-server lanes:** the pinned 43.1 server as a test fixture, the `deephaven` lane, and the stress corpus on
   a real server. On every pull request after a few trial nights (the plan's section 2). As built (2026-12-18):
   - **One test, the stress corpus's services on the pinned server** (`//datacube:deephaven_corpus_test`). The
     corpus's own generator plans every service test on a Deephaven runtime over the corpus's store
     (`StressOnDeephaven`, compatibility's test code); a page in the pinned Chromium sends each plan's request with
     unit 4's session and reads its rows with unit 3's reader; the stress suites' own judge compares each answer with
     the test's expectation. Measured on the 43.1 server: 4,936 of 6,202 pass, which is the test's floor; 17 of the
     4,953 that plan differ; 1,249 have no plan on Deephaven, each counted with its reason; the server refused none.
     These are the branch's numbers, and the same 17 by name. Of the 17, the branch's record of 2026-12-11 says 16
     fail the same way on DuckDB and `TF_TapeEma` is the `ema` register row's last digits; that was not run again
     here.
   - **How the tables reach the server: the fixture's start script, test input.** The generator writes the corpus's
     test data (402 tables: each its declared columns and its rows' text) to a file; the server's start script
     (`datacube/test/deephaven/corpus/corpus.groovy`) reads it and makes each table with Deephaven's public
     `TableTools`. No product path loads data into a server (phase 4).
   - **Cut from the branch's test:** its second half, the trading desk's 23 screens on Deephaven against DuckDB's
     answers (phase 3: it needs the desk's data space on a Deephaven context). The branch's six other real-server
     tests come with the phases that land what they prove.
   - **CI: the night first** (question 9 below). `//gates:deephaven` holds the test and is one of the night's extra
     lanes (`//gates:nightly_extra`), so the night runs it on Linux x86-64 in a job of its own, after the product
     job, and a pull request runs it only under the label `run-heavy`. No workflow's steps change. After its trial
     nights it becomes a lane of every pull request by one small change: the suite moves from `nightly_extra` to
     `lanes`, the test leaves `heavy`, and the maps are repacked.
   - **A pull request without the label still downloads the server's archive in two or three jobs, though it runs
     nothing on it** (measured: analysing `//tools/ci:shards_test` and `//tools/ci:heavy_groups_test` from a fresh
     Bazel server fetched it). Their queries load every heavy test's inputs, and the product's checks analyse every
     target of `//datacube`. Not downloading it there needs a build flag that names the server only where the test
     runs (question 10 below).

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
- Unit 4: `engine-client/test/deephaven-session.test.ts` over a capturing stand-in for the server, no server here:
  the bytes sent are the plan's but for the places it lists; a table held is not made again, and one let go past the
  keep is; a table held otherwise than its store declares is refused by name; a recorded answer's rows are read by
  the plan's declared ticket; the engines that send text refuse a plan that carries a request, and send nothing.
- Unit 5: the stress corpus's services on a real 43.1 server, as the branch's lanes pass them:
  `bazel test //datacube:deephaven_corpus_test`, which holds the count of passes to its floor (4,936) and writes the
  failing and the unplanned tests by name; in CI, the night's job `extra-04`, and `//tools/ci:shards_test` and
  `//tools/ci:heavy_groups_test` over the new lane.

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
   rows are first read from a server. Unit 4 is built without it, pending this answer.
7. **The rule's two paragraphs (unit 4).** The user ruled on 2026-11-16 that every request a runtime sends is one the
   plan declares, and that the runtime chooses only when. The branch recorded it in `docs/TENET_CHARTER.md` (A3) and
   as an amendment of `docs/decisions/the-invariants.md`; unit 4 brings both to `main` with the session they rule,
   saying of live reads that they are phase 3's. Both cite the branch's run-side document
   (`docs/DEEPHAVEN_RUN_SIDE_2026_11_16.md`), which is not on `main`. Do the two paragraphs stand on `main` as
   written, and does the run-side document land with them or with phase 3? Recommended: they stand; the document
   lands with phase 3, whose engine most of it describes.
8. **The publish request has no reader on `main` until phase 3 (units 2 and 4).** A plan's target declares three
   session requests; the session unit 4 lands sends two (a table let go, a read of rows). The third, publishing a
   table for the live reader, is five of the 21 pieces of question 2: declared by every Deephaven plan from unit 2,
   read by nothing until live reads land. Leave it declared (recommended: the plan's format then moves once), or take
   it out of the plan until phase 3 (a second format version)?
9. **The real-server test runs in the night first (unit 5).** The plan's section 2 says the real-server lanes join
   every pull request "after a few trial nights". Unit 5 puts its one test in the night's extra lanes: every night
   on Linux x86-64, and on a pull request only under `run-heavy`. Two sentences of `AGENTS.md` (the dev loop) then
   need a clause, by the user's word: that the label adds only the measurements and scale tests, and that every
   heavy correctness test runs on every pull request. This unit does not edit `AGENTS.md`. How many green nights
   before the lane gates a pull request? Recommended: three.
10. **The server's archive is downloaded by two or three jobs of every pull request during the trial (unit 5).**
    They do not run the test; Bazel fetches the 270 MB archive because those jobs analyse it. Accept that for the
    trial (recommended: the lane fetches it on every pull request afterwards anyway), or add a build flag that names
    the server only in the night's job (a new switch, and a workflow change)?

## Tier and landing

Tier 2 (`core/`, the build, the guards, CI in unit 5). Five pull requests off `main`, one a unit, each audited at
xhigh at most and merged by the merge flow. Unit 1 follows phase 1's `ema` and lakehouse units (its dialect writes
`ema`, and its connection joins theirs); units 2 to 5 follow in order. Unit 2 is not opened for landing until the user
answers question 2, and unit 4 (which edits a ruling's file) not until question 7. Unit 5 needs trial nights before
its lane gates a pull request.
