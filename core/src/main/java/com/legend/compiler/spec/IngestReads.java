// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.builtin.Pure;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.NotImplementedException;
import com.legend.error.TypeInferenceException;
import com.legend.model.IngestDefinition;
import com.legend.protocol.IngestWords;
import com.legend.protocol.PureComposer;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.IngestAccessor;

import java.util.List;

/**
 * An ingest's dataset read as a relation, {@code #I{ingest.DATASET}#}, and the current rows of a relation that keeps
 * versions, {@code ->latest()} (docs/designs/2026-12-22-lakehouse-end-to-end.md, step 1; register: ingest-accessor,
 * lakehouse-latest). Neither is typed by rules of its own: the read is a read of the table the ingest makes, so it
 * answers what {@code #>{ingest.DATASET}#} does, every version the database keeps with the columns its write mode
 * adds; the current rows are a filter on one of those columns.
 */
final class IngestReads {

    private IngestReads() {
    }

    /** {@code read} as the read of its dataset's table that it is typed as, in the schema the ingest's dataset group
     *  names; an ingest or a dataset the model does not have, and what lite does not read of a dataset yet, refused by
     *  name. */
    static AppliedFunction table(ModelContext model, IngestAccessor read) {
        String written = PureComposer.valueSpecification(read, PureComposer.Style.STANDARD);
        IngestDefinition ingest = model.findIngest(read.ingest()).orElseThrow(() -> new TypeInferenceException(
                written + " reads the ingest " + read.ingest() + ", which the model does not declare"));
        List<String> datasets = ingest.ingest().datasets().stream().map(d -> d.name()).toList();
        if (!datasets.contains(read.dataset())) {
            throw new TypeInferenceException("the ingest " + read.ingest() + " has no dataset '" + read.dataset()
                    + "': its datasets are " + datasets);
        }
        if (read.qualifier() != null) {
            throw new NotImplementedException(written + " " + switch (read.qualifier()) {
                case METADATA -> "reads the record of the dataset's batches, which lite does not keep yet";
                case INCOMING, INCOMING_MILESTONED -> "reads the batches an incremental materialized view has not"
                        + " read yet, and lite lands no view yet";
                case MILESTONED -> "is legend-studio's, and what it reads is not public";
            } + ": the dataset's rows are read without '|" + read.qualifier().word() + "'");
        }
        String group = ingest.ingest().datasetGroup();
        return Calls.tableReference(read.ingest(), group == null ? read.dataset() : group + "." + read.dataset(),
                read.pos());
    }

    /** {@code relation->latest()}: the filter {@code LAKE_OUT_ID == 999999999}. A relation whose columns are not known,
     *  or that has no such column, or one that is no Integer, is refused by name. */
    static TypedSpec latest(Typer t, AppliedFunction af, Env env) {
        Application a = t.checkGeneric(af, env);
        TypedSpec relation = a.args().get(0);
        String keeps = "latest() keeps the rows whose " + IngestWords.LAKE_OUT_ID + " is " + IngestWords.OPEN_BATCH_ID
                + ": ";
        Type.RelationType row = Type.relationSchema(relation.info().type());
        if (row == null) {
            throw new TypeInferenceException(keeps + "the columns of a " + relation.info().type().typeName()
                    + " are not known");
        }
        ExprType integer = ExprType.one(Type.Primitive.INTEGER);
        ExprType yes = ExprType.one(Type.Primitive.BOOLEAN);
        TypedSpec closedBy;
        try {
            closedBy = t.rowColumn(new TypedVariable("r", ExprType.one(row)), row, IngestWords.LAKE_OUT_ID);
            t.fits(IngestWords.LAKE_OUT_ID, new ExprType(integer.type(), Multiplicity.Bounded.ZERO_ONE),
                    closedBy.info());
        } catch (TypeInferenceException e) {
            throw new TypeInferenceException(keeps + e.getMessage(), e);
        }
        TypedSpec open = new TypedNativeCall(CallNodes.platformFunction(t.model(), Pure.EQUAL__ANY_MANY__ANY_MANY),
                List.of(closedBy, new TypedCInteger(IngestWords.OPEN_BATCH_ID, integer)), yes, af.pos());
        return new TypedFilter(relation, new TypedLambda(List.of("r"), List.of(open), ExprType.one(
                new Type.FunctionType(List.of(new Type.Param(row, Multiplicity.Bounded.ONE)),
                        new Type.Param(yes.type(), yes.multiplicity())))),
                a.out(), TypedFilter.Stamp.NONE);
    }
}
