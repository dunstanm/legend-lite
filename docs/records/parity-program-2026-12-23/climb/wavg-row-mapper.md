# The weighted average's row mapper under its own package (1 test)

`VG_WavgRate` called `meta::pure::functions::math::mathUtility::wavgRowMapper`. The function is
`meta::pure::functions::math::wavgUtility::wavgRowMapper`; legend-engine drops a platform package and matches the simple
name, so it ran there, and lite refuses the path, as Pure does. The generator (`scripts/corpus/emit.py`) now writes each
pair mapper under its own package. Lite's refusal stays in the `lite`
and `pure` editions; the `engine` edition accepts the path as legend-engine does (register row
`function-package-not-its-own`, `PlatformPathEditionTest`): where nothing is declared at a path whose package holds a
registered platform function, the call is of the path's last name.
