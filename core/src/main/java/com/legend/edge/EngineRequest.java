// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.edge;

import com.legend.json.Json;
import com.legend.json.JsonTape;
import com.legend.protocol.ModelReader;
import com.legend.protocol.Protocol;
import com.legend.protocol.ProtocolReader;
import com.legend.protocol.spec.LambdaFunction;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A LEGEND-ENGINE REQUEST'S BODY, INDEXED ONCE (docs/designs/2026-12-16-pmcd-one-pass-reader.md): the text read in one
 * pass into a flat index ({@link JsonTape}); its {@code model} and its lambdas read into records straight from that
 * index ({@link ModelInput#of(JsonTape, int)}, {@link ProtocolReader#lambda(JsonTape, int)}), and its other fields,
 * a few small values, as a tree ({@link #json}). A model of megabytes, as Studio sends with every compile and type
 * request, is never a tree of JSON nodes. The body is checked, and refused, as {@code LiteV1Api.request} checks it.
 */
final class EngineRequest {

    /** A request nests as deep as the model it carries: the protocol's limit ({@code LiteV1Api.request}'s). */
    private static final Json.Config DEPTH = new Json.Config(4096);

    private final JsonTape tape;
    /** The body's fields in the order written, each its value's place in the index: a key written twice at its first
     *  place with its last value, as {@code Json.parse} keeps it. */
    private final Map<String, Integer> fields;

    private EngineRequest(JsonTape tape, Map<String, Integer> fields) {
        this.tape = tape;
        this.fields = fields;
    }

    /** {@code body} indexed, a JSON object, else an {@code IllegalArgumentException} with the words of
     *  {@code LiteV1Api.request}. */
    static EngineRequest of(String body) {
        JsonTape tape = JsonTape.of(body, DEPTH);
        int root = tape.root();
        if (tape.kind(root) != JsonTape.OBJECT) {
            throw new IllegalArgumentException("the request body is not a JSON object");
        }
        Map<String, Integer> fields = new LinkedHashMap<>();
        for (int f = root + 1, end = tape.end(root); f < end; f = tape.end(f)) {
            fields.put(Objects.requireNonNull(tape.key(f)), f);
        }
        return new EngineRequest(tape, fields);
    }

    /** A body that is a model context itself ({@code compilation/compile}'s): read from the body's index, a body that
     *  is no JSON object refused as {@link #of} refuses it. */
    static ModelInput modelContext(String body) {
        JsonTape tape = JsonTape.of(body, DEPTH);
        if (tape.kind(tape.root()) != JsonTape.OBJECT) {
            throw new IllegalArgumentException("the request body is not a JSON object");
        }
        return ModelInput.of(tape, tape.root());
    }

    /** A body that is a {@code PureModelContextData} itself ({@code jsonToGrammar/model}'s): its records, read from the
     *  body's index. */
    static Protocol.PureModelContextData modelData(String body) {
        JsonTape tape = JsonTape.of(body, DEPTH);
        return ModelReader.read(tape, tape.root());
    }

    /** The request's fields but its {@code model}, as a tree (built when asked: a route asks once). */
    Json.Obj json() {
        int model = fields.getOrDefault("model", -1);
        LinkedHashMap<String, Json.Node> out = new LinkedHashMap<>();
        fields.forEach((key, f) -> {
            if (f != model) {
                out.put(key, tape.node(f));
            }
        });
        return new Json.Obj(out);
    }

    /** The model context the request holds under {@code key} (its {@code model}), read from the index; named as
     *  {@code Json.Obj}'s getters are, a key each, as the server's surface guard reads a route's fields. */
    ModelInput getModel(String key) {
        return ModelInput.of(tape, object(key));
    }

    /** The lambda the request holds under {@code key}, read from the index. */
    LambdaFunction getLambda(String key) {
        return ProtocolReader.lambda(tape, object(key));
    }

    /** The request's field {@code key}, a JSON object; refused, naming it, when missing or another value. */
    private int object(String key) {
        Integer f = fields.get(key);
        if (f == null) {
            // Json.Obj.get's words, which the routes answered with until the body was indexed
            throw new IllegalArgumentException("Missing required field: " + key);
        }
        if (tape.kind(f) != JsonTape.OBJECT) {
            String place = tape.place(f);
            throw new IllegalArgumentException("the request's '" + key + "' is not a JSON object"
                    + (place == null ? "" : ", at " + place));
        }
        return f;
    }
}
