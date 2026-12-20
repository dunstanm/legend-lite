# What exec keeps open, kept by Commons Pool in the server, behind a seam in exec (2026-12-20)

**Status:** proposed by the contributor, awaiting the owner's ruling. Not signed off. A spike on the scratch branch
`claude/commons-pool-spike` implements it, and its tests pass (below). Nothing here lands without the owner's word:
- it adds a sixth server jar (`tools/deps/CoreClosureTest`: "a design change: it is the user's word");
- in the shipped server, it takes server connections and the kept in-memory databases out of the one keeper that the
  serving path's step 6 and D35 put in exec ("one keeper in exec, no library").

## The problem

`exec.Keeper` holds hand-written pooling. Its third policy, a server database's pool
(`docs/designs/2026-12-13-server-database-pool.md`), is about 240 lines: counting places, an idle deque, waiting
borrowers, an alive check, a lifetime, and the keeper's sweep thread. Its second, the kept in-memory databases, is a
shared make, loans, a separate turn and the same sweep.

On 2026-12-20 a reading of the pool found these failures, each patched by hand in draft PR #410:
- **The sweep thread dies at its first unchecked failure.** One driver `close()` throwing a `RuntimeException` ends the
  thread, and `SWEEPING` is never reset. From then on nothing idle is closed for the life of the process: no pooled
  connection, no in-memory database, no file holder.
- **A place leaks on an unchecked close.** `closeQuietly(c); pool.lost();` has no `finally` in the sweep, in the
  give-back, or where a dead connection is replaced. Each such failure takes one of the key's 8 places for good.
- **A connection outlives its place.** An alive check that fails unchecked frees the place and leaves the connection
  open, outside the count.

Each is a bug class that a maintained pooling library has already closed:
- Commons Pool decrements its counts in a `finally` around `destroyObject`.
- Its evictor swallows a failed destroy and runs again.
- A validation that throws counts as invalid, and the object is destroyed.

Fixing these one at a time in exec means owning a pool implementation. The contributor proposes not to own one in the
server.

## The proposal

1. **A seam in exec that knows no JDBC: `com.legend.exec.ConnectionPool`.**
   - `borrow(Kind<T>, Key, Opener<T, X>, RunControl)` returns a `Lent<T>`, which offers `held()` and
     `giveBack(reusable)`.
   - A `Kind<T>` is what is kept: a name, a `Shape`, how a thing is asked whether it is alive (`Alive<T>`), and how it
     is closed (`Closer<T>`). It is a constant, declared by the code that opens the thing.
   - `Shape.DATABASE`: one a key, lent one request at a time (the borrow is the request's turn), never closed for its
     age. `Shape.CONNECTIONS`: up to the pool's limit a key, each serving at most the pool's lifetime.
   - A `Key` is a list of strings with value equality. A connection's is its URL, identity and opening statements
     (today's `PoolKey`). An in-memory database's is its keeping key (`PlanSessions.projectKey`).
   - The `Opener` is the borrowing session's, run on the borrowing thread. Exec sends no statement through the seam.
     The session still ends its transaction before it gives a connection back. Plan, planner and A3 are unchanged.
2. **The kinds today.**
   - `Sessions.SERVER_CONNECTIONS`: `Kind<java.sql.Connection>`, `CONNECTIONS`, alive by `isValid(1)`, closed by the
     driver. It is used for every connector whose `pooled()` is true (PostgreSQL).
   - `PlanSessions.SHARED` and `PlanSessions.PROJECTS`: `Kind<Sessions.Session>`, `DATABASE`, alive while the session's
     connection is open (`Sessions.closed`), closed by the session's close. These are a plan's own kept databases and a
     project's databases (the server's road, `PROJECT_DATABASES`).
   - `PlanSessions.NAMED` stays on the keeper. It lends one named database to many sessions at once, each joining with
     a connection of its own (`Sessions.joinKept`), with no turn. That is not an exclusive borrow.
3. **The core's own: `ConnectionPool.own()`.** This is what the library, local runs and the core's tests use.
   - A `CONNECTIONS` thing is opened for each borrow and closed when given back: what the core did before step 6.
   - A `DATABASE` is kept by the keeper's code, as it is on `main` (`Keeper.Databases`, one per kind, plus a turn per
     kept database). **The keeper's in-memory code is not deleted: it is the core's default.**
   - This follows the user's ruling of 2026-12-11: the core keeps its own code and reaches no pool jar; the server
     injects Commons Pool.
4. **The shipped server's: `com.legend.server.pool.CommonsConnectionPool`.**
   - It lives in `//core:commons_pool`, a server-only module beside `//core:jetty_transport`. It imports no `java.sql`.
   - It holds one Apache Commons Pool 2.13.1 `GenericKeyedObjectPool` per `Kind`, configured by the kind's shape.
   - The server's `Main` installs it before the first request (`CommonsConnectionPool.install`), as it hands the core
     Jetty's transport.
   - The core reaches no jar (`coreReachesNoJarAtAll` holds).
5. **The library pools places, not things.** The library makes an empty `Slot`, which costs nothing. The borrower opens
   the thing into it on its own thread, after the library's wait, inside its run.
   - Why: in 2.13.1, `reuseCapacity()` runs `create()` for whichever key has the most waiters, on the thread that freed
     a place, and swallows its failure. It runs after every `invalidateObject`, after a return while borrowers wait
     (`reuseCapacityOnReturn`), and after an eviction run (`reuseCapacityOnMaintenance`). If the factory's `makeObject`
     were the open, a give-back on key A would open key B's connection, or run B's loads, on A's thread, outside B's
     run, and a failed make would be swallowed with its waiter never woken.
   - With empty slots, `reuseCapacity()` opens nothing: it makes an empty slot that a waiter takes and opens into on its
     own thread. So both reuse flags are on. The one on eviction matters: the evictor can drop a slot that a borrower
     had just polled (its `allocate()` refused while the slot was under test), and that borrower then parks with no
     place coming; the reuse after the eviction run makes it one.
   - A thing given back not to be kept is closed on the giving thread, and its slot dropped (`invalidateObject`). So no
     empty slot waits idle ahead of live ones (the idle deque is LIFO).
   - A failed open's slot is dropped the same way. For an in-memory database, that means the request that waited makes
     it in its turn, as the keeper did.
   - A slot found dead or past its lifetime in `validateObject` is emptied, and the borrower opens a new thing into it.
6. **The direction for many databases.** A connector names a `Kind` for what it opens (alive, close) and an opener. A
   connector with a client of its own (MongoDB, an HTTP warehouse client) would declare a `Kind<ItsClient>` and keep the
   same pool mechanics.
   - A test proves it with a source of no JDBC at all (`CommonsConnectionPoolTest.Handle`): the pool reuses, checks,
     closes and evicts it by its kind alone.
   - `DatabaseConnector.pooled()` stays a boolean, and exec names the JDBC kind. A connector method returning
     `Kind<java.sql.Connection>` would put `java.sql` in `PostgresConnector`, which is not a chartered JDBC class
     (ArchUnit F1.3).

### The keeper's rules, as library settings

| The keeper (`main`) | `CommonsConnectionPool` |
|---|---|
| a server database: 8 connections a key, lent and idle together | `CONNECTIONS`: `maxTotalPerKey` 8, `maxIdlePerKey` 8, `minIdlePerKey` 0 |
| an in-memory database: one, lent one request at a time (`Sessions#lent`'s turn) | `DATABASE`: `maxTotalPerKey` 1, `maxIdlePerKey` 1; the borrow is the turn |
| no bound across keys for connections | `maxTotal` -1, so the library's `clearOldest` never runs |
| the most recently given back is lent first | `lifo` true |
| waiters served in the order they asked | `fairness` true (a fair lock on the key's idle deque) |
| a connection idle more than 500 ms: asked `isValid(1)` before it is lent; a dead one closed and replaced | `testOnBorrow`; `validateObject` skips the check within 500 ms of a give-back, empties a dead slot, and the borrower opens again |
| an in-memory database: a dead one (connection closed) made again | `validateObject` asks the kind every borrow; a dead one emptied and made again by the borrower |
| a connection past its 30-minute lifetime: closed when given back or found idle | checked in the give-back, in `validateObject` and in the eviction policy (`Expired`) |
| idle 10 minutes: closed by the sweep, every minute | the evictor: `minEvictableIdleDuration` 10 min, `timeBetweenEvictionRuns` 1 min, `numTestsPerEvictionRun` -1 |
| given back reusable: kept; else closed (a spoiled database: never lent again, closed with its last loan) | `returnObject`; else the thing closed and its slot dropped (`invalidateObject`) |
| busy after the door's wait (`RunControl.busy`) | `borrowObject(key, busy)`; the library's timeout becomes `com.legend.error.Busy`, in the keeper's words for each shape |
| a wait stopped with its run | see departure (c) |
| JMX | off (`jmxEnabled` false) |

## Departures for the owner to rule

- **(a) A sixth server jar.** `commons-pool2` 2.13.1, Apache-2.0, one jar with no required dependency. Its POM's cglib
  and asm are optional, for proxies lite does not use. Its sha256 was computed from the jar whose sha1 matched Maven
  Central's published one.
- **(b) In the shipped server, connections and the kept in-memory databases leave the one keeper.** The keeper keeps
  files and named in-memory databases there, and is the core's own pool everywhere else.
  - `Keeper.Limits.connections` and `lifetime` move to `CommonsConnectionPool.Settings`. The spike leaves them in place,
    unused.
- **(c) A stop ends a waiting borrow by an interrupt, confined to the library's wait.**
  - The library's wait ends only when a slot comes back, at its timeout, or by an interrupt. `exec.Wait` instead reads
    the run's control every 100 ms and keeps a thread's interrupt.
  - The borrow registers a watch on the run's control for the wait alone, so the run's stop (`cancelOpen`, under the
    control's lock) interrupts the waiting thread.
  - The watch is closed under that same lock before the flag is cleared, so no interrupt can reach the thread
    afterwards. That matters because an interrupt reaching a driver's NIO channel closes it.
  - Opens happen after the wait, outside the watch. Inside `borrowObject` the library still runs the kind's alive check
    and close on the borrowing thread, so the stop interrupts the thread only while it is not in one of those:
    - the factory marks the thread as in a driver around each (`Waiter`, under its lock);
    - a stop that arrives then only marks the borrow stopped;
    - an interrupt the stop made just before the thread entered is cleared on entry.
  - Once the stop has come, the borrow waits no more:
    - a stop that arrives during an alive check or close interrupts the thread as it leaves, so the library's next wait
      ends at once;
    - an idle thing is lent without its alive check;
    - the borrow then gives the slot back as it is and throws the run's `Stopped`, before any open.
  - A stop made before the borrow refuses it at once: `RunControl.watch` throws the run's `Stopped` on a stopped
    control, and on a timer-less control whose bound has passed.
  - The server's transport stops a run through `cancelOpen` (`Runs.stop`, the deadline timer's too), so a borrow sees
    each stop. Some server routes run under a control with no timer, whose bound (a connection's query timeout) only
    the run's thread reads from the clock (`ProductRun.onProjectDatabases` without a control, `ProgramRunner.run`). For
    those, the library's one wait is bounded by the time left to the bound (`RunControl.untilBound`, a new accessor in
    `//base`), and a timeout that finds the bound passed throws the run's `Stopped` for its deadline, not `Busy`. A
    stop by `mark` alone, with no `cancelOpen`, would still not end the wait; nothing in `main` does that.
  - While a borrow waits, `cancelOpen` answers true (its watch counts as open), so `Runs.stop` repeats the cancel at
    50, 150, 350 and 750 ms. Each repeat signals the waiter again, which is harmless.
  - A borrow bounded by the busy wait alone was rejected: the door's busy wait can be up to an hour
    (`LONGEST_BUSY_WAIT`), and a stop must not wait that long.
  - An interrupt from elsewhere does not end the wait; it is kept, as `exec.Wait` keeps it.
  - The stopping thread only signals, as D21 rules.
- **(d) A give-back never fails the request.** By then the answer is produced. On `main`, an unchecked exception from a
  driver's `close()` escapes `Borrowed.giveBack` into the session's close. Here it is dropped.
- **(e) In the server, busy can arrive while another request makes the database.** On the keeper, a request waits for
  another's make with no busy bound (a make is as long as its loads), then waits its turn bounded by the busy wait. In a
  pool of one, the make happens while the maker holds the slot, so the two waits are one, bounded by the busy wait. At
  lite's own door (1 s), a request arriving during a long load is answered 503 `busy` and asks again. At legend-engine's
  door, which names no busy wait, nothing changes.
- **(f) In the server, the cap of 64 kept things (D12) no longer counts in-memory databases.** `maxTotal` -1, as the
  user pinned for in-memory databases on 2026-12-11, with the count bound left open. With a bound, the library's
  `create()` runs `clearOldest()`, which closes 15% + 1 of all idle things, even for a borrower waiting on a busy key;
  with every thing lent, it refuses the borrower as busy, where the keeper never refuses for the count. Files still
  count toward the keeper's 64. Idle databases are still closed after 10 minutes.
- **(g) The core's own path keeps no server connection between requests.** The library, local runs and the core's tests
  open one per session, as before step 6. Pool behaviour is tested against `CommonsConnectionPool` (below).
- **(h) A run that borrows one in-memory database twice, on one thread, waits on itself in the server.** The keeper's
  turn is reentrant for a thread; the library's slot is not. A probe on 2026-12-20 planted a throw where a run would
  re-take its own turn through `Sessions#lent`, and ran `//core:core_tests_exec`, `core_tests_server`,
  `core_edge_tests`, `core_tests_integration` and `core_tests_planner` (3,403 tests): none did. If one ever does, at
  lite's door it is refused busy after its wait; at legend-engine's door it waits until its run's deadline.

## The one-seam goal

By the ruling's definition, `ConnectionPool` is no hook: a hook's implementation differs by who is asking, and this
one differs by deployment (the library against the shipped server), never by door or edition. `OneSeamLedgerTest`
passes unchanged. There is one difference from Jetty's transport, which `launch` takes as an argument: the pool is a
process-wide value that the server's main sets once. The owner may prefer the argument form,
`LegendHttpServer.launch(args, transport, pool)`. `ConnectionPool.Shape` is an enum the pools branch on, by what a
kind is (a database, connections), never by who is asking, so it is no flag by the ruling's definition either.

## Not in this spike

- **Named in-memory databases** (`PlanSessions.NAMED`): many sessions at once, no turn (proposal 2).
- **Files** stay on the keeper.
- **MongoDB and the HTTP warehouses** stay as they are; with this seam each would declare its own `Kind`.
- **Measured shard times:** `//core:commons_connection_pool_test` and `//core:pooled_kept_database_test` are in
  `//gates:core`, placed by hand beside `//core:server_pool_postgres_test` in the four shard maps and listed as
  unmeasured; the next repack times them.

## Evidence (the spike, 2026-12-20)

- `//core:commons_connection_pool_test`: 11 tests pass.
  - On the in-process database its JDBC driver reads, as `SERVER_CONNECTIONS`: the keeper pool's three cases moved
    from `KeeperTest` (a pool per identity and per setup, a dead idle connection replaced, waiters in order with busy
    past the wait), a stop during a failing alive check (no open after it, no interrupt left), and a connection closed
    while another waits (the waiter opens its own, on its own thread).
  - On a source of no JDBC (`Handle`), as connections: reused, closed when not kept, a dead one closed and opened
    again by its borrower, an idle one closed by the evictor.
  - The same source as in-memory databases: made once on the first request's thread while a second request waits and
    is lent the same one, another key not held up; a failed make made again by the request that waited, on its own
    thread; spoiled and dead ones made again; an idle one closed by the evictor and a lent one never; busy in the
    keeper's words; a stop during the wait; a stop made before the borrow (refused at once) and a timer-less control's
    bound passing during the wait (ended at the bound with the run's stop for its deadline).
- `//core:pooled_kept_database_test`: 3 tests pass. Lite's own query runs as the server runs it (`Lean.service`, the
  `PROJECT_DATABASES` road) with Commons Pool installed: a project's DuckDB database made once and the same one lent
  again; closed by the library's evictor when idle and made again with the same answers; a setup's rows gone with it;
  a second request refused busy while the first holds it, then lent the same database.
- `//core:server_pool_postgres_test`: 14 tests pass on embedded PostgreSQL.
  - The keeper pool's ten cases, run against `CommonsConnectionPool`: setup once, transaction ended, program SQL
    closes, lite's query leaves nothing, prepared statements kept, a killed backend not lent, busy after the wait,
    lifetime, the evictor's idle close, a declared server pooled per setup.
  - Four more: a stop ends a waiting borrow; a stop during the open does not interrupt it; waiters are served in
    order; a close failing unchecked on give-back fails nothing and frees its count.
- With the server's pool installed for the whole process (a probe, not committed: `CommonsConnectionPool` with the
  default settings installed before any test), `//core:core_tests_exec`, `core_tests_server`, `core_edge_tests`,
  `core_tests_integration` and `core_tests_planner` pass, 3,401 tests, but for the two that drive the keeper's sweep
  directly (`KeptDatabaseIdleCloseTest`, as expected: `PooledKeptDatabaseTest` is their port to the library's evictor).
  No hang, no `Busy`, no changed answer. That run is also the test of departure (h).
- On the core's own path: `//core:core_tests_exec`, `core_tests_server`, `core_edge_tests` (including
  `ServerFolderDuckDbTest`, which starts the shipped jar, so `Main` installs the pool), `core_tests_integration` and
  `core_tests_planner` pass. `KeeperTest` and `KeptDatabaseIdleCloseTest` keep testing the keeper.
- `//base`: `RunControl.untilBound()` is a new accessor, read by the pool's wait (departure (c)).
- The server (`//core:server`) builds with the module, and `MODULE.bazel.lock` is unchanged (`--lockfile_mode=error`).
- The guards pass: `//core:guardrails`, `//core:census`, `//core:core_tests_architecture`,
  `//compatibility/test-runner:guardrails`, `//tools/deps:core_closure_test` and `//tools/deps:core_layering_test`.
  The rows they needed, each with a dated note naming the spike:
  - the sixth server jar, and the new module's layer line;
  - `ConnectionPool`'s one broad catch (the kind's close on give-back), its funnel row and its two static slots;
  - the pool's wait row;
  - out of their registers: `Keeper.POOLS`, `PlanSessions.SHARED` and `PROJECTS` (constants now), `Keeper.java`'s JDBC
    row and `KeeperTest.java`'s holder row. Neither `ConnectionPool` nor `CommonsConnectionPool` has a JDBC row: both
    hold no JDBC.
- **Not run locally:** `run-heavy`, the other platforms, MySQL and MariaDB, the cloud lanes, and the test runner's
  and compatibility's suites (the pull request's CI runs every per-push lane). The in-process servers the tests start (`LegendHttpServer` without `Main`)
  take the core's own path.
