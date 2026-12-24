// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.spec.Calls;
import com.legend.model.ClassDefinition;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.CString;
import com.legend.protocol.spec.KeyExpression;
import com.legend.protocol.spec.TypeAnnotation;
import com.legend.protocol.spec.ValueSpecification;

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
        ClassDefinition.PropertyDefinition p = model.knowledge().propertyDef(
                model.knowledge().lineage(owner).get(0), property);
        return p != null && toOne(p) && p.type() instanceof TypeExpression.NameRef type
                && model.findClass(type.name()).isPresent()
                && !keys(type.name(), new CString(""), new HashSet<>(), model).isEmpty() ? type.name() : null;
    }

    /** The instance of {@code classFqn} in {@code value}, a column's text or its semi-structured value. */
    static ValueSpecification instance(String classFqn, ValueSpecification value, ModelBuilder model) {
        ValueSpecification document = Calls.exact(Pure.Lite.CAST_AS_DECLARED, List.of(value,
                new TypeAnnotation.Named(new TypeExpression.NameRef(PlatformTypes.VARIANT))));
        return MappingNormalizer.buildNewInstanceToOne(classFqn, keys(classFqn, document, new HashSet<>(), model),
                model);
    }

    /** The properties of {@code classFqn} read here, each at its key of {@code document}; {@code within}: the classes
     *  the walk is inside. */
    private static Map<String, KeyExpression> keys(String classFqn, ValueSpecification document, Set<String> within,
            ModelBuilder model) {
        within.add(classFqn);
        Map<String, KeyExpression> keys = new LinkedHashMap<>();
        Set<String> declared = new HashSet<>();   // a subclass's property hides its superclass's, read here or not
        for (ClassDefinition declaring : model.knowledge().lineage(classFqn)) {
            for (ClassDefinition.PropertyDefinition p : declaring.properties()) {
                if (!declared.add(p.name()) || !toOne(p) || !(p.type() instanceof TypeExpression.NameRef type)) {
                    continue;
                }
                ValueSpecification at = Calls.platform("get", List.of(document, new CString(p.name())));
                String primitive = type.name().startsWith(PLATFORM) ? type.name().substring(PLATFORM.length())
                        : type.name();
                if (model.findClass(type.name()).isPresent()) {
                    Map<String, KeyExpression> inner = within.contains(type.name()) ? Map.of()
                            : keys(type.name(), at, within, model);
                    if (!inner.isEmpty()) {
                        keys.put(p.name(), new KeyExpression(
                                MappingNormalizer.buildNewInstanceToOne(type.name(), inner, model), false, false));
                    }
                } else if (READ.contains(primitive)) {
                    keys.put(p.name(), new KeyExpression(Calls.platform("to", List.of(at,
                            new TypeAnnotation.Named(new TypeExpression.NameRef(primitive)))), false, false));
                }
            }
        }
        within.remove(classFqn);
        return keys;
    }

    private static boolean toOne(ClassDefinition.PropertyDefinition p) {
        return p.multiplicity() instanceof Multiplicity.Concrete c && Integer.valueOf(1).equals(c.upperBound());
    }
}
