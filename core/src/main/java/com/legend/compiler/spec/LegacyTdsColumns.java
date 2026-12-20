package com.legend.compiler.spec;

import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.CompileKind;
import com.legend.error.ErrorRecord;
import com.legend.error.TypeInferenceException;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.CString;
import com.legend.protocol.spec.ValueSpecification;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A LEGACY TDS's columns, named by strings ({@code docs/designs/2026-12-20-legacy-tds-by-edition.md}). legend-engine's
 * {@code TabularDataSet} has no column types, so a wrong name in a legacy call is an error it raises when the query
 * runs ({@link CompileKind#LEGACY_TDS_COLUMN}, raised at run). Each legacy rewrite types its relation form inside
 * {@link #typed}, which refuses a column the relation lacks in that kind where the legacy call wrote its name as a
 * string; the compile check holds it in the edition that types every body in full, and leaves it to the first query
 * in the others ({@code SpecCompiler.checkEveryBody}). The typing is the same in every edition.
 */
final class LegacyTdsColumns {

    private LegacyTdsColumns() {
    }

    /** {@code typing}'s answer (null where a desugar it runs declines the call); a column it finds missing that
     *  {@code legacy}, a legacy TDS call, names by a string, refused as a legacy TDS's
     *  ({@link CompileKind#LEGACY_TDS_COLUMN}). */
    static TypedSpec typed(AppliedFunction legacy, Supplier<TypedSpec> typing) {
        try {
            return typing.get();
        } catch (TypeInferenceException e) {
            throw asLegacy(legacy, e);
        }
    }

    /** {@code e}, a legacy TDS's refusal where it is a missing column {@code legacy} names by a string; else itself. */
    private static TypeInferenceException asLegacy(AppliedFunction legacy, TypeInferenceException e) {
        // the missing column's record, through the frames and the causes it was raised under (the kernel's "in call
        // to ..., argument n" re-raises with it as the cause)
        ErrorRecord r = null;
        for (Throwable c = e; c != null && r == null; c = c.getCause()) {
            if (c instanceof com.legend.error.LegendError le && le.record() != null && le.record().values().size() >= 2
                    && (le.record().code() == CompileKind.COLUMN_UNKNOWN
                            || le.record().code() == CompileKind.ROW_COLUMN_UNKNOWN)) {
                r = le.record();
            }
        }
        if (r == null) {
            return e;
        }
        String column = r.values().get(0);
        Set<String> written = new java.util.HashSet<>();
        strings(legacy, written);
        if (!written.contains(column) && !written.contains(TdsDesugars.stripQuotes(column))) {
            return e;
        }
        return new TypeInferenceException(CompileKind.LEGACY_TDS_COLUMN, List.of(column, r.values().get(1)));
    }

    /** The strings written anywhere in {@code vs}, as written and with their quotes stripped. */
    private static void strings(ValueSpecification vs, Set<String> into) {
        if (vs instanceof CString s) {
            into.add(s.value());
            into.add(TdsDesugars.stripQuotes(s.value()));
            return;
        }
        for (ValueSpecification child : vs.children()) {
            strings(child, into);
        }
    }
}
