# Deploy makes every table, view and function; people and teams make none (2026-12-28)

**Signed off:** the user, 2026-12-28, for the accounts and for who makes what: "I really like the access design", asked
whether the page should say that deploy creates and owns everything, users create nothing lasting, queries and loads run
as the user, and a separate account handles access. And the same day, "Yes", asked "Are you OK with leaving the lock and
record tables as they are, and with deploy refusing any data product change except new logic or new columns at the end?"
And on 2026-12-29, "Yes", asked "Should a data product with columns that aren't fixed be a compile error once a deployment
includes it, with deploy refusing as a whole when the database can't run one?"

Asked for by the user, 2026-12-28: "I don't want to do fake security or fake sense of not being able to see the data as
platform. But it would be ideal to: 1/ have platform least privilege as possible 2/ not have users be able to create
stuff so platform is locked down. 2 is more important than 1".

## The problem

- **The first load of an ingest makes its tables.** So whoever loads first needs the right to create, or the platform has
  to load every ingest once itself, and so handles a team's data.
- **Deploy makes only views and functions,** and fails where an ingest has not been loaded yet.
- **A deploy can take readers' access away.** Where a view's columns change in a way Postgres does not take in place, lite
  drops the view and makes it again, and whoever could read it no longer can.
- **A deploy touches access once.** Postgres lets everybody call a new function, so lite's deploy takes that away itself.

## The rulings it rests on

- The user, 2026-12-25: "Obviously some lakehouse service identity is going to create the views, users are not going to be
  able to create stuff". Loads have asked for a table only where it is missing since then
  (`2026-12-25-load-and-refresh-from-anywhere.md`, "What a person is granted"). This page finishes that, and amends it.
- **Plan only plans** (G4): deploy's tables are statements of its plan, from the one place that makes them today.
- The user, 2026-12-28: "the invariant is that only the entitlements service cans do any entitlements no matter what".
- The user, the same day: "I think we might want data products to always only be backwards compatible".
- The user, the same day: "1 schema will be for one 'app'".
- **No modes:** one rule on every database, a DuckDB file and a page's own DuckDB too.

## The accounts

| Account | May | May not |
|---|---|---|
| **Deploy**, the platform's, used only in a deploy | make and own every table, view and function in the platform's schemas | anything outside them |
| **Lite's server**, the platform's, always on | run what a person asks, as that person | read anything as itself |
| **A team's loading account** | read and write its own ingests' tables, read what its views read | make, drop, empty or share anything lasting |
| **People** | read what they are given | write, or make anything |
| **The entitlements service** | give and take away access, and nobody else does | nothing stops it from giving itself what it can give |

**What this does not hide.** Deploy owns the tables, so it can read them. What limits it is when it is used: a login that
lives as long as the deploy and that no person holds, and an alert on any read by it. What can be said truthfully: "The
platform does not read your data in normal use. Its deploy account could, and we would see it." The login and the alert
are the company's to set up; lite can do neither. The entitlements service can read and write whatever it can give others
the right to read and write, on every database, so it is alerted on too.

## The approach

1. **Deploy makes the tables,** then the views and functions, in one command: each ingest's and each materialized view's
   tables, and the schema's record, locks and dates. One that is there with the same columns and key is left as it is; with
   others it is refused by name, as a load refuses it today. Deploy never drops a table. It names each table in its schemas
   that no deployed ingest has.
   - **A deployment that serves no data product** is a deploy of its tables alone.
   - **A data product that its database cannot run,** such as a full join on no equality on Postgres, refuses the whole
     deploy by name, before anything is changed, as today. Downside: an app's first load waits for its first deploy to
     succeed. Once its tables are there, a later deploy that is refused stops no load.
   - **BigQuery** gets its tables so, and nothing more is built for it: its data products are named in the answer as not
     deployed there. Databricks takes no load of lite's yet, since one there cannot be taken back whole, and so no deploy.
   - **A schema** is asked for only where it is missing. On Snowflake the entitlements service's account makes it (below).
2. **A load and a refresh make nothing lasting.** Where a table is missing they refuse and say what to do: "desk::Trades
   has no table TRADES yet: deploy desk::OnSnowflake first". Downside: trying lite on a DuckDB file takes a deploy before
   the first load.
3. **A data product only grows.** Deploying one again may change its logic and add columns after the last. A column taken
   away, renamed, moved or of another type is refused by name, on every database, before anything is changed, and so are
   other parameters of a function, or a view where a function was. A breaking change is a new data product, with access of
   its own. So no view or function that people read is ever dropped by a deploy. Downside: some changes that would break
   nobody are refused too, a wider decimal among them, since Postgres takes none of a view in place.
   - **What is wrong with the product itself is an error at compile,** once a deployment includes it: columns that only its
     rows can name, as of a pivot that does not list its values, since they could come, move or go on any day; two columns
     that are one name to a database; a function that answers no table. A query may have such a pivot still. Downside: its
     author lists the values, and adds each new one by hand.
   - These errors are lite's edition's, which holds every check (`docs/decisions/check-what-is-asked.md`). A model of another
     edition compiles as it does there, and its deploy is refused by name.
4. **No statement of lite's gives, takes or restores access.** Postgres lets everybody call a new function, which a deploy
   takes back itself today. An administrator sets it once instead, for deploy's account (`ALTER DEFAULT PRIVILEGES FOR ROLE
   ... REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC`), and a deploy that has a function to make is refused where that is not set,
   so none ever stands open. On Snowflake a view or a function replaced keeps what it was given (`COPY GRANTS`), and a
   deploy adds nothing.
5. **A Postgres function's columns** are those of an empty view beside it, since Postgres takes a new last column of a view
   in place and none of a function's own. A function that lite deployed before this has the other form, which Postgres does
   not turn into this one: a deploy refuses it by name, and it is dropped by hand once. None is known outside lite's tests.
6. **Lite prints the rights each account needs,** one list per ingest and data product, for the entitlements service to give.

**The lock and the record stay as they are.** Loads of two ingests do not wait for each other today: Postgres and a DuckDB
file lock the ingest's row, Snowflake has a lock table for each ingest, and a catalog of Iceberg tables both for each. A
team that may load one ingest can write another's record in the same schema; a schema is one app's, so its teams trust
each other.

## Where the database enforces it, and where it does not

| | People and teams make nothing | Deploy gives no access |
|---|---|---|
| **Snowflake** | enforced | enforced, in schemas "with managed access" that another account owns |
| **Postgres** | enforced | a rule that lite keeps: an owner can always give access. It is logged, not stopped |
| **Databricks** | not proven: the test workspace has one login | a rule, as on Postgres |
| **Polaris** | not until Polaris takes our change: to save several tables at once a team needs the right to make tables in its own area | enforced: a right of its own |
| **A DuckDB file** | nothing: a file has no accounts | nothing |

- **On Snowflake the entitlements service's account owns the schemas,** since only a schema's owner, or one who may give
  access in the whole account, gives it there. So it can also make things in them, and drop a whole schema with all that is
  in it, though not one view of deploy's by itself. It is used only to give and take access, and alerted on as deploy is.
- **Nobody can stop a person from copying what they may read** to a place of their own.
- **A person who loads from a page** needs the loading account's rights, and so can change those rows by hand. For
  production the team's own account loads, and no person has its login.
- **On Postgres an administrator sets up the entitlements service once,** since only the owner of a thing, or one whom the
  owner's defaults name, can give access to it: `ALTER DEFAULT PRIVILEGES FOR ROLE <deploy> GRANT ... TO <the service> WITH
  GRANT OPTION`. Making the service a member of deploy's role would work too, and would let it do all that deploy can: not
  that.

## What it amends

- `2026-12-23-access-points-as-views.md`: a deploy makes the tables, before any load (its point 2 and "What it will not
  do"); a function's parameters stay (point 4); lite takes back no right, and none is lost (point 7).
- `2026-12-26-any-query-as-a-view-or-a-product.md`: a pivot that does not list its values is no data product that a
  deployment may include, where that page has it "read through lite, not deployed".
- `2026-12-27-iceberg-tables.md` and `2026-12-25-load-and-refresh-from-anywhere.md`: a first load makes no table.

## What it will not do

- No publish procedure that makes views for a platform that cannot read. It protects against little, since lite writes every
  view and every load, and it says more than is true. It can be added for one data product that must be hidden.
- No sign-in, no accounts and no alerts of lite's own. No change of a table that is there to fit a changed model.

## What was tried, 2026-12-28

On the Snowflake test account, two roles, each with only the rights named:

| Tried | What it answered |
|---|---|
| A loading role with no right to create: a temporary table, stage, file format, view and function; the lock; an insert | all of them worked |
| The same role: a table, a transient table, a view, a function, a stage, a sequence, a task, a dynamic table, a schema | all nine refused |
| The same role: to empty, delete from, change, drop or share the table | all five refused |
| Deploy's role, in a managed schema it does not own: a table and a view; to share either | made; refused |
| A reader given the view alone | reads the view; the table is refused |
| Deploy replaces that view, with one more column | the reader still reads it |
| The schema's owner: to make a table there; to drop deploy's view; to drop the schema with deploy's table in it | made; refused; dropped |
| A right to give access in one schema only | "Unsupported feature" on this account |

Lite's own loads by an account that may make no table already pass on both: `whoeverMayMakeNoTableLandsInThoseThatStand`
(Snowflake) and `whoeverMayMakeNoTableLoadsIntoThoseThatStand` (Postgres).

And on Postgres 16, a view and a function that a reader may use, deployed again:

| Changed | What it answered |
|---|---|
| A view: its logic; a new last column | in place, and the reader still reads it |
| A view: a column in the middle, moved, renamed, taken away; a whole number made bigger, a decimal wider, a text longer | all refused |
| A function: its logic; a new last column | in place; refused |
| A function whose columns are an empty view's: a new last column | in place, and the reader may still call it |
| A new function, before and after the setting of point 4 | everybody may call it; nobody but its owner |
| A function of today's form (`RETURNS TABLE`), made again in point 5's | refused |
| The entitlements service, no member of deploy's role: to make the setting of point 4; to give a reader deploy's view | both refused |
| The same, named in deploy's defaults with the right to give: to give a reader the view and the function; to insert | given; refused, having been given only the right to read |
| Prices loaded while Trades holds its lock for 3 s, in one lock table | 32 ms; a second load of Trades waited |

## The proof

- On Postgres, Snowflake and DuckDB: deploy on an empty database, then each load and refresh by an account that may make
  nothing. Every existing loading case runs so, not a few new ones.
- A load before any deploy is refused by name, and leaves nothing.
- A deployment with no data product gets its tables, and loads. One with a product its database cannot run is refused whole,
  with nothing changed. One with a product of columns that are not fixed does not compile.
- No statement of a deploy's plan reads a row of an ingest's table.
- On every database: each change of point 3 that is refused, refused with nothing changed; each that is taken, taken with
  the reader's access as it was.
- No statement of any plan of lite's gives or takes access (a guard over every dialect's deploy).

## Tier and landing

Tier 2. Three pull requests, after DuckDB's loads into Iceberg tables: (1) points 1 and 2; (2) points 3 to 5, the errors at compile among them; (3) point 6.
The first two need `run-cloud`. The tests that load without a deploy change what they do first, not what they expect.
