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
}
