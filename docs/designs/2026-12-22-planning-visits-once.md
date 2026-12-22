# While lite plans, it visits each part of a program once (2026-12-22)

**Signed off:** the user, 2026-12-22: "Yes do both now if they don't conflict with the library work - let's keep
moving", to "should I start on the planning fix and `erf` now, and send the library session the order?" The fix was put
to them as: lite "re-reads shared parts of a program hundreds of times", and fixing it left the SQL "identical".

## The problem

Lite takes longer to plan two of the pricing programs than DuckDB takes to run them on four threads: 2.9 s for the
swaps' deltas, 4.8 s for the scenarios (`docs/records/pricing-2026-12-20/spikes/`, its `BUGS.md` 25).

The inliner puts a `let`'s value in the place of each of its reads. It puts the same object there, so the typed program
is a graph, not a tree. About twenty of the planner's passes walked it as a tree: at each read they went through the
value again. Lets that read lets multiply. The deltas' program has 5,669 nodes, and each of those passes made 2.1 million
visits. Fourteen lets, each reading the one before it twice, took 0.9 s; every further one doubles that.

## The rulings it rests on

- **Call by value:** a Pure `let` binds one value ("lets bind eagerly, as Pure does", 2026-11-12). Visiting it once is
  its meaning.
- **A relation read twice is lowered once** (`lowering.SharedRelations`, 2026-11-04). This is the same rule for the
  passes before it.
- **The north star:** demand-driven work.

## The approach

1. **The typed tree gives every pass three walks that visit a node once** (`TypedSpec`): `anyNode` finds one, `eachNode`
   visits them all, `rewriteNodes` rewrites them. What a shared node is rewritten to stands at each of its reads, so it
   is shared still.
2. **`FreeVars` works each node's free variables out once,** from the bottom up. A walk from the top cannot: what is
   free at a node depends on the way down to it.
3. **Every pass that every query goes through uses them,** or keeps a set of the nodes it has met where it stops early:
   the inliner's, the resolver's, the planner's checks and the lowering's look at raw grids.

The inliner, what is shared, and the lowering are as they were.

## What it gives

Planned the fourth time in one process. Lite writes the same SQL for all ten programs, byte for byte.

| Program | Nodes | Before | After |
|---|---|---|---|
| Swaps | 4,034 | 0.3 s | 0.1 s |
| Their deltas | 5,669 | 2.9 s | 0.2 s |
| Them under 89 scenarios | 12,620 | 4.8 s | 0.4 s |
| Eighty lets, each reading the one before it twice | | never ends | 0.1 s |

The seven other programs also plan faster, by 13 to 57%.

## What it will not do

- **Change SQL or an answer.** A test whose answer or SQL moves is a defect of this change.
- **Change passes that only some queries reach,** such as a graph fetch's or an association join's. They walk a class
  query's chain, and are measured when one is slow.
- **Shorten SQL that itself doubles.** A `let` over a class query is resolved again at each read, and one read inside a
  filter is written at each read. Twelve such lets came to 1.1 million and 385,000 characters. Fixing that changes SQL,
  so it is a design of its own.

## The proof

- `SharedNodeWalksTest` and `FreeVarsTest` count the visits on sixty values, each reading the one before it twice.
- `LetSharingTest` plans forty lets that each read the one before it twice: joined, grouped, windowed and in a union, on
  DuckDB, H2 and SQLite. With one pass put back as it was, it fails on all three and names the cause.
- Every lane a PR runs, with no answer and no SQL pin moved.

## Tier and landing

Tier 2 (`core/`). One PR, with its review.
