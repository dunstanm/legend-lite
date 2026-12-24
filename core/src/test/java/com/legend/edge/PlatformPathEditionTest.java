// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.edge;

import com.legend.exec.Sessions;
import com.legend.testbackend.StorelessRuntime;
import com.legend.testing.EdgeDoors;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A platform function called under a platform package that is not its own: legend-engine's edition finds it by its last
 *  name, as legend-engine does; lite's and legend-pure's refuse the path, as legend-pure does. */
class PlatformPathEditionTest {

    private static String answer(Lean.Door door, String query) {
        var backend = LaneFloor.backend();
        try (Sessions.Session on = backend.openSession(door.opens())) {
            return Lean.runAt(StorelessRuntime.with("", backend.type()), query, StorelessRuntime.RUNTIME, on, door).rows()
                    .toString();
        }
    }

    private static void refused(Lean.Door door, String query, String path) {
        RuntimeException refusal = assertThrows(RuntimeException.class, () -> answer(door, query), query);
        assertTrue(refusal.getMessage().contains("unknown function '" + path + "'"), refusal.getMessage());
    }

    @Test
    @DisplayName("a function, and a form of the language, under another platform package")
    void underAnotherPackage() {
        for (var asked : Map.of(
                "|meta::pure::functions::string::abs(-1)", "meta::pure::functions::string::abs",
                "|[1, 2]->meta::pure::functions::math::map(x|$x + 1)", "meta::pure::functions::math::map").entrySet()) {
            String own = asked.getKey().replace("string::abs", "math::abs").replace("math::map", "collection::map");
            assertEquals(answer(EdgeDoors.ENGINE, own), answer(EdgeDoors.ENGINE, asked.getKey()), asked.getKey());
            refused(Lean.Door.LITE, asked.getKey(), asked.getValue());
            refused(EdgeDoors.PURE, asked.getKey(), asked.getValue());
        }
    }

    @Test
    @DisplayName("a function legend-engine has at the path and lite does not carry is refused, never another of its name")
    void aFunctionLiteLacks() {
        // the JSON format's fromJson; lite carries the Variant's, meta::pure::functions::variant::convert::fromJson
        String path = "meta::external::format::json::functions::fromJson";
        for (Lean.Door door : List.of(Lean.Door.LITE, EdgeDoors.PURE, EdgeDoors.ENGINE)) {
            RuntimeException refusal = assertThrows(RuntimeException.class, () -> answer(door, "|" + path + "('1')"));
            assertTrue(refusal.getMessage().contains(path), refusal.getMessage());
        }
    }

    @Test
    @DisplayName("a package that holds no platform function, or a name none has, is refused in every edition")
    void refusedEverywhere() {
        for (String path : List.of("my::pkg::abs", "meta::pure::functions::nowhere::abs",
                "meta::pure::functions::string::nosuch")) {
            for (Lean.Door door : List.of(Lean.Door.LITE, EdgeDoors.PURE, EdgeDoors.ENGINE)) {
                refused(door, "|" + path + "(-1)", path);
            }
        }
    }
}
