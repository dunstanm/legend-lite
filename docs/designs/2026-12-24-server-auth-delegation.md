# Lite's server runs each request in the database as the caller (2026-12-24)

**Signed off:** Not yet signed off.

This is the page the phase's own page asks for before its step 5, "signing lite's server in to a database"
(`docs/designs/2026-12-22-lakehouse-end-to-end.md`). No product code is written before it is signed.

## The problem

The user, 2026-12-24: "I mean we need currentUserId in views and udtfs that how we do row level permissions no!", and
"We need views and functions to respond with the rows of the user that is querying - a lot of our code queries from
wasm and python build in on client side / Server needs to do auth delegation as the original user".

`currentUserId()` is the database's own answer wherever lite writes it: `current_user` on Postgres, `CURRENT_USER()` on
Snowflake, `SESSION_USER()` on BigQuery, `current_user()` on Databricks. So a row-level filter is right exactly when the
database session is the caller's. Who the database sees today (read at `12cc8b50`):

| Who sends the SQL | Who the database sees |
|---|---|
| A page or a script that plans in the browser or in Python and sends the SQL on the user's own connection | the user |
| The `load` and `deploy` commands | whoever runs them, with the secrets of their own environment |
| Lite's server (`query/run`) | no user at all: see below |

Lite's server reads one header of a request, `Origin`, and knows one user, `anonymous`. It refuses by name every
connection whose `auth:` carries a credential, and does not open BigQuery or Databricks at all. So no request through
the server reaches a database that has users today, but for one that asks for no password, where every caller is the
same account.

**What "the session is the caller's" has to mean,** tried by hand on Postgres 16 (2026-12-24). The reader is alice. A
view, and a function with its owner's rights as step 3 deploys one, each keep the rows whose owner is `session_user`:

| How the session became alice's | The view answers | The function answers |
|---|---|---|
| Signed in as alice | alice's rows | alice's rows |
| Signed in as a shared account, then `SET ROLE alice` | the shared account's rows | the shared account's rows |
| Signed in as a superuser, then `SET SESSION AUTHORIZATION alice` | alice's rows | alice's rows |

`SET SESSION AUTHORIZATION` was refused to every account but a superuser. (With `current_user` in place of
`session_user` the view was right in all three and the function wrong in all three: inside it, that is its owner.) What
step 3 measures of its own views governs them; this table only says which sessions can be right at all.

**What legend-engine does** (read at the pin, 4.145.0, not recalled):

- **It has no sign-in of its own.** Whoever runs it sets one up in front (pac4j), and a request's profile becomes its
  identity. Only a Kerberos profile does: any other caller is `_UNKNOWN_` (`Identity.makeIdentity`).
- **Only Kerberos is delegated.** `auth: DelegatedKerberos` opens the connection as the caller, with the caller's own
  ticket (`Subject.doAs`). `UserNamePassword`, `MiddleTierUserNamePassword`, `SnowflakePublic`, `ApiToken` and the two
  Google ones all sign in as one shared account, whose secret is in the server's vault. `OAuth` is read from a model and
  has nothing behind it when run ("No transformer provided for Authentication Strategy").
- **`currentUserId()` goes to the database as its own function** there too (`CURRENT_USER()`), so under a shared account
  every caller is that account.
- **It keeps a pool for each connection and caller,** closed after ten minutes unused (`ConnectionStateManager`).

Lite's parser reads all of those words and refuses any other by name. Its `load` and `deploy` sign in with two of them
(`UserNamePassword` on Postgres, `SnowflakePublic` on Snowflake). So upstream gives a model no word that means "as the
caller, with their token".

## The rulings it rests on

- **The user's words above.** A row-level permission lives in the database, and holds when the session is the user's.
- **"Signing lite's server in to a database** is a design of its own, 'next' (the user, 2026-12-15): it cannot be parted
  from who is calling the server" (the phase's page). This is that design.
- **Nothing kept or pooled is lent from one identity to another** (`docs/designs/2026-12-14-serving-path-end-to-end.md`;
  the pool's key has held the identity since 2026-12-15, for this).
- **G4 and G11:** a plan is SQL and data, portable, and "carries a credential by reference alone; who is asking is the
  host's data". **Tenets 1 and 2 of the six:** `currentUserId()` is the database's value; Java writes no user into SQL.
- **Invariant 4, no fallbacks:** a request that cannot be signed in as its caller is refused, never run as someone else.
- **Loading is a command** (the phase's page, answer 4): "Whoever runs it is the caller."
- **What it changes, on the user's word with this page:** the phase's page says lite's server "goes on refusing a
  connection with a password". It still never signs in with a password of its own; it signs in as the caller.

## The approach

An access point keeps each reader's own rows: `...->filter(p | $p.owner == currentUserId())`. Alice's page, or her
script, sends her single sign-on's token with the request of today. Bob sends his. Nothing else differs:

```
curl https://lite.example.com/api/lite/v1/query/run \
     -H "Authorization: Bearer $ALICE_TOKEN" -H "Content-Type: application/json" \
     -d @positions.json       # as today: the model, the query #P{trades::Desk.positions}#, the runtime, the format
```

Alice gets the rows the database gives alice, Bob the rows it gives bob. With no token the answer is `401`: "connection
'trades::Postgres' is signed in to as the caller, and this request carries no token". The server is started with the
databases it may sign callers in to:

```
java -jar server_deploy.jar --as-caller-on db.example.com --caller-name preferred_username
```

1. **The request carries a bearer token** of the company's single sign-on, in the `Authorization` header, put there by
   the page or the script: never a cookie, so no other page can make a browser send it. Lite makes no sign-in page and
   no token of its own.
2. **The database checks the token; lite does not.** The server hands it to the database as the sign-in. A token that
   is forged or expired is refused by the database, and the caller is answered `401` in the database's words. The
   server holds no password of its own for any database, so it can never read more than its caller can.
3. **A token goes only to a database named when the server started** (`--as-caller-on`), and only over TLS or on the
   same machine. A model travels in the request, and it names its database: without the list, a model could send its
   reader's token to a host of its author's choosing. A database not on the list is refused by name before anything is
   sent.
4. **At the server every sign-in is the caller's.** A connection's `auth:` in the model says how its operator's
   commands sign in (`load`, `deploy`), from the operator's environment. The server never reads those secrets. A
   connection that needs no sign-in (DuckDB, a database in memory) is opened as today.
5. **The user enters at the door, beside the plan,** as the environment enters `load`. The planner never sees a token:
   the plan of a query is the same bytes for every caller and names none. What the server keeps between requests is
   compiled models, which depend on no caller; it keeps no answer.
6. **Sessions.** In the first version none is kept: sign in, run, close, and the token is gone with the request. Then a
   session is kept in the pool there is, whose key is the database, who it opened as and its setup. "Who" is the
   SHA-256 of the token, so a session is lent only to a request that carries the very token the database accepted. It is
   closed after 10 idle minutes or 30 minutes, as any, and never outlives the token's own end; a token that does not
   say when it ends is not kept. The users share the compiled model, the plan and the server's limits. They never share
   a session, a token or an answer.
7. **A secret is in no model, plan, log or error.** The token lives in the request's memory and the driver's sign-in,
   for the request's time and no longer: the query log is written from what the planner sees, which is never the token;
   a pool's key holds its digest; an error carries the database's words, which the proof searches for it.
8. **`load`, `deploy`, `refresh`, `check` and `publish` are not delegated.** They are commands an operator runs as
   themselves, as the phase's page ruled for `load`.

**Each database:** what its administrator sets up once, what the server sends, and what was measured by hand on
2026-12-24 from this session (medians; with each database's Python driver, not lite's own).

- **Postgres.** It must take the single sign-on's token as the password, as Azure's and Google's managed Postgres do
  (their documents). The server sends the token, and as the user the name it reads in it (`--caller-name` says which
  claim). To sign in, read a view and close took 8.4 ms on this machine, and the read alone 0.10 ms on an open session;
  the pool's page measured 56 ms at a 10 ms round trip, 81 ms with TLS. Postgres 18 has an OAuth sign-in of its own,
  which the driver lite pins (42.7.13) does not hold: it waits for the driver. A Postgres that knows only its own
  passwords cannot be delegated to.
- **Snowflake.** An External OAuth integration names the single sign-on and which claim is the user's login. The server
  sends the token. A key's sign-in took 195 ms, and a statement on an open session 103 ms. A token's sign-in was not
  tried: the test account has no integration.
- **BigQuery.** A workforce pool names the single sign-on. There is no session: each statement carries a token of
  Google's, which the server gets for the caller's in one call that needs no secret (not tried). A statement took
  293 ms and ran as its token's account; BigQuery refused a bad token with `401`. For such a user `SESSION_USER()` is
  Google's own long name for them, not an email (its documents), so a filter there compares with that.
- **Databricks.** Token federation names the single sign-on, and the server gets Databricks' token for the caller's in
  one call that needs no secret (its documents). Nothing was measured: there is no test account yet.
- **DuckDB** has no users: `current_user` is the word `duckdb` for everyone. **Deephaven:** lite refuses
  `currentUserId()` there by name today.

## The choices, each with its downside

1. **Who checks the token: the database alone** (recommended). Downside: a bad token costs a refused sign-in, not a
   cheap refusal at the server; routes that reach no database (compile, plan, saved queries) stay as open as they are,
   and their user stays `anonymous`. *Or lite checks it first,* against the single sign-on's keys: every route is
   guarded and a name is known. Downside: lite becomes a judge of who somebody is, with an address, keys and an
   audience to configure and to get wrong, and either a new jar in the server or a signature check of lite's own.
2. **Become the user by signing in with their token** (recommended), never by a shared account that switches to them.
   Measured above: `SET ROLE` gives the wrong rows, and the switch that is right needs the server to hold a
   superuser's password. Downside: each database is set up once to accept the tokens, and a sign-in costs 8 ms on
   Postgres where the switch cost 0.2 ms.
3. **The door says who signs in, not the model** (recommended): one connection serves the operator's `load` and the
   callers' reads. Downside: a new difference from legend-engine, whose server follows the model's `auth:`, with its
   register row; a model cannot ask the server for a shared account. *Or the model says,* and lite gives upstream's
   `auth: OAuth` the meaning it lacks there: then a deployment needs a second connection to the same database for its
   readers, since `load` signs in with the first.
4. **Keep no session at first, then keep one a token** (recommended). Downside: until then every request pays the
   sign-in above. On Postgres a kept session is a process of the database for each user of the last ten minutes, so
   keeping comes with a limit on how many, and a measurement.
5. **On a database with no users nothing changes** (recommended): DuckDB goes on answering `duckdb`, as legend-engine's
   does, and Deephaven goes on refusing. Downside: on DuckDB a row-level filter keeps nobody's rows and does not say
   why. *Or DuckDB refuses `currentUserId()` by name:* honest, but tests' answers move (lite's own and legend-engine's
   expect one there), and it is a new difference from legend-engine.
6. **TLS is the company's front, not lite's** (recommended): lite's server stays plain HTTP behind it, as today.
   Downside: lite cannot tell that the hop to it was private; whoever runs it must see to that. *Or the server serves
   TLS itself:* new settings and certificates in lite.

## What it will not do

- **Sign in as a shared account,** or switch a shared session to a user. **Decide who may read what:** the database's
  own grants and views do.
- **Check, make or renew a token, or show a sign-in page.** A page or a script brings its token.
- **Delegate with a Kerberos ticket.** It fits the same door (the browser's `Negotiate`, a delegated ticket handed to
  Postgres), and needs a key for the server and a domain to test against: a phase of its own if the user's sign-on is
  Kerberos.
- **Legend-engine's own route** (`pure/v1/execution/execute`), which goes on refusing such a connection by name.
- **Change a plan, its format, its SQL or any test's answer.**

## The phases, each one the user can stop after

1. **Postgres, nothing kept.** The header (which an allowed page may then send), the list of databases, the sign-in,
   the refusals, and the browser client's `LiteServer` taking a token from its page. Refused by name: every other
   database's sign-in, a token with no name in it, a host not listed.
2. **Kept sessions,** with their limit and their measurement.
3. **Snowflake.** It needs, once, from an administrator of the test account: one integration and a second user.
4. **BigQuery and Databricks,** each with its own Lakehouse step: neither is opened by lite at all today.

## The proof

- **With every pull request, on Postgres 16 with two users,** each user's token her password there, as on a managed
  Postgres:
  - one request, sent with alice's token and with bob's: each gets her own rows, through `currentUserId()` in the query
    and through a row policy of the database's own; the two plans are the same bytes and name neither;
  - no token, a wrong token, a token with no name, a database not listed: each refused by name with `401`, and for the
    first and the last nothing reached the database;
  - after each request no session is left in the database; once sessions are kept, bob is never lent alice's, and a
    session is closed at its token's end;
  - the token is in no plan, no line of the query log and no error.
- **What a cloud test account with one user can show:** on BigQuery, that a statement runs as its token's account and
  that BigQuery refuses a bad token (both seen today). On Snowflake as it is, nothing of a token's sign-in: the test
  role has no right to make an integration (looked, 2026-12-24). With one integration, which Snowflake lets name a test
  key of our own in place of a single sign-on, the nightly signs the test user in with a token; with a second user it
  shows two. **What it cannot show:** a real single sign-on, on any of them.

## For the user to say, and what is assumed until they do

1. **Your single sign-on:** assumed to give each user a signed token (OpenID Connect: Entra, Okta and the like). If it
   is Kerberos, phase 1 is the Kerberos one instead.
2. **Which database first:** assumed Postgres, because two users can be tested here on every pull request, then
   Snowflake.
3. **Your Postgres:** assumed one that takes the sign-on's token as a password (a managed one, or yours with a
   checker). If it knows only its own passwords, it cannot be delegated to this way.
4. **Lite's server sits behind your TLS front:** assumed yes.
5. **The Snowflake test account** may be given one integration and a second user by its administrator: assumed no until
   said, and phase 3 waits for it.
6. **Where a page gets its token:** assumed from whatever hosts the page, which hands it over; lite builds no sign-in.

## Tier and landing

Tier 2 (the server and exec). This page lands on the user's word. Then one pull request a phase, in order, each naming
this page; phase 3 needs `run-cloud`. With phase 1: a new register row (lite's server signs in as the caller, never as
the model's `auth:` says), and the phase's page amended where it says the server refuses. No plan's format changes, so
`PlanJson.VERSION` stays.
