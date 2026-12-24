# Lite's server runs each request in the database as the caller (2026-12-24)

**Signed off:** Not yet signed off.

The page the phase's page asks for before its step 5 (`docs/designs/2026-12-22-lakehouse-end-to-end.md`), cut down to
the user's answer to its first draft, 2026-12-24: "what's the dumbest most simple we can do since this won't be the
real enterprise version - but with some interface/abstraction to plug in real". No code before it is signed.

## The problem

The user, 2026-12-24: "I mean we need currentUserId in views and udtfs that how we do row level permissions no!", and
"Server needs to do auth delegation as the original user".

`currentUserId()` is the database's own answer wherever lite writes it, so a row-level filter is right only when the
session runs as the caller. A script that sends its SQL on the user's own connection already does. Lite's server (read
at `12cc8b50`) reads one header, `Origin`, knows one user, `anonymous`, and refuses a connection that needs a sign-in.

## The rulings it rests on

- **The user's words above,** and the phase's page: "Signing lite's server in to a database is a design of its own",
  until which the server "goes on refusing a connection with a password". It still has none: it uses the caller's.
- **A session is made by exec alone, and exec takes no callbacks** (the user, 2026-11-09: "why do we have any
  callbacks?"). So the plug says who to sign in as; it opens nothing.
- **G4 and G11:** a plan is SQL and data and names no user. **Invariant 4:** a request that cannot run as its caller
  is refused, never run as someone else. **Loading is a command:** "Whoever runs it is the caller."
- **The one-seam goal.** By that ruling's words the plug is a hook, one more at the door's input, and such a list
  grows only on the user's word: their sentence above, asked again below. No pin of its guard moves, since the guard
  counts a type the edge or a test implements and lite's tests use the shipped one.

## The approach

**One plug, at the server's door.** One interface with one question: for this request and this database, who does
the database sign in as? It answers a user and a secret, or refuses the request. The door asks it once the request's
plan names its database and before anything is opened, with the request's headers and the database's kind and address,
and only for a database the server was started with: a request to DuckDB never reaches it. Exec then signs in with the
answer at the one place it opens a server database for a request, runs it and closes the session. A real sign-in is
another implementation, in its owner's jar, named when the server starts, as `--engine` names legend-engine's routes.

**The one implementation lite ships** reads the caller's own database user and password from the request. Alice gets
the rows the database gives alice; bob, with his own password, the rows it gives bob:

```
java -jar server_deploy.jar --callers basic --as-caller-on db.example.com
curl -u alice https://lite.example.com/api/lite/v1/query/run -H "Content-Type: application/json" -d @positions.json
```

1. **Nothing is kept.** Sign in, run, close. The password is gone with the request, and is in no model, plan, log or
   error. The plan of a query is the same bytes for every caller.
2. **A password goes only to a database named when the server started** (`--as-caller-on`), on the same machine or
   over TLS that checks its certificate: a model travels in the request, names its own host, and could send it anywhere.
3. **No caller, no run.** A request for such a database that brings no user and password is answered `401` by name;
   a password the database refuses, `401` in the database's words. A server started without the plug is as today.
4. **A page's own code sends the password; no browser does by itself.** A server started with the plug lets the pages
   it already answers send the header. Its `401` leaves out the `WWW-Authenticate` the HTTP standard asks for, on
   purpose: with it a browser would keep a password and send it itself. The server stays plain HTTP behind TLS.
5. **The door says who signs in, not the model.** A connection's `auth:` is for its operator's commands. `load`,
   `deploy`, `refresh`, `check` and `publish` are not delegated: an operator runs them as themselves.

| Database | What the caller sends | Measured by hand, 2026-12-24 |
|---|---|---|
| Postgres | their user and password | sign in, read, close: 8.2 to 8.4 ms here; the read alone 0.10 ms |
| Snowflake | their login name and an access token of their own | not tried; a key's sign-in: 195 ms |
| Databricks | the word `token` and their own access token (its documents) | nothing: lite does not open it yet |
| BigQuery | it has no user and password: refused by name | a statement run with a token: 293 ms |
| DuckDB, Deephaven | no users: as today (`duckdb` for everyone; refused by name) | |

On Snowflake a password alone stops signing a person in, account by account, from August 2026; an access token of the
user's own goes in its place (its documents). Trying and proving that needs one made on the test user, by its owner.

## What plugs in later, and is not built

- **Fits the plug as it is:** a sign-on token the database takes as the password (Azure's and Google's managed
  Postgres); one turned into that database's user and secret by a vault or an exchange.
- **Needs one more kind of answer in the core:** a token the driver takes as a token (Snowflake's OAuth, not tried); a
  delegated Kerberos ticket, legend-engine's own way (tried by hand with the JDK alone: 12 ms on Postgres).
- **Needs a page of its own:** a shared account that takes the caller's role, on Postgres (0.35 ms). Exec would send a
  statement no plan carries, and the account can take any user's role, so that page must prove no request changes it.
- **Exec's own later work:** sessions kept between requests; the pool's key already holds who.

## What it will not do

- **Check a sign-on token, hold a password of its own, serve TLS, show a sign-in page, or decide who may read what:**
  the database's own grants and views decide that.
- **Say what a deployed view or function writes** for `currentUserId()`: that is step 3's (#562), which refuses one by
  name today and is to write `COALESCE(NULLIF(current_setting('role'), 'none'), session_user)` on Postgres. In a
  session signed in as alice that answered alice, in a view and in a function with its owner's rights (tried here).
- **Legend-engine's own route,** which goes on refusing such a connection by name. **Any change to a plan.**

## The proof

With every pull request, on Postgres 16 with two users, each with a password of her own:

- one request, sent as alice and as bob: each gets her own rows, through `currentUserId()` in the query, through a row
  policy of the database's own, and through a view that keeps `session_user`'s rows; the two plans are the same bytes;
- no user and password, a wrong password, a database not listed: each `401` by name, and for the first and the last
  nothing reached the database; a request to DuckDB with no header runs as today;
- a page the server answers may send the header (the browser's question before the request is answered yes);
- after each request no session is left in the database; the password is in no plan, log line or error.

## For the user to say, and what is assumed until they do

1. **The shipped implementation is the caller's own user and password** (assumed). The other simple one, a trusted
   header and a shared account that takes the caller's role, is the bigger build and is in the list above.
2. **Lite's server sits behind your TLS front** (assumed): the password crosses that hop.
3. **The plug is a new hook at the server's door,** by the one-seam goal's words (assumed yes, from your sentence):
   that list grows only on your word.
4. **A new difference from legend-engine, with its register row** (assumed yes): its server signs in as the model's
   `auth:` says, lite's as the caller.
5. **A deployed view or function refuses `currentUserId()`** until step 3 writes it (#562): not this page's work.

## Tier and landing

Tier 2 (the server and exec). It lands on the user's word, then one pull request naming it, with the register row and
the phase's page amended where it says the server refuses. No plan changes.
