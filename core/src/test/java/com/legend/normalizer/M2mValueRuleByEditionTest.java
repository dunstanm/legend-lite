// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.spec.edition.Edition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An M2M property mapping's value by one rule on every edition (docs/records/m2m-one-pass-2026-12-21.md): its type is
 * the type it maps to or a subtype of it; a narrowing is written explicitly; legend-pure's exact source class for a
 * value handed on to another set, on its edition. Each shape's upstream answers were run on legend-pure 5.99.0 and
 * legend-engine 4.145.0 (the record's table).
 */
class M2mValueRuleByEditionTest {

    private static final String PRIMITIVES = """
            ###Pure
            Class t::S { x: Number[1]; s: String[1]; o: Integer[0..1]; i: Integer[1]; }
            Class t::A { n: Integer[1]; }
            Class t::B { m: Number[1]; }
            ###Mapping
            Mapping t::M
            (
              t::A: Pure { ~src t::S n: $src.x }
            )
            """;

    private static final String CLASSES = """
            ###Pure
            Class t::SrcP { name: String[1]; }
            Class t::SrcE extends t::SrcP { id: Integer[1]; }
            Class t::Other { id: Integer[1]; }
            Class t::Src { p: t::SrcP[1]; q: t::SrcE[1]; o: t::Other[1]; }
            Class t::E { id: Integer[1]; }
            Class t::T { e: t::E[1]; }
            ###Mapping
            Mapping t::M
            (
              *t::T: Pure { ~src t::Src e: $src.p }
              *t::E: Pure { ~src t::SrcE id: 1 }
            )
            """;

    /** Each shape, and whether lite's, legend-engine's and legend-pure's editions refuse it, in that order. */
    private static final Map<String, List<Boolean>> SHAPES = Map.of(
            PRIMITIVES, List.of(true, true, true),                                   // a Number into an Integer
            PRIMITIVES.replace("n: $src.x", "n: $src.s"), List.of(true, true, true), // a String into an Integer
            PRIMITIVES.replace("n: $src.x", "n: $src.o"), List.of(true, true, true), // [0..1] into [1]
            PRIMITIVES.replace("t::A: Pure { ~src t::S n: $src.x }", "t::B: Pure { ~src t::S m: $src.i }"),
                    List.of(false, false, false),                                    // an Integer into a Number
            CLASSES, List.of(true, true, true),                                      // a superclass handed on
            CLASSES.replace("e: $src.p", "e: $src.q").replace("~src t::SrcE id", "~src t::SrcP id"),
                    List.of(false, false, true),                                     // a subclass handed on
            CLASSES.replace("e: $src.p", "e: $src.o"), List.of(true, true, true));   // an unrelated class

    @Test
    @DisplayName("an M2M value is its property's type or a subtype of it on every edition; a narrowing is refused, "
            + "naming the explicit cast; legend-pure's exact source class on its edition")
    void oneRuleByEdition() {
        List<Edition> editions = List.of(Edition.LITE, Edition.ENGINE, Edition.PURE);
        StringBuilder wrong = new StringBuilder();
        for (var shape : SHAPES.entrySet()) {
            for (int e = 0; e < editions.size(); e++) {
                List<String> failures = MappingCheckedAsPureTest.compileRoute(shape.getKey(), editions.get(e));
                if (failures.isEmpty() == shape.getValue().get(e)) {
                    wrong.append(editions.get(e)).append(": ").append(failures).append(" for\n")
                            .append(shape.getKey()).append('\n');
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    @Test
    @DisplayName("a superclass's value handed on to a set of its subclass names the explicit cast")
    void aNarrowingNamesTheCast() {
        String model = CLASSES;
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE)) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(model, edition);
            assertTrue(failures.stream().anyMatch(f -> f.contains("->cast(@t::SrcE)")), edition + ": " + failures);
        }
        // and with the cast written, every edition compiles it
        String cast = CLASSES.replace("e: $src.p", "e: $src.p->cast(@t::SrcE)");
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE, Edition.PURE)) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(cast, edition), edition.toString());
        }
    }
}
