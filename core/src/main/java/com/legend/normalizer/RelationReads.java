// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.error.NotImplementedException;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.SetNode;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How an XStore's or a ModelJoin's condition reads the instances of its ends, where an end is a relation-function
 * set (or a table-backed set's column view): {@code $this.p} is the column of the end's row the set binds
 * {@code p} to. The condition stays as it was written; this is the view of each of its variables
 * ({@link SetNode.View}), every property the condition reads from it stated. A [1]-DECLARED property is read trusted
 * to one — the column view types [0..1] (physical nullability) and would summon comparison guards the engine never
 * spells (the multiplicity-masking trap, 4th sighting).
 */
final class RelationReads {

    private RelationReads() {
    }

    /** The view of {@code read}'s variable {@code var}: {@code row}, a row of the set {@code rf}. {@code nested}:
     *  the ends a join put beside the row, by the property that leads to each, with the column of each of their
     *  properties (a ModelJoin's nested hops); null where there is none. */
    static SetNode.View view(String var, SetNode row, ClassMapping.RelationFunction rf, String assocName,
            ResolvedMapping md, @com.legend.base.Nullable Map<String, Map<String, String>> nested,
            @com.legend.base.Nullable ModelBuilder model, ValueSpecification read) {
        return new Reader(var, row, rf, assocName, md, nested == null ? Map.of() : nested, model)
                .view(var, read, 0);
    }

    /** The reads of one row. {@code shown}: the variable the condition names the row by, as a refusal says it. */
    private record Reader(String shown, SetNode row, ClassMapping.RelationFunction rf, String assocName,
            ResolvedMapping md, Map<String, Map<String, String>> nested,
            @com.legend.base.Nullable ModelBuilder model) {

        /** The view of {@code read}'s variable {@code var}. {@code derivedDepth}: how many derived properties'
         *  bodies enclose {@code read}; a self-referential derived property runs out of depth and meets the loud
         *  wall. */
        SetNode.View view(String var, ValueSpecification read, int derivedDepth) {
            Map<String, SetNode> reads = new LinkedHashMap<>();
            Map<String, Map<String, SetNode>> slots = new LinkedHashMap<>();
            collect(read, var, derivedDepth, reads, slots);
            Map<String, SetNode.View> through = new LinkedHashMap<>();
            slots.forEach((slot, leaves) ->
                    through.put(slot, new SetNode.View(new SetNode.Read(row, slot), false, leaves, Map.of())));
            return new SetNode.View(row, false, reads, through);
        }

        private void collect(ValueSpecification v, String var, int derivedDepth, Map<String, SetNode> reads,
                Map<String, Map<String, SetNode>> slots) {
            // a NESTED hop: $end.assocProp.leaf is the nested end's column on the END's composite row, read
            // through the slot the join put there ($row.<navSlot>.<COL>), typed and demanded by the stock
            // navigate-step machinery
            if (v instanceof AppliedProperty leaf && leaf.receiver() instanceof AppliedProperty mid
                    && mid.receiver() instanceof Variable of && of.name().equals(var)
                    && nested.containsKey(mid.property())) {
                String col = java.util.Objects.requireNonNull(nested.get(mid.property())).get(leaf.property());
                if (col == null) {
                    throw new NotImplementedException(
                            "association '" + assocName + "': $" + shown
                            + "." + mid.property() + "." + leaf.property()
                            + " has no column binding on the nested Relation"
                            + " mapping (mapping=" + md.qualifiedName() + ")");
                }
                slots.computeIfAbsent(mid.property(), slot -> new LinkedHashMap<>()).put(leaf.property(),
                        new SetNode.Read(new SetNode.Read(row, mid.property()), col));
                return;
            }
            if (v instanceof AppliedProperty ap && ap.receiver() instanceof Variable of && of.name().equals(var)) {
                if (!reads.containsKey(ap.property())) {
                    reads.put(ap.property(), read(ap.property(), derivedDepth));
                }
                return;
            }
            for (ValueSpecification child : v.children()) {
                collect(child, var, derivedDepth, reads, slots);
            }
        }

        private SetNode read(String property, int derivedDepth) {
            for (ClassMapping.RelationFunction.Col c : rf.columns()) {
                if (c.property().equals(property) && c.column() != null) {
                    SetNode read = new SetNode.Read(row, c.column());
                    // conform-by-emission: a [1]-DECLARED property reads
                    // through toOne — the column view types [0..1]
                    // (physical nullability) and would summon comparison
                    // guards the engine never spells (masking trap #4)
                    ClassDefinition rcd = model == null ? null
                            : model.knowledge().hierarchyClass(rf.className()).orElseThrow(() -> new IllegalStateException("F7.8: class unresolved at RelationReads#1 (this default NEVER fired on the corpus census; a miss here is a real model gap): " + rf.className()));
                    return model != null && rcd != null && Multiplicity.Concrete.PURE_ONE.equals(
                            model.knowledge().propertyMultiplicity(rcd, property)) ? new SetNode.Trusted(read) : read;
                }
            }
            // an EXPRESSION-bodied binding (prop: $src.COL + 1 / 'lit') is read as it was written, $src this
            // row; the plain-column branch above stays first (a $src.COL spelling carries BOTH fields and the
            // column read is the proven path)
            for (ClassMapping.RelationFunction.Col c : rf.columns()) {
                if (c.property().equals(property) && c.expr() != null) {
                    return new SetNode.Pure(c.expr(), Map.of("src", new SetNode.View(row)));
                }
            }
            // DERIVED (qualified) property read in a join condition (ledger cluster 51): the engine inlines the
            // qualifier body into the condition — its body is read with $this this row, its own reads taking
            // the plain-column arm above. Depth-guarded: a self-referential derived property falls through to
            // the loud wall below.
            if (model != null && derivedDepth < 16) {
                ClassDefinition dcd =
                        model.knowledge().hierarchyClass(rf.className()).orElseThrow(() -> new IllegalStateException("F7.8: class unresolved at RelationReads#2 (this default NEVER fired on the corpus census; a miss here is a real model gap): " + rf.className()));
                com.legend.protocol.DerivedPropertyDefinition dp = model.knowledge().derivedInline(dcd, property);
                if (dp != null) {
                    ValueSpecification body = dp.expression().get(0);
                    return new SetNode.Pure(body, Map.of("this", view("this", body, derivedDepth + 1)));
                }
            }
            throw new NotImplementedException(
                    "association '" + assocName + "': $" + shown + "."
                    + property + " has no column binding on the Relation"
                    + " mapping of '" + rf.className() + "' (mapping="
                    + md.qualifiedName() + ")");
        }
    }
}
