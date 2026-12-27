// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.base.Nullable;
import com.legend.compiler.ModelBuilder;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.EnumerationMapping;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.Variable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A Pure set's lines as the load step resolved them, in their order. They end at the first line lite cannot expand
 * yet, which is where the set's function stops being written. {@code target}: the set's class, null where the model
 * has none of its name. A set of no {@code ~src} expands nothing, and has no lines here.
 */
record ResolvedPure(@Nullable ClassDefinition target, List<Line> lines) implements Resolved {

    /** One line, and what the set's class declares of it. */
    sealed interface Line {
        ClassMapping.Pure.PropertyBinding written();
    }

    /** A local of the mapping. {@code collides}: the class has a property of its name, a gap of lite's. */
    record Local(ClassMapping.Pure.PropertyBinding written, boolean collides) implements Line {
    }

    /** An explosion, a gap of lite's. */
    record Explosion(ClassMapping.Pure.PropertyBinding written) implements Line {
    }

    /**
     * A property's value. {@code key}: the property it is kept under. {@code decode}: the enumeration mapping it is
     * read through, null where it names none. {@code valueClass}: the property's class, where its value is an
     * object of a class of the model.
     */
    record Value(ClassMapping.Pure.PropertyBinding written, String key, @Nullable EnumerationMapping decode,
            @Nullable String valueClass) implements Line {
    }

    /**
     * A property that no line gives and the source class declares one of the same name of, which it can hold: {@code
     * written} is the line {@code name: $src.name} that no one wrote.
     */
    record Taken(ClassMapping.Pure.PropertyBinding written) implements Line {
    }

    /**
     * {@code pcm}'s lines, each decided: its enumeration mapping is one the mapping or its includes hold, its class
     * declares the property.
     */
    static ResolvedPure of(ClassMapping.Pure pcm, ResolvedMapping md, ModelBuilder model) {
        MappingReferences.enumerationMappingsFound(pcm, md);
        if (pcm.sourceClass() == null) {
            return new ResolvedPure(null, List.of());
        }
        ClassDefinition tgt = MissProbe.knownMiss(model.knowledge().hierarchyClass(pcm.className()));
        List<Line> lines = new ArrayList<>(pcm.propertyBindings().size());
        for (ClassMapping.Pure.PropertyBinding pb : pcm.propertyBindings()) {
            // a local is decided first, so a name it shares with a declared, inherited or association property
            // never retargets it (legend-engine keeps a mapping's local properties distinct)
            if (pb.local()) {
                boolean collides = model.knowledge().propertyType(tgt, pb.propertyName()) != null;
                lines.add(new Local(pb, collides));
                if (collides) {
                    break;
                }
                continue;
            }
            if (pb.explode()) {
                lines.add(new Explosion(pb));
                break;
            }
            EnumerationMapping em = null;
            if (pb.enumMappingId() != null) {
                MappingNormalizer.EnumDecode decode = MappingNormalizer.enumDecode(pb.propertyName(),
                        pb.enumMappingId(), md, pcm.className(), model);
                if (decode.refusal() != null) {
                    throw MappingReferences.refused(decode.refusal());
                }
                em = java.util.Objects.requireNonNull(decode.mapping());
            }
            java.util.function.Predicate<String> declared = b -> model.knowledge().propertyType(tgt, b) != null;
            String key = M2mRouteGuards.declaredKey(pb, tgt, declared);
            if (key == null) {
                throw MappingReferences.refused(java.util.Objects.requireNonNull(
                        M2mRouteGuards.undeclaredBinding(pb, tgt, md, declared)));
            }
            // a class-typed property whose class no set maps is no name to decide: the value passes through as
            // written, and the typer checks its type against the property's where the set's function is typed
            // (register m2m-passthrough-refused-at-build)
            lines.add(new Value(pb, key, em, em != null ? null : MappingNormalizer.m2mTargetClass(pb, tgt, model)));
        }
        if (lines.size() == pcm.propertyBindings().size() && lines.stream().noneMatch(Explosion.class::isInstance)) {
            take(pcm.sourceClass(), tgt, lines, model);
        }
        return new ResolvedPure(tgt, lines);
    }

    /** The properties the set takes of its source. */
    List<String> taken() {
        return lines.stream().filter(Taken.class::isInstance).map(l -> l.written().propertyName()).toList();
    }

    /**
     * What a set of {@code target} takes of its class of origin, {@code source}, where {@code lines} say nothing: each
     * property that class itself declares, of a data type, and {@code target} has one of the same name of that can hold
     * its values. As legend-engine (noMappingPassThruSourceProperty) and Pure's own executor have it.
     */
    private static void take(String source, @Nullable ClassDefinition target, List<Line> lines, ModelBuilder model) {
        ClassDefinition from = MissProbe.knownMiss(model.knowledge().hierarchyClass(source));
        if (from == null || target == null) {
            return;
        }
        Set<String> given = new HashSet<>();
        for (Line line : lines) {
            given.add(line instanceof Value v ? v.key() : line.written().propertyName());
        }
        for (ClassDefinition.PropertyDefinition p : from.properties()) {
            ClassDefinition.PropertyDefinition to = given.add(p.name())
                    ? model.knowledge().propertyDef(target, p.name()) : null;
            if (to != null && model.knowledge().holdsData(to, p)) {
                lines.add(new Taken(new ClassMapping.Pure.PropertyBinding(p.name(),
                        new AppliedProperty(new Variable("src"), p.name()))));
            }
        }
    }
}
