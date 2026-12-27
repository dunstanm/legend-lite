// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder.IndexedJoin;
import com.legend.compiler.spec.BodyBuilder;
import com.legend.model.SetNode;
import com.legend.model.JoinChainElement;
import com.legend.model.PropertyMapping;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
/**
 * Pipeline state: accumulated AST plus aliases for hops that have
 * been emitted. Each alias corresponds to a sub-row (clean
 * {@code join} slot) or a class-instance slot ({@code legacyNavigate}).
 */
final class Pipeline {
    SetNode expr;
    final Map<String, String> aliasToTargetTable = new LinkedHashMap<>();
    final Set<String> classSlots = new HashSet<>();
    /** The slot of each physical sub-row hop: chains that begin with the same joins share their hops, and a chain is
     *  read back through the joins it takes, however it is spelled ({@link #slotAfter}). */
    final Map<Step, String> slotOfStep = new java.util.HashMap<>();
    /** The chains the expressions over its rows take, as the load step resolved them, by how each is written. */
    private final Map<Written, ResolvedSet.Chain> navigated = new java.util.HashMap<>();
    /** The join of each physical sub-row slot. */
    final Map<String, JoinChainEmission.Joined> joined = new LinkedHashMap<>();
    /** Class-typed navigate slots: property name -> MINTED alias (differs
     * when the property name collides with a physical main-table column
     * — the milestoningmap 'exchange' case). */
    final Map<String, String> navSlotByProp = new LinkedHashMap<>();
    /** The main table's columns the properties' joins start from: a {@code ~distinct} set is distinct by them too. */
    final Set<String> joinKeys = new java.util.LinkedHashSet<>();
    /** The values a {@code ~distinct} set's rows are distinct by: a line's computed value, by the line, in the column
     *  it is computed into beneath the distinct. */
    final Map<PropertyMapping, String> distinctValues = new java.util.IdentityHashMap<>();
    /** What lite cannot write of a line's own part of the pipeline: its value is refused with it. */
    private final Map<PropertyMapping, com.legend.error.NotImplementedException> unwritten =
            new java.util.IdentityHashMap<>(1);
    /** What lite cannot write of a hop an expression takes: what reads past it is refused with it. */
    private final Map<Step, com.legend.error.NotImplementedException> unreached = new java.util.HashMap<>(0);
    /** Nav-slot OWNER class (property name -> owning class FQN): the
     * collision guards fire only across DIFFERENT owners — same-owner
     * same-name routed siblings dedup into one routed navigate
     * (ledger cluster 66). */
    final Map<String, String> navSlotOwner = new LinkedHashMap<>();
    // Physical (non-class) target tables reached by MORE THAN ONE distinct
    // sub-row slot and which are NOT the main table. A bare column ref to
    // such a table (in a filter/expression/groupBy/column PM) cannot
    // identify which sub-row is meant, so it is left unbound in the row
    // scope and a read fails loudly (see columnRead / translateRelOp)
    // instead of silently resolving to an arbitrary sub-row. Pin the
    // intended sub-row with a join-terminal column (| T.COL) instead.
    final Set<String> ambiguousTables = new HashSet<>();
    /** Of a {@code ~groupBy} set, the name each column of the main table that is a key has in the grouped rows, which its
     *  links navigate; null of any other set. */
    final @com.legend.base.Nullable Map<String, String> groupKeys;
    /** Of a {@code ~groupBy} set, the grouped row's column each property reads
     * ({@link GroupBySynthesis#columnsOf}). */
    final Map<String, String> groupedColumns = new LinkedHashMap<>();
    /** The per-MAPPING ledger this synthesis records into (poisons,
     * mixed unions, key threads, the nullable census) and the graph-wide
     * mapped-class fact it reads — Phase E's own state, stamped on the
     * compiled mapping, never written into the model index. Null on a
     * VIEW pipeline: a view emits physical hops only and records
     * nothing; {@link #ledger()} is loud if that ever changes. */
    private final @com.legend.base.Nullable MappingLedger ledgerOrNull;
    /** The lifted view bodies every hop onto a view reads (E.5, LiftedViews). */
    final LiftedViews views;

    /** A physical hop: the slot it starts from, null for the set's own row, and the join it takes. The join is its
     *  definition itself: two databases may each declare one of the same name, or one that reads alike. */
    record Step(@com.legend.base.Nullable String from, IndexedJoin join) {
        @Override public boolean equals(@com.legend.base.Nullable Object other) {
            return other instanceof Step step && join == step.join && java.util.Objects.equals(from, step.from);
        }

        @Override public int hashCode() {
            return 31 * System.identityHashCode(join) + java.util.Objects.hashCode(from);
        }
    }

    /** A chain as an expression writes it, and the database it is written from. */
    record Written(String db, List<JoinChainElement> hops) {
    }

    /** The section the pipeline's text is written in: the mapping's, or a view's database's. */
    final SynthesizedNames.Section names;

    /** The table or view its rows start from. */
    final StoreRelation main;

    /** What its rows, and all that reads them, are written with. */
    final BodyBuilder b;

    Pipeline(BodyBuilder b, SetNode expr, MappingLedger ledger, LiftedViews views, SynthesizedNames.Section names,
            StoreRelation main, @com.legend.base.Nullable Map<String, String> groupKeys) {
        this(b, expr, ledger, false, views, names, main, groupKeys);
    }

    private Pipeline(BodyBuilder b, SetNode expr, @com.legend.base.Nullable MappingLedger ledger,
            boolean view, LiftedViews views, SynthesizedNames.Section names, StoreRelation main,
            @com.legend.base.Nullable Map<String, String> groupKeys) {
        this.b = b;
        this.groupKeys = groupKeys;
        this.expr = expr;
        this.main = main;
        this.ledgerOrNull = view ? null : java.util.Objects.requireNonNull(ledger, "ledger");
        this.views = java.util.Objects.requireNonNull(views, "views");
        this.names = java.util.Objects.requireNonNull(names, "names");
    }

    /** A VIEW's relation pipeline: physical hops only, no ledger. */
    static Pipeline forView(BodyBuilder b, SetNode expr, LiftedViews views, StoreRelation root) {
        return new Pipeline(b, expr, null, true, views, views.names(root.db()), root, null);
    }

    /** An expression over the rows takes {@code chain}, and is translated after this. The chain is not carried for it:
     *  one whose joins no other carries is a gap where the expression reads it. */
    void navigates(ResolvedSet.Chain chain) {
        navigated.merge(written(chain), chain, (one, other) -> one.end() != null ? one : other);
    }

    /** Line {@code pm}'s own part of the pipeline is one lite cannot write. */
    void unwritten(PropertyMapping pm, com.legend.error.NotImplementedException gap) {
        unwritten.putIfAbsent(pm, gap);
    }

    /** What lite could not write of line {@code pm}'s own part of the pipeline; null where it wrote it. */
    @com.legend.base.Nullable com.legend.error.NotImplementedException gapOf(PropertyMapping pm) {
        return unwritten.isEmpty() ? null : unwritten.get(pm);
    }

    /** An expression over the rows takes {@code chain}, whose first hop that has no slot is one lite cannot write. */
    void unreached(ResolvedSet.Chain chain, com.legend.error.NotImplementedException gap) {
        navigates(chain);
        String slot = null;
        for (IndexedJoin join : chain.joins()) {
            Step step = new Step(slot, join);
            slot = slotOfStep.get(step);
            if (slot == null) {
                unreached.putIfAbsent(step, gap);
                return;
            }
        }
    }

    private static Written written(ResolvedSet.Chain chain) {
        return new Written(java.util.Objects.requireNonNull(chain.db(), "a chain over the pipeline's rows"),
                chain.written());
    }

    /** Takes back what was written since the pipeline was {@code before} and had {@code slots} slots. */
    void withdraw(SetNode before, int slots) {
        expr = before;
        for (String slot : List.copyOf(aliasToTargetTable.keySet()).subList(slots, aliasToTargetTable.size())) {
            aliasToTargetTable.remove(slot);
            classSlots.remove(slot);
            joined.remove(slot);
            slotOfStep.values().remove(slot);
        }
    }

    /**
     * The slot of the {@code hops}-th hop of {@code chain}, read back through the joins it takes, so that one chain
     * has one slot however it is spelled (a view leaves its own database out of its expressions, a line names it).
     * A chain that was never carried is loud: read by its name it would bind another chain's slot. One that stops at
     * a hop lite cannot write is refused with that hop's reason.
     */
    String slotAfter(ResolvedSet.Chain chain, int hops) {
        String slot = null;
        for (int at = 0; at < hops; at++) {
            Step step = at < chain.joins().size() ? new Step(slot, chain.joins().get(at)) : null;
            slot = step == null ? null : slotOfStep.get(step);
            if (slot == null) {
                com.legend.error.NotImplementedException gap = step == null ? null : unreached.get(step);
                throw gap != null ? gap : notHoisted(chain.written());
            }
        }
        return java.util.Objects.requireNonNull(slot, "a chain has a hop");
    }

    private static com.legend.error.NotImplementedException notHoisted(List<JoinChainElement> chain) {
        return new com.legend.error.NotImplementedException("join chain " + chain.stream()
                .map(JoinChainElement::joinName).toList()
                + " was never emitted on this pipeline — the expression"
                + " navigates a join that was not hoisted as a slot");
    }

    MappingLedger ledger() {
        if (ledgerOrNull == null) {
            throw new IllegalStateException(
                    "a view pipeline carries no mapping ledger (it emits physical hops only)");
        }
        return ledgerOrNull;
    }

    /**
     * What an expression over one of these rows is written by: it reads the main table from the row, and a table a
     * join carries from the join's slot. As the rows are now: what is joined later is not in its reach.
     */
    java.util.function.Function<SetNode, RelOpTranslator> reading() {
        Map<String, String> slots = slotOfTable();
        return row -> {
            Map<String, SetNode> tables = new LinkedHashMap<>();
            tables.put(main.table(), row);
            slots.forEach((table, slot) -> tables.putIfAbsent(table, b.read(row, slot)));
            return new RelOpTranslator(b, tables, null, row, view());
        };
    }

    /** {@link #reading}, of the row {@code row}. */
    RelOpTranslator over(SetNode row) {
        return reading().apply(row);
    }

    /** The same of the condition of a filter through joins: {@code found}, the row the last of them found, is
     *  {@code of}'s row, and what the condition calls its target. */
    RelOpTranslator over(SetNode row, String of, SetNode found) {
        Map<String, SetNode> tables = new LinkedHashMap<>();
        tables.put(of, found);
        tables.putIfAbsent(main.table(), row);
        slotOfTable().forEach((table, slot) -> tables.putIfAbsent(table, b.read(row, slot)));
        return new RelOpTranslator(b, tables, found, row, view());
    }

    /** The slot each joined table is read from by its plain name; one that several joins reach has none, and is
     *  recorded, so a read of it fails and picks no join's row. */
    private Map<String, String> slotOfTable() {
        Map<String, Integer> times = new java.util.HashMap<>();
        aliasToTargetTable.forEach((slot, table) -> {
            if (!classSlots.contains(slot)) {
                times.merge(table, 1, Integer::sum);
            }
        });
        Map<String, String> slots = new LinkedHashMap<>();
        aliasToTargetTable.forEach((slot, table) -> {
            if (classSlots.contains(slot)) {
                return;
            }
            // the main table is the row's, whatever joins reach it again
            if (!table.equals(main.table()) && java.util.Objects.requireNonNull(times.get(table)) > 1) {
                ambiguousTables.add(table);
            } else {
                slots.putIfAbsent(table, slot);
            }
        });
        return slots;
    }

    /** The translator-facing view of this pipeline (seam b). */
    RelOpTranslator.PipelineView view() {
        return new RelOpTranslator.PipelineView() {
            @Override public Set<String> ambiguousTables() {
                return ambiguousTables;
            }
            @Override public boolean hasSlots() {
                return true;
            }
            @Override public RelOpTranslator.Hoisted hoisted(@com.legend.base.Nullable String db,
                    List<JoinChainElement> chain) {
                ResolvedSet.Chain resolved = java.util.Objects.requireNonNull(
                        navigated.get(new Written(db != null ? db : main.db(), chain)),
                        "a chain an expression takes is resolved at load");
                String slot = slotAfter(resolved, chain.size());
                return new RelOpTranslator.Hoisted(slot, java.util.Objects.requireNonNull(
                        aliasToTargetTable.get(slot), "a slot reads a table"), resolved.end());
            }
            @Override public boolean expandsMapping() {
                // a mapping's pipeline carries its ledger; a view's (the lift, E.5) none
                return ledgerOrNull != null;
            }
            @Override public SynthesizedNames.Section names() {
                return names;
            }
        };
    }
}
