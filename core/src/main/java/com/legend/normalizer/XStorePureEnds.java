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
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.MappingDefinition.AssociationBinding.Ends;
import com.legend.protocol.Multiplicity;
import com.legend.model.PropertyMapping;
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

    /** An XStore END resolved against the mapping: a Relation(~func) set
     * (pipeline + column view), a RELATIONAL set converted to its column
     * view, or a PURE set (property space — no pipeline, no column view;
     * {@code localProps} names its {@code +prop} lines). */
    record XEnd(@com.legend.base.Nullable SetNode pipeline, 
            ClassMapping.@com.legend.base.Nullable RelationFunction colsView, 
            String setId, boolean pure, Set<String> localProps,
            boolean lossyView, Map<String, TypeExpression> localTypes) {
        XEnd(@com.legend.base.Nullable SetNode pipeline,
                ClassMapping.@com.legend.base.Nullable RelationFunction colsView,
                String setId, boolean pure, Set<String> localProps) {
            this(pipeline, colsView, setId, pure, localProps, false, Map.of());
        }
    }

    static XEnd xstoreEndOf(ResolvedMapping md,
            String classFqn, @com.legend.base.Nullable String setId, ModelBuilder model) {
        // the end sets may live in INCLUDED mappings (modelJoins:
        // XStore lines over include LegalEntityMapping/TradesMapping) —
        // the engine compiles the include closure as one mapping
        List<LegacyMappingDefinition> closure = new ArrayList<>();
        closure.addAll(md.closure());
        List<ClassMapping> cms = new ArrayList<>();
        for (LegacyMappingDefinition m : closure) {
            cms.addAll(m.classMappings());
        }
        for (ClassMapping cm : cms) {
            if (cm instanceof ClassMapping.RelationFunction rf
                    && rf.className().equals(classFqn)
                    && (setId == null
                            || setId.equals(ResolvedMapping.idOf(rf)))) {
                Set<String> locals = new LinkedHashSet<>();
                for (ClassMapping.RelationFunction.Col c : rf.columns()) {
                    if (c.local()) {
                        locals.add(c.property());
                    }
                }
                return new XEnd(
                        MappingNormalizer.relationFunctionPipeline(rf, model),
                        rf, ResolvedMapping.idOf(rf), false, locals);
            }
        }
        for (ClassMapping cm : cms) {
            if (cm instanceof ClassMapping.Relational rcm
                    && rcm.className().equals(classFqn)
                    && (setId == null
                            || setId.equals(ResolvedMapping.idOf(rcm)))) {
                List<ClassMapping.RelationFunction.Col> cols = new ArrayList<>();
                Set<String> locals = new LinkedHashSet<>();
                Map<String, TypeExpression> localTypes = new LinkedHashMap<>();
                // LOSSY: a property the column view cannot carry — an
                // expression-bound or join-chain +prop, a join-mapped
                // scalar, an embedded ctor. Such an end takes the
                // property-space route, where the resolver substitutes the
                // set's REAL bindings (the engine compiles each end's
                // property mapping into the condition —
                // relationalModelJoins.pure; batch 110). An EXACT view
                // keeps the column-space emission verbatim.
                boolean lossy = false;
                for (PropertyMapping pm : rcm.propertyMappings()) {
                    if (pm instanceof PropertyMapping.Column c) {
                        cols.add(new ClassMapping.RelationFunction.Col(
                                c.propertyName(), c.column(), false));
                    } else if (pm instanceof PropertyMapping.LocalProperty lp) {
                        if (lp.body() instanceof PropertyMapping.Column lc) {
                            cols.add(new ClassMapping.RelationFunction.Col(
                                    lp.propertyName(), lc.column(), true));
                        } else {
                            lossy = true;
                        }
                        locals.add(lp.propertyName());
                        localTypes.put(lp.propertyName(), lp.type());
                    } else {
                        lossy = true;
                    }
                }
                // TABLE-BACKED: the column view is LOSSY (a +prop bound to
                // an expression or a join chain has no column here) — an
                // XStore over such an end takes the property-space route,
                // where the resolver substitutes the set's REAL bindings
                // (the engine compiles each end's property mapping into the
                // condition — relationalModelJoins.pure; batch 110)
                return new XEnd(
                        ViewRelation.mainSourceRef(md, classFqn, model),
                        new ClassMapping.RelationFunction(classFqn,
                                ResolvedMapping.idOf(rcm), null, rcm.root(),
                                "<relational>", cols),
                        ResolvedMapping.idOf(rcm), false, locals, lossy,
                        localTypes);
            }
        }
        for (ClassMapping cm : cms) {
            if (cm instanceof ClassMapping.Pure pcm
                    && pcm.className().equals(classFqn)
                    && (setId == null
                            || setId.equals(ResolvedMapping.idOf(pcm)))) {
                Set<String> locals = new LinkedHashSet<>();
                for (ClassMapping.Pure.PropertyBinding pb
                        : pcm.propertyBindings()) {
                    if (pb.local()) {
                        locals.add(pb.propertyName());
                    }
                }
                return new XEnd(null, null,
                        ResolvedMapping.idOf(pcm), true, locals);
            }
        }
        throw new NotImplementedException(
                "XStore/ModelJoin association end class '" + classFqn
                + "' resolves to no Relation or Relational set"
                + (setId != null ? " for set id '" + setId + "'" : "")
                + " in '" + md.qualifiedName() + "'");
    }

    /** The sets the lines of {@code xs} go between: a line of a union is one of each of its sets, and lines of every set
     *  of a union are one of the union. */
    static List<Ends> between(ResolvedMapping md, AssociationDefinition ad, AssociationMapping.Cross xs) {
        String first = ad.property1().targetClassFqn();
        String second = ad.property2().targetClassFqn();
        Set<Ends> out = new LinkedHashSet<>();
        for (AssociationMapping.Cross.XStoreProperty line : xs.propertyMappings2()) {
            boolean toFirst = line.propertyName().equals(ad.property1().propertyName());
            for (String a : withItsSets(md, first, toFirst ? line.targetSetId() : line.sourceSetId())) {
                for (String b : withItsSets(md, second, toFirst ? line.sourceSetId() : line.targetSetId())) {
                    out.add(new Ends(a, b));
                }
            }
        }
        for (ClassMapping.Union u : unionsOf(md, first)) {
            for (String b : out.stream().map(Ends::second).distinct().toList()) {
                if (u.memberSetIds().stream().allMatch(a -> out.contains(new Ends(a, b)))) {
                    out.add(new Ends(ResolvedMapping.idOf(u), b));
                }
            }
        }
        for (ClassMapping.Union u : unionsOf(md, second)) {
            for (String a : out.stream().map(Ends::first).distinct().toList()) {
                if (u.memberSetIds().stream().allMatch(b -> out.contains(new Ends(a, b)))) {
                    out.add(new Ends(a, ResolvedMapping.idOf(u)));
                }
            }
        }
        return List.copyOf(out);
    }

    private static List<ClassMapping.Union> unionsOf(ResolvedMapping md, String classFqn) {
        return md.visibleSets().values().stream().filter(c -> c.className().equals(classFqn))
                .filter(ClassMapping.Union.class::isInstance).map(ClassMapping.Union.class::cast).toList();
    }

    /** The id of the set a line names, or of the one of {@code classFqn} it means where it names none, and of a union
     *  those of its sets. */
    private static Set<String> withItsSets(ResolvedMapping md, String classFqn,
            @com.legend.base.Nullable String setId) {
        String id = setId != null ? setId : AssociationSynthesis.setOf(md, classFqn);
        Set<String> out = new LinkedHashSet<>();
        addWithItsSets(md, com.legend.model.SetId.of(id, classFqn), out);
        return out;
    }

    private static void addWithItsSets(ResolvedMapping md, String id, Set<String> out) {
        if (out.add(id) && md.set(id) instanceof ClassMapping.Union u) {
            u.memberSetIds().forEach(m -> addWithItsSets(md, m, out));
        }
    }

    /** The end of {@code classFqn} that the lines name {@code setId} first, and all of {@code sets}: in Pure where one of
     *  them is, with the local properties of each. */
    static XEnd endOf(ResolvedMapping md, String classFqn, @com.legend.base.Nullable String setId,
            java.util.stream.Stream<String> sets, ModelBuilder model) {
        List<XEnd> each = sets.distinct().filter(id -> md.set(id) instanceof ClassMapping c
                && !(c instanceof ClassMapping.Union) && !(c instanceof ClassMapping.Inheritance)
                && c.className().equals(classFqn)).map(id -> xstoreEndOf(md, classFqn, id, model)).toList();
        XEnd end = md.set(setId) instanceof ClassMapping.Union && !each.isEmpty() ? each.get(0)
                : xstoreEndOf(md, classFqn, setId, model);
        Set<String> locals = new LinkedHashSet<>(end.localProps());
        each.forEach(e -> locals.addAll(e.localProps()));
        return new XEnd(end.pipeline(), end.colsView(), end.setId(), end.pure() || each.stream().anyMatch(XEnd::pure),
                locals, end.lossyView(), end.localTypes());
    }

    /**
     * The property-space synthesis — same orientation and
     * direction-agreement rules as the column-space emission, condition
     * kept over the end classes with set-local reads marked.
     */
    static FunctionDefinition synthesize(ResolvedMapping md,
            AssociationMapping.Cross xs, AssociationDefinition ad,
            String classA, String classB, XEnd endA, XEnd endB) {
        SetNode.Row srcRow = SetNode.Row.own("srcRow");
        SetNode.Row tgtRow = SetNode.Row.own("tgtRow");
        boolean selfAssoc = classA.equals(classB);
        List<SetNode.Pure> conds = new ArrayList<>();
        for (AssociationMapping.Cross.XStoreProperty cand
                : xs.propertyMappings2()) {
            boolean isProp1 = cand.propertyName()
                    .equals(ad.property1().propertyName());
            if (!isProp1 && !cand.propertyName()
                    .equals(ad.property2().propertyName())) {
                // the record refuses it first (MappingReferences)
                throw MappingReferences.missedByRecord(MappingReferences.xstoreLineMatchesNeitherEnd(
                        cand.propertyName(), xs.associationName(), md.qualifiedName()));
            }
            // orientation mirrors synthesizeXStoreMapping (audit 8 S1)
            SetNode.Row thatRow;
            if (selfAssoc) {
                thatRow = isProp1 ? tgtRow : srcRow;
            } else {
                thatRow = isProp1 ? srcRow : tgtRow;
            }
            SetNode.Row thisRow = thatRow == srcRow ? tgtRow : srcRow;
            XEnd thatEnd = isProp1 ? endA : endB;
            XEnd thisEnd = isProp1 ? endB : endA;
            // the condition stays as it was written, its AUTHORED operand order with it (the engine spells
            // `$this.entityIdFk == $that.entityId` verbatim — the modelJoins goldens, and
            // testPersonToFirmUsingFromProject's XStore plan equals its single-store plan): $this and $that are
            // the oriented rows, a property an end's SET declares as a local (+p) its marker
            conds.add(SetNode.Pure.over(cand.expression(), "this", view(thisRow, thisEnd),
                    "that", view(thatRow, thatEnd)));
        }
        if (conds.isEmpty()) {
            // the record refuses it first (MappingReferences)
            throw MappingReferences.missedByRecord(
                    MappingReferences.xstoreNoLines(xs.associationName(), md.qualifiedName()));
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
    private static SetNode.View view(SetNode.Row row, XEnd end) {
        // NOTE (batch 110 probe): the marker is Any-typed, so an ORDERING comparison over a +prop on this route
        // does not type (lessThan(Any, Integer)); a cast to the declared local type was tried and regressed six
        // XStore Pure-end tests — the typed-local read is an open leg of route A
        Map<String, SetNode> locals = new LinkedHashMap<>();
        for (String local : end.localProps()) {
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
