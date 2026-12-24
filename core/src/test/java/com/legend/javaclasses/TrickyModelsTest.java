// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.javaclasses;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** Models whose names and shapes sit where a generator goes wrong: each is written, compiled and used. */
class TrickyModelsTest {

    private static Map<String, String> sources(String model, Map<String, String> settings) {
        return JavaClassGenerator.generate(Zoo.of(model), JavaClassOptions.of(settings));
    }

    private static ClassLoader loaded(String model, Map<String, String> settings) throws Exception {
        Map<String, String> all = new TreeMap<>(Javac.STUBS);
        Map<String, String> written = sources(model, settings);
        all.putAll(written);
        Path out = Files.createTempDirectory("javaclasses-tricky");
        assertEquals(List.of(), Javac.compile(all, 17, out), written.toString());
        return Javac.loader(out);
    }

    private static Object made(ClassLoader loader, String type) throws Exception {
        return loader.loadClass(type).getConstructor().newInstance();
    }

    private static Object call(Object target, String method, Object... args) throws Exception {
        for (var m : target.getClass().getMethods()) {
            if (m.getName().equals(method) && m.getParameterCount() == args.length) {
                try {
                    return m.invoke(target, args);
                } catch (InvocationTargetException raised) {
                    throw (Exception) raised.getCause();
                }
            }
        }
        throw new AssertionError(target.getClass() + " has no " + method + "/" + args.length);
    }

    private static List<String> refused(String model, Map<String, String> settings) {
        return assertThrows(JavaClassGenerator.Refused.class, () -> sources(model, settings)).reasons();
    }

    @Test
    void aClassNamedAsAnotherClasssImplementationIsRefused() {
        String model = "Class a::Thing { x: String[1]; }\nClass a::ThingImpl { y: String[1]; }\n";
        List<String> reasons = refused(model, Map.of("inheritance", "interfaces"));
        assertEquals(List.of("a::ThingImpl: its Java type a.ThingImpl is also written for a::Thing (rename one with"
                + " class-prefix, class-suffix, impl-suffix or a package of its own)"), reasons);
        // a record in a hierarchy is an interface and its implementation too
        assertEquals(List.of("a::ShapeImpl: its Java type a.ShapeImpl is also written for a::Shape (rename one with"
                + " class-prefix, class-suffix, impl-suffix or a package of its own)"),
                refused("Class a::Shape { x: String[1]; }\nClass a::Sq extends a::Shape { y: String[1]; }\n"
                        + "Class a::ShapeImpl { z: String[1]; }\n", Map.of("preset", "record")));
        // with another suffix both are written, and as classes there is nothing to share
        assertEquals(Set.of("a/Thing.java", "a/ThingBase.java", "a/ThingImpl.java", "a/ThingImplBase.java"),
                sources(model, Map.of("inheritance", "interfaces", "impl-suffix", "Base")).keySet());
        assertEquals(Set.of("a/Thing.java", "a/ThingImpl.java"), sources(model, Map.of()).keySet());
        IllegalArgumentException empty = assertThrows(IllegalArgumentException.class,
                () -> JavaClassOptions.of(Map.of("impl-suffix", "")));
        assertTrue(empty.getMessage().contains("impl-suffix"), empty.getMessage());
    }

    @Test
    void aTypeNamedAsAPackageOrAsAnotherButForCaseIsRefused() {
        List<String> aPackage = refused("Class a::Foo { x: String[1]; }\nClass a::Foo::Bar { y: String[1]; }\n",
                Map.of());
        assertEquals(1, aPackage.size(), aPackage.toString());
        assertTrue(aPackage.get(0).startsWith("a::Foo: its Java type is named as the Java package a.Foo is, which"
                + " holds a::Foo::Bar"), aPackage.get(0));
        List<String> byCase = refused("Class a::Foo { x: String[1]; }\nClass a::FOO { y: String[1]; }\n", Map.of());
        assertEquals(1, byCase.size(), byCase.toString());
        assertTrue(byCase.get(0).contains("is also written for"), byCase.get(0));
    }

    @Test
    void keysDeclaredBelowAClassWithNoneDecideEquality() throws Exception {
        String model = """
                Class k::Base { note: String[0..1]; }
                Class k::Keyed extends k::Base { <<equality.Key>> id: Integer[1]; }
                Class k::Leaf extends k::Keyed { more: String[0..1]; }
                """;
        ClassLoader loader = loaded(model, Map.of("style", "bean"));
        for (String type : List.of("k.Keyed", "k.Leaf")) {
            Object one = made(loader, type);
            Object two = made(loader, type);
            call(one, "setId", 7L);
            call(two, "setId", 7L);
            call(one, "setNote", "one");
            call(two, "setNote", "two");
            assertEquals(one, two, type + ": the key is the same, and the superclass's note is no key");
            assertEquals(one.hashCode(), two.hashCode());
            call(two, "setId", 8L);
            assertNotEquals(one, two);
        }
        Object keyed = made(loader, "k.Keyed");
        Object leaf = made(loader, "k.Leaf");
        call(keyed, "setId", 7L);
        call(leaf, "setId", 7L);
        assertNotEquals(keyed, leaf, "two classes are never equal");
        // a class with no key anywhere compares all it holds
        Object base = made(loader, "k.Base");
        Object other = made(loader, "k.Base");
        call(base, "setNote", "one");
        call(other, "setNote", "two");
        assertNotEquals(base, other);
    }

    @Test
    void aSetterThatRefusesAListKeepsTheOneItHad() throws Exception {
        String model = "Class m::Pair { both: Integer[2]; some: String[1..*]; few: String[0..3]; }\n";
        for (String collections : List.of("List", "Collection")) {
            Object pair = made(loaded(model, Map.of("style", "bean", "validate", "multiplicity", "collections",
                    collections)), "m.Pair");
            call(pair, "setBoth", List.of(1L, 2L));
            assertThrows(IllegalArgumentException.class, () -> call(pair, "setBoth", List.of(1L)));
            assertEquals(List.of(1L, 2L), new ArrayList<>((Collection<?>) call(pair, "getBoth")));
            call(pair, "setSome", List.of("a"));
            assertThrows(IllegalArgumentException.class, () -> call(pair, "setSome", List.of()));
            assertEquals(List.of("a"), new ArrayList<>((Collection<?>) call(pair, "getSome")));
            assertThrows(IllegalArgumentException.class, () -> call(pair, "setFew", List.of("a", "b", "c", "d")));
            assertEquals(List.of(), new ArrayList<>((Collection<?>) call(pair, "getFew")));
        }
    }

    /** What a serializer that reads fields does: every field that is not static or transient, and what it holds. */
    private static void walkFields(Object value, IdentityHashMap<Object, Boolean> above) throws Exception {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            return;
        }
        assertNull(above.put(value, true), "a serializer that reads fields never ends: " + value.getClass());
        if (value instanceof Collection<?> many) {
            for (Object each : many) {
                walkFields(each, above);
            }
        } else {
            for (Field field : value.getClass().getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !Modifier.isTransient(field.getModifiers())) {
                    field.setAccessible(true);
                    walkFields(field.get(value), above);
                }
            }
        }
        above.remove(value);
    }

    @Test
    void anAssociationsBackEndIsLeftOutOfGsonsWalk() throws Exception {
        String model = """
                Class g::Owner { name: String[1]; }
                Class g::Pet { name: String[1]; }
                Association g::Owns { owner: g::Owner[0..1]; pets: g::Pet[*]; }
                """;
        Map<String, String> settings = Map.of("style", "bean", "json", "gson");
        String pet = sources(model, settings).get("g/Pet.java");
        assertTrue(pet.contains("private transient Owner owner;"), pet);
        assertFalse(pet.contains("@SerializedName(\"owner\")"), pet);
        ClassLoader loader = loaded(model, settings);
        Object owner = made(loader, "g.Owner");
        Object rex = made(loader, "g.Pet");
        call(owner, "setName", "Ann");
        call(rex, "setName", "Rex");
        call(owner, "setPets", new ArrayList<>(List.of(rex)));
        call(rex, "setOwner", owner);
        walkFields(owner, new IdentityHashMap<>());
        walkFields(rex, new IdentityHashMap<>());
    }

    @Test
    void anAbstractClassBehindAnInterfaceNamesNoImplementation() throws Exception {
        String model = """
                Class <<typemodifiers.abstract>> j::Alone { x: String[0..1]; }
                Class <<typemodifiers.abstract>> j::Shape { name: String[1]; }
                Class j::Circle extends j::Shape { radius: Float[1]; }
                """;
        Map<String, String> settings = Map.of("inheritance", "interfaces", "json", "jackson");
        Map<String, String> files = sources(model, settings);
        assertEquals(Set.of("j/Alone.java", "j/Circle.java", "j/CircleImpl.java", "j/Shape.java"), files.keySet());
        assertFalse(files.get("j/Alone.java").contains("JsonDeserialize"), files.get("j/Alone.java"));
        loaded(model, settings);
    }

    @Test
    void aLiteralDefaultIsWrittenOrSaidNotToBe() throws Exception {
        // a negative number as a default is Pure's grammar, which lite reads; legend-engine's has none
        String model = """
                Enum d::E { A, B }
                Class d::D
                {
                    a: Integer[1] = %s;
                    c: StrictDate[1] = %%2020-01-31;
                    n: Number[1] = 5;
                    h: Float[1] = %s;
                    e: Decimal[1] = 1D;
                    big: Integer[1] = 3000000000;
                    s: String[1] = 'x';
                    en: d::E[1] = d::E.B;
                    t: DateTime[1] = %%2020-01-01T10:00:00;
                }
                """.formatted("-1", "-2.5");
        ClassLoader loader = loaded(model, Map.of("style", "bean"));
        Object d = made(loader, "d.D");
        assertEquals(-1L, call(d, "getA"));
        assertEquals(java.time.LocalDate.of(2020, 1, 31), call(d, "getC"));
        assertEquals(5L, call(d, "getN"));
        assertEquals(-2.5d, call(d, "getH"));
        assertEquals(new java.math.BigDecimal("1"), call(d, "getE"));
        assertEquals(3000000000L, call(d, "getBig"));
        assertEquals("x", call(d, "getS"));
        assertEquals("B", call(d, "getEn").toString());
        assertNull(call(d, "getT"));
        String written = sources(model, Map.of("style", "bean")).get("d/D.java");
        String note = "The model gives it a default that is not a literal Java can hold here: it is not written.";
        assertEquals(1, written.split(java.util.regex.Pattern.quote(note), -1).length - 1, written);

        // each number's Java type takes the literal it can hold
        Map<String, String> narrow = Map.of("style", "bean", "integer", "Integer", "decimal", "Double", "float",
                "Float", "number", "BigDecimal");
        Object n = made(loaded(model, narrow), "d.D");
        assertEquals(-1, call(n, "getA"));
        assertEquals(new java.math.BigDecimal("5"), call(n, "getN"));
        assertEquals(-2.5f, call(n, "getH"));
        assertEquals(1d, call(n, "getE"));
        assertNull(call(n, "getBig"), "an Integer cannot hold it, so it is not written");
        assertEquals(2, sources(model, narrow).get("d/D.java").split(java.util.regex.Pattern.quote(note), -1).length
                - 1);

        Object wide = made(loaded(model, Map.of("style", "bean", "integer", "BigInteger", "float", "BigDecimal",
                "primitives", "true")), "d.D");
        assertEquals(new java.math.BigInteger("3000000000"), call(wide, "getBig"));
        assertEquals(new java.math.BigDecimal("-2.5"), call(wide, "getH"));
    }

    @Test
    void anAssociationToAClassNotWrittenIsSaidOrTakesItsJavaType() throws Exception {
        String model = """
                Class e::Kept { name: String[1]; }
                Class e::Dropped { name: String[1]; }
                Association e::Link { kept: e::Kept[0..1]; dropped: e::Dropped[*]; }
                """;
        for (Map<String, String> leftOut : List.of(Map.of("style", "bean", "exclude", "e::Dropped"),
                Map.of("style", "bean", "only", "e::Kept"))) {
            Map<String, String> files = sources(model, leftOut);
            assertEquals(Set.of("e/Kept.java"), files.keySet());
            String kept = files.get("e/Kept.java");
            assertTrue(kept.contains("The association e::Link's end dropped leads to e::Dropped, which is not"
                    + " written, so it is"), kept);
            assertFalse(kept.contains("getDropped"), kept);
        }
        Map<String, String> mapped = sources(model, Map.of("style", "bean", "type.e::Dropped", "java.lang.Object"));
        assertEquals(Set.of("e/Kept.java"), mapped.keySet());
        assertTrue(mapped.get("e/Kept.java").contains("List<Object> getDropped()"), mapped.get("e/Kept.java"));
        loaded(model, Map.of("style", "bean", "type.e::Dropped", "java.lang.Object"));
    }

    @Test
    void theModelsOwnClassesUnderMetaAreWritten() {
        String model = "Class meta::acme::Thing { x: String[1]; }\nEnum meta::acme::Kind { A }\n"
                + "Class a::Other { y: Integer[1]; }\n";
        assertEquals(Set.of("a/Other.java", "meta/acme/Kind.java", "meta/acme/Thing.java"),
                sources(model, Map.of()).keySet());
    }

    @Test
    void namesTheWriterUsesItselfAreLeftFree() throws Exception {
        String model = """
                Enum c::E { pureName, PURE_PATH, fromPureName, values }
                Class c::P
                {
                    Objects: String[1];
                    String: String[0..1];
                    List: String[*];
                    Collections: Integer[0..1];
                    PURE_PATH: String[0..1];
                    serialVersionUID: Integer[0..1];
                    java: String[0..1];
                }
                Class c::B { tag: String[*]; addTag: String[0..1]; addAllTag: String[0..1]; }
                Class c::Node { next: c::Node[0..1]; }
                """;
        for (Map<String, String> settings : List.<Map<String, String>>of(
                Map.of("style", "bean", "all-args-constructor", "true", "copy-constructor", "true", "serializable",
                        "true", "validate", "multiplicity", "builder", "true"),
                Map.of("style", "immutable", "serializable", "true", "collections", "Set", "builder", "true"),
                Map.of("style", "record", "java", "17"),
                Map.of("style", "immutable", "inheritance", "interfaces", "java", "8"))) {
            ClassLoader loader = loaded(model, settings);
            Class<?> e = loader.loadClass("c.E");
            Object named = e.getMethod("fromPureName", String.class).invoke(null, "pureName");
            assertEquals("pureName", call(named, "pureName"), settings.toString());
            assertEquals("c::E", e.getField("PURE_PATH_").get(null));
        }
        ClassLoader loader = loaded(model, Map.of("style", "immutable", "builder", "true"));
        Object builder = loader.loadClass("c.B").getMethod("builder").invoke(null);
        call(builder, "addTag_", "one");
        call(builder, "addTag", "a property of that name");
        Object b = call(builder, "build");
        assertEquals(List.of("one"), call(b, "getTag"));
        assertEquals("a property of that name", call(b, "getAddTag"));
    }

    @Test
    void aTemporalClassBelowATemporalClassRepeatsNoDate() throws Exception {
        String model = """
                Class <<temporal.businesstemporal>> t::A { x: String[1]; }
                Class <<temporal.businesstemporal>> t::B extends t::A { y: String[1]; }
                Class <<temporal.bitemporal>> t::C extends t::A { z: String[1]; }
                """;
        for (String style : List.of("bean", "immutable", "record")) {
            Map<String, String> settings = Map.of("style", style, "milestoning", "fields");
            Map<String, String> files = sources(model, settings);
            assertTrue(files.get("t/A.java").contains("businessDate"), files.get("t/A.java"));
            loaded(model, settings);
        }
        Map<String, String> files = sources(model, Map.of("style", "bean", "milestoning", "fields"));
        assertFalse(files.get("t/B.java").contains("private") && files.get("t/B.java").contains(" businessDate;"),
                files.get("t/B.java"));
        assertTrue(files.get("t/C.java").contains(" processingDate;"), files.get("t/C.java"));
        assertFalse(files.get("t/C.java").contains(" businessDate;"), files.get("t/C.java"));
    }

    @Test
    void cleaningRemovesAnOldNameBeforeItsNewCaseIsWritten() throws Exception {
        Path folder = Files.createTempDirectory("javaclasses-clean");
        String old = sources("Class a::FOO { x: String[1]; }\n", Map.of()).get("a/FOO.java");
        Map<String, String> renamed = sources("Class a::Foo { x: String[1]; }\n", Map.of());
        JavaClassFiles.write(folder, Map.of("a/FOO.java", old), false, false);
        JavaClassFiles.Outcome outcome = JavaClassFiles.write(folder, renamed, false, true);
        assertEquals(List.of("a/Foo.java"), outcome.written());
        assertEquals(List.of("a/FOO.java"), outcome.removed());
        assertEquals(renamed.get("a/Foo.java"), Files.readString(folder.resolve("a/Foo.java")));
        try (var all = Files.list(folder.resolve("a"))) {
            assertEquals(List.of("Foo.java"), all.map(p -> p.getFileName().toString()).toList());
        }
    }

    @Test
    void aLongHeaderDoesNotHideTheGeneratorsMark() throws Exception {
        Path folder = Files.createTempDirectory("javaclasses-header");
        String header = "line\n".repeat(300);
        String model = "Class a::Foo { x: String[1]; }\n";
        Map<String, String> files = sources(model, Map.of("header", header));
        JavaClassFiles.write(folder, files, false, false);
        JavaClassFiles.Outcome again = JavaClassFiles.write(folder, files, false, true);
        assertEquals(List.of("a/Foo.java"), again.unchanged());
        assertEquals(List.of(), again.removed());
        Files.writeString(folder.resolve("a/Mine.java"), "package a;\nclass Mine { }\n");
        Map<String, String> clash = new TreeMap<>(files);
        clash.put("a/Mine.java", files.get("a/Foo.java"));
        assertThrows(IllegalArgumentException.class, () -> JavaClassFiles.write(folder, clash, false, false));
    }
}
