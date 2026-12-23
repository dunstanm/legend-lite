# The climb: one entry a cause fixed (from 2026-12-23)

The design: `docs/designs/2026-12-23-parity-program.md`. Each entry says what the rows named, what was wrong, what
changed, and how the rows moved on DuckDB. The counts are the rows' own (`bazel run //scripts/corpus:parity`); none is
a pin.

## 1. A service whose query takes a parameter (171 tests)

**What the rows named.** 171 tests refused with "no class admits the body": every stress service whose query declares
a parameter, but one.

**What was wrong.** The service test runner wrote each of the test's values as a `let`, and then ran the whole
parameterised lambda after them, as a value. The query's body never ran, and the test door refused a lambda as an
answer.

**What changed.**

- The runner binds a test's values as the edge binds an execute request's
  (`com.legend.edge.ExecuteInputs.boundParameters`): each parameter the query declares becomes a `let` of its value,
  ahead of the body, and the body runs. The Deephaven stress cases held a copy of the same binding; they share the
  runner's now.
- That binding refused every parameter given no value. Legend-engine refuses only one that must have a value: its
  plan's validation (`FunctionParametersParametersValidation`, at the pin) reads `lowerBound > 0`. Lite's own plan
  road already has that rule (`exec.PlanParameters.check`). The edge's binding now has it too: a parameter that may be
  empty and is given no value is empty, of its declared type. So an execute request at legend-engine's door that
  leaves out an optional parameter now runs, where lite refused it and legend-engine does not.
- The model's compile already refuses a test that leaves out a required parameter, as legend-engine's does.

**How the rows moved.** 167 of the 171 are now `same`. The other 4 are refused for another cause: a StrictTime
property over a column lite reads as text. No test left `same`.

    before: features in scope 148: right in lite 112, refused 31, wrong 5; tests 6283: same 5813, refused 405, wrong 65
    after:  features in scope 148: right in lite 116, refused 27, wrong 5; tests 6283: same 5980, refused 238, wrong 65

**Tests.** `ServiceTestParametersTest` (a value given, an optional and a list parameter given and not given, a
required one left out, a value for no parameter), on every lane; `ExecuteInputsTest` (the edge's rule).
