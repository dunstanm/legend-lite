// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.testbackend;

import com.legend.base.RunScope;
import com.legend.exec.Sessions;
import com.legend.exec.Statements;
import com.legend.executionplan.ExecutionPlan;
import com.legend.model.ConnectionDefinition.DatabaseType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A TEST'S OWN STATEMENTS ON ITS SESSION (the serving path's tests' contract, T:
 * docs/designs/2026-12-14-serving-path-end-to-end.md, phase 4). A test holds a product session, never a
 * {@code java.sql.Connection}: its tables and rows go in, and its own reads come back, through the session's
 * statements ({@link Sessions.Session#statements}), the seam every plan's statements are sent on. So what a test does
 * to its database is the same whatever sits beneath the session (JDBC today), and the session's own state sees it (a
 * statement sent behind the session's back on its connection was the trap of
 * docs/records/serving-path-2026-12-11/STEP8A_INVENTORY.md).
 *
 * <p>Each call is a run of its one statement (THE WALL's rule 3: a statement is sent only inside a run), so a fixture
 * is used outside a run, between the product's. The text is the test's own, typed by {@link Unplanned#sql}.
 *
 * <p>A fixture holds nothing of the session: closing it does nothing, and a test may hold one in a {@code try} as it
 * held a JDBC statement, or not at all ({@code Fixture.on(session).execute(...)}).
 */
public final class Fixture implements AutoCloseable {

    private final Sessions.Session session;
    private final DatabaseType type;

    private Fixture(Sessions.Session session, DatabaseType type) {
        this.session = session;
        this.type = type;
    }

    /** A test's statements on {@code session}, a session its backend opened ({@link TestBackend#openSession}): the
     *  backend's database type is the session's. A session no backend opened is refused by name. */
    public static Fixture on(Sessions.Session session) {
        return new Fixture(session, TestSessions.typeOf(session));
    }

    /** A test's statements on {@code session}, which is on a database of {@code type}: for a session the test made
     *  itself. */
    public static Fixture on(Sessions.Session session, DatabaseType type) {
        return new Fixture(session, type);
    }

    /** {@code sql} sent for its effect (a table made, rows written, a setting): a run of this one statement. A
     *  statement the database refuses is the product's error for it ({@code com.legend.error.DataError}). */
    public void execute(String sql) {
        try (var run = RunScope.enter()) {
            session.statements().execute(Unplanned.sql(sql));
        }
    }

    /** {@link #execute(String)}, each of {@code statements} in order. */
    public void executeAll(String... statements) {
        for (String sql : statements) {
            execute(sql);
        }
    }

    /**
     * {@code sql}'s rows, each its typed cells in the result's own columns ({@link Statements#reportedRows}: an
     * integral column a {@code Long}, a floating one a {@code Double}, a decimal an exact {@code BigDecimal}, a text
     * a {@code String}, a date or timestamp a {@code PureDateLiteral}, a null a null). A run of this one statement.
     */
    public List<List<Object>> rows(String sql) {
        List<List<Object>> rows = new ArrayList<>();
        try (var run = RunScope.enter()) {
            Statements statements = session.statements();
            statements.check(target());
            statements.reportedRows(Unplanned.sql(sql), List.of(), List.of(), columns -> { },
                    cells -> rows.add(new ArrayList<>(cells)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return rows;
    }

    /** {@code sql}'s one value: the one cell of its one row ({@link #rows}); any other shape is refused by name. */
    public Object value(String sql) {
        List<List<Object>> rows = rows(sql);
        if (rows.size() != 1 || rows.get(0).size() != 1) {
            throw new IllegalStateException("a fixture's value is the one cell of one row, and this statement answered "
                    + rows.size() + " row(s)" + (rows.isEmpty() ? "" : " of " + rows.get(0).size() + " cell(s)")
                    + ": " + sql);
        }
        return rows.get(0).get(0);
    }

    /** The first column of {@code sql}'s rows ({@link #rows}), in order. */
    public List<Object> column(String sql) {
        List<Object> column = new ArrayList<>();
        for (List<Object> row : rows(sql)) {
            column.add(row.get(0));
        }
        return column;
    }

    /** The target a typed read is checked against: this session's database as it is, nothing written and nothing
     *  read back (a database that takes settings, H2, declares its own: a test's read asks for no semantics). */
    private ExecutionPlan.Target target() {
        ExecutionPlan.DatabaseSettings settings = TestBackends.settings(type) == null ? null
                : ExecutionPlan.DatabaseSettings.THE_DATABASES_OWN;
        return new ExecutionPlan.Target(new ExecutionPlan.Database.Platform(
                com.legend.planner.ConnectionPlans.type(type), null), List.of(), List.of(), null, settings, null);
    }

    /** Nothing: a fixture holds nothing of its session. */
    @Override
    public void close() {
    }
}
