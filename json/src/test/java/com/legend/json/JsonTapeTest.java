// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.json;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The flat index of a JSON text ({@link JsonTape}) holds what {@link Json#parse} builds: the same tree, a repeated key
 * answered the same way, the same refusals with the same words and places.
 */
class JsonTapeTest {

    private static final Json.Config DEEP = new Json.Config(4096);

    @ParameterizedTest
    @ValueSource(strings = {
        "{}",
        "[]",
        "\"a\"",
        "0",
        "-12.5e-3",
        "true",
        "false",
        "null",
        "{\"a\":1,\"b\":[1,2,{\"c\":null}],\"d\":{\"e\":\"f\",\"g\":[]},\"h\":true}",
        "[[[]],[{}],[\"\\u00e9\\n\\\"\\\\\"],12345678901234567890,1.0,1E400,-0]",
        " \n { \"spaced\" : [ 1 , 2 ] , \"x\" : { } } \n ",
        "{\"_type\":\"var\",\"name\":\"x\",\"genericType\":{\"rawType\":{\"_type\":\"packageableType\",\"fullPath\":\"String\"}}}",
    })
    void holdsTheTreeParseBuilds(String text) {
        JsonTape tape = JsonTape.of(text, DEEP);
        assertEquals(Json.parse(text, DEEP), tape.node(tape.root()));
    }

    @Test
    void aRepeatedKeyIsAnsweredAsParseAnswersIt() {
        // parse keeps a repeated key at its first place, with its last value
        String text = "{\"a\":1,\"b\":2,\"a\":3}";
        JsonTape tape = JsonTape.of(text, DEEP);
        int root = tape.root();
        assertEquals(Json.parse(text), tape.node(root));
        assertEquals(List.of("a", "b"), new ArrayList<>(((Json.Obj) tape.node(root)).fields().keySet()));
        int a = tape.field(root, "a");
        assertEquals(3, tape.number(a).longValue());
        assertFalse(tape.shadowed(a));
        // the earlier "a" is shadowed, the later one taken
        int first = root + 1;
        assertTrue(tape.shadowed(first));
        assertEquals(-1, tape.field(root, "c"));
    }

    @Test
    void aRepeatedKeyAmongManyFieldsIsFound() {
        // past the few fields checked one by one, the keys are looked up by hash
        StringBuilder text = new StringBuilder("{");
        for (int i = 0; i < 40; i++) {
            text.append("\"k").append(i).append("\":").append(i).append(',');
        }
        text.append("\"k7\":\"again\"}");
        JsonTape tape = JsonTape.of(text.toString(), DEEP);
        assertEquals(Json.parse(text.toString()), tape.node(tape.root()));
        assertEquals("again", tape.string(tape.field(tape.root(), "k7")));
        assertEquals(39, tape.number(tape.field(tape.root(), "k39")).longValue());
    }

    @Test
    void aValueKnowsItsKindItsKeyAndItsEnd() {
        JsonTape tape = JsonTape.of("{\"a\":[1,\"s\",{}],\"b\":false}", DEEP);
        int root = tape.root();
        assertEquals(JsonTape.OBJECT, tape.kind(root));
        assertNull(tape.key(root));
        int a = tape.field(root, "a");
        assertEquals("a", tape.key(a));
        assertEquals(JsonTape.ARRAY, tape.kind(a));
        List<Integer> kinds = new ArrayList<>();
        for (int i = a + 1; i < tape.end(a); i = tape.end(i)) {
            kinds.add(tape.kind(i));
            assertNull(tape.key(i));
        }
        assertEquals(List.of(JsonTape.NUMBER, JsonTape.STRING, JsonTape.OBJECT), kinds);
        assertEquals(JsonTape.FALSE, tape.kind(tape.field(root, "b")));
        assertEquals(tape.end(root), tape.end(tape.field(root, "b")));
    }

    @Test
    void aValueKnowsItsLineAndColumn() {
        String text = "{\n  \"a\": 1,\n  \"b\": [true,\n    \"x\"]\n}";
        JsonTape tape = JsonTape.of(text, DEEP);
        int b = tape.field(tape.root(), "b");
        assertEquals("line 1, column 1", tape.place(tape.root()));
        assertEquals("line 3, column 8", tape.place(b));
        int x = tape.end(b + 1);
        assertEquals("line 4, column 5", tape.place(x));
    }

    @Test
    void aTreeIndexedAgainHasNoPlaces() {
        Json.Node tree = Json.parse("{\"a\":[1,2]}");
        JsonTape tape = JsonTape.of(tree);
        assertEquals(tree, tape.node(tape.root()));
        assertNull(tape.place(tape.root()));
    }

    @Test
    void aStringIsAskedOnlyOfAString() {
        JsonTape tape = JsonTape.of("[1]", DEEP);
        assertThrows(IllegalStateException.class, () -> tape.string(tape.root() + 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "{",
        "[1,",
        "{\"a\" 1}",
        "{\"a\":1 \"b\":2}",
        "[1 2]",
        "{} x",
        "[01]",
        "\"unterminated",
        "{\"a\":tru}",
        "[1.]",
        "[\"\\x\"]",
        "{1:2}",
    })
    void refusesWhatParseRefusesWithItsWords(String text) {
        IllegalArgumentException parse = assertThrows(IllegalArgumentException.class, () -> Json.parse(text, DEEP));
        IllegalArgumentException tape = assertThrows(IllegalArgumentException.class, () -> JsonTape.of(text, DEEP));
        assertEquals(parse.getMessage(), tape.getMessage());
    }

    @Test
    void refusesTooDeepAsParseDoes() {
        String text = "[".repeat(5) + "]".repeat(5);
        Json.Config shallow = new Json.Config(4);
        IllegalArgumentException parse = assertThrows(IllegalArgumentException.class, () -> Json.parse(text, shallow));
        IllegalArgumentException tape = assertThrows(IllegalArgumentException.class, () -> JsonTape.of(text, shallow));
        assertEquals(parse.getMessage(), tape.getMessage());
        JsonTape fits = JsonTape.of(text, new Json.Config(5));
        assertEquals(Json.parse(text, new Json.Config(5)), fits.node(fits.root()));
    }
}
