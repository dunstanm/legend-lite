# function-package-not-its-own

| id | kind | legend-pure / legend-engine | lite | why, decided by | evidence | owner |
|---|---|---|---|---|---|---|
| function-package-not-its-own | outcome (a function called by a path that is not its own; PROPOSED 2026-12-24, waits on the owner's word) | legend-engine drops a platform package from the path and matches the function by its simple name, so `meta::pure::functions::math::mathUtility::wavgRowMapper($x.v, $x.w)` finds `meta::pure::functions::math::wavgUtility::wavgRowMapper`; legend-pure looks a path up as written, and finds no such function | lite refuses it by name, as legend-pure does ("unknown function") | lite follows Pure: a path names one function, and a wrong package read past could name another of the same simple name | `CompileContext.extractMetaFunctionName` (legend-engine 4.145.0); the stress corpus's `VG_WavgRate` wrote the wrong package until 2026-12-24 and ran on legend-engine | |
