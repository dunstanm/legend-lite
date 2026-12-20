# A server database's connections kept by Commons Pool, behind a seam in exec (2026-12-20)

**Status:** proposed by the contributor, awaiting the owner's ruling. Not signed off. A spike on the scratch branch
`claude/commons-pool-spike` implements it, and its tests pass (below). Nothing here lands without the owner's word: it
adds a sixth server jar (`tools/deps/CoreClosureTest`: "a design change: it is the user's word"), and it takes server
connections out of the one keeper that the serving path's step 6 and D35 put in exec ("one keeper in exec, no
library").

## The problem

`exec.Keeper`'s third policy, a server database's pool (`docs/designs/2026-12-13-server-database-pool.md`), is about
240 lines of hand-written pooling: counting places, an idle deque, waiting borrowers, an alive check, a lifetime, and
the keeper's sweep thread. On 2026-12-20 a reading of it found these failures, each patched by hand in draft PR #410:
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

Fixing these one at a time in exec means owning a pool implementation. The contributor proposes not to own one.

## The proposal

1. **A seam in exec: `com.legend.exec.ConnectionPool`.**
   - `borrow(Key, Opener, RunControl)` returns a `Lent`, which offers `connection()` and `giveBack(reusable)`.
   - The `Key` is today's `PoolKey`: URL, identity, opening statements.
   - The `Opener` is the borrowing session's: it opens the connection and runs its setup.
   - Exec sends no statement through the seam. The session still ends its transaction before it gives the connection
     back. Plan, planner and A3 are unchanged.
2. **The core's own: `ConnectionPool.UNPOOLED`.** Each borrow opens a connection, and each give-back closes it. This is
   what the core did before step 6, and it is what the library, local runs and tests use. It matches the user's ruling
   of 2026-12-11 (the core keeps its own code and reaches no pool jar; the server injects Commons Pool).
3. **The shipped server's: `com.legend.server.pool.CommonsConnectionPool`.**
   - It lives in `//core:commons_pool`, a server-only module beside `//core:jetty_transport`.
   - It is Apache Commons Pool 2.13.1's `GenericKeyedObjectPool`, one pool of connections per `Key`.
   - The server's `Main` installs it before the first request (`CommonsConnectionPool.install`), as it hands the core
     Jetty's transport.
   - The core reaches no jar (`coreReachesNoJarAtAll` holds).
4. **The direction for many databases (not built in this spike):** the per-connector contract is the library's
   `KeyedPooledObjectFactory<K, V>`. It has `makeObject` (open and set up), `validateObject` (alive and within
   lifetime), `passivateObject` (reset; unused today: no reset, as signed 2026-12-13) and `destroyObject` (close).
   - A connector would supply its factory and its pool policy, not a pool.
   - A connector with a client of its own (MongoDB, an HTTP warehouse client) would get its own factory and keep the
     same pool mechanics.
   - **What the spike does not do yet:** its seam and pool are typed to `java.sql.Connection`, with one private
     factory, and `DatabaseConnector.pooled()` still turns pooling on for PostgreSQL alone. Making the seam generic
     over the session type and moving open, alive and close into the connector is the next step, once the owner rules
     on the library.

### The keeper's rules, as library settings

| The keeper's pool (2026-12-13 page) | `CommonsConnectionPool` |
|---|---|
| 8 connections a key, lent and idle together | `maxTotalPerKey` 8, `maxIdlePerKey` 8, `minIdlePerKey` 0 |
| no bound across keys (a pooled connection did not count toward `most`) | `maxTotal` -1, so the library's `clearOldest` never runs |
| the most recently given back is lent first | `lifo` true |
| waiters served in the order they asked | `fairness` true (a fair lock on the key's idle deque) |
| idle more than 500 ms: asked `isValid(1)` before it is lent; a dead one closed and replaced | `testOnBorrow`; `validateObject` skips the check within 500 ms of a give-back, and for a connection just opened |
| past its 30-minute lifetime: closed when given back or found idle | checked in `giveBack`, in `validateObject` and in the eviction policy (`Expired`) |
| idle 10 minutes: closed by the sweep, every minute | the evictor: `minEvictableIdleDuration` 10 min, `timeBetweenEvictionRuns` 1 min, `numTestsPerEvictionRun` -1 |
| given back reusable (transaction ended, no program SQL): kept; else closed | `returnObject`, else `invalidateObject` |
| busy after the door's wait (`RunControl.busy`) | `borrowObject(key, busy)`; the library's timeout becomes `com.legend.error.Busy`, with the keeper's message |
| a wait stopped with its run | see departure (c) |
| JMX | off (`jmxEnabled` false) |

## Departures for the owner to rule

- **(a) A sixth server jar.** `commons-pool2` 2.13.1, Apache-2.0, one jar with no required dependency. Its POM's cglib
  and asm are optional, for proxies lite does not use. Its sha256 was computed from the jar whose sha1 matched Maven
  Central's published one.
- **(b) Server connections leave the one keeper.** The keeper keeps files and in-memory databases (D35's two kinds);
  the server's connections are the pool library's. `Keeper.Limits.connections` and `lifetime` move to
  `CommonsConnectionPool.Settings` (the spike leaves them in place, unused).
- **(c) A stop ends a waiting borrow by an interrupt, confined to the wait.**
  - The library's wait ends only when a connection comes back, at its timeout, or by an interrupt. `exec.Wait` instead
    reads the run's control every 100 ms and keeps a thread's interrupt.
  - The borrow registers `control.watch(waiter::interrupt)` for the wait alone, so the run's stop (`cancelOpen`, under
    the control's lock) interrupts the waiting thread.
  - The watch is closed under that same lock before the flag is cleared, so no interrupt can reach the thread
    afterwards. That matters because an interrupt reaching a driver's NIO channel closes it.
  - The library also opens, checks and closes connections inside `borrowObject`, on the borrowing thread. So the stop
    interrupts the thread only while it is not inside a driver call:
    - The factory marks the thread as in a driver around each open, alive check and close (`Waiter`, under its lock).
    - A stop that arrives then only marks the run stopped, and the run stops at its next statement.
    - An interrupt the stop made just before the thread entered the driver is cleared on entry.
  - Once the stop has come, the borrow waits no more:
    - a stop that arrives while the thread is in a driver call interrupts it as it leaves the call, so the library's
      next wait ends at once;
    - an open is refused with the run's `Stopped`;
    - an idle connection is lent without its alive check, and the run stops at its next statement and gives it back.
  - The server's every stop goes through `cancelOpen` (`Runs.stop`, the deadline timer's too), so a borrow sees each
    one. A stop by `mark` alone, or a timer-less control's bound, would not end the wait. Only non-server callers make
    such controls, and they take the core's unpooled path, which never waits.
  - While a borrow waits, `cancelOpen` answers true (its watch counts as open), so `Runs.stop` repeats the cancel at
    50, 150, 350 and 750 ms. Each repeat signals the waiter again, which is harmless.
  - A borrow bounded by the busy wait alone was rejected: the door's busy wait can be up to an hour
    (`LONGEST_BUSY_WAIT`), and a stop must not wait that long.
  - An interrupt from elsewhere does not end the wait; it is kept, as `exec.Wait` keeps it.
  - The stopping thread only signals, as D21 rules.
  - Measured: a stop at 200 ms ended the borrow at 245 ms, with no interrupt left on the thread. A loop of short timed
    borrows was rejected: each retry rejoins the queue at its end, which loses the waiters' order (PR #276's round 11
    audit, must-fix 1).
- **(d) A give-back never fails the request.** By then the answer is produced. On `main`, an unchecked exception from a
  driver's `close()` escapes `Borrowed.giveBack` into the session's close. Here it is dropped, and the library frees the
  count in its own `finally`.
- **(e) A connection closed while others wait is replaced on the closing thread.** The library's `invalidateObject`
  calls `reuseCapacity`, which opens a connection for the key with the most waiters, on the thread giving one back, with
  the opener of the borrow that first registered the key. That is one connect on a thread whose answer is already
  written.
- **(f) The core's own path keeps no connection between requests.** The library, local runs and the core's tests open
  one per session, as before step 6. Pool behaviour is tested against `CommonsConnectionPool` (below).

## The one-seam goal

By the ruling's definition, `ConnectionPool` is no hook: a hook's implementation differs by who is asking, and this
one differs by deployment (the library against the shipped server), never by door or edition. `OneSeamLedgerTest`
passes unchanged. There is one difference from Jetty's transport, which `launch` takes as an argument: the pool is a
process-wide value that the server's main sets once. The owner may prefer the argument form,
`LegendHttpServer.launch(args, transport, pool)`.

## Not in this spike

- **In-memory databases (`Keeper.Databases`).** The user's settings for them stand (2026-12-11): a pool of one per
  database (`maxTotalPerKey` 1, `maxIdlePerKey` 1), `maxTotal` -1, an idle close at 10 minutes, and a count bound
  left open. What makes them a separate step is the keeper's shape, not the library:
  - one make is shared by every request that comes while it runs;
  - many loans are out at once, and the turn on the database is a separate wait (`Sessions#lent`);
  - a database is spoiled when a load stops part-way;
  - the owner's keeper bounds the count at 64 (D12), which `maxTotal` -1 does not.

  As a pool of one, `makeObject` would be the load, the borrow the turn, and the evictor the idle close. Merging the
  loan with the turn changes `Sessions#lent` and the keeper's tests, and the count bound needs a decision of its own.
- **Files** stay on the keeper.
- **MongoDB and the HTTP warehouses** stay as they are; with this seam each would get its own factory.

## Evidence (the spike, 2026-12-20)

- `//core:server_pool_postgres_test`: 14 tests pass on embedded PostgreSQL.
  - The keeper pool's ten cases, run against `CommonsConnectionPool`: setup once, transaction ended, program SQL
    closes, lite's query leaves nothing, prepared statements kept, a killed backend not lent, busy after the wait,
    lifetime, the evictor's idle close, a declared server pooled per setup.
  - Four new cases:
    - a stop ends a waiting borrow (0.245 s for a 200 ms stop, no interrupt left);
    - a stop that arrives while the borrow is opening a connection does not interrupt the open;
    - waiters are served in order;
    - a close failing unchecked on give-back fails nothing and frees its count.
- `//core:commons_connection_pool_test`: 5 tests pass on H2.
  - The keeper's three H2 pool cases, moved from `KeeperTest`: a pool per identity and per setup, a dead idle
    connection replaced, and waiters in order with busy past the wait.
  - Two new cases: a stop during a failing alive check ends the borrow with no connection opened after it, and a
    connection closed while another borrower waits is replaced, opened on the giving-back thread (departure (e)).
- `//core:core_edge_tests` passes, including `ServerFolderDuckDbTest`, which starts the shipped jar (so `Main` installs
  the pool) and asks it a query.
- `//core:core_tests_exec` and `//core:core_tests_server` pass on the core's unpooled path.
- The server (`//core:server`) builds with the module, and `MODULE.bazel.lock` is unchanged (`--lockfile_mode=error`).
- The guards pass: `//core:guardrails`, `//core:census`, `//core:core_tests_architecture`,
  `//compatibility/test-runner:guardrails`, `//tools/deps:core_closure_test` and `//tools/deps:core_layering_test`.
  The rows they needed:
  - the sixth server jar;
  - the new module's layer line;
  - `ConnectionPool`'s one broad catch, its JDBC row, its funnel row and its two static slots;
  - the pool's JDBC row, whose DECODES is the spelling of `PooledObject.getObject()`, a false match declared rather
    than respelled;
  - the pool's wait row;
  - `Keeper.POOLS`, `Keeper.java`'s JDBC row and `KeeperTest.java`'s holder row leave their registers.

  Each move carries a dated note naming the spike.
- **Not run:** CI on this branch, `run-heavy`, the other platforms, MySQL and MariaDB, and the cloud lanes. The
  in-process servers the tests start (`LegendHttpServer` without `Main`) take the core's unpooled path.
