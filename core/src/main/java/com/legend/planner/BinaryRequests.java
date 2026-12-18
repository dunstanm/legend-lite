// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.deephaven.DeephavenRequests;
import com.legend.executionplan.ExecutionPlan;
import com.legend.sql.dialect.RenderedStatement;
import com.legend.sql.dialect.SqlDialect;

import java.util.Base64;
import java.util.List;

/**
 * A STATEMENT AND ITS SESSION AS A DATABASE THAT READS A BINARY PROTOCOL IS SENT THEM
 * (docs/designs/2026-12-17-deephaven-statement-request.md, signed 2026-12-17): where a dialect writes table operations
 * ({@code SqlDialect.writesTableOperations}: Deephaven's), the planner attaches to the rendered statement its request
 * ({@link ExecutionPlan.Request}) and to its target the session's requests ({@link ExecutionPlan.SessionRequests}),
 * each the wire's own bytes and places ({@link DeephavenRequests}) copied into the plan's records. For every other
 * dialect both are null: its statement is its text. One question asked in one place, so a statement has a request
 * exactly when its target has the session's (the plan's own records refuse any other pairing).
 */
final class BinaryRequests {

    private BinaryRequests() {
    }

    /** {@code rendered}'s request in {@code dialect}; null where the database is sent the text. */
    static ExecutionPlan.@Nullable Request statement(SqlDialect dialect, RenderedStatement rendered) {
        if (!dialect.writesTableOperations()) {
            return null;
        }
        // a batch of table operations binds no parameter (the dialect refuses a plan's by name, DH5)
        if (!rendered.binds().isEmpty() || !rendered.regions().isEmpty()) {
            throw new IllegalStateException("a batch of table operations binds no parameter and holds no region");
        }
        DeephavenRequests.Statement written = DeephavenRequests.of(rendered.sql());
        List<ExecutionPlan.Request.Export> exports = written.exports().stream()
                .map(e -> new ExecutionPlan.Request.Export(e.at(), e.op(), e.declared() == null ? null
                        : new ExecutionPlan.Request.Declared(e.declared().table(), e.declared().columns().stream()
                                .map(c -> new ExecutionPlan.Request.DeclaredColumn(c.name(), c.column(), c.type(),
                                        c.declared())).toList())))
                .toList();
        return new ExecutionPlan.Request(base64(written.bytes()), exports, written.operations(), written.identity());
    }

    /** What a session of {@code dialect}'s database sends around a plan's statements; null where it sends text. */
    static ExecutionPlan.@Nullable SessionRequests session(SqlDialect dialect) {
        if (!dialect.writesTableOperations()) {
            return null;
        }
        DeephavenRequests.Session s = DeephavenRequests.session();
        return new ExecutionPlan.SessionRequests(
                new ExecutionPlan.SessionRequests.Filled(base64(s.release().bytes()), s.release().export()),
                new ExecutionPlan.SessionRequests.Filled(base64(s.fetch().bytes()), s.fetch().export()),
                new ExecutionPlan.SessionRequests.Published(base64(s.publish().bytes()), s.publish().export(),
                        s.publishName(), DeephavenRequests.NAME_LENGTH, DeephavenRequests.NAME_PREFIX));
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }
}
