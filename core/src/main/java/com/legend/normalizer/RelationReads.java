// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.error.UnsupportedMappingException;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.compiler.spec.BodyBuilder;
import com.legend.compiler.spec.RowView;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.protocol.DerivedPropertyDefinition;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What a condition (an XStore line's, a ModelJoin's) reads of one of its ends, where the end's set has rows: each
 * property by what the set binds it to, found where the mapping's record is made. {@code reads}: the properties read
 * of the end itself. {@code through}: by the property that leads to each end a join puts beside the row (a
 * ModelJoin's nested hops), the column of each property read of that end.
 */
record RelationReads(Map<String, Read> reads, Map<String, Map<String, String>> through) {

    /** How a property is read of a row. */
    sealed interface Read {
    }

    /** By the column the set binds it to. {@code one}: its class declares it [1], so it is read trusted to one: the
     *  column view types [0..1] (physical nullability) and would summon comparison guards the engine never spells. */
    record Column(String name, boolean one) implements Read {
    }

    /** By the expression the set binds it to, over the same row. */
    record Expression(ValueSpecification written) implements Read {
    }

    /** By its class's derived property: the engine inlines the qualifier's body into the condition, {@code $this}
     *  the same row. */
    record Derived(ValueSpecification body, RelationReads ofThis) implements Read {
    }

    /** What {@code condition} reads of its variable {@code var}, a row of the set {@code rf}. {@code nested}: the
     *  ends a join puts beside the row, by the property that leads to each, with the column of each of their
     *  properties. */
    static RelationReads of(String var, ClassMapping.RelationFunction rf, String assocName, String mapping,
            Map<String, Map<String, String>> nested, ModelBuilder model, ValueSpecification condition) {
        ClassDefinition owner = model.knowledge().hierarchyClass(rf.className())
                .orElseThrow(() -> MappingReferences.unknown("class", rf.className()));
        return new Finder(var, rf, owner, assocName, mapping, nested, model).of(var, condition, 0);
    }

    /** The view of a condition's variable that is {@code row}: every property the condition reads of it, stated. */
    RowView over(BodyBuilder b, TypedSpec row) {
        Map<String, Supplier<TypedSpec>> own = new LinkedHashMap<>();
        reads.forEach((property, read) -> own.put(property, () -> over(b, row, read)));
        Map<String, Map<String, Supplier<TypedSpec>>> ends = new LinkedHashMap<>();
        through.forEach((slot, columns) -> {
            Map<String, Supplier<TypedSpec>> leaves = new LinkedHashMap<>();
            columns.forEach((property, column) -> leaves.put(property, () -> b.read(b.read(row, slot), column)));
            ends.put(slot, leaves);
        });
        return new RowView(row, false, own, ends);
    }

    private static TypedSpec over(BodyBuilder b, TypedSpec row, Read read) {
        return switch (read) {
            case Column column -> {
                TypedSpec value = b.read(row, column.name());
                yield column.one() ? b.one(value) : value;
            }
            case Expression bound -> b.written(bound.written(), Map.of("src", RowView.of(row)));
            case Derived derived -> b.written(derived.body(), Map.of("this", derived.ofThis().over(b, row)));
        };
    }

    /** The reads of one row. {@code shown}: the variable the condition names the row by, as a refusal says it. */
    private record Finder(String shown, ClassMapping.RelationFunction rf, ClassDefinition owner, String assocName,
            String mapping, Map<String, Map<String, String>> nested, ModelBuilder model) {

        /** What {@code read} reads of {@code var}. {@code derivedDepth}: how many derived properties' bodies enclose
         *  {@code read}; a self-referential derived property runs out of depth and is refused. */
        RelationReads of(String var, ValueSpecification read, int derivedDepth) {
            RelationReads found = new RelationReads(new LinkedHashMap<>(), new LinkedHashMap<>());
            collect(read, var, derivedDepth, found);
            return found;
        }

        private void collect(ValueSpecification v, String var, int derivedDepth, RelationReads found) {
            // a NESTED hop: $end.assocProp.leaf is the nested end's column, beside the end's row
            if (v instanceof AppliedProperty leaf && leaf.receiver() instanceof AppliedProperty mid
                    && mid.receiver() instanceof Variable of && of.name().equals(var)
                    && nested.containsKey(mid.property())) {
                String col = java.util.Objects.requireNonNull(nested.get(mid.property())).get(leaf.property());
                if (col == null) {
                    throw new UnsupportedMappingException(
                            "association '" + assocName + "': $" + shown
                            + "." + mid.property() + "." + leaf.property()
                            + " has no column binding on the nested Relation"
                            + " mapping (mapping=" + mapping + ")");
                }
                found.through().computeIfAbsent(mid.property(), slot -> new LinkedHashMap<>())
                        .put(leaf.property(), col);
                return;
            }
            if (v instanceof AppliedProperty ap && ap.receiver() instanceof Variable of && of.name().equals(var)) {
                if (!found.reads().containsKey(ap.property())) {
                    found.reads().put(ap.property(), read(ap.property(), derivedDepth));
                }
                return;
            }
            for (ValueSpecification child : v.children()) {
                collect(child, var, derivedDepth, found);
            }
        }

        private Read read(String property, int derivedDepth) {
            for (ClassMapping.RelationFunction.Col c : rf.columns()) {
                if (c.property().equals(property) && c.column() != null) {
                    return new Column(c.column(), Multiplicity.Concrete.PURE_ONE.equals(
                            model.knowledge().propertyMultiplicity(owner, property)));
                }
            }
            // an EXPRESSION-bodied binding (prop: $src.COL + 1 / 'lit') is read as it was written; the plain-column
            // branch above stays first (a $src.COL spelling carries BOTH fields and the column read is the proven
            // path)
            for (ClassMapping.RelationFunction.Col c : rf.columns()) {
                if (c.property().equals(property) && c.expr() != null) {
                    return new Expression(c.expr());
                }
            }
            if (derivedDepth < 16) {
                DerivedPropertyDefinition derived = model.knowledge().derivedInline(owner, property);
                if (derived != null) {
                    ValueSpecification body = derived.expression().get(0);
                    return new Derived(body, of("this", body, derivedDepth + 1));
                }
            }
            throw new UnsupportedMappingException(
                    "association '" + assocName + "': $" + shown + "."
                    + property + " has no column binding on the Relation"
                    + " mapping of '" + rf.className() + "' (mapping="
                    + mapping + ")");
        }
    }
}
