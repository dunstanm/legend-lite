// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.deephaven;

import com.legend.json.Json;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A Deephaven statement's request (docs/designs/2026-12-17-deephaven-statement-request.md): what a session sends is
 *  the planner's bytes, only the listed places filled. */
class DeephavenRequestsTest {

    /** A read of a store's table, a filter and a sort: the read declared (DH16), the sort the result. */
    private static final String BATCH = "{\"ops\": ["
            + "{\"view\": {\"sourceId\": {\"ticket\": {\"ticket\": \"cy90cmFkZXM=\"}}, \"columnSpecs\": [\"t0__id = id\","
            + " \"t0__desk = desk\"]}}, "
            + "{\"unstructuredFilter\": {\"sourceId\": {\"batchOffset\": 0}, \"filters\": [\"t0__desk == `FX`\"]}}, "
            + "{\"sort\": {\"sourceId\": {\"batchOffset\": 1}, \"sorts\": [{\"columnName\": \"t0__id\", \"direction\":"
            + " \"ASCENDING\"}]}}], "
            + "\"declared\": [{\"op\": 0, \"table\": \"trades\", \"columns\": [{\"name\": \"t0__id\", \"column\": \"id\","
            + " \"type\": \"int\", \"declared\": \"INTEGER\"}, {\"name\": \"t0__desk\", \"column\": \"desk\", \"type\":"
            + " \"java.lang.String\", \"declared\": \"VARCHAR(16)\"}]}]}";

    /** {@code bytes} with each place of {@code at} filled with the id beside it, little-endian, as a runtime fills it. */
    private static byte[] filled(byte[] bytes, int[] at, int[] ids) {
        byte[] out = bytes.clone();
        for (int i = 0; i < at.length; i++) {
            for (int b = 0; b < 4; b++) {
                out[at[i] + b] = (byte) (ids[i] >>> (8 * b));
            }
        }
        return out;
    }

    @Test
    void aRequestFilledWithItsIdsIsTheBatchEncodedWithThoseIds() {
        DeephavenRequests.Statement statement = DeephavenRequests.of(BATCH);
        List<DeephavenRequests.Export> exports = statement.exports();
        // the store's read (checked against its declaration) and the result, in that order
        assertEquals(2, exports.size());
        DeephavenRequests.Export read = exports.get(0);
        DeephavenRequests.Export result = exports.get(1);
        assertEquals(0, read.op());
        assertEquals("trades", read.declared().table());
        assertEquals(List.of(new DeephavenRequests.Column("t0__id", "id", "int", "INTEGER"),
                new DeephavenRequests.Column("t0__desk", "desk", "java.lang.String", "VARCHAR(16)")),
                read.declared().columns());
        assertEquals(2, result.op());
        assertNull(result.declared());
        assertEquals(3, statement.operations());
        byte[] sent = filled(statement.bytes(), new int[] {read.at(), result.at()}, new int[] {7, 8});
        // the same operations encoded directly, the read exported as 7 and the result as 8
        Json.Obj batch = Json.parseObject(BATCH);
        List<Json.Node> ops = new ArrayList<>(batch.getArr("ops").items());
        ops.set(0, DeephavenWire.exported((Json.Obj) ops.get(0), 7));
        ops.set(2, DeephavenWire.exported((Json.Obj) ops.get(2), 8));
        LinkedHashMap<String, Json.Node> fields = new LinkedHashMap<>();
        fields.put("ops", new Json.Arr(ops));
        assertArrayEquals(ProtoWire.write("BatchTableRequest", new Json.Obj(fields)), sent);
    }

    /** A statement that is one read of a store's table: the read is the result, exported once, last, and declared. */
    @Test
    void aStatementThatIsOneReadExportsItOnce_declared() {
        String read = BATCH.substring(0, BATCH.indexOf(", {\"unstructuredFilter\"")) + "], "
                + BATCH.substring(BATCH.indexOf("\"declared\""));
        DeephavenRequests.Statement statement = DeephavenRequests.of(read);
        assertEquals(1, statement.operations());
        assertEquals(1, statement.exports().size());
        assertEquals(0, statement.exports().get(0).op());
        assertEquals("trades", statement.exports().get(0).declared().table());
    }

    @Test
    void aRequestsIdentityIsItsBytesWithTheirPlacesZeroed_theSameForTheSameBatch() {
        DeephavenRequests.Statement a = DeephavenRequests.of(BATCH);
        DeephavenRequests.Statement b = DeephavenRequests.of(BATCH);
        assertEquals(a.identity(), b.identity());
        assertEquals(64, a.identity().length());
        // whatever ids a session writes, the identity is the planner's: the bytes with their places zeroed
        byte[] zeroed = filled(a.bytes(), a.exports().stream().mapToInt(DeephavenRequests.Export::at).toArray(),
                new int[a.exports().size()]);
        assertEquals(com.legend.cache.Hash.of(zeroed).hex(), a.identity());
        assertNotEquals(a.identity(), DeephavenRequests.of(BATCH.replace("`FX`", "`EQ`")).identity());
    }

    @Test
    void theSessionsRequestsFilledAreTheWiresOwn() {
        DeephavenRequests.Session requests = DeephavenRequests.session();
        assertArrayEquals(DeephavenWire.releaseExport(42), filled(requests.release().bytes(),
                new int[] {requests.release().export()}, new int[] {42}));
        assertArrayEquals(DeephavenWire.doGet(42), filled(requests.fetch().bytes(),
                new int[] {requests.fetch().export()}, new int[] {42}));
        byte[] p = filled(requests.publish().bytes(), new int[] {requests.publish().export()}, new int[] {42});
        String name = "0123456789abcdefghijklmn";
        assertEquals(DeephavenRequests.NAME_LENGTH, name.length());
        System.arraycopy(name.getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, p, requests.publishName(),
                name.length());
        assertArrayEquals(DeephavenWire.publish(42, DeephavenRequests.NAME_PREFIX + name), p);
    }

    @Test
    void aBatchThatIsNotOneIsRefusedByName() {
        assertThrows(IllegalArgumentException.class, () -> DeephavenRequests.of("{\"ops\": []}"));
        assertThrows(IllegalArgumentException.class, () -> DeephavenRequests.of("{\"ops\": [], \"other\": 1}"));
    }
}
