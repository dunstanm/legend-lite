// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.TypedQuery;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.IngestBarriers;
import com.legend.compiler.spec.typed.TypedFrameRef;
import com.legend.compiler.spec.typed.TypedLet;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.LakehouseFeature;
import com.legend.error.NotImplementedException;
import com.legend.lowering.EqSame;
import com.legend.model.IngestDefinition;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.sql.OutputCol;
import com.legend.sql.RaiseKind;
import com.legend.sql.SqlAgg;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlExpr;
import com.legend.sql.SqlFn;
import com.legend.sql.SqlQuery;
import com.legend.sql.SqlSelect;
import com.legend.sql.SqlSource;
import com.legend.sql.SqlType;
import com.legend.sql.SqlUnion;
import com.legend.sql.SqlWith;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * WHAT A REFRESH ASKS BEFORE IT LANDS (docs/designs/2026-12-24-materialized-views-and-availability.md, step 4): its
 * ingest's barrier, planned as any query is, over a row for each other ingest its views read. {@code latest} answers
 * those rows, each ingest's newest batch the one the refresh holds; {@code condition}, whether the barrier holds, reads
 * them by {@link #LATEST}. {@code feeds}: those ingests, by name.
 */
record IngestBarrier(String ingest, DeploymentCommand.AtItsBarrier atItsBarrier, List<String> feeds, SqlQuery latest,
        SqlQuery condition) {

    /** The last column of a waiting refresh's answer: a batch its barrier was given. */
    static final String WAITS_FOR = "waits_for";

    /** What a barrier's statement reads the rows it is given by. */
    private static final String LATEST = "__latest";

    /** An ingest the views read: its record of batches, and the statement that answers its last batch as the refresh
     *  holds it, 0 where it has landed none. */
    record Feed(String ingest, SqlDdl.CreateTable metadata, SqlSelect batch) {
    }

    /** {@code declared}'s barrier over {@code feeds}. {@code recorded}: the record of the ingest's own batches, in which
     *  its views are named {@code views}. */
    static IngestBarrier of(ModelContext ctx, String deployment, IngestDefinition declared,
            DeploymentCommand.AtItsBarrier atItsBarrier, List<Feed> feeds, SqlDdl.CreateTable recorded, List<String> views) {
        String ingest = declared.qualifiedName();
        if (feeds.isEmpty()) {
            throw new IllegalArgumentException("the barrier of " + ingest + " waits for no ingest: its views read none but"
                    + " their own");
        }
        List<SqlQuery> rows = feeds.stream().map(f -> row(f, recorded, views)).toList();
        SqlQuery latest = rows.size() == 1 ? rows.getFirst() : new SqlUnion(rows, true, rows.getFirst().outputs());
        LambdaFunction barrier = Objects.requireNonNull(declared.ingest().barrier());
        List<TypedSpec> body = new ArrayList<>(Compiler.queryResolved(ctx, IngestBarriers.typed(barrier)).body());
        IngestBarriers.answers(ingest, body);
        ExprType given = ExprType.one(new Type.GenericType(PlatformTypes.RELATION, List.of(IngestBarriers.LATEST)));
        body.addFirst(new TypedLet(barrier.parameters().getFirst().name(), new TypedFrameRef(LATEST, given, latest), given));
        TypedQuery query = Compiler.queryResolved(ctx, new LambdaFunction(List.of(), barrier.body())).withBody(body);
        SqlQuery condition = PlanMaker.read(query, deployment, Set.of(), false, inlined -> {
            IngestBarriers.reads(ingest, inlined);
            return inlined;
        }).statement();
        if (condition == null) {
            throw new NotImplementedException(LakehouseFeature.MATERIALIZED_VIEWS, "the barrier of " + ingest + " is not"
                    + " asked by one statement of the batches it is given, so a refresh does not ask it so far");
        }
        HistoryPlanner.asksNothingElse(condition, asks -> "the barrier of " + ingest + " " + asks + ": it is asked of the"
                + " batches alone, and answers the same whenever it is asked of the same ones. A day it waits for is one"
                + " they say (--attributes)");
        return new IngestBarrier(ingest, atItsBarrier, feeds.stream().map(Feed::ingest).toList(), latest, condition);
    }

    /** {@code feed}'s newest batch, and the one the ingest's last refresh read. */
    private static SqlQuery row(Feed feed, SqlDdl.CreateTable recorded, List<String> views) {
        SqlExpr batch = new SqlExpr.ScalarSubquery(feed.batch());
        SqlExpr its = HistoryPlanner.Batch.and(EqSame.ofThePlansOwn(HistoryPlanner.Batch.member("additional_metadata",
                IngestDefinition.RECORDED_INGEST), text(feed.ingest())), EqSame.ofThePlansOwn(HistoryPlanner.Batch.column("m",
                        "table_batch_id"), batch));
        SqlExpr document = SqlExpr.Call.of(SqlFn.VARIANT_GET, SqlExpr.Column.of("m", "additional_metadata",
                SqlType.Scalar.JSON, false, OutputCol.Origin.PHYSICAL), text(IngestDefinition.RECORDED_ATTRIBUTES));
        SqlSelect facts = HistoryPlanner.Batch.select(new SqlSource.Dual(), null, List.of(
                maybe(IngestBarriers.BATCH_ID, SqlType.Scalar.BIGINT, new SqlExpr.Case(List.of(new SqlExpr.Case.When(
                        SqlExpr.Call.of(SqlFn.GREATER, batch, new SqlExpr.IntLit(0)), batch)), null,
                        SqlExpr.Reason.OPERATOR)),
                maybe(IngestBarriers.BATCH_ATTRIBUTES, SqlType.Scalar.JSON, one(feed, its, SqlType.Scalar.JSON, document)),
                maybe(IngestBarriers.COMPLETED, SqlType.Scalar.TIMESTAMP, one(feed, its, SqlType.Scalar.TIMESTAMP,
                        HistoryPlanner.Batch.column("m", "batch_end_ts_utc"))),
                maybe(IngestBarriers.LAST_BATCH_ID, SqlType.Scalar.BIGINT, lastRead(feed.ingest(), recorded, views))));
        SqlExpr now = inner("b", IngestBarriers.BATCH_ID);
        SqlExpr last = inner("b", IngestBarriers.LAST_BATCH_ID);
        SqlExpr isNew = new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.IS_NULL, now),
                new SqlExpr.BoolLit(false)), new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.IS_NULL, last),
                        new SqlExpr.BoolLit(true))), SqlExpr.Call.of(SqlFn.GREATER, now, last), SqlExpr.Reason.OPERATOR);
        return HistoryPlanner.Batch.select(new SqlSource.Subselect(facts, "b", null), null, List.of(
                HistoryPlanner.Batch.value(IngestBarriers.INGEST_PATH, SqlType.Scalar.VARCHAR, text(feed.ingest())),
                maybe(IngestBarriers.BATCH_ID, SqlType.Scalar.BIGINT, now),
                maybe(IngestBarriers.BATCH_ATTRIBUTES, SqlType.Scalar.JSON, inner("b", IngestBarriers.BATCH_ATTRIBUTES)),
                maybe(IngestBarriers.COMPLETED, SqlType.Scalar.TIMESTAMP, inner("b", IngestBarriers.COMPLETED)),
                maybe(IngestBarriers.LAST_BATCH_ID, SqlType.Scalar.BIGINT, last),
                HistoryPlanner.Batch.value(IngestBarriers.IS_NEW, SqlType.Scalar.BOOLEAN, isNew)));
    }

    /** What a row {@code its} of {@code feed}'s record says, the same in each of the batch's rows. */
    private static SqlExpr one(Feed feed, SqlExpr its, SqlType type, SqlExpr value) {
        return new SqlExpr.ScalarSubquery(HistoryPlanner.Batch.select(HistoryPlanner.Batch.read(feed.metadata(), "m"), its,
                List.of(maybe("said", type, value))).withLimit(1L));
    }

    /** The batch of {@code of} that the last refresh recorded in {@code recorded} of any of {@code views} read. */
    private static SqlExpr lastRead(String of, SqlDdl.CreateTable recorded, List<String> views) {
        SqlSelect last = HistoryPlanner.Batch.select(HistoryPlanner.Batch.read(recorded, "x"), among("x", views), List.of(
                maybe("last", SqlType.Scalar.BIGINT, max(HistoryPlanner.Batch.column("x", "table_batch_id")))));
        return new SqlExpr.ScalarSubquery(HistoryPlanner.Batch.select(HistoryPlanner.Batch.read(recorded, "m"),
                HistoryPlanner.Batch.and(among("m", views), EqSame.ofThePlansOwn(HistoryPlanner.Batch.column("m",
                        "table_batch_id"), new SqlExpr.ScalarSubquery(last))), List.of(maybe("read",
                                SqlType.Scalar.BIGINT, max(HistoryPlanner.Batch.recordedRead(of))))));
    }

    private static SqlExpr max(SqlExpr of) {
        return new SqlAgg.Reducer(SqlAgg.Fn.MAX, List.of(of), false, List.of());
    }

    private static SqlExpr among(String alias, List<String> views) {
        return views.stream().map(v -> EqSame.ofThePlansOwn(HistoryPlanner.Batch.column(alias, "table_name"), text(v)))
                .reduce((a, b) -> SqlExpr.Call.of(SqlFn.OR, a, b)).orElseThrow();
    }

    /** The barrier holds. */
    SqlExpr holds() {
        return SqlExpr.Call.of(SqlFn.COALESCE, new SqlExpr.ScalarSubquery(SqlWith.prepend(List.of(new SqlWith.Cte(LATEST,
                latest)), condition)), new SqlExpr.BoolLit(false));
    }

    /** The refusal of a refresh where {@code waits}, its views' batches named. */
    SqlExpr.Case.When refused(SqlExpr waits) {
        List<SqlExpr> given = new ArrayList<>();
        for (String feed : feeds) {
            if (!given.isEmpty()) {
                given.add(text("; "));
            }
            given.add(new SqlExpr.ScalarSubquery(HistoryPlanner.Batch.select(new SqlSource.Subselect(latest, "l", null),
                    EqSame.ofThePlansOwn(inner("l", IngestBarriers.INGEST_PATH), text(feed)), List.of(
                            HistoryPlanner.Batch.value("given", SqlType.Scalar.VARCHAR, said())))));
        }
        return new SqlExpr.Case.When(waits, SqlExpr.Call.of(SqlFn.ERROR, new SqlExpr.RaiseText(
                RaiseKind.BARRIER_DOES_NOT_HOLD, List.of(text(ingest), given.size() == 1 ? given.getFirst()
                        : SqlExpr.Call.of(SqlFn.CONCAT, given.toArray(SqlExpr[]::new))))));
    }

    /** {@code landed}, a refresh's answer, with {@link #WAITS_FOR} after its columns; or, where the refresh {@code waits},
     *  a row for each batch its barrier was given, which says that alone. */
    SqlSelect answer(SqlSelect landed, SqlExpr waits) {
        List<OutputCol> columns = landed.outputs();
        SqlSelect did = HistoryPlanner.Batch.select(new SqlSource.Subselect(landed, "d", null), HistoryPlanner.Batch.not(waits),
                withWaitsFor(columns.stream().map(c -> maybe(c.name(), c.type(), inner("d", c.name()))).toList(),
                        new SqlExpr.Cast(new SqlExpr.NullLit(), SqlType.Scalar.VARCHAR, SqlExpr.Reason.CARRIER)));
        SqlSelect waiting = HistoryPlanner.Batch.select(new SqlSource.Subselect(latest, "l", null), waits, withWaitsFor(
                columns.stream().map(c -> maybe(c.name(), c.type(), new SqlExpr.Cast(new SqlExpr.NullLit(), c.type(),
                        SqlExpr.Reason.CARRIER))).toList(), said()));
        SqlQuery both = new SqlUnion(List.of(did, waiting), true, did.outputs());
        return HistoryPlanner.Batch.select(new SqlSource.Subselect(both, "a", null), null, did.outputs().stream().map(c ->
                maybe(c.name(), c.type(), inner("a", c.name()))).toList()).withOrderBy(List.of(SqlSelect.SortKey.asc(
                        inner("a", columns.getFirst().name())), SqlSelect.SortKey.asc(inner("a", WAITS_FOR))));
    }

    private static List<SqlSelect.Projection> withWaitsFor(List<SqlSelect.Projection> columns, SqlExpr waitsFor) {
        List<SqlSelect.Projection> all = new ArrayList<>(columns);
        all.add(maybe(WAITS_FOR, SqlType.Scalar.VARCHAR, waitsFor));
        return all;
    }

    /** The row {@code l} of {@link #latest} as one text: {@code md::Ticks 3, new, saying {"businessDate":"2026-12-24"}}. */
    private static SqlExpr said() {
        SqlExpr path = inner("l", IngestBarriers.INGEST_PATH);
        SqlExpr attributes = SqlExpr.Column.of("l", IngestBarriers.BATCH_ATTRIBUTES, SqlType.Scalar.JSON, true,
                OutputCol.Origin.DERIVED);
        return new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(SqlFn.IS_NULL, inner("l",
                IngestBarriers.BATCH_ID)), SqlExpr.Call.of(SqlFn.CONCAT, path, text(", which has landed nothing")))),
                SqlExpr.Call.of(SqlFn.CONCAT, path, text(" "), new SqlExpr.Cast(inner("l", IngestBarriers.BATCH_ID),
                        SqlType.Scalar.VARCHAR, SqlExpr.Reason.OPERATOR), new SqlExpr.Case(List.of(new SqlExpr.Case.When(
                                inner("l", IngestBarriers.IS_NEW), text(", new"))), text(", read already"),
                                SqlExpr.Reason.OPERATOR), new SqlExpr.Case(List.of(new SqlExpr.Case.When(SqlExpr.Call.of(
                                        SqlFn.IS_NULL, attributes), text(""))), SqlExpr.Call.of(SqlFn.CONCAT, text(
                                                ", saying "), new SqlExpr.Cast(attributes, SqlType.Scalar.VARCHAR,
                                                        SqlExpr.Reason.CARRIER)), SqlExpr.Reason.OPERATOR)),
                SqlExpr.Reason.OPERATOR);
    }

    private static SqlSelect.Projection maybe(String name, SqlType type, SqlExpr value) {
        return new SqlSelect.Projection(value, name, new OutputCol(name, type, true));
    }

    private static SqlExpr inner(String alias, String name) {
        return HistoryPlanner.Batch.inner(alias, name);
    }

    private static SqlExpr text(String text) {
        return HistoryPlanner.Batch.text(text);
    }
}
