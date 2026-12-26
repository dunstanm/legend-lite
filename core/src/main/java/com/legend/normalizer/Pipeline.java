// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.model.DatabaseDefinition;
import com.legend.model.JoinChainElement;
import com.legend.model.PropertyMapping;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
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
     *  read back through the joins it takes, however it is spelled ({@link JoinChainEmission#slotFor}). */
    final Map<Step, String> slotOfStep = new java.util.HashMap<>();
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
    /** Routed class-typed navigations: property -> per-PM route entries
     * (target union-member ordinal + join), classified from each PM's
     * OWN {@code Join.targetSetId} (audit 11: the name-keyed map lost
     * same-named duplicates). ONE navigate per property emits the OR
     * over ALL entries, each target-side member-suffixed
     * ({@code FirmID_1}) so exactly the routed members' threads match. */
    final Map<String, List<UnionSynthesis.UnionRoute>> unionRoutes = new LinkedHashMap<>();
    /** Routed properties DROPPED from this synthesis (unresolvable or
     * unsupported route shape — reason on the poison ledger). Their PMs
     * emit nothing and bind no field; demand fails loudly. */
    final Set<String> droppedRoutedProps = new HashSet<>();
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
    record Step(@com.legend.base.Nullable String from, DatabaseDefinition.JoinDefinition join) {
        @Override public boolean equals(@com.legend.base.Nullable Object other) {
            return other instanceof Step step && join == step.join && java.util.Objects.equals(from, step.from);
        }

        @Override public int hashCode() {
            return 31 * System.identityHashCode(join) + java.util.Objects.hashCode(from);
        }
    }

    /** The section the pipeline's text is written in: the mapping's, or a view's database's. */
    final SynthesizedNames.Section names;

    final ModelBuilder model;
    /** The database a chain that names none is written from: the main table's. */
    final String mainDb;

    Pipeline(SetNode expr, MappingLedger ledger, LiftedViews views, SynthesizedNames.Section names, String mainDb,
            ModelBuilder model) {
        this(expr, ledger, false, views, names, mainDb, model);
    }

    private Pipeline(SetNode expr, @com.legend.base.Nullable MappingLedger ledger,
            boolean view, LiftedViews views, SynthesizedNames.Section names, String mainDb, ModelBuilder model) {
        this.expr = expr;
        this.mainDb = mainDb;
        this.model = model;
        this.ledgerOrNull = view ? null : java.util.Objects.requireNonNull(ledger, "ledger");
        this.views = java.util.Objects.requireNonNull(views, "views");
        this.names = java.util.Objects.requireNonNull(names, "names");
    }

    /** A VIEW's relation pipeline: physical hops only, no ledger. */
    static Pipeline forView(SetNode expr, LiftedViews views, String db, ModelBuilder model) {
        return new Pipeline(expr, null, true, views, views.names(db), db, model);
    }

    MappingLedger ledger() {
        if (ledgerOrNull == null) {
            throw new IllegalStateException(
                    "a view pipeline carries no mapping ledger (it emits physical hops only)");
        }
        return ledgerOrNull;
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
            @Override public String slotFor(@com.legend.base.Nullable String db, List<JoinChainElement> chain) {
                return JoinChainEmission.slotFor(Pipeline.this, db, chain);
            }
            @Override public @com.legend.base.Nullable String targetTable(
                    @com.legend.base.Nullable String alias) {
                return aliasToTargetTable.get(alias);
            }
            @Override public boolean targetHasColumn(
                    @com.legend.base.Nullable String alias, String column) {
                Predicate<String> has = aliasToTargetHasColumn.get(alias);
                return has != null && has.test(column);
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

    /** Whether each hoisted chain slot's TARGET relation (table or view) declares a column of a name, recorded
     * beside {@link #aliasToTargetTable} — the terminal-column rebase asks it. */
    final Map<String, Predicate<String>> aliasToTargetHasColumn = new LinkedHashMap<>();
}
