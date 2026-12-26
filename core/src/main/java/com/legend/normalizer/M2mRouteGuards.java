// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.protocol.TypeExpression;
import java.util.List;

/**
 * Audit-21a route guards for M2M (Pure) property bindings: the parsed
 * mappingLine heads are honored or poisoned by DESIGN — never dropped.
 */
final class M2mRouteGuards {

    /** The M2M binding's STORAGE key: the declared property name, or —
     * for the SYNTHETIC milestoned sweep spelling ({@code
     * <base>AllVersions} on a temporal-class end, which real pure
     * GENERATES) — the BASE property (queries and fetch trees address
     * the declared name; the VALUE keeps its all-versions read). An
     * undeclared key throws (normalize-phase contract).  */
    static String m2mBindingKey(ClassMapping.Pure.PropertyBinding pb,
            @com.legend.base.Nullable ClassDefinition tgt,
            ResolvedMapping md,
            java.util.function.Predicate<String> declared) {
        String key = declaredKey(pb, tgt, declared);
        if (key == null) {
            // the record refuses it first (MappingReferences)
            throw MappingReferences.missedByRecord(java.util.Objects.requireNonNull(
                    undeclaredBinding(pb, tgt, md, declared)));
        }
        return key;
    }

    /** The binding's storage key ({@link #m2mBindingKey}), null when the class declares neither the property nor
     *  its milestoned base. */
    private static @com.legend.base.Nullable String declaredKey(ClassMapping.Pure.PropertyBinding pb,
            @com.legend.base.Nullable ClassDefinition tgt, java.util.function.Predicate<String> declared) {
        if (tgt == null || declared.test(pb.propertyName())) {
            return pb.propertyName();
        }
        if (pb.propertyName().endsWith(MilestoningFacts.EDGE_POINT)) {
            String base = pb.propertyName().substring(0,
                    pb.propertyName().length() - MilestoningFacts.EDGE_POINT.length());
            if (declared.test(base)) {
                return base;
            }
        }
        return null;
    }

    /** Why an M2M binding names no property of its class, null when it names one: ONE answer, read by the record
     *  (MappingReferences refuses the model with it) and by {@link #m2mBindingKey}. */
    static @com.legend.base.Nullable String undeclaredBinding(ClassMapping.Pure.PropertyBinding pb,
            @com.legend.base.Nullable ClassDefinition tgt, ResolvedMapping md,
            java.util.function.Predicate<String> declared) {
        return tgt == null || declaredKey(pb, tgt, declared) != null ? null
                : MappingReferences.m2mUndeclaredBinding(pb.propertyName(), tgt.qualifiedName(), md.qualifiedName());
    }

    /** The id of the set an M2M line hands its value to: the one it writes, else {@code classFqn}'s default id, never
     *  the class's root's or its first set's. Where the mapping writes no set of that id, the value passes as written. */
    static String handedTo(ClassMapping.Pure.PropertyBinding pb, String classFqn) {
        return pb.targetSetId() != null ? pb.targetSetId() : com.legend.model.SetId.defaultFor(classFqn);
    }

    /** The properties a Pure set maps by more than one line, by their storage keys ({@link #declaredKey}: a milestoned
     *  property and its all-versions sweep are one): a union of the lines' values, which the constructor of its
     *  function has one place for, so a query that reads one is refused ({@code resolver.ClassSources}). */
    static java.util.List<String> mappedAgain(ClassMapping cm, ModelBuilder model) {
        java.util.List<String> again = new java.util.ArrayList<>();
        if (cm instanceof ClassMapping.Pure pcm) {
            ClassDefinition tgt = MappingReferences.linesClass(pcm.className(), model);
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (ClassMapping.Pure.PropertyBinding pb : pcm.propertyBindings()) {
                String key = pb.local() ? pb.propertyName()
                        : declaredKey(pb, tgt, name -> model.knowledge().propertyType(tgt, name) != null);
                // a line of no property of the class is refused by the record
                if (key != null && !seen.add(key)) {
                    again.add(key);
                }
            }
        }
        return again;
    }

    private M2mRouteGuards() {
    }

    /** An M2M line's {@code [source, target]} ids: the source is this very set (another is a model shape lite does not
     *  route), and an object's target is a set the mapping writes. */
    static void requireRoute(ClassMapping.Pure.PropertyBinding pb,
            ClassMapping.Pure pcm, @com.legend.base.Nullable ClassDefinition tgt,
            ResolvedMapping md, ModelBuilder model) {
        if (pb.sourceSetId() != null && !setIdMatches(pcm, pb.sourceSetId())) {
            throw new ModelException(LegendCompileException.Phase.NORMALIZE,
                    "M2M binding '" + pb.propertyName() + "[" + pb.sourceSetId()
                  + ", " + pb.targetSetId() + "]' names source set '"
                  + pb.sourceSetId() + "' but is declared inside set '"
                  + pcm.setId() + "'; mapping=" + md.qualifiedName());
        }
        if (pb.targetSetId() != null && !md.writes(pb.targetSetId())
                && MappingNormalizer.m2mTargetClass(pb, tgt, model) != null) {
            throw new ModelException(LegendCompileException.Phase.MAPPING, CompileKind.MISSING_CLASS_MAPPING,
                    List.of(pb.targetSetId(), md.qualifiedName()), md.qualifiedName());
        }
    }

    /**
     * Whether {@code cm} answers to set id {@code id}. An unlabeled mapping's
     * engine-default id is the class FQN with '_' for '::' (short name
     * accepted too — includes-era corpora spell it either way).
     */
    private static boolean setIdMatches(ClassMapping cm, @com.legend.base.Nullable String id) {
        if (id == null) {
            return false;
        }
        if (cm.setId() != null) {
            return cm.setId().equals(id);
        }
        String fqn = cm.className();
        // audit 23: EXACT engine-default id only (FQN with '_' for '::');
        // the short-class-name acceptance let two same-named classes in
        // different packages match each other's routes
        return com.legend.model.SetId.isDefault(id, fqn);
    }

    /** Mapping-LOCAL property field (+prodId: String[1]: expr — engine
     * local-property semantics; the XStore assoc-key idiom): typed by its
     * own value as a local binding, composed as an extra
     * binding column. A local COLLIDING with a declared property stays
     * the designed poison (audit 21a: the name-keyed binding table
     * cannot hold both, and silent retargeting was the original bug). */
    static com.legend.model.SetNode.Bound localField(
            com.legend.model.ClassMapping.Pure.PropertyBinding pb,
            com.legend.model.@com.legend.base.Nullable ClassDefinition tgt,
            ResolvedMapping md,
            com.legend.compiler.ModelBuilder model, boolean collides) {
        if (tgt != null && collides) {
            // a gap of lite's, refused when a query needs the class (legend-engine 4.145.0 compiles such a model:
            // the normalizer on demand, 2026-12-16)
            throw new com.legend.error.NotImplementedException(
                    "M2M local mapping property '+" + pb.propertyName()
                  + "' collides with a declared property of '"
                  + tgt.qualifiedName() + "' — locals are distinct (engine)"
                  + " and the shared binding table cannot hold both;"
                  + " mapping=" + md.qualifiedName());
        }
        return new com.legend.model.SetNode.Bound(pb.propertyName(),
                new com.legend.model.SetNode.Pure(pb.expression()), true);
    }
}
