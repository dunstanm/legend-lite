// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.Compiler;
import com.legend.error.CompileKind;
import com.legend.error.ModelException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * THE MAPPING RULES BOTH UPSTREAM COMPILERS HOLD, which lite let through until 2026-12-19: legend-engine's own compile
 * tests ({@code TestMappingCompilationFromGrammar} at the pin, 4.145.0), run through the real engine, legend-pure and
 * lite (2026-12-19, 340 cases), named the ones lite's compile missed. Each model here is that test's text, and each
 * sentence the engine's, which the real engine gave for it on that run:
 * <ul>
 *   <li>{@code testClassMappingsRootsCount}: several sets of a class and not exactly one root;</li>
 *   <li>{@code testDuplicatedEnumerationMappingIds}: an enumeration mapping id taken twice across a mapping's
 *       includes;</li>
 *   <li>{@code testEnumerationMappingMixedSourceValueType}: an enumeration mapping's source values of more than one
 *       kind.</li>
 * </ul>
 * They are the model's errors, raised when the mapping is built, used or not, on every edition.
 */
class EngineMappingRulesTest {

    private static ModelException refused(String model) {
        return assertThrows(ModelException.class, () -> Compiler.compileModel(model));
    }

    // ---- several sets of a class, and its roots (testClassMappingsRootsCount)

    private static final String ROOTS = """
            Class test::A  {
              prop1: String[1];
            }

            Class test::S_A {
              prop1: String[1];
            }

            ###Mapping
            Mapping test::M1 (
               *test::A[1]: Pure {
                  ~src test::S_A
                  prop1: $src.prop1
               }
            )
            Mapping test::M2 (
               *test::A[2]: Pure {
                  ~src test::S_A
                  prop1: $src.prop1
               }
            )

            Mapping test::M3 (
               include test::M1
               include test::M2
            %s)
            """;

    private static String roots(String first, String second) {
        return ROOTS.formatted("   " + first + ": Pure {\n      ~src test::S_A\n      prop1: $src.prop1\n   }\n"
                + (second == null ? "" : "   " + second + ": Pure {\n      ~src test::S_A\n      prop1: $src.prop1\n   }\n"));
    }

    @Test
    @DisplayName("two sets of a class and no root: refused, in upstream's words")
    void twoSetsAndNoRootAreRefused() {
        ModelException e = refused(roots("test::A", "test::A[f]"));
        assertEquals(CompileKind.CLASS_MAPPING_ROOTS, e.kind(), e.getMessage());
        assertTrue(e.getMessage().contains("Class 'test::A' is mapped by 2 set implementations and has 0 roots. There"
                + " should be exactly one root set implementation for the class, and it should be marked with a '*'"),
                e.getMessage());
        assertEquals("test::M3", e.element());
    }

    @Test
    @DisplayName("two sets of a class and two roots: refused, in upstream's words")
    void twoSetsAndTwoRootsAreRefused() {
        ModelException e = refused(roots("*test::A", "*test::A[f]"));
        assertEquals(CompileKind.CLASS_MAPPING_ROOTS, e.kind(), e.getMessage());
        assertTrue(e.getMessage().contains("Class 'test::A' is mapped by 2 set implementations and has 2 roots."),
                e.getMessage());
    }

    @Test
    @DisplayName("two sets with one root, and a sole set starred or not, compile")
    void oneRootCompiles() {
        assertNotNull(Compiler.compileModel(roots("*test::A", "test::A[f]")));
        assertNotNull(Compiler.compileModel(roots("*test::A", null)));
        assertNotNull(Compiler.compileModel(roots("test::A", null)));
    }

    @Test
    @DisplayName("a module build walls the mapping whose class has no root, and no other")
    void aModuleBuildWallsTheMapping() {
        Compiler.BuiltModule module = Compiler.buildModule(Compiler.parseSources(List.of(
                new Compiler.ModelSource("m.pure", roots("test::A", "test::A[f]")))).model());
        assertTrue(module.walls().containsKey("test::M3"), module.walls().toString());
        assertFalse(module.walls().containsKey("test::M1"), module.walls().toString());
        assertFalse(module.walls().containsKey("test::M2"), module.walls().toString());
    }

    // ---- enumeration mapping ids across a mapping's includes (testDuplicatedEnumerationMappingIds)

    private static final String ENUMERATION_IDS = """
            Enum test::B {
               a,b
            }
            ###Mapping
            Mapping test::M1 (
               test::B: EnumerationMapping%s {
                  a : ['a'],
                  b : ['b']
               }
            )
            Mapping test::M2 (
            %s   test::B: EnumerationMapping%s {
                  a : 'a',
                  b : 'b'
               }
            )

            Mapping test::M3 (
            %s   test::B: EnumerationMapping%s {
                  a : ['a'],
                  b : ['b']
               }
               test::B: EnumerationMapping%s {
                  a : ['a'],
                  b : ['b']
               }
            )
            """;

    private static void refusedForTheId(String id, String model) {
        ModelException e = refused(model);
        assertEquals(CompileKind.DUPLICATE_ENUMERATION_MAPPING_IDS, e.kind(), e.getMessage());
        assertTrue(e.getMessage().contains("Duplicated enumeration mappings found with ID '" + id
                + "' in mapping 'test::M3'"), e.getMessage());
        assertEquals("test::M3", e.element());
    }

    @Test
    @DisplayName("an enumeration mapping id taken twice in one mapping, by name or by default, is refused")
    void anIdTwiceInOneMappingIsRefused() {
        String flat = "   include test::M1\n   include test::M2\n";
        // the test's calls 1 and 2: two with no id, whose id is the enumeration's path, underscored
        refusedForTheId("test_B", ENUMERATION_IDS.formatted(" 1", "", " 2", flat, "", ""));
        refusedForTheId("test_B", ENUMERATION_IDS.formatted("", "", "", flat, " 1", " 2"));
    }

    @Test
    @DisplayName("an enumeration mapping id an included mapping holds, directly or through its own include, is refused")
    void anIdOfAnIncludeIsRefused() {
        String flat = "   include test::M1\n   include test::M2\n";
        // call 3: M3's "2" is M2's
        refusedForTheId("2", ENUMERATION_IDS.formatted(" 1", "", " 2", flat, " 2", ""));
        // calls 4 and 5: M3's "1" is M1's, which M3 reaches through M2 (and, in call 5, directly too)
        refusedForTheId("1", ENUMERATION_IDS.formatted(" 1", "   include test::M1\n", " 2", "   include test::M2\n",
                " 1", ""));
        refusedForTheId("1", ENUMERATION_IDS.formatted(" 1", "   include test::M1\n", " 2",
                "   include test::M2\n   include test::M1\n", " 1", ""));
    }

    @Test
    @DisplayName("distinct enumeration mapping ids across includes compile")
    void distinctIdsCompile() {
        assertNotNull(Compiler.compileModel(ENUMERATION_IDS.formatted(" 1", "   include test::M1\n", " 2",
                "   include test::M2\n", " 3", "")));
    }

    // ---- an enumeration mapping's source values (testEnumerationMappingMixedSourceValueType)

    private static final String SOURCE_VALUES = """
            Class test::Firm{incType:test::IncType[1];} Enum test::IncType{CORP, LLC, LLC2} Enum test::Other{bla}
            ###Mapping
            Mapping a::mapping
            (
               test::IncType : EnumerationMapping a
               {
            %s
               }
            )
            """;

    private static void refusedForItsSourceValues(String values) {
        ModelException e = refused(SOURCE_VALUES.formatted(values));
        assertEquals(CompileKind.ENUMERATION_MAPPING_SOURCE_TYPES, e.kind(), e.getMessage());
        assertTrue(e.getMessage().contains("Only one type of source value (integer, string or an enum) is allowed for"
                + " enumeration mapping"), e.getMessage());
        assertEquals("a::mapping", e.element());
    }

    @Test
    @DisplayName("an enumeration mapping whose source values are of two kinds is refused")
    void sourceValuesOfTwoKindsAreRefused() {
        // another enumeration's values and a text
        refusedForItsSourceValues("       CORP : [test::Other.bla,test::Other.bla,test::Other.bla,test::Other.bla,"
                + "test::Other.bla,test::Other.bla],\n       LLC : [test::Other.bla],\n       LLC2 : ['asd']");
        // a text and a whole number, in one value's list
        refusedForItsSourceValues("       CORP : ['4'],\n       LLC : ['4', 4],\n       LLC2 : ['123']");
        // whole numbers and another enumeration's value
        refusedForItsSourceValues("       CORP : [4],\n       LLC : [7,7,7,7,7,test::Other.bla],\n       LLC2 : [3]");
    }

    @Test
    @DisplayName("an enumeration mapping whose source values are of one kind compiles")
    void sourceValuesOfOneKindCompile() {
        assertNotNull(Compiler.compileModel(SOURCE_VALUES.formatted(
                "       CORP : ['4'],\n       LLC : ['4', '5'],\n       LLC2 : ['123']")));
        assertNotNull(Compiler.compileModel(SOURCE_VALUES.formatted(
                "       CORP : [4],\n       LLC : [7, 8],\n       LLC2 : [3]")));
        assertNotNull(Compiler.compileModel(SOURCE_VALUES.formatted(
                "       CORP : [test::Other.bla],\n       LLC : [test::Other.bla],\n       LLC2 : [test::Other.bla]")));
    }
}
