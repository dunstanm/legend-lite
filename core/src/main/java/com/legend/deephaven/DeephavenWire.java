// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.deephaven;

import com.legend.json.Json;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;

/**
 * The pieces of a Deephaven request that only its sender knows (docs/DEEPHAVEN_PLAN_2026_10_22.md DH11, DH21, DH22):
 * an operation's result exported under an id of the sending session, the ticket a read of an export's rows names, the
 * request that publishes an export under a shared name, and the request that releases it. It sends nothing: how the
 * bytes travel is the sender's.
 *
 * <p>The plan's statement request ({@link DeephavenRequests}) is its one reader: it writes each of these with a
 * placeholder id and lists the place, so a session fills its own id in and encodes nothing. The functions that built
 * and checked a whole send here on the Deephaven branch ({@code batch}, {@code keys}, {@code send}, {@code stored},
 * {@code created}, {@code made}, and the reader of an Arrow schema) had no caller but their tests once the plan
 * carried the request's bytes, and did not land (2026-12-18, docs/designs/2026-12-18-deephaven-landing-phase-2.md,
 * question 3).
 */
public final class DeephavenWire {

    private DeephavenWire() {
    }

    /** The ticket Arrow Flight's {@code DoGet} reads the export {@code exportId}'s rows by (DH23): Flight's
     *  {@code Ticket} is Deephaven's, one field of bytes numbered 1, so it is written by the same row. */
    public static byte[] doGet(int exportId) {
        LinkedHashMap<String, Json.Node> fields = new LinkedHashMap<>();
        fields.put("ticket", new Json.Str(Base64.getEncoder().encodeToString(exportTicket(exportId))));
        return ProtoWire.write("Ticket", new Json.Obj(fields));
    }

    /** {@code op} with its result exported as {@code exportId}. */
    static Json.Obj exported(Json.Obj op, int exportId) {
        String name = op.fields().keySet().iterator().next();
        LinkedHashMap<String, Json.Node> body = new LinkedHashMap<>(op.getObj(name).fields());
        body.put("resultId", ticket(exportTicket(exportId)));
        LinkedHashMap<String, Json.Node> wrapped = new LinkedHashMap<>();
        wrapped.put(name, new Json.Obj(body));
        return new Json.Obj(wrapped);
    }

    /** The request that publishes the export {@code exportId} under {@code name}, a shared ticket another session (the
     *  JS library's, in the tab) opens. The name lives as long as the export: releasing the export ends it, and the
     *  server refuses to release the name itself (measured on Deephaven 42.7, 2026-10-23). */
    public static byte[] publish(int exportId, String name) {
        LinkedHashMap<String, Json.Node> fields = new LinkedHashMap<>();
        fields.put("sourceId", ticket(exportTicket(exportId)));
        fields.put("resultId", ticket(sharedTicket(name)));
        return ProtoWire.write("PublishRequest", new Json.Obj(fields));
    }

    /** The request that releases the export {@code exportId}, and with it any name it was published under. */
    public static byte[] releaseExport(int exportId) {
        LinkedHashMap<String, Json.Node> fields = new LinkedHashMap<>();
        fields.put("id", ticket(exportTicket(exportId)));
        return ProtoWire.write("ReleaseRequest", new Json.Obj(fields));
    }

    /** An export's ticket: {@code e} and the id, a 32-bit little-endian number the sending session chose. */
    static byte[] exportTicket(int exportId) {
        if (exportId <= 0) {
            throw new IllegalArgumentException("a Deephaven export id is positive, not " + exportId);
        }
        return new byte[] {'e', (byte) exportId, (byte) (exportId >>> 8), (byte) (exportId >>> 16),
                (byte) (exportId >>> 24)};
    }

    /** A shared ticket: {@code h/} and the name. */
    static byte[] sharedTicket(String name) {
        if (!name.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("a shared Deephaven name is 1 to 64 letters, digits, _ and -, not '"
                    + name + "'");
        }
        return ("h/" + name).getBytes(StandardCharsets.UTF_8);
    }

    private static Json.Obj ticket(byte[] bytes) {
        LinkedHashMap<String, Json.Node> t = new LinkedHashMap<>();
        t.put("ticket", new Json.Str(Base64.getEncoder().encodeToString(bytes)));
        return new Json.Obj(t);
    }
}
