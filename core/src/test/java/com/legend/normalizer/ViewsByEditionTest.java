// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.edition.Edition;
import com.legend.error.CompileKind;
import com.legend.error.MappingResolutionException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.error.TypeInferenceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A STORE VIEW IS CHECKED AS ITS EDITION CHECKS ONE (views follow the edition: the user, 2026-12-19, "I think views
 * and everything else should follow it's edition just like everything else"; the design's amendment of that day).
 * Both upstream compilers were asked, on 15 views
 * ({@code docs/records/normalizer-on-demand-2026-12-16/probes/engine-compile-tests/HOMEWORK.md}, section 5): both
 * check a view's names and its one root table, neither looks inside a column's expression, and legend-pure alone
 * refuses a column name mapped twice.
 * <ul>
 *   <li>Every edition: a view's names, whether a mapping reads the view or not.</li>
 *   <li>legend-pure's edition and lite's: a column name is mapped once. legend-engine's reads the first.</li>
 *   <li>Lite's alone: a column's expression typed at compile. On the two upstream editions the query that reads the
 *       view is refused.</li>
 *   <li>No edition: a view lite cannot lift yet fails no build (until then the ruling of 2026-09-22 made it fail
 *       every one). The query or the mapping that reads it meets the gap.</li>
 * </ul>
 * An edge's test: the two upstream editions are installed with the edge.
 */
class ViewsByEditionTest {

    private static final String MODEL = """
            ###Pure
            Class model::A
            {
               id: Integer[0..1];
               name: String[0..1];
            }
            function model::byName(): Any[*]
            {
               #>{model::DB.V}#->select(~[x])
            }
            function model::byClass(): Any[*]
            {
               model::A.all()->project(~[n: a|$a.name])->from(model::M, model::RT)
            }
            ###Relational
            Database model::DB
            (
               Table T
               (
                   ID INTEGER PRIMARY KEY,
                   NAME VARCHAR(20),
                   OTHER_ID INTEGER,
                   DOC SEMISTRUCTURED
               )
               Table T2
               (
                   ID INTEGER PRIMARY KEY,
                   LABEL VARCHAR(20)
               )
               Join T_T2(T.OTHER_ID = T2.ID)
               View V
               (
                  id: T.ID PRIMARY KEY,
                  x: T.NAME
               )
            )
            ###Mapping
            Mapping model::M
            (
              model::A: Relational
              {
                ~mainTable [model::DB]V
                id: [model::DB]V.id,
                name: [model::DB]V.x
              }
            )
            ###Connection
            RelationalDatabaseConnection model::Conn
            {
              store: model::DB;
              type: DuckDB;
              specification: DuckDB { };
              auth: Test;
            }
            ###Runtime
            Runtime model::RT
            {
              mappings: [model::M];
              connections: [ model::DB: [ c0: model::Conn ] ];
            }
            """;

    private static final String COLUMN_X = "      x: T.NAME\n";

    /** The model whose view {@code V}, which the mapping reads, maps {@code columns} after its {@code id}. */
    private static String view(String columns) {
        assertTrue(MODEL.contains(COLUMN_X), "the model has no " + COLUMN_X);
        return MODEL.replace(COLUMN_X, columns + "\n");
    }

    /** The model with a second view, which nothing reads, mapping {@code columns} after its {@code id}. */
    private static String unreadView(String columns) {
        String closeOfV = COLUMN_X + "   )\n";
        assertTrue(MODEL.contains(closeOfV), "the model has no " + closeOfV);
        return MODEL.replace(closeOfV, closeOfV + "   View U\n   (\n      id: T.ID PRIMARY KEY,\n" + columns
                + "\n   )\n");
    }

    private static List<String> check(String model, Edition edition) {
        return MappingCheckedAsPureTest.compileRoute(model, edition);
    }

    private static final String THE_CLASS = "|model::A.all()->project(~[n: a|$a.name])->from(model::M, model::RT)";
    private static final String THE_VIEW = "|#>{model::DB.V}#->select(~[x])->from(model::RT)";

    private static String sql(String model, String query) {
        ModelContext ctx = Compiler.compileModel(model);
        return Compiler.query(ctx, query).plan("model::RT").sql();
    }

    @Test
    @DisplayName("the clean model compiles on every edition, and its view answers a query by the class and by name")
    void theCleanModel() {
        for (Edition edition : Edition.values()) {
            assertEquals(List.of(), check(MODEL, edition), edition.toString());
        }
        assertTrue(sql(MODEL, THE_CLASS).contains("NAME"));
        assertTrue(sql(MODEL, THE_VIEW).contains("NAME"));
    }

    // ---- a view lite cannot lift yet

    /** A function with no lowering yet; legend-engine and legend-pure compile the view. */
    private static final String GAP = "      x: array_size(T.DOC)";

    @Test
    @DisplayName("a view lite cannot lift yet fails no build, on any edition, read by a mapping or by nothing")
    void aViewLiteCannotLiftFailsNoBuild() {
        for (String model : List.of(view(GAP), unreadView(GAP))) {
            assertDoesNotThrow(() -> Compiler.compileModel(model));
            for (Edition edition : Edition.values()) {
                assertEquals(List.of(), check(model, edition), edition.toString());
            }
        }
    }

    @Test
    @DisplayName("a function that names such a view compiles on every edition, as legend-engine compiles it: the "
            + "view has its declared columns, and only what needs its rows meets the gap")
    void aFunctionThatNamesItCompiles() {
        // the model's two functions: one names the view, one reads it through the mapping
        assertTrue(MODEL.contains("#>{model::DB.V}#->select(~[x])"));
        assertTrue(MODEL.contains("model::A.all()->project(~[n: a|$a.name])->from(model::M, model::RT)"));
        String model = view(GAP);
        assertDoesNotThrow(() -> Compiler.compileModel(model));
        for (Edition edition : Edition.values()) {
            assertEquals(List.of(), check(model, edition), edition.toString());
        }
    }

    @Test
    @DisplayName("the query that reads such a view is refused with the gap: through its mapping, and by its name")
    void theQueryThatReadsItMeetsTheGap() {
        MappingResolutionException byClass =
                assertThrows(MappingResolutionException.class, () -> sql(view(GAP), THE_CLASS));
        assertTrue(byClass.getMessage().contains("'array_size' is not supported by this platform yet"),
                byClass.getMessage());
        NotImplementedException byName = assertThrows(NotImplementedException.class, () -> sql(view(GAP), THE_VIEW));
        assertTrue(byName.getMessage().startsWith("the view 'V' of model::DB is not supported: "),
                byName.getMessage());
        assertTrue(byName.getMessage().contains("'array_size' is not supported by this platform yet"),
                byName.getMessage());
        // a view the mapping does not read leaves its queries alone
        assertTrue(sql(unreadView(GAP), THE_CLASS).contains("NAME"));
    }

    @Test
    @DisplayName("a lambda over an array and an extraction written with two arguments are gaps too: each was a "
            + "failure inside lite, which failed the whole model")
    void aLambdaAndAnOddExtractionAreGaps() {
        for (String column : List.of(
                "      x: array_reduce(T.DOC, (d, acc | plus($acc, 1)), 0)",
                "      x: extractFromSemiStructured(T.DOC, 'a')")) {
            assertDoesNotThrow(() -> Compiler.compileModel(unreadView(column)), column);
            assertEquals(List.of(), check(unreadView(column), Edition.ENGINE), column);
        }
    }

    // ---- a view's names, and legend-engine's rules of an array operation: the model's, on every edition

    @Test
    @DisplayName("a view's column naming a column its table has not is the model's error, read or not, and so is "
            + "the second mapping of a name")
    void aViewsNamesAreTheModels() {
        for (String model : List.of(view("      x: T.NOPE"), unreadView("      x: T.NOPE"),
                unreadView("      x: T.NAME,\n      x: T.NOPE"))) {
            ModelException e = assertThrows(ModelException.class, () -> Compiler.compileModel(model));
            assertEquals(CompileKind.MISSING_STORE_COLUMN, e.kind(), e.getMessage());
            assertEquals(List.of("NOPE", "T"), e.operands(), e.getMessage());
            for (Edition edition : Edition.values()) {
                assertEquals(1, check(model, edition).size(), edition.toString());
            }
        }
    }

    @Test
    @DisplayName("a view's lambda over a column that is no document is refused in legend-engine's sentence, as its "
            + "own compile test testArrayFilterLambdaRejectsNonSemiStructuredColumn expects")
    void aViewsArrayLambdaIsHeldToTheRules() {
        String lambda = "d | extractFromSemiStructured($d, 'n', 'INTEGER')";
        ModelException e = assertThrows(ModelException.class, () -> Compiler.compileModel(
                unreadView("      x: array_size(array_filter(T.NAME, " + lambda + "))")));
        assertEquals(CompileKind.ARRAY_LAMBDA_COLUMN_NOT_SEMISTRUCTURED, e.kind(), e.getMessage());
        // and over a document it compiles: the three testArrayFilterLambdaOver... models
        assertDoesNotThrow(() -> Compiler.compileModel(
                unreadView("      x: array_size(array_filter(T.DOC, " + lambda + "))")));
    }

    // ---- a column name mapped twice: legend-pure's rule

    private static final String TWICE = "      x: T.NAME,\n      x: T.OTHER_ID";

    @Test
    @DisplayName("a column name mapped twice compiles on legend-engine's edition and is refused on legend-pure's "
            + "and lite's, in legend-pure's sentence")
    void aColumnNameMappedTwiceFollowsTheEdition() {
        String sentence = CompileKind.VIEW_COLUMN_REPEATED.sentence(List.of("x", "V"));
        assertEquals("Multiple columns named 'x' found in view V", sentence);
        assertEquals(List.of(), check(view(TWICE), Edition.ENGINE));
        for (Edition edition : List.of(Edition.PURE, Edition.LITE)) {
            List<String> failures = check(view(TWICE), edition);
            assertEquals(1, failures.size(), edition + ": " + failures);
            assertTrue(failures.get(0).contains(sentence), edition + ": " + failures);
        }
    }

    @Test
    @DisplayName("a name's second mapping is still read by the root-table rule, as legend-engine reads it: one that "
            + "reads another table makes a view of two root tables")
    void aRepeatedMappingOfAnotherTableIsTwoRootTables() {
        ModelException e = assertThrows(ModelException.class,
                () -> Compiler.compileModel(unreadView("      x: T.NAME,\n      x: T2.LABEL")));
        assertTrue(e.getMessage().contains("references multiple root tables"), e.getMessage());
    }

    @Test
    @DisplayName("the name's first mapping is the view's column, as legend-engine reads it (until 2026-12-20 such a "
            + "view was a failure inside lite)")
    void theFirstMappingIsTheColumn() {
        for (String query : List.of(THE_CLASS, THE_VIEW)) {
            String sql = sql(view(TWICE), query);
            assertTrue(sql.contains("NAME"), sql);
            assertFalse(sql.contains("OTHER_ID"), sql);
        }
    }

    // ---- a column's expression: typed at compile on lite's edition alone

    @Test
    @DisplayName("a column the typer refuses compiles on the two upstream editions, is refused at compile on "
            + "lite's, and on every edition by the query that reads the view")
    void aColumnsExpressionIsTypedAtCompileOnLitesEditionAlone() {
        for (String column : List.of("      x: madeUp(T.NAME)", "      x: parseInteger(T.ID)")) {
            String model = view(column);
            assertDoesNotThrow(() -> Compiler.compileModel(model), column);
            assertEquals(List.of(), check(model, Edition.ENGINE), column);
            assertEquals(List.of(), check(model, Edition.PURE), column);
            List<String> typed = check(model, Edition.LITE);
            assertFalse(typed.isEmpty(), column);
            assertTrue(typed.get(0).contains("in function 'model::DB$view$V'"), typed.toString());
            assertThrows(TypeInferenceException.class, () -> sql(model, THE_VIEW), column);
            assertThrows(RuntimeException.class, () -> sql(model, THE_CLASS), column);
        }
    }
}
