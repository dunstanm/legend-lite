# Three kinds of thing, in two projects today: the splits left for later (2026-12-27)

This note sits beside `docs/designs/2026-12-23-curves-fitted-to-quotes.md` (decided, 1). It asks for nothing. It says
what the design chose not to split, why, and what would make each split worth its cost.

## The three kinds

| Kind | What it is | Keyed by | Where it is today |
|---|---|---|---|
| What the market says | quotes, their snapshots, fixings, the conventions that say what a quote means | `MARKET_ID`, or nothing | `market-data`; a quote's conventions in `pricing` |
| What a product is | a contract's payouts, its schedule and cashflows, whatever values them | the contract | `pricing` (the architecture page's step 1, "resolve") |
| A model | curves and surfaces, how each is read, their fitters, and the methods that value (sums today; closed forms, trees and simulation by the architecture page's tiers) | `MODEL_ID` | curve tables, the curve reader and the solver in `market-data`; the fit's equations and `pricing::valued` in `pricing` |

## What the design does, and why no project is added

- **A curve is read where it is kept.** The curve reader and the solver are in `market-data`, beside the knots and the
  nodes. So anything that reads `market-data` reads a curve: `risk-core` does already, and four projects that keep
  curves of their own as stored points could (`product-pricing`, `risk-core`, `funding-core` with `liquidity-view`,
  and `core-fx`'s forward rows).
- **A project of its own for them was built first (#559) and withdrawn.** It had one caller. A project is a store, a
  place in every lane and a boundary that is dear to move, since a function's project is part of its name.
- **In one project the layering is unchecked, not absent.** Nothing stops the solver from learning an instrument but a
  reader's care. Each kind keeps a package of its own (`market_data::curves`, `market_data::solver`, `pricing::fit`),
  so a later split is a rename and not a rewrite.

## The two splits, and what would ask for each

1. **The model out of `market-data`.** Then `market-data` is what the market says and nothing keyed by `MODEL_ID`:
   `MD_CURVE`, `MD_CURVE_KNOT`, `MD_CURVE_NODE`, the bindings, the reader, the solver and the fit's working tables
   move together. Worth it when a model's tables need a life of their own (who may change them, how long they are
   kept), or when a second kind of model arrives with its own fitter: a volatility surface.
2. **`pricing` into products and engines,** along the architecture page's line between step 1 (dates only) and step 3
   (rates). A product is then its legal cashflows and nothing of a model; `pricing::valued` is one engine among
   several, and the same cashflows are valued on known fixings, on a tree or on simulated paths. The fit needs the
   same seam already (the design's decided, 3: a contract's expansion asked without a trade). Worth it when a second
   engine arrives, or when something that is not a pricer wants a contract's cashflows.

## What either split must keep

- **No cycle.** `pricing` reads `risk-core` today. A model project that `risk-core` reads may not read `risk-core`.
- **One connection reaches a fit's tables and what it prices,** as `pricing::Store` including `market-data`'s gives
  today.

## Proposed: the layers kept apart before they are split (not built)

A split costs a project. Keeping the layers apart costs a rule, a name and a small test, and makes the split a rename
when it comes. Nothing below is in the prototype; it is put here so it can be ruled once and built once.

### Five rules, each with the question a reviewer asks

Written as the six tenets are, so a person or a review bot can hold a change to them. Cited as "layer rule N".

1. **Market data is what the market says.** A quote, a fixing, a snapshot, a convention. *Test:* is `MODEL_ID` in this
   table's key, or would a row change on a day no market moved? Then it is a model's.
2. **A model reads the market and knows no instrument.** Curves, surfaces, their readers, the solver. *Test:* does
   this function or table name a trade, a contract, a payout or a leg?
3. **A product is its cashflows and knows no model.** Terms, schedules, what is paid when and on what index. *Test:*
   would this answer change if the curve model did? Then it is an engine's.
4. **An engine asks a model for values and what they move with, never for its shape.** *Test:* does this name an
   interpolation method, a stretch or a layer? The shape then lives in two places, and a new method must be taught
   to both. (Measured: `pricing::scenarios::worth` rebuilds a stretch as a line. A prototype of a curve read by
   parabolas needed no change to the fit, which asks for values and weights, and one to that function.)
5. **Reads go one way:** market data, then models and products beside each other, then engines and fitters. *Test:*
   does anything in a lower layer name something in a higher one?

### Names that say the layer

| Layer | Functions | Tables | At a split |
|---|---|---|---|
| market data | none today | `MD_` | stays |
| model, kept in `market-data` | `market_data::model::…` (today `market_data::curves`, `::solver`, `::fit`, `::days`) | `MD_MP_` (today `MD_CURVE`, `MD_CURVE_KNOT`, `MD_CURVE_NODE`, the two bindings, `MD_FIT_*`) | `market_model::…`, `MP_` |
| product, kept in `pricing` | `pricing::product::…` (today `terms`, `trades`, `flows`, `quotes`, `periods`, `days`, `codes`) | `PR_` | `product::…` |
| engine | `pricing::engine::…` (today `markets`, `rates`, `legs`, `scenarios`, `fit`, and `valued` with what is asked of it) | none of its own | stays `pricing::…` |

- `MP` is the role the quote names already give a fitted parameter (`MP~IR~USD_SOFR~ZERO@5Y`), so a table and the
  names in it agree.
- **Recommended: no rename now.** Four of the `MD_` tables and all of `pricing`'s packages are signed
  names in use. Introducing `MD_MP_`, `market_data::model::`, `pricing::product::`, and `pricing::engine::` now and
  then the project prefix at a split renames each signed table and package twice. Prefer keeping the existing names and
  enforcing the layer boundary via `projects/LAYERS.tsv` + `layers_test.py` below, which needs no rename at all.

### A test that needs no rename

`projects/contract_test.py` already reads the projects' files and fails on a broken contract. One more of its kind,
`layers_test.py`, with a ledger beside it (`projects/LAYERS.tsv`: each table and each package of `market-data` and
`pricing`, and its layer):

- **Everything is on the ledger.** A new table or package with no layer fails, so the question is asked when it is
  added and not at a split.
- **The key says the layer.** A `market-data` table has `MODEL_ID` in its key exactly when the ledger calls it a
  model's.
- **Reads go one way.** A function names no package of a higher layer, and a model's function names no `PR_` or `TC_`
  table.
- **Known crossings are listed, and the list only shrinks.** Known today: `pricing::periods::dated` discounts every
  coupon into `ANNUITY = exp(-LOG) * YEARS` (not only overnight splits); `pricing::periods::{reads,parts}` compute rate
  sensitivities and discount-factor-weighted parts; `pricing::terms::payouts` and `pricing::flows::bound` bind
  `DISCOUNT`/`PROJECTION` curve IDs; and `pricing::scenarios::worth` rebuilds a stretch as a line (layer rule 4).

It reads text and runs in a second. It does not prove a function's meaning, only what it names; rules 3 and 4 stay a
reviewer's.
