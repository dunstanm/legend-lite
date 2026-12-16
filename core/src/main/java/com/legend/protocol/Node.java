// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol;

import com.legend.json.Json;
import com.legend.json.JsonTape;

import java.util.ArrayList;
import java.util.List;

/**
 * A value of the protocol JSON being read: its place in the text's index ({@link JsonTape}), all a reader holds of a
 * field before it reads it through {@link Wire}. It is no copy of the value: the strings, the numbers and the shape
 * are the index's, read when a rule asks for them. The kinds a rule tests ({@link #isObject}, {@link #isString}, ...)
 * and the peeks it makes before choosing a rule ({@link #field}, {@link #type}) read the index and take nothing; a
 * value a reader keeps as JSON is a tree of that value alone ({@link #json}).
 */
final class Node {

    final JsonTape tape;
    final int at;

    Node(JsonTape tape, int at) {
        this.tape = tape;
        this.at = at;
    }

    /** A text's document, read once into its index (refused as {@link Json#parse} refuses it). */
    static Node read(String text, Json.Config config) {
        JsonTape t = JsonTape.of(text, config);
        return new Node(t, t.root());
    }

    /** JSON a reader made (an older shape written as today's, {@link OlderSpecReader}), to read as a text's. */
    static Node of(Json.Node json) {
        JsonTape t = JsonTape.of(json);
        return new Node(t, t.root());
    }

    boolean isObject() {
        return tape.kind(at) == JsonTape.OBJECT;
    }

    boolean isArray() {
        return tape.kind(at) == JsonTape.ARRAY;
    }

    boolean isString() {
        return tape.kind(at) == JsonTape.STRING;
    }

    boolean isNumber() {
        return tape.kind(at) == JsonTape.NUMBER;
    }

    boolean isBool() {
        int k = tape.kind(at);
        return k == JsonTape.TRUE || k == JsonTape.FALSE;
    }

    boolean isNull() {
        return tape.kind(at) == JsonTape.NULL;
    }

    /** A string's value ({@link #isString}). */
    String string() {
        return tape.string(at);
    }

    /** A boolean's value ({@link #isBool}). */
    boolean bool() {
        return tape.kind(at) == JsonTape.TRUE;
    }

    /** A number's value ({@link #isNumber}), read from the text at each call: a caller that asks twice holds it. */
    Json.Num number() {
        return tape.number(at);
    }

    /** A whole number's value; null for any other value (read once). */
    @com.legend.base.Nullable Long integer() {
        if (!isNumber()) {
            return null;
        }
        Json.Num n = tape.number(at);
        return n.isInteger() ? n.longValue() : null;
    }

    /** An array's items, in order, each peeked as {@link #field} peeks (none taken); none for any other value. */
    List<Node> items() {
        List<Node> out = new ArrayList<>();
        if (isArray()) {
            for (int i = at + 1, end = tape.end(at); i < end; i = tape.end(i)) {
                out.add(new Node(tape, i));
            }
        }
        return out;
    }

    /** An object's field, peeked: not taken, so its object's {@link Wire} still reads it; null when absent, and for
     *  any value that is not an object. */
    @com.legend.base.Nullable Node field(String key) {
        if (!isObject()) {
            return null;
        }
        int f = tape.field(at, key);
        return f < 0 ? null : new Node(tape, f);
    }

    /** An object's {@code _type}, peeked, when it is a string; null otherwise (absent, another kind, not an
     *  object). */
    @com.legend.base.Nullable String type() {
        return string("_type");
    }

    /** An object's field {@code key}, peeked, when it is a string; null otherwise (absent, another kind, not an
     *  object). */
    @com.legend.base.Nullable String string(String key) {
        Node f = field(key);
        return f != null && f.isString() ? f.string() : null;
    }

    /** The value as a tree, as {@link Json#parse} builds it: for a field kept as JSON. */
    Json.Node json() {
        return tape.node(at);
    }

    /** Where the value is in the text ({@code ", at line 3, column 17"}), as a refusal ends; empty for a value a
     *  reader made. */
    String place() {
        String p = tape.place(at);
        return p == null ? "" : ", at " + p;
    }
}
