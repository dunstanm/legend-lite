// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.json;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A JSON text read once into a flat index, for a reader that builds its own records from the text and has no use for a
 * tree of nodes (the protocol's model reader, {@code com.legend.protocol.ModelReader}). Each value of the text, in the
 * order written, is a number {@code v} with four slots beside it and no object of its own: its kind, the value after
 * its last ({@link #end}: an object's fields and an array's items are the values from {@code v + 1} to its end, one
 * after another's end), its place in the text, its key when it is an object's field, and its string when it is one.
 * A number is read from its characters when a reader asks for it ({@link #number}), and a subtree becomes a
 * {@link Json.Node} only when a reader keeps it as JSON ({@link #node}).
 *
 * <p>The text is checked as {@link Json#parse} checks it, by the same parser and with the same messages and places;
 * a key an object repeats is answered as {@link Json#parse} answers it, its last value at its first place
 * ({@link #shadowed}). (2026-12-16: a 9.5 MB model's JSON was a tree of 130 thousand maps, read again by a walk
 * that brought older shapes current and by the model reader; the records are now read from this index, the older
 * shapes inside the readers: {@code docs/designs/2026-12-16-pmcd-one-pass-reader.md}.)
 */
public final class JsonTape {

    /** A value's kind ({@link #kind}). */
    public static final int OBJECT = 0;
    public static final int ARRAY = 1;
    public static final int STRING = 2;
    public static final int NUMBER = 3;
    public static final int TRUE = 4;
    public static final int FALSE = 5;
    public static final int NULL = 6;

    private static final int KIND = 7;
    private static final int SHADOW = 8;
    private static final int FIELD = 16;
    private static final int SHIFT = 5;
    /** The most fields an object's repeated keys are found among one by one; past it, through a map. */
    private static final int FEW = 16;
    /**
     * The index's arrays in chunks of 2^BITS values (16,384): a chunk of ints is 64 kilobytes, of references 64 or 128,
     * so the index of a model of megabytes is many small arrays, never four of megabytes. A JVM's collector allocates
     * an array past half a region apart (G1's "humongous" objects: past a megabyte at a heap of a few gigabytes), and
     * such an allocation can start a cycle of marking the whole heap: the index in four arrays of two megabytes started
     * 54 in 40 runs of the Studio routes where the tree it replaced started one, the collector's pauses three times as
     * long and every route in the process slower for them (measured 2026-12-16, a JVM in a process of its own).
     */
    private static final int BITS = 14;
    private static final int CHUNK = 1 << BITS;
    private static final int MASK = CHUNK - 1;
    /** The most values the first chunk holds to begin with (it doubles, up to a chunk). */
    private static final int FIRST = 1024;

    private final String text;
    private final boolean placed;
    /** each value's end, its kind, whether it is an object's field and whether a later field shadows it:
     *  {@code end << SHIFT | FIELD | SHADOW | kind}; value {@code v} at {@code [v >>> BITS][v & MASK]}, as in each array
     *  here */
    private int[][] meta;
    /** each value's first character's place in the text */
    private int[][] at;
    /** each object field's key (a value that is no field has none: {@link #FIELD}) */
    private String[][] keys;
    /** each string's value */
    private String[][] strings;
    private int size;

    private JsonTape(String text, Json.Config config, boolean placed) {
        this.text = text;
        this.placed = placed;
        // the first chunk's room: a value for every 16 characters or so (a model's JSON: 9.5 million characters, 493
        // thousand values), never more than FIRST to begin with -- a text that is one long string, a compile request's
        // Pure text, holds three values
        int first = Integer.highestOneBit(Math.min(Math.max(16, text.length() / 16), FIRST));
        this.meta = new int[][] {new int[first]};
        this.at = new int[][] {new int[first]};
        this.keys = new String[][] {new String[first]};
        this.strings = new String[][] {new String[first]};
        Json.Parser p = new Json.Parser(text, config);
        p.skipWs();
        value(p, null);
        p.skipWs();
        if (p.pos < text.length()) {
            throw p.error("Unexpected trailing content");
        }
    }

    /** {@code text} read, or refused as {@link Json#parse} refuses it (its message and its place). */
    public static JsonTape of(String text, Json.Config config) {
        return new JsonTape(text, config, true);
    }

    /**
     * {@code json} written and read again: a value a reader made, not one a text held, so no {@link #place} names
     * anywhere in it.
     */
    public static JsonTape of(Json.Node json) {
        return new JsonTape(Json.toCompact(json), new Json.Config(Integer.MAX_VALUE), false);
    }

    /** The document's value: the first. */
    public int root() {
        return 0;
    }

    public int kind(int v) {
        return meta(v) & KIND;
    }

    /** The value after {@code v}'s last: its next sibling, or its container's end. */
    public int end(int v) {
        return meta(v) >>> SHIFT;
    }

    /**
     * Whether a later field of {@code v}'s object has {@code v}'s key: a reader asks for a key's LAST value
     * ({@link Json#parse} keeps the last value of a repeated key), so a field shadowed is no field.
     */
    public boolean shadowed(int v) {
        return (meta(v) & SHADOW) != 0;
    }

    /** {@code v}'s key, when an object's field; null otherwise. */
    public @com.legend.base.Nullable String key(int v) {
        return (meta(v) & FIELD) != 0 ? keyOf(v) : null;
    }

    /** A string's value. */
    public String string(int v) {
        String s = strings[v >>> BITS][v & MASK];
        if (s == null) {
            throw new IllegalStateException("JSON value " + v + " is not a string");
        }
        return s;
    }

    /** A number's value, read from its characters now (the text passed the grammar). */
    public Json.Num number(int v) {
        return Json.Parser.numberAt(text, offset(v));
    }

    /** The place in the text of {@code v}'s first character. */
    public int offset(int v) {
        return at[v >>> BITS][v & MASK];
    }

    public String text() {
        return text;
    }

    /**
     * {@code v}'s line and column in the text, as a refusal names them ({@code "line 3, column 17"}); null for a
     * value a reader made ({@link #of(Json.Node)}).
     */
    public @com.legend.base.Nullable String place(int v) {
        if (!placed) {
            return null;
        }
        int line = 1;
        int lineStart = 0;
        int to = offset(v);
        for (int i = 0; i < to; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lineStart = i + 1;
            }
        }
        return "line " + line + ", column " + (to - lineStart + 1);
    }

    /** The field {@code key} of the object {@code obj} (its last, when repeated); -1 when it has none. */
    public int field(int obj, String key) {
        int end = end(obj);
        for (int f = obj + 1; f < end; f = end(f)) {
            if (named(f, key)) {
                return f;
            }
        }
        return -1;
    }

    /** Whether {@code f}, an object's field, is its field {@code key}: its key, and not {@link #shadowed}. */
    public boolean named(int f, String key) {
        return (meta(f) & SHADOW) == 0 && sameKey(keyOf(f), key);
    }

    /** Whether {@code a}, an object's key, is {@code key}: the same string, or one with its characters. */
    public static boolean sameKey(String a, String key) {
        return a == key || a.length() == key.length() && a.equals(key);
    }

    /** {@code v} and what it holds as a tree, as {@link Json#parse} would have built it. */
    public Json.Node node(int v) {
        return switch (kind(v)) {
            case OBJECT -> {
                LinkedHashMap<String, Json.Node> fields = new LinkedHashMap<>();
                for (int f = v + 1, end = end(v); f < end; f = end(f)) {
                    // put in the order written: a repeated key keeps its first place and its last value, as parse's
                    fields.put(keyOf(f), node(f));
                }
                yield new Json.Obj(fields);
            }
            case ARRAY -> {
                List<Json.Node> items = new ArrayList<>();
                for (int i = v + 1, end = end(v); i < end; i = end(i)) {
                    items.add(node(i));
                }
                yield new Json.Arr(items);
            }
            case STRING -> new Json.Str(string(v));
            case NUMBER -> number(v);
            case TRUE -> new Json.Bool(true);
            case FALSE -> new Json.Bool(false);
            case NULL -> Json.Null.INSTANCE;
            default -> throw new IllegalStateException("no JSON kind " + kind(v));
        };
    }

    // ---------------------------------------------------------------------
    // Reading the text: Json.parse's grammar, a value's slots for its node
    // ---------------------------------------------------------------------

    private int meta(int v) {
        return meta[v >>> BITS][v & MASK];
    }

    /** An object field's key. */
    private String keyOf(int f) {
        return keys[f >>> BITS][f & MASK];
    }

    private void shadow(int f) {
        meta[f >>> BITS][f & MASK] |= SHADOW;
    }

    private int add(@com.legend.base.Nullable String key, int offset) {
        int v = size;
        int c = v >>> BITS;
        int i = v & MASK;
        if (c == 0 ? i == meta[0].length : i == 0) {
            room(c);
        }
        size = v + 1;
        at[c][i] = offset;
        if (key != null) {
            keys[c][i] = key;
        }
        return v;
    }

    /** Room for value {@code c << BITS} on: the first chunk doubled while it is smaller than a chunk, else chunk
     *  {@code c} made (the chunks' list doubled when full; it holds one for every 16,384 values). */
    private void room(int c) {
        if (c == 0) {
            int n = meta[0].length * 2;
            meta[0] = java.util.Arrays.copyOf(meta[0], n);
            at[0] = java.util.Arrays.copyOf(at[0], n);
            keys[0] = java.util.Arrays.copyOf(keys[0], n);
            strings[0] = java.util.Arrays.copyOf(strings[0], n);
            return;
        }
        if (c == meta.length) {
            meta = java.util.Arrays.copyOf(meta, c * 2);
            at = java.util.Arrays.copyOf(at, c * 2);
            keys = java.util.Arrays.copyOf(keys, c * 2);
            strings = java.util.Arrays.copyOf(strings, c * 2);
        }
        meta[c] = new int[CHUNK];
        at[c] = new int[CHUNK];
        keys[c] = new String[CHUNK];
        strings[c] = new String[CHUNK];
    }

    private void value(Json.Parser p, @com.legend.base.Nullable String key) {
        p.skipWs();
        if (p.pos >= text.length()) {
            throw p.error("Unexpected end of input");
        }
        int v = add(key, p.pos);
        int kind;
        switch (text.charAt(p.pos)) {
            case '{' -> {
                object(p);
                kind = OBJECT;
            }
            case '[' -> {
                array(p);
                kind = ARRAY;
            }
            case '"' -> {
                strings[v >>> BITS][v & MASK] = p.parseString();
                kind = STRING;
            }
            case 't', 'f' -> kind = p.parseBool().value() ? TRUE : FALSE;
            case 'n' -> {
                p.parseNull();
                kind = NULL;
            }
            default -> {
                p.scanNumber();
                kind = NUMBER;
            }
        }
        meta[v >>> BITS][v & MASK] = size << SHIFT | (key != null ? FIELD : 0) | kind;
    }

    private void object(Json.Parser p) {
        p.expect('{');
        p.enterContainer();
        p.skipWs();
        if (p.peek() == '}') {
            p.pos++;
            p.leaveContainer();
            return;
        }
        int first = size;
        int fields = 0;
        Map<String, Integer> many = null;
        while (true) {
            p.skipWs();
            String key = p.parseString();
            p.skipWs();
            p.expect(':');
            int f = size;
            value(p, key);
            // a key written again shadows its earlier field (parse keeps the last value)
            if (++fields <= FEW) {
                for (int g = first; g < f; g = end(g)) {
                    if (!shadowed(g) && sameKey(keyOf(g), key)) {
                        shadow(g);
                        break;
                    }
                }
            } else {
                if (many == null) {
                    many = new HashMap<>();
                    for (int g = first; g < f; g = end(g)) {
                        if (!shadowed(g)) {
                            many.put(keyOf(g), g);
                        }
                    }
                }
                Integer earlier = many.put(key, f);
                if (earlier != null) {
                    shadow(earlier);
                }
            }
            p.skipWs();
            char c = p.next();
            if (c == ',') {
                continue;
            }
            if (c == '}') {
                p.leaveContainer();
                return;
            }
            throw p.error("Expected ',' or '}' in object");
        }
    }

    private void array(Json.Parser p) {
        p.expect('[');
        p.enterContainer();
        p.skipWs();
        if (p.peek() == ']') {
            p.pos++;
            p.leaveContainer();
            return;
        }
        while (true) {
            value(p, null);
            p.skipWs();
            char c = p.next();
            if (c == ',') {
                continue;
            }
            if (c == ']') {
                p.leaveContainer();
                return;
            }
            throw p.error("Expected ',' or ']' in array");
        }
    }
}
