# The nested-JSON trial (a throwaway build, 2026-12-24; not for merging)

The design's step 3, tried on the parked model-to-model build's base. `SourceQueries-nested-2026-12-24.java` is
`core/src/main/java/com/legend/resolver/SourceQueries.java` as the trial had it; `tracked-nested-2026-12-24.patch` is
its change to the files that were there already. `probe-nested-json/` is the 22 cases: `j.pure` the model and services
legend-engine ran, `lite.pure` and `ZzNest2Test.java` the same on lite, `gen.py` and `mkjava.py` what wrote them,
`engine.txt` legend-engine's answers, `lite-trial.txt` the trial's, `lite-pr490.txt` main's with #490, `lite-next.txt`
those of the unpushed branch `climb-next`, and `dump/` legend-engine's expected and actual JSON, a pair a case.

The trial agrees with legend-engine on 19 of the 22; the design's page says what the other three are.
