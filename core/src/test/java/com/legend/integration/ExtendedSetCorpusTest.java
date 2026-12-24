// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.ExtendedSetTypings;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A SET THAT EXTENDS ANOTHER TYPES AS ITS OWN CODE DOES, OVER THE STRESS CORPUS: every function the corpus's mappings
 * are written as, typed as the type-checker types it (a set that extends another takes its parent's parts,
 * {@code compiler.spec.ExtendedSet}) and typed whole, is the same typing but for identities, which stand one to one;
 * and nearly every set that extends another does take a part of its parent's, so the comparison is of the thing
 * meant.
 */
class ExtendedSetCorpusTest {

    @Test
    void everySetOfTheCorpusTypesAsItsOwnCodeDoes() throws Exception {
        ModelContext ctx = Compiler.buildModel(Compiler.parseSources(StressCorpus.sources(List.of())).model());
        ExtendedSetTypings.Found found = ExtendedSetTypings.of(ctx);

        assertEquals(List.of(), found.differences());
        assertTrue(found.extending() >= 1000, () -> "the corpus's sets that extend another: " + found.extending());
        assertTrue(found.takingFromParent() * 100L >= found.extending() * 95L, () -> found.takingFromParent() + " of "
                + found.extending() + " sets that extend another take a part of their parent's typing");
    }
}
