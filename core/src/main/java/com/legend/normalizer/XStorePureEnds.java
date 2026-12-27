// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.compiler.SynthFqn;
import com.legend.error.NotImplementedException;
import com.legend.model.AssociationDefinition;
import com.legend.model.AssociationMapping;
import com.legend.model.ClassMapping;
import com.legend.model.FunctionDefinition;
import com.legend.model.MappingDefinition.AssociationBinding.Ends;
import com.legend.protocol.Multiplicity;
import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.model.SynthHat;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.PureCollection;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * XStore association ENDS and the PROPERTY-SPACE emission (route A,
 * docs/XSTORE_LEG.md): a {@code ClassMapping.Pure} end has no relation at
 * normalize time — its rows exist only once the resolver composes the M2M
 * set over its (possibly JSON-framed) source. The synthesized predicate
 * for such an association therefore pins the two SETS by id and keeps the
 * condition in PROPERTY space over the end classes:
 * {@code legacyAssocPredicate(a, b, 'setA', 'setB', {srcRow,tgtRow|cond})}
 * (the String-args overload). Set-LOCAL ({@code +prop}) reads cannot type
 * as class properties, so they emit as
 * {@code legacyLocalProperty($row, 'prop')} — conform-by-emission; the
 * resolver's association route substitutes both sides through the sets'
 * composed bindings. Relational/Relation ends keep the column-space
 * emission ({@link MappingNormalizer#synthesizeXStoreMapping}) verbatim.
 */
final class XStorePureEnds {

    private XStorePureEnds() {
    }

    /** What the load step finds of a cross-store association mapping, {@code first} telling for each of its lines
     *  whether it maps the association's first property: the sets its lines go between, its two ends by those, and
     *  each line's condition over the ends' rows, where both have rows that every property is a column of. */
    static ResolvedAssociation.Cross resolve(AssociationMapping.Cross xs, AssociationDefinition ad, boolean[] first,
            ResolvedMapping md, ModelBuilder model) {
        // the line's [srcSet, tgtSet] ids select the sets: srcSet = the
        // OWNING end's, tgtSet = the line's target end's (engine
        // PropertyMappingBuilder uses them the same way)
        AssociationMapping.Cross.XStoreProperty named = xs.propertyMappings2().get(0);
        String setA = first[0] ? named.targetSetId() : named.sourceSetId();
        String setB = first[0] ? named.sourceSetId() : named.targetSetId();
        List<Ends> between = between(xs, ad, first, md);
        Found<ResolvedEnd> a = Found.of(() -> ResolvedEnd.of(md, ad.property1().targetClassFqn(), setA,
                between.stream().map(Ends::first).toList(), model));
        Found<ResolvedEnd> b = Found.of(() -> ResolvedEnd.of(md, ad.property2().targetClassFqn(), setB,
                between.stream().map(Ends::second).toList(), model));
        if (!(a.value() instanceof ResolvedEnd.OfRows endA) || !(b.value() instanceof ResolvedEnd.OfRows endB)
                || endA instanceof ResolvedEnd.OfTable tableA && tableA.lossy()
                || endB instanceof ResolvedEnd.OfTable tableB && tableB.lossy()) {
            return new ResolvedAssociation.Cross(first, between, a, b, null);
        }
        return new ResolvedAssociation.Cross(first, between, a, b, Found.of(() -> {
            List<ResolvedAssociation.Condition> conditions = new ArrayList<>();
            for (int at = 0; at < first.length; at++) {
                ValueSpecification written = xs.propertyMappings2().get(at).expression();
                conditions.add(new ResolvedAssociation.Condition(written,
                        "this", RelationReads.of("this", (first[at] ? endB : endA).columns(), xs.associationName(),
                                md.qualifiedName(), Map.of(), model, written),
                        "that", RelationReads.of("that", (first[at] ? endA : endB).columns(), xs.associationName(),
                                md.qualifiedName(), Map.of(), model, written)));
            }
            return conditions;
        }));
    }

    /** The sets the lines of {@code xs} go between: a line of a union is one of each of its sets, and lines of every set
     *  of a union are one of the union. */
    private static List<Ends> between(AssociationMapping.Cross xs, AssociationDefinition ad, boolean[] first,
            ResolvedMapping md) {
        AssociationLines.End endA = AssociationLines.End.of(ad.property1().targetClass(), md);
        AssociationLines.End endB = AssociationLines.End.of(ad.property2().targetClass(), md);
        Set<Ends> out = new LinkedHashSet<>();
        for (int at = 0; at < first.length; at++) {
            AssociationMapping.Cross.XStoreProperty line = xs.propertyMappings2().get(at);
            for (String a : withItsSets(md, endA, first[at] ? line.targetSetId() : line.sourceSetId())) {
                for (String b : withItsSets(md, endB, first[at] ? line.sourceSetId() : line.targetSetId())) {
                    out.add(new Ends(a, b));
                }
            }
        }
        for (ClassMapping.Union u : unionsOf(md, endA)) {
            for (String b : out.stream().map(Ends::second).distinct().toList()) {
                if (u.memberSetIds().stream().allMatch(a -> out.contains(new Ends(a, b)))) {
                    out.add(new Ends(ResolvedMapping.idOf(u), b));
                }
            }
        }
        for (ClassMapping.Union u : unionsOf(md, endB)) {
            for (String a : out.stream().map(Ends::first).distinct().toList()) {
                if (u.memberSetIds().stream().allMatch(b -> out.contains(new Ends(a, b)))) {
                    out.add(new Ends(a, ResolvedMapping.idOf(u)));
                }
            }
        }
        return List.copyOf(out);
    }

    /** The unions of the end's class, each by the id the mapping sees it by. */
    private static List<ClassMapping.Union> unionsOf(ResolvedMapping md, AssociationLines.End end) {
        return end.cls() == null ? List.of() : md.sets(end.cls()).stream()
                .filter(set -> md.set(ResolvedMapping.idOf(set)) == set)
                .filter(ClassMapping.Union.class::isInstance).map(ClassMapping.Union.class::cast).toList();
    }

    /** The id of the set a line names, or of the one of {@code end} it means where it names none, and of a union those of
     *  its sets. None where the mapping has no set of the end's class. */
    private static Set<String> withItsSets(ResolvedMapping md, AssociationLines.End end,
            @com.legend.base.Nullable String setId) {
        Set<String> out = new LinkedHashSet<>();
        String id = setId != null ? setId : end.id();
        if (id != null) {
            addWithItsSets(md, id, out);
        }
        return out;
    }

    private static void addWithItsSets(ResolvedMapping md, String id, Set<String> out) {
        if (out.add(id) && md.set(id) instanceof ClassMapping.Union u) {
            u.memberSetIds().forEach(m -> addWithItsSets(md, m, out));
        }
    }

    /**
     * The property-space synthesis — same orientation and
     * direction-agreement rules as the column-space emission, condition
     * kept over the end classes with set-local reads marked.
     */
    static FunctionDefinition synthesize(ResolvedMapping md,
            AssociationMapping.Cross xs, ResolvedAssociation.Cross resolved,
            String classA, String classB, ResolvedEnd endA, ResolvedEnd endB) {
        SetNode.Row srcRow = SetNode.Row.own("srcRow");
        SetNode.Row tgtRow = SetNode.Row.own("tgtRow");
        boolean selfAssoc = classA.equals(classB);
        List<SetNode.Pure> conds = new ArrayList<>();
        for (int at = 0; at < xs.propertyMappings2().size(); at++) {
            AssociationMapping.Cross.XStoreProperty cand = xs.propertyMappings2().get(at);
            boolean isProp1 = resolved.first()[at];
            // orientation mirrors synthesizeXStoreMapping (audit 8 S1)
            SetNode.Row thatRow;
            if (selfAssoc) {
                thatRow = isProp1 ? tgtRow : srcRow;
            } else {
                thatRow = isProp1 ? srcRow : tgtRow;
            }
            SetNode.Row thisRow = thatRow == srcRow ? tgtRow : srcRow;
            ResolvedEnd thatEnd = isProp1 ? endA : endB;
            ResolvedEnd thisEnd = isProp1 ? endB : endA;
            // the condition stays as it was written, its AUTHORED operand order with it (the engine spells
            // `$this.entityIdFk == $that.entityId` verbatim — the modelJoins goldens, and
            // testPersonToFirmUsingFromProject's XStore plan equals its single-store plan): $this and $that are
            // the oriented rows, a property an end's SET declares as a local (+p) its marker
            conds.add(SetNode.Pure.over(cand.expression(), "this", view(thisRow, thisEnd),
                    "that", view(thatRow, thatEnd)));
        }
        SetNode body = SetNodes.exact(Pure.Lite.LEGACY_ASSOC_PREDICATE,
                List.of(new SetNode.Row("a"), new SetNode.Row("b"),
                        new SetNode.Text(endA.setId()),
                        new SetNode.Text(endB.setId()),
                        new SetNode.Lambda(List.of(srcRow, tgtRow),
                                List.of(agreed(conds, xs.associationName(), md.qualifiedName())))));
        FunctionDefinition.ParameterDefinition pA =
                new FunctionDefinition.ParameterDefinition("a",
                        new TypeExpression.NameRef(classA),
                        Multiplicity.Concrete.PURE_ONE);
        FunctionDefinition.ParameterDefinition pB =
                new FunctionDefinition.ParameterDefinition("b",
                        new TypeExpression.NameRef(classB),
                        Multiplicity.Concrete.PURE_ONE);
        return new FunctionDefinition(
                SynthFqn.mappingAssoc(md.qualifiedName(), xs.associationName()),
                List.of(), List.of(), List.of(pA, pB),
                new TypeExpression.NameRef(
                        "meta::pure::metamodel::type::Boolean"),
                Multiplicity.Concrete.PURE_ONE,
                new com.legend.model.NodeBody(body),
                List.of(), List.of())
                .withSynthesizedFrom(new FunctionDefinition.Synthesized(
                        SynthHat.ASSOC, md.qualifiedName(),
                        xs.associationName()));
    }

    /** The view of an end's row in the property-space condition: the row itself, a property the end's SET declares
     *  as a local ({@code +p}) the {@code legacyLocalProperty} marker over it. */
    private static SetNode.View view(SetNode.Row row, ResolvedEnd end) {
        // NOTE (batch 110 probe): the marker is Any-typed, so an ORDERING comparison over a +prop on this route
        // does not type (lessThan(Any, Integer)); a cast to the declared local type was tried and regressed six
        // XStore Pure-end tests — the typed-local read is an open leg of route A
        Map<String, SetNode> locals = new LinkedHashMap<>();
        for (String local : end.locals()) {
            locals.put(local, SetNodes.exact(Pure.Lite.LEGACY_LOCAL_PROPERTY,
                    List.of(row, new SetNode.Text(local))));
        }
        return new SetNode.View(row, true, locals, Map.of());
    }

    /** The one condition the lines of a cross-store association state: the first's, in its AUTHORED operand order.
     *  The two directions must AGREE (audit S6): a single shared predicate is required for now. */
    static SetNode.Pure agreed(List<SetNode.Pure> conds, String assocName, String mappingName) {
        SetNode.Pure first = conds.get(0);
        for (SetNode.Pure c : conds) {
            if (!sameCondition(c.written(), c.views(), first.written(), first.views())) {
                throw new NotImplementedException(
                        "XStore association '" + assocName
                        + "' has direction-specific conditions; a single"
                        + " shared predicate is required for now (mapping="
                        + mappingName + ")");
            }
        }
        return first;
    }

    /** The row {@code view}'s variable is; null where it is none, or no row whole. */
    private static @com.legend.base.Nullable SetNode whole(SetNode.@com.legend.base.Nullable View view) {
        return view != null && view.whole() ? view.row() : null;
    }

    /** Whether {@code a} and {@code b}, each read through its own views, are one condition: the same expression
     *  over the same rows' reads, but for the order of the operands of an equality, a conjunction or a
     *  disjunction, which commute (the two direction lines write one predicate with {@code $this} and
     *  {@code $that} exchanged, {@code $this.id == $that.firmId} and {@code $this.firmId == $that.id}, and may
     *  order its conjuncts differently). */
    private static boolean sameCondition(ValueSpecification a, Map<String, SetNode.View> viewsA,
            ValueSpecification b, Map<String, SetNode.View> viewsB) {
        if (a instanceof Variable va && b instanceof Variable vb) {
            // (a variable that is not its row whole is itself alone)
            SetNode rowA = whole(viewsA.get(va.name()));
            SetNode rowB = whole(viewsB.get(vb.name()));
            return rowA == null || rowB == null ? rowA == rowB && va.name().equals(vb.name()) : rowA.equals(rowB);
        }
        if (a instanceof AppliedProperty pa && b instanceof AppliedProperty pb) {
            SetNode.View viewA = SetNode.View.of(pa.receiver(), viewsA::get);
            SetNode.View viewB = SetNode.View.of(pb.receiver(), viewsB::get);
            if (viewA == null || viewB == null) {
                return viewA == viewB && pa.property().equals(pb.property())
                        && sameCondition(pa.receiver(), viewsA, pb.receiver(), viewsB);
            }
            SetNode readA = viewA.reads().get(pa.property());
            SetNode readB = viewB.reads().get(pb.property());
            return readA == null || readB == null
                    ? readA == readB && pa.property().equals(pb.property()) && viewA.row().equals(viewB.row())
                    : readA.equals(readB);
        }
        if (a instanceof AppliedFunction fa && b instanceof AppliedFunction fb) {
            List<ValueSpecification> pa = fa.parameters();
            List<ValueSpecification> pb = fb.parameters();
            if (!fa.function().equals(fb.function()) || pa.size() != pb.size()) {
                return false;
            }
            return sameConditions(pa, viewsA, pb, viewsB) || pa.size() == 2 && commutes(fa)
                    && sameCondition(pa.get(0), viewsA, pb.get(1), viewsB)
                    && sameCondition(pa.get(1), viewsA, pb.get(0), viewsB);
        }
        if (a instanceof PureCollection ca && b instanceof PureCollection cb) {
            return sameConditions(ca.values(), viewsA, cb.values(), viewsB);
        }
        if (a instanceof LambdaFunction la && b instanceof LambdaFunction lb) {
            return la.parameters().equals(lb.parameters()) && sameConditions(la.body(), viewsA, lb.body(), viewsB);
        }
        return a.equals(b);
    }

    private static boolean commutes(AppliedFunction call) {
        return com.legend.compiler.ResolvedNames.names(call, Pure.EQUAL__ANY_MANY__ANY_MANY.qualifiedName())
                || com.legend.compiler.ResolvedNames.names(call, Pure.AND__BOOLEAN_1__BOOLEAN_1.qualifiedName())
                || com.legend.compiler.ResolvedNames.names(call, Pure.OR__BOOLEAN_1__BOOLEAN_1.qualifiedName());
    }

    private static boolean sameConditions(List<ValueSpecification> a, Map<String, SetNode.View> viewsA,
            List<ValueSpecification> b, Map<String, SetNode.View> viewsB) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!sameCondition(a.get(i), viewsA, b.get(i), viewsB)) {
                return false;
            }
        }
        return true;
    }
}
