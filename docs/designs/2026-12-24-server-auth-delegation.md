# Lite's server runs each request in the database as the caller (2026-12-24)

**Signed off:** Not yet signed off.

This is the page the phase's own page asks for before its step 5, "signing lite's server in to a database"
(`docs/designs/2026-12-22-lakehouse-end-to-end.md`). No product code is written before it is signed.

## The problem

The user, 2026-12-24: "I mean we need currentUserId in views and udtfs that how we do row level permissions no!", and
"We need views and functions to respond with the rows of the user that is querying - a lot of our code queries from
wasm and python build in on client side / Server needs to do auth delegation as the original user".

`currentUserId()` is the database's own answer wherever lite writes it: `current_user` on Postgres, `CURRENT_USER()` on
Snowflake, `SESSION_USER()` on BigQuery, `current_user()` on Databricks. So a row-level filter can be right only when
the database session runs as the caller. Who the database sees today (read at `12cc8b50`):

| Who sends the SQL | Who the database sees |
|---|---|
| A page or a script that plans in the browser or in Python and sends the SQL on the user's own connection | the user |
| The `load` and `deploy` commands | whoever runs them, with the secrets of their own environment |
| Lite's server (`query/run`) | no user at all: see below |

Lite's server reads one header of a request, `Origin`, and knows one user, `anonymous`. It refuses by name every
connection whose `auth:` carries a credential, and does not open BigQuery or Databricks at all. So no request through
the server reaches a database that has users today, but for one that asks for no password, where every caller is the
same account.

**What "the session runs as the caller" can mean,** tried by hand on Postgres 16 (2026-12-24). The reader is alice. A
view, and a function with its owner's rights as step 3 deploys one, each keep the rows whose owner is the user, written
in each way Postgres has. Whose rows each answered:

| The session | View, `current_user` | Function, `current_user` | Function, `session_user` | Either, step 3's text |
|---|---|---|---|---|
| Signed in as alice | alice's | its owner's | alice's | alice's |
| A shared account, then `SET ROLE alice` | alice's | its owner's | the shared account's | alice's |
| A superuser, then `SET SESSION AUTHORIZATION alice` | alice's | its owner's | alice's | alice's |

Step 3's text is `COALESCE(NULLIF(current_setting('role'), 'none'), session_user)`: the role a session took, or else
the user it signed in as. Step 3 found and measured it, and is to write it for `currentUserId()` on Postgres (its
pushed branch does not hold it yet); the column is this page's own run of it. (A sign-in with a Kerberos ticket
answered as a password's does in the first three columns; a view that asks `session_user` answers as the function
that does.) Two things follow.

- **A session signed in as alice is right for all that lite writes:** its own SQL, a view, and a function with step
  3's text.
- **So is a shared account that has taken alice's role.** It is wrong only for text that asks `session_user`, which
  there is the shared account. It can take only a role it was granted ("permission denied to set role" otherwise); one
  granted the roles with no rights of its own read nothing until it took one; and a role taken for one transaction was
  gone when that ended. `SET SESSION AUTHORIZATION` was refused to every account but a superuser.

**This page makes the session; what a deployed view or function writes for `currentUserId()` is step 3's.** Its pull
request (#562, read at `cb444ef2`) refuses it there by name, from before the user's words above, which ask for it.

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
(`UserNamePassword` on Postgres, `SnowflakePublic` on Snowflake).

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
  connection with a password". In the phases this page details it still never signs in with a password of its own; it
  signs in as the caller.

## The approach

An access point keeps each reader's own rows: `...->filter(p | $p.owner == currentUserId())`. Alice's page, or her
script, sends the request of today with one header more, which says who she is. Bob's says who he is:

```
curl https://lite.example.com/api/lite/v1/query/run \
     -H "Authorization: Bearer $ALICE_TOKEN" -H "Content-Type: application/json" \
     -d @positions.json       # as today: the model, the query #P{trades::Desk.positions}#, the runtime, the format
```

Alice gets the rows the database gives alice, Bob the rows it gives bob. Without the header the answer is `401`:
"connection 'trades::Postgres' is signed in to as the caller, and this request does not say who that is". The server is
started with the databases it may sign callers in to:

```
java -jar server_deploy.jar --as-caller-on db.example.com --caller-name preferred_username
```

1. **One door, two ways to say who is calling,** each the company's own: a token of its single sign-on
   (`Authorization: Bearer`), which a page's own code puts in the request, or a Kerberos ticket
   (`Authorization: Negotiate`), which a browser sends by itself. Lite makes no sign-in page, no token and no list of
   users.
2. **The database decides who the caller is.** A token is handed to the database as the sign-in; lite does not check
   it. A ticket is first accepted by the server, with a key of its own in the company's Kerberos: that is how it
   receives the ticket the caller delegated to it, which then signs in to the database. The database refuses a token or
   a ticket that is forged or expired, and the caller is answered `401` in its words. In every phase but the last,
   the server holds no password for any database, so it can never read more than its caller can.
3. **A token or a ticket goes only to a database named when the server started** (`--as-caller-on`), and a token only
   on the same machine or over TLS that checks the database's certificate and name. A model travels in the request,
   and it names its database: without the list, a model could send its reader's token to a host of its author's
   choosing. A database not on the list is refused by name before anything is sent.
4. **A server that signs callers in answers only the pages it was started with** (`LEGEND_LITE_ALLOWED_ORIGINS`, as
   today). Today it also answers, without being told, any page whose address is `localhost`, which to a browser is a
   page of the caller's own machine. Once it signs callers in it answers no page it was not told of, and lets those
   it was send the header and read the answer. One rule for both ways in: a browser sends a ticket by itself, so this
   list is all that keeps another site's page, or a `localhost` page, from using one. A request that comes from no
   page is a script's, with its own token or ticket.
5. **At the server every sign-in is the caller's.** A connection's `auth:` in the model says how its operator's
   commands sign in (`load`, `deploy`), from the operator's environment. The server never reads those secrets. A
   connection that needs no sign-in (DuckDB, a database in memory) is opened as today.
6. **The user enters at the door, beside the plan,** as the environment enters `load`. The planner never sees a token
   or a name: the plan of a query is the same bytes for every caller. What the server keeps between requests is
   compiled models, which depend on no caller; it keeps no answer.
7. **Sessions.** In the first version none is kept: sign in, run, close, and the token or ticket is gone with the
   request. Then a session is kept in the pool there is, whose key is the database, who it opened as and its setup.
   "Who" is what the caller proved: the token itself (its SHA-256), or the name of an accepted ticket. A session is
   closed after 10 idle minutes or 30 minutes, as any, and never outlives its token or ticket; a token that does not say
   when it ends is not kept. The users share the compiled model, the plan and the server's limits. They never share a
   session, a token, a ticket or an answer.
8. **A secret is in no model, plan, log or error.** A token or a ticket lives in the request's memory and the driver's
   sign-in, for the request's time and no longer: the query log is written from what the planner sees, which is never
   either; a pool's key holds a digest or a name; an error carries the database's words, which the proof searches.
9. **`load`, `deploy`, `refresh`, `check` and `publish` are not delegated.** They are commands an operator runs as
   themselves, as the phase's page ruled for `load`.

The last phase, a shared account for a Postgres that knows only its own passwords, departs from items 2, 5 and 7: its
sign-in is the account's, and one pool serves every caller. Its own page has to square that with the ruling that
nothing pooled is lent from one identity to another.

**Each database:** what its administrator sets up once, what the server sends, and what was measured by hand on
2026-12-24 from this session (medians; the token rows with each database's Python driver, not lite's own).

- **Postgres, with a token.** It must take the single sign-on's token as the password, as Azure's and Google's managed
  Postgres do (their documents). The server sends the token, and as the user the name it reads in it (`--caller-name`
  says which claim). With a password standing for the token: to sign in, read a view and close took 8.4 ms on this
  machine, and the read alone 0.10 ms on an open session; the pool's page measured 56 ms at a 10 ms round trip, 81 ms
  with TLS. Postgres 18 has an OAuth sign-in of its own, which the driver lite pins (42.7.13) does not hold. A
  Postgres that knows only its own passwords cannot be signed in to with a token: the last phase reaches it another
  way.
- **Postgres, with a ticket.** Any Postgres built with Kerberos, told to trust the company's. The server needs a key of
  its own there and the right to be delegated to. Tried end to end, with the JDK's own Kerberos, the pinned driver and
  no new jar: a middle server accepted alice's ticket (1.4 ms) and signed in to Postgres 16 with the ticket she
  delegated, and the view and the function answered alice's rows, and bob's for bob (12 ms to sign in, read and close).
  A ticket not delegated signed nobody in. Not tried: delegation limited to named services.
- **Snowflake** takes a token and no ticket. An External OAuth integration names the single sign-on and which claim is
  the user's login. A key's sign-in took 195 ms, and a statement on an open session 103 ms. A token's sign-in was not
  tried: the test account has no integration.
- **BigQuery** takes a token and no ticket. A workforce pool names the single sign-on. There is no session: each
  statement carries a token of Google's, which the server gets for the caller's in one call that needs no secret (not
  tried). A statement took 293 ms and ran as its token's account; BigQuery refused a bad token with `401`. For such a
  user `SESSION_USER()` is Google's own long name for them, not an email (its documents).
- **Databricks** takes a token and no ticket. Token federation names the single sign-on, and the server gets
  Databricks' token for the caller's in one call that needs no secret (its documents). Nothing was measured: there is
  no test account yet.
- **DuckDB** has no users: `current_user` is the word `duckdb` for everyone. **Deephaven:** lite refuses
  `currentUserId()` there by name today.

## The choices, each with its downside

1. **Tokens first** (recommended, and assumed until the user says how their people sign in). A token reaches all four
   databases the Lakehouse lands on; a ticket reaches Postgres alone. Downside: the Postgres must be one that takes a
   token, and a page has to get the token and carry it. *Or Kerberos first:* a browser sends the ticket by itself, a
   Postgres of one's own takes it, and it is legend-engine's own way. Downside: Postgres only; the server needs a key
   and the right to be delegated to; because the browser sends it by itself, the server's list of pages is all that
   keeps another page from using it; its test needs a Kerberos server in the build (a test-only jar) and another
   Postgres than the tests' own, which is built without Kerberos.
2. **A token is checked by the database alone** (recommended). Downside: a bad token costs a refused sign-in, not a
   cheap refusal at the server; routes that reach no database (compile, plan, saved queries) stay as open as they are,
   and their user stays `anonymous`. *Or lite checks it first,* against the single sign-on's keys: every route is
   guarded and a name is known. Downside: lite becomes a judge of who somebody is, with an address, keys and an
   audience to configure and to get wrong, and either a new jar in the server or a signature check of lite's own. The
   last phase needs this branch.
3. **Become the user by signing in as them first** (recommended). The database checks who the caller is, the server
   holds no password, and it is the one way Snowflake, BigQuery and Databricks have. Downside: the database must take
   the token or the ticket, and a Postgres that knows only its own passwords takes no token; a sign-in costs 8 to
   12 ms on Postgres; each user holds sessions of their own. *Or a shared account that takes the caller's role,* on
   Postgres, which gives the same rows (above): it reaches any Postgres with a token, one pool serves everyone, and
   to take a role for one transaction, read and end it cost 0.35 ms. Downside: the database no longer checks who the
   caller is, so lite must (choice 2's other branch); the server holds that account's password, and the account is
   granted every user's role, so nothing in the database holds a session to the role it took: a statement that set
   another's would read another's rows, where a user signed in as themselves is refused that. Whatever in the database
   asks `session_user` sees the shared account. It is not refused for good: it is the last phase.
4. **The door says who signs in, not the model** (recommended): one connection serves the operator's `load` and the
   callers' reads. Downside: a new difference from legend-engine, whose server follows the model's `auth:` (only its
   `DelegatedKerberos` means the caller), with its register row; a model cannot ask the server for a shared account.
   *Or the model says:* then a deployment needs a second connection to the same database for its readers, since
   `load` signs in with the first.
5. **Keep no session at first, then keep one a caller** (recommended). Downside: until then every request pays the
   sign-in above. On Postgres a kept session is a process of the database for each user of the last ten minutes, so
   keeping comes with a limit on how many, and a measurement.
6. **On a database with no users nothing changes** (recommended): DuckDB goes on answering `duckdb`, as legend-engine's
   does, and Deephaven goes on refusing. Downside: on DuckDB a row-level filter keeps nobody's rows and does not say
   why. *Or DuckDB refuses `currentUserId()` by name:* honest, but tests' answers move (lite's own and legend-engine's
   expect one there), and it is a new difference from legend-engine.
7. **TLS is the company's front, not lite's** (recommended): lite's server stays plain HTTP behind it, as today.
   Downside: lite cannot tell that the hop to it was private; whoever runs it must see to that. *Or the server serves
   TLS itself:* new settings and certificates in lite.

## What it will not do

- **Run anyone's request as a shared account.** Where one is used at all, in the last phase, it has no rights of its
  own and takes the caller's role first. **Decide who may read what:** the database's own grants and views do. **Say
  what a deployed view or function writes** for `currentUserId()`: that is step 3's to say, and until its page does,
  `deploy` refuses one by name.
- **Check, make or renew a token, or show a sign-in page.** A page or a script brings its token.
- **Turn a ticket into a token.** A company on Kerberos alone reaches Postgres; for Snowflake, BigQuery and Databricks
  its people bring a token.
- **Legend-engine's own route** (`pure/v1/execution/execute`), which goes on refusing such a connection by name.
- **Change a plan, its format, its SQL or any test's answer.**

## The phases, each one the user can stop after

1. **Postgres, nothing kept,** with the way the user's people sign in: a token as assumed, or a ticket. The header
   and the rule for pages (item 4), the list of databases, the sign-in, the refusals, and for a token the browser
   client's `LiteServer` taking one from its page. Refused by name: every other database's sign-in, the other way in,
   a token with no name in it, a host not listed.
2. **Kept sessions,** with their limit and their measurement.
3. **Snowflake.** It needs, once, from an administrator of the test account: one integration and a second user.
4. **BigQuery and Databricks,** each with its own Lakehouse step: neither is opened by lite at all today.
5. **The other way in on Postgres,** if it is wanted.
6. **A shared account that takes the caller's role,** for a Postgres that knows only its own passwords, after a page
   of its own: it is the one phase in which lite judges who somebody is. It needs lite to check the token (choice 2's
   other branch), the account's password in the server's environment, as `load` reads one, and each user's role
   granted to the account with no rights of its own. The role is taken for one transaction, so a session given back
   to the pool is nobody's. Its page must show, with a test, that nothing a request can send changes the role it runs
   under.

## The proof

- **With every pull request, on Postgres 16 with two users:**
  - one request, sent as alice and as bob: each gets her own rows, through `currentUserId()` in the query and through a
    row policy of the database's own; the two plans are the same bytes and name neither;
  - a view of the test's own that keeps `session_user`'s rows, the word a taken role would not change, read through
    the server as a table of the model: each gets her own rows;
  - no header, a wrong token or ticket, a token with no name, a database not listed: each refused by name with `401`,
    and for the first and the last nothing reached the database;
  - a page the server was not started with, one of its own machine's address among them, is refused before its token
    or ticket is read;
  - after each request no session is left in the database; once sessions are kept, bob is never lent alice's, and a
    session is closed when its token or ticket ends;
  - the token is in no plan, no line of the query log and no error.
- **How the two users sign in there.** With tokens: each user's token is her password, as on a managed Postgres, and
  nothing new is needed. With tickets: a Kerberos server started by the test (a test-only jar, on the user's word),
  and a Postgres built with Kerberos. The one on this machine is; the tests' own is not (looked: its program holds no
  Kerberos code), so that test needs another build of Postgres as well.
- **What a cloud test account with one user can show:** on BigQuery, that a statement runs as its token's account and
  that BigQuery refuses a bad token (both seen today). On Snowflake as it is, nothing of a token's sign-in: the test
  role has no right to make an integration (looked, 2026-12-24). With one integration, which Snowflake lets name a test
  key of our own in place of a single sign-on, the nightly signs the test user in with a token; with a second user it
  shows two. **What it cannot show:** a real single sign-on, on any of them.

## For the user to say, and what is assumed until they do

1. **How your people sign in:** assumed a single sign-on that gives each a signed token (OpenID Connect: Entra, Okta
   and the like). If it is Kerberos, phase 1 is built with tickets.
2. **Which database first:** assumed Postgres, because two users can be tested here on every pull request, then
   Snowflake.
3. **Your Postgres:** assumed one that takes the sign-on's token as a password. If it knows only its own passwords, a
   ticket signs in to it today, and with a token the last phase is its way and moves up.
4. **Lite's server sits behind your TLS front:** assumed yes.
5. **The Snowflake test account** may be given one integration and a second user by its administrator: assumed no until
   said, and phase 3 waits for it.
6. **Where a page gets its token:** assumed from whatever hosts the page, which hands it over; lite builds no sign-in.
7. **A deployed view or function** refuses `currentUserId()` by name today (#562). Assumed from your words above: it
   is to answer its reader. That is step 3's to build, by an amendment of its own page; no phase of this page does it.

## Tier and landing

Tier 2 (the server and exec). This page lands on the user's word. Then one pull request a phase, in order, each naming
this page; phase 3 needs `run-cloud`. With phase 1: a new register row (lite's server signs in as the caller, never as
the model's `auth:` says), and the phase's page amended where it says the server refuses. No plan's format changes, so
`PlanJson.VERSION` stays.
