// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.model.ClassDefinition;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.TypeExpression;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The instance a JSON {@code Binding} reads out of one value, as Pure: {@code ^Body(ref = get(doc, 'ref')->to(@String),
 * dates = ^Dates(...))}, each property a key of the document. It reads its owner's row, as an embedded mapping does.
 *
 * <p>A property it does not read is left out, so a query of it is refused: one of many values, an enumeration, a class
 * inside itself, and a data type a document's value does not decide ({@code Date}, {@code Number}).
 */
final class BoundDocument {

    private static final Set<String> READ = Set.of("String", "Integer", "Float", "Decimal", "Boolean", "StrictDate",
            "DateTime");

    private static final String PLATFORM = "meta::pure::metamodel::type::";

    private BoundDocument() {
    }

    /** The class of {@code owner}'s {@code property} where {@code binding} is one read here (a JSON one), else null. */
    static @com.legend.base.Nullable String readClass(String owner, String property,
            @com.legend.base.Nullable String binding, ModelBuilder model) {
        if (binding == null || !model.isJsonBinding(binding)) {
            return null;
        }
        return readClass(model.knowledge().propertyDef(model.knowledge().lineage(owner).get(0), property), model);
    }

    /** The same of line {@code at} of a run of lines of {@code owner}; {@code declared}: what {@code owner}
     *  declares of them, null where the model has no such class. */
    static @com.legend.base.Nullable String readClass(String owner, @com.legend.base.Nullable Declared declared,
            int at, @com.legend.base.Nullable String binding, ModelBuilder model) {
        if (binding == null || !model.isJsonBinding(binding)) {
            return null;
        }
        if (declared == null) {
            throw new IllegalStateException("class unresolved on a hierarchy walk (a real model gap): " + owner);
        }
        return readClass(declared.stored(at), model);
    }

    private static @com.legend.base.Nullable String readClass(
            ClassDefinition.@com.legend.base.Nullable PropertyDefinition p, ModelBuilder model) {
        return p != null && toOne(p) && p.type() instanceof TypeExpression.NameRef type
                && model.findClass(type.name()).isPresent()
                && !keys(type.name(), new SetNode.Text(""), new HashSet<>(), model).isEmpty() ? type.name() : null;
    }

    /** The instance of {@code classFqn} in {@code value}, a column's text or its semi-structured value. */
    static SetNode instance(String classFqn, SetNode value, ModelBuilder model) {
        SetNode document = SetNodes.exact(Pure.Lite.CAST_AS_DECLARED, List.of(value,
                new SetNode.TypeOf(PlatformTypes.VARIANT)));
        return MappingNormalizer.buildNewInstanceToOne(classFqn, keys(classFqn, document, new HashSet<>(), model),
                model);
    }

    /** The properties of {@code classFqn} read here, each at its key of {@code document}; {@code within}: the classes
     *  the walk is inside. */
    private static Map<String, SetNode.Bound> keys(String classFqn, SetNode document, Set<String> within,
            ModelBuilder model) {
        within.add(classFqn);
        Map<String, SetNode.Bound> keys = new LinkedHashMap<>();
        for (ClassDefinition.PropertyDefinition p : model.knowledge().storedProperties(classFqn)) {
            if (!toOne(p) || !(p.type() instanceof TypeExpression.NameRef type)) {
                continue;
            }
            SetNode at = SetNodes.platform("get", List.of(document, new SetNode.Text(p.name())));
            String primitive = type.name().startsWith(PLATFORM) ? type.name().substring(PLATFORM.length())
                    : type.name();
            if (model.findClass(type.name()).isPresent()) {
                Map<String, SetNode.Bound> inner = within.contains(type.name()) ? Map.of()
                        : keys(type.name(), at, within, model);
                if (!inner.isEmpty()) {
                    keys.put(p.name(), new SetNode.Bound(p.name(),
                            MappingNormalizer.buildNewInstanceToOne(type.name(), inner, model), false));
                }
            } else if (READ.contains(primitive)) {
                keys.put(p.name(), new SetNode.Bound(p.name(),
                        SetNodes.platform("to", List.of(at, SetNodes.type(primitive))), false));
            }
        }
        within.remove(classFqn);
        return keys;
    }

    private static boolean toOne(ClassDefinition.PropertyDefinition p) {
        return p.multiplicity() instanceof Multiplicity.Concrete c && Integer.valueOf(1).equals(c.upperBound());
    }
}
