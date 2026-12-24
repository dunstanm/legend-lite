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
 * and every set that maps rows of its parent's type does take a part of its typing, so the comparison is of the thing
 * meant. One whose own join or ~distinct makes its rows another type is typed whole.
 */
class ExtendedSetCorpusTest {

    @Test
    void everySetOfTheCorpusTypesAsItsOwnCodeDoes() throws Exception {
        ModelContext ctx = Compiler.buildModel(Compiler.parseSources(StressCorpus.sources(List.of())).model());
        ExtendedSetTypings.Found found = ExtendedSetTypings.of(ctx);

        assertEquals(List.of(), found.differences());
        assertEquals(List.of(), found.takingNothing());
        // 2026-12-24, the parity program's class-mapping corpus: was a share, 95% of the sets that extend another, which
        // models whose sets join or are distinct on their own move with no change of the type-checker's (2,026 of 2,137)
        assertTrue(found.takingFromParent() >= 2000, () -> found.takingFromParent() + " of "
                + found.extending() + " sets that extend another take a part of their parent's typing");
    }
}
