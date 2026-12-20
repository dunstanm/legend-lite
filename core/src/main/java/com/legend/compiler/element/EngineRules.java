// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.element;

import com.legend.compiler.ModelBuilder;
import com.legend.compiler.NameUniverse;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.ClassDefinition;
import com.legend.protocol.TypeExpression;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LEGEND-ENGINE'S OWN RULES OF A MODEL: the ones legend-engine 4.145.0 holds of a model legend-pure 5.99.0 compiles.
 * Held by the compile check of legend-engine's edition and of lite's ({@code EditionRules.MappingChecks.upstreamRules}; the user,
 * 2026-12-19: "Yes on rules only 1 upstream holds, do the right editions where they exist"), never by the model's
 * build: on legend-pure's edition the model compiles, as legend-pure compiles it. A rule both upstreams hold, or one
 * whose construct legend-pure has no grammar for, is the model's on every edition and lives with the model's other
 * rules (ModelIntegrity, the mapping's record).
 *
 * <p>Each rule is read off legend-engine's own compile tests (the compile parity ledger,
 * {@code docs/compile-parity-ledger.tsv}) and legend-pure's verdict on the same model, run 2026-12-20. Each answers the
 * first element it refuses, keyed by its path, as the compile check reports a failure.
 */
public final class EngineRules {

    private EngineRules() {
    }

    /** Every refusal of these rules, by the path of the element refused; empty when the model holds them. The boot
     *  layer's elements are the platform's and are not asked. */
    public static Map<String, ModelException> check(ModelBuilder model, NameUniverse boot) {
        Map<String, ModelException> refused = new LinkedHashMap<>();
        // an element with no package (PureModelContextDataValidator: legend-engine's validator of a model, run before
        // anything is compiled; legend-pure has elements of the root package)
        model.elementPaths().filter(path -> !boot.contains(path)
                && com.legend.protocol.Protocol.splitFqn(path)[0].isEmpty()).findFirst()
                .ifPresent(path -> refused.put(path, new ModelException(LegendCompileException.Phase.MODEL,
                        CompileKind.ELEMENT_PACKAGE_REQUIRED, List.of(), path)));
        // a class that names one supertype twice (ClassCompilerExtension's second pass, by the supertype's path)
        model.classes().filter(cd -> !boot.contains(cd.qualifiedName())).forEach(cd -> {
            String twice = superTypeTwice(cd);
            if (twice != null) {
                refused.putIfAbsent(cd.qualifiedName(), new ModelException(LegendCompileException.Phase.MODEL,
                        CompileKind.DUPLICATED_SUPER_TYPE, List.of(twice, cd.qualifiedName()), cd.qualifiedName()));
            }
        });
        // a reference, in a database's join, filter or view, to a relation its database and the ones it includes
        // declare more than once (HelperRelationalBuilder.findRelation)
        model.databases().filter(db -> !boot.contains(db.qualifiedName())).forEach(db -> {
            ModelException twice = relationFoundTwice(model, db);
            if (twice != null) {
                refused.putIfAbsent(db.qualifiedName(), twice);
            }
        });
        // a column's stereotypes and tagged values (HelperRelationalBuilder.processDatabaseTable, the first column of
        // a name; legend-pure compiles a column's stereotype nobody declares)
        model.databases().filter(db -> !boot.contains(db.qualifiedName())).forEach(db -> {
            for (var annotation : db.annotations()) {
                if (annotation.site() == com.legend.model.DatabaseDefinition.StoreAnnotation.Site.COLUMN
                        && !refused.containsKey(db.qualifiedName())) {
                    try {
                        ModelIntegrity.requireAnnotations(annotation.stereotypes(), annotation.taggedValues(), model);
                    } catch (ModelException e) {
                        refused.put(db.qualifiedName(), e.element() != null ? e
                                : ModelException.attributed(e, db.qualifiedName()));
                    }
                }
            }
        });
        return refused;
    }

    private static @com.legend.base.Nullable ModelException relationFoundTwice(ModelBuilder model,
            com.legend.model.DatabaseDefinition db) {
        List<com.legend.model.RelationalOperation> ops = new java.util.ArrayList<>();
        db.joins().forEach(j -> ops.add(j.operation()));
        db.filters().forEach(f -> ops.add(f.condition()));
        db.multiGrainFilters().forEach(f -> ops.add(f.condition()));
        for (var v : db.views()) {
            v.columnMappings().forEach(c -> ops.add(c.expression()));
            ops.addAll(v.groupByColumns());
        }
        for (com.legend.model.RelationalOperation op : ops) {
            for (com.legend.model.RelationalOperation o : op.descendants()) {
                if (o instanceof com.legend.model.RelationalOperation.ColumnRef cr) {
                    String target = cr.databaseName() != null ? cr.databaseName() : db.qualifiedName();
                    int dot = cr.table().lastIndexOf('.');
                    String schema = dot < 0 ? "default" : cr.table().substring(0, dot);
                    String table = dot < 0 ? cr.table() : cr.table().substring(dot + 1);
                    int found = model.relationCount(target, schema, table);
                    if (found > 1) {
                        return new ModelException(LegendCompileException.Phase.MODEL,
                                CompileKind.RELATION_FOUND_MORE_THAN_ONCE,
                                List.of(table, String.valueOf(found), schema, target), db.qualifiedName());
                    }
                }
            }
        }
        return null;
    }

    private static @com.legend.base.Nullable String superTypeTwice(ClassDefinition cd) {
        if (cd.superClasses().size() < 2) {
            return null;
        }
        Set<String> seen = new HashSet<>();
        for (TypeExpression sup : cd.superClasses()) {
            String path = TypeClassifier.headFqn(sup);
            if (!seen.add(path)) {
                return path;
            }
        }
        return null;
    }
}
