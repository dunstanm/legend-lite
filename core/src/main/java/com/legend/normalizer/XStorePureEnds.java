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
import com.legend.compiler.spec.BodyBuilder;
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
    static FunctionDefinition synthesize(BodyBuilder b, ResolvedMapping md,
            AssociationMapping.Cross xs, ResolvedAssociation.Cross resolved,
            String classA, String classB, ResolvedEnd endA, ResolvedEnd endB) {
        boolean selfAssoc = classA.equals(classB);
        List<AssociationMapping.Cross.XStoreProperty> lines = xs.propertyMappings2();
        List<Stated> stated = new ArrayList<>(lines.size());
        for (int at = 0; at < lines.size(); at++) {
            // orientation mirrors synthesizeXStoreMapping (audit 8 S1)
            boolean thatFirst = resolved.first()[at] != selfAssoc;
            stated.add(new Stated(lines.get(at).expression(), Map.of(
                    "this", new Side(!thatFirst, true, locals(resolved.first()[at] ? endB : endA)),
                    "that", new Side(thatFirst, true, locals(resolved.first()[at] ? endA : endB)))));
        }
        requireOne(stated, xs.associationName(), md.qualifiedName());
        boolean thatFirst = resolved.first()[0] != selfAssoc;
        ResolvedEnd thisEnd = resolved.first()[0] ? endB : endA;
        ResolvedEnd thatEnd = resolved.first()[0] ? endA : endB;
        // the condition stays as it was written, its AUTHORED operand order with it (the engine spells
        // `$this.entityIdFk == $that.entityId` verbatim — the modelJoins goldens, and
        // testPersonToFirmUsingFromProject's XStore plan equals its single-store plan): $this and $that are
        // the oriented rows, a property an end's SET declares as a local (+p) its marker
        SetNode body = b.linkedAsWritten(endA.setId(), endB.setId(), (src, tgt) -> {
            Map<String, BodyBuilder.View> views = new LinkedHashMap<>();
            views.put("this", view(b, thatFirst ? tgt : src, thisEnd));
            views.put("that", view(b, thatFirst ? src : tgt, thatEnd));
            return b.written(lines.get(0).expression(), views);
        });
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
    private static BodyBuilder.View view(BodyBuilder b, SetNode row, ResolvedEnd end) {
        // NOTE (batch 110 probe): the marker is Any-typed, so an ORDERING comparison over a +prop on this route
        // does not type (lessThan(Any, Integer)); a cast to the declared local type was tried and regressed six
        // XStore Pure-end tests — the typed-local read is an open leg of route A
        Map<String, SetNode> locals = new LinkedHashMap<>();
        for (String local : end.locals()) {
            locals.put(local, b.exact(Pure.Lite.LEGACY_LOCAL_PROPERTY, row, b.text(local)));
        }
        return b.whole(row, locals);
    }

    private static Map<String, String> locals(ResolvedEnd end) {
        Map<String, String> locals = new LinkedHashMap<>();
        end.locals().forEach(local -> locals.put(local, local));
        return locals;
    }

    /** What a line of a cross-store association states: its condition, and what each variable of that is. */
    record Stated(ValueSpecification written, Map<String, Side> of) {
    }

    /** What a variable of a line's condition is: the row of the association's first end or of its second, read as a row
     *  itself ({@code whole}) or by its properties alone, {@code reads} what each of these is read as. */
    record Side(boolean first, boolean whole, Map<String, ?> reads) {
    }

    /** That the lines of a cross-store association state one condition, which is then the first's, in its AUTHORED
     *  operand order. The two directions must AGREE (audit S6): a single shared predicate is required for now. */
    static void requireOne(List<Stated> lines, String assocName, String mappingName) {
        Stated first = lines.get(0);
        for (Stated line : lines) {
            if (!sameCondition(line.written(), line.of(), first.written(), first.of())) {
                throw new NotImplementedException(
                        "XStore association '" + assocName
                        + "' has direction-specific conditions; a single"
                        + " shared predicate is required for now (mapping="
                        + mappingName + ")");
            }
        }
    }

    private static @com.legend.base.Nullable Side side(ValueSpecification of, Map<String, Side> sides) {
        return of instanceof Variable v ? sides.get(v.name()) : null;
    }

    /** Whether {@code a} and {@code b}, each over its own variables, are one condition: the same expression
     *  over the same rows' reads, but for the order of the operands of an equality, a conjunction or a
     *  disjunction, which commute (the two direction lines write one predicate with {@code $this} and
     *  {@code $that} exchanged, {@code $this.id == $that.firmId} and {@code $this.firmId == $that.id}, and may
     *  order its conjuncts differently). */
    private static boolean sameCondition(ValueSpecification a, Map<String, Side> ofA,
            ValueSpecification b, Map<String, Side> ofB) {
        if (a instanceof Variable va && b instanceof Variable vb) {
            Side rowA = side(va, ofA);
            Side rowB = side(vb, ofB);
            if (rowA != null && rowB != null && rowA.whole() && rowB.whole()) {
                return rowA.first() == rowB.first();
            }
            // a variable that is not its row whole is itself alone
            return (rowA != null && rowA.whole()) == (rowB != null && rowB.whole()) && va.name().equals(vb.name());
        }
        if (a instanceof AppliedProperty pa && b instanceof AppliedProperty pb) {
            Side rowA = side(pa.receiver(), ofA);
            Side rowB = side(pb.receiver(), ofB);
            if (rowA == null || rowB == null) {
                return rowA == rowB && pa.property().equals(pb.property())
                        && sameCondition(pa.receiver(), ofA, pb.receiver(), ofB);
            }
            Object readA = rowA.reads().get(pa.property());
            Object readB = rowB.reads().get(pb.property());
            return rowA.first() == rowB.first() && (readA == null || readB == null
                    ? readA == readB && pa.property().equals(pb.property()) : readA.equals(readB));
        }
        if (a instanceof AppliedFunction fa && b instanceof AppliedFunction fb) {
            List<ValueSpecification> pa = fa.parameters();
            List<ValueSpecification> pb = fb.parameters();
            if (!fa.function().equals(fb.function()) || pa.size() != pb.size()) {
                return false;
            }
            return sameConditions(pa, ofA, pb, ofB) || pa.size() == 2 && commutes(fa)
                    && sameCondition(pa.get(0), ofA, pb.get(1), ofB)
                    && sameCondition(pa.get(1), ofA, pb.get(0), ofB);
        }
        if (a instanceof PureCollection ca && b instanceof PureCollection cb) {
            return sameConditions(ca.values(), ofA, cb.values(), ofB);
        }
        if (a instanceof LambdaFunction la && b instanceof LambdaFunction lb) {
            return la.parameters().equals(lb.parameters()) && sameConditions(la.body(), ofA, lb.body(), ofB);
        }
        return a.equals(b);
    }

    private static boolean commutes(AppliedFunction call) {
        return com.legend.compiler.ResolvedNames.names(call, Pure.EQUAL__ANY_MANY__ANY_MANY.qualifiedName())
                || com.legend.compiler.ResolvedNames.names(call, Pure.AND__BOOLEAN_1__BOOLEAN_1.qualifiedName())
                || com.legend.compiler.ResolvedNames.names(call, Pure.OR__BOOLEAN_1__BOOLEAN_1.qualifiedName());
    }

    private static boolean sameConditions(List<ValueSpecification> a, Map<String, Side> ofA,
            List<ValueSpecification> b, Map<String, Side> ofB) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!sameCondition(a.get(i), ofA, b.get(i), ofB)) {
                return false;
            }
        }
        return true;
    }
}
