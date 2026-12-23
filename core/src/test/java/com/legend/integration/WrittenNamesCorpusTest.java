// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.integration;

import com.legend.Compiler;
import com.legend.model.ParsedModel;
import com.legend.testing.ResolvedAgain;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WHAT PHASE E WRITES IS BORN RESOLVED, OVER THE STRESS CORPUS: the resolver, run again over every function the
 * corpus's mappings and views are written as, changes none of them ({@link ResolvedAgain}).
 */
class WrittenNamesCorpusTest {

    @Test
    void theResolverChangesNothingPhaseEWrote() throws Exception {
        ParsedModel parsed = Compiler.parseSources(StressCorpus.sources(List.of())).model();
        ResolvedAgain.Found found = ResolvedAgain.over(parsed, Compiler.buildModel(parsed));

        assertEquals(List.of(), found.changed());
        assertTrue(found.written() >= 5000, () -> "the corpus's functions phase E wrote or lifted: " + found.written());
    }
}
