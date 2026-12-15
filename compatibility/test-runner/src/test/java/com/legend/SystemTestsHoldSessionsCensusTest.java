// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend;

import java.util.HashMap;
import java.util.Map;

/**
 * THE TESTS THAT STILL HOLD JDBC, OVER THE WHOLE SYSTEM: the core's {@link TestsHoldSessionsCensusTest} counts the
 * core's, PCT's and the corpus's test trees (its target declares them); the test runner's and compatibility's are
 * counted here, as every guard row that names their files is (step 9's S6, 2026-11-30). This subclass adds their
 * pins and inherits the check, run by compatibility's guard target over the system's sources.
 */
class SystemTestsHoldSessionsCensusTest extends TestsHoldSessionsCensusTest {

    /** The test runner's and compatibility's test files that still hold JDBC. Only falls. Measured 2026-12-15 with
     *  the first move: the test runner's 31 to 8, compatibility's 35 to 10; the second (the tests that opened the
     *  platform's engine by its JDBC URL): 7 and 9; the third (a case's own transaction): 6 and 9; the
     *  delivery fixtures' family, a session where the fixtures handed out a connection: 6 and 6; the Pure API's
     *  host rows read through the session: 6 and 5; the ninth move (a frame's table made through the fixture, a
     *  storeless run on the platform's session; the assert-error test and the Postgres delivery matrix): 4 and 3;
     *  the tenth move (the program helpers' transition overloads gone, Program and EdgeProgram): 3 and 2. */
    private static final Map<String, Integer> HOLDING = Map.of(
            "test-runner/src/test", 3,
            "compatibility/test-runner/src/test", 2);

    @Override
    Map<String, Integer> holding() {
        Map<String, Integer> all = new HashMap<>(super.holding());
        all.putAll(HOLDING);
        return all;
    }
}
