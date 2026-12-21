# What exec keeps open, kept by Commons Pool in exec (2026-12-20)

**Status:** proposed by the contributor, awaiting the owner's ruling. Not signed off. A spike on the scratch branch
`claude/commons-pool-spike` implements it, and its tests pass (below). Nothing here lands without the owner's word. It
proposes to reverse these of the owner's rulings, each named where it is departed from:
- **D35** (ruled 2026-12-13, "3 - okay": one keeper in exec for files and in-memory databases, no library) and the
  serving path's step 6, which put the server database's pool in that keeper: `exec.Keeper` is deleted, and everything
  it kept is kept in one Apache Commons Pool in exec (departure (b)).
- **D12's cap** (64 things kept at once, the one unused longest closed first): gone (departure (f)). D12's idle close
  (10 minutes) stays.
- **D27's file holder** (ruled 2026-12-13: "a file kept open across requests, closed when idle, opened read-only where
  lite only reads"): a file is still kept open and closed when idle, but as one read-write session, kept and lent one
  request at a time as an in-memory database is: never opened read-only, and no connection of each session's own
  beside a holder (departure (g)).
- **D13's wait before busy** (a second; the server's `--busy-wait` since 2026-12-15): 30 seconds by default
  (departure (i)).
- **The core reaches no jar** (`tools/deps/CoreClosureTest`, "a design change: it is the user's word"): exec reaches
  `commons-pool2` (departure (a)).

Draft PR #410 patches the keeper's sweep (below). If this lands, the keeper and #410's patches go with it; #410 is left
as it is.

## The problem

`exec.Keeper` holds hand-written pooling. Its third policy, a server database's pool
(`docs/designs/2026-12-13-server-database-pool.md`), is about 240 lines: counting places, an idle deque, waiting
borrowers, an alive check, a lifetime, and the keeper's sweep thread. Its second, the kept in-memory databases, is a
shared make, loans, a separate turn and the same sweep. Its first, the files, is a holder per file, a count of the
sessions on it, a mode switch and a FIFO wait.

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

Fixing these one at a time means owning a pool implementation. The contributor proposes not to own one.

## The proposal

1. **One pool, in exec: `com.legend.exec.ConnectionPool`.** A final class over one Apache Commons Pool 2.13.1
   `GenericKeyedObjectPool` per kind of thing kept. It knows no JDBC (it imports no `java.sql`).
   - Every process that runs exec borrows from the one pool (`ConnectionPool.PROCESS`): the server, the library, the
     test runner and compatibility, as every process kept things in the keeper on `main`, its sweep a daemon thread as
     the library's evictor is. There is no seam, no install and no second implementation: the server's `Main` is as it
     is on `main`. A test puts a pool of its own in the process's place (`ConnectionPool.use`) and closes it.
   - `borrow(Kind<T>, Key, Opener<T, X>, RunControl)` returns a `Lent<T>`, which offers `held()` and
     `giveBack(reusable)`.
   - A `Kind<T>` is what is kept: a name, a `Shape`, how a thing is asked whether it is alive (`Alive<T>`), and how it
     is closed (`Closer<T>`). It is a constant, declared by the code that opens the thing.
   - `Shape.DATABASE`: one a key, lent one borrower at a time (the borrow is the request's turn), never closed for its
     age. `Shape.CONNECTIONS`: up to the pool's limit a key, each serving at most the pool's lifetime.
   - A `Key` is a list of strings with value equality. A connection's is its URL, identity and opening statements
     (the keeper's `PoolKey`). An in-memory database's is its keeping key (`PlanSessions.projectKey`). A file's is its
     URL alone: every target on a declared file carries its dialect's same session statements (`Targets.of`), which
     the run sends on the session as on any other, so one session a file.
   - The `Opener` is the borrowing session's, run on the borrowing thread. Exec sends no statement through the pool.
     The session still ends its transaction before it gives a connection back. Plan, planner and A3 are unchanged.
2. **The kinds.**
   - `Sessions.SERVER_CONNECTIONS`: `Kind<java.sql.Connection>`, `CONNECTIONS`, alive by `isValid(1)`, closed by the
     driver. It is used for every connector whose `pooled()` is true (PostgreSQL).
   - `PlanSessions.SHARED` and `PlanSessions.PROJECTS`: `Kind<Sessions.Session>`, `DATABASE`, alive while the session's
     connection is open (`Sessions.closed`), closed by the session's close. These are a plan's own kept databases and a
     project's databases (the server's road, `PROJECT_DATABASES`).
   - `PlanSessions.NAMED`: a plan's named in-memory database, `DATABASE`, alive while the
     session that made it is open. It is borrowed only to make it or to join it: the request joins with a connection
     of its own (`Sessions.joinKept`) and gives the database back at once, so requests on it still run at once, as on
     the keeper. One the pool closes stays alive while a joined session is open; the next request makes another,
     under a name of its own (`PlanSessions.ATTEMPTS`).
   - `Sessions.KEPT_FILES`: a kept database, the same kind as an in-memory database's (`Sessions.keptDatabases`):
     one session on the file, read-write (read-only where lite may not write the file), opened by its connector
     (`DatabaseConnector.keepFile`: DuckDB's, through its C library), `DATABASE`, lent as an in-memory database is
     (`Sessions.lent`). Files have no path of their own. A file that is not there is made by a session that writes and
     refused for one that reads, as on `main`: whether a session writes reaches the connector for that alone.
3. **The library pools places, not things.** The library makes an empty `Slot`, which costs nothing. The borrower opens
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
4. **The direction for many databases.** A connector names a `Kind` for what it opens (alive, close) and an opener. A
   connector with a client of its own (MongoDB, an HTTP warehouse client) would declare a `Kind<ItsClient>` and keep the
   same pool mechanics.
   - A test proves it with a source of no JDBC at all (`CommonsConnectionPoolTest.Handle`): the pool reuses, checks,
     closes and evicts it by its kind alone.
   - `DatabaseConnector.pooled()` stays a boolean, and exec names the JDBC kind. A connector method returning
     `Kind<java.sql.Connection>` would put `java.sql` in `PostgresConnector`, which is not a chartered JDBC class
     (ArchUnit F1.3).

### The keeper's rules, as library settings

| The keeper (`main`) | `ConnectionPool` |
|---|---|
| a server database: 8 connections a key, lent and idle together | `CONNECTIONS`: `maxTotalPerKey` 8, `maxIdlePerKey` 8, `minIdlePerKey` 0 |
| an in-memory database: one, lent one request at a time (`Sessions#lent`'s turn) | `DATABASE`: `maxTotalPerKey` 1, `maxIdlePerKey` 1; the borrow is the turn |
| a named in-memory database: made once, joined by many sessions at once | `DATABASE`, borrowed to make or join it, given back at once |
| a file: one holder, many sessions beside it; a write waits for read-only sessions to drain; reads join a read-write holder | `DATABASE`: one read-write session, lent one request at a time, as an in-memory database; departure (g) |
| no bound across keys for connections; 64 kept things for files and databases (D12's cap) | `maxTotal` -1 for every kind, so the library's `clearOldest` never runs; departure (f) |
| the most recently given back is lent first | `lifo` true |
| waiters served in the order they asked | `fairness` true (a fair lock on the key's idle deque) |
| a connection idle more than 500 ms: asked `isValid(1)` before it is lent; a dead one closed and replaced | `testOnBorrow`; `validateObject` skips the check within 500 ms of a give-back, empties a dead slot, and the borrower opens again |
| an in-memory database: a dead one (connection closed) made again | `validateObject` asks the kind every borrow; a dead one emptied and made again by the borrower |
| a connection past its 30-minute lifetime: closed when given back or found idle | checked in the give-back, in `validateObject` and in the eviction policy (`Expired`) |
| idle 10 minutes: closed by the sweep, every minute | the evictor: `minEvictableIdleDuration` 10 min, `timeBetweenEvictionRuns` 1 min, `numTestsPerEvictionRun` -1 |
| idle files closed now, for a test that deletes its file (`Keeper.releaseIdle`) | `ConnectionPool.closeIdle(KEPT_FILES)` (the library's `clear()`), behind the same `Sessions.releaseKeptFiles` |
| given back reusable: kept; else closed (a spoiled database: never lent again, closed with its last loan) | `returnObject`; else the thing closed and its slot dropped (`invalidateObject`) |
| busy after the door's wait (`RunControl.busy`) | `borrowObject(key, busy)`; the library's timeout becomes `com.legend.error.Busy`, in the keeper's words for each shape |
| a wait stopped with its run | see departure (c) |
| JMX | off (`jmxEnabled` false) |

## Departures for the owner to rule

- **(a) Exec reaches a jar.** `commons-pool2` 2.13.1, Apache-2.0, one jar with no required dependency (its POM's cglib
  and asm are optional, for proxies lite does not use). Its sha256 was computed from the jar whose sha1 matched Maven
  Central's published one. `//core:exec` depends on it, so every program that runs exec carries it: the server, the
  library's consumers, the test runner and compatibility. No WASM or native target reaches exec. `CoreClosureTest`'s
  `coreReachesNoJarAtAll` becomes `coreReachesNoJarButThePool`, with a dated note; the planner still reaches none.
- **(b) The one keeper is deleted (D35).** `exec.Keeper` goes: its three policies, its sweep thread, its `Limits` and
  its cap. What it kept is kept by the pool. Its helpers that are not pooling move to their one user,
  `DuckDbConnector` (`engineMemory`, `spillFolder` and the spill counter). `exec.Wait` stays (a kept session's turn and
  the system catalog's turn use it).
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
- **(e) Busy can arrive while another request makes the database.** On the keeper, a request waits for another's make
  with no busy bound (a make is as long as its loads), then waits its turn bounded by the busy wait. In a pool of one,
  the make happens while the maker holds the slot, so the two waits are one, bounded by the busy wait. This holds for
  a named database too, whose make the keeper never answered busy. At lite's own door (30 s by default, departure (i)), a request arriving during
  a long load is answered 503 `busy` and asks again. At legend-engine's door, which names no busy wait, nothing
  changes.
- **(f) No cap on what is kept (D12's 64).** `maxTotal` -1 for every kind, as the contributor pinned for in-memory
  databases on 2026-12-11, with the count bound left open. With a bound, the library's `create()` runs `clearOldest()`,
  which closes 15% + 1 of all idle things, even for a borrower waiting on a busy key; with every thing lent, it refuses
  the borrower as busy, where the keeper never refused for the count. What is idle is still closed after 10 minutes.
- **(g) A kept file is one read-write session, lent to one request at a time (D27).** Proposed by the contributor on
  2026-12-20, awaiting the owner's ruling: no path of its own for files, which are kept databases, tuned later where a
  measurement asks (the contributor's production deployment reads no DuckDB).
  - On the keeper, many sessions read a file at once, each a connection of its own on one read-only holder; a write
    waited for them to drain and took the file read-write, and reads that came meanwhile joined its holder.
  - What is kept: the file stays open between requests (not opened once a request: the case that HOMEWORK 15 (c) found
    refusing "Unique file handle conflict", and against which `knee/runs.txt`, run 5, measured 13 to 36% more queries a
    second with it kept); closed when idle; a waiter stopped with its run; requests served in the order they asked; a
    file that is not there made by a write and refused for a read.
  - What changes:
    - Requests on one file no longer run at once. At lite's own door, a request on a file another request holds waits
      the busy wait (30 s by default, departure (i)) and is answered 503 `busy`, where the keeper never refused a file;
      at legend-engine's door it waits its turn. Requests on different files are not held up.
    - The file is opened read-write, never read-only for a read. While lite keeps it (until 10 minutes idle), no other
      program opens it, where one could read a file lite only read (the round 9 audit's should-fix 1). A file lite may
      not write (its permission, a read-only mount) is opened read-only instead, decided as it is opened
      (`Files.isWritable`), so it is still read and a write to it fails: opened read-write, DuckDB refused it
      ("Permission denied", probed 2026-12-20). In a folder lite may not write, the file is read and a write fails at
      its commit (DuckDB's write-ahead log).
    - A request runs on the file's kept session, whose state outlives it, as an in-memory database's does; on the keeper
      each session was a connection of its own. A seed step's memo now holds across requests on the file, as on an
      in-memory database, and is accurate: every write to the file goes through its one session. A target's loads run
      on each query, as before (they are not memoed).
  - Not measured: throughput and latency on one file under concurrent requests.
- **(h) A run that borrows one in-memory database or file twice, on one thread, waits on itself.** The keeper's turn on
  an in-memory database is reentrant for a thread, and on `main` a run could hold two sessions on one file at once; the
  library's slot is neither. A probe on 2026-12-20, before files and named databases moved to the pool, planted a throw
  where a run would re-take its own turn through `Sessions#lent`, and ran `//core:core_tests_exec`,
  `core_tests_server`, `core_edge_tests`, `core_tests_integration` and `core_tests_planner` (3,403 tests): none did.
  With files and named databases on the pool, the suites run locally pass with no hang (below); compatibility's suites,
  the corpus, the engine runner and PCT are not run locally for it. If a run ever does, at lite's door it is refused
  busy after its wait; at legend-engine's door it waits until its run's deadline.
- **(i) The wait before busy is 30 seconds by default (D13: a second).** Proposed by the contributor on 2026-12-20,
  awaiting the owner's ruling. It is still the server's `--busy-wait`, 0 to 3600 seconds; legend-engine's door names
  none and waits its turn. A request of lite's own API behind another's query of up to 30 s is served, not refused; a
  client waits up to 30 s for a 503 where it waited a second. The 503's `Retry-After` stays 1 second, as on `main`,
  but is now the door's own constant (`LiteV1Api`'s busy answer), not the wait: tied to it, a client that had waited
  30 s would have been told to wait 30 more. `com.legend.error.Busy` no longer carries a retry time.
  `BusyTest` checks the default is 30 and runs its server with a wait of two seconds, its answer still
  `Retry-After: 1`; three exec tests no longer assert that the refusal carries the wait (`CommonsConnectionPoolTest`,
  `KeptSessionTurnTest`, `WaitTest`).

## The one-seam goal

`ConnectionPool` is no hook: there is one implementation, the same for every door, edition and deployment.
`OneSeamLedgerTest` passes unchanged. `ConnectionPool.Shape` is an enum the pool branches on, by what a kind is (a
database, connections), never by who is asking, so it is no flag by the ruling's definition either.

## Not in this spike

- **MongoDB and the HTTP warehouses** stay as they are; each would declare its own `Kind`.
- **Measured shard times:** `//core:commons_connection_pool_test` is in `//gates:core`, placed by hand beside
  `//core:server_pool_postgres_test` in the four shard maps and listed as unmeasured; the next repack times it.

## Tests moved, changed or deleted (for the owner)

- **`KeeperTest` is deleted:** it tested `Keeper.Databases`, which is gone. Its cases are the pool's, in
  `CommonsConnectionPoolTest`: a key made once and two keys two databases; a failed make forgotten and a dead one made
  again; a make that fails is its maker's and the request that waited makes it in its turn; one make for a key while
  its requests wait and another key is not held up; a waiter stopped with its run; an idle one closed and made again,
  a lent one never; a spoiled one not lent again. Three have no exact counterpart:
  - `pastTheMostKept_theOneUnusedLongestIsClosed`, with the cap it tested (departure (f));
  - in `aSpoiledOneIsNotLentAgain_andClosesWithItsLastLoan`, a spoiled database staying open until its last loan:
    one borrower at a time leaves no second loan, and a spoiled one is closed as it is given back;
  - in `aWaiterIsStoppedWithItsRun_andTheMakeGoesOn`, the make going on after the waiter's stop: the pool's case stops
    a waiter while another holds the database, and does not check what the holder's make does after.
- **`KeptDatabaseIdleCloseTest`** runs on a pool of its own: the evictor closes an idle project database, where the
  keeper's sweep did; its answers are unchanged. It takes in the spike's `PooledKeptDatabaseTest` (deleted: the same
  cases), whose busy case it keeps.
- **`KeptDuckDbFilesTest`** (departure (g)): rewritten for one read-write session a file; a request no longer says
  whether it reads or writes. Its read-only assertions are gone: a file is read-write in every case (it was read-only
  for a read), and the file's session is kept after its request (the request's own connection closed with it). A read
  that waited for a write, and a read that came while a write waited, are now a second request waiting for the first
  and seeing its row, and three requests served in the order they asked. New: one session a file whatever the
  target's session statements; a file lite may not write opened read-only and read. Unchanged in substance: kept and let go when released, a waiting request stopped with
  its request or its run, a missing file refused and made by none, 200 overlapping requests each answered.
- **`ConnectionLeaseTest.leaseReleasesOwnedKeepsBorrowed`** (departure (g)): its file-backed arm's answer moves. The
  session is open after the lease, where it was closed: it is the file's kept session, the pool's, as the in-memory
  arm's is. The test now checks that the pool closes it on release, so none leaks.
- **`BusyTest`** (departure (i)): checks the default is 30 seconds, where it checked a second, and runs its server with
  a wait of two seconds, its `Retry-After` still 1.
- **`CommonsConnectionPoolTest`, `KeptSessionTurnTest`, `WaitTest`** (departure (i)): each drops its assert that the
  busy refusal's retry time is the wait; the refusal carries none.
- **`DuckDbEngineBudgetTest`** reads the engine's memory from `DuckDbConnector`, unchanged.
- **New in `CommonsConnectionPoolTest`:** a kept database is lent again as it is, one a key; idle ones are closed on
  demand and a lent one is not.

## Evidence (the spike, 2026-12-20)

- **On the one pool, a kept file a kept database, in every suite run locally** (2026-12-20, three tests at a time:
  the machine was loaded by other builds, and at full concurrency three suites ran out of time together, then passed
  alone): `//core:core_tests_exec` (282 tests), `core_tests_server` (143) and `core_edge_tests` (814, among them
  `ServerFolderDuckDbTest`, which starts the shipped jar on a folder of DuckDB files); and, one revision before, whose
  only difference was a missing file refused for a write too, `core_tests_integration` (1,998), `core_tests_planner`
  and every `//test-runner` suite: all passing. Answers changed only where listed above
  (`KeptDuckDbFilesTest`, `ConnectionLeaseTest`'s file arm, `BusyTest`'s default). The first commit of the spike, the
  keeper replaced with files a pool of one, passed every per-push lane of the pull request's CI (compatibility, the
  corpus and PCT among them): no self-wait (departure (h)).
- A probe of a file this process may not write (2026-12-20): opened read-write, DuckDB refused it ("Permission
  denied"); hence the read-only opening (departure (g)). In a folder it may not write, the file was read and an insert
  failed at its commit.
- `//core:commons_connection_pool_test`: 12 tests pass.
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
    bound passing during the wait (ended at the bound with the run's stop for its deadline); idle ones closed on demand
    and a lent one not.
- `//core:server_pool_postgres_test`: 14 tests pass on embedded PostgreSQL.
  - The keeper pool's ten cases: setup once, transaction ended, program SQL closes, lite's query leaves nothing,
    prepared statements kept, a killed backend not lent, busy after the wait, lifetime, the evictor's idle close, a
    declared server pooled per setup.
  - Four more: a stop ends a waiting borrow; a stop during the open does not interrupt it; waiters are served in
    order; a close failing unchecked on give-back fails nothing and frees its count.
- `//base`: `RunControl.untilBound()` is a new accessor, read by the pool's wait (departure (c)).
- The server (`//core:server`) and every target of `//core` build, and `MODULE.bazel.lock` is unchanged
  (`--lockfile_mode=error`).
- The other programs that reach exec build: `//datacube:app_postgres`, `//query:legend_server`,
  `//engine-client:lite_facts` and `//compatibility/...`.
- The guards pass: `//core:guardrails`, `//core:census`, `//core:core_tests_architecture`,
  `//compatibility/test-runner:guardrails`, `//tools/guards:all` and `//tools/deps:all` (32 targets), `//tools/ci:all`
  and `//parser-equivalence:update_ratchets_test`. The rows
  they needed, each with a dated note naming the spike:
  - exec's jar: its layer line, the core closure's one jar, the jar table's users (`//core:exec`, and
    `//core:core_next`, the generators' copy of core's sources);
  - `ConnectionPool`'s three broad catches (the library's `borrowObject` and `invalidateObject` declare `Exception`, and
    a kind's close on give-back), its four time comparisons and one floor in the carriage scan (time, never a cell), its
    wait row, and its one static (`PROCESS`);
  - out of their registers, with the keeper: `Keeper.FILES`, `SWEEPING`, `KINDS`, `LIMITS`, its sweep's wait row, its
    three counted fields, its funnel row; `PlanSessions.NAMED`, `SHARED` and `PROJECTS` (constants now); the spill
    counter's row names `DuckDbConnector`. `ConnectionPool` has no JDBC row: it holds no JDBC.
- **Not run locally:** `run-heavy`, the other platforms, MySQL and MariaDB, the cloud lanes, compatibility's suites
  and the corpus (the pull request's CI runs every per-push lane). Throughput on one file under concurrent requests is
  not measured (departure (g)).
