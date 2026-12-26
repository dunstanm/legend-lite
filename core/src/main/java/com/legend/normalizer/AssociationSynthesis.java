// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.compiler.SynthFqn;
import com.legend.error.NotImplementedException;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.TypeExpression;
import com.legend.model.AssociationDefinition;
import com.legend.model.AssociationMapping;
import com.legend.model.AssociationPropertyMapping;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.FunctionDefinition;
import com.legend.model.JoinChainElement;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.MappingDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;
import com.legend.model.SynthHat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
/**
 * Association-mapping realization: multi-hop end injection (Option A), per-pair entry gathering, predicate-function synthesis (doc 5.6.1). Split from MappingNormalizer (the Doors split).
 */
final class AssociationSynthesis {

    private AssociationSynthesis() {}

    /**
     * Option A ({@code docs/MAPPING_LEGACY_TO_FUNCTION.md} §5.6.1b): a multi-hop
     * association end is realized as a class-typed Join PM on the end's
     * owning class, flowing through the same join-chain machinery as a
     * class-typed property mapping ({@link #emitJoinChain}). This pre-pass
     * appends those Join PMs to the relevant {@link ClassMapping.Relational}
     * before class-mapping synthesis. Single-hop ends are left to the
     * standalone {@code legacyAssocPredicate} path (§5.6.1).
     */
    static LegacyMappingDefinition injectMultiHopAssociationPMs(ResolvedMapping pp,
                                                                 ModelBuilder model) {
        LegacyMappingDefinition md = pp.raw();
        ResolvedMapping view = pp;
        // INCLUDE-CLOSURE: the association entries, the owning class
        // mappings and the target unions may live in DIFFERENT mapping
        // definitions (multipleChainedJoins V4: top mapping = unions only,
        // includes carry the class sets and the pair entries). Navigation
        // behavior depends on the REQUESTING mapping's context, so the
        // top-level normalization injects — hoisting an included owner
        // set into this definition when needed (the hoisted copy shadows
        // the included one for this mapping's synthesis).
        List<LegacyMappingDefinition> closure = new ArrayList<>();
        closure.add(md);
        closure.addAll(MappingClosures.of(model).closure(md.qualifiedName()).mappings());
        List<AssociationMapping.Relational> rels = new ArrayList<>();
        for (LegacyMappingDefinition m : closure) {
            for (AssociationMapping am : m.associationMappings()) {
                if (am instanceof AssociationMapping.Relational r) {
                    rels.add(r);
                }
            }
        }
        if (rels.isEmpty()) return md;
        // className -> unqualified injections; className -> setId -> per-set
        // injections (pair entries bind to their SOURCE set only)
        Map<String, List<PropertyMapping>> byClass = new LinkedHashMap<>();
        Map<String, Map<String, List<PropertyMapping>>> bySet = new LinkedHashMap<>();
        // the lines of one property from one set go together, whichever mapping of the closure writes them
        Set<String> routedGroups = new HashSet<>();
        for (AssociationMapping.Relational rel : rels) {
            AssociationDefinition ad = associationOf(rel, model);
            for (AssociationPropertyMapping apm : rel.propertyMappings()) {
                if (apm.body() instanceof PropertyMapping.Join && ownedBySource(view, ad, apm, model)) {
                    routedGroups.add(sourceId(view, ad, apm) + "\u0000" + apm.propertyName());
                }
            }
        }
        for (AssociationMapping.Relational rel : rels) {
            AssociationDefinition ad = associationOf(rel, model);
            for (AssociationPropertyMapping apm : rel.propertyMappings()) {
                if (!(apm.body() instanceof PropertyMapping.Join join)) continue;
                String source = sourceId(view, ad, apm);
                boolean routed = routedGroups.contains(source + "\u0000" + apm.propertyName());
                if (join.joins().size() < 2 && !routed) {
                    continue;   // single-hop -> predicate path
                }
                String owner = associationOwnerClass(ad, apm.propertyName());
                if (owner == null) continue;
                // a per-pair entry on a UNION-mapped owner lands on its
                // SOURCE SET's own record too (legacy routes as composition,
                // §11 A2): the member's function carries the navigation and
                // the stack composes it from the arms
                String tgtSet = targetId(apm);
                PropertyMapping.Join stamped = routed && tgtSet != null
                        && join.targetSetId() == null
                        ? new PropertyMapping.Join(join.propertyName(),
                                join.database(), join.joins(), tgtSet)
                        : join;
                String set = routed ? source : apm.sourceSetId();
                if (set != null) {
                    bySet.computeIfAbsent(owner, k -> new LinkedHashMap<>())
                            .computeIfAbsent(set,
                                    k -> new ArrayList<>()).add(stamped);
                } else {
                    byClass.computeIfAbsent(owner, k -> new ArrayList<>())
                            .add(stamped);
                }
            }
        }
        if (byClass.isEmpty() && bySet.isEmpty()) return md;
        List<ClassMapping> rewritten = new ArrayList<>(md.classMappings().size());
        Set<String> ownClasses = new HashSet<>();
        Set<String> ownSetIds = new HashSet<>();
        for (ClassMapping cm : md.classMappings()) {
            if (cm instanceof ClassMapping.Relational) {
                ownClasses.add(cm.className());
            }
            ownSetIds.add(ResolvedMapping.idOf(cm));
            ClassMapping.Relational injectedCm = withInjectedPMs(cm, byClass, bySet,
                    lineageOf(cm, view));
            rewritten.add(injectedCm != null ? injectedCm : cm);
        }
        // HOIST: an owner set that lives only in an INCLUDED definition is
        // copied up with its injections. Of a class this definition maps
        // through sets of its own, only a set with lines of its own is.
        Set<String> hoisted = new HashSet<>();
        Set<String> hoistedClasses = new HashSet<>();
        for (LegacyMappingDefinition m : closure) {
            if (m == md) continue;
            for (ClassMapping cm : m.classMappings()) {
                String id = ResolvedMapping.idOf(cm);
                if (ownSetIds.contains(id) || !hoisted.add(id)
                        || ownClasses.contains(cm.className())
                                && bySet.values().stream().noneMatch(sets -> sets.containsKey(id))) {
                    continue;
                }
                ClassMapping.Relational injectedCm = withInjectedPMs(MappingPrePass.withInherited(cm, view, model),
                        ownClasses.contains(cm.className()) ? Map.of() : byClass, bySet, lineageOf(cm, view));
                if (injectedCm != null) {
                    rewritten.add(injectedCm);
                    hoistedClasses.add(cm.className());
                }
            }
        }
        return md.withClassMappings(keepingRoots(rewritten, hoistedClasses, view, model));
    }

    private static AssociationDefinition associationOf(AssociationMapping.Relational rel, ModelBuilder model) {
        return model.findAssociation(rel.associationName())
                .orElseThrow(() -> MissProbe.neverFired("AssociationSynthesis#1"));
    }

    /** Whether {@code line} is a property mapping of its source set's own, as every line is in both upstreams. The
     *  others are read through one predicate over the two classes' roots, which needs a table at each end: a union
     *  or an inheritance has none, nor has a class with no set of its own. */
    private static boolean ownedBySource(ResolvedMapping view, AssociationDefinition ad,
            AssociationPropertyMapping line, ModelBuilder model) {
        String owner = associationOwnerClass(ad, line.propertyName());
        String target = associationTargetClass(ad, line.propertyName());
        if (target == null) {
            return false;
        }
        if (!betweenRoots(view, ad, line)) {
            return sourceId(view, ad, line) != null;
        }
        return line.sourceSetId() != null && (owner == null || isOperation(view, owner) || isOperation(view, target)
                || anchorTableOf(view, owner, model) == null || anchorTableOf(view, target, model) == null);
    }

    private static boolean isOperation(ResolvedMapping view, String classFqn) {
        return view.unionOf(classFqn) != null || view.inheritanceOf(classFqn) != null;
    }

    /** Whether {@code line} goes between the roots of the association's two classes, as far as the mapping has its
     *  sets: an id of no set (an embedded one's) is its class's. A subclass's root is not the class's. */
    private static boolean betweenRoots(ResolvedMapping view, AssociationDefinition ad,
            AssociationPropertyMapping line) {
        String owner = associationOwnerClass(ad, line.propertyName());
        String target = associationTargetClass(ad, line.propertyName());
        ClassMapping source = owner == null ? null : view.set(com.legend.model.SetId.of(line.sourceSetId(), owner));
        ClassMapping goal = target == null ? null : view.set(com.legend.model.SetId.of(targetId(line), target));
        ClassMapping root = view.roots().get(owner);
        return (source == null || root != null && ResolvedMapping.idOf(root).equals(ResolvedMapping.idOf(source)))
                && (goal == null || goal.className().equals(target) && view.isRootOrSole(goal));
    }

    /** The columns of {@code mainTable} that the joins of the association lines written from {@code set} start from.
     *  A line of an association's mapping is its source set's line, so a {@code ~distinct} set is distinct by them. */
    static Set<String> keysFrom(ClassMapping.Relational set, String mainTable, ResolvedMapping view,
            ModelBuilder model) {
        Set<String> keys = new java.util.LinkedHashSet<>();
        String id = ResolvedMapping.idOf(set);
        for (LegacyMappingDefinition mapping : view.closure()) {
            for (AssociationMapping am : mapping.associationMappings()) {
                if (!(am instanceof AssociationMapping.Relational rel)) {
                    continue;
                }
                AssociationDefinition ad = associationOf(rel, model);
                for (AssociationPropertyMapping line : rel.propertyMappings()) {
                    if (line.body() instanceof PropertyMapping.Join join && !join.joins().isEmpty()
                            && id.equals(sourceId(view, ad, line))) {
                        JoinChainElement hop = join.joins().get(0);
                        model.findJoin(hop.databaseName() != null ? hop.databaseName() : join.database(),
                                hop.joinName()).ifPresent(jd ->
                                        JoinChainEmission.collectColumnsOf(mainTable, jd.operation(), keys));
                    }
                }
            }
        }
        return keys;
    }

    /** The id of the set {@code line} is written from: the one it names, else its class's of the default id (both
     *  upstreams' rule), else, where the mapping has none, its class's root. Null for a class with none. */
    static @com.legend.base.Nullable String sourceId(ResolvedMapping view, AssociationDefinition ad,
            AssociationPropertyMapping line) {
        String owner = associationOwnerClass(ad, line.propertyName());
        if (line.sourceSetId() != null || owner == null) {
            return line.sourceSetId();
        }
        return setOf(view, owner);
    }

    /** The id of the set of {@code classFqn} a line means that names none; null for a class with none. */
    static @com.legend.base.Nullable String setOf(ResolvedMapping view, String classFqn) {
        ClassMapping named = view.set(com.legend.model.SetId.defaultFor(classFqn));
        ClassMapping set = named != null ? named : view.roots().get(classFqn);
        return set == null ? null : ResolvedMapping.idOf(set);
    }

    private static @com.legend.base.Nullable String targetId(AssociationPropertyMapping line) {
        return line.body() instanceof PropertyMapping.Join join && join.targetSetId() != null
                ? join.targetSetId() : line.targetSetId();
    }

    /** {@code sets}, each of {@code classes} with the root {@code view} gives it, starred: a class's root is its
     *  starred set or its only one, and a copy is one more, or the only one this mapping has. */
    private static List<ClassMapping> keepingRoots(List<ClassMapping> sets, Set<String> classes,
            ResolvedMapping view, ModelBuilder model) {
        List<ClassMapping> out = new ArrayList<>(sets.size());
        Set<String> rootElsewhere = new java.util.LinkedHashSet<>();
        for (ClassMapping cm : sets) {
            rootElsewhere.add(cm.className());
        }
        rootElsewhere.retainAll(classes);
        for (ClassMapping cm : sets) {
            if (!classes.contains(cm.className())) {
                out.add(cm);
                continue;
            }
            ClassMapping root = view.roots().get(cm.className());
            boolean isRoot = root != null && ResolvedMapping.idOf(root).equals(ResolvedMapping.idOf(cm));
            if (isRoot) {
                rootElsewhere.remove(cm.className());
            }
            out.add(cm.root() == isRoot ? cm : withRoot(cm, isRoot));
        }
        for (String cls : rootElsewhere) {
            ClassMapping root = view.roots().get(cls);
            if (root != null) {
                ClassMapping whole = MappingPrePass.withInherited(root, view, model);
                out.add(whole.root() ? whole : withRoot(whole, true));
            }
        }
        return out;
    }

    /** A set's EXTENDS lineage: its own id, then each ancestor's (a set
     * inherits the pair entries its ancestors own — engine
     * allSuperSetImplementationIds). */
    private static List<String> lineageOf(ClassMapping cm, ResolvedMapping view) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String cur = ResolvedMapping.idOf(cm);
        while (cur != null && seen.add(cur)) {
            out.add(cur);
            ClassMapping up = view.set(cur);
            cur = up instanceof ClassMapping.Relational ur ? ur.extendsSetId() : null;
        }
        return out;
    }

    private static ClassMapping withRoot(ClassMapping set, boolean root) {
        return switch (set) {
            case ClassMapping.Relational r -> new ClassMapping.Relational(r.className(), r.setId(), r.extendsSetId(),
                    root, r.mainTable(), r.filter(), r.distinct(), r.groupBy(), r.primaryKey(), r.propertyMappings(),
                    r.propertyTargetSets(), r.aggregation());
            case ClassMapping.Pure p -> new ClassMapping.Pure(p.className(), p.setId(), p.extendsSetId(), root,
                    p.sourceClass(), p.filter(), p.propertyBindings(), p.aggregateViews());
            case ClassMapping.Union u -> new ClassMapping.Union(u.className(), u.setId(), u.extendsSetId(), root,
                    u.memberSetIds(), u.merge());
            case ClassMapping.Inheritance i -> new ClassMapping.Inheritance(i.className(), i.setId(),
                    i.extendsSetId(), root);
            case ClassMapping.RelationFunction f -> new ClassMapping.RelationFunction(f.className(), f.setId(),
                    f.extendsSetId(), root, f.funcRef(), f.inlineSource(), f.columns(), f.primaryKey());
        };
    }

    /** The class mapping with this class's/set's pending injections
     * appended; null when none apply. */
    private static ClassMapping.@com.legend.base.Nullable Relational withInjectedPMs(ClassMapping cm,
            Map<String, List<PropertyMapping>> byClass,
            Map<String, Map<String, List<PropertyMapping>>> bySet, List<String> lineage) {
        if (!(cm instanceof ClassMapping.Relational rcm)) return null;
        List<PropertyMapping> add = new ArrayList<>();
        List<PropertyMapping> forClass = byClass.get(rcm.className());
        if (forClass != null) add.addAll(forClass);
        // per-SET injections match by SET ID under any owner key: the
        // association end's owner may be a SUPERCLASS of the set's class
        // (ownedVehicles on VehicleOwner, set per1 maps Person — the
        // sourceSetId pins the exact set; set ids are unique in scope).
        // An ANCESTOR set's entries are inherited (extends lineage), a
        // property the set already maps (or a nearer ancestor's entry)
        // shadowing them.
        Set<String> have = new HashSet<>();
        for (PropertyMapping pm : rcm.propertyMappings()) {
            have.add(pm.propertyName());
        }
        for (String id : lineage) {
            boolean own = id.equals(ResolvedMapping.idOf(rcm));
            for (Map<String, List<PropertyMapping>> sets : bySet.values()) {
                List<PropertyMapping> forSet = sets.get(id);
                if (forSet == null) continue;
                for (PropertyMapping pm : forSet) {
                    if (own || have.add(pm.propertyName())) {
                        add.add(pm);
                    }
                }
            }
            if (own) {
                for (PropertyMapping pm : add) {
                    have.add(pm.propertyName());
                }
            }
        }
        // EMBEDDED-set sources: an entry keyed <thisSetId>_<embProp> (or
        // the default <classFqnUnderscored>_<embProp>) belongs INSIDE this
        // set's embedded block — location[f1_address, loc] appends to
        // Firm[f1]'s address block, whose join chain then hoists through
        // the ordinary embedded sub-PM machinery.
        List<PropertyMapping> pms = new ArrayList<>(rcm.propertyMappings());
        boolean nested = false;
        String sid = ResolvedMapping.idOf(rcm);
        String classId = com.legend.model.SetId.defaultFor(rcm.className());
        for (Map<String, List<PropertyMapping>> anySets : bySet.values()) {
            for (var en : anySets.entrySet()) {
                String key = en.getKey();
                String prop = key.startsWith(sid + "_")
                        ? key.substring(sid.length() + 1)
                        : key.startsWith(classId + "_")
                                ? key.substring(classId.length() + 1) : null;
                if (prop == null) {
                    continue;
                }
                for (int i = 0; i < pms.size(); i++) {
                    if (pms.get(i) instanceof PropertyMapping.Embedded emb
                            && emb.propertyName().equals(prop)) {
                        List<PropertyMapping> sub =
                                new ArrayList<>(emb.propertyMappings());
                        sub.addAll(en.getValue());
                        pms.set(i, new PropertyMapping.Embedded(
                                emb.propertyName(), sub));
                        nested = true;
                    }
                }
            }
        }
        if (add.isEmpty() && !nested) return null;
        pms.addAll(add);
        return new ClassMapping.Relational(
                rcm.className(), rcm.setId(), rcm.extendsSetId(), rcm.root(),
                rcm.mainTable(), rcm.filter(), rcm.distinct(), rcm.groupBy(),
                rcm.primaryKey(), pms, rcm.propertyTargetSets(), rcm.aggregation());
    }


    /** Record WHY no predicate binding was emitted for {@code am}, under the
     * association's own poison key, so the query-side "association not
     * mapped" wall can say it (audit 2026-09-15 P3-3: these paths withheld
     * the binding with no reason and the user got a reasonless wall). Not an
     * error: the reason surfaces only if someone navigates. */
    private static void recordWithheld(ResolvedMapping md, AssociationMapping am,
            ModelBuilder model, MappingLedger ledger, String reason) {
        ledger.poison(new com.legend.model.PoisonKey.ForAssociation(
                resolveAssociation(model, md, am)
                        .map(a -> a.qualifiedName())
                        .orElse(am.associationName())),
                "no predicate binding was emitted: " + reason
                        + "; mapping=" + md.qualifiedName());
    }

    /** The property's OWN end class (the navigation target), mirror of
     * {@link #associationOwnerClass}. */
    static @com.legend.base.Nullable String associationTargetClass(AssociationDefinition ad, String propName) {
        if (ad.property1().propertyName().equals(propName)) {
            return MappingNormalizer.nameRefOrNull(ad.property1().targetClass());
        }
        if (ad.property2().propertyName().equals(propName)) {
            return MappingNormalizer.nameRefOrNull(ad.property2().targetClass());
        }
        return null;
    }

    /**
     * The class that <em>owns</em> association property {@code propName}: in
     * {@code Association(p1: B, p2: A)}, property {@code p1} is declared on the
     * class {@code p2} points at (and vice versa). Returns {@code null} if
     * {@code propName} is neither end, or the opposite end is non-NameRef.
     */
    static @com.legend.base.Nullable String associationOwnerClass(AssociationDefinition ad, String propName) {
        if (ad.property1().propertyName().equals(propName)) {
            return MappingNormalizer.nameRefOrNull(ad.property2().targetClass());
        }
        if (ad.property2().propertyName().equals(propName)) {
            return MappingNormalizer.nameRefOrNull(ad.property1().targetClass());
        }
        return null;
    }

    /** The mapped association, resolved through the MAPPING's import
     * scope when the header spells a SIMPLE name (the engine grammar:
     * {@code Driver : Relational { AssociationMapping (...) }} inside a
     * file importing the model package). */
    static java.util.Optional<AssociationDefinition> resolveAssociation(
            ModelBuilder model, ResolvedMapping md,
            AssociationMapping am) {
        String name = am.associationName();
        var direct = model.findAssociation(name);
        if (direct.isPresent() || name.contains("::")) {
            return direct;
        }
        for (String pkg : model.importsOf(md.qualifiedName()).wildcards()) {
            var hit = model.findAssociation(pkg + "::" + name);
            if (hit.isPresent()) {
                return hit;
            }
        }
        // same-package fallback (an unimported sibling)
        int cut = md.qualifiedName().lastIndexOf("::");
        return cut < 0 ? java.util.Optional.empty()
                : model.findAssociation(
                        md.qualifiedName().substring(0, cut) + "::" + name);
    }

    /** The line {@code rel}'s predicate is made of: the first between its classes' roots, the join of one direction
     *  read both ways. Null where every line is its source set's own. */
    static @com.legend.base.Nullable AssociationPropertyMapping predicateLine(ResolvedMapping md,
            AssociationDefinition ad, AssociationMapping.Relational rel) {
        for (AssociationPropertyMapping line : rel.propertyMappings()) {
            if (betweenRoots(md, ad, line)) {
                return line;
            }
        }
        return null;
    }

    /** The sets the predicate of {@code am} pairs, by the ids its lines go between. None for a model join, which pairs
     *  every set of the two classes. */
    static List<MappingDefinition.AssociationBinding.Ends> ends(ResolvedMapping md, AssociationDefinition ad,
            AssociationMapping am) {
        if (am instanceof AssociationMapping.Cross xs) {
            return XStorePureEnds.between(md, ad, xs);
        }
        AssociationPropertyMapping line = am instanceof AssociationMapping.Relational rel
                ? predicateLine(md, ad, rel) : null;
        if (line == null) {
            return List.of();
        }
        boolean toFirst = ad.property1().propertyName().equals(line.propertyName());
        return List.of(new MappingDefinition.AssociationBinding.Ends(
                com.legend.model.SetId.of(toFirst ? targetId(line) : line.sourceSetId(),
                        ad.property1().targetClassFqn()),
                com.legend.model.SetId.of(toFirst ? line.sourceSetId() : targetId(line),
                        ad.property2().targetClassFqn())));
    }

    static @com.legend.base.Nullable FunctionDefinition synthesizeAssociationMapping(ResolvedMapping md,
                                                                  AssociationMapping am,
                                                                  ModelBuilder model,
                                                                  MappingLedger ledger) {
        AssociationDefinition ad0 = resolveAssociation(model, md, am)
                .orElseGet(MissProbe::miss);
        if (am instanceof AssociationMapping.ModelJoin mj && ad0 != null) {
            return MappingNormalizer.synthesizeModelJoinMapping(md, mj, model,
                    ad0.property1().targetClassFqn(),
                    ad0.property2().targetClassFqn());
        }
        if (am instanceof AssociationMapping.Cross xs && ad0 != null) {
            return MappingNormalizer.synthesizeXStoreMapping(md, xs, model,
                    ad0.property1().targetClassFqn(),
                    ad0.property2().targetClassFqn());
        }
        if (!(am instanceof AssociationMapping.Relational rel)) {
            throw new NotImplementedException(
                    "Association mapping kind " + am.getClass().getSimpleName()
                  + " not supported; mapping=" + md.qualifiedName());
        }
        // the record refuses an unknown association (every kind, before this dispatch) and a mapping with no
        // property mappings first (MappingReferences)
        AssociationDefinition ad = resolveAssociation(model, md, am)
                .orElseThrow(() -> MappingReferences.missedByRecord(
                        MappingReferences.associationUnknown(am.associationName(), md.qualifiedName())));
        String classA = ad.property1().targetClassFqn();
        String classB = ad.property2().targetClassFqn();

        if (rel.propertyMappings().isEmpty()) {
            throw MappingReferences.missedByRecord(
                    MappingReferences.associationNoPropertyMappings(am.associationName(), md.qualifiedName()));
        }
        AssociationPropertyMapping firstAm = predicateLine(md, ad, rel);
        if (firstAm == null) {
            Set<String> written = new java.util.LinkedHashSet<>();
            for (AssociationPropertyMapping line : rel.propertyMappings()) {
                written.add("'" + line.propertyName() + "' from '" + sourceId(md, ad, line) + "'");
            }
            recordWithheld(md, am, model, ledger, "each of its lines is read from the set it is written for, "
                    + String.join(", ", written));
            return null;
        }
        if (!(firstAm.body() instanceof PropertyMapping.Join firstJoin)) {
            throw new NotImplementedException(
                    "AssociationMapping property body kind "
                  + firstAm.body().getClass().getSimpleName()
                  + " not supported (only Join bodies are bridged); mapping="
                  + md.qualifiedName()
                  + ". See docs/MAPPING_LEGACY_TO_FUNCTION.md §5.6.");
        }
        // Multi-hop association: realized as per-end navigation injected into
        // the class realizing functions (Option A; see
        // docs/MAPPING_LEGACY_TO_FUNCTION.md §5.6.1b). A (A,B)->Boolean predicate
        // cannot bind the intermediate row, so no standalone predicate is
        // emitted — return null and let injectMultiHopAssociationPMs handle it.
        if (firstJoin.joins().size() >= 2) {
            return null;
        }
        // First-PM-wins is RETAINED (audit 23 probed-and-reverted): a
        // direction-agreement wall broke testSimpleQueryToAssociationMapping
        // + testProjectThroughAssoWithAssociationMapping — classic
        // association mappings legitimately spell the two directions with
        // DIFFERENT (inverse-equivalent) joins, and the first join's
        // predicate is row-correct for both (engine joins are
        // direction-neutral). Residual: two directions with genuinely
        // NON-equivalent joins would still take the first silently.
        // An end class with NO ~mainTable mapping (its properties live only
        // as Join PMs on the other end) cannot anchor a standalone
        // (A,B)->Boolean predicate — no binding is emitted, and NAVIGATING
        // the association stays loud at resolve time ("association not
        // mapped in mapping"). Declaring it is not an error.
        // ENGINE RULE: an end written with a set id (prop[sourceId, targetId])
        // anchors on THAT set (RelationalValidator.validateAssociationId); an
        // end without one keeps the class rule below
        EndAnchors anchors = endAnchors(md, lineAnchors(md, ad, firstAm, firstJoin, model), firstJoin, model);
        if (anchors == null) {
            // WITHHELD, with the reason recorded: navigating this association
            // is loud at resolve time, and before audit 2026-09-15 P3-3 the
            // wall had NO reason to read — the binding simply was not there
            recordWithheld(md, am, model, ledger, "end class '"
                    + (anchorTableOf(md, classA, model) == null ? classA : classB)
                    + "' has no table to anchor a (source, target) predicate on"
                    + " (its properties live only as Join property mappings on the"
                    + " other end, or neither end's set is visible from this"
                    + " mapping); declaring the association is not an error, but"
                    + " navigating it has no step");
            return null;
        }
        // an OPERATION-mapped end (union / inheritance) has no one table
        // to anchor on: its pairs inject onto the member sets (above), and
        // a class-level predicate anchored on one member's table would join
        // that member alone — no predicate; a navigation without a step is
        // loud at demand
        if (md.unionOf(classA) != null || md.inheritanceOf(classA) != null
                || md.unionOf(classB) != null || md.inheritanceOf(classB) != null) {
            recordWithheld(md, am, model, ledger, "an end class is OPERATION-mapped"
                    + " (union or inheritance), so there is no single table to anchor a"
                    + " (source, target) predicate on — the pair entries inject onto the"
                    + " member sets instead; a navigation that finds no step here is loud");
            return null;
        }

        SetNode.Row srcRow = new SetNode.Row("srcRow");
        SetNode.Row tgtRow = new SetNode.Row("tgtRow");
        // A SELF-JOIN between two DIFFERENT classes over ONE table (the
        // store's single-table hierarchy: TableAlias -> Table, both rows of
        // relational_elements): the join's table-named side is the first
        // line's SOURCE set and {target} its target set — when that source
        // set maps classB, {target} is classA's row. Same-class
        // self-associations keep the pinned convention (property1's
        // destination on tgtRow; the resolver reverses by property name).
        boolean targetIsA = false;
        if (!classA.equals(classB) && firstAm.sourceSetId() != null) {
            ClassMapping srcSet = md.set(firstAm.sourceSetId());
            targetIsA = srcSet != null && srcSet.className().equals(classB);
        }
        SetNode predicateBody = buildAssocPredicateBody(firstJoin, classA,
                classB, srcRow, tgtRow, am.associationName(), md, model, targetIsA,
                anchors.a().table(), anchors.b().table());
        // predicateBody's tgtRow reads the JOIN's landing table; the call
        // declares tgtRow's row type as classB's ~mainTable. Those must be
        // the SAME table or the lambda would silently mistype (checked
        // inside buildAssocPredicateBody, which knows the landing table).

        SetNode.Row a = new SetNode.Row("a");
        SetNode.Row b = new SetNode.Row("b");
        // The adapter lambda speaks ROW scope; its row types are knowable
        // right here (the two ends' ~mainTable), so say them: the src/tgt
        // Relation args bind the signature's S,T and the lambda's columns
        // type through the ordinary kernel — no Any punt, no bespoke
        // checker. The resolver reads the tables from the CALL instead of
        // re-deriving them from the classes' mappings.
        SetNode body = SetNodes.exact(Pure.Lite.LEGACY_ASSOC_PREDICATE, List.of(
                a, b,
                ViewRelation.sourceRefFor(anchors.a(), model, md),
                ViewRelation.sourceRefFor(anchors.b(), model, md),
                new SetNode.Lambda(List.of(srcRow, tgtRow),
                                         List.of(predicateBody))));

        FunctionDefinition.ParameterDefinition pA = new FunctionDefinition.ParameterDefinition(
                "a", new TypeExpression.NameRef(classA), Multiplicity.Concrete.PURE_ONE);
        FunctionDefinition.ParameterDefinition pB = new FunctionDefinition.ParameterDefinition(
                "b", new TypeExpression.NameRef(classB), Multiplicity.Concrete.PURE_ONE);
        return new FunctionDefinition(
                SynthFqn.mappingAssoc(md.qualifiedName(), am.associationName()),
                List.of(), List.of(), List.of(pA, pB),
                new TypeExpression.NameRef("meta::pure::metamodel::type::Boolean"),
                Multiplicity.Concrete.PURE_ONE,
                new com.legend.model.NodeBody(body),
                List.of(), List.of())
                .withSynthesizedFrom(new FunctionDefinition.Synthesized(
                        SynthHat.ASSOC, md.qualifiedName(), am.associationName(),
                        firstAm.propertyName()).ofRelationalLanguage());
    }

    /**
     * Build the predicate body for an AssociationMapping. Single-hop
     * joins translate to the join condition directly over (srcRow,
     * tgtRow). Multi-hop joins chain conditions through intermediate
     * row bindings: each hop's predicate is conjoined with the next
     * via {@code and(...)}, with intermediate rows resolved by named
     * binding through the chain alias scope.
     */
    static SetNode buildAssocPredicateBody(PropertyMapping.Join join,
                                                             String classA, String classB,
                                                             SetNode.Row srcRow, SetNode.Row tgtRow,
                                                             String associationName,
                                                             ResolvedMapping md,
                                                             ModelBuilder model) {
        return buildAssocPredicateBody(join, classA, classB, srcRow, tgtRow,
                associationName, md, model, false,
                anchorNameOf(md, classA, model), anchorNameOf(md, classB, model));
    }

    /** The two ends' predicate anchor tables: each end's own set's table
     * when this mapping's closure sees it; otherwise — an end class mapped
     * OUTSIDE the closure (the stress corpus' reporting::BookHasRollup:
     * the association is mapped in the rollup mapping, positions::Book in
     * the positions mapping, and only the queried mapping includes both;
     * the engine resolves an association's ends under the QUERIED
     * mapping) — the table the single-hop join names for that end, which
     * is the same table any including mapping's set would bind. Null
     * when neither end is visible (there is nothing to orient the join
     * by) or the join does not name exactly one other table. */
    /** The two ends' anchor tables, {@code a} for classA and {@code b} for classB. */
    record EndAnchors(LegacyMappingDefinition.TableReference a,
            LegacyMappingDefinition.TableReference b) {
    }

    /** The two ends' OWN anchors for an association mapping's line, {@code a} for classA and {@code b} for
     *  classB, either null when that end has no table this mapping sees. */
    record OwnAnchors(LegacyMappingDefinition.@com.legend.base.Nullable TableReference a,
            LegacyMappingDefinition.@com.legend.base.Nullable TableReference b) {
    }

    /** {@code line}'s own anchors (the engine's rule, {@link #endAnchor}): ONE answer, read by the predicate's
     *  synthesis ({@link #endAnchors}) and by the record (MappingReferences, which looks the line's join up
     *  exactly where the synthesis does). */
    static OwnAnchors lineAnchors(ResolvedMapping md, AssociationDefinition ad, AssociationPropertyMapping line,
            PropertyMapping.Join join, ModelBuilder model) {
        String srcId = line.sourceSetId();
        String tgtId = join.targetSetId() != null ? join.targetSetId() : line.targetSetId();
        boolean onProperty1 = ad.property1().propertyName().equals(line.propertyName());
        return new OwnAnchors(
                endAnchor(md, ad.property1().targetClassFqn(), onProperty1 ? tgtId : srcId, model),
                endAnchor(md, ad.property2().targetClassFqn(), onProperty1 ? srcId : tgtId, model));
    }

    private static @com.legend.base.Nullable EndAnchors endAnchors(
            ResolvedMapping md, OwnAnchors own, PropertyMapping.Join join, ModelBuilder model) {
        LegacyMappingDefinition.TableReference a = own.a();
        LegacyMappingDefinition.TableReference b = own.b();
        if (a != null && b != null) {
            return new EndAnchors(a, b);
        }
        if ((a == null && b == null) || join.joins().size() != 1) {
            return null;
        }
        JoinChainElement hop = join.joins().get(0);
        String db = hop.databaseName() != null ? hop.databaseName() : join.database();
        // the record refuses an unknown join first (MappingReferences)
        DatabaseDefinition.JoinDefinition jd = model.findJoin(db, hop.joinName())
                .orElseThrow(() -> MappingReferences.missedByRecord(
                        MappingReferences.associationAnchorJoinNotFound(hop.joinName(), db, md.qualifiedName())));
        LegacyMappingDefinition.TableReference known =
                java.util.Objects.requireNonNull(a != null ? a : b);
        String other;
        if (MappingNormalizer.containsTargetColumnRef(jd.operation())) {
            other = known.table();   // a self-join: {target} is the same table
        } else {
            Set<String> tables = new java.util.LinkedHashSet<>();
            RelOpTranslator.collectTablesIn(jd.operation(), tables);
            tables.remove(known.table());
            if (tables.size() != 1) {
                return null;
            }
            other = tables.iterator().next();
        }
        LegacyMappingDefinition.TableReference derived =
                new LegacyMappingDefinition.TableReference(db, other);
        return a != null ? new EndAnchors(a, derived)
                : new EndAnchors(derived, java.util.Objects.requireNonNull(b));
    }

    /** {@code targetIsA}: on a self-join, {@code {target}} is classA's row
     * (the table-named side classB's) — see synthesizeAssociationMapping. */
    static SetNode buildAssocPredicateBody(PropertyMapping.Join join,
                                                             String classA, String classB,
                                                             SetNode.Row srcRow, SetNode.Row tgtRow,
                                                             String associationName,
                                                             ResolvedMapping md,
                                                             ModelBuilder model,
                                                             boolean targetIsA,
                                                             String sourceTable,
                                                             String classBTable) {
        // the record refuses an empty chain and an unknown join first (MappingReferences)
        if (join.joins().isEmpty()) {
            throw MappingReferences.missedByRecord(
                    MappingReferences.associationEmptyJoinChain(associationName, md.qualifiedName()));
        }
        if (join.joins().size() == 1) {
            JoinChainElement hop = join.joins().get(0);
            String hopDb = hop.databaseName() != null ? hop.databaseName() : join.database();
            DatabaseDefinition.JoinDefinition jd = model.findJoin(hopDb, hop.joinName())
                    .orElseThrow(() -> MappingReferences.missedByRecord(MappingReferences.associationJoinNotFound(
                            hop.joinName(), hopDb, associationName, md.qualifiedName())));
            // The synthesized legacyAssocPredicate call declares tgtRow's row
            // type as classB's ~mainTable; the join must actually land there,
            // or the lambda's column reads would silently mistype.
            RelationalOperation cond2 = MappingNormalizer.resolveViewRefsInJoin(
                    jd.operation(), hopDb, sourceTable, model, md,
                    model.findView(hopDb, sourceTable).isPresent() ? sourceTable : null,
                    null,
                    model.findView(hopDb, classBTable).isPresent() ? classBTable : null,
                    /*anySide*/ true);
            String targetTable = MappingNormalizer.determineTargetTable(cond2, sourceTable,
                    hop.joinName(), associationName, 1, md.qualifiedName());
            if (!targetTable.equals(classBTable)) {
                // a join landing on classB's OWN main source is fine even
                // when that source is a VIEW — the class-source override
                // already expands it, so tgtRow IS the view relation's row
                // (declared column names); any OTHER view target stays a
                // named wall
                MappingNormalizer.requireNonViewTarget(targetTable, hopDb,
                        hop.joinName(), model, md);
            }
            if (!targetTable.equals(classBTable)) {
                throw new NotImplementedException(
                        "AssociationMapping join '" + hop.joinName() + "' lands on table '"
                      + targetTable + "' but the target end class '" + classB
                      + "' is mapped to ~mainTable '" + classBTable + "'; an "
                      + "association joining through a non-mainTable row is not "
                      + "supported. Association='" + associationName + "', mapping="
                      + md.qualifiedName());
            }
            boolean swap = targetIsA && MappingNormalizer.containsTargetColumnRef(cond2);
            SetNode.Row tableSide = swap ? tgtRow : srcRow;
            SetNode.Row targetSide = swap ? srcRow : tgtRow;
            Map<String, SetNode> condScope = new LinkedHashMap<>();
            condScope.put(sourceTable, tableSide);
            if (!targetTable.equals(sourceTable)) condScope.put(targetTable, targetSide);
            // translate the SAME view-resolved tree the target was picked
            // from — raw refs name pre-resolution tables (T1.10)
            return RelOpTranslator.translate(cond2, condScope, targetSide, /*rowBind*/ null,
                    RelOpTranslator.PipelineView.outside(true, md.names()));
        }
        // Unreachable: multi-hop associations are intercepted in
        // synthesizeAssociationMapping (returns null) and realized as per-end
        // navigation injected into the class realizing functions (Option A;
        // see docs/MAPPING_LEGACY_TO_FUNCTION.md §5.6.1b). A (A,B)->Boolean
        // predicate cannot bind the intermediate row(s). This guard fires only
        // if that interception is bypassed — a compiler invariant violation:
        // a bug, never a model error (the normalizer on demand, 2026-12-16)
        throw new IllegalStateException(
                "Multi-hop AssociationMapping for '" + associationName + "' ("
              + join.joins().size() + " join hops) reached the predicate "
              + "builder; it should have been handled by per-end injection. "
              + "Mapping=" + md.qualifiedName());
    }

    /** The predicate ANCHOR table for an association end: the class's own
     * root/sole set's ~mainTable, or — for a class mapped ONLY as an
     * EMBEDDED block — the OWNING set's main table (engine: an embedded
     * set implementation shares its owner's table; Join Firm_Organizations
     * anchors on PERSON_FIRM_DENORM). Null when neither resolves. */
    static LegacyMappingDefinition.@com.legend.base.Nullable TableReference
            anchorTableOf(ResolvedMapping md, String classFqn,
            ModelBuilder model) {
        LegacyMappingDefinition.TableReference own = MappingNormalizer.mainTableOrNull(md, classFqn);
        if (own != null) {
            return own;
        }
        List<LegacyMappingDefinition> closure = new ArrayList<>();
        closure.addAll(md.closure());
        for (LegacyMappingDefinition m : closure) {
            for (ClassMapping cm : m.classMappings()) {
                if (!(cm instanceof ClassMapping.Relational rcm)) {
                    continue;
                }
                for (PropertyMapping pm : rcm.propertyMappings()) {
                    if (!(pm instanceof PropertyMapping.Embedded
                            || pm instanceof PropertyMapping
                                    .OtherwiseEmbedded)) {
                        continue;
                    }
                    ClassDefinition owner =
                            model.knowledge().mappedClass(m.qualifiedName(), rcm.className());
                    TypeExpression pt = owner == null ? null
                            : model.knowledge().propertyType(owner, pm.propertyName());
                    if (pt instanceof TypeExpression.NameRef nr
                            && nr.name().equals(classFqn)) {
                        LegacyMappingDefinition.TableReference mt =
                                rcm.mainTable() != null ? rcm.mainTable()
                                        : MappingNormalizer
                                                .inferMainTableQuiet(rcm);
                        if (mt != null) {
                            return mt;
                        }
                    }
                }
            }
        }
        return null;
    }

    /** One end's anchor: the set its id names when written and resolvable
     * (the engine's rule), else the class's ({@link #anchorTableOf}). An
     * unresolvable id is only a WARNING in the engine
     * (validateAssociationId's useWarning), so the class rule stands in. */
    private static LegacyMappingDefinition.@com.legend.base.Nullable TableReference endAnchor(
            ResolvedMapping md, String classFqn, @com.legend.base.Nullable String setId,
            ModelBuilder model) {
        if (setId != null) {
            LegacyMappingDefinition.TableReference byId = anchorOfSet(md, setId);
            if (byId != null) {
                return byId;
            }
        }
        return anchorTableOf(md, classFqn, model);
    }

    /** The table of the set {@code setId} names: a Relational set's
     * ~mainTable, or — an EMBEDDED set, id {@code <ownerId>_<property>} —
     * its owner's (engine findMainTableAlias: an embedded set shares its
     * owner's main table). Null when the id names no such set. */
    private static LegacyMappingDefinition.@com.legend.base.Nullable TableReference anchorOfSet(
            ResolvedMapping md, String setId) {
        if (md.set(setId) instanceof ClassMapping.Relational rcm) {
            return mainTableOfSet(rcm);
        }
        for (int cut = setId.lastIndexOf('_'); cut > 0; cut = setId.lastIndexOf('_', cut - 1)) {
            String prop = setId.substring(cut + 1);
            if (md.set(setId.substring(0, cut)) instanceof ClassMapping.Relational owner
                    && owner.propertyMappings().stream().anyMatch(pm ->
                            (pm instanceof PropertyMapping.Embedded
                                    || pm instanceof PropertyMapping.OtherwiseEmbedded)
                                    && pm.propertyName().equals(prop))) {
                return mainTableOfSet(owner);
            }
        }
        return null;
    }

    private static LegacyMappingDefinition.@com.legend.base.Nullable TableReference mainTableOfSet(
            ClassMapping.Relational rcm) {
        return rcm.mainTable() != null ? rcm.mainTable()
                : MappingNormalizer.inferMainTableQuiet(rcm);
    }

    /** {@link #anchorTableOf}'s table NAME — loud when unresolvable (the
     * synthesis gate already null-checked). */
    private static String anchorNameOf(ResolvedMapping md,
            String classFqn, ModelBuilder model) {
        return java.util.Objects.requireNonNull(
                anchorTableOf(md, classFqn, model),
                () -> "no predicate anchor for '" + classFqn + "' in "
                        + md.qualifiedName()).table();
    }
}
