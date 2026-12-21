# Compile-time reverse-mode differentiation (`vjp`): design note from prototype (2026-12-21)

**Signed off:** Not yet signed off. Prototype design note for early discussion on PR #404.

This note summarises what we built and measured in a local prototype of compile-time reverse-mode differentiation
(`meta::legend::lite::vjp` and `diff`), including a prototype analytic curve-risk query written as two `vjp` stages
separated by sums. It is meant to answer the open question in PR #404's spike record ("whether lite should derive deltas
itself") without delaying Phases 1 and 2.

## The problem

PR #404 computes exact first-order sensitivities by the chain rule, written out by hand per product: Spike 3's linear
rates book needed 64,000 characters of hand-written delta expressions before adding options, cross-currency swaps, or
volatility models, and our curve-fit spike needed a separate hand-written 9-branch `SENS_EXPR` for its analytic
Jacobian. Every new payout kind, interpolation rule, or model adds a second formula that has to be kept in step with
the pricer.

Bumped scenarios avoid the second formula, but scale with the number of inputs: Spike 3 needed 72 repricings for 36
central knot deltas, and multi-date risk multiplies dates by directions by cashflows (a 60-day run over 123 directions
and 28,000 cashflows reaches about 200 million rows).

## The rulings it rests on

- Tenets 1 and 2: the database computes every primal value and derivative; Java only rewrites the typed tree when the
  query is planned.
- Fold rule (2026-11-26): the compiler does not compare `Float` or `Decimal` literals in Java.
- Determinism (G10) and judge parity (G2): scratch columns use the first `__adK_` prefix absent from the input schema,
  with no static counter; every database computes the same derivatives.
- Owner note on PR #96: differentiation is allowed in principle as a language feature, and needs its own design,
  semantics register row, and sign-off before moving `LITE_SURFACE` or catalog ratchets.

## The approach

### One relational operator (`vjp`), drop scalar `diff`

Two forms over a relation:

- `rel->vjp(~val: r | expr, ~wrt)` appends the primal column `val` and one `d_<col>` column per named numeric input
  column (`~wrt` is a single column or a column array `~[a, b, ...]`).
- `rel->vjp(~val: r | expr, ~wrt, ~seed)` multiplies each gradient column by a numeric seed column from the input
  relation so two stages chain across a `groupBy`.

The prototype also built a scalar `diff({x | expr}, point)` form. Our audit found it exponential in nesting depth and
unused by any pricing code, so we propose dropping `diff`.

### Compiler rewrite at Phase G 1/2 (`UserCallInliner` -> `ReverseModeAd`)

Because `vjp` runs after user-function inlining, it differentiates through ordinary Pure user functions without
derivative annotations or a hand-maintained derivative table. The rewrite records a hash-consed Wengert tape of the
expression, stages reused, transcendental, condition, and `erf`-argument nodes as level-grouped forward `extend`
columns (`__adK_vN`), emits the reverse-mode sweep into backward adjoint columns (`__adK_bN`), computes `val` and
`d_<col>`, and projects away every `__adK_*` column.

### Cross-row curve risk as a cascade of sums (`cashflowKnotRisk`)

Per-row `vjp` does not cross joins, windows, or aggregates. In the prototype, curve-knot risk handles cross-row
dependencies explicitly with two `vjp` stages separated by `groupBy`:

1. Join live cashflows to the discount factors they read (`pay`, and `start`/`end` for floating coupons), then run
   `vjp` over the ordinary `couponPvKernel` with respect to `(dfPay, dfStart, dfEnd)`.
2. Stack the three derivative terms by `(modelId, scenarioId, tradeId, ccy, csa, curveId, date)` and sum them into a
   seed weight `w`.
3. Join those `(curve, date, w)` rows to the curve's layer segments, run seeded `vjp(..., ~w)` over the interpolation
   kernel with respect to the segment's knot rates, and sum by `(modelId, scenarioId, tradeId, ccy, csa, curveId,
   layerId, knotDate)`.

That produces the same 3-step adjoint graph as Spike 3's hand-written exact deltas, derived from the pricer's own Pure
kernels. Adding a new coupon type or interpolation stencil changes the kernel once, not a separate delta expression.

### Shared prerequisite with Spike 4 (`erf`)

Row-level scalar sharing (lifting repeated or expanding row-level expressions into a derived table `FROM (SELECT ...,
<expr> AS __v0 FROM src) t`) is needed for both Spike 4's `erf(expr)` and `vjp`. With general row-level scalar sharing
in lowering, the prototype's `__ad` column-prefix hook in `Fold.java` can be removed, and `erf`'s own repeated
subexpressions stop multiplying SQL size on Snowflake and Databricks.

## Prototype measurements and audit findings

What worked in the prototype (tested on DuckDB, H2, and SQLite; compiled across all nine dialects; 115 Bazel targets
passed on the prototype branch):

- 40 scalar cases matched reference derivatives.
- Hagan normal SABR (`sabrNormalVol`) matched finite differences across all 7 inputs within `1e-9`, at the money and
  on both sides of the Taylor seams; SABR with Bachelier matched within `1.6e-8`.
- `cashflowKnotRisk` matched central 1bp bumped key-rate DV01 across `LOG_LINEAR_DF`, `LINEAR_ZERO`, `LINEAR_DF`,
  layered curves, and 3-knot segments.
- Runtime is flat in the number of differentiated inputs: a 32-input log-sum-exp ran in `0.031 s` against `0.48 s` for
  33 bumped copies. On the 7-quote SABR slice, the derived query is `102 KB` of SQL against `13 KB` for the value
  (`0.70 s` derived against `0.25 s` bumped; all 7 inputs is `314 KB`). Derived and bumped break even near 10,000
  quotes, and at 100,000 quotes derived is about 2.2x faster.

Five defects found by our independent review (2026-12-03), all to be fixed before any upstream PR:

1. Scalar `diff` is exponential: a step reading its argument three times grew from `1.1 KB` (depth 1) to `92.7 KB`
   (depth 2) and ran out of compiler memory at `7.9 GB` (depth 3). Fix: drop `diff`.
2. Unmemoised walks and broken `let` sharing: compile time grew exponentially with depth (`0.013 s` at depth 4 to
   `42.6 s` at depth 8 for `16.5 KB` of SQL), and `let`s inside a `vjp` lambda broke identity-based tape sharing
   because constants were not hash-consed. Fix: memoise AST walks and hash-cons constants structurally.
3. Branch guards leaked on partial derivatives: `if($r.k > 0.0, |$r.x * log($r.k), |0.0)` succeeded under `extend`
   and raised a logarithm domain error under `vjp`, because the emitted `d_x` multiplied `CASE WHEN k > 0 THEN 1.0
   ELSE 0.0 END` by an unguarded `ln(k)`. A guarded `1/k` gave `NaN` at `k = 0`. Fix: keep every partial-derivative
   factor inside its branch guard (or read guarded forward tape columns).
4. Empty (`[0..1]`) primal yielded `0.0` gradients instead of empty (for example, `if(x > 0, |x * x, |[])` at `x = -1`
   returned `y = null`, `d_x = -0.0`). Fix: propagate empty primals to empty gradients.
5. Fold-rule violation, `Fold.java` prefix hook, and missing kink specification: the prototype compared `Float`
   literals in Java (`isZero`, `isOne`, `isTwo`), added an `__ad` prefix check in `Fold.java` to isolate `erf`
   arguments, promoted `Integer`/`Decimal` silently to `Float`, and left kink rules undocumented (`abs'(0)`, `max`/`min`
   ties, `floor`/`round`/`sign` = 0, taken-branch derivatives). Fix: remove Java `Float` comparisons, replace the
   `Fold` hook with general row-level scalar sharing, and state every edge rule in the semantics register row.

## What it will not do

- It does not differentiate automatically through joins, windows (`lag`/`lead`), `groupBy`, or `recurse`. Cross-row
  curve risk uses explicit `groupBy` plus seeded `vjp`; full backtest back-propagation through `lag` is out of scope.
- It does not compute second derivatives (gamma and cross-gamma remain bumped or bump-over-delta).
- It does not block PR #404 Phases 1 or 2.

## The proof

Before any upstream implementation lands:

- Linear compile-time and SQL-size regression checks for deep `let`-chained expressions (depths 1 to 12), with no
  exponential blow-up in AST nodes or planner time.
- Edge-case tests across DuckDB, H2, and SQLite for guarded domain errors (`log(k)` at `k <= 0`, `1/k` at `k = 0`),
  empty propagation, `Integer`/`Decimal` inputs, and every kink rule listed in the register row.
- Multi-dialect parity against Richardson central finite differences, including `erf` on Snowflake and Databricks once
  row-level scalar sharing lands.
- Pricing parity: derived `cashflowKnotRisk` against Spike 3's hand-written exact deltas and QuantLib; derived Black,
  Bachelier, and SABR Greeks against QuantLib.

## Tier and landing

Tier 2: language feature on `LITE_SURFACE` with a new semantics register row and catalog ratchet moves, requiring owner
sign-off. Suggested landing order:

1. Row-level scalar sharing in lowering (shared prerequisite with #107 / `erf`).
2. Design and register-row sign-off for `vjp` (with the five prototype fixes specified).
3. Standalone compiler PR adding `vjp` with no pricing code and no `diff`.
4. Pricing adoption PRs (option Greeks, SABR slice Jacobian, and `cashflowKnotRisk`).
