# Load and refresh as calls that run from anywhere (2026-12-25)

**Signed off:** Not yet signed off.

Phase 6 (`docs/designs/2026-12-22-lakehouse-end-to-end.md`). The user, 2026-12-25, in order:

- "But aren't load and refresh API calls that should be able to be run from anywhere? Or should they be if not?"
- "Load and refresh - remember that we have native and wasm versions of compiler so they can be API call there OR if
  that is not the right place we should have python and JS and java server versions of the same thing?"
- To the order below, offered with no JavaScript runner for Postgres or Snowflake: "1 Makes sense for load/refresh but
  we do want JavaScript one for warehouse and for databases like snow that have http and for its own duckdb wasm?"

So the direction is the user's: the compiler call first, the server call after sign-in, then runners in Python and in
JavaScript, the JavaScript one for a page's own DuckDB, lite's warehouse and a database that speaks HTTP. This page
records it, says what was read and tried, and lists what is still the user's to say. It builds nothing.

## What it gives

Today `load`, `refresh` and `deploy` are words of the server's program: they need Java, the model and the database's
password on one machine. After this, each is a call:

1. **The compiler answers the plan** for a load, a refresh or a deploy, wherever the compiler runs: on the JVM, in the
   native library Python loads, in the WebAssembly module a page loads, and at lite's server. The plan is data: SQL, and
   each file named by its digest.
2. **Lite's server runs one for a caller,** once it knows who is calling (the sign-in page, not yet signed).
3. **A runner in Python and one in JavaScript run a plan** as the caller, each held to the Java runner's answers.

```
POST /api/lite/v1/deployment/plan
{"model": "...", "deployment": "trades::OnSnowflake",
 "command": {"load": {"ingest": "trades::Trades", "request": "eod-2026-12-22",
                      "files": [{"dataset": "TRADE", "name": "trades.csv", "size": 1234, "digest": "9f2c..."}]}}}
→ {"plan": { ... }}                           the same bytes from every build
```

## The problem

Read from the code on `main`, 2026-12-25:

- **A command becomes a plan in one place,** `planner.DeploymentCommand.plan`, and only Java's door reaches it
  (`Execution.command`). The compiler's shared door (`planner.Boundary`, behind `/api/lite/v1/`, the WebAssembly
  module and the native library) has no such operation, so no other host can plan one.
- **Only Java's runner runs one.** Python's runner refuses a file step whatever its delivery, and a plan of writes that
  holds a check. The page's runner takes a file its DuckDB reads itself, and refuses a load inside a sequence and bytes
  sent to another machine. Neither talks to Postgres or Snowflake. Lite's server has no route that runs one.
- **The lock, the batch's number, its record and the check that a delivery lands once are all SQL in the plan.** A
  runner holds none of that. On DuckDB and Postgres the plan has no `BEGIN`: the Java runner puts one transaction
  round its steps by its driver. On Snowflake the plan is two steps, and the second is one text that holds its own.
- **What the Java runner does that is no statement of the plan's:** it signs in, to a session of the command's own,
  which it closes after; finds each file by its digest and refuses one whose size or SHA-256 differs; checks a CSV
  file's lines (`exec.CsvAsWritten`: on every database where the format has an escape character or skips lines at the
  top, and on Postgres for lines its reader would take for other rows); hands the bytes to the driver's own call
  (DuckDB reads a path, Postgres takes them by `COPY`, Snowflake by an upload to a stage, a file over 16 MB cut
  between two rows and its parts compressed and sent eight at a time); commits or rolls back; gives the answer only
  after the commit; and on DuckDB sends the plan again when another writer clashed.
- **A plan counts on that session of its own.** It leaves lite's settings on it, and on Snowflake temporary tables and
  a stage that nothing drops: the first step of a Snowflake load sent twice in one session is refused, "Object
  '__LANDED_1' already exists" (tried by this page's review).

| Tried by hand, 2026-12-25 | What it answered |
|---|---|
| The shared door given a throwaway operation that plans a command, then removed | builds as all three |
| A load, a refresh and a deploy on a DuckDB file, Postgres and Snowflake, and one refusal | the same bytes, 10 of 10 |

"All three" are the JVM's build, the WebAssembly module and the native library; each was asked the ten.

## The rulings it rests on

- **Plan only plans, exec only execs** (G4), and the plan is SQL and data only. A file enters a database through a
  load, named by its digest (`docs/DATA_IN_THE_PLAN_2026_11_09.md`). A runner sends the plan's statements and may do
  only what `docs/TENET_CHARTER.md` A3 names beside that. So a runner in another language writes no SQL either.
- **One road** (G1): every binding of lite's API answers an operation by the same code
  (`docs/records/lite-api-v1-2026-11-17.md`), and the builds are compared, not kept alike by hand.
- **It would change two things,** both with step 2 and on the user's word: the phase page's answer 4, "Loading is a
  command, not a web address. Lite's server does not know who is calling", and the unsigned sign-in page's item 8,
  that `load`, `deploy` and `refresh` are not delegated.
- **The grid page's download budget** rises only on the user's word. So does anything new at the server's door (the
  one-seam goal): step 2 must need nothing there beyond what the sign-in page asks.

## The approach

### Step 1: the compiler call

**One operation of lite's API, `deployment/plan`,** beside `query/plan`: `{model, deployment, command}` in, `{plan}`
out. The command is one of `load` (the ingest, a file for each dataset, the datasets that may be empty, an optional
request id), `refresh` (the ingest, the datasets that may be empty) and `deploy`. It is the Java door's own command, so
a plan asked here is the plan the command line runs.

- **The compiler reads no file.** The caller says each file by its name, its size and the SHA-256 of its bytes, which
  Python and a page can both work out. How a file is laid out is the ingest's to say, as today.
- **It is on every host the same way** as `query/plan`: one case on the one road (`LiteV1Api.operate`), one export of
  the module, one entry of the native library, one function in Python, one route at the server. Planning opens no
  database, so the route asks nobody to sign in, as `query/plan` asks nobody.
- **What a caller hands a runner beside the plan:** the files, each found by its digest, and what opens a session
  on the database as the caller. Nothing else: the model stays with the caller.
- **The plan's format does not change.** What is refused today is refused the same, by name.

### Step 2: the server call

After the sign-in page lands (`docs/designs/2026-12-24-server-auth-delegation.md`): `deployment/run`, the same
request, run in the database **as the caller**, answered with the rows the command prints.

- **A file goes up first, by its digest:** the server takes its bytes, refuses them unless they are that digest's, and
  keeps them until the run that names them ends. A file sent once need not be sent again when a run is tried again.
- **Who may load which ingest** is for the user (choice 5). The simplest answer is the one a query has: the database's
  own grants decide, and lite adds no rule. A DuckDB file has no users to grant to, so it is refused there by name.

### Step 3: the runners

**What a runner is.** It sends the plan's statements in order and writes none. Beside that it does what the Java
runner does that is no statement, the list above, and nothing more. So it runs each command on a session of the
command's own: it is handed what opens one as the caller, never a connection in use, and closes it after. The database
sees the caller: the sign-in page's second and third ways. In Python that is a function that opens a connection. A
page's DuckDB can give a new connection and the warehouse a new session; Snowflake by HTTPS keeps a temporary table or
stage only inside one request (its documents).

| Runner, on | Refresh and deploy | How a load's file gets there | Open |
|---|---|---|---|
| Python, DuckDB | yes | DuckDB reads it by its path | the check of its lines: choice 4 |
| Python, Postgres | yes | the driver's `COPY`, the bytes as they are | the check of its lines: choice 4 |
| Python, Snowflake | yes | the connector's upload to the plan's stage | first as one part: choice 4 |
| A page, its own DuckDB | yes | the page hands DuckDB its bytes, as today | choices 2 and 4 |
| A page, lite's warehouse | yes, as an owner | no route there takes a file today | choice 6 |
| A page, Snowflake by HTTPS | yes, not tried | **none: a page cannot send one** | choice 3 |

- **Until the check of a file's lines is there** (choice 4), a runner refuses by name a load whose format has an
  escape character or skips lines at the top, on every database, and every CSV file on Postgres. The Java runner
  refuses such a file where a line reads otherwise on two databases; a runner that took it unchecked would land it.
- **Lite ships no database driver for Python.** The runner takes psycopg 3 connections (LGPL-3.0-only) or those of
  Snowflake's connector (Apache-2.0), loads neither until it is handed one, and refuses any other by name.
- **Snowflake's connector uploads a file by a `PUT` statement** (its example page). No runner writes SQL, so the plan
  would carry that text: a change of the plan's format, which that pull request brings to the lead first.
- **One transaction** round a plan's steps is the driver's own commit and roll back, as in Java. A page's DuckDB and
  the warehouse are sent the texts the plan's target carries for it, which only a DuckDB target has. A warehouse
  session keeps a transaction from one statement to the next, and a reader there may send only `SELECT` (both read
  from its code, not tried).
- **The page's runner gains one thing** for its own DuckDB: a load that is a step of a sequence, inside that
  sequence's transaction.

**Snowflake over HTTPS, tried on the test account** with a key-pair token and a page's `Origin` header, not from a
page, in a schema of the trial's own, dropped after:

| Tried | What it answered |
|---|---|
| A statement by the SQL API | ran in 673 ms; the answer allows the page's origin |
| `PUT file://... @~` by the SQL API | refused: "Command not supported by SQL API: PUT" |
| Four statements in one request (a schema, two stages, a table) | ran, 2,061 ms |
| One request: `BEGIN`, a temporary table, `COPY INTO`, an insert, `COMMIT`, a read | ran, 2,328 ms |
| The REST API's link for a stage's file, asked for an upload | a link for reading: a `PUT` to it is refused |
| A page's first question to the store before a `PUT` | refused: no such request from another origin |

Snowflake's documents say the same of the first two: the SQL API does not support `PUT`, and a temporary table or
stage lives only inside one request of several statements. Its published description of the stage API gives the
link's request one field, how long it lasts. So a page can send a refresh, a deploy and a load's last text, and it
cannot send a file. Whether a refresh's two steps go as one request of several statements was not tried.

## What it costs

Measured on Linux x86-64 with the throwaway operation, against `main` at 9bbbeeec:

| | Before | After | More |
|---|---|---|---|
| The WebAssembly module, `classes.wasm` | 10,701,188 bytes | 10,901,610 | 200,422 (1.9%) |
| The same, gzipped at level 9 | 3,945,087 | 4,028,532 | 83,445 (2.1%) |
| The native library, `libcompiler.so` | 95,882,648 | 97,783,192 | 1,900,544 (2.0%) |

- **No guard holds the module's size.** The grid page's download budget counts the page's own script, and step 1 adds
  nothing to it: a page has no client for the call until a page's runner uses it.
- **Not measured:** what the page's runner and a Snowflake client add to that script. Each of those pull requests
  measures it first, and a client for Snowflake is fetched only by a page that reaches Snowflake.
- A plan here is 7,000 to 54,000 characters. With its model compiled, planning one took 1 to 170 ms across the three
  builds, timed once.

## What it will not do

- No runner writes SQL, compares rows or decides what a batch holds: that is the plan's.
- No second way to plan: the command line, the server and every binding ask the one door.
- No sign-in of lite's own in a runner: the caller's connection is the sign-in.
- Nothing for BigQuery or Databricks.

## The proof

- **Step 1:** cases for the three commands in the fixture that holds the browser's, the server's and Python's API
  answers alike (`lite-api-cases.json`), and the same commands added to the corpus the builds are compared over
  (`//wasm:differential_test`, `//python:bindings_test`), which holds only queries today.
- **Each runner:** shared cases, made before the first runner: a small model, its files, the plans, and what each
  table holds after each batch. The Java runner passes them first, so there is one answer to hold the others to. No
  such cases run a whole load through two runners today.
- **Snowflake:** the same batches as the Java runner's on the test account, with `run-cloud`.

## For the user to say, and what is assumed until they do

1. **One operation, `deployment/plan`, for the three commands,** the caller hashing each file. Downside: a caller
   must read a file once to hash it before planning, and again to send it.
2. **Where a page's own DuckDB keeps a history.** It lives in the page's memory, and today a history target must be a
   database that outlasts its program. Recommended: allow it in a page, said plainly to end with the tab, so a model
   can be tried whole in a browser. Downside: it looks like a history and is gone on reload. The other way, a file the
   browser keeps, is not built in lite's page and was not tried.
3. **Snowflake from a page: refresh and deploy only,** recommended. A load goes by the command, by Python or by the
   server of step 2. Downside: a page alone cannot load Snowflake. The other way is a delivery named as a file already
   on a stage, put there by something else: a new kind of delivery, whose bytes lite never sees to check.
4. **The checks of a file's lines, and the cutting of a large file, for a runner that is not Java.** Recommended: the
   Java routines compiled once more into the two libraries, as the compiler is, so there is one source; Python hands
   the library the file's path and a page the bytes it holds. Downsides: the builds grow by an amount not measured;
   the routines move out of the runner's package into one of their own, so the guards that keep planning and running
   apart move with a dated note; a page holds the file once more while it is checked. The other way is the routines
   written again in Python and in TypeScript, each held by shared cases: three copies that can drift, and slow in
   Python on a large file (an estimate, not timed).
5. **Through the server, the database's own grants decide who may load.** Downsides: a role that may write a table by
   hand may load it; and since `batch_metadata` is one table for a schema, a caller who may load one ingest there can
   write the record of another. The other way is a rule in the model, checked by the server: a second place where
   rights live, and only as good as the server.
6. **A file for lite's warehouse.** Recommended: the route of step 2, a file sent by its digest, added to the
   warehouse too; until then a page there refreshes and deploys. Downside: the warehouse gains a route that takes
   bytes. The other way is a file already in the folder its owner may read, with DuckDB working out its digest: not
   tried.
7. **The two amendments of step 2,** in a pull request of their own with it: answer 4 of the phase page and item 8
   of the sign-in page.

## Tier and landing

This page is tier 2 and lands on the user's word. It changes no code. Step 1 adds a row to lite's API's own table and
no register row: no answer of legend-engine's moves. A runner that answers otherwise than the Java runner is a
defect, not a row. The work is small pull requests, tier 2, in this order:

1. **`deployment/plan` on the one road.** No runner.
2. **The runners' shared cases,** passed by the Java runner on DuckDB.
3. **Python on DuckDB:** load, refresh, deploy; a format that needs the check of its lines refused by name.
4. **A page on its own DuckDB,** as choice 2 says, with the same refusal.
5. **The file checks for a runner that is not Java** (choice 4), which ends that refusal, then **Python on
   Postgres.**
6. **Python on Snowflake,** with `run-cloud`.
7. **A page on Snowflake over HTTPS:** refresh and deploy, with `run-cloud`.
8. **A page on lite's warehouse:** refresh and deploy, then a load as choice 6 says.
9. **Step 2, the server call,** after sign-in lands, with its two amendments.
