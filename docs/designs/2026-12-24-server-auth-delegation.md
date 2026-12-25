# Lite's server runs each request in the database as the caller (2026-12-24)

**Signed off:** Not yet signed off.

The page the phase's page asks for before its step 5 (`docs/designs/2026-12-22-lakehouse-end-to-end.md`). Its direction
is the user's, on the two drafts before it. 2026-12-24: "what's the dumbest most simple we can do since this won't be
the real enterprise version - but with some interface/abstraction to plug in real". 2026-12-25: "is there a better
simple way like fake oauth or something?  Legend does kerberos delegation in real deploy". No code before it is signed.

## The problem

The user, 2026-12-24: "I mean we need currentUserId in views and udtfs that how we do row level permissions no!", and
"Server needs to do auth delegation as the original user".

`currentUserId()` is the database's own answer wherever lite writes it, so a row-level filter is right only when the
session runs as the caller. A script that sends its SQL on the user's own connection already does. Lite's server (read
at `24c6141c`) reads one header, `Origin`, knows one user, `anonymous`, and refuses a connection that needs a sign-in.

## The rulings it rests on

- **The user's words above,** and the phase's page: "Signing lite's server in to a database is a design of its own",
  until which the server "goes on refusing a connection with a password".
- **A session is made by exec alone, and exec takes no callbacks** (the user, 2026-11-09: "why do we have any
  callbacks?"). So the plug says who is calling; it opens nothing.
- **G4 and G11:** a plan is SQL and data and names no user. **Invariant 4:** a request that cannot run as its caller
  is refused, never run as someone else. **Loading is a command:** "Whoever runs it is the caller."
- **The one-seam goal.** By that ruling's words the plug is a hook, one more at the door's input, and such a list
  grows only on the user's word: their sentence above, asked again below. No pin of its guard moves, since the guard
  counts a type the edge or a test implements and lite's tests use the shipped one.

## The approach

**Who is calling comes as a signed token, never as a database password.** A request carries a short-lived token that
names its caller, signed by an issuer whose public key the server is started with. For tests and demos a small command
of lite's signs one with the tester's own key; a real deployment gives the server the company's sign-on's key instead.

**One plug, at the server's door.** One interface with one question: for this request and this database, who is
calling? It answers the caller, a name and the token that proves it, or refuses the request. The door asks it once the
request's plan names its database and before anything is opened, only for a database the server was started with: a
request to DuckDB never reaches it. The one lite ships checks the token's signature, its end and whom it was made for,
with the JDK alone. Another kind of sign-in is another one, in its owner's jar, named as `--engine` names a module.

```
java -jar server_deploy.jar token --key dev.pem --name alice         # tests and demos: a token good for an hour
java -jar server_deploy.jar --callers token --callers-key dev.pub \
     --as-caller-on db.example.com:5432/trades --account-from LAKE_USER,LAKE_PASSWORD
curl -H "Authorization: Bearer $ALICE" https://lite.example.com/api/lite/v1/query/run -d @positions.json
```

1. **Postgres: the server signs in with an account of the Lakehouse's, and takes the caller's role in the sign-in.**
   The caller's name goes in the sign-in itself, as one value: no statement is sent that the plan does not carry, and
   the database refuses the sign-in where the account was not granted that role. A caller named `none`, or as the
   account itself, is refused before anything is opened: the database would run either as the account.
2. **The connection is the server's, not the model's.** The database's address and the account are given when the
   server starts (`--as-caller-on`, and `--account-from`: the two variables of its own environment that hold the
   account's user and password). A request's model only names that database: its host, port and name must be exactly
   the started ones. Nothing a model writes reaches the driver or says which secret is read. A model travels in the
   request, and one that could would take another's role, move the sign-in to another host, or read the server's
   secrets back in an error.
3. **What that asks of the database.** The account can take any role it was granted. So where lite signs in this way,
   only the Lakehouse's own identity creates views and functions: a person who could create one could read another's
   rows through lite. The user, 2026-12-25: "Obviously some lakehouse service identity is going to create the views,
   users are not going to be able to create stuff". Lite does not check it; this page and the flag's help say it.
4. **Snowflake: the caller's own token is handed on.** One integration, made once by an account administrator, makes
   Snowflake trust the same issuer's key, and the session is then the caller's (its documents; not tried). The server
   signs nothing: one that signed would hold a key that can be anyone. Each caller is a user of Snowflake's. The test
   account's role can make neither (read 2026-12-25), so through the server Snowflake is refused by name until an
   administrator has.
5. **Nothing is kept; no caller, no run.** Sign in, run, close. No token, or one that is forged, ended or made for
   another service: `401` by name, before anything is opened. The token and the account's password are in no model,
   plan, log or error, and the plan of a query is the same bytes for every caller.
6. **Nothing a request sends changes the role.** Lite writes no statement that does, and its doors refuse a request's
   own SQL by name, as today. What a view or a function of the database's does is item 3's.
7. **To a started database the server goes on the same machine, or over TLS that checks its certificate.** A page the
   server already answers may send the header. The server stays plain HTTP behind the company's TLS.
8. **`load`, `deploy`, `refresh`, `check` and `publish` are not delegated:** an operator runs them as themselves.

| Tried by hand on Postgres 16, 2026-12-25 | What it answered |
|---|---|
| The account signs in with alice's role in the sign-in, by lite's pinned driver | `current_user` is alice |
| A view, a function with step 3's text and a row policy, read in that session | each gave alice's rows |
| The same sign-in, for a role the account was not granted | refused: "permission denied to set role" |
| Sign in, read, close | 5.6 ms; alice signing in as herself, 5.7 ms |
| A name written to carry a setting of its own, by lite's pinned driver | read as one name: no such role |
| A caller named `none`, or as the account | ran as the account: item 1 refuses both |
| A database name written `postgres?options=...`, pasted into the address as today | took bob's role: item 2 |
| A view alice made that takes bob's role, read as alice | bob's rows: item 3's reason. As herself: refused |

## A caller that does not come through lite's server

The user, 2026-12-25: "Postgres that is great if calling from server but what if calling from wasm or python direct?
Is there a separate design that can work for that too?" None is needed. A query, a view and a function each ask the
database who the session acts as, with one meaning, merged since (#562, #608). The ways differ only in who opens the
session:

1. **Through lite's server:** the Lakehouse's account opens it and takes the caller's role. This page. Its cost is the
   secret the server holds, and item 3.
2. **Python or Java, straight to the database:** the caller opens it with a sign-in of their own, and nothing more is
   needed. Tried: signed in as alice on Postgres 16, a view's and a function's text answer alice; on Snowflake's test
   account a secure view and a secure function are told the user who signed in. Lite's part is the plan. Its compiler
   writes that database's SQL, and the caller sends it on a connection of their own. In Python that is read from the
   code, not run: the package's tests plan only for DuckDB, and it runs only on its own DuckDB and lite's warehouse.
   The cost: each caller needs a sign-in to the database and a way to reach it, and lite runs nothing for them.
3. **The compiler in a browser page:** a browser gives a page no connection of a database's own kind. To Postgres a
   page goes through lite's server, with the token. To Snowflake it can go straight, over Snowflake's HTTPS API, with
   a sign-in of the caller's own: an OAuth token, a key-pair token or a programmatic access token (its documents).
   Tried 2026-12-25 with a page's `Origin` header, not from a page: the API allows any origin, and a statement sent
   with a key-pair token ran as that token's user (658 ms, one run). No page of lite's sends one yet. The cost: the
   caller's token is in the page. A page's own DuckDB has one user, so nobody to tell apart. Outside a browser the
   compiler is in way 2.

## Snowflake with the rights the test account has

The user, 2026-12-25: "For snowflake is there anything that can be done with the permissions we have?" One thing can,
tried by hand that day. The test account's role holds no right on the account itself: it can make no integration, user
or role and change no user. So item 4 cannot be made there, and the account has one user to sign in as.

**The stand-in: the Lakehouse's account signs in and names the caller in a session variable.** Lite's pinned driver
sets it in the sign-in itself, with no statement sent. `currentUserId()` is written to answer that name where the
session is the account's, and the session's own user anywhere else, as it does today.

| Tried on the test account, in schemas of the trial's own, dropped after | What it answered |
|---|---|
| A secure view and a secure function with that text, the account naming ALICE, then BOB | ALICE's row, then BOB's |
| The same, the account naming nobody | the account's own row, as today |
| A session the text does not take for the account's, naming ALICE itself | its own row: the name is not believed |
| Sign in naming the caller by lite's pinned driver, read the view, close | 347 ms; naming nobody, 404 ms |

The third row was tried by writing another account's name into the text: with one user there is no second to sign in
as. The times are medians of six runs, taken with an earlier wording of the text.

- **Snowflake then checks nothing about the caller.** It takes the server's word. Every caller reads with the
  account's rights, and Snowflake's own grants and policies see the account; only a text that asks `currentUserId()`
  tells callers apart. On Postgres, and with item 4's token, the database checks the caller itself.
- **The text holds a name,** the account's, and is 112 characters and that name longer wherever lite writes it. The
  views' page says its text "never holds a name", and it raised two of Snowflake's size pins for today's text: both
  would rise again. Each moves only on the user's word.
- **The planner must know the account.** A Snowflake connection's `auth:` names its user already; the server would
  refuse a model that names another than the one it was started with.
- **It is behind the same plug.** The door asks who is calling either way, and only Snowflake's sign-in differs: the
  account's key and the caller's name, or the caller's own token. The stand-in's text answers the token's session
  rightly too, so in lite the real one replaces it by how the server is started and nothing else.

**Recommended: not built.** It is the one way where the database takes lite's word for who is asking, and it changes
the text the user chose for Snowflake on 2026-12-24 (legend-engine's) and raises its two size pins again. A caller who
signs in to Snowflake themselves gets their own rows today (way 2 above, and way 3 by the same sign-in), the database
checking them. Through lite's server Snowflake waits for an administrator.

## What plugs in later, and is not built

- **Kerberos delegation,** legend-engine's way and the user's real deployment. Tried by hand with the JDK alone: 12 ms
  on Postgres. The caller needs a ticket the server may forward, and the server a key of its own in the domain. A
  browser sends and forwards one only to sites its company's policies name; code in a browser tab cannot do it itself.
- **Postgres 18's own OAuth,** which the pinned driver does not hold. **Sessions kept between requests:** the pool's
  key already holds who. **BigQuery:** refused by name.

## What it will not do

- **Hold a key that signs tokens, show a sign-in page, serve TLS, or decide who may read what:** the database's own
  grants and views decide that. **Check item 3's requirement.**
- **Say what a deployed view or function writes** for `currentUserId()`: the views' page does, merged since (#562,
  #608). On Postgres it is `COALESCE(NULLIF(current_setting('role'), 'none'), session_user)`, which answers the role
  the account took, where `session_user` alone is the account. Lite's own SQL writes `current_user`, right as it is.
- **Legend-engine's own route,** which goes on refusing such a connection by name. **Any change to a plan.**

## The proof

With every pull request, on Postgres 16 with two users, their tokens signed by the test's own key:

- one request, sent as alice and as bob: each gets her own rows, through `currentUserId()` in the query, through a row
  policy of the database's own, and through a view; the two plans are the same bytes;
- no token, a forged one, an ended one, one made for another service, a database not started with: each `401` by
  name, and nothing reached the database; a caller whose role the account was not granted: refused by the database;
- a caller named `none` or as the account; a model whose database name carries a driver's setting, or whose `auth:`
  names another variable; a request's own SQL: each refused by name, and none changed who the session ran as;
- a request to DuckDB with no header runs as today; a page the server answers may send the header;
- after each request no session is left; the token and the account's password are in no plan, log line or error.

## For the user to say, and what is assumed until they do

1. **Postgres: one account of the Lakehouse's, taking the caller's role,** with item 3's requirement (yours).
2. **The caller is a signed token.** Lite ships the command that signs one for tests and demos, and holds no such key.
3. **Snowflake through the server:** may an account administrator make the integration on the test account, and two
   users for the proof? Until then it is refused by name.
4. **The server now holds a secret,** the account's password in its environment, and sits behind your TLS. Which
   database and which account are said when it starts, never by a request's model.
5. **The plug is a new hook at the server's door,** by the one-seam goal's words: that list grows only on your word.
6. **A register row:** legend-engine's server signs in as the model's `auth:` says. Lite's signs in with the account
   it was started with and takes the caller's role, and on Snowflake hands on the caller's token.
7. **The Snowflake stand-in is not built,** as recommended above. A yes moves Snowflake's text, its two size pins
   and one sentence of the views' page, each on your word.

## Tier and landing

Tier 2 (the server and exec). It lands on the user's word, then one pull request naming it, with the register row,
and the phase's page and the views' page amended where they say the server refuses or is lite's own user. No plan
changes.
