// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedAccessPointRead;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.TypeInferenceException;
import com.legend.model.DataProductDefinition;
import com.legend.protocol.Protocol;
import com.legend.protocol.spec.DataProductAccessor;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code #P{product.accessPoint}#}, a data product's access point read as a relation
 * (docs/designs/2026-12-18-querying-data-products.md, item 1): the product found by its full name, the access point
 * by its id in any of its groups ({@link #find}); its function typed by the typer at each read, as a
 * function's body is typed on demand (AGENTS.md invariant 6; {@code Typer.accessPointFunction}); and the read made of
 * it ({@link #read}): that function applied to the read's values, which phase G&frac12; inlines as it inlines any call
 * ({@link TypedAccessPointRead}), its type the function's relation type. What the function reads
 * ({@code #>{db.table}#} over the ingest's database) lowers as it does in any query.
 */
public final class AccessPointReads {

    private AccessPointReads() {
    }

    /** The access point's name as a refusal says it: {@code product.accessPoint}. */
    static String name(DataProductAccessor read) {
        return read.product() + "." + read.accessPoint();
    }

    /** The access point {@code read} names, refused by name where {@link #lookup} names a problem. */
    static Protocol.PLakehouseAccessPoint find(ModelContext ctx, DataProductAccessor read) {
        Found found = lookup(ctx, read);
        Protocol.PLakehouseAccessPoint point = found.point();
        if (point == null) {
            throw new TypeInferenceException(java.util.Objects.requireNonNull(found.problem()));
        }
        return point;
    }

    /** What {@link #lookup} found: the access point, or the problem that names why there is none. */
    public record Found(Protocol.@com.legend.base.Nullable PLakehouseAccessPoint point,
            @com.legend.base.Nullable String problem) {
    }

    /** The access point {@code read} names, looked up the one way a query's read and a deployment's scan
     *  ({@code planner.DataProducts}) both take: an unknown product, an unknown access point (naming the product's), an
     *  id two groups hold (naming both) and another number of values than its function takes (naming its parameters)
     *  each a problem named. */
    public static Found lookup(ModelContext ctx, DataProductAccessor read) {
        java.util.Optional<DataProductDefinition> product = ctx.findDataProduct(read.product());
        if (product.isEmpty()) {
            return new Found(null, "#P{" + name(read) + "}# reads the data product " + read.product()
                    + ", which the model does not declare");
        }
        Protocol.PLakehouseAccessPoint point = null;
        String group = null;
        List<String> ids = new ArrayList<>();
        for (Protocol.PAccessPointGroup g : product.get().dataProduct().accessPointGroups()) {
            for (Protocol.PLakehouseAccessPoint ap : g.accessPoints()) {
                ids.add(ap.id());
                if (!ap.id().equals(read.accessPoint())) {
                    continue;
                }
                if (point != null) {
                    return new Found(null, "the data product " + read.product() + " holds two access points '"
                            + read.accessPoint() + "', in its groups '" + group + "' and '" + g.id() + "': #P{"
                            + name(read) + "}# names no one access point");
                }
                point = ap;
                group = g.id();
            }
        }
        if (point == null) {
            return new Found(null, "the data product " + read.product() + " has no access point '"
                    + read.accessPoint() + "': its access points are " + ids);
        }
        List<String> parameters = point.func().parameters().stream().map(Variable::name).toList();
        if (parameters.size() != read.values().size()) {
            return new Found(null, "the access point " + name(read) + " takes " + counted(parameters.size())
                    + (parameters.isEmpty() ? "" : " (" + String.join(", ", parameters) + ")") + ", and it is read with "
                    + counted(read.values().size()) + ": write a value for each parameter, in brackets after its name");
        }
        return new Found(point, null);
    }

    /** A read of {@code point} with its own parameters for values, {@code {day: StrictDate[1]|
     *  #P{product.accessPoint($day)}#}}: what a compile types of an access point, so it finds what a query's read
     *  would. A parameter with no type is left out of the lambda's, and is refused as the function is typed. */
    static LambdaFunction withItsOwnParameters(String product, Protocol.PLakehouseAccessPoint point) {
        List<Variable> parameters = point.func().parameters();
        List<ValueSpecification> values = new ArrayList<>();
        parameters.forEach(p -> values.add(new Variable(p.name())));
        return new LambdaFunction(parameters.stream().filter(p -> p.type() != null).toList(),
                List.of(new DataProductAccessor(product, point.id(), values, null)), null);
    }

    private static String counted(int values) {
        return values == 0 ? "no values" : values == 1 ? "1 value" : values + " values";
    }

    /** An access point's function, {@code body} typed over {@code parameters}: one returning other than a relation is
     *  refused. */
    static TypedLambda function(List<String> names, List<Type.Param> parameters, TypedSpec body) {
        if (!Type.isRelation(body.info().type())) {
            throw new TypeInferenceException("its function returns " + body.info().type().typeName()
                    + ", not a relation: an access point is read as a relation");
        }
        return new TypedLambda(names, List.of(body), ExprType.one(new Type.FunctionType(parameters,
                new Type.Param(body.info().type(), body.info().multiplicity()))));
    }

    /** The read of {@code point}: its {@code function} applied to {@code values}. */
    static TypedSpec read(DataProductAccessor read, Protocol.PLakehouseAccessPoint point, TypedLambda function,
            List<TypedSpec> values) {
        return new TypedAccessPointRead(read.product(), read.accessPoint(), point.targetEnvironment(), function,
                values, function.body().get(0).info());
    }
}
