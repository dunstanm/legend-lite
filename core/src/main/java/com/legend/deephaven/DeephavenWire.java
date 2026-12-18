// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.deephaven;

import com.legend.json.Json;

import java.util.Base64;
import java.util.LinkedHashMap;

/**
 * The pieces of a Deephaven statement that only its sender knows (docs/DEEPHAVEN_PLAN_2026_10_22.md DH11, DH21): an
 * operation's result exported under an id of the sending session, and that export's ticket. It sends nothing: how the
 * bytes travel is the sender's.
 *
 * <p>The plan's statement request ({@link DeephavenRequests}) is its one reader: it writes each with a placeholder id
 * and lists the place, so a session fills its own id in and encodes no statement. The functions that built and checked
 * a whole send here on the Deephaven branch ({@code batch}, {@code keys}, {@code send}, {@code stored},
 * {@code created}, {@code made}, and the reader of an Arrow schema) had no caller but their tests once the plan
 * carried the request's bytes, and did not land (2026-12-18, docs/designs/2026-12-18-deephaven-landing-phase-2.md,
 * answer 3). Nor did the three that wrote a session's own messages (the ticket a read of an export's rows names, the
 * requests that publish and release an export): they are the driver's, in no plan
 * (docs/designs/2026-12-17-deephaven-statement-request.md, amended 2026-12-18).
 */
public final class DeephavenWire {

    private DeephavenWire() {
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

    /** An export's ticket: {@code e} and the id, a 32-bit little-endian number the sending session chose. */
    static byte[] exportTicket(int exportId) {
        if (exportId <= 0) {
            throw new IllegalArgumentException("a Deephaven export id is positive, not " + exportId);
        }
        return new byte[] {'e', (byte) exportId, (byte) (exportId >>> 8), (byte) (exportId >>> 16),
                (byte) (exportId >>> 24)};
    }

    private static Json.Obj ticket(byte[] bytes) {
        LinkedHashMap<String, Json.Node> t = new LinkedHashMap<>();
        t.put("ticket", new Json.Str(Base64.getEncoder().encodeToString(bytes)));
        return new Json.Obj(t);
    }
}
