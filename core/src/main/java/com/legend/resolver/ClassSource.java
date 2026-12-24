package com.legend.resolver;

import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedSpec;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
/**
 * The resolver's view of one (mapping, class) pair &mdash; the synthesized
 * mapping body split at its {@code map(row|^Class(...))} terminal:
 *
 * <pre>
 *   tableReference -&gt; [joinslots] -&gt; [~filter] -&gt; [~groupBy/~distinct]   = pipeline
 *   map(row | ^Class(prop = expr, ...))                                  = rowVar + bindings
 * </pre>
 *
 * The binding table is the map-terminal invariant's currency: every
 * relation-returning consumer resolves {@code $p.prop} to
 * {@code bindings.get(prop)} (a typed expression over {@link #rowVar},
 * {@code toOne} wrappers explicit per H1's emission), and the terminal
 * itself never survives into relation-shaped output.
 *
 * <p>IMMUTABLE and memoized per (mapping, class) &mdash; shared node objects
 * are safe (typed records are immutable; the lowerer allocates aliases per
 * occurrence); only {@link #rowVar}-bearing expressions are freshened per
 * instantiation by the substitution engine.
 *
 * @param mappingFqn the mapping this extraction was resolved against
 * @param classFqn   the mapped class
 * @param setId      the set's effective id ({@code SetId}), or null for a source no binding gives (a JSON frame)
 * @param pipeline   the relation pipeline (body minus the map terminal) —
 *                   mapping ~filter / joinslots / groupBy / distinct intact
 * @param rowVar     the map lambda's row parameter name
 * @param bindings   property name &rarr; the {@code ^Class} value expression
 *                   (LinkedHashMap: declaration order is load-bearing); a
 *                   {@code TypedRefusal} for a property that cannot be read
 * @param rowType    the pipeline's output row schema
 * @param context    what it was read in: the mapping and runtime, the chain,
 *                   the JSON connections, and the constructed tree whose
 *                   instances it reads as inline rows. Every navigation
 *                   target, subtype cast and association join fetched FOR
 *                   this source is read in it too: read outside it, a target
 *                   would come from other data than its source does
 */
public record ClassSource(
        String mappingFqn,
        String classFqn,
        @com.legend.base.Nullable String setId,
        TypedSpec pipeline,
        String rowVar,
        Map<String, TypedSpec> bindings,
        Type.RelationType rowType,
        String composedPrefix,
        @com.legend.base.Nullable String castGate,
        StoreResolver.Context context) {

    /** The setId of a resolver-built UNION source (an operation-set union
     * synthesized here over its members, or a concatenated-navigation
     * union head). */
    public static final String UNION_SET_ID = "union";

    public ClassSource {
        bindings = Collections.unmodifiableMap(new LinkedHashMap<>(bindings));
    }

    /** The chain was ->cast(@gate) over a PARTIAL-membership row: reads
     * of the gate class's own properties route through the row's subtype
     * columns, witness-gated (the value-position cast rule); rows that
     * do not conform were made to RAISE by the chain's gate filter. */
    public ClassSource withCastGate(@com.legend.base.Nullable String gate) {
        return new ClassSource(mappingFqn, classFqn, setId, pipeline, rowVar,
                bindings, rowType, composedPrefix, gate, context);
    }

    /** A FLATTENED (re-rooted) source: this class's own physical columns
     * ride the composed row under {@code prefix} — a chained association
     * hop's column-space condition re-points its parent reads through it
     * (the depth leg, 2026-09-02). Empty on a root source. */
    public ClassSource withComposedPrefix(String prefix) {
        return new ClassSource(mappingFqn, classFqn, setId, pipeline, rowVar,
                bindings, rowType, prefix, castGate, context);
    }

    /** A source with no composed prefix and no cast gate. */
    ClassSource(String mappingFqn, String classFqn,
            @com.legend.base.Nullable String setId,
            TypedSpec pipeline, String rowVar,
            Map<String, TypedSpec> bindings, Type.RelationType rowType,
            StoreResolver.Context context) {
        this(mappingFqn, classFqn, setId, pipeline, rowVar, bindings,
                rowType, "", null, context);
    }
}
