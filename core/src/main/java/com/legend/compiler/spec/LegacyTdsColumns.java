package com.legend.compiler.spec;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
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
 * runs ({@link CompileKind#LEGACY_TDS_COLUMN}, raised at run). Each legacy TDS call types its SOURCES first, alone, each
 * once: the relations it names columns of (a join's two, any other call's one; a row getter's row). An error there is
 * the source's own and is never this call's (a Relation's {@code $r.nope}, a {@code select} of a column its table
 * lacks). The call then types its relation form over the sources as typed ({@link Typer#withPretyped}), and a column it
 * writes as a string that a source lacks is refused in that kind. The compile check holds the kind in the edition that
 * types every body in full, and leaves it to the first query in the others ({@code SpecCompiler.checkEveryBody}). The
 * typing is the same in every edition.
 *
 * <p>Until 2026-12-21 the call typed its form first and, on a missing column, typed its first argument again to ask
 * whose the column was: a join's right source was never asked (its key, written as a string, was refused on every
 * edition), and each nested legacy call typed its source again on the refusal's way, so a refusal under n of them took
 * 2^n typings (PR #407's third audit, its must-fix B' and should-fix S1).
 */
final class LegacyTdsColumns {

    private LegacyTdsColumns() {
    }

    /** The relations a legacy TDS call names columns of, each by its own node, as typed alone. */
    record Sources(java.util.IdentityHashMap<ValueSpecification, TypedSpec> typed) {
        /** The one source {@code node}, typed as {@code typed} (a getter's row, typed by the getter already). */
        static Sources of(ValueSpecification node, TypedSpec typed) {
            java.util.IdentityHashMap<ValueSpecification, TypedSpec> one = new java.util.IdentityHashMap<>();
            one.put(node, typed);
            return new Sources(one);
        }
    }

    /** The first {@code count} arguments of {@code legacy}, its sources, each typed alone: an error there is the
     *  source's, raised as it is. */
    static Sources sources(Typer t, Env env, AppliedFunction legacy, int count) {
        java.util.IdentityHashMap<ValueSpecification, TypedSpec> typed = new java.util.IdentityHashMap<>();
        for (int i = 0; i < count; i++) {
            ValueSpecification source = legacy.parameters().get(i);
            typed.put(source, t.synth(source, env));
        }
        return new Sources(typed);
    }

    /** {@code typing}'s answer, {@code legacy}'s relation form, a legacy TDS's ({@link #legacyTds}), over its first
     *  {@code sources} arguments typed first: a column {@code legacy} names by a string and a source lacks, refused as
     *  a legacy TDS's ({@link CompileKind#LEGACY_TDS_COLUMN}). */
    static TypedSpec typed(Typer t, Env env, AppliedFunction legacy, int sources, Supplier<TypedSpec> typing) {
        return typed(t, legacy, sources(t, env, legacy, sources), typing);
    }

    /** {@link #typed(Typer, Env, AppliedFunction, int, Supplier)} over sources typed already. */
    static TypedSpec typed(Typer t, AppliedFunction legacy, Sources sources, Supplier<TypedSpec> typing) {
        // the relation a legacy TDS call returns is a legacy TDS, as its upstream declaration says
        return legacyTds(cell(t, legacy, sources, typing));
    }

    /** {@code typing}'s answer as it is, over {@code sources} typed already, for a legacy row getter ({@code
     *  $r.getString('c')}), whose cell is no relation to mark, or for a form that may decline the call and answer
     *  nothing (a join of shared keys); a column it names by a string and a source lacks, refused as {@link #typed}
     *  refuses one. */
    static TypedSpec cell(Typer t, AppliedFunction legacy, Sources sources, Supplier<TypedSpec> typing) {
        try {
            return t.withPretyped(sources.typed(), typing);
        } catch (TypeInferenceException e) {
            throw asLegacy(legacy, sources, e);
        }
    }

    /** {@code s}, where it is a relation, as a legacy TDS's ({@link Type.RelationType#legacyTds}): what a legacy TDS
     *  call, or a function declared to return a {@code TabularDataSet}, makes. */
    static TypedSpec legacyTds(TypedSpec s) {
        ExprType marked = legacyTds(s.info());
        return marked == s.info() ? s : s.withInfo(marked);
    }

    /** {@code e}, where it is a relation's, as a legacy TDS's. */
    static ExprType legacyTds(ExprType e) {
        if (Type.schemaView(e.type()) == null || Type.isLegacyTds(e.type())) {
            return e;
        }
        return new ExprType(Type.legacyTdsOf(e.type()), e.multiplicity());
    }

    /** {@code e}, a legacy TDS's refusal where it is a missing column {@code legacy} names by a string and one of its
     *  {@code sources}, typed, lacks; else itself. The sources typed before the call, so no error of theirs is here. */
    private static TypeInferenceException asLegacy(AppliedFunction legacy, Sources sources, TypeInferenceException e) {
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
        // the column is the call's own where the call names it by a string in its own arguments, outside its sources
        // (its column names, its specs, a getter in its lambdas), and no column read by name there mentions it (a
        // row's property, a column spec: a relation's own read, refused by its own rule)
        Set<String> named = new java.util.HashSet<>();
        Set<String> read = new java.util.HashSet<>();
        for (ValueSpecification argument : legacy.parameters()) {
            strings(argument, sources, named);
            mentions(argument, sources, read);
        }
        String bare = TdsDesugars.stripQuotes(column);
        if (!(named.contains(column) || named.contains(bare)) || read.contains(column) || read.contains(bare)) {
            return e;
        }
        // whose the missing column is: the call's own name, where a source it names columns of lacks it (a join's
        // key its right source lacks as well as its left: PR #407's third audit, B')
        for (TypedSpec source : sources.typed().values()) {
            if (Type.schemaView(source.info().type()) instanceof Type.RelationType row && !row.isLateBound()
                    && row.columns().stream().noneMatch(c -> c.name().equals(column)
                            || TdsDesugars.stripQuotes(c.name()).equals(bare))) {
                return new TypeInferenceException(CompileKind.LEGACY_TDS_COLUMN, List.of(column, r.values().get(1)));
            }
        }
        return e;
    }

    /** The strings written anywhere in {@code vs} outside the {@code sources}, as written and with their quotes
     *  stripped. */
    private static void strings(ValueSpecification vs, Sources sources, Set<String> into) {
        if (sources.typed().containsKey(vs)) {
            return;
        }
        if (vs instanceof CString s) {
            into.add(s.value());
            into.add(TdsDesugars.stripQuotes(s.value()));
            return;
        }
        for (ValueSpecification child : vs.children()) {
            strings(child, sources, into);
        }
    }

    /** The columns {@code vs} reads by name anywhere outside the {@code sources}: a property read ({@code $r.nope}) and
     *  a column spec ({@code ~nope}), as written and with their quotes stripped. */
    private static void mentions(ValueSpecification vs, Sources sources, Set<String> into) {
        if (sources.typed().containsKey(vs)) {
            return;
        }
        String name = vs instanceof com.legend.protocol.spec.AppliedProperty p ? p.property()
                : vs instanceof com.legend.protocol.spec.ColSpec c ? c.name() : null;
        if (name != null) {
            into.add(name);
            into.add(TdsDesugars.stripQuotes(name));
        }
        for (ValueSpecification child : vs.children()) {
            mentions(child, sources, into);
        }
    }
}
