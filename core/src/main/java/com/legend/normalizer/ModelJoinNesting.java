// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.error.UnsupportedMappingException;
import com.legend.model.AssociationDefinition;
import com.legend.model.AssociationMapping;
import com.legend.model.ClassMapping;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the load step finds of a model join: its two ends, and its condition with the ends it reads through. A
 * NESTED HOP ({@code $employees.address.city}) goes through another association with a model join of its own in the
 * mapping: that association's end is joined in beside the row the hop starts from, and the hop reads its column.
 */
final class ModelJoinNesting {

    private ModelJoinNesting() {
    }

    /** One hop: the row's variable, and the property of its class that leads to another association's end. */
    private record Hop(String var, String property) {
    }

    static ResolvedAssociation.Joined resolve(AssociationMapping.ModelJoin mj, AssociationDefinition ad,
            ResolvedMapping md, ModelBuilder model) {
        Found<ResolvedEnd> a = Found.of(() -> ResolvedEnd.of(md, ad.property1().targetClassFqn(), null, model));
        Found<ResolvedEnd> b = Found.of(() -> ResolvedEnd.of(md, ad.property2().targetClassFqn(), null, model));
        return new ResolvedAssociation.Joined(a, b,
                Found.of(() -> reading(mj, ad, a.found(), b.found(), md, model)));
    }

    private static ResolvedAssociation.Reading reading(AssociationMapping.ModelJoin mj, AssociationDefinition ad,
            ResolvedEnd endA, ResolvedEnd endB, ResolvedMapping md, ModelBuilder model) {
        String name = mj.associationName();
        ResolvedEnd.OfRows a = ofRows(endA, name, md);
        ResolvedEnd.OfRows b = ofRows(endB, name, md);
        String classA = ad.property1().targetClassFqn();
        String classB = ad.property2().targetClassFqn();
        if (mj.lambda().parameters().size() != 2) {
            throw new UnsupportedMappingException(
                    "ModelJoin for '" + name + "' needs a"
                    + " 2-param lambda; got " + mj.lambda().parameters().size());
        }
        Ends vars = vars(mj, ad, classA, classB);
        ValueSpecification written = written(mj);
        Set<Hop> hops = new LinkedHashSet<>();
        collectNestedHops(written, Set.of(vars.first(), vars.second()), hops);
        List<Found<ResolvedAssociation.Nested>> nested = new ArrayList<>();
        // the ends beside each row, by the property that leads to each, with the column of each of their properties
        Map<String, Map<String, Map<String, String>>> beside = new HashMap<>();
        for (Hop hop : hops) {
            boolean fromFirst = hop.var().equals(vars.first());
            ResolvedEnd.OfRows from = fromFirst ? a : b;
            if (from.columns().columns().stream().anyMatch(
                    c -> c.property().equals(hop.property()) && c.column() != null)) {
                continue;
            }
            Found<ResolvedAssociation.Nested> found = Found.of(
                    () -> nested(name, hop, fromFirst, fromFirst ? classA : classB, from, md, model));
            nested.add(found);
            ResolvedAssociation.Nested end = found.value();
            if (end == null) {
                // the writing raises it where it reaches the hop
                break;
            }
            Map<String, String> columns = new LinkedHashMap<>();
            for (ClassMapping.RelationFunction.Col c : end.end().columns().columns()) {
                if (c.column() != null) {
                    columns.put(c.property(), c.column());
                }
            }
            beside.computeIfAbsent(hop.var(), var -> new HashMap<>()).put(hop.property(), columns);
        }
        return new ResolvedAssociation.Reading(nested, Found.of(() -> new ResolvedAssociation.Condition(written,
                vars.first(), RelationReads.of(vars.first(), a.columns(), name, md.qualifiedName(),
                        beside.getOrDefault(vars.first(), Map.of()), model, written),
                vars.second(), RelationReads.of(vars.second(), b.columns(), name, md.qualifiedName(),
                        beside.getOrDefault(vars.second(), Map.of()), model, written))));
    }

    /** The end {@code hop} reads through, by its association's own model join in the mapping. */
    private static ResolvedAssociation.Nested nested(String name, Hop hop, boolean fromFirst, String fromClass,
            ResolvedEnd.OfRows from, ResolvedMapping md, ModelBuilder model) {
        AssociationDefinition ad = model.findAssociationOf(fromClass, hop.property())
                .orElseThrow(() -> new UnsupportedMappingException("ModelJoin for '" + name + "': '$" + hop.var() + "."
                        + hop.property() + "' is neither a column of '" + fromClass + "' nor an association's end"
                        + " (mapping=" + md.qualifiedName() + ")"));
        String toClass = ad.property1().propertyName().equals(hop.property())
                ? ad.property1().targetClassFqn() : ad.property2().targetClassFqn();
        AssociationMapping.ModelJoin mj = null;
        for (int at = 0; at < md.associationMappings().size(); at++) {
            AssociationDefinition of = md.association(at);
            if (md.associationMappings().get(at) instanceof AssociationMapping.ModelJoin join
                    && of != null && of.qualifiedName().equals(ad.qualifiedName())) {
                mj = join;
            }
        }
        if (mj == null) {
            throw new UnsupportedMappingException("ModelJoin for '"
                    + name + "': nested hop '$" + hop.var()
                    + "." + hop.property() + "' navigates association '"
                    + ad.qualifiedName() + "' which has no ModelJoin"
                    + " in this mapping — only ModelJoin-backed nested"
                    + " hops compose yet");
        }
        AssociationMapping.ModelJoin join = mj;
        ResolvedEnd.OfRows to = ofRows(ResolvedEnd.of(md, toClass, null, model), join.associationName(), md);
        return new ResolvedAssociation.Nested(fromFirst, hop.property(), to, Found.of(() -> {
            if (join.lambda().parameters().size() != 2) {
                throw new UnsupportedMappingException("nested ModelJoin '"
                        + join.associationName() + "' needs a 2-param lambda");
            }
            Ends vars = vars(join, ad, fromClass, toClass);
            ValueSpecification written = written(join);
            return new ResolvedAssociation.Condition(written,
                    vars.first(), RelationReads.of(vars.first(), from.columns(), join.associationName(),
                            md.qualifiedName(), Map.of(), model, written),
                    vars.second(), RelationReads.of(vars.second(), to.columns(), join.associationName(),
                            md.qualifiedName(), Map.of(), model, written));
        }));
    }

    private static ResolvedEnd.OfRows ofRows(ResolvedEnd end, String name, ResolvedMapping md) {
        if (end instanceof ResolvedEnd.OfRows rows) {
            return rows;
        }
        throw new UnsupportedMappingException(
                "ModelJoin association '" + name
                + "' has a Pure-set end — the property-space route"
                + " covers XStore only so far (mapping="
                + md.qualifiedName() + ")");
    }

    private static ValueSpecification written(AssociationMapping.ModelJoin mj) {
        return mj.lambda().body().get(mj.lambda().body().size() - 1);
    }

    /** The variables a model join names its two ends by. */
    private record Ends(String first, String second) {
    }

    /** The end-var pairing shared by top-level and NESTED ModelJoins:
     * exact type FQN when the ends differ, else the engine's
     * property-name rule — never suffix matching. */
    private static Ends vars(AssociationMapping.ModelJoin mj, AssociationDefinition ad, String classA,
            String classB) {
        Variable p0 = mj.lambda().parameters().get(0);
        Variable p1 = mj.lambda().parameters().get(1);
        String t0 = p0.type() instanceof TypeExpression.NameRef nr0 ? nr0.name() : null;
        String t1 = p1.type() instanceof TypeExpression.NameRef nr1 ? nr1.name() : null;
        if (!classA.equals(classB) && classA.equals(t0) && classB.equals(t1)) {
            return new Ends(p0.name(), p1.name());
        }
        if (!classA.equals(classB) && classA.equals(t1) && classB.equals(t0)) {
            return new Ends(p1.name(), p0.name());
        }
        if (p0.name().equals(ad.property1().propertyName())
                && p1.name().equals(ad.property2().propertyName())) {
            return new Ends(p0.name(), p1.name());
        }
        if (p1.name().equals(ad.property1().propertyName())
                && p0.name().equals(ad.property2().propertyName())) {
            return new Ends(p1.name(), p0.name());
        }
        throw new UnsupportedMappingException(
                "ModelJoin for '" + mj.associationName() + "': lambda params ["
                + p0.name() + ": " + t0 + ", " + p1.name() + ": " + t1
                + "] pair with the association ends neither by exact type"
                + " nor by the engine's property-name rule");
    }

    /** Two-hop reads {@code $end.assocProp.leaf} in a ModelJoin body. */
    private static void collectNestedHops(ValueSpecification v, Set<String> endVars, Set<Hop> out) {
        if (v instanceof AppliedProperty ap
                && ap.receiver() instanceof AppliedProperty mid
                && mid.receiver() instanceof Variable var
                && endVars.contains(var.name())) {
            out.add(new Hop(var.name(), mid.property()));
            return;
        }
        v.children().forEach(x -> collectNestedHops(x, endVars, out));
    }
}
