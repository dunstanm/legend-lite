# 2026-12-24: the reference lane re-blessed, an execution environment's `get`

`meta::legend::service::get` (by key; by master key and subkey) and `from(T[m], SingleExecutionParameters[1])` are
platform functions now, so three of upstream's bodies are no longer ours: `engine.extensions.undeclared` 45 to 42.
Their class, `SingleExecutionParameters`, comes into the prelude with two bodies of its own. Its constraint types. Its
`rebuildRuntime` does not: it calls `mergeRuntimes` and `getRuntimeWithModelQueryConnection`, which lite does not have,
and only `runtimeComponents` reads it, which lite refuses by name.

So `our functions` 16,713 to 16,712 (three gone, two new), `our bodies typed` 17,818 to 17,816 (three gone, one new),
`our bodies FAILED` 940 to 941 (`rebuildRuntime`), `ours only` 4,677 to 4,676. No other line moved.
