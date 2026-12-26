// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedGetAll;
import com.legend.compiler.spec.typed.TypedPlannedValue;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedTableReference;
import com.legend.compiler.spec.typed.TypedUserCall;
import com.legend.compiler.spec.typed.TypedViewRelation;
import com.legend.error.LakehouseFeature;
import com.legend.error.NotImplementedException;
import com.legend.error.TypeInferenceException;
import com.legend.model.IngestDefinition;
import com.legend.protocol.IngestWords;
import com.legend.sql.SqlDdl;
import com.legend.sql.SqlQuery;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * An ingest's materialized view read as a relation (docs/designs/2026-12-24-materialized-views-and-availability.md,
 * step 2): a dataset made by a function of other datasets ({@link IngestDefinition#isView}). The model keeps no table for one, since its columns are
 * its function's, and a function is typed on demand (AGENTS.md invariant 6): the typer types it at each read of the
 * view ({@code Typer.readFunction}), as it types an access point's. The read is then a read of the view's table, in the
 * schema its ingest's dataset group names: the function's columns, then those its write mode adds. What lands the
 * table's rows is the planner's.
 */
public final class ViewReads {

    private ViewReads() {
    }

    /** The read of {@code view}'s table, {@code store} the store the read names and {@code body} its function's as
     *  typed: what it reads and what it gives held to what a view's table can be, each refusal by name. */
    static TypedSpec read(ModelContext model, IngestDefinition.View view, TypedSpec body, String store,
            boolean accessor, Multiplicity one) {
        Type.RelationType function = given(model, view, body);
        List<String> key = view.dataset().primaryKey();
        List<Type.Column> rows = new ArrayList<>();
        Map<String, SqlDdl.ColumnType> stored = new LinkedHashMap<>();
        for (Type.Column c : function.columns()) {
            rows.add(key.contains(c.name()) ? new Type.Column(c.name(), c.type(), Multiplicity.Bounded.ONE) : c);
            if (PlatformTypes.isVariant(c.type())) {
                stored.put(c.name(), new SqlDdl.ColumnType.Plain(SqlDdl.ColumnType.Kind.JSON));
            }
        }
        if (milestoned(view)) {
            rows.add(new Type.Column(IngestWords.LAKE_DIGEST, Type.Primitive.STRING, Multiplicity.Bounded.ONE));
            rows.add(new Type.Column(IngestWords.LAKE_IN_ID, Type.Primitive.INTEGER, Multiplicity.Bounded.ONE));
            rows.add(new Type.Column(IngestWords.LAKE_OUT_ID, Type.Primitive.INTEGER, Multiplicity.Bounded.ONE));
        }
        if (view.ingest().keepsBusinessDates(view.dataset())) {
            for (String at : IngestWords.HOLDS) {
                rows.add(new Type.Column(at, Type.Primitive.DATE_TIME, Multiplicity.Bounded.ONE));
            }
        }
        return new TypedTableReference(store, view.table(), new ExprType(new Type.GenericType(
                PlatformTypes.RELATION_STORE_ACCESSOR, List.of(new Type.RelationType(rows, List.of()))), one), accessor,
                null, Set.of(), false, stored, false, false, tableKey(view), store);
    }

    /** The columns no two rows of {@code view}'s table share, as a dataset's table has them ({@link
     *  IngestDefinition#table}): its key, and where its batches are milestoned the batch a version came in, since a
     *  key has a row for each of its versions. */
    private static List<String> tableKey(IngestDefinition.View view) {
        List<String> key = view.dataset().primaryKey();
        if (key.isEmpty() || !milestoned(view)) {
            return key;
        }
        List<String> versions = new ArrayList<>(key);
        if (view.ingest().keepsBusinessDates(view.dataset())) {
            versions.removeIf(view.ingest().businessDatesOfAView(view.dataset())::names);
            versions.add(IngestWords.LAKE_FROM);
        }
        versions.add(IngestWords.LAKE_IN_ID);
        return versions;
    }

    /**
     * What a refresh lands of {@code view}: {@code function}, its function's body as typed with every call in it
     * inlined, each dataset it reads as it was at the batch that the statement {@code batch} gives for the dataset's
     * ingest answers ({@link IngestReads#asOf}). Held to what {@link #read} holds a view to; one that reads the record
     * of a dataset's batches is refused by name for now. A read of the batches the view has not read yet is of those
     * after the batch that {@code after}'s statement answers for the dataset's ingest. What its statement may not ask
     * of the database, the planner asks of the statement.
     */
    public static TypedSpec landed(ModelContext model, IngestDefinition.View view, TypedSpec function,
            java.util.function.Function<String, SqlQuery> batch, java.util.function.Function<String, SqlQuery> after) {
        given(model, view, function);
        String where = "the view " + view.name();
        function.eachNode(n -> {
            if (n instanceof TypedTableReference read && read.historyOf() != null) {
                throw new NotImplementedException(LakehouseFeature.MATERIALIZED_VIEWS, where
                        + "'s function reads the record of a dataset's batches"
                        + " (|metadata), which a refresh does not read as of a batch yet");
            }
        });
        ExprType integer = ExprType.one(Type.Primitive.INTEGER);
        return IngestReads.asOf(model, function, of -> new TypedPlannedValue(batch.apply(of), integer),
                of -> new TypedPlannedValue(after.apply(of), integer));
    }

    /** {@code function}, {@code view}'s as typed with every call in it inlined, held to what {@link #read} holds a
     *  view to, where a target that keeps no batches lands it: what the functions it calls read is seen here. */
    public static void held(ModelContext model, IngestDefinition.View view, TypedSpec function) {
        given(model, view, function);
    }

    /** Whether {@code function}, a view's as typed, reads the batches of a dataset that the view has not read yet
     *  ({@code |incoming}, {@code |incomingMilestoned}): its rows are then a delta, as a Delta file's are. */
    public static boolean incremental(TypedSpec function) {
        boolean[] reads = new boolean[1];
        function.eachNode(n -> reads[0] |= n instanceof TypedTableReference read && read.incoming() != null);
        return reads[0];
    }

    /** The columns {@code body}, {@code view}'s function as typed, gives: a relation's, known and fixed, its key and
     *  its partitions among them and none one its batch milestoning adds; and what it reads, datasets alone. */
    private static Type.RelationType given(ModelContext model, IngestDefinition.View view, TypedSpec body) {
        String where = "the view " + view.name();
        Type.RelationType function = Type.relationSchema(body.info().type());
        if (function == null) {
            throw new TypeInferenceException(where + "'s function returns " + body.info().type().typeName()
                    + ", not a relation whose columns are known: a view is a table of its function's rows");
        }
        if (!function.dynamicColumns().isEmpty()) {
            throw new TypeInferenceException(where + "'s function gives columns that its rows decide: a view is a table,"
                    + " whose columns are fixed");
        }
        reads(model, where, body);
        List<String> given = function.columns().stream().map(Type.Column::name).toList();
        if (milestoned(view)) {
            boolean dated = view.ingest().keepsBusinessDates(view.dataset());
            for (String added : dated ? java.util.stream.Stream.concat(IngestWords.MILESTONES.stream(),
                    IngestWords.HOLDS.stream()).toList() : IngestWords.MILESTONES) {
                if (given.contains(added)) {
                    throw new TypeInferenceException(where + "'s function gives the column '" + added
                            + "', which its batch milestoning adds");
                }
            }
        }
        if (view.ingest().keepsBusinessDates(view.dataset())) {
            IngestDefinition.BusinessDates holds = view.ingest().businessDatesOfAView(view.dataset());
            for (String day : java.util.stream.Stream.of(holds.from(), holds.thru()).filter(java.util.Objects::nonNull)
                    .toList()) {
                Type.Column its = function.columns().stream().filter(c -> c.name().equals(day)).findFirst().orElseThrow(() ->
                        new TypeInferenceException(where + "'s rows' dates come from '" + day + "', which is not one of its"
                                + " function's columns, " + given));
                if (its.type() != Type.Primitive.STRICT_DATE && its.type() != Type.Primitive.DATE_TIME) {
                    throw new TypeInferenceException(where + "'s rows' dates come from '" + day + "', which is a "
                            + its.type().typeName() + ": a row's dates are days or times (StrictDate, DateTime)");
                }
            }
        }
        for (String k : view.dataset().primaryKey()) {
            if (!given.contains(k)) {
                throw new TypeInferenceException(where + "'s key '" + k + "' is not one of its function's columns, "
                        + given);
            }
        }
        for (String p : view.dataset().ingestPartitionColumns()) {
            if (!given.contains(p)) {
                throw new TypeInferenceException(where + "'s partition '" + p + "' is not one of its function's"
                        + " columns, " + given);
            }
        }
        for (String by : view.dataset().storageLayoutClusterColumns()) {
            if (!given.contains(by)) {
                throw new TypeInferenceException(where + " is sorted by '" + by + "' (storageLayoutClusterColumns), which"
                        + " is not one of its function's columns, " + given);
            }
        }
        // a document is written in many ways, and one database compares it by its text where another compares what it says
        for (Type.Column c : function.columns()) {
            if (PlatformTypes.isVariant(c.type())) {
                String as = view.dataset().primaryKey().contains(c.name()) ? "'s key '" + c.name() + "'"
                        : view.dataset().ingestPartitionColumns().contains(c.name()) ? "'s partition '" + c.name() + "'"
                        : view.dataset().storageLayoutClusterColumns().contains(c.name()) ? " is sorted by '" + c.name()
                                + "' (storageLayoutClusterColumns), which" : null;
                if (as != null) {
                    throw new TypeInferenceException(where + as + " is a document (Variant), which rows are not told or"
                            + " sorted by");
                }
            }
        }
        return function;
    }

    private static boolean milestoned(IngestDefinition.View view) {
        return view.ingest().milestoned(view.dataset());
    }

    /** What {@code body}, a view's function, reads itself: a class, a table no ingest makes, or a store's own view,
     *  which none makes, refused by name. What the functions it calls read is seen once they are inlined, where the view
     *  is landed. */
    private static void reads(ModelContext model, String where, TypedSpec body) {
        String datasets = ": a view reads datasets";
        body.eachNode(n -> {
            if (n instanceof TypedGetAll) {
                throw new TypeInferenceException(where + "'s function reads a class" + datasets + ", by #I{...}#");
            }
            // the record of a dataset's batches is read as its dataset's table is
            if (n instanceof TypedTableReference read && !model.ingestMakes(read.store(), read.historyOf() != null
                    ? read.historyOf() : read.table())) {
                throw new TypeInferenceException(where + "'s function reads the table '" + read.table() + "' of "
                        + read.store() + ", which no ingest makes" + datasets + ", and a dataset read straight"
                        + " from a store's table is a plain read of it, |#>{db.table}#");
            }
            if (n instanceof TypedUserCall call && TypedViewRelation.liftedViewName(call.callee()) != null) {
                throw new TypeInferenceException(where + "'s function reads the view '" + TypedViewRelation.liftedViewName(
                        call.callee()) + "' of a store, which no ingest makes" + datasets);
            }
        });
    }
}
