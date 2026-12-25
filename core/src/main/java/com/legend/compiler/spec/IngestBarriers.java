// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedGetAll;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedTableReference;
import com.legend.error.TypeInferenceException;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.Variable;

import java.util.List;

/**
 * AN INGEST'S BARRIER, typed (docs/designs/2026-12-24-materialized-views-and-availability.md, step 4): a function of the
 * newest batch each other ingest its views read has landed, a relation with a row for each, that says whether the views
 * are refreshed over exactly those batches. It is typed as any function is, its one parameter given that relation's type.
 * The relation's rows are the planner's.
 */
public final class IngestBarriers {

    private IngestBarriers() {
    }

    public static final String INGEST_PATH = "ingest_path";
    public static final String BATCH_ID = "batch_id";
    public static final String BATCH_ATTRIBUTES = "batch_attributes";
    public static final String COMPLETED = "ingest_completed_ts_utc";
    public static final String LAST_BATCH_ID = "last_batch_id";
    public static final String IS_NEW = "is_new";

    /** What a barrier is given: a row for each other ingest its ingest's views read. One that has landed nothing has no
     *  batch, and is not new. */
    public static final Type.RelationType LATEST = new Type.RelationType(List.of(
            new Type.Column(INGEST_PATH, Type.Primitive.STRING, Multiplicity.Bounded.ONE),
            new Type.Column(BATCH_ID, Type.Primitive.INTEGER, Multiplicity.Bounded.ZERO_ONE),
            new Type.Column(BATCH_ATTRIBUTES, new Type.ClassType(PlatformTypes.VARIANT), Multiplicity.Bounded.ZERO_ONE),
            new Type.Column(COMPLETED, Type.Primitive.DATE_TIME, Multiplicity.Bounded.ZERO_ONE),
            new Type.Column(LAST_BATCH_ID, Type.Primitive.INTEGER, Multiplicity.Bounded.ZERO_ONE),
            new Type.Column(IS_NEW, Type.Primitive.BOOLEAN, Multiplicity.Bounded.ONE)));

    /** {@code barrier} with its parameter's type written. */
    public static LambdaFunction typed(LambdaFunction barrier) {
        TypeExpression rows = new TypeExpression.Generic(PlatformTypes.RELATION, List.of(new TypeExpression.RelationType(
                LATEST.columns().stream().map(c -> new TypeExpression.Column(c.name(), TypeExpression.nameRef(
                        switch (c.type()) {
                            case Type.Primitive p -> p.qualifiedName();
                            case Type.ClassType v -> v.fqn();
                            default -> throw new IllegalStateException("no column of a barrier's is a " + c.type());
                        }), c.multiplicity().equals(Multiplicity.Bounded.ONE)
                                ? com.legend.protocol.Multiplicity.Concrete.PURE_ONE
                                : com.legend.protocol.Multiplicity.Concrete.ZERO_ONE)).toList())));
        return new LambdaFunction(List.of(new Variable(barrier.parameters().getFirst().name(), rows,
                com.legend.protocol.Multiplicity.Concrete.PURE_ONE)), barrier.body());
    }

    /** {@code body}, the statements of {@code ingest}'s barrier as typed, held to what a barrier answers: one Boolean. */
    public static void answers(String ingest, List<TypedSpec> body) {
        ExprType answer = body.getLast().info();
        if (answer.type() != Type.Primitive.BOOLEAN || !answer.multiplicity().equals(Multiplicity.Bounded.ONE)) {
            throw new TypeInferenceException("the barrier of " + ingest + " answers " + answer.type().typeName()
                    + ", not one Boolean: true where its views are to be refreshed");
        }
    }

    /** {@code body}, {@code ingest}'s barrier's with every call in it inlined, reads nothing but what it is given. */
    public static void reads(String ingest, List<TypedSpec> body) {
        body.forEach(statement -> statement.eachNode(n -> {
            String read = n instanceof TypedTableReference t ? "the table '" + t.table() + "' of " + t.store()
                    : n instanceof TypedGetAll c ? "the class " + c.classFqn() : null;
            if (read != null) {
                throw new TypeInferenceException("the barrier of " + ingest + " reads " + read + ": it reads the newest"
                        + " batch of each ingest its views read, which it is given, and nothing else");
            }
        }));
    }
}
