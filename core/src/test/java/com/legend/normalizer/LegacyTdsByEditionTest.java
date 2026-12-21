// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.SpecCompiler;
import com.legend.compiler.spec.edition.Edition;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A LEGACY TDS BY EDITION ({@code docs/designs/2026-12-20-legacy-tds-by-edition.md}; the principle,
 * {@code docs/decisions/check-what-is-asked.md}). A column a legacy TDS call names by a string, which legend-engine
 * checks only when the query runs, is a compile error in lite's edition alone; the others compile the model and refuse
 * the function where a query reaches it. Two Relations concatenate by name on legend-engine's and legend-pure's
 * editions and by position on lite's; a legacy TDS concatenates by position on every edition. An edge's test: the two
 * upstream editions are installed with the edge.
 */
class LegacyTdsByEditionTest {

    private static final String CLASS = "###Pure\nClass t::A { name: String[1]; }\n";

    /** A legacy TDS {@code groupBy} naming a column the table lacks (testGroupByTDS's shape). */
    private static final String GROUP_BY_UNKNOWN = CLASS + """
            function t::f(): meta::pure::tds::TabularDataSet[1]
            {
              t::A.all()->project([col(a|$a.name, 'Account_No')])->groupBy('prodName',
                  agg('n', x|$x.getString('Account_No'), y|$y->count()))
            }
            """;

    /** A row getter naming a column the table lacks, in an aggregate's map over the table's rows (a filter's row is
     *  an erased TDSRow, whose getters are typed by their declaration in every edition, as legend-engine types them). */
    private static final String GETTER_UNKNOWN = CLASS + """
            function t::g(): meta::pure::tds::TabularDataSet[1]
            {
              t::A.all()->project([col(a|$a.name, 'Account_No')])->groupBy('Account_No',
                  agg('n', x|$x.getString('missing'), y|$y->count()))
            }
            """;

    /** Two Relations whose columns differ by name (testConcatenateError's shape). */
    private static final String RELATIONS_BY_NAME = """
            ###Relational
            Database t::DB ( Table T1 (id INTEGER) Table T2 (other INTEGER) )
            ###Pure
            function t::h(): Any[*]
            {
              #>{t::DB.T1}#->concatenate(#>{t::DB.T2}#)
            }
            """;

    /** Two legacy TDS whose columns differ by name (testTableToTdsWithConcatenate's shape). */
    private static final String LEGACY_BY_POSITION = CLASS + """
            function t::k(): meta::pure::tds::TabularDataSet[1]
            {
              t::A.all()->project([col(a|$a.name, 'x')])->concatenate(t::A.all()->project([col(a|$a.name, 'y')]))
            }
            """;

    private static final List<Edition> UPSTREAMS = List.of(Edition.ENGINE, Edition.PURE);

    @Test
    @DisplayName("a legacy TDS's unknown column is a compile error in lite's edition alone")
    void aLegacyColumnIsLitesCompileError() {
        for (String model : List.of(GROUP_BY_UNKNOWN, GETTER_UNKNOWN)) {
            List<String> lites = MappingCheckedAsPureTest.compileRoute(model, Edition.LITE);
            assertEquals(1, lites.size(), lites.toString());
            assertTrue(lites.get(0).contains("unknown column '"), lites.toString());
            for (Edition edition : UPSTREAMS) {
                assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, edition), edition + ": " + model);
            }
        }
    }

    @Test
    @DisplayName("on legend-engine's edition the function is refused where a query reaches it, raised at run")
    void theFirstQueryRefusesIt() {
        ModelContext ctx = com.legend.Compiler.compileModel(GROUP_BY_UNKNOWN);
        LegendCompileException e = assertThrows(LegendCompileException.class,
                () -> new SpecCompiler(ctx, Edition.ENGINE).compile(ctx.findFunction("t::f").get(0)));
        assertEquals(CompileKind.LEGACY_TDS_COLUMN, e.record().code(), e.getMessage());
        assertTrue(CompileKind.LEGACY_TDS_COLUMN.atRun());
    }

    @Test
    @DisplayName("two Relations concatenate by name on the upstreams' editions, by position on lite's")
    void relationsConcatenateByEdition() {
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(RELATIONS_BY_NAME, Edition.LITE));
        for (Edition edition : UPSTREAMS) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(RELATIONS_BY_NAME, edition);
            assertEquals(1, failures.size(), edition + ": " + failures);
            assertTrue(failures.get(0).contains("differ by name"), edition + ": " + failures);
        }
    }

    @Test
    @DisplayName("a legacy TDS concatenates by position on every edition")
    void aLegacyTdsConcatenatesByPosition() {
        for (Edition edition : List.of(Edition.ENGINE, Edition.PURE, Edition.LITE)) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(LEGACY_BY_POSITION, edition),
                    edition.toString());
        }
    }

    /** A legacy project of one function and two names (legend-engine's testProjectInferenceWithClass's shape). */
    private static final String PROJECT_NAMES = CLASS + """
            function t::two(): meta::pure::tds::TabularDataSet[1]
            {
              t::A.all()->project([a|$a.name], ['a', 'b'])
            }
            function t::one(): meta::pure::tds::TabularDataSet[1]
            {
              t::A.all()->project([a|$a.name, a|$a.name], ['a'])
            }
            """;

    @Test
    @DisplayName("a legacy project's functions and names: one each on lite's edition, zipped on the upstreams' as "
            + "legend-engine's tds.pure zips them")
    void aLegacyProjectsNamesFollowTheEdition() {
        List<String> lite = MappingCheckedAsPureTest.compileRoute(PROJECT_NAMES, Edition.LITE);
        assertEquals(2, lite.size(), lite.toString());
        assertTrue(lite.stream().anyMatch(f -> f.contains("project has 1 column expression(s) but 2 name(s)")),
                lite.toString());
        assertTrue(lite.stream().anyMatch(f -> f.contains("project has 2 column expression(s) but 1 name(s)")),
                lite.toString());
        for (Edition edition : UPSTREAMS) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(PROJECT_NAMES, edition), edition.toString());
            // as many columns as the shorter list holds, the rest of the longer dropped
            ModelContext ctx = com.legend.Compiler.compileModel(PROJECT_NAMES);
            for (String fn : List.of("t::two", "t::one")) {
                var compiled = new SpecCompiler(ctx, edition).compile(ctx.findFunction(fn).get(0));
                var columns = com.legend.compiler.element.type.Type.relationSchema(compiled.result().info().type());
                assertEquals(List.of("a"), java.util.Objects.requireNonNull(columns, fn).columns().stream()
                        .map(com.legend.compiler.element.type.Type.Column::name).toList(), edition + " " + fn);
            }
        }
    }

    /** A store, a mapping and a runtime for legacy TDS queries that plan. */
    private static final String STORE = """
            ###Pure
            Class t::P { name: String[1]; age: Integer[1]; }
            ###Relational
            Database t::DB ( Table P (NAME VARCHAR(20), AGE INTEGER) )
            ###Mapping
            Mapping t::M ( t::P: Relational { ~mainTable [t::DB]P name: [t::DB]P.NAME, age: [t::DB]P.AGE } )
            ###Connection
            RelationalDatabaseConnection t::Conn { store: t::DB; type: DuckDB; specification: DuckDB { }; auth: Test; }
            ###Runtime
            Runtime t::RT { mappings: [t::M]; connections: [ t::DB: [ c0: t::Conn ] ]; }
            """;

    private static final String TDS = "t::P.all()->project([p|$p.name, p|$p.age], ['name', 'age'])";

    /** Upstream's olapGroupBy forms lite had no rewrite for (legend-engine's testOlapGroupByTDS): a window of the
     *  whole TDS, and a row count as the operation, bare or in func(...). */
    private static final List<String> OLAP_FORMS = List.of(
            "->olapGroupBy(y|$y->count(), 'c')",
            "->olapGroupBy(func(y|$y->count()), 'c')",
            "->olapGroupBy(func('age', y|$y->min()), 'c')",
            "->olapGroupBy(asc('age'), y|$y->count(), 'c')",
            "->olapGroupBy(['name'], desc('age'), y|$y->count(), 'c')",
            "->olapGroupBy(['name'], desc('age'), func(y|$y->count()), 'c')",
            "->olapGroupBy(['name'], y|$y->rank(), 'c')",
            "->olapGroupBy(desc('age'), func(y|$y->denseRank()), 'c')");

    @Test
    @DisplayName("upstream's olapGroupBy forms compile on every edition and plan a window")
    void olapGroupByForms() {
        StringBuilder functions = new StringBuilder();
        for (int k = 0; k < OLAP_FORMS.size(); k++) {
            functions.append("function t::o").append(k).append("(): meta::pure::tds::TabularDataSet[1] { ")
                    .append(TDS).append(OLAP_FORMS.get(k)).append(" }\n");
        }
        String model = STORE + "###Pure\n" + functions;
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE, Edition.PURE)) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, edition), edition.toString());
        }
        ModelContext ctx = com.legend.Compiler.compileModel(STORE);
        String whole = com.legend.Compiler.query(ctx, "|" + TDS + OLAP_FORMS.get(0) + "->from(t::M, t::RT)")
                .plan("t::RT").sql().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
        assertTrue(whole.contains("count(") && whole.contains("over ()"), whole);
        String partitioned = com.legend.Compiler.query(ctx, "|" + TDS + OLAP_FORMS.get(5) + "->from(t::M, t::RT)")
                .plan("t::RT").sql().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
        assertTrue(partitioned.contains("count(") && partitioned.contains("partition by")
                && partitioned.contains("order by"), partitioned);
    }

    /** projectWithColumnSubset whose subset names a column the projection has not (legend-engine's
     *  testProjectWithSubsetColInferenceWithClass), in upstream's four spellings. */
    private static final String SUBSET = CLASS + """
            function t::s1(): meta::pure::tds::TabularDataSet[1]
            { t::A.all()->projectWithColumnSubset([col(a|$a.name, 'a')], ['a', 'b']) }
            function t::s2(): meta::pure::tds::TabularDataSet[1]
            { t::A.all()->projectWithColumnSubset(col(a|$a.name, 'a'), ['a', 'b']) }
            function t::s3(): meta::pure::tds::TabularDataSet[1]
            { t::A.all()->projectWithColumnSubset([a|$a.name], 'a', ['a', 'b']) }
            function t::s4(): meta::pure::tds::TabularDataSet[1]
            { t::A.all()->projectWithColumnSubset(a|$a.name, 'a', ['a', 'b']) }
            function t::ok(): meta::pure::tds::TabularDataSet[1]
            { t::A.all()->projectWithColumnSubset(a|$a.name, 'a', ['a']) }
            """;

    @Test
    @DisplayName("a subset column the projection has not is refused at compile on lite's edition, at the first query "
            + "on the upstreams' (legend-engine asserts it when the query runs); the projection's own errors first")
    void aSubsetColumnTheProjectionHasNotIsRaisedAtRun() {
        List<String> lite = MappingCheckedAsPureTest.compileRoute(SUBSET, Edition.LITE);
        assertEquals(4, lite.size(), lite.toString());
        assertTrue(lite.stream().allMatch(f -> f.contains("unknown column 'b'")), lite.toString());
        for (Edition edition : UPSTREAMS) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(SUBSET, edition), edition.toString());
        }
        ModelContext ctx = com.legend.Compiler.compileModel(SUBSET);
        LegendCompileException refused = assertThrows(LegendCompileException.class,
                () -> new SpecCompiler(ctx, Edition.ENGINE).compile(ctx.findFunction("t::s4").get(0)));
        assertTrue(refused.record() != null && refused.record().code() == CompileKind.LEGACY_TDS_COLUMN,
                refused.getMessage());
        // a projected function reading a property its class has not: legend-engine's compile error, on every edition,
        // found before the subset's (testProjectWithSubsetColInferenceWithClass's refused models)
        String unknownProperty = CLASS + """
                function t::u(): meta::pure::tds::TabularDataSet[1]
                { t::A.all()->projectWithColumnSubset(a|$a.xname, 'a', ['a', 'b']) }
                """;
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE, Edition.PURE)) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(unknownProperty, edition);
            assertEquals(1, failures.size(), edition + ": " + failures);
            assertTrue(failures.get(0).contains("xname"), edition + ": " + failures);
        }
    }
    @Test
    @DisplayName("a TDS a function or a parameter is declared to return concatenates by position on every edition")
    void aDeclaredTdsConcatenatesByPosition() {
        // the design: "a legacy TDS call, or a function or parameter declared TabularDataSet, is a TDS" (PR #407's
        // first audit, M3: a user function's TDS was taken for a Relation, refused by name on the upstream editions)
        // (a parameter declared TabularDataSet is lite's TabularDataSet class, no Relation, on main as here: it never
        // meets the rule of two Relations, and concatenating it with a legacy TDS value is a gap of its own)
        String model = CLASS + """
                function t::src1(): meta::pure::tds::TabularDataSet[1] { t::A.all()->project([col(a|$a.name, 'x')]) }
                function t::src2(): meta::pure::tds::TabularDataSet[1] { t::A.all()->project([col(a|$a.name, 'y')]) }
                function t::k(): meta::pure::tds::TabularDataSet[1] { t::src1()->concatenate(t::src2()) }
                function t::i(b: Boolean[1]): meta::pure::tds::TabularDataSet[1]
                { if($b, |t::src1(), |t::src2())->concatenate(t::src2()) }
                """;
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE, Edition.PURE)) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, edition), edition.toString());
        }
        // two Relations still meet by name on the upstream editions
        for (Edition edition : UPSTREAMS) {
            assertEquals(1, MappingCheckedAsPureTest.compileRoute(RELATIONS_BY_NAME, edition).size(), edition + "");
        }
    }

    @Test
    @DisplayName("a TDS reached through any other call is a TDS: it concatenates by position on every edition")
    void aWrappedTdsConcatenatesByPosition() {
        // PR #407's second audit, its must-fix C: the TDS was told by walking the operand as written, which a
        // collection, a lambda, an element or a let ended; its type carries it now (Type.RelationType#legacyTds), set
        // where a TDS is made and carried through every generic function
        String model = CLASS + """
                function t::src1(): meta::pure::tds::TabularDataSet[1] { t::A.all()->project([col(a|$a.name, 'x')]) }
                function t::src2(): meta::pure::tds::TabularDataSet[1] { t::A.all()->project([col(a|$a.name, 'y')]) }
                function t::w1(): meta::pure::tds::TabularDataSet[1] { [t::src1()]->toOne()->concatenate(t::src2()) }
                function t::w2(): meta::pure::tds::TabularDataSet[1] { {|t::src1()}->eval()->concatenate(t::src2()) }
                function t::w3(): meta::pure::tds::TabularDataSet[1]
                { [t::src1(), t::src2()]->at(0)->concatenate(t::src2()) }
                function t::w4(): meta::pure::tds::TabularDataSet[1]
                { let s = t::src1(); $s->concatenate(t::src2()); }
                function t::w5(): meta::pure::tds::TabularDataSet[1]
                { t::src1()->filter(r|$r.getString('x') == 'a')->concatenate(t::src2()) }
                function t::w6(): meta::pure::tds::TabularDataSet[1]
                { t::A.all()->project([col(a|$a.name, 'x')])->concatenate(t::src2()) }
                """;
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE, Edition.PURE)) {
            assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(model, edition), edition.toString());
        }
        // a Relation wrapped the same ways is still a Relation: by name on the upstream editions
        String relations = """
                ###Relational
                Database t::DB ( Table T1 (id INTEGER) Table T2 (other INTEGER) )
                ###Pure
                function t::r1(): Any[*] { [#>{t::DB.T1}#]->toOne()->concatenate(#>{t::DB.T2}#) }
                function t::r2(): Any[*] { let s = #>{t::DB.T1}#->limit(10); $s->concatenate(#>{t::DB.T2}#); }
                function t::r3(): Any[*] { #>{t::DB.T1}#->filter(r|$r.id > 0)->concatenate(#>{t::DB.T2}#) }
                """;
        for (Edition edition : UPSTREAMS) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(relations, edition);
            assertEquals(3, failures.size(), edition + ": " + failures);
            assertTrue(failures.stream().allMatch(f -> f.contains("differ by name")), edition + ": " + failures);
        }
        assertEquals(List.of(), MappingCheckedAsPureTest.compileRoute(relations, Edition.LITE));
    }

    @Test
    @DisplayName("a legacy call's source's own error is the source's: only the call's own names are a legacy column")
    void aSourcesErrorIsTheSources() {
        // PR #407's second audit, its must-fix B: a missing column the source raised was taken for the legacy call's
        // where the call wrote the same name as a string; whose it is is now asked of the call's own source
        String model = CLASS + """
                ###Relational
                Database t::DB ( Table T1 (id INTEGER, name VARCHAR(20)) )
                ###Pure
                function t::b1(): Any[*]
                { #>{t::DB.T1}#->filter(r|$r.status == 'x')->union(#>{t::DB.T1}#->filter(r|$r.name == 'status')) }
                function t::b2(): Any[*] { #>{t::DB.T1}#->filter(r|$r.nope == 'a')->restrict(['nope']) }
                function t::b3(): Any[*] { #>{t::DB.T1}#->filter(r|$r.nope == 'a')->restrict(['nope'])->sort('nope') }
                function t::b4(): Any[*]
                {
                  #>{t::DB.T1}#->filter(r|$r.nope == 'a')->restrict(['nope'])
                      ->groupBy(['nope'], [agg('n', x|$x.getString('nope'), y|$y->count())])
                }
                function t::b5(): Any[*] { #>{t::DB.T1}#->select(~[id, nope])->restrict(['nope']) }
                function t::b6(): Any[*] { #>{t::DB.T1}#->extend(~z: r|$r.nope)->renameColumns(pair('nope', 'q')) }
                function t::b7(): Any[*]
                { t::A.all()->project([col(a|$a.name, 'n')])->filter(r|$r.zz == 'a')->restrict(['zz']) }
                """;
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE, Edition.PURE)) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(model, edition);
            assertEquals(7, failures.size(), edition + ": " + failures);
            for (String column : List.of("status", "nope", "zz")) {
                assertTrue(failures.stream().anyMatch(f -> f.contains("'" + column + "'")), edition + ": " + failures);
            }
        }
    }

    @Test
    @DisplayName("a Relation's unknown column is a compile error on every edition, beside any legacy call")
    void aRelationsUnknownColumnIsNoLegacyColumn() {
        // PR #407's first audit, M4: the legacy conversion read the strings of a call's source, so a source's
        // $r.nope == 'nope' became a legacy TDS column (raised at run) under union and paginated
        String model = """
                ###Relational
                Database t::DB ( Table T1 (id INTEGER, name VARCHAR(20)) )
                ###Pure
                function t::u(): Any[*] { #>{t::DB.T1}#->filter(r|$r.nope == 'nope')->union(#>{t::DB.T1}#) }
                function t::g(): Any[*] { #>{t::DB.T1}#->filter(r|$r.nope == 'nope')->paginated(1, 2) }
                """;
        for (Edition edition : List.of(Edition.LITE, Edition.ENGINE, Edition.PURE)) {
            List<String> failures = MappingCheckedAsPureTest.compileRoute(model, edition);
            assertEquals(2, failures.size(), edition + ": " + failures);
            assertTrue(failures.stream().allMatch(f -> f.contains("nope")), edition + ": " + failures);
        }
    }
}
