// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.deephaven;

import com.legend.json.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A DEEPHAVEN STATEMENT AS THE SERVER READS IT (docs/designs/2026-12-17-deephaven-statement-request.md, signed
 * 2026-12-17; the Deephaven branch's run-side design of 2026-11-16, §4): the planner's side of the Deephaven road. The
 * dialect writes a query's table operations as their JSON form ({@code DeephavenBatch}), which stays the statement's
 * text; this writes them as the bytes the server reads -- the protocol's binary form, by the one message table
 * ({@link DeephavenMessages}) -- with the places listed where a session writes the numbers only it knows: the id each
 * exported table is held under, a four-byte number in a five-byte ticket ({@link DeephavenWire#exportTicket}), so
 * filling one changes no length the encoder wrote. A session fills those places, sends the bytes as they are, checks
 * the answer against the declared tables (DH16) and reads the rows: it encodes nothing and plans nothing.
 *
 * <p>Two things are written, each a record of this package that the planner copies into the plan's own
 * ({@code planner.BinaryRequests}; this package reaches no plan type, the WebAssembly planner carries it):
 * <ul>
 *   <li>{@link #of}: a statement's {@link Statement} -- its {@code BatchTableRequest}; each table it exports, in order,
 *       the last its result, with the place its id is written, the operation it is and, for a store's table read, that
 *       table as its store declares it (the check of DH16); how many operations it holds, each answered once; and its
 *       identity, SHA-256 of the bytes with every id place zeroed: the name a session holds the made table by.</li>
 *   <li>{@link #session}: the session's own requests, the same in every plan, each its bytes and its places --
 *       {@code release} (an export let go), {@code fetch} (the Flight ticket a row read names), {@code publish} (an
 *       export published under a shared name for the live reader: the place of {@link #NAME_LENGTH} characters the
 *       session writes a fresh name in, after {@link #NAME_PREFIX}).</li>
 * </ul>
 * (On the Deephaven branch until 2026-12-18 this was {@code DeephavenSteps}: it wrote both, and the dialect's JSON
 * beside them, as one JSON document that was the statement's text -- a second plan inside the plan, which did not
 * land.)
 * Their first reader is the browser tab's session (engine-client/src/deephaven.ts, deephaven-requests.ts: the
 * landing's phase 2, docs/designs/2026-12-18-deephaven-landing-phase-2.md, unit 4), which fills, sends and checks a
 * statement's request, reads a result's rows and lets a table go; and, since phase 3's first unit (2026-12-18, the
 * engine and the live reader: docs/designs/2026-12-18-deephaven-landing-phase-3.md), publishes a result under a
 * shared name for the live reader to open.
 */
public final class DeephavenRequests {

    private DeephavenRequests() {
    }

    /** A statement as the server reads it. */
    public record Statement(byte[] bytes, List<Export> exports, int operations, String identity) {
    }

    /** One table a statement exports: the place of its id, its operation, and the store's table it reads, if one. */
    public record Export(int at, int op, @com.legend.base.Nullable Table declared) {
    }

    /** A store's table as its store declares it. */
    public record Table(String table, List<Column> columns) {
    }

    /** A declared column: its name in the made table, its name on the server, the Java type the server must hold it as
     *  and the type its store declares. */
    public record Column(String name, String column, String type, String declared) {
    }

    /** A request of the session's own and the place an export's id is written in it. */
    public record Filled(byte[] bytes, int export) {
    }

    /** The session's own requests; {@code publishName} is where the published name's own characters are written. */
    public record Session(Filled release, Filled fetch, Filled publish, int publishName) {
    }

    /** The characters of a published name a session writes ({@code [0-9a-z]}), after {@link #NAME_PREFIX}. */
    public static final int NAME_LENGTH = 24;

    /** What every published name begins with. */
    public static final String NAME_PREFIX = "legend-";

    /** The high byte of every placeholder id: an id place is the only five-byte run {@code e, k, 0, 0, PLACEHOLDER}. */
    private static final int PLACEHOLDER = 0x6c;

    /** {@code batch}, the dialect's operations for one statement, as the server reads them. */
    public static Statement of(String batch) {
        Json.Obj request = Json.parseObject(batch);
        if (!request.has("ops") || !java.util.Set.of("ops", "declared").containsAll(request.fields().keySet())) {
            throw new IllegalArgumentException("a Deephaven batch is its operations and the tables they read, not "
                    + request.fields().keySet());
        }
        List<Json.Obj> ops = new ArrayList<>();
        for (Json.Node n : request.getArr("ops").items()) {
            ops.add((Json.Obj) n);
        }
        if (ops.isEmpty()) {
            throw new IllegalArgumentException("a Deephaven plan with no operations");
        }
        Map<Integer, Json.Obj> declared = new LinkedHashMap<>();
        Json.Arr tables = request.getArrOr("declared", null);
        for (Json.Node n : tables == null ? List.<Json.Node>of() : tables.items()) {
            Json.Obj d = (Json.Obj) n;
            int op = d.getInt("op");
            if (op < 0 || op >= ops.size() || declared.put(op, d) != null) {
                throw new IllegalArgumentException("a Deephaven batch declares the table of operation " + op
                        + ", which it has not, or twice");
            }
        }
        // each export: every operation that reads a store's table (its answer checked against the declaration), then
        // the last, the statement's result, whether or not it is such a read -- each exported under a placeholder id of
        // its own
        int last = ops.size() - 1;
        List<Integer> exported = new ArrayList<>();
        for (int op : declared.keySet()) {
            if (op != last) {
                exported.add(op);
            }
        }
        exported.add(last);
        List<Json.Node> written = new ArrayList<>(ops);
        for (int i = 0; i < exported.size(); i++) {
            written.set(exported.get(i), DeephavenWire.exported(ops.get(exported.get(i)), placeholder(i)));
        }
        LinkedHashMap<String, Json.Node> fields = new LinkedHashMap<>();
        fields.put("ops", new Json.Arr(written));
        byte[] bytes = ProtoWire.write("BatchTableRequest", new Json.Obj(fields));
        byte[] zeroed = bytes.clone();
        List<Export> exports = new ArrayList<>();
        for (int i = 0; i < exported.size(); i++) {
            int at = place(bytes, placeholder(i), "export " + i + " of the statement");
            java.util.Arrays.fill(zeroed, at, at + 4, (byte) 0);
            Json.Obj d = declared.get(exported.get(i));
            exports.add(new Export(at, exported.get(i), d == null ? null : table(d)));
        }
        return new Statement(bytes, List.copyOf(exports), ops.size(), com.legend.cache.Hash.of(zeroed).hex());
    }

    /** A declared table as the dialect wrote it: its {@code table} and each column's four facts, no other key. */
    private static Table table(Json.Obj d) {
        if (!java.util.Set.of("op", "table", "columns").equals(d.fields().keySet())) {
            throw new IllegalArgumentException("a declared table is its operation, its name and its columns, not "
                    + d.fields().keySet());
        }
        List<Column> columns = new ArrayList<>();
        for (Json.Node n : d.getArr("columns").items()) {
            Json.Obj c = (Json.Obj) n;
            if (!java.util.Set.of("name", "column", "type", "declared").equals(c.fields().keySet())) {
                throw new IllegalArgumentException("a declared column is its name, its column, its type and its"
                        + " declared type, not " + c.fields().keySet());
            }
            columns.add(new Column(c.getString("name"), c.getString("column"), c.getString("type"),
                    c.getString("declared")));
        }
        return new Table(d.getString("table"), List.copyOf(columns));
    }

    /** The session's own requests, each its bytes and the places a session writes in: written afresh each call (a
     *  record of byte arrays is no constant, so none is held). */
    public static Session session() {
        byte[] release = DeephavenWire.releaseExport(placeholder(0));
        byte[] fetch = DeephavenWire.doGet(placeholder(0));
        String name = "z".repeat(NAME_LENGTH);
        byte[] publish = DeephavenWire.publish(placeholder(0), NAME_PREFIX + name);
        return new Session(new Filled(release, place(release, placeholder(0), "the release's export")),
                new Filled(fetch, place(fetch, placeholder(0), "the fetch's export")),
                new Filled(publish, place(publish, placeholder(0), "the publish's export")), nameAt(publish, name));
    }

    /** The placeholder id of the {@code i}-th id place: positive, its high byte {@link #PLACEHOLDER}. */
    private static int placeholder(int i) {
        if (i < 0 || i > 0xffff) {
            throw new IllegalArgumentException("a Deephaven statement exports at most 65536 tables, not " + (i + 1));
        }
        return PLACEHOLDER << 24 | i;
    }

    /** Where {@code id}'s four bytes stand in {@code bytes}, after its ticket's {@code e}: found exactly once, or
     *  refused by name (a place that could be mistaken is no place). */
    private static int place(byte[] bytes, int id, String what) {
        byte[] ticket = DeephavenWire.exportTicket(id);
        int found = -1;
        for (int i = 0; i + ticket.length <= bytes.length; i++) {
            if (java.util.Arrays.equals(bytes, i, i + ticket.length, ticket, 0, ticket.length)) {
                if (found >= 0) {
                    throw new IllegalStateException(what + "'s place is not one: its ticket stands twice in the bytes");
                }
                found = i + 1;
            }
        }
        if (found < 0) {
            throw new IllegalStateException(what + "'s ticket is not in the bytes written");
        }
        return found;
    }

    /** Where the published name's placeholder characters stand, found exactly once. */
    private static int nameAt(byte[] bytes, String placeholder) {
        byte[] p = placeholder.getBytes(StandardCharsets.US_ASCII);
        int found = -1;
        for (int i = 0; i + p.length <= bytes.length; i++) {
            if (java.util.Arrays.equals(bytes, i, i + p.length, p, 0, p.length)) {
                if (found >= 0) {
                    throw new IllegalStateException("the publish's name place is not one");
                }
                found = i;
            }
        }
        if (found < 0) {
            throw new IllegalStateException("the publish's name is not in the bytes written");
        }
        return found;
    }
}
