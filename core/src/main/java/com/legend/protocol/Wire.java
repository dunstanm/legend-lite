// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.protocol;

import com.legend.json.Json;
import com.legend.json.JsonTape;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * One protocol JSON object being READ (the model reader's cursor, {@link ModelReader}): every field
 * the reader takes is marked, and {@link #done} refuses the object when a field was left untaken --
 * naming it. A field the reader has no rule for is never dropped, and a value it cannot map is never
 * guessed: both are refused by name ({@link #refuse}). A field the emitter writes as a CONSTANT is
 * taken through {@link #constant}, which refuses any other value, because the record could not carry
 * it back to the wire.
 *
 * <p>The object is read from the text's index ({@link JsonTape}), never from a tree: a field is found among the
 * object's fields there (the field after the last one taken first, for a reader that asks in the written order),
 * marked taken by a bit, and read from its slots; a refusal names the line and the column of what it refuses
 * (2026-12-16, {@code docs/designs/2026-12-16-pmcd-one-pass-reader.md}): of the value refused where the refusing
 * reader holds it, else -- a check over values already read, a record's own rule -- of the innermost object a rule was
 * reading ({@link #read}).
 *
 * <p>Absent optional fields read as {@code null}; the caller maps them to the record's own absent
 * value. The reader is pure: no I/O, no regex.
 */
final class Wire {

    private final JsonTape t;
    /** the object's value in the index */
    private final int obj;
    /** Where the object is, as a refusal names it: given for an object read on its own; for a nested object, its
     *  parent's place and its key, written only when a refusal asks for it ({@link #where()}). */
    private final @com.legend.base.Nullable String where;
    private final @com.legend.base.Nullable Wire parent;
    private final @com.legend.base.Nullable String key;
    /** The fields taken, a bit for each by its place among the object's fields: the first 64 here, any after them
     *  in {@link #more}. */
    private long taken;
    private long @com.legend.base.Nullable [] more;
    /** The field after the last one taken, and its place: where the next look starts. */
    private int next;
    private int nextPlace;

    private Wire(JsonTape t, int obj, @com.legend.base.Nullable String where, @com.legend.base.Nullable Wire parent,
            @com.legend.base.Nullable String key) {
        this.t = t;
        this.obj = obj;
        this.where = where;
        this.parent = parent;
        this.key = key;
        this.next = obj + 1;
    }

    /** {@code node} as an object, refused when it is anything else. */
    static Wire of(Node node, String where) {
        if (node.isObject()) {
            return new Wire(node.tape, node.at, where, null, null);
        }
        throw refuseAt(where + " is not a JSON object: " + abbreviate(node), node);
    }

    /** {@code v}, this object's field {@code key}, as an object, refused when it is anything else -- {@link #of}
     *  at {@code where() + "." + key}, the place written only for a refusal. */
    private Wire child(int v, String key) {
        if (t.kind(v) == JsonTape.OBJECT) {
            return new Wire(t, v, null, this, key);
        }
        throw refuseAt(where() + "." + key + " is not a JSON object: " + abbreviate(new Node(t, v)), v);
    }

    /** A refusal of the JSON: a named reason, never a guess, and where in the text the refused value is. */
    static final class Refusal extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        /** Whether the message names its place, or the JSON is no text's and none can be named; when not, the rule
         *  reading the innermost object names that object's ({@link #read}). */
        final boolean placed;

        Refusal(String message, boolean placed) {
            super(message);
            this.placed = placed;
        }
    }

    /** The refusal every reader raises: a named reason, never a guess; the place, of the innermost object a rule is
     *  reading, added by that rule ({@link #read}). */
    static Refusal refuse(String why) {
        return new Refusal("protocol JSON: " + why, false);
    }

    /** {@link #refuse}, ending with the place of {@code node} in the text. */
    static Refusal refuseAt(String why, Node node) {
        return new Refusal("protocol JSON: " + why + node.place(), true);
    }

    /** {@link #refuse}, ending with the place of {@code v} in the text. */
    private Refusal refuseAt(String why, int v) {
        return new Refusal("protocol JSON: " + why + at(v), true);
    }

    /** {@link #refuse}, ending with the place of this object in the text. */
    Refusal refuseHere(String why) {
        return refuseAt(why, obj);
    }

    /** {@code read}'s answer; a refusal it raises that names no place given this object's: the object a check over
     *  its values refused, when no reader within it held a value to name. */
    <V> V placing(java.util.function.Supplier<V> read) {
        try {
            return read.get();
        } catch (Refusal r) {
            if (r.placed) {
                throw r;
            }
            Refusal placed = new Refusal(r.getMessage() + at(obj), true);
            placed.initCause(r);
            throw placed;
        }
    }

    /** This object read by {@code rule}, every field taken ({@link #done}); a refusal it raises naming no place given
     *  this object's ({@link #placing}). */
    <V> V read(Function<Wire, ? extends V> rule) {
        return placing(() -> done(rule.apply(this)));
    }

    /** This object read by the rule its {@code _type}, {@code type}, names in {@code table} ({@link #read(Function)});
     *  refused at this object's place when none does. */
    <V> V read(Map<String, ? extends Function<Wire, ? extends V>> table, @com.legend.base.Nullable String type,
            String family) {
        Function<Wire, ? extends V> rule = type == null ? null : table.get(type);
        if (rule == null) {
            throw refuseHere(noRule(family, type));
        }
        return read(rule);
    }

    /** The object, as a tree of its own (a reader that keeps it as JSON). */
    Json.Obj json() {
        return (Json.Obj) t.node(obj);
    }

    /** The object, as a node: its fields peeked, none taken. */
    Node node() {
        return new Node(t, obj);
    }

    String where() {
        String w = where;
        return w != null ? w : java.util.Objects.requireNonNull(parent).where() + "." + key;
    }

    /** {@code ", at line L, column C"}: where {@code v} is in the text; empty for JSON a reader made. */
    private String at(int v) {
        String p = t.place(v);
        return p == null ? "" : ", at " + p;
    }

    // ---------------------------------------------------------------------
    // Finding and taking a field
    // ---------------------------------------------------------------------

    /**
     * The field {@code key} (its value in the index), taken when {@code take}; -1 when the object has none. The look
     * starts at the field after the last one taken and comes round to it: a reader asking in the written order finds
     * each field first.
     */
    private int find(String key, boolean take) {
        int end = t.end(obj);
        int f = next;
        int place = nextPlace;
        for (; f < end; f = t.end(f), place++) {
            if (t.named(f, key)) {
                return found(f, place, take);
            }
        }
        f = obj + 1;
        place = 0;
        for (int stop = next; f < stop; f = t.end(f), place++) {
            if (t.named(f, key)) {
                return found(f, place, take);
            }
        }
        return -1;
    }

    private int found(int f, int place, boolean take) {
        if (take) {
            mark(place);
            next = t.end(f);
            nextPlace = place + 1;
        }
        return f;
    }

    /** Marks the field at {@code place} taken; whether it was not taken before. */
    private boolean mark(int place) {
        if (place < 64) {
            long bit = 1L << place;
            boolean fresh = (taken & bit) == 0;
            taken |= bit;
            return fresh;
        }
        int word = (place - 64) >>> 6;
        long[] m = more;
        if (m == null || m.length <= word) {
            m = m == null ? new long[word + 1] : java.util.Arrays.copyOf(m, word + 1);
            more = m;
        }
        long bit = 1L << (place & 63);
        boolean fresh = (m[word] & bit) == 0;
        m[word] |= bit;
        return fresh;
    }

    private boolean isTaken(int place) {
        if (place < 64) {
            return (taken & (1L << place)) != 0;
        }
        int word = (place - 64) >>> 6;
        long[] m = more;
        return m != null && word < m.length && (m[word] & (1L << (place & 63))) != 0;
    }

    /** A required field, taken: its value in the index. */
    private int need(String key) {
        int f = find(key, true);
        if (f < 0) {
            throw refuseHere(where() + " has no '" + key + "'");
        }
        return f;
    }

    boolean has(String key) {
        return find(key, false) >= 0;
    }

    /** The object's keys, in the order written; a key written twice, once, at its first place (where a tree's map
     *  keeps it: its value is still the last written, as {@link #take} reads it). */
    List<String> keys() {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (int f = obj + 1, end = t.end(obj); f < end; f = t.end(f)) {
            out.add(java.util.Objects.requireNonNull(t.key(f)));
        }
        return new ArrayList<>(out);
    }

    /**
     * The fields not yet taken, as an object, every one of them taken now: for a rule that reads the rest of
     * this object as another shape (an older spelling read through today's rule, which then refuses what it
     * does not take).
     */
    Json.Obj rest() {
        LinkedHashMap<String, Json.Node> out = new LinkedHashMap<>();
        int place = 0;
        for (int f = obj + 1, end = t.end(obj); f < end; f = t.end(f), place++) {
            if (!t.shadowed(f) && mark(place)) {
                out.put(java.util.Objects.requireNonNull(t.key(f)), t.node(f));
            }
        }
        return new Json.Obj(out);
    }

    /** The object's {@code _type}, taken; {@code null} when it has none. */
    @com.legend.base.Nullable String type() {
        return optStr("_type");
    }

    /** A required field, taken. */
    Node take(String key) {
        return new Node(t, need(key));
    }

    /** An optional field, taken; {@code null} when absent (a JSON {@code null} is returned as itself). */
    @com.legend.base.Nullable Node opt(String key) {
        int f = find(key, true);
        return f < 0 ? null : new Node(t, f);
    }

    String str(String key) {
        return asStr(need(key), key);
    }

    @com.legend.base.Nullable String optStr(String key) {
        int f = find(key, true);
        return f < 0 ? null : asStr(f, key);
    }

    boolean bool(String key) {
        return asBool(need(key), key);
    }

    @com.legend.base.Nullable Boolean optBool(String key) {
        int f = find(key, true);
        return f < 0 ? null : asBool(f, key);
    }

    long lng(String key) {
        return asLong(need(key), key);
    }

    @com.legend.base.Nullable Long optLong(String key) {
        int f = find(key, true);
        return f < 0 ? null : asLong(f, key);
    }

    int integer(String key) {
        return Math.toIntExact(lng(key));
    }

    @com.legend.base.Nullable Integer optInt(String key) {
        Long v = optLong(key);
        return v == null ? null : Integer.valueOf(Math.toIntExact(v));
    }

    /** A number's exact value, as written (a decimal keeps its digits). */
    BigDecimal decimal(String key) {
        Node v = take(key);
        return v.isNumber() ? exact(v, "") : exact(v, where() + "." + key);
    }

    /** A number a record holds as a {@code double} (its sign kept, {@code -0.0} included). */
    double dbl(String key) {
        Node v = take(key);
        return v.isNumber() ? asDouble(v, "") : asDouble(v, where() + "." + key);
    }

    static double asDouble(Node v, String what) {
        if (v.isNumber()) {
            Json.Num n = v.number();
            // the token, not the BigDecimal: a decimal has no negative zero
            return n.token() != null ? Double.parseDouble(n.token()) : n.doubleValue();
        }
        throw refuseAt(what + " is not a number: " + abbreviate(v), v);
    }

    List<Node> arr(String key) {
        return asArr(need(key), key);
    }

    @com.legend.base.Nullable List<Node> optArr(String key) {
        int f = find(key, true);
        return f < 0 ? null : asArr(f, key);
    }

    /** An optional array, read as empty when absent. */
    List<Node> arrOrEmpty(String key) {
        List<Node> a = optArr(key);
        return a == null ? List.of() : a;
    }

    List<String> strings(String key) {
        return strings(arr(key), key);
    }

    @com.legend.base.Nullable List<String> optStrings(String key) {
        List<Node> a = optArr(key);
        return a == null ? null : strings(a, key);
    }

    private List<String> strings(List<Node> a, String key) {
        List<String> out = new ArrayList<>(a.size());
        for (Node n : a) {
            out.add(asStr(n, key + "[]"));
        }
        return out;
    }

    /** Each item of a required array, read by {@code read}. */
    <T> List<T> list(String key, Function<Node, T> read) {
        return each(need(key), key, read);
    }

    /** Each item of an optional array; {@code null} when absent. */
    <T> @com.legend.base.Nullable List<T> optList(String key, Function<Node, T> read) {
        int f = find(key, true);
        return f < 0 ? null : each(f, key, read);
    }

    /** Each item of an optional array, empty when absent. */
    <T> List<T> listOrEmpty(String key, Function<Node, T> read) {
        List<T> l = optList(key, read);
        return l == null ? List.of() : l;
    }

    private <T> List<T> each(int a, String key, Function<Node, T> read) {
        if (t.kind(a) != JsonTape.ARRAY) {
            throw refuseAt(where() + "." + key + " is not an array: " + abbreviate(new Node(t, a)), a);
        }
        int end = t.end(a);
        int n = 0;
        for (int i = a + 1; i < end; i = t.end(i)) {
            n++;
        }
        List<T> out = new ArrayList<>(n);
        for (int i = a + 1; i < end; i = t.end(i)) {
            out.add(read.apply(new Node(t, i)));
        }
        return out;
    }

    /** A nested object (the caller reads it and calls {@link #done}). */
    Wire obj(String key) {
        return child(need(key), key);
    }

    @com.legend.base.Nullable Wire optObj(String key) {
        int f = find(key, true);
        return f < 0 ? null : child(f, key);
    }

    /** {@code sourceInformation}, or {@code null} when the JSON carries none. */
    @com.legend.base.Nullable SourceInfo span() {
        return span("sourceInformation");
    }

    /** A span-valued field, or {@code null} when absent -- or written as a JSON {@code null}, which the engine reads
     *  as none (older JSON writes it so). */
    @com.legend.base.Nullable SourceInfo span(String key) {
        int f = find(key, true);
        return f < 0 || t.kind(f) == JsonTape.NULL ? null : sourceInfo(child(f, key));
    }

    /** A field the emitter writes as a constant: taken, and refused when it holds anything else. */
    void constant(String key, String expected) {
        int f = need(key);
        String v = asStr(f, key);
        if (!v.equals(expected)) {
            throw refuseAt(where() + "." + key + " is '" + v + "', the only readable value is '" + expected + "'",
                    f);
        }
    }

    /** A boolean field the emitter writes as a constant. */
    void constant(String key, boolean expected) {
        int f = need(key);
        if (asBool(f, key) != expected) {
            throw refuseAt(where() + "." + key + " is " + !expected + ", the only readable value is " + expected,
                    f);
        }
    }

    /** An array field the emitter always writes empty. */
    void emptyArray(String key) {
        int f = need(key);
        if (!asArr(f, key).isEmpty()) {
            throw refuseAt(where() + "." + key + " is not empty: no record carries it", f);
        }
    }

    /** An array field the emitter always writes empty, which older JSON may leave out (where the engine's class
     *  starts it empty). */
    void emptyOrAbsent(String key) {
        int f = find(key, true);
        if (f >= 0 && !asArr(f, key).isEmpty()) {
            throw refuseAt(where() + "." + key + " is not empty: no record carries it", f);
        }
    }

    /** Every field taken, or the read is refused naming the first one left, in the order written. */
    <T extends @com.legend.base.Nullable Object> T done(T result) {
        int place = 0;
        for (int f = obj + 1, end = t.end(obj); f < end; f = t.end(f), place++) {
            if (!t.shadowed(f) && !isTaken(place)) {
                throw refuseAt(where() + " has a field no reader rule takes: '" + t.key(f) + "'", f);
            }
        }
        return result;
    }

    // ---------------------------------------------------------------------
    // Scalars
    // ---------------------------------------------------------------------

    String asStr(Node n, String key) {
        if (n.isString()) {
            return n.string();
        }
        throw refuseAt(where() + "." + key + " is not a string: " + abbreviate(n), n);
    }

    private String asStr(int v, String key) {
        if (t.kind(v) == JsonTape.STRING) {
            return t.string(v);
        }
        throw refuseAt(where() + "." + key + " is not a string: " + abbreviate(new Node(t, v)), v);
    }

    private boolean asBool(int v, String key) {
        int k = t.kind(v);
        if (k == JsonTape.TRUE || k == JsonTape.FALSE) {
            return k == JsonTape.TRUE;
        }
        throw refuseAt(where() + "." + key + " is not a boolean: " + abbreviate(new Node(t, v)), v);
    }

    private long asLong(int v, String key) {
        if (t.kind(v) == JsonTape.NUMBER) {
            Json.Num num = t.number(v);
            if (num.isInteger()) {
                return num.longValue();
            }
        }
        throw refuseAt(where() + "." + key + " is not an integer: " + abbreviate(new Node(t, v)), v);
    }

    private List<Node> asArr(int v, String key) {
        if (t.kind(v) == JsonTape.ARRAY) {
            return new Node(t, v).items();
        }
        throw refuseAt(where() + "." + key + " is not an array: " + abbreviate(new Node(t, v)), v);
    }

    /** A number's exact value: the decimal token when the JSON parser kept one. */
    static BigDecimal exact(Node v, String what) {
        if (!v.isNumber()) {
            throw refuseAt(what + " is not a number: " + abbreviate(v), v);
        }
        Json.Num n = v.number();
        if (n.decimalValue() != null) {
            return n.decimalValue();
        }
        if (n.token() != null) {
            return new BigDecimal(n.token());
        }
        return n.isInteger() ? BigDecimal.valueOf(n.longValue())
                : BigDecimal.valueOf(n.doubleValue());
    }

    /** {@code {endColumn, endLine, sourceId, startColumn, startLine}}, every field required. */
    static SourceInfo sourceInfo(Node node, String where) {
        return sourceInfo(of(node, where));
    }

    private static SourceInfo sourceInfo(Wire s) {
        SourceInfo out = new SourceInfo(s.str("sourceId"), s.integer("startLine"), s.integer("startColumn"),
                s.integer("endLine"), s.integer("endColumn"));
        return s.done(out);
    }

    static String abbreviate(@com.legend.base.Nullable Object n) {
        String s = n instanceof Node node ? Json.toCompact(node.json())
                : n instanceof Json.Node json ? Json.toCompact(json) : String.valueOf(n);
        return s.length() > 160 ? s.substring(0, 160) + "..." : s;
    }

    /** The entry of a {@code _type}-dispatch table that {@code type}, the {@code _type} of {@code node}, names; refused
     *  by name, at the node's place, when none does. */
    static <V> V rule(Map<String, V> table, @com.legend.base.Nullable String type, String family, Node node) {
        V r = type == null ? null : table.get(type);
        if (r == null) {
            throw refuseAt(noRule(family, type), node);
        }
        return r;
    }

    private static String noRule(String family, @com.legend.base.Nullable String type) {
        return "no reader rule for " + family + " _type '" + type + "' -- add the rule, do not drop it";
    }
}
