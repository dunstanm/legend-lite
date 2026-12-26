// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.model.AssociationDefinition;
import com.legend.model.AssociationMapping;
import com.legend.model.AssociationPropertyMapping;
import com.legend.model.ClassMapping;
import com.legend.model.EnumerationMapping;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.MappingInclude;
import com.legend.model.PropertyMapping;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * THE INCLUDE-ORDER FACTS of every mapping of a graph (T4.1 step 4),
 * computed ONCE per mapping over the mappings as written and memoized on
 * the knowledge kernel ({@code model.knowledge().derived}): a pure
 * function of the index, asked from anywhere Phase E holds the index.
 *
 * <p>Each accessor keeps the rule of the include walker it replaced,
 * recursion shape included — the walkers differed from one another
 * (visible sets: a LATER include overrides an earlier one; operation sets
 * per class: the FIRST include found wins; roots: includes first, then
 * the mapping's own), and those differences are the current semantics.
 * The mapping's OWN part is supplied by the caller (the pre-passed
 * mapping synthesis consumes), the included part comes from here.
 */
final class MappingClosures {

    private final ModelBuilder model;
    private final Map<String, Closure> closures = new HashMap<>();

    /** An include naming a mapping the model has not: the model's error, in legend-engine's words
     *  ({@code PureModel.getMapping}). */
    private static com.legend.error.ModelException missingMapping(String path) {
        return new com.legend.error.ModelException(com.legend.error.LegendCompileException.Phase.MAPPING,
                com.legend.error.CompileKind.MISSING, java.util.List.of("mapping", path));
    }

    private MappingClosures(ModelBuilder model) {
        this.model = model;
    }

    static MappingClosures of(ModelBuilder model) {
        return model.knowledge().derived(MappingClosures.class, MappingClosures::new);
    }

    private Optional<LegacyMappingDefinition> written(String path) {
        return model.findLegacyMapping(path);
    }

    /** The included part of {@code mappingFqn}'s closure (its own part is
     * the caller's mapping). */
    Closure closure(String mappingFqn) {
        Closure c = closures.get(mappingFqn);
        if (c == null) {
            c = new Closure(mappingFqn);
            closures.put(mappingFqn, c);
        }
        return c;
    }

    /** The included part of one mapping's closure, each fact computed on
     * first ask by the walk it replaced. */
    final class Closure {
        private final String fqn;
        private @com.legend.base.Nullable List<LegacyMappingDefinition> mappings;
        private @com.legend.base.Nullable LinkedHashMap<String, ClassMapping> sets;
        private @com.legend.base.Nullable Map<String, ClassMapping.Union> unions;
        private @com.legend.base.Nullable Map<String, ClassMapping.Inheritance> inheritances;
        private @com.legend.base.Nullable LinkedHashMap<String, ClassMapping> roots;
        private @com.legend.base.Nullable List<EnumerationMapping> enums;
        private @com.legend.base.Nullable Map<String, List<ClassMapping.Relational>> relationalSets;
        private final Map<String, Map<String, List<PropertyMapping.Join>>> pairEntries = new HashMap<>();

        private Closure(String fqn) {
            this.fqn = fqn;
        }

        private List<MappingInclude> includes() {
            return written(fqn).map(LegacyMappingDefinition::includes).orElse(List.of());
        }

        /** The included mappings, depth-first in include order, each once
         * (the mapping itself excluded). */
        List<LegacyMappingDefinition> mappings() {
            List<LegacyMappingDefinition> known = mappings;
            if (known == null) {
                List<LegacyMappingDefinition> out = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                seen.add(fqn);
                for (MappingInclude inc : includes()) {
                    written(inc.mappingPath()).ifPresent(m -> walkMappings(m, out, seen));
                }
                known = List.copyOf(out);
                mappings = known;
            }
            return known;
        }

        private void walkMappings(LegacyMappingDefinition md,
                List<LegacyMappingDefinition> out, Set<String> seen) {
            if (!seen.add(md.qualifiedName())) {
                return;
            }
            out.add(md);
            for (MappingInclude inc : md.includes()) {
                written(inc.mappingPath()).ifPresent(m -> walkMappings(m, out, seen));
            }
        }

        /** {@code classFqn}'s Relational sets across {@link #mappings()}, in
         * that order then declaration order. */
        List<ClassMapping.Relational> relationalSets(@com.legend.base.Nullable String classFqn) {
            Map<String, List<ClassMapping.Relational>> out = relationalSets;
            if (out == null) {
                out = new HashMap<>();
                for (LegacyMappingDefinition m : mappings()) {
                    for (ClassMapping cm : m.classMappings()) {
                        if (cm instanceof ClassMapping.Relational rcm) {
                            out.computeIfAbsent(rcm.className(), k -> new ArrayList<>()).add(rcm);
                        }
                    }
                }
                relationalSets = out;
            }
            return out.getOrDefault(classFqn, List.of());
        }

        /** Set ids visible through the includes, transitively: a nearer
         * mapping's set overrides a deeper one, a LATER include overrides
         * an earlier one; an include's store substitutions apply to
         * everything pulled through it (grandparents included). */
        Map<String, ClassMapping> sets() {
            LinkedHashMap<String, ClassMapping> out = sets;
            if (out == null) {
                out = new LinkedHashMap<>();
                walkSets(includes(), out, new HashSet<>());
                sets = out;
            }
            return out;
        }

        private void walkSets(List<MappingInclude> incs, Map<String, ClassMapping> bySetId,
                Set<String> seen) {
            for (MappingInclude inc : incs) {
                if (!seen.add(inc.mappingPath())) {
                    continue;
                }
                LegacyMappingDefinition included = written(inc.mappingPath()).orElseThrow(
                        () -> missingMapping(inc.mappingPath()));
                Map<String, ClassMapping> local = new LinkedHashMap<>();
                walkSets(included.includes(), local, seen);
                for (ClassMapping cm : included.classMappings()) {
                    local.put(ResolvedMapping.idOf(cm), cm);
                }
                if (!inc.substitutions().isEmpty()) {
                    local.replaceAll((k, v) -> StoreSubstitutionRewrite.apply(v, inc.substitutions()));
                }
                bySetId.putAll(local);
            }
        }

        /** The Union operation set for {@code classFqn} through the
         * includes in the engine's order (an include's includes first, then
         * its own sets; the LATER include after the earlier), the LAST found
         * — {@code rootClassMappingByClass}'s {@code last()} (R1). */
        ClassMapping.@com.legend.base.Nullable Union union(@com.legend.base.Nullable String classFqn) {
            Map<String, ClassMapping.Union> out = unions;
            if (out == null) {
                out = new LinkedHashMap<>();
                Map<String, ClassMapping.Inheritance> outI = new LinkedHashMap<>();
                for (MappingInclude inc : includes()) {
                    Map<String, ClassMapping.Union> o = out;
                    written(inc.mappingPath()).ifPresent(m -> walkOps(m, o, outI));
                }
                unions = out;
                inheritances = outI;
            }
            return classFqn == null ? null : out.get(classFqn);
        }

        /** The included mappings' Inheritance operation sets, by class. */
        Map<String, ClassMapping.Inheritance> inheritances() {
            union("");   // builds both
            return java.util.Objects.requireNonNull(inheritances);
        }

        /** The Inheritance operation set for {@code classFqn}, the same
         * last-wins rule. */
        ClassMapping.@com.legend.base.Nullable Inheritance inheritance(String classFqn) {
            return inheritances().get(classFqn);
        }

        private void walkOps(LegacyMappingDefinition md, Map<String, ClassMapping.Union> out,
                Map<String, ClassMapping.Inheritance> outI) {
            for (MappingInclude inc : md.includes()) {
                written(inc.mappingPath()).ifPresent(m -> walkOps(m, out, outI));
            }
            for (ClassMapping cm : md.classMappings()) {
                if (cm instanceof ClassMapping.Union u) {
                    out.put(u.className(), u);
                } else if (cm instanceof ClassMapping.Inheritance ih) {
                    outI.put(ih.className(), ih);
                }
            }
        }

        /** The first class mapping id WRITTEN twice across this mapping's closure (an include's includes first,
         * then its own; then this mapping's own), or null: the engine's {@code collectAndValidateClassMappingIds},
         * which reads every class mapping a mapping writes ({@link LegacyMappingDefinition#writtenSets}), the ones
         * the model does not keep among them, so an id a relational set shares with a ServiceStore set is taken
         * twice. */
        @com.legend.base.Nullable String duplicateWrittenId() {
            return walkWrittenIds(fqn, new HashMap<>(), new HashSet<>());
        }

        private @com.legend.base.Nullable String walkWrittenIds(String mappingFqn, Map<String, String> owner,
                Set<String> seen) {
            if (!seen.add(mappingFqn)) {
                return null;
            }
            LegacyMappingDefinition md = written(mappingFqn).orElseThrow(() -> missingMapping(mappingFqn));
            for (MappingInclude inc : md.includes()) {
                String dup = walkWrittenIds(inc.mappingPath(), owner, seen);
                if (dup != null) {
                    return dup;
                }
            }
            Set<String> own = new HashSet<>();
            for (LegacyMappingDefinition.WrittenSet set : md.writtenSets()) {
                String prev = owner.putIfAbsent(set.id(), mappingFqn);
                if (prev != null && !prev.equals(mappingFqn) || !own.add(set.id())) {
                    return set.id();
                }
            }
            return null;
        }

        /** The first enumeration mapping id taken twice across this mapping's closure (an include's includes
         * first, then its own; then this mapping's own), or null: the engine's
         * {@code collectAndValidateEnumerationMappingIds}, as {@link #duplicateWrittenId} is its class mappings' twin. An
         * enumeration mapping written with no id has its enumeration's path, underscored
         * ({@link com.legend.model.SetId#of(String, String)}). */
        @com.legend.base.Nullable String duplicateEnumerationId() {
            return walkEnumerationIds(fqn, new HashMap<>(), new HashSet<>());
        }

        private @com.legend.base.Nullable String walkEnumerationIds(String mappingFqn, Map<String, String> owner,
                Set<String> seen) {
            if (!seen.add(mappingFqn)) {
                return null;
            }
            LegacyMappingDefinition md = written(mappingFqn).orElseThrow(() -> missingMapping(mappingFqn));
            for (MappingInclude inc : md.includes()) {
                String dup = walkEnumerationIds(inc.mappingPath(), owner, seen);
                if (dup != null) {
                    return dup;
                }
            }
            Set<String> own = new HashSet<>();
            for (EnumerationMapping em : md.enumerationMappings()) {
                String id = com.legend.model.SetId.of(em.mappingId(), em.enumName());
                String prev = owner.putIfAbsent(id, mappingFqn);
                if (prev != null && !prev.equals(mappingFqn) || !own.add(id)) {
                    return id;
                }
            }
            return null;
        }

        /** ROOT class mapping per class through the includes: deeper
         * includes first, a nearer mapping overrides; the root is the
         * {@code *} set or the class's sole set in that mapping. */
        Map<String, ClassMapping> roots() {
            LinkedHashMap<String, ClassMapping> out = roots;
            if (out == null) {
                out = new LinkedHashMap<>();
                Set<String> seen = new HashSet<>();
                for (MappingInclude inc : includes()) {
                    if (seen.add(inc.mappingPath())) {
                        LinkedHashMap<String, ClassMapping> o = out;
                        written(inc.mappingPath()).ifPresent(m -> walkRoots(m, o, seen));
                    }
                }
                roots = out;
            }
            return out;
        }

        private void walkRoots(LegacyMappingDefinition md, Map<String, ClassMapping> out,
                Set<String> seen) {
            for (MappingInclude inc : md.includes()) {
                if (seen.add(inc.mappingPath())) {
                    written(inc.mappingPath()).ifPresent(m -> walkRoots(m, out, seen));
                }
            }
            ownRoots(md, out);
        }

        /** The mapping's own root sets: the {@code *} set, or the class's
         * SOLE set (engine rootClassMappingByClass; corpus mappings often
         * omit {@code *} on singletons). */
        static void ownRoots(LegacyMappingDefinition md, Map<String, ClassMapping> out) {
            Map<String, Integer> setsPerClass = new LinkedHashMap<>();
            for (ClassMapping cm : md.classMappings()) {
                setsPerClass.merge(cm.className(), 1, Integer::sum);
            }
            for (ClassMapping cm : md.classMappings()) {
                if (cm.root() || java.util.Objects.requireNonNull(setsPerClass.get(cm.className())) == 1) {
                    out.put(cm.className(), cm);
                }
            }
        }

        /** Enumeration mappings through the includes, transitively; a bare
         * include path resolves in the mapping's own package first. */
        List<EnumerationMapping> enumerationMappings() {
            List<EnumerationMapping> e = enums;
            if (e == null) {
                List<EnumerationMapping> out = new ArrayList<>();
                Set<String> seen = new HashSet<>();
                seen.add(fqn);
                written(fqn).ifPresent(m -> walkEnums(m, out, seen));
                e = List.copyOf(out);
                enums = e;
            }
            return e;
        }

        private void walkEnums(LegacyMappingDefinition md, List<EnumerationMapping> out,
                Set<String> seen) {
            for (MappingInclude inc : md.includes()) {
                String path = inc.mappingPath();
                if (!path.contains("::") && md.qualifiedName().contains("::")) {
                    String inPkg = md.qualifiedName().substring(0,
                            md.qualifiedName().lastIndexOf("::")) + "::" + path;
                    if (written(inPkg).isPresent()) {
                        path = inPkg;
                    }
                }
                if (!seen.add(path)) {
                    continue;
                }
                String includedPath = path;
                LegacyMappingDefinition included = written(includedPath).orElseThrow(() -> missingMapping(includedPath));
                out.addAll(included.enumerationMappings());
                walkEnums(included, out, seen);
            }
        }

        /** Per-pair association entries for {@code classFqn} (or a
         * subclass of the end's owner) through the includes: source set
         * id &rarr; the routed Join PMs, the mapping's own entries first
         * (supplied by the caller), then each include's, depth-first. */
        Map<String, List<PropertyMapping.Join>> pairEntries(String classFqn) {
            Map<String, List<PropertyMapping.Join>> hit = pairEntries.get(classFqn);
            if (hit == null) {
                Map<String, List<PropertyMapping.Join>> out = new LinkedHashMap<>();
                Set<String> seen = new HashSet<>();
                seen.add(fqn);
                for (MappingInclude inc : includes()) {
                    written(inc.mappingPath()).ifPresent(m -> walkPairs(m, classFqn, out, seen));
                }
                out.replaceAll((k, v) -> List.copyOf(v));
                hit = java.util.Collections.unmodifiableMap(out);
                pairEntries.put(classFqn, hit);
            }
            return hit;
        }

        private void walkPairs(LegacyMappingDefinition md, String classFqn,
                Map<String, List<PropertyMapping.Join>> out, Set<String> seen) {
            if (!seen.add(md.qualifiedName())) {
                return;
            }
            ownPairs(md, classFqn, out);
            for (MappingInclude inc : md.includes()) {
                written(inc.mappingPath()).ifPresent(m -> walkPairs(m, classFqn, out, seen));
            }
        }

        /** The mapping's own pair entries for {@code classFqn}. */
        void ownPairs(LegacyMappingDefinition md, String classFqn,
                Map<String, List<PropertyMapping.Join>> out) {
            for (AssociationMapping am : md.associationMappings()) {
                if (!(am instanceof AssociationMapping.Relational rel)) continue;
                AssociationDefinition ad =
                        model.findAssociation(am.associationName()).orElseThrow(() -> new com.legend.error.ModelException(
                                com.legend.error.LegendCompileException.Phase.MAPPING,
                                com.legend.error.CompileKind.MISSING, java.util.List.of("association", am.associationName())));
                for (AssociationPropertyMapping apm : rel.propertyMappings()) {
                    if (!(apm.body() instanceof PropertyMapping.Join join)
                            || apm.sourceSetId() == null) {
                        continue;
                    }
                    String owner = AssociationSynthesis.associationOwnerClass(ad, apm.propertyName());
                    // the union class may INHERIT the end (B extends A picking
                    // up AE's 'e' — extends/union family): owner-or-superclass
                    if (owner == null || !(owner.equals(classFqn)
                            || model.knowledge().isSubtype(classFqn, owner))) {
                        continue;
                    }
                    PropertyMapping.Join stamped = join.targetSetId() == null
                            ? new PropertyMapping.Join(join.propertyName(),
                                    join.database(), join.joins(), apm.targetSetId())
                            : join;
                    out.computeIfAbsent(apm.sourceSetId(), k -> new ArrayList<>())
                            .add(stamped);
                }
            }
        }
    }
}
