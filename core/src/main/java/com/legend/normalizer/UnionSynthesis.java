// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.model.SetNode;
import com.legend.compiler.spec.SetNodes;
import com.legend.builtin.Pure;
import com.legend.compiler.ModelBuilder;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.protocol.TypeExpression;
import com.legend.model.ClassDefinition;
import com.legend.model.ClassMapping;
import com.legend.model.DatabaseDefinition;
import com.legend.model.LegacyMappingDefinition;
import com.legend.model.PropertyMapping;
import com.legend.model.RelationalOperation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** An operation set's function, a union's or an inheritance's, and the member sets it stacks. */
final class UnionSynthesis {

    private UnionSynthesis() {}

    /** THE STACK (legacy routes as composition, design §9/§11): an
     * operation's function is its members' functions concatenated —
     * {@code m1() -> concatenate(m2()) -> …} in member order, nothing else.
     * The query side builds the union from the arms (ClassSources' stack
     * builder); the normalizer publishes nothing about them. */
    static SetNode stackBody(ClassMapping operation, List<NamedSet> members, MappingLedger ledger) {
        SetNode out = null;
        List<String> ids = new ArrayList<>(members.size());
        for (NamedSet m : members) {
            SetNode call = SetNodes.exact(m.function(), List.of());
            out = out == null ? call : SetNodes.platform("concatenate", List.of(out, call));
            ids.add(m.id());
        }
        // the arms as a FACT beside the body (the binding's memberSetIds)
        ledger.operationMembers.put(ResolvedMapping.idOf(operation), List.copyOf(ids));
        return java.util.Objects.requireNonNull(out, "an operation with no members");
    }

    /** Extends-merge identity: (property name, route) — per-set duplicates
     * of a routed property are distinct mappings. */
    static String pmIdentity(PropertyMapping pm) {
        return pm.propertyName() + ' '
                + (pm instanceof PropertyMapping.Join j
                        && j.targetSetId() != null ? j.targetSetId() : "");
    }

    /** Routed (set-pinned) Join PMs, DESCENDING into embedded bodies with
     * the owner class threaded (ledger cluster 66). ONE owner per property name so
     * the route's target class resolves against the EMBEDDED class: the
     * routes of a class mapping are keyed by property name, so the same
     * name routed under two owners has no place in this synthesis — it is
     * loud ({@link #recordOwner}), never first-owner-wins. */
    static void collectRoutedJoins(List<PropertyMapping> pms,
            String ownerCls, ResolvedMapping md, ModelBuilder model,
            Map<String, List<PropertyMapping.Join>> routedByProp,
            Map<String, String> ownerByProp) {
        collectRoutedJoins(pms, ownerCls, md, model, routedByProp, ownerByProp, new LinkedHashSet<>());
    }

    /** {@code splicing}: the Inline embedded
     * set ids being descended right now — the one way this walk can recurse (set a splices set b splices
     * set a); re-entry is a model error, never a StackOverflowError
     * (audit 2026-09-15 P0-3). */
    private static void collectRoutedJoins(List<PropertyMapping> pms,
            String ownerCls, ResolvedMapping md, ModelBuilder model,
            Map<String, List<PropertyMapping.Join>> routedByProp,
            Map<String, String> ownerByProp, Set<String> splicing) {
        for (PropertyMapping pm : pms) {
            switch (pm) {
                case PropertyMapping.Join j when j.targetSetId() != null -> {
                    routedByProp.computeIfAbsent(j.propertyName(),
                            k -> new ArrayList<>()).add(j);
                    recordOwner(ownerByProp, j.propertyName(), ownerCls, md);
                }
                case PropertyMapping.Embedded emb -> {
                    String inner = embeddedOwner(ownerCls,
                            emb.propertyName(), model);
                    if (inner != null) {
                        collectRoutedJoins(emb.propertyMappings(), inner,
                                md, model, routedByProp, ownerByProp, splicing);
                    }
                }
                case PropertyMapping.OtherwiseEmbedded oe -> {
                    // the fallback join is a pinned route of the property
                    if (oe.fallback() instanceof PropertyMapping.Join fj) {
                        String pin = fj.targetSetId() != null ? fj.targetSetId()
                                : oe.fallbackSetId();
                        routedByProp.computeIfAbsent(oe.propertyName(),
                                k -> new ArrayList<>()).add(new PropertyMapping.Join(
                                        oe.propertyName(), fj.database(), fj.joins(), pin));
                        recordOwner(ownerByProp, oe.propertyName(), ownerCls, md);
                    }
                    String inner = embeddedOwner(ownerCls,
                            oe.propertyName(), model);
                    if (inner != null) {
                        collectRoutedJoins(oe.embedded(), inner, md, model,
                                routedByProp, ownerByProp, splicing);
                    }
                }
                case PropertyMapping.InlineEmbedded ie -> {
                    if (!splicing.add(ie.setId())) {
                        throw new ModelException(LegendCompileException.Phase.NORMALIZE,
                                "Cycle materializing Inline embedded set '" + ie.setId()
                              + "' via '" + ie.propertyName() + "' on '" + ownerCls
                              + "': the splice chain " + splicing + " returns to it; mapping="
                              + md.qualifiedName());
                    }
                    try {
                        for (ClassMapping cm : md.classMappings()) {
                            if (cm instanceof ClassMapping.Relational r2
                                    && java.util.Objects.equals(
                                            ResolvedMapping.idOf(r2),
                                            ie.setId())) {
                                collectRoutedJoins(r2.propertyMappings(),
                                        r2.className(), md, model,
                                        routedByProp, ownerByProp, splicing);
                                break;
                            }
                        }
                    } finally {
                        splicing.remove(ie.setId());
                    }
                }
                case PropertyMapping.LocalProperty lp ->
                        collectRoutedJoins(List.of(lp.body()), ownerCls,
                                md, model, routedByProp, ownerByProp, splicing);
                default -> {
                }
            }
        }
    }

    /** The owner class a routed property name resolves against — a fact
     * with ONE value per name in a class mapping's collection. A second,
     * different owner (the same property name routed at the top and inside
     * an embedded block of another class) is a shape this synthesis does
     * not key: a model error, walled with its reason in a module build and
     * thrown in a strict one — never the first owner seen. */
    private static void recordOwner(Map<String, String> ownerByProp, String prop,
            String ownerCls, ResolvedMapping md) {
        String prior = ownerByProp.get(prop);
        if (prior == null) {
            ownerByProp.put(prop, ownerCls);
        } else if (!prior.equals(ownerCls)) {
            // a gap of lite's, refused when a query needs it (the normalizer on demand, 2026-12-16)
            throw new NotImplementedException(routedUnderTwoOwners(prop, prior, ownerCls, md.qualifiedName()));
        }
    }

    static String routedUnderTwoOwners(String prop, String prior, String ownerCls, String mapping) {
        return "property '" + prop + "' is routed under two owners, '" + prior
                + "' and '" + ownerCls + "', in one class mapping; routes are keyed"
                + " by property name, so the mapping cannot be normalized; mapping=" + mapping;
    }

    private static @com.legend.base.Nullable String embeddedOwner(String ownerCls,
            String prop, ModelBuilder model) {
        ClassDefinition oc = MissProbe.knownMiss(model.knowledge().hierarchyClass(ownerCls));
        TypeExpression pt = oc == null ? null
                : model.knowledge().propertyType(oc, prop);
        return pt instanceof TypeExpression.NameRef nr
                && model.knowledge().hierarchyClass(nr.name()).isPresent() ? nr.name() : null;
    }

    /** The class line {@code at}'s property is declared to hold, where the model has it; else null. */
    static @com.legend.base.Nullable String classOf(@com.legend.base.Nullable Declared declared, int at,
            ModelBuilder model) {
        return declared != null && declared.type(at) instanceof TypeExpression.NameRef nr
                && model.knowledge().hierarchyClass(nr.name()).isPresent() ? nr.name() : null;
    }

    /** Whether {@code line} goes to the root set of {@code target}: the set it names, else the one of the default id,
     *  else, where the mapping has none, the root itself. */
    static boolean toRootOf(ResolvedMapping md, String target, PropertyMapping.Join line) {
        ClassMapping set = md.set(line.targetSetId() != null ? line.targetSetId()
                : com.legend.model.SetId.defaultFor(target));
        return set == null ? line.targetSetId() == null && md.roots().get(target) != null
                : set.className().equals(target) && md.isRootOrSole(set);
    }

    /**
     * The member sets of {@code u}, resolved by set id across includes: each maps the operation's class or a
     * subclass (a stray id landing on an unrelated class with coincidental property names would union unrelated
     * rows), which is refused. A member the expansion cannot stack yet (a Pure set's mixed-kind union, a missing
     * set) is a gap of lite's, and ends the members found.
     */
    static Members membersOf(ResolvedMapping md, ClassMapping.Union u, ModelBuilder model) {
        List<NamedSet> members = new ArrayList<>(u.memberSetIds().size());
        for (String setId : u.memberSetIds()) {
            ClassMapping member = md.set(setId);
            if (!(member instanceof ClassMapping.Relational) && !(member instanceof ClassMapping.RelationFunction)) {
                if (member instanceof ClassMapping.Pure) {
                    // a Pure member's relation exists only at resolve time: the member list is kept for the
                    // resolver's arms, and the class's function withheld (docs/XSTORE_LEG.md, route b)
                    return Members.gap("Operation union member set '" + setId + "' of class '"
                          + u.className() + "' is a Pure (M2M) set \u2014 the mixed-kind"
                          + " union extent synthesizes at the resolver; mapping="
                          + md.qualifiedName(), true);
                }
                return Members.gap("Operation union member set '" + setId + "' of class '"
                      + u.className() + "' is " + (member == null ? "missing"
                              : "not a Relational or Relation(~func) set")
                      + "; mapping=" + md.qualifiedName(), false);
            }
            if (!model.knowledge().isSubtype(member.className(), u.className())) {
                throw MappingReferences.refused(MappingReferences.unionMemberUnrelated(setId,
                        member.className(), u.className(), md.qualifiedName()));
            }
            members.add(NamedSet.seen(member, md));
        }
        return Members.of(members);
    }

    /**
     * The member sets of an operation set as its mapping sees them, found where the mapping's record is written
     * and read where its function and the routes to it are. {@code gap}: why lite cannot stack them yet, the
     * members as far as they were found; {@code mixed}: the member it stops at is a Pure set.
     */
    record Members(List<NamedSet> sets, List<String> ids, @com.legend.base.Nullable String gap, boolean mixed)
            implements Resolved {

        static Members of(List<NamedSet> sets) {
            List<String> ids = new ArrayList<>(sets.size());
            for (NamedSet set : sets) {
                ids.add(set.id());
            }
            return new Members(List.copyOf(sets), ids, null, false);
        }

        static Members gap(String gap, boolean mixed) {
            return new Members(List.of(), List.of(), gap, mixed);
        }

        /** The members, each of which can be stacked; lite's gap where one cannot. */
        List<NamedSet> stacked() {
            if (gap != null) {
                throw new NotImplementedException(gap);
            }
            return sets;
        }
    }

    /**
     * An Operation UNION class mapping: the extent is UNION ALL of the
     * member sets. Each member synthesizes its own pipeline+fields; the
     * SHARED SCALAR properties (declared type not a model class) project to
     * property-named columns, the projections concatenate, and one map
     * terminal reads the aligned row. Properties outside the shared set are
     * absent from the binding table — demanding one is loud downstream.
     */
    static SetNode synthUnion(ResolvedMapping md,
                                                ClassMapping.Union u,
                                                ModelBuilder model,
                                                MappingLedger ledger) {
        if (u.memberSetIds().isEmpty()) {
            throw new NotImplementedException(
                    "Operation union with no member sets; class="
                  + u.className() + ", mapping=" + md.qualifiedName());
        }
        Members found = md.members(u);
        if (found.mixed()) {
            ledger.mixedUnions.put(u.className(), List.copyOf(u.memberSetIds()));
        }
        List<NamedSet> members = found.stacked();
        recordKeyThreads(u.className(), members, model, ledger);
        return stackBody(u, members, ledger);
    }

    /**
     * Inheritance Operation: the extent is the UNION of every Relational
     * set mapped for the class's SUBCLASSES (transitively; nested
     * union/inheritance operations expand to their concrete members).
     * Queries on the base class can only touch base-class-typed properties,
     * so the shared-property projection over the base owner is exactly the
     * engine's router semantics.
     */
    static com.legend.model.FunctionBody synthInheritance(ResolvedMapping md,
            ClassMapping.Inheritance ih, ModelBuilder model, MappingLedger ledger) {
        // ENGINE ALGORITHM (router_operations.pure getMappedLeafTypes) —
        // the ordered member enumeration is SHARED with route
        // classification (inheritanceMembers): ordinal alignment by
        // construction.
        List<NamedSet> members = md.members(ih).stacked();
        if (members.isEmpty()) {
            throw new NotImplementedException(
                    "inheritance Operation for '" + ih.className()
                    + "' finds no mapped subclass sets; mapping="
                    + md.qualifiedName());
        }
        if (members.size() == 1) {
            // the sole member's own synthesis is the class's function (no
            // stack); the fact names the one arm
            NamedSet sole = members.get(0);
            ledger.operationMembers.put(ResolvedMapping.idOf(ih), List.of(sole.id()));
            return MappingNormalizer.synthRelational(md, (ClassMapping.Relational) sole.set(), model, ledger);
        }
        // a SINGLE-TABLE hierarchy (every member over one bare table) is
        // the same stack: the builder reads the arms' shared table and
        // scans it once (StackBuilder.collapsedTable) — no policy here
        recordKeyThreads(ih.className(), members, model, ledger);
        return new com.legend.model.NodeBody(stackBody(ih, members, ledger));
    }

    /** The member sets of the inheritance operation {@code ih} as {@code md} sees them, or lite's gap. */
    static Members membersOf(ResolvedMapping md, ClassMapping.Inheritance ih, ModelBuilder model) {
        try {
            return Members.of(inheritanceMembers(md, ih, model).stream().map(set -> NamedSet.seen(set, md)).toList());
        } catch (NotImplementedException gap) {
            return Members.gap(String.valueOf(gap.getMessage()), false);
        }
    }

    /**
     * The ORDERED member Relational sets of an inheritance op — ONE
     * enumeration shared by {@link #synthInheritance} (concatenate thread
     * order) and route classification (ordinal computation), so the
     * ordinals align BY CONSTRUCTION (misalignment = silently wrong rows).
     */
    private static List<ClassMapping.Relational> inheritanceMembers(
            ResolvedMapping md, ClassMapping.Inheritance ih,
            ModelBuilder model) {
        LinkedHashSet<ClassMapping> chosen = new LinkedHashSet<>();
        collectInheritanceMembers(md, ih.className(), model, chosen);
        List<ClassMapping.Relational> members = new ArrayList<>();
        for (ClassMapping cm : chosen) {
            switch (cm) {
                case ClassMapping.Relational mr -> members.add(mr);
                case ClassMapping.Union u2 -> {
                    for (String setId : u2.memberSetIds()) {
                        if (md.set(setId) instanceof ClassMapping.Relational mr2) {
                            members.add(mr2);
                        } else {
                            throw new NotImplementedException(
                                    "inheritance member union set '" + setId
                                    + "' is not a Relational set; mapping="
                                    + md.qualifiedName());
                        }
                    }
                }
                default -> throw new NotImplementedException(
                        "inheritance Operation member for '" + cm.className()
                        + "' is a " + cm.getClass().getSimpleName()
                        + " mapping — not supported yet; mapping="
                        + md.qualifiedName());
            }
        }
        return members;
    }

    /** The engine's leaf-most-root member selection for an inheritance op. */
    static void collectInheritanceMembers(ResolvedMapping md,
            String base, ModelBuilder model, Set<ClassMapping> chosen) {
        // ROOT class mapping per class, includes first (own definitions win)
        Map<String, ClassMapping> rootByClass = new LinkedHashMap<>();
        rootByClass.putAll(md.roots());
        // strict specializations of base, and their leaves — over the
        // WHOLE class universe (user classes AND the native catalog: a
        // mapped metaclass's subclasses are natives; engine
        // getMappedLeafTypes walks every class)
        // the strict subtree of base off the two DIRECT subclass indexes
        // (model + native catalog, each built once); then the universe
        // order (model classes, then natives — the member order the
        // rosters pin) restricted to it. Was: isSubclassOf per universe
        // class per call — 45% of the metamodel's 22ms normalization.
        java.util.Set<String> subtree = model.knowledge().subtree(base);
        List<String> subs = new ArrayList<>();
        model.classes().forEach(cd -> {
            if (subtree.contains(cd.qualifiedName())) {
                subs.add(cd.qualifiedName());
            }
        });
        for (ClassDefinition nc : com.legend.builtin.Pure.allNativeClasses()) {
            if (subtree.contains(nc.qualifiedName()) && !subs.contains(nc.qualifiedName())) {
                subs.add(nc.qualifiedName());
            }
        }
        // a leaf has no subclass at all (every subclass of a member of the
        // subtree is itself in the subtree)
        List<String> leaves = subs.stream()
                .filter(c -> model.knowledge().directSubtypes(c).isEmpty())
                .toList();
        for (String leaf : leaves) {
            // nearest mapped ancestor at or above the leaf, STRICTLY below base
            ArrayDeque<String> level = new ArrayDeque<>();
            Set<String> seen = new HashSet<>();
            level.add(leaf);
            outer:
            while (!level.isEmpty()) {
                int n = level.size();
                for (int i = 0; i < n; i++) {
                    String c = level.poll();
                    if (!seen.add(c) || c.equals(base)) {
                        continue;
                    }
                    // STRICTLY BELOW base means inside base's subtree: a
                    // multiple-inheritance leaf (EmbeddedSetImplementation
                    // extends InstanceSetImplementation, PropertyMapping)
                    // also climbs its OTHER parent chain, which leaves the
                    // subtree and, meeting another inheritance-mapped
                    // class, recursed back here forever (the generated
                    // prelude's mapping shapes exposed it, 2026-09-04)
                    if (!subtree.contains(c)) {
                        continue;
                    }
                    ClassMapping cm = rootByClass.get(c);
                    if (cm != null) {
                        if (cm instanceof ClassMapping.Inheritance) {
                            collectInheritanceMembers(md, c, model, chosen);
                        } else {
                            chosen.add(cm);
                        }
                        break outer;
                    }
                    ClassDefinition cd = model.knowledge().hierarchyClass(c).orElseThrow(() -> new IllegalStateException("F7.8: class unresolved at UnionSynthesis#3 (this default NEVER fired on the corpus census; a miss here is a real model gap): " + c));
                    if (cd != null) {
                        for (TypeExpression sup : cd.superClasses()) {
                            if (sup instanceof TypeExpression.NameRef nr) {
                                level.add(nr.name());
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * THE TABLE KEY OF A SINGLE-TABLE HIERARCHY IS SHARED: a member's key
     * column that is its main table's sole PRIMARY KEY spells
     * {@code <col>__pk} for EVERY member (never member-suffixed) — the
     * merged scan projects it ONCE, ungated (a primary key names at most
     * its own row, whatever the row's kind), so a routed navigation's
     * per-member disjuncts collapse to one plain equality the database
     * can index (H2 rescanned a CASE-gated, OR-joined UNION extent per
     * outer row — ten typeInference tests at 9–18s, 2026-09-02).
     */
    static final String TABLE_KEY_SUFFIX = "__pk";

    /** The sole PRIMARY KEY column of {@code main}, a member set's main table, else null. */
    private static @com.legend.base.Nullable String tableKey(LegacyMappingDefinition.TableReference main,
            ModelBuilder model) {
        DatabaseDefinition.TableDefinition td = model.knowledge().table(main.database(), main.table()).orElseGet(MissProbe::miss);
        if (td == null) {
            return null;
        }
        String key = null;
        for (DatabaseDefinition.ColumnDefinition c : td.columns()) {
            if (c.primaryKey()) {
                if (key != null) {
                    return null;    // composite key: member-suffixed as before
                }
                key = c.name();
            }
        }
        return key;
    }

    /**
     * PER-ARM inbound mid steps (push-into-arm, engine
     * unionOfViews2/JoinSequenceInProperty behavior): the route's chain
     * walked from the TARGET member's table BACK through the mids (all
     * hops but the FIRST, reversed), each joined inside the member
     * thread. The first hop's condition reads the last mid's row.
     */
    static List<LiftMidStep> inboundArmSteps(ResolvedSet.Chain chain,
            String prop, String memberTable, ResolvedMapping md) {
        List<LiftMidStep> steps = new ArrayList<>();
        String prevTable = memberTable;
        String prevAlias = null;
        for (int h = chain.written().size() - 1; h >= 1; h--) {
            ResolvedSet.Hop mid = chain.hop(h);
            RelationalOperation joined = mid.join().operation();
            String join = mid.written().joinName();
            String midTgt = MappingNormalizer.determineTargetTable(joined, prevTable, join, prop, h,
                    md.qualifiedName());
            SetNode.Row ms = new SetNode.Row("s");
            SetNode.Row mt = new SetNode.Row("t");
            Map<String, SetNode> midScope = new LinkedHashMap<>();
            midScope.put(prevTable, prevAlias == null ? ms
                    : new SetNode.Read(ms, prevAlias));
            if (!midTgt.equals(prevTable)) {
                midScope.put(midTgt, mt);
            }
            SetNode midCond = RelOpTranslator.translate(joined, midScope, mt, null,
                    RelOpTranslator.PipelineView.outside(true, md.names()));
            String midAlias = "nl__" + prop + "__inb__" + join;
            steps.add(new LiftMidStep(midAlias, mid.db(), midTgt,
                    new SetNode.Lambda(List.of(ms, mt),
                            List.of(midCond))));
            prevTable = midTgt;
            prevAlias = midAlias;
        }
        return steps;
    }

    /** One physical MID hop of a CHAINED lift entry, wrapped around the
     * owning member's thread pipeline ({@code join(pipe, ~alias:
     * tableReference, cond)} — engine: mid tables join INSIDE the member
     * thread, 3-sets golden). */
    record LiftMidStep(String alias, String db, String table,
            SetNode.Lambda cond) {
    }

    /**
     * The union's OWN shared table keys (B3.1: decided from the members
     * alone, no inbound scan): members over ONE main table whose sole
     * PRIMARY KEY the threads project once, ungated, as
     * {@code <col>__pk_<table>} (TABLE_KEY_SUFFIX) — the row identity a
     * cast re-root joins on (CastReRoot) and the plain indexable key of a
     * single-table hierarchy. (db, canonical table, key) &rarr; the first
     * member over it.
     */
    private static Map<List<String>, Integer> ownSharedKeys(List<NamedSet> members, ModelBuilder model) {
        Map<List<String>, List<Integer>> byTable = new LinkedHashMap<>();
        for (int o = 0; o < members.size(); o++) {
            LegacyMappingDefinition.TableReference main = members.get(o).main();
            String key = main == null ? null : tableKey(main, model);
            if (main != null && key != null) {
                byTable.computeIfAbsent(List.of(main.database(), MappingNormalizer.canonicalTable(main.table()), key),
                        k -> new ArrayList<>()).add(o);
            }
        }
        Map<List<String>, Integer> out = new LinkedHashMap<>();
        for (var en : byTable.entrySet()) {
            if (en.getValue().size() > 1) {
                out.put(en.getKey(), en.getValue().get(0));
            }
        }
        return out;
    }

    /** The PRE-PASSED records of the closure: a set that extends another
     * navigates with the routes it INHERITED, and names its keys by its
     * own id (the navigator side reads the flattened record too). */
    static List<LegacyMappingDefinition> prePassedClosure(ResolvedMapping md,
            Map<String, ResolvedMapping> resolved) {
        List<LegacyMappingDefinition> records = new ArrayList<>();
        for (LegacyMappingDefinition m : md.closure()) {
            ResolvedMapping r = resolved.get(m.qualifiedName());
            records.add(r != null ? r.raw() : m);
        }
        return records;
    }

    /**
     * IMPORT DATA FLOW (engine {@code pureToSQLQuery_union.pure:140–150},
     * {@code resolvePrimaryKey} helperFunctions.pure:439–454): every member thread
     * projects its set's PRIMARY KEY — the declared {@code ~primaryKey}
     * columns of the main table, else the table's PRIMARY KEY — as
     * {@code <col>_<ordinal>} (NULL in the other members' threads), the
     * union's row identity across members (a SHARED table key is projected
     * once as {@code <col>__pk_<table>} and is not doubled here). The
     * {@code (name, kind)} facts are recorded on the ledger; the stack
     * builder projects the threads from them and the execute option
     * surfaces them as result columns ({@code ModelContext.unionKeyThreads}).
     */
    private static void recordKeyThreads(String className, List<NamedSet> members, ModelBuilder model,
            MappingLedger ledger) {
        Map<List<String>, Integer> sharedKeys = ownSharedKeys(members, model);
        List<com.legend.model.KeyThread> threads = new ArrayList<>();
        for (int o = 0; o < members.size(); o++) {
            LegacyMappingDefinition.TableReference main = members.get(o).main();
            if (main == null || !(members.get(o).set() instanceof ClassMapping.Relational mr)) {
                continue;   // a Relation(~func) member has no key table
            }
            String db = main.database();
            String table = main.table();
            for (String col : memberPrimaryKey(mr, main, model)) {
                if (sharedKeys.containsKey(List.of(db,
                        MappingNormalizer.canonicalTable(table), col))) {
                    continue;
                }
                threads.add(new com.legend.model.KeyThread(col + "_" + o,
                        model.knowledge().columnKind(db, table, col), col, o));
            }
        }
        // the SHARED table keys ride the same fact (ordinal -1): the stack
        // builder projects them once per member over the keyed table
        for (var sk : sharedKeys.entrySet()) {
            String db = sk.getKey().get(0);
            String table = sk.getKey().get(1);
            String col = sk.getKey().get(2);
            String physicalTable = java.util.Objects.requireNonNull(members.get(sk.getValue()).main()).table();
            threads.add(new com.legend.model.KeyThread(sharedKeyName(table, col),
                    model.knowledge().columnKind(db, physicalTable, col), col, -1, db, table));
        }
        ledger.unionKeyThreads.put(className, List.copyOf(threads));
    }

    /** A member set's primary key on its MAIN table: the declared
     * {@code ~primaryKey} plain column refs of that table, else the table's
     * PRIMARY KEY columns in declaration order (engine resolvePrimaryKey). */
    private static List<String> memberPrimaryKey(ClassMapping.Relational mr,
            LegacyMappingDefinition.TableReference main, ModelBuilder model) {
        List<String> declared = new ArrayList<>();
        for (RelationalOperation op : mr.primaryKey()) {
            if (op instanceof RelationalOperation.ColumnRef cr
                    && MappingNormalizer.canonicalTable(cr.table())
                            .equals(MappingNormalizer.canonicalTable(main.table()))) {
                declared.add(cr.column());
            }
        }
        if (!declared.isEmpty()) {
            return declared;
        }
        DatabaseDefinition.TableDefinition td = model.knowledge().table(main.database(), main.table()).orElseGet(MissProbe::miss);
        if (td == null) {
            return List.of();   // a view-backed member: no physical key
        }
        List<String> pk = new ArrayList<>();
        for (DatabaseDefinition.ColumnDefinition c : td.columns()) {
            if (c.primaryKey()) {
                pk.add(c.name());
            }
        }
        return pk;
    }

    /** The projected name of a shared table key: {@code <col>__pk_<table>}
     * (the table disambiguates two hierarchies whose keys share a name). */
    static String sharedKeyName(String table, String col) {
        return col + TABLE_KEY_SUFFIX + "_" + table.replaceAll("[^A-Za-z0-9_]", "_");
    }

}
