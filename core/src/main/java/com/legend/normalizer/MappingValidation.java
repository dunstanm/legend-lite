// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.AssociationMapping;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PropertyMapping;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * VALIDATION BEFORE SYNTHESIS (T4.1 step 5): the user-model checks Phase
 * E used to raise from inside a class's synthesis — a property mapping
 * naming a property its class does not declare, an M2M binding whose
 * {@code [source, target]} route is not benign — run over every set of
 * the pre-passed mapping before any synthesis, with §6's line held:
 * a STRICT build rejects them (the engine rejects them at compile time),
 * a MODULE build records them as per-set poisons and synthesis skips
 * the set (the binding is withheld; the reason raises at use). The
 * roadmap gaps ({@code NotImplementedException}) are not validation:
 * they stay per-set poisons in both builds.
 *
 * <p>The record (the normalizer on demand, step 1, 2026-12-16; {@link #record}): once every mapping is pre-passed
 * and validated, the reference and structure checks the expansion raised from inside ({@link MappingReferences}),
 * over the sets the expansion synthesizes in its order, then over the association mappings, then every column the
 * sets' property mappings read. A set's first reason wins (these checks' before the record's); a strict build
 * rejects the first in that order (the sets', the associations', the columns').
 */
final class MappingValidation {

    private MappingValidation() {}

    /** What the validation found: the invalid sets BY SET ID and the invalid association mappings BY POSITION in
     *  the mapping's list (no construction step rebuilds or reorders that list), each with its reason, and the
     *  error a strict build rejects. */
    record Findings(Map<String, ModelException> sets, Map<Integer, ModelException> associations,
            @com.legend.base.Nullable ModelException first,
            com.legend.model.@com.legend.base.Nullable LegacyMappingDefinition expansionMapping) {
    }

    /** The invalid sets of {@code md} BY SET ID, in declaration order, with
     * the engine's compile-time rejection of each — recorded, never thrown
     * here: the driver applies strict/module (B4). The key is the set's id,
     * never the object: later construction steps (the multi-hop injection)
     * rebuild the {@code ClassMapping} records, and an identity key lost the
     * verdict there (audit 2026-09-15 P0-1, proven by probe); declaration
     * order makes "a strict build rejects the first" a stable statement
     * (P0-2). Mapping-level errors (duplicate ids) still throw: they are the
     * mapping's, not a set's. */
    static Findings run(ResolvedMapping r, ModelBuilder model) {
        LegacyMappingDefinition md = r.raw();
        // MAPPING-level errors the engine's compiler raises (R5): a class
        // mapping id taken by two distinct sets across the include closure,
        // (an include listed twice is rejected where the include graph is
        // first walked, StoreSubstitutionRewrite.resolveAllStores). Thrown in BOTH builds — a module build
        // walls the whole mapping through the pre-pass's own catch, exactly
        // as the engine rejects the mapping.
        MappingClosures.Closure closure = MappingClosures.of(model).closure(md.qualifiedName());
        List<String> dupIds = closure.duplicateIds();
        if (!dupIds.isEmpty()) {
            throw new ModelException(LegendCompileException.Phase.MODEL,
                    com.legend.error.CompileKind.DUPLICATE_CLASS_MAPPING_IDS,
                    // the first id alone, as legend-engine's MappingValidator names it (the BE audit 2's M1)
                    List.of(dupIds.get(0).substring(0, dupIds.get(0).indexOf(" (")), md.qualifiedName()),
                    md.qualifiedName());
        }
        Map<String, ModelException> invalid = new LinkedHashMap<>();
        List<ModelException> inOrder = new ArrayList<>();
        // this pass runs on every route, over every property mapping: one map counts each set's lines in turn, and
        // the sets as written are looked up once, for the first set that extends another (measured 2026-12-18)
        Map<String, PropertyMapping> lines = new HashMap<>();
        Map<String, ClassMapping.Relational> written = null;
        for (ClassMapping cm : md.classMappings()) {
            try {
                switch (cm) {
                    case ClassMapping.Relational rcm -> {
                        if (rcm.extendsSetId() != null && written == null) {
                            written = writtenSets(r);
                        }
                        validatePmNames(rcm, written, lines, model, md, Set.of());
                    }
                    case ClassMapping.Pure pcm -> validateM2mRoutes(pcm, model, r);
                    case ClassMapping.Union u -> validateUnionMembers(u, r);
                    default -> { }
                }
            } catch (ModelException e) {
                keepFirst(invalid, ResolvedMapping.idOf(cm), e, inOrder);
            }
        }
        return new Findings(invalid, Map.of(), inOrder.isEmpty() ? null : inOrder.get(0), null);
    }

    /**
     * The record of {@code r} (the normalizer on demand, step 1), once EVERY mapping is pre-passed and validated
     * ({@code validated}: {@link #run}'s findings for {@code r}): the sets the expansion synthesizes (the association
     * ends injected, included sets hoisted with them), each as the expansion would meet it, a set already invalid
     * keeping its first reason; then the association mappings by position; then the columns. {@code prePassed}:
     * every mapping's pre-passed record, which say which classes the closure maps as the expansion's ledger reads
     * them ({@link MappingLedger#mappedInClosure}). The findings carry {@code validated}'s sets; their first is the
     * record's own.
     */
    static Findings record(ResolvedMapping r, ModelBuilder model, Map<String, ResolvedMapping> prePassed,
            Findings validated) {
        Map<String, ModelException> invalid = new LinkedHashMap<>(validated.sets());
        List<ModelException> inOrder = new ArrayList<>();
        ResolvedMapping view = MappingReferences.expansionView(r, model);
        Set<String> mapped = MappingLedger.mappedInClosure(r, prePassed);
        Map<String, Integer> setsPerClass = new HashMap<>();
        for (ClassMapping cm : view.classMappings()) {
            setsPerClass.merge(cm.className(), 1, Integer::sum);
        }
        for (ClassMapping cm : view.classMappings()) {
            if (invalid.containsKey(ResolvedMapping.idOf(cm))) {
                continue;
            }
            try {
                MappingReferences.checkSet(cm, view, model, mapped, aggregateViews(cm, setsPerClass));
            } catch (ModelException e) {
                keepFirst(invalid, ResolvedMapping.idOf(cm), e, inOrder);
            }
        }
        // the association mappings, by position (MappingNormalizer.normalizeMapping's association loop)
        Map<Integer, ModelException> invalidAssociations = new LinkedHashMap<>();
        List<AssociationMapping> associations = view.associationMappings();
        for (int i = 0; i < associations.size(); i++) {
            try {
                MappingReferences.checkAssociation(associations.get(i), view, model);
            } catch (ModelException e) {
                invalidAssociations.put(i, e);
                inOrder.add(e);
            }
        }
        // the columns the property mappings read, last: an error the expansion raised before stays first
        for (ClassMapping cm : view.classMappings()) {
            if (invalid.containsKey(ResolvedMapping.idOf(cm))) {
                continue;
            }
            try {
                MappingReferences.checkColumns(cm, model, view.qualifiedName(), aggregateViews(cm, setsPerClass));
            } catch (ModelException e) {
                keepFirst(invalid, ResolvedMapping.idOf(cm), e, inOrder);
            }
        }
        // the view these checks read is the one the expansion synthesizes: it rides the record (one view, computed
        // once)
        return new Findings(invalid, invalidAssociations, inOrder.isEmpty() ? null : inOrder.get(0), view.raw());
    }

    /** A set's first reason, kept; the order a strict build rejects in. */
    private static void keepFirst(Map<String, ModelException> invalid, String setId, ModelException e,
            List<ModelException> inOrder) {
        if (invalid.putIfAbsent(setId, e) == null) {
            inOrder.add(e);
        }
    }

    /** Whether the expansion synthesizes {@code cm}'s AggregationAware views (MappingNormalizer.normalizeMapping:
     *  a root or sole set's, never a non-root set of a class mapped several times). */
    private static boolean aggregateViews(ClassMapping cm, Map<String, Integer> setsPerClass) {
        return !(setsPerClass.getOrDefault(cm.className(), 0) > 1 && !cm.root());
    }

    /** An Operation union's every member set is a class mapping of the mapping or its includes, as legend-engine's
     * compiler requires (ClassMappingSecondPassBuilder: "Can't find class mapping"). */
    private static void validateUnionMembers(ClassMapping.Union u, ResolvedMapping r) {
        java.util.Set<String> ids = new java.util.HashSet<>(r.includedSets().keySet());
        for (ClassMapping cm : r.raw().classMappings()) {
            ids.add(ResolvedMapping.idOf(cm));
        }
        for (String member : u.memberSetIds()) {
            if (!ids.contains(member)) {
                throw new ModelException(LegendCompileException.Phase.MAPPING, com.legend.error.CompileKind.MISSING_CLASS_MAPPING,
                        java.util.List.of(member, r.raw().qualifiedName()), r.raw().qualifiedName());
            }
        }
    }

    /** The mapping's relational sets as written ({@link ResolvedMapping#surface}: before a set that extends another
     *  holds its parent's property mappings beside its own), by id; the first of an id. */
    private static Map<String, ClassMapping.Relational> writtenSets(ResolvedMapping r) {
        Map<String, ClassMapping.Relational> out = new HashMap<>();
        for (ClassMapping cm : r.surface().classMappings()) {
            if (cm instanceof ClassMapping.Relational w) {
                out.putIfAbsent(ResolvedMapping.idOf(w), w);
            }
        }
        return out;
    }

    /** Every property mapping names a property its class declares or
     * inherits (engine parity: property lookup walks generalizations), and has a shape that can hold it, as
     * legend-pure's validator checks one ({@link MappingReferences#shape}: the property's type is in hand here, so
     * the set is checked in this one pass; a JSON-source set reads its class's properties, nothing else). A set that
     * extends another holds its parent's property mappings beside its own: its own lines, as written
     * ({@code written}, by id: non-null for such a set), are the ones a property is counted in. {@code lines}: the
     * caller's map, cleared here, that counts a set's lines by property. */
    /**
     * AN EDITION'S STRUCTURE CHECKS of one mapping (the compile check by edition, the design's amendment of
     * 2026-12-18): {@code checks}' rules over each relational set, its first refusal, or null. The compile check
     * asks it ({@code MappingExpansion.check}); the model's build holds the names and the structure both upstream
     * compilers refuse ({@link #run}, with no edition's checks).
     */
    static @com.legend.base.Nullable ModelException structure(ResolvedMapping r, ModelBuilder model,
            Set<com.legend.model.MappingCheck> checks) {
        LegacyMappingDefinition md = r.raw();
        Map<String, PropertyMapping> lines = new HashMap<>();
        Map<String, ClassMapping.Relational> written = null;
        for (ClassMapping cm : md.classMappings()) {
            if (!(cm instanceof ClassMapping.Relational rcm)) {
                continue;
            }
            try {
                if (rcm.extendsSetId() != null && written == null) {
                    written = writtenSets(r);
                }
                validatePmNames(rcm, written, lines, model, md, checks);
                if (checks.contains(com.legend.model.MappingCheck.FILTER_JOIN_FROM_ITS_TABLE)) {
                    MappingReferences.filterJoinFromItsTable(rcm, r, model);
                }
            } catch (ModelException e) {
                return e;
            }
        }
        return null;
    }

    private static void validatePmNames(ClassMapping.Relational rcm,
            @com.legend.base.Nullable Map<String, ClassMapping.Relational> written,
            Map<String, PropertyMapping> lines, ModelBuilder model, LegacyMappingDefinition md,
            Set<com.legend.model.MappingCheck> checks) {
        ClassDefinition cd = MissProbe.knownMiss(model.knowledge().hierarchyClass(rcm.className()));
        if (cd == null) return;
        boolean shaped = rcm.sourceUrl() == null;
        MappingReferences.Within within = new MappingReferences.Within(rcm, "");
        boolean once = checks.contains(com.legend.model.MappingCheck.PROPERTY_MAPPED_ONCE);
        Map<String, PropertyMapping> seen = null;
        if (!once) {
            // an edition that does not count a property's lines
        } else if (rcm.extendsSetId() == null) {
            lines.clear();
            seen = lines;
        } else if (shaped) {
            ClassMapping.Relational own = java.util.Objects.requireNonNull(written, "the sets as written")
                    .get(ResolvedMapping.idOf(rcm));
            if (own != null) {
                MappingReferences.onceEach(own.propertyMappings(), cd, rcm.className(), within, md.qualifiedName(),
                        model);
            }
        }
        for (PropertyMapping pm : rcm.propertyMappings()) {
            if (pm instanceof PropertyMapping.LocalProperty) continue;
            com.legend.protocol.TypeExpression type = model.knowledge().propertyType(cd, pm.propertyName());
            if (type == null) {
                throw new ModelException(LegendCompileException.Phase.MODEL,
                        "PropertyMapping '" + pm.propertyName() + "' references property "
                      + "not declared on class '" + rcm.className() + "'; mapping="
                      + md.qualifiedName());
            }
            if (shaped && MappingReferences.checked(pm, checks)
                    && type instanceof com.legend.protocol.TypeExpression.NameRef named) {
                MappingReferences.shape(pm, named, rcm.className(), within, null, md.qualifiedName(), model, seen,
                        checks);
            }
        }
    }

    /** Every routed M2M binding names a benign route. */
    private static void validateM2mRoutes(ClassMapping.Pure pcm,
            ModelBuilder model, ResolvedMapping md) {
        ClassDefinition tgt = MissProbe.knownMiss(model.knowledge().hierarchyClass(pcm.className()));
        for (ClassMapping.Pure.PropertyBinding pb : pcm.propertyBindings()) {
            M2mRouteGuards.requireBenignRoute(pb, pcm, tgt, md, model);
        }
    }
}
