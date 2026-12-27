// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.base.Nullable;
import com.legend.compiler.ModelBuilder;
import com.legend.error.NotImplementedException;
import com.legend.model.ClassMapping;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.SetNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * An end of a cross-store or a model-join association as the load step found it: the set the end goes to, and where
 * its rows come from.
 */
sealed interface ResolvedEnd {

    String setId();

    /** The properties the set maps for itself alone ({@code +p}). */
    Set<String> locals();

    /** An end whose set has rows. */
    sealed interface OfRows extends ResolvedEnd {
        /** The set's lines, as columns of its rows. */
        ClassMapping.RelationFunction columns();
    }

    /** A Relation set. */
    record OfRelation(String setId, Set<String> locals, ClassMapping.RelationFunction columns,
            ResolvedRelation.Rows rows) implements OfRows {
    }

    /**
     * A relational set, by its class's main table. {@code lossy}: some line of it is no column (an expression, a join
     * chain, an embedded block), so a cross-store condition is written over the end's class and the resolver puts the
     * set's own bindings into it (legend-engine compiles each end's property mapping into the condition).
     */
    record OfTable(String setId, Set<String> locals, ClassMapping.RelationFunction columns,
            StoreRelation table, boolean lossy) implements OfRows {
    }

    /** A Pure set: its rows exist only once the resolver composes it over its source. */
    record OfPure(String setId, Set<String> locals) implements ResolvedEnd {
    }

    /** The set an end of class {@code classFqn} goes to, by {@code setId} where the association's line names one: the
     *  first Relation set, else the first relational one, else the first Pure one, of the mapping and its includes
     *  (legend-engine compiles the include closure as one mapping). */
    static ResolvedEnd of(ResolvedMapping md, String classFqn, @Nullable String setId, ModelBuilder model) {
        ClassMapping.Relational relational = null;
        ClassMapping.Pure pure = null;
        for (LegacyMappingDefinition m : md.closure()) {
            for (ClassMapping cm : m.classMappings()) {
                if (!cm.className().equals(classFqn) || setId != null && !setId.equals(ResolvedMapping.idOf(cm))) {
                    continue;
                }
                if (cm instanceof ClassMapping.RelationFunction rf) {
                    return relation(rf, model);
                }
                if (cm instanceof ClassMapping.Relational rcm && relational == null) {
                    relational = rcm;
                } else if (cm instanceof ClassMapping.Pure pcm && pure == null) {
                    pure = pcm;
                }
            }
        }
        if (relational != null) {
            return table(relational, md, model);
        }
        if (pure != null) {
            Set<String> locals = new LinkedHashSet<>();
            for (ClassMapping.Pure.PropertyBinding pb : pure.propertyBindings()) {
                if (pb.local()) {
                    locals.add(pb.propertyName());
                }
            }
            return new OfPure(ResolvedMapping.idOf(pure), locals);
        }
        throw new NotImplementedException(
                "XStore/ModelJoin association end class '" + classFqn
                + "' resolves to no Relation or Relational set"
                + (setId != null ? " for set id '" + setId + "'" : "")
                + " in '" + md.qualifiedName() + "'");
    }

    private static ResolvedEnd relation(ClassMapping.RelationFunction rf, ModelBuilder model) {
        Set<String> locals = new LinkedHashSet<>();
        for (ClassMapping.RelationFunction.Col c : rf.columns()) {
            if (c.local()) {
                locals.add(c.property());
            }
        }
        return new OfRelation(ResolvedMapping.idOf(rf), locals, rf, ResolvedRelation.rows(rf, model).orGap());
    }

    private static ResolvedEnd table(ClassMapping.Relational rcm, ResolvedMapping md, ModelBuilder model) {
        ClassMapping.Relational read = md.readFrom(rcm.className());
        StoreRelation table = read == null ? null : md.mainOf(read, model);
        if (table == null) {
            // the record refuses a relational set where both upstreams surely find no main table
            // (MappingNormalizer.upstreamsFindNoTable), so this is a set whose table lite's inference does not find
            throw new NotImplementedException(
                    "No ~mainTable lite can name or infer for class '" + rcm.className() + "' in mapping="
                  + md.qualifiedName() + " (required to synthesize AssociationMapping)");
        }
        List<ClassMapping.RelationFunction.Col> columns = new ArrayList<>();
        Set<String> locals = new LinkedHashSet<>();
        boolean lossy = false;
        for (PropertyMapping pm : rcm.propertyMappings()) {
            if (pm instanceof PropertyMapping.Column c) {
                columns.add(new ClassMapping.RelationFunction.Col(c.propertyName(), c.column(), false));
            } else if (pm instanceof PropertyMapping.LocalProperty lp) {
                if (lp.body() instanceof PropertyMapping.Column lc) {
                    columns.add(new ClassMapping.RelationFunction.Col(lp.propertyName(), lc.column(), true));
                } else {
                    lossy = true;
                }
                locals.add(lp.propertyName());
            } else {
                lossy = true;
            }
        }
        String id = ResolvedMapping.idOf(rcm);
        return new OfTable(id, locals, new ClassMapping.RelationFunction(rcm.className(), id, null, rcm.root(),
                "<relational>", columns), table, lossy);
    }

    /** The rows of {@code end}, null for one that has none of its own. */
    static @Nullable SetNode rows(ResolvedEnd end, LiftedViews views) {
        return switch (end) {
            case OfRelation relation -> relation.rows().read();
            case OfTable of -> of.table().rows(views);
            case OfPure ignored -> null;
        };
    }
}
