# `StoreResolver`: resolve a shared mapped-class relation once (2026-12-21)

**Signed off:** Not yet signed off. Summary note for a standalone Tier 2 PR (PR #108 review point 10).

## The problem

`lowering.SharedRelations` lowers a relation `let` read more than once to a single `__let` common table expression,
finding repeated reads by AST node identity. A bare table reference (`#>{store.T}#`) passes through `StoreResolver`
unchanged, so `SharedRelations` already sees the same node at each read.

A relation over a mapped class (`Class.all()->project(...)`) is rewritten into a fresh node on every read inside
`StoreResolver.resolveNode`. That destroys node identity before lowering runs, so `SharedRelations` sees no repeat and
pastes the relation's SQL at every read.

Measured on a 2026-12-04 query of 200 relations with 14 read more than once (on the 2026-11-30 base):

- Before: 1,467 relations after the resolver, 777 `SELECT`s (740 KB on DuckDB, 2.4 MB on ClickHouse).
- After: 82 `SELECT`s (154 KB on DuckDB, 98 KB on ClickHouse).

This does not appear superseded on today's `main` (`dc0be58680`). Commit `1541df9dfe` (2026-12-12) fixed a neighbouring
case (`Overloads.java` and `SourceSubst.java` binding a generic function's table `let` once before typing).
`StoreResolver.java` still has no relation cache, and `LetSharingTest.java` has no mapped-class test.

## The rulings it rests on

- `SharedRelations` (2026-11-04): a relation a statement reads more than once is written once as a CTE.
- Tenet 2 and determinism (G10): an identity-keyed cache scoped to one `StoreResolver` instance and equal `Context`;
  same semantics, smaller SQL.
- Companion to the first step of the 2026-11-15 PR #107 roadmap ("first for relations: the `let` over a class that
  #108's SQL repeats").

## The approach

53 net lines added across two files (28 lines for the fix, 27 lines for the test):

- `core/src/main/java/com/legend/resolver/StoreResolver.java` (28 lines): add
  `private final Map<TypedSpec, Map<Context, TypedSpec>> resolvedRelations = new IdentityHashMap<>();` and memoise
  `resolveNode(n, context)` when `Type.relationSchema(n.info().type()) != null`, returning the same resolved node for
  every later read of `n` under an equal `Context`.
- `core/src/test/java/com/legend/integration/LetSharingTest.java` (27 lines): add
  `aLetOverAMappedClassReadTwiceIsWrittenOnce`, asserting `tableReads(sql) == 1`, `__let0` present, and exact rows.

## What it will not do

- Relations only; values are untouched. It does not solve Spike 4's open design item ("write a computed value once per
  row", for `erf`'s scalar argument or `ErfMath`'s repeated subexpressions). That remains a separate row-level scalar
  sharing change in lowering.
- It does not change raw table-reference queries (including PR #404's current spikes). Its payoff is on mapped domain
  classes (`Class.all()->project(...)`) in Phase 1 to 3 models such as PR #108.

## What still has to be checked before opening the PR

1. Rebase onto today's `main` (`dc0be58680`) in a fresh worktree and resolve the conflict in `LetSharingTest.java`
   (upstream added tests in `1541df9dfe`; `StoreResolver.java` merges cleanly).
2. Run `LetSharingTest.aLetOverAMappedClassReadTwiceIsWrittenOnce` red on `dc0be58680` without the fix, then green with
   it, to confirm `1541df9dfe` did not supersede the mapped-class path.
3. Re-measure SQL-size pins and ratchets on today's `main`. "Zero pin moves" held on the 2026-11-30 base, but
   upstream has added SQL-size pins since then that may need lowering if SQL shrinks.

## Tier and landing

Tier 2: a `core/` change requires a design page or `none:<kind>` line, audit, and sign-off, as with PR #107. It lands
as one small standalone PR on `main`, independent of PR #404's pricing design and of `vjp`.
