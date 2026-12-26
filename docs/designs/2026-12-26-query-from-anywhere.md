# A query runs on Snowflake and Postgres from a page, from Python and from DataCube (2026-12-26)

**Not yet signed off.**

The user, 2026-12-26: "Yes to all, and we want to close the gaps you found too please". The gaps, as they read them:

- "Gap in DataCube: it opens lakehouse tables from the browser's own DuckDB and Deephaven, but not from Postgres or
  Snowflake."
- "Gap on Snowflake: lite writes a query's SQL, but your own code or tool has to send it."

## What it gives

A page's own code asks Snowflake as the person signed in there, and Python asks Snowflake or Postgres. Typed rows come
back:

```ts
const { columns, rows } = await queryOnSnowflake({ signIn }, planner, model, 'trades::OnSnowflake', query);
```
```python
rows = ll.run_query(model, "|#I{trades::Trades.TRADE}#->latest()", "trades::OnPostgres", opens=lambda: psycopg.connect(...))
```

DataCube opens a deployment's datasets and access points there, and the classes of a data space whose rows are there.
Its Load a file, Refresh and Deploy work there too. Each person sees the rows that the database lets them see.

## The problem

Read from the code on `main`, 2026-12-26:

- `commandOnSnowflake` sends a load, a refresh or a deploy. Nothing sends a query. Python's `opens=` is for the three
  commands alone.
- DataCube lists a deployment on either database with "keeps its history alone, with no live tables to open". A data
  space on one is planned for that database, and then sent to the browser's own DuckDB.

## The rulings it rests on

- The user, 2026-12-25: "we do want JavaScript one for warehouse and for databases like snow that have http and for its
  own duckdb wasm?"; "is there any real solution where the server does not hold some God mode secret". 2026-12-24: "a
  lot of our code queries from wasm and python build in on client side / Server needs to do auth delegation as the
  original user"; "We need views and functions to respond with the rows of the user that is querying"; and of sign-in,
  "what's the dumbest most simple we can do since this won't be the real enterprise version - but with some
  interface/abstraction to plug in real".
- The planner writes all the SQL, and a runner only sends it (G4). One road (G1): a page plans with the same compiler as
  the server.

## The approach

**Where a grid runs is decided by its connection, in the one place that decides it today** (`runtime-engines.ts`), alike
for a deployment's tables and for a data space's classes:

| The connection is on | Its queries are sent |
|---|---|
| DuckDB, Deephaven | as today |
| Snowflake | by the page itself, to Snowflake's HTTPS API, as the person signed in there |
| Postgres | by lite's server (`query/run`), as the person, by the Kerberos ticket their browser sends |

Any other stays as it is. The picker names the database of each deployment.

**Snowflake.** One sender for a page's own code and for DataCube. The plan names the account, and the person's token
goes to that account's address alone. Each query is sent so that it can be stopped at any moment, and a query that the
grid has moved on from is stopped. The answer is read part by part.

**One reader of Snowflake's values.** Its API writes each value as text, by its type. The reader makes of it what a page
has for the browser's own DuckDB (`values.ts`): a whole number past 2^53 with every digit, a decimal's digits, a day, a
time and a date-time to the microsecond, NaN and the infinities, a document as its JSON, null. The reading of a
command's three types today becomes this one.

**Postgres.** The server plans and runs, and answers typed rows, which a page reads already. The connection says `auth:
DelegatedKerberos`; one that names a password is refused in the server's words, as today.

**Python** runs the plan on the connection its caller opens, as it runs a command, and answers rows as dictionaries of
Python's own types.

**The first 1,000 rows.** A grid on either database opens on its first 1,000 rows and says how many there are, as grids
that share a page do today. Downside: to see more, a person raises the grid's limit, and pays for the wait: a million
rows are 185 MB.

**The buttons** are two more answers behind the interface that the browser's own history has (#667: `commands`):
`commandOnSnowflake`, and `deployment/run`. A file chosen on the computer reaches Snowflake by a link that lite's server
gives; a page that is given none says so, and refreshes and deploys all the same.

**The page's first download does not grow.** The new code is fetched when a model on such a database is first read.

### Choice 1: how a person signs in to Snowflake from DataCube

Lite ships no secret and holds none. A page is given a function that answers a token: that is the place to plug in the
real one. Two ways fill it, and I recommend both:

| | The person | Snowflake's administrator, once | It lasts |
|---|---|---|---|
| **a.** The company's own service gives the page a token (`config.json` names its address) | nothing | an integration that makes Snowflake trust that service | as the company sets; the page asks again |
| **b.** Where there is none, the person pastes a token of their own | makes it on Snowflake's site, needing no right | by default a network policy for that person, or a setting that lifts the need | 15 days unless they say otherwise, 365 at most |

- **Downside of a:** a company has to run such a service. The one lite has is for its tests alone.
- **Downside of b:** the token does all its person may do, unless they limited it to one role as they made it. It stays
  in this tab's memory and nowhere else, so a reload asks again; but a bad script on the page could take it, and use it
  until it ends.
- **Not possible:** Snowflake's own sign-in window. A page alone cannot finish it (tried: below), so a server would have
  to.

A sign-in that ends in the middle: Snowflake refuses the next query before it runs anything. The page asks for a new
token and sends the query again; where none comes, the grid keeps its rows and offers to sign in.

**On Postgres** nothing is asked: the browser sends the person's ticket. DataCube is served from the address of lite's
server for that, as every page that uses tickets is.

### Choice 2: 2.4 seconds a click on Snowflake, or 1.0

Lite sets fourteen of the session's settings before each query, since a company's own could change an answer.
Snowflake's API has no session, so they go with every query, and take about half of each click (measured below). I
recommend a last step that does without them. The request itself can carry five of the fourteen: the time zone, how a
day, a time and a date-time are written, and the count of statements. Lite's plan says which of the other nine its own
SQL depends on, and a query that depends on none is sent alone. No SQL is written differently. **Downside:** the plan
has to be right about the nine, so each is held to a check on the account; and a query that does depend on one stays at
2.4 seconds. Without the step all the rest works, slower.

## Tried by hand, 2026-12-26

DataCube's own page, changed for the trial, over 1,000,001 trades in the table that lite's own load had made: on our
Snowflake account (a Small warehouse, which others used at the time), and on a Postgres of the tests'. All of it is gone
again.

| Tried | Got |
|---|---|
| An access point through its deployment, and a class through its data space, on both | open; sorted, filtered, grouped, pivoted |
| Postgres in Firefox, signed in by ticket as alice and as bob | alice's three regions and bob's one; no session left behind |
| A click on Snowflake, the middle of 18, no query asked before | 2.4 s; 1.0 s without the settings. Opening: 3.3 s and 2.1 s |
| The queries of the same clicks, sent as choice 2's step would, with no page around them | 0.9 s a click, and 1.6 s with the settings before them; one that is waited for this way can still be stopped |
| Which of the fourteen settings a request can carry | five, and they hold in its query; the other nine are refused |
| A click on Postgres, nine of them once | 0.8 s for rows; 2.9 to 5.0 s for groups, nearly all of it Postgres counting |
| What lite itself adds to a query on Postgres, sign-in and planning | 24 ms with a small model, 0.2 s with one of 2.3 MB |
| Every row of the million, as a grid alone on its page asks today | Snowflake: 24 s, and again at each sort. Postgres, by lite's server and no page: 3.8 s |
| Each type's hard values by Snowflake's API | exact, and in one form whatever the session's settings are |
| A query stopped | Snowflake says it was stopped; Postgres has let go of it after 58 ms |
| A token that has ended | refused before anything ran, and a page may read the refusal |
| The answer of Snowflake's own sign-in | a page may not read it |
| A parameter sent beside the settings | a whole number past 2^53 came back one off, and Snowflake's documents allow none |

A token pasted by a person was not tried: making one changes a user of the shared account.

**What a click costs.** It sends one to three queries. Snowflake bills the time its warehouse is awake, not the query: a
minute at least each time it wakes, then by the second until it falls asleep. So an hour of clicking costs an hour of
that warehouse, for one person or for twenty who share it; ours, a Small one, uses 2 credits an hour. A session of
twelve steps sent 22 queries: 13 ran, for 3.1 to 3.7 s in all, and 9 came from Snowflake's memory of earlier answers. On
Postgres each query is a sign-in of its own.

## What it will not do

- Nothing for BigQuery or Databricks. Lite's server never signs in to Snowflake.
- No grid follows its table: it reads again when a person asks, or when a command from its own page has landed.
- What needs the browser's own DuckDB stays refused there by name, as on Deephaven: a join of two grids, a copy into the
  browser (Snap), and an Output into a table.
- A query that takes parameters, or a pivot whose columns only the data names, is refused by name by a page's own code
  and by Python on these two; the caller writes the values into the query, as DataCube does. After choice 2's step it
  can be lifted.

## The proof

- **One list of values,** each type with its hard ones, that every runner answers alike: a page and Python on DuckDB,
  lite's server, Python on Postgres, and a page and Python on Snowflake.
- **On every pull request:** DataCube in Chromium over a stand-in for Snowflake that answers what the account answered,
  a stopped query and an ended sign-in among it; DataCube in Firefox on Postgres, as alice and as bob.
- **On the account** (`run-cloud`), in a schema of the test's own: the list of values, an answer in parts, a query
  stopped, and DataCube itself.
- **Two tests' answers move:** `HistoryPlannerTest` and `runtime-connections.test.ts` hold that a page opens no
  deployment kept on Postgres. It will.

## The order of work

Small pull requests, tier 2, each useful alone.

1. A page's own code on Snowflake, and Python on Snowflake and Postgres, with the list of values.
2. DataCube on Snowflake, with choice 1.
3. DataCube on Postgres.
4. The three buttons on both, once #667 has landed.
5. Choice 2's step, if it is wanted.

The sign-in facts are from Snowflake's documents, read 2026-12-26: programmatic access tokens, Snowflake OAuth for
custom clients, External OAuth, the SQL API's responses and its several statements in a request, and what a warehouse
costs.
