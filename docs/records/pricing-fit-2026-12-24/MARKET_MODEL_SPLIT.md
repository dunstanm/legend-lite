# `projects/market-model`: split now, or stay on the 8 ruled folders to start? (2026-12-26)

This note sits beside `docs/designs/2026-12-23-curves-fitted-to-quotes.md` (Question 6) and `TENETS.md` (`L2`, `L3`).
It is proposed, not ruled.

## The question

`docs/designs/2026-12-21-pricing-and-risk-architecture.md` ruled 8 project folders: `core-calendar`, `core-fx`,
`core-book`, `market-data`, `risk-core`, `trade-capture`, `pricing`, and `product-pricing`. `market-model` is not
among them.

Should curve evaluation and the generic solver move into a new 9th project `projects/market-model` now (**#559**), or
start inside `projects/pricing` (`pricing::markets::*`, `pricing::solver::*`, `pricing::fit::*`) and split out once
another project reads it?

## Side by side

| Dimension | Option A: `projects/market-model` now (#559) | Option B: inside `projects/pricing` to start (8 ruled folders) |
|---|---|---|
| **Mechanical `L2`/`L3` wall** | `bazel test //projects:market-model_test` (`PROJECT_DEPS`: `market-data` only) proves at compile time that curves and the solver cannot read trades, payouts, or `risk-core` (`projects/CONTRACT.md`), matching the three-layer architecture (`market-data` → `market-model` → `pricing`). | Relies on internal package naming (`pricing::solver` must not call `pricing::terms`), checked by review until split out. |
| **Project graph & CI footprint** | Adds a 9th folder outside the 8 ruled in `2026-12-21-pricing-and-risk-architecture.md`, edits `projects/BUILD.bazel` and all four CI shard maps, and currently has one caller (`pricing`). | Stays on the 8 ruled folders, removes #559, and leaves `projects/BUILD.bazel` and the CI shard maps unchanged. |
| **Rebase churn while v1 evolves** | Moving `pricing::markets::*` out of `pricing/model.pure` conflicts whenever v1 changes `pricing/model.pure` (seen with #550, #551, and #564). | Keeps Phase 2 (`2026-12-21-pricing-and-risk-architecture.md`) additions inside `pricing/model.pure`, reducing conflicts against edits to existing `pricing::markets::*` functions. |
| **Working tables (`MM_FIT_*`)** | Statement-per-round execution (one statement a round, for databases whose recursion takes no aggregates; `WISH_LIST.md` wish 1) holds state in working tables between statements. | Same: statement-per-round execution holds state in working tables between statements either way. |
| **Function parameters & #692** | `market-model` cannot import `pricing`, so a residual-taking solver there needs a concrete-typed function parameter passed from `pricing`. The protocol block **#692** addresses applies to *any* function-typed parameter in a served project; `#692` does not build or promise a solver, and generic (`<T|m>`) higher-order functions remain refused, but it would let a concrete-typed residual callback be tried (draft **#560** tries this). | `pricing::solver` could call `pricing::fit` directly within the same project without a function parameter, though separating the solver from any one instrument form (such as `LINEAR_DF` curves, see `MD_CURVE.INTERP_METHOD` in `projects/market-data/store.pure` and `2026-12-20-pricing-v1-linear-rates.md`, or Phase 3 volatility surfaces in `2026-12-21-pricing-and-risk-architecture.md`) still uses a function parameter, which meets the same protocol block without `#692`. |
| **Cost of splitting later** | Already split; future consumers depend on `market-model` directly. | Requires a later move (equivalent to #559) once a second consumer project exists (for example, `risk-core` reading realised `MV~` observables defined in `TENETS.md`'s naming triad, or a standalone FX/vol project), incurring the rebase and shard-map edits at that time. |

## For the user to rule (design Question 6)

- **Option A — split now (#559):** keep `projects/market-model` as a 9th project so Bazel enforces `L2`/`L3` from the
  start, accepting the extra project folder, shard-map edits, and rebase touches while `pricing/model.pure` evolves.
- **Option B — keep the 8 ruled folders to start:** keep `pricing::markets::*` and `pricing::solver::*` inside
  `projects/pricing` to stay on `2026-12-21-pricing-and-risk-architecture.md`'s 8 folders with fewer v1 rebase
  conflicts, accepting review-only `L2`/`L3` separation until a second project reads it and the split is done later.
