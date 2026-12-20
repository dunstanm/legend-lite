// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec.typed;

import com.legend.compiler.element.type.ExprType;

import java.util.List;

/**
 * A data product's access point read as a relation, {@code #P{product.accessPoint}#}, typed
 * (docs/designs/2026-12-18-querying-data-products.md, item 1): the access point's function applied to nothing,
 * {@code body} -- its lambda typed when a query first reads it, in an {@link TypedEval} -- its relation the read's.
 * Phase G&frac12; inlines the read as it inlines any call ({@code UserCallInliner}): the node dissolves into its
 * relation there, the access point recorded as read for the planner, which serves one with a target only on a runtime
 * of that engine. No node of this kind survives G&frac12;.
 *
 * @param product     the product's full name
 * @param accessPoint the access point's id
 * @param target      the engine the access point is served on, as written ({@code LH(Target, |...)}); null: wherever
 *                    the query runs
 * @param body        the access point's function applied, a {@link TypedEval} of its lambda
 * @param info        the function's relation type
 */
public record TypedAccessPointRead(String product, String accessPoint, @com.legend.base.Nullable String target,
        TypedSpec body, ExprType info) implements TypedSpec {

    /** What the planner checks of a read once its runtime is known: the access point and its target. */
    public record Served(String product, String accessPoint, @com.legend.base.Nullable String target) {
    }

    /** The error a phase after G&frac12; raises where this node reaches it: an inliner's gap, never the user's. */
    public IllegalStateException escaped() {
        return new IllegalStateException("the access point read #P{" + product + "." + accessPoint + "}# reached a"
                + " phase after G½, which inlines it");
    }

    @Override
    public List<TypedSpec> children() {
        return List.of(body);
    }

    @Override
    public TypedSpec withChildren(List<TypedSpec> kids) {
        TypedSpec.expectChildren(kids, 1, "TypedAccessPointRead");
        return new TypedAccessPointRead(product, accessPoint, target, kids.get(0), info);
    }

    @Override
    public TypedSpec withInfo(ExprType info) {
        return new TypedAccessPointRead(product, accessPoint, target, body, info);
    }
}
