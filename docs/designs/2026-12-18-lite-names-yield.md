# A name lite invented yields to a user's own function (2026-12-18)

**Signed off:** the user, 2026-12-18: "6 - fix" (asked: "A user's own function named `ema`. Lite's version can take
the call instead of the user's; the same is true today of lite's ten other invented names on `main`. Fix that first in
its own small pull request (three lines, already probed, needs a one-page design from you), or land `ema` now with the
limit written down? Recommended: fix first.")

## The problem

Lite adds ten functions of its own to Pure's bare names, in the package `meta::legend::lite::` (`hasSameElements`,
`navigate` and the rest: `Pure.LITE_SURFACE`; `ema` is the eleventh, with PR #337). A program may call them by their
bare names.

A user's program may hold a function of the same name. Upstream has no such platform function, so in legend-pure and
legend-engine a bare call there is the user's function, always. In lite it is not always:

- a bare call's candidates are the functions the caller's scope sees (its package, its imports) **and** the platform's
  functions of that name, pooled (`NameResolver.decide`: "the platform prelude JOINS the union rather than being
  shadowed"). That pooling is right for upstream's own platform names, where upstream pools too;
- between a user's function and a native that both fit the call, the native wins unless the two signatures are the
  same letter for letter (`InferenceKernel.resolveOverload`, the native-over-module tie-break).

Shown by run (the review of PR #337, 2026-12-18): on `main` a user's `app::hasSameElements(a:Any[*], b:Any[*]):
Boolean[1] { false }` called bare answers `true`, lite's answer. With PR #337's `ema` and a user's
`app::ema(values:Number[*], alpha:Float[1]):Float[0..1]` in scope, a bare `ema([1.0, 2.0], 0.5)` is lite's native and
is refused; in a window it answers lite's fold, 9.5, where the user's function answers 10.0. A program upstream
compiles means something else in lite: the upstream-fidelity tenet's defect, with no register row.

## The rulings it rests on

The upstream-fidelity tenet (`docs/decisions/upstream-fidelity-tenet.md`): a program means what legend-pure says, and
a divergence that is not a row is a defect. This removes one; it adds no row and changes no ruling.

## The approach

**A name lite invented never joins a function the caller's scope already sees.** In `NameResolver.decide`, where the
platform's tiers are merged into a bare call whose own tiers (the package, the imports, the core group) found a
function, a tier in `meta::legend::lite::` is left out. One `if`; no new mechanism:

- a bare call with no function of that name in scope is lite's, as today;
- a bare call with a function of that name in scope is that function, whatever its signature: if its signature does
  not fit the call, that is the type error upstream gives;
- lite's function is still reachable from such a scope by its full name (`meta::legend::lite::hasSameElements(...)`);
- upstream's own platform names pool as they do today (upstream pools them).

## What it will not do

- Change the native-over-module tie-break (it stays for upstream's names, where a module copy of a platform function
  ties with its native).
- Rename any of lite's functions.
- Change any program that holds no function named as one of lite's: only a program that both declares (or imports) a
  function with one of lite's names and calls that name bare changes, and it changes to upstream's meaning.

## The proof

- `compiler/LiteNamesYieldTest`, run on DuckDB, where the user's function answers `false` for two lists lite's answers
  `true` for: the user's own package under three signatures, through an import, a signature that does not fit (a
  compile error, never lite's answer), lite's by its full name from the same scope, and a scope with no such function
  (lite's, as before). Each of the first four was lite's answer before the change.
- The same cases for `ema`, with PR #337.
- The draft PR's CI: the corpus, the PCT suites and the stress suites, which hold every program that could depend on
  the pooling.

## Tier and landing

Tier 3 (`core/`). One PR: the fix, its test and this page. Nothing but the per-push lanes is needed. PR #337 (`ema`)
lands after it, with the same cases for `ema`.
