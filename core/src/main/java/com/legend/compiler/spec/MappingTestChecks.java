package com.legend.compiler.spec;

import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.LegacyMappingDefinition;
import com.legend.protocol.Protocol;

/**
 * A mapping's tests' queries, as legend-engine builds them (MappingCompilerExtension's third pass at the pin: each
 * legacy test's query, each test suite's function), typed by the type-checker's compile check
 * ({@link SpecCompiler#checkEveryBody}); the tests' other rules are the model's ({@code ModelIntegrity}). legend-pure
 * has no mapping test, so every edition holds them. Lite runs none of the tests.
 */
final class MappingTestChecks {

    private MappingTestChecks() {
    }

    /** {@code md}'s refusal, or null. */
    static @com.legend.base.Nullable RuntimeException check(LegacyMappingDefinition md, SpecCompiler specs) {
        try {
            for (Protocol.PLegacyMappingTest legacy : md.tests().legacy()) {
                specs.typeQueryBody(legacy.query());
            }
            for (Protocol.PMappingTestSuite suite : md.tests().suites()) {
                specs.typeQueryBody(suite.func());
            }
            return null;
        } catch (LegendCompileException e) {
            return e.element() != null ? e : ModelException.attributed(e, md.qualifiedName());
        }
    }
}
