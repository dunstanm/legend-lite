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
 * runs ({@link CompileKind#LEGACY_TDS_COLUMN}, raised at run). Each legacy TDS call types its relation form inside
 * {@link #typed}, which refuses a column in that kind where the call's own SOURCE, typed alone, lacks a column the
 * call writes as a string; any other error, its source's first (a Relation's {@code $r.nope}, a {@code select} of a
 * column the table lacks), is its own. The compile check holds the kind in the edition that types every body in full,
 * and leaves it to the first query in the others ({@code SpecCompiler.checkEveryBody}). The typing is the same in
 * every edition.
 */
final class LegacyTdsColumns {

    private LegacyTdsColumns() {
    }

    /** {@code typing}'s answer, {@code legacy}'s relation form, a legacy TDS's: a
     *  column {@code legacy}, a legacy TDS call, names by a string and its source lacks, refused as a legacy TDS's
     *  ({@link CompileKind#LEGACY_TDS_COLUMN}). {@code t} and {@code env} type the source alone where a refusal asks
     *  whose it is, never on the way that answers. */
    static TypedSpec typed(Typer t, Env env, AppliedFunction legacy, Supplier<TypedSpec> typing) {
        // the relation a legacy TDS call returns is a legacy TDS, as its upstream declaration says
        return legacyTds(cell(t, env, legacy, typing));
    }

    /** {@code typing}'s answer as it is, for a legacy row getter, {@code legacy} ({@code $r.getString('c')}), whose
     *  cell is no relation to mark, or for a form that may decline the call and answer nothing (a getter's desugar, a
     *  join of shared keys); a column it names by a string and its source lacks, refused as {@link #typed} refuses
     *  one. */
    static TypedSpec cell(Typer t, Env env, AppliedFunction legacy, Supplier<TypedSpec> typing) {
        try {
            return typing.get();
        } catch (TypeInferenceException e) {
            throw asLegacy(t, env, legacy, e);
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

    /** {@code e}, a legacy TDS's refusal where it is a missing column {@code legacy} names by a string and its source,
     *  typed alone, lacks; else itself. */
    private static TypeInferenceException asLegacy(Typer t, Env env, AppliedFunction legacy, TypeInferenceException e) {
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
        // the column is the call's own where the call names it by a string in its own arguments, after its source
        // (its column names, its specs, a getter in its lambdas), and no column read by name there mentions it (a
        // row's property, a column spec: a relation's own read, refused by its own rule). Its source, the first
        // argument, is never the call's: a Relation's $r.nope == 'nope' there is the Relation's error, and a class's
        // $p.age there reads no column at all
        Set<String> named = new java.util.HashSet<>();
        Set<String> read = new java.util.HashSet<>();
        List<ValueSpecification> arguments = legacy.parameters();
        for (int i = 1; i < arguments.size(); i++) {
            strings(arguments.get(i), named);
            mentions(arguments.get(i), read);
        }
        String bare = TdsDesugars.stripQuotes(column);
        if (!(named.contains(column) || named.contains(bare)) || read.contains(column) || read.contains(bare)) {
            return e;
        }
        // whose the missing column is: the call's own names' only where its source types alone and lacks the column
        // (PR #407's second audit, its must-fix B: an error the source raises, a Relation's $r.nope or a select of a
        // column its table lacks, was relabelled where the call happened to write the same name). Typed again on this
        // refusal's way alone: the source typed once already, inside the relation form, on the way that answers
        TypedSpec source;
        try {
            source = t.synth(arguments.get(0), env);
        } catch (com.legend.error.LegendCompileException | com.legend.error.NotImplementedException sourceError) {
            // the source's own refusal (its error, or a gap of lite's in it): never this call's names'
            return e;
        }
        if (!(Type.schemaView(source.info().type()) instanceof Type.RelationType row) || row.isLateBound()
                || row.columns().stream().anyMatch(c -> c.name().equals(column)
                        || TdsDesugars.stripQuotes(c.name()).equals(bare))) {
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

    /** The columns {@code vs} reads by name anywhere: a property read ({@code $r.nope}) and a column spec
     *  ({@code ~nope}), as written and with their quotes stripped. */
    private static void mentions(ValueSpecification vs, Set<String> into) {
        String name = vs instanceof com.legend.protocol.spec.AppliedProperty p ? p.property()
                : vs instanceof com.legend.protocol.spec.ColSpec c ? c.name() : null;
        if (name != null) {
            into.add(name);
            into.add(TdsDesugars.stripQuotes(name));
        }
        for (ValueSpecification child : vs.children()) {
            mentions(child, into);
        }
    }
}
