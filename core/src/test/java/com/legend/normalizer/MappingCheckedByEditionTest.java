// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.Compiler;
import com.legend.compiler.element.PureModelContext;
import com.legend.compiler.spec.edition.Edition;
import com.legend.normalizer.MappingCheckedAsPureTest.Probe;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * THE COMPILE CHECK BY EDITION (the normalizer on demand, {@code docs/designs/2026-12-16-normalizer-on-demand.md},
 * amended 2026-12-18; the user that day: "Agreed on all, including lite query time refusal in engine mode"): a
 * mapping compiled in legend-engine's edition is checked as legend-engine's compiler checks it, in legend-pure's as
 * legend-pure's ({@code EditionRules.mappingChecks}); neither types a relational mapping, and what lite's typer
 * refuses there is refused when a query first reads it. Lite's own edition, which types the mapping besides, is
 * {@link MappingCheckedAsPureTest}'s. An edge's test: the two upstream editions are installed with the edge.
 *
 * <p>The probes are that test's: one clean model and one mistake a copy, each run through legend-pure 5.99.0's own
 * compiler and legend-engine 4.145.0's on 2026-12-18
 * ({@code docs/records/normalizer-on-demand-2026-12-16/FOLLOW_PURE.md}).
 */
class MappingCheckedByEditionTest {

    /** What legend-engine's compiler compiles though legend-pure's refuses it, as run: legend-pure's structure rules
     *  for a relational mapping, which legend-engine does not make. Of the probes, no other verdict of the two
     *  differs. */
    private static final Set<String> ENGINE_COMPILES_WHAT_PURE_REFUSES = Set.of(
            "t4_class_to_column", "t5_primitive_to_join", "m5_m2m_filter_not_boolean", "s2_property_twice",
            "r1_class_to_join_column", "r2_chain_wrong_target", "r3_enum_property_no_enum_mapping",
            "r7_target_set_wrong_class", "a2_association_not_connected", "a3_association_unknown_set",
            "a5_association_and_class_both", "a6_association_to_column", "a7_association_wrong_target_table",
            "s6_main_table_with_extends", "d4_routed_twice_one_set", "d5_unrouted_then_default_id",
            "d7_embedded_twice", "d9_extends_own_line_twice", "j1_filter_chain_not_from_table");

    private static boolean engineRefuses(Probe probe) {
        return probe.pureRefuses() && !ENGINE_COMPILES_WHAT_PURE_REFUSES.contains(probe.id());
    }

    /** Where lite compiles, in legend-engine's edition, what legend-engine refuses: the rest of its structure
     *  rules, fidelity's to settle (the plan's step 3). A probe leaves when lite refuses it. */
    private static final Set<String> LOOSER_THAN_ENGINE = Set.of(
            "r5_enum_mapping_mixed_sources", "a4_association_unknown_property", "s4_no_root_two_sets",
            "s8_duplicate_enum_mapping_id", "k1_routed_join_not_from_table",
            "d11_embedded_with_id_then_join_same_id");

    /** Where lite refuses, in legend-engine's edition, what legend-engine compiles: an M2M set's filter that is no
     *  Boolean, the user's Pure, which every edition types (legend-pure refuses it too). */
    private static final Set<String> STRICTER_THAN_ENGINE = Set.of("m5_m2m_filter_not_boolean");

    @Test
    @DisplayName("the clean model compiles in each upstream edition")
    void theCleanModelCompiles() {
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(MappingCheckedAsPureTest.MODEL, Edition.PURE));
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(MappingCheckedAsPureTest.MODEL, Edition.ENGINE));
    }

    @Test
    @DisplayName("legend-pure's edition: its names and structure rules, in lite's words, and no type of a relational set")
    void legendPuresEditionChecksAsLegendPure() {
        assertEquals(List.of(), MappingCheckedAsPureTest.verdicts(Edition.PURE,
                probe -> MappingCheckedAsPureTest.expected(probe, false)));
        // against legend-pure's own verdict: lite is looser where named, and nowhere stricter
        Set<String> looser = new TreeSet<>();
        for (Probe probe : MappingCheckedAsPureTest.PROBES) {
            boolean lite = MappingCheckedAsPureTest.expected(probe, false) != null;
            if (probe.pureRefuses() != lite) {
                assertTrue(probe.pureRefuses(), probe.id() + ": lite refuses what legend-pure compiles");
                looser.add(probe.id());
            }
        }
        assertEquals(new TreeSet<>(MappingCheckedAsPureTest.LOOSER_THAN_PURE), looser);
    }

    @Test
    @DisplayName("legend-engine's edition: what legend-engine refuses, but the named gaps, and no rule of legend-pure's alone")
    void legendEnginesEditionChecksAsLegendEngine() {
        Set<String> looser = new TreeSet<>();
        Set<String> stricter = new TreeSet<>();
        for (Probe probe : MappingCheckedAsPureTest.PROBES) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(probe.model(), Edition.ENGINE);
            if (!failures.isEmpty()) {
                // what it refuses, it refuses once and in the words every edition says
                assertEquals(1, failures.size(), probe.id() + ": " + failures);
                assertTrue(probe.liteRefusal() != null && failures.get(0).contains(probe.liteRefusal()),
                        probe.id() + ": " + failures);
            }
            if (engineRefuses(probe) && failures.isEmpty()) {
                looser.add(probe.id());
            } else if (!engineRefuses(probe) && !failures.isEmpty()) {
                stricter.add(probe.id());
            }
        }
        assertEquals(new TreeSet<>(LOOSER_THAN_ENGINE), looser);
        assertEquals(new TreeSet<>(STRICTER_THAN_ENGINE), stricter);
    }

    /** An AggregationAware mapping: the main set, and one view with a set of its own ({@link #VIEW_LINE}: the
     *  view's line for {@code bookId}). */
    private static final String VIEWS = """
            ###Pure
            Class a::Trade { bookId: Integer[0..1]; notional: Float[0..1]; }

            ###Relational
            Database a::Db
            (
              Table TRADE (ID INTEGER PRIMARY KEY, BOOK_ID INTEGER, NOTIONAL FLOAT)
              Table TRADE_BY_BOOK (BOOK_ID INTEGER PRIMARY KEY, NOTIONAL FLOAT)
            )

            ###Mapping
            Mapping a::M
            (
              *a::Trade: AggregationAware
              {
                Views:
                [
                  (
                    ~modelOperation:
                    {
                      ~canAggregate true,
                      ~groupByFunctions
                      (
                        $this.bookId
                      ),
                      ~aggregateValues
                      (
                        ( ~mapFn: $this.notional, ~aggregateFn: $mapped->sum() )
                      )
                    },
                    ~aggregateMapping: Relational
                    {
                      ~mainTable [a::Db] TRADE_BY_BOOK
                      bookId: [a::Db] TRADE_BY_BOOK.BOOK_ID,
                      notional: [a::Db] TRADE_BY_BOOK.NOTIONAL
                    }
                  )
                ],
                ~mainMapping: Relational
                {
                  ~mainTable [a::Db] TRADE
                  bookId: [a::Db] TRADE.BOOK_ID,
                  notional: [a::Db] TRADE.NOTIONAL
                }
              }
            )
            """;

    private static final String VIEW_LINE = "bookId: [a::Db] TRADE_BY_BOOK.BOOK_ID";

    @Test
    @DisplayName("legend-pure's structure rules reach the set of an AggregationAware view")
    void theStructureRulesReachAViewsSet() {
        // the fourth audit of PR #336, S2: with the rules out of the model's build, a view's set was checked by no
        // edition (lite's told it in the typer's words). The view's set as its main set: legend-pure's and lite's
        // editions refuse a property mapped twice there, in the rule's words; legend-engine's compiles it
        String clean = VIEWS;
        String twice = VIEWS.replace(VIEW_LINE, VIEW_LINE + ",\n          " + VIEW_LINE);
        assertTrue(!twice.equals(clean), "the view's line is in the model");
        for (Edition edition : List.of(Edition.ENGINE, Edition.PURE, Edition.LITE)) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(clean, edition), edition + ", clean");
        }
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(twice, Edition.ENGINE));
        for (Edition edition : List.of(Edition.PURE, Edition.LITE)) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(twice, edition);
            assertEquals(1, failures.size(), edition + ": " + failures);
            assertTrue(failures.get(0).contains("Duplicate mappings found for the property 'bookId'"),
                    edition + ": " + failures);
        }
    }

    @Test
    @DisplayName("an upstream edition's compile check expands no mapping; lite's own expands every one")
    void anUpstreamEditionsCompileCheckExpandsNoMapping() {
        // the branch that is the compile route's speed at legend-engine's door: the type-checker's check, run in
        // each edition over one model built once for each (SpecCompiler.checkEveryBody; no layer of the boot's is
        // left out here, which only types more)
        for (Edition edition : List.of(Edition.ENGINE, Edition.PURE)) {
            PureModelContext ctx = (PureModelContext) Compiler.compileModel(MappingCheckedAsPureTest.MODEL);
            new com.legend.compiler.spec.SpecCompiler(ctx, edition).checkEveryBody(java.util.Set.of(),
                    com.legend.compiler.NameUniverse.indexed(java.util.Set.of()));
            assertEquals(java.util.Set.of(), ctx.expandedMappings(), edition + " expanded a mapping");
        }
        PureModelContext ctx = (PureModelContext) Compiler.compileModel(MappingCheckedAsPureTest.MODEL);
        new com.legend.compiler.spec.SpecCompiler(ctx, Edition.LITE).checkEveryBody(java.util.Set.of(),
                com.legend.compiler.NameUniverse.indexed(java.util.Set.of()));
        assertTrue(ctx.expandedMappings().containsAll(java.util.Set.of("w::M", "w::M2")),
                "lite's check expanded " + ctx.expandedMappings());
    }

    @Test
    @DisplayName("neither upstream edition types a relational set: what lite's own check refuses there compiles")
    void neitherUpstreamEditionTypesARelationalSet() {
        for (String id : MappingCheckedAsPureTest.LITES_TYPES.keySet()) {
            String model = MappingCheckedAsPureTest.probe(id).model();
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, Edition.PURE), id);
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, Edition.ENGINE), id);
        }
        // a property of a class read through a Binding: legend-engine compiles it, and lite reads through none yet
        for (String value : List.of("[b::DB] PERSON.PROFILE_JSON", "[b::DB] @PersonFirm | FIRM.PROFILE_JSON")) {
            String model = MappingCheckedAsPureTest.BINDING_MODEL.replace("[b::DB] PERSON.PROFILE_JSON\n",
                    value + "\n");
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, Edition.ENGINE), value);
        }
    }

    @Test
    @DisplayName("a property routed twice to one set: compiled as legend-engine compiles it, a gap refused where a query reads it")
    void aPropertyRoutedTwiceToOneSetIsRefusedWhereAQueryReadsIt() {
        // legend-engine 4.145.0 compiles the mapping and reads the two lines as one join, either condition
        // matching; lite's expansion read each line as a route of its own and answered each row twice (on main,
        // measured 2026-12-18: the record's section 11). So: no compile error in legend-engine's edition, a query
        // that does not read the property answers, and one that reads it is refused, never the doubled rows
        String model = MappingCheckedAsPureTest.probe("d4_routed_twice_one_set").model();
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, Edition.ENGINE));
        assertEquals(1, MappingCheckedAsPureTest.compileRoute(model, Edition.PURE).size());
        PureModelContext ctx = (PureModelContext) Compiler.compileModel(model);
        Compiler.query(ctx, "|w::Person.all()->project(~[age: p|$p.age])->from(w::M, w::RT)").plan("w::RT");
        RuntimeException refusal = assertThrows(RuntimeException.class, () -> Compiler.query(ctx,
                "|w::Person.all()->project(~[legal: p|$p.firm.legal])->from(w::M, w::RT)").plan("w::RT"));
        assertTrue(String.valueOf(refusal.getMessage()).contains("routes to the set 'f2' by two lines"),
                String.valueOf(refusal.getMessage()));
    }

    @Test
    @DisplayName("a data type's property mapped by two lines: compiled as legend-engine compiles it, refused where a query reads it, as legend-engine refuses it")
    void aPropertyMappedByTwoLinesIsRefusedWhereAQueryReadsIt() {
        // legend-engine 4.145.0 compiles the mapping, answers a query that does not read the property, and refuses
        // one that reads it ("Found 2 property mappings found for: \"legal\"": a data type's property has one
        // mapping a set, core/pure/router/store/builder.pure; run 2026-12-18, the record's section 11). lite
        // answered such a query with the last line until that day. The property is given both lines' values, so
        // the typer refuses it where a query reads it, in a projection as in a graph
        String model = MappingCheckedAsPureTest.probe("s2_property_twice").model();
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, Edition.ENGINE));
        assertEquals(1, MappingCheckedAsPureTest.compileRoute(model, Edition.PURE).size());
        PureModelContext ctx = (PureModelContext) Compiler.compileModel(model);
        Compiler.query(ctx, "|w::Person.all()->project(~[age: p|$p.age])->from(w::M, w::RT)").plan("w::RT");
        for (String reading : List.of("|w::Person.all()->project(~[legal: p|$p.firm.legal])->from(w::M, w::RT)",
                "|w::Firm.all()->project(~[legal: f|$f.legal])->from(w::M, w::RT)",
                "|w::Firm.all()->graphFetch(#{w::Firm{legal}}#)->serialize(#{w::Firm{legal}}#)->from(w::M, w::RT)")) {
            RuntimeException refusal = assertThrows(RuntimeException.class,
                    () -> Compiler.query(ctx, reading).plan("w::RT"), reading);
            assertTrue(String.valueOf(refusal.getMessage()).contains("property 'legal' of 'w::Firm' declares"
                    + " multiplicity"), reading + ": " + refusal.getMessage());
        }
    }

    @Test
    @DisplayName("a property of many values mapped by two lines: its set is refused as not supported, where any query reads it")
    void aPropertyOfManyValuesMappedByTwoLinesRefusesItsSet() {
        // both lines' values would be the property's, which neither upstream reads (legend-pure refuses the
        // mapping, legend-engine a query that reads the property): louder than the property's own refusal, and
        // never the two values
        String line = "name: [w::DB] PERSON.NAME,\n";
        String model = MappingCheckedAsPureTest.MODEL.replace(line,
                line + "    nicks: [w::DB] PERSON.NAME,\n    nicks: [w::DB] PERSON.NAME,\n");
        assertTrue(model.contains("nicks: [w::DB] PERSON.NAME"), "the model holds the two lines");
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, Edition.ENGINE));
        assertEquals(1, MappingCheckedAsPureTest.compileRoute(model, Edition.PURE).size());
        PureModelContext ctx = (PureModelContext) Compiler.compileModel(model);
        Compiler.query(ctx, "|w::Firm.all()->project(~[legal: f|$f.legal])->from(w::M, w::RT)").plan("w::RT");
        for (String reading : List.of("|w::Person.all()->project(~[nicks: p|$p.nicks])->from(w::M, w::RT)",
                "|w::Person.all()->project(~[age: p|$p.age])->from(w::M, w::RT)")) {
            RuntimeException refusal = assertThrows(RuntimeException.class,
                    () -> Compiler.query(ctx, reading).plan("w::RT"), reading);
            assertTrue(String.valueOf(refusal.getMessage()).contains("property 'nicks' of 'w::Person' has two"
                    + " mappings in its set and takes many values"), reading + ": " + refusal.getMessage());
        }
    }
}
