# Pricing tenets: library architecture and execution (proposed 2026-12-24, not ruled)

They sit under `AGENTS.md` and the three signed pricing pages (`2026-12-20-pricing-v1-linear-rates.md`,
`2026-12-21-pricing-and-risk-architecture.md`, `2026-12-22-pricing-data-model.md`). They split the rules into two parts
so reviewers can check domain substitutability before debating SQL mechanics:

- **Part A (`L1`–`L11`) — Quantitative library architecture:** language-agnostic design tenets phrased around what can
  change without touching another layer, cited to public literature.
- **Part B (`E1`–`E7`) — Legend-lite / SQL execution:** how those layers compile, store history, refuse bad inputs,
  and run lean SQL, carrying forward the earlier `P1`–`P14` numbering so prior reviews stay traceable.

Each tenet has a question a reviewer can ask of a change. They are written as rules to hold work to, and several run
ahead of the code: "What the curve-fit series exercises" below says which are tested today and which nothing yet
builds.

## The naming triad: `MD~`, `MP~`, `MV~...@`

Structured names serve the edge (files, reports, QuantLib oracles, sensitivity labels). Inside hot SQL joins, keys stay
compact columns or integers (`E6` and `JOIN_KEYS.md`). A name is `<ROLE>~<TYPE>~<ASSET>~<CLASS>` and then one `@` for
each coordinate it is at: a quote or a parameter has one (`@5Y`); a realised value has as many as it is a function of
(the curve it is read from, then the date). In use today: `MD~` (quote files, `MD_QUOTE`). `MP~` and
`MV~` names are proposed, and no table or file holds one yet.

| Prefix | Meaning | Examples | Notes |
|---|---|---|---|
| **`MD~`** | **Market Data** — observed/quoted inputs | `MD~IR~USD~SOFR-SWAP@5Y`, `MD~FX~EURUSD~FWD-POINTS@3M`, `MD~VOL~USD~SOFR-SWAPTION@5Yx10Y` | Default frozen coordinate in risk unless overridden by a risk model (`L7`). |
| **`MP~`** | **Model Parameters** — fitted or supplied parameters of a model object | `MP~IR~USD_SOFR~ZERO@5Y`, `MP~IR~EURUSD~XCCY-SPREAD@1Y`, `MP~VOL~USD_SOFR~SABR-ALPHA@5Yx10Y` | Standard parameter prefix, keeping parameters cleanly distinct from realised values (`MV~`). |
| **`MV~...@`** | **Realised Model Values** — evaluated observable instances of a curve or surface at explicit `@` coordinates | `MV~IR~EUR~DF@USD_SOFR@2028-06-21`, `MV~FX~EURUSD~FWD@USD_SOFR@2028-06-21`, `MV~VOL~USD_SOFR~NORMVOL@5Yx10Y@0.04` | Two roles: (1) direct oracle testing of realised observables independent of trade payoffs, and (2) intermediate nodes in the 3-stage analytic risk chain. |

With `target|source` sensitivity names (for example `MV~...|MP~...` and `MP~...|MD~...`), the analytic chain is:

    ∂V/∂(MD~)  =  ∂V/∂(MV~) · ∂(MV~)/∂(MP~) · ∂(MP~)/∂(MD~)

- `MV~...|MP~...` isolates how a curve or surface parameterization/interpolation turns parameters into observables.
- `MP~...|MD~...` is the inverse Jacobian published across the Fitter Boundary.
- Under a risk model (`L7`), freezing an `MP~` group cuts the `MP~...|MD~...` link for that group and reports risk in
  `MP~` coordinates.

## Part A — Quantitative library architecture (`L1`–`L11`)

| # | Tenet | Reviewer's question | Sources (public & repo) |
|---|---|---|---|
| **L1** | **Contracts state legal terms, never models.** Payouts and schedules describe what is legally owed (dates, day counts, fixings, coupons, exercise rights, settlement, CSA) and carry no valuation date, curve name, vol model, or numerical method. | Can you price this contract under a different model (for example Black vs. SABR vs. short-rate/MC, or add CMS convexity) without editing its legal definition? | Ballabio (2021) Ch. 2 & 4; Savine & Andreasen (2021) Ch. 1; FINOS/ISDA CDM; data-model page |
| **L2** | **Pricers ask only for market observables (`MV~`).** Pricing code requests financial observables — discount factor, forward rate, implied vol / total variance, FX forward, survival probability — never how a curve or surface is parameterized, interpolated, extrapolated, or layered. Each interpolation method states which knots a point moves with, and a test checks it. | Can you change curve/vol interpolation, knot representation (zero vs. DF vs. forward), or layering without touching any pricing code? | Ballabio (2021) Ch. 3.1–3.2.4; v1 page; was `P9` |
| **L3** | **Benchmarks (`MD~`), fitters, and interpolators/parameterizations (`MP~`) vary independently.** Calibration separates three orthogonal axes: (a) benchmark selection (which `MD~` quotes anchor a curve/surface and their dependencies, in data); (b) fitting/solving methodology (sequential bootstrap, block Newton, regularized least-squares, constrained optimization); and (c) curve/surface parameterization & interpolation. | Can you change benchmark quotes in data without editing fitter or pricing code? Can you swap the solver without editing benchmarks, interpolation, or pricing? Can you change interpolation/layers without editing fitter or pricing? | Ballabio (2021) Ch. 3.2.3 (`PiecewiseYieldCurve<Traits, Interpolator, Bootstrap>`) |
| **L4** | **Calibration prices benchmarks through the book's own pricer.** A quoted benchmark is an ordinary contract rolled out and priced through the same legal expansion and `MV~` observables as traded books — never a parallel formula inside the fitter. The solver knows no instrument, and a fit that does not converge writes no curve and says why. | Does the fitter contain any instrument-pricing formula of its own, or could a benchmark price differently if booked as a trade? | Ballabio (2021) Ch. 3.2.3 & 5.1; Savine & Andreasen (2021), Andreasen's preface (one cash-flow language for everything traded); Ballabio (2024–2026) Ch. 15; was `P10` |
| **L5** | **Market and quoting conventions are explicit closed-list data. Nothing defaults.** Calendars, holidays, day counts (reading full accrual/reference periods), roll rules, fixing lags, and quoting conventions (par rate, clean price, normal vol, shifted-lognormal vol) are closed-list data. A value that can be stored and not priced is refused by name. | Does this formula make a choice (day count, quoting basis, calendar, collateral) that is not a column from a closed list? | Ballabio (2021) Ch. 5.1 & (2024–2026) Ch. 19; architecture page; was `P4` |
| **L6** | **Risk is an orthogonal operator across the Fitter Boundary.** Instruments implement no risk code. Valuation exposes sensitivities to `MV~`/`MP~`; the fitter publishes `∂(MP~)/∂(MD~)`; risk chains them by joins to factors that keep their name from day to day (`5Y` yesterday joins `5Y` today). Bumps are the check. | Can you switch or cross-check risk methods (exact/adjoint vs. central bump-refit-reprice) without touching instrument code? Would yesterday's 5Y and today's 5Y join as one factor? | Savine (2018) Intro; v1 & architecture pages; was `P7`–`P8` |
| **L7** | **Risk models are runtime data (what is frozen and what is bumped).** A derivative is only defined relative to a named `RISK_MODEL_ID` supplied as data: the model parameter groups (`MP~`) it holds fixed during a shock (breaking the refit link and reporting sensitivity in `MP~` coordinates). The rule for every other group is one rule, stated and not chosen: its market quote (`MD~`) is held fixed, and the fitter re-calibrates. The model that lists no group is the base one, named like any other, and no output is of an unnamed model. Every risk output records its `RISK_MODEL_ID`, and the same table governs both analytic Jacobian cuts and numerical bump-refit checks. | Can you switch between sticky-quote (`MD~` frozen) and sticky-parameter / backbone (`MP~` frozen) risk by changing data alone, with zero code changes? | Hagan et al. (2002); Bartlett (2006) |
| **L8** | **Prices are smooth and numerically stable, so derivatives are well-behaved.** Valuation functions, curve/surface interpolations, and numerical schemes avoid unnecessary kinks, discontinuities, and numerical noise so analytic and bumped sensitivities are stable and easy to compute. Discontinuous payoffs (digitals, barriers) use explicit, parameterized smoothing (such as tight call-spreads or fuzzy-logic smoothing) rather than unstable step functions; simulations reuse fixed seeds (common random numbers) across shocks; solver tolerances stay tight enough that risk does not amplify residual noise. | Does this formula, interpolation, or solver introduce a discontinuity, kink, or numerical noise that makes analytic or bumped derivatives unstable? Where a payoff is discontinuous, is its smoothing explicit and parameterized? | Savine (2018) Intro; Savine & Andreasen (2021) Part IV (smoothing / fuzzy logic) |
| **L9** | **Contract lifecycle, market snapshots, and scenarios are separate axes.** Historical fixings and contract versions (lifecycle), a market snapshot + valuation instant, and scenario shocks enter independently, so one contract representation serves valuation, cashflow/fixing inspection, dependency discovery, and scenario stress/VaR. | If you move the valuation instant, add a scenario shock, or inspect past fixings/cashflows, does the contract representation stay untouched? | Ballabio (2021) Ch. 4.3; Savine & Andreasen (2021) Ch. 3 & 6; data-model page; was `P3` |
| **L10** | **Currency, collateral (CSA), and multi-curve roles are explicit everywhere.** Every cashflow and value carries its currency and collateral context (never unitless numbers summed across currencies), and discounting vs. forecasting/projection curves are distinct bindings even when they point to the same curve. | Can a cross-currency or dual-curve trade silently mix currencies or conflate discounting with projection? | Ballabio (2021) Ch. 2.1.4 & 3.2.3; Ballabio (2024–2026) Ch. 16 & 23; Henrard (OpenGamma), *Multi-Curve Framework with Collateral*; architecture page |
| **L11** | **Financial truth is verified from outside the code.** Expected answers come from frozen QuantLib cases (with their script beside them) and model-independent identities: a quoted swap reprices to zero, put-call parity, trades sum to the book, knot locality, and analytic vs. central-bump parity under every `RISK_MODEL_ID`. | Would this test still pass if the code and its expected value were wrong in the same way? | v1 page (the QuantLib oracle and its frozen files); Ballabio (2024–2026) Ch. 27 (numerical Greeks, for the bump check); was `P12` |

### `L7` examples: selective Jacobian chaining vs. bump-refit

1. **FX risk (`FX_TODAY` default vs. `STICKY_SPOT_QUOTE`):**
   - *Default (`FX_TODAY` / `BASE`, `MP~FX~<CCY>~TODAY` frozen):* FX risk is to FX today, one convention per currency,
     reported as the reporting-currency equivalent notional per relative move. No curve is fitted again when FX
     moves, and no two-day spot-lag discounting term leaks into curve deltas.
   - *Alternative risk model (`STICKY_SPOT_QUOTE`, `MD~` spot quote bumped with forward points held):* bump the quoted
     spot rate while holding quoted additive FX forward points (`MD~`) fixed; the fitter re-solves the curve of the
     currency whose collateral it is not (`−Q/S` Jacobian coupling), adding the two-day spot-lag term to curve deltas.
2. **FX forward-point tenors vs. XCCY basis spread:**
   - *Risk model lists XCCY spread (`MP~` frozen):* spot moves with the fitted `MP~` XCCY basis spread held constant
     (no refit of that block), and tenor risk reports directly as sensitivity to the fitted `MP~` XCCY basis spread.
3. **ATM swaption normal vols (bp/day) vs. CEV/SABR backbone:**
   - *Default (`MD~` frozen):* bump rates while holding quoted ATM normal vol (`MD~`) fixed (sticky-normal-vol delta).
   - *Risk model lists backbone group (`MP~` frozen, for example SABR α, β, ρ, ν or CEV vol):* rates move while the
     `MP~` backbone stays fixed, so implied normal vol shifts along the backbone and rate delta captures that slope
     automatically (Hagan et al. 2002; Bartlett 2006); vega reports in the chosen vol coordinate.

## What the curve-fit series exercises

The series is the design `docs/designs/2026-12-23-curves-fitted-to-quotes.md` and its pull requests. "Tested" names the
check; "not built" means nothing in the tree does it yet, and the tenet is there to hold the work that will.

| Tenet | In the series | Where |
|---|---|---|
| `L1` | Tested | a quote's contract is rows of terms (`PR_QUOTE_RATE_PAYOUT`), with no curve, model or date in them; its dates are worked at each market's day |
| `L2` | Tested for the fit; in part for valuation (scenarios rebuild a stretch as a line: `LAYERS.md`, layer rule 4) | the equations read curves as weights on knots (`market_data::curves`); each method's knots are stated and tested in `projects/market-data` |
| `L3` | Tested | benchmarks are rows (`MD_CURVE_NODE`), the solver knows no instrument, and where a point sits is the node's own recipe (`KNOT_RULE`), which reads no instrument: a point can be a meeting date no contract ends on |
| `L4` | Tested, with one gap | `pricing::fit::equations` rolls a quote's contract through the library's own terms, periods and parts. Gap: the desk still books each quoted swap as a trade to check the fit through `pricing::results` |
| `L5` | Tested | `QUOTED`, `KNOT_RULE` and the curve kinds are closed lists; what is off a list is refused by name (`UNSUPPORTED_QUOTE`, `UNSUPPORTED_CURVE`, `UNPLACED_POINT`). Not yet a column: the conventions `pricing::quotes::payouts` fixes (one calendar and convention a quote, months only, no stubs) |
| `L6` | Tested | the Jacobian is the solver's, read by the desk's quote ladder; it is held to a refit of a quote moved, and to QuantLib's |
| `L7` | Not built | every number is of the base model (each quote held, the curves fitted again); no table or output carries a `RISK_MODEL_ID` |
| `L8` | In part | tolerances are fixed and tight (1e-12), and the Jacobian is checked against a refit. Found by it: with a point one day short of a term rate's end (an index's end-of-month rule), a quote moved points shorter than its own, and the Jacobian was no longer a triangle. Smoothing of payoffs and fixed seeds: nothing here needs them yet |
| `L9` | Tested | a quote's terms are stated once and dated per market; scenarios reuse the date work (`E5`) |
| `L10` | In part | every node names its collateral terms, and discounting and projection are separate bindings (EURIBOR 6M over ESTR is fitted together). FX forward points and cross-currency basis swaps set a curve under another currency's collateral, in one block with the curves they read; blocks are not yet solved in order |
| `L11` | Tested | `pricing/quantlib-fit.py` fits the same quotes with QuantLib's helpers and bootstrap; `PricingFitTest` holds each zero rate to it within 1e-9 (found 2e-13 on the pre-basis/FX/XCCY curve set) and the Jacobian within 1e-7 (found 2e-9 on the pre-basis/FX/XCCY curve set). Parity under more than one risk model: not built (`L7`) |
| `E1`–`E7` | Tested | the design's proof and "What it will not do"; `E7`'s refusal at planning time is a wish (`WISH_LIST.md`, 3) |

## Part B — Legend-lite / SQL execution (`E1`–`E7`)

| # | Tenet | Reviewer's question | Earlier # / Repo basis |
|---|---|---|---|
| **E1** | **One road, in Pure.** Every price, risk number, and fitted point is a Pure function in `projects/`, planned to SQL. A caller in any other language only asks for it. | Does any value in this change come from code outside a Pure function in `projects/`? | `P1`; architecture page |
| **E2** | **The database computes, loops included.** A fit's rounds are planned: a bounded `recurse`, or a number of statements fixed when the plan is made. Nothing decides to go round again while it runs. | After the plan is made, does any code choose a number, or how many times to loop? | `P2`; G4; curves-fitted page |
| **E3** | **Bitemporal facts, never overwritten.** Terms belong to a contract by version; a trade is a quantity of a contract; a model is bound by `MODEL_ID`; fixings are rows with when they reached us. | If this row changed tomorrow, would yesterday's valuation still give yesterday's answer? | `P3`; data-model page |
| **E4** | **Refuse by name, once, where the input is read.** No zero, dropped row, default curve, or duplicate key. Refusals can be listed (`WHY`) as well as raised. | Can a bad row change a total without a named refusal? | `P5`; v1 page |
| **E5** | **Dates once, rates per scenario.** What depends on dates alone (schedules, segments, weights, year fractions, date tuples) is computed once and shared by every market, scenario, and round of a fit. | Does the part that changes with a scenario or a round do date arithmetic? | `P6`; v1 page |
| **E6** | **Names at the edge, numbers in the joins.** One readable name per quote, fitted point, realised model value, and sensitivity (`MD~`, `MP~`, `MV~...@`, `target\|source`) for files, reports, and oracles. Inside a query, heavy joins use compact columns or numbers given once; a packed key states its range. | Does a large join compare a long composite string? Is a packed key's range written and refused beyond? | `P11`; `JOIN_KEYS.md` |
| **E7** | **Lean, measured, and explicit about dialects.** SQL size per database is pinned and only goes down. Each pull request records a fixed book's time. Each function states the databases it was run on, and "not run" for the rest; where a database cannot run it, it is refused by name. | Did a size pin rise? Is the time recorded? For each database not listed, is this refused by name? | `P13`–`P14`; v1 page (planning-time refusal is a wish) |

## Pure project boundary mapping

In C++ (QuantLib), `L1`–`L3` use virtual interfaces (`PricingEngine`, `Interpolator`, `Bootstrap`). In `legend-lite`
Pure, those seams map onto project boundaries, table contracts, and closed-enum dispatch:

| Project | Role under `L1`–`L11` | Key data & artifacts |
|---|---|---|
| `projects/market-data`: its tables | Market inputs, closed-list conventions, bindings, and risk model specs (`L3`, `L5`, `L7`, `L10`) | `MD~` quotes, `MD_CURVE`, `MD_CURVE_NODE` (the quote that sets each point, and the recipe for where the point sits), CSA/index bindings; `RISK_MODEL_ID` frozen-`MP~` lists (not built) |
| `projects/market-data`: its functions (`market_data::curves`, `market_data::solver`; a project of their own is left for later, `LAYERS.md`) | Observable functions, interpolators/layers, and instrument-agnostic solvers (`L2`, `L3`, `L8`) | `MP~` parameters, `MV~...@` observables (`factors`, `weights`, future `vol`), solvers & `∂(MP~)/∂(MD~)` |
| `projects/pricing` | Legal payout contracts, schedule roll-out, and valuation over observables (`L1`, `L4`, `L8`, `L9`) | Contracts/payouts, `pricing::periods`, `pricing::values`, `pricing::fit::equations` |
| a risk project (none yet; today `risk-core` holds valuations and scenarios, and the fit's Jacobian is `market_data::solver::jacobian`) | Orthogonal sensitivity chaining across the Fitter Boundary & `RISK_MODEL_ID` evaluation (`L6`, `L7`) | `∂V/∂(MV~) · ∂(MV~)/∂(MP~) · ∂(MP~)/∂(MD~)`, selective Jacobian cuts, bump-refit check |

## Public references

- **Ballabio, L. (2021).** *Implementing QuantLib.* Leanpub. (Ch. 2 `Instrument` & `PricingEngine`, Ch. 3 `PiecewiseYieldCurve<Traits, Interpolator, Bootstrap>`, `RateHelper` & `ZeroSpreadedTermStructure`, Ch. 4 `Coupon` & `FloatingRateCouponPricer`, Ch. 5 `CalibrationHelper`.)
- **Ballabio, L. (2024–2026).** *A QuantLib Guide.* Leanpub. (Ch. 13–19 interest-rate term structures: Ch. 15 curve bootstrapping, Ch. 16 cross-currency curve bootstrapping, Ch. 19 dangerous day-count conventions; Ch. 23 cross-currency swaps; Ch. 27 numerical Greeks.)
- **Savine, A. (2018).** *Modern Computational Finance: AAD and Parallel Simulations.* Wiley. (Intro: risk as primary output, AAD/Jacobians.)
- **Savine, A. & Andreasen, J. (2021).** *Modern Computational Finance: Scripting for Derivatives and xVA.* Wiley. (Andreasen's preface on one cash-flow scripting language, Ch. 3 visitors, Ch. 6 past evaluator, Part IV fuzzy logic and risk sensitivities: Ch. 16–22.)
- **Henrard, M. (OpenGamma).** *Multi-Curve Framework with Collateral.* (Discounting by collateral, and curves found together.)
- **Hagan, P., Kumar, D., Lesniewski, A. & Woodward, D. (2002)**, "Managing Smile Risk", *Wilmott Magazine*; and **Bartlett, B. (2006)**, "Hedging Under SABR Model", *Wilmott Magazine*. (Backbone-adjusted delta under frozen stochastic-vol parameters.)
- **FINOS / ISDA Common Domain Model (CDM).** Payout decomposition (cited in `2026-12-21-pricing-and-risk-architecture.md`).
