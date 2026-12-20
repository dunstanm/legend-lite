package com.legend.compiler.spec;

import com.legend.error.TypeInferenceException;

import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedConcatenate;
import com.legend.compiler.spec.typed.TypedRename;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.ResolvedNames;
import com.legend.builtin.TdsLegacy;
import com.legend.compiler.spec.edition.EditionRules;
import com.legend.platform.CoreFn;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.CString;
import com.legend.protocol.spec.ColSpec;
import com.legend.protocol.spec.ColSpecArray;
import com.legend.protocol.spec.EnumValue;
import com.legend.protocol.spec.PureCollection;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.ArrayList;
import java.util.List;

/**
 * Relation {@code concatenate} (engine {@code ConcatenateChecker}, SQL
 * {@code UNION ALL}).
 *
 * <p>POSITIONAL rule (user ruling 2026-09-05, batch 72a): two relation
 * operands unite BY POSITION — same arity, position-wise compatible column
 * types, the LEFT operand's names — exactly what the engine's relational
 * lowering does ({@code processConcatenate}, pureToSQLQuery.pure:2709:
 * the arms align into one {@code UNION ALL}; SQL names the union by its
 * first select). The in-memory {@code tds.pure:483-487} name assert is
 * that implementation's own runtime check, not the type rule of the lane
 * this compiles to. A right operand whose names differ is spelled as a
 * {@link TypedRename} onto the left's names, so the lowering and every
 * downstream schema read stay name-aligned. The relation rule is applied
 * here, never by loosening the generic {@code T}-binding (the
 * InferenceKernel wall stays for every other same-{@code T} signature).
 *
 * <p>The COLLECTION overload ({@code set1:T[*], set2:T[*]}) is a plain
 * value operation (SQL list concat), typed generically as before.
 */
final class ConcatenateChecker {

    private ConcatenateChecker() {
    }

    static TypedSpec check(Typer t, AppliedFunction af, Env env) {
        if (af.parameters().size() == 2
                && af.parameters().stream().noneMatch(DeferredArgs::deferredArg)) {
            // each argument types exactly ONCE (a second synth would
            // re-register typer state); the typed pair then picks the rule
            TypedSpec left = t.synth(af.parameters().get(0), env);
            TypedSpec right = t.synth(af.parameters().get(1), env);
            Type.RelationType ls = Type.relationSchema(left.info().type());
            if (ls != null) {
                // n-ary TDS concatenate (ledger cluster 22): p1->concatenate(
                // [p2, p3, p4]) — a relation-typed collection RHS (its own
                // info reads as the element relation at [*]) folds into a
                // LEFT-ASSOCIATIVE chain (engine tds.pure:480-496 returns
                // TabularDataSet[1]). Guard on ALL elements relation-typed so
                // a genuine scalar-collection concatenate is never captured.
                if (right instanceof TypedCollection tc) {
                    if (!tc.elements().isEmpty()
                            && tc.elements().stream().allMatch(e ->
                                    Type.relationSchema(e.info().type()) != null)) {
                        TypedSpec acc = left;
                        for (TypedSpec e : tc.elements()) {
                            acc = positional(acc, e);
                        }
                        return acc;
                    }
                } else if (Type.relationSchema(right.info().type()) != null) {
                    // two Relations unite by position or by name as the edition says; a legacy TDS on the left is no
                    // Relation (both upstreams leave its columns untyped): by position in every edition
                    if (EditionRules.concatenation(t.edition()) == EditionRules.Concatenation.BY_NAME
                            && !legacyTds(t, af.parameters().get(0), env)) {
                        sameNames(left, right);
                    }
                    return positional(left, right);
                }
            }
            return generic(t, t.checkGenericTyped(af, List.of(left, right)));
        }
        return generic(t, t.checkGeneric(af, env));
    }

    /** The COLLECTION overload (set1:T[*], set2:T[*]) is a plain value
     * operation (SQL list concat), not the relation set-op node. */
    private static TypedSpec generic(Typer t, Application a) {
        if (!Type.isRelation(a.out().type())) {
            return CallNodes.mint(t.ctx().implementations(), a.chosen(), a.args(), a.out());
        }
        return new TypedConcatenate(a.args().get(0), a.args().get(1), a.out());
    }

    /** {@code left UNION ALL right} by position: arity and column types
     * must agree slot for slot; the right operand renames onto the left's
     * names when they differ. The result carries the LEFT schema at [1]. */
    private static TypedSpec positional(TypedSpec left, TypedSpec right) {
        Type.RelationType ls = java.util.Objects.requireNonNull(
                Type.relationSchema(left.info().type()));
        Type.RelationType rs = java.util.Objects.requireNonNull(
                Type.relationSchema(right.info().type()));
        // ARITY (batch 84): the engine's TDS concatenate is schema-erased
        // (TabularDataSet) — a width mismatch COMPILES there and fails only
        // when the database unites the selects; a lineage query that never
        // executes (scanRelations testTdsJoinConcatenateAndJoin: 7 vs 6
        // columns) must type. The common prefix aligns positionally, the
        // result carries the LEFT schema, and the database judges the arity
        // loudly at execution (a UNION arity error, never silent rows).
        int common = Math.min(ls.columns().size(), rs.columns().size());
        List<TypedRename.ColRename> renames = new ArrayList<>();
        for (int i = 0; i < common; i++) {
            Type.Column lc = ls.columns().get(i);
            Type.Column rc = rs.columns().get(i);
            if (!compatible(lc.type(), rc.type())) {
                throw new TypeInferenceException("concatenate: column " + (i + 1)
                        + " ('" + lc.name() + "' " + lc.type().typeName()
                        + ") cannot unite with '" + rc.name() + "' "
                        + rc.type().typeName() + " (position-wise types must agree)");
            }
            if (!lc.name().equals(rc.name())) {
                renames.add(new TypedRename.ColRename(rc.name(), lc.name()));
            }
        }
        // the union's column stamps are both sides' (TypedConcatenate.unionInfo, 2026-10-14)
        ExprType one = TypedConcatenate.unionInfo(left, right, Multiplicity.Bounded.ONE);
        TypedSpec aligned = renames.isEmpty() ? right : new TypedRename(right, renames, one);
        return new TypedConcatenate(left, aligned, one);
    }

    /** Two Relations concatenated by name: each column of their common prefix named alike, as legend-engine and
     *  legend-pure require (legend-pure's {@code _RelationType.canConcatenate}, by position over the shorter). */
    private static void sameNames(TypedSpec left, TypedSpec right) {
        Type.RelationType ls = java.util.Objects.requireNonNull(Type.relationSchema(left.info().type()));
        Type.RelationType rs = java.util.Objects.requireNonNull(Type.relationSchema(right.info().type()));
        int common = Math.min(ls.columns().size(), rs.columns().size());
        for (int i = 0; i < common; i++) {
            String l = ls.columns().get(i).name();
            String r = rs.columns().get(i).name();
            if (!l.equals(r)) {
                throw new TypeInferenceException("concatenate: the relations " + ls.typeName() + " and "
                        + rs.typeName() + " differ by name: column " + (i + 1) + " is '" + r + "' where the left's is '"
                        + l + "'");
            }
        }
    }

    /** The legacy TDS API's functions of its own, which no Relation is given to. */
    private static final List<TdsLegacy> LEGACY_ONLY = List.of(TdsLegacy.OLAP_GROUP_BY, TdsLegacy.RESTRICT,
            TdsLegacy.RESTRICT_DISTINCT, TdsLegacy.RENAME_COLUMN, TdsLegacy.RENAME_COLUMNS,
            TdsLegacy.PROJECT_WITH_COLUMN_SUBSET);

    /** The legacy TDS API's column specs written as calls. */
    private static final List<TdsLegacy> LEGACY_SPECS = List.of(TdsLegacy.COL, TdsLegacy.AGG, TdsLegacy.FUNC);

    /**
     * Whether {@code operand}, as written, is a LEGACY TDS (legend-engine's {@code TabularDataSet}, whose concatenate
     * leaves its columns untyped). Followed down each call's first argument, and through a let's binding, until one
     * decides: {@code tableToTDS} and the legacy API's own functions ({@code restrict}, {@code renameColumns},
     * {@code olapGroupBy}, ...) are a legacy TDS, a table's reference ({@code #>{db.T}#}) a Relation; a platform form
     * shared by both APIs ({@code project}, {@code groupBy}, {@code extend}, {@code sort}, {@code join}) is a Relation
     * given the relation API's column specs ({@code ~col}), a legacy TDS given the legacy API's (a column's name as a
     * string, a list of them, {@code col}, {@code agg}, a sort by name, a {@code JoinType}), and passes on given
     * neither ({@code filter}, {@code limit}); any other call passes on. What is declared decides first (the design,
     * {@code docs/designs/2026-12-20-legacy-tds-by-edition.md}: "a legacy TDS call, or a function or parameter
     * declared {@code TabularDataSet}, is a TDS"): a call of a function whose overload of that many parameters
     * returns a {@code TabularDataSet}; an {@code if} is a TDS where a branch is.
     */
    static boolean legacyTds(Typer t, ValueSpecification operand, Env env) {
        ValueSpecification at = operand;
        java.util.Set<ValueSpecification> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        while (seen.add(at)) {
            if (at instanceof Variable) {
                // a parameter declared TabularDataSet is lite's TabularDataSet class, never a Relation: no operand
                // the rule of two Relations meets
                ValueSpecification bound = env.resolveAlias(at);
                if (bound == at || bound instanceof Variable) {
                    return false;
                }
                at = bound;
                continue;
            }
            if (!(at instanceof AppliedFunction call)) {
                return false;
            }
            if (declaredTds(t, call)) {
                return true;
            }
            if (call.parameters().isEmpty()) {
                return false;
            }
            CoreFn form = ResolvedNames.form(call).orElse(null);
            if (form == CoreFn.IF) {
                // if(test, |then, |else): a TDS where a branch's value is one
                for (ValueSpecification branch : call.parameters().subList(1, call.parameters().size())) {
                    if (branch instanceof com.legend.protocol.spec.LambdaFunction lf && !lf.body().isEmpty()
                            && legacyTds(t, lf.body().get(lf.body().size() - 1), env)) {
                        return true;
                    }
                }
                return false;
            }
            if (form == CoreFn.TABLE_TO_TDS || LEGACY_ONLY.stream().anyMatch(f -> f.matches(call))) {
                return true;
            }
            if (form == CoreFn.TABLE_REFERENCE) {
                return false;
            }
            if (form != null) {
                List<ValueSpecification> specs = call.parameters().subList(1, call.parameters().size());
                for (ValueSpecification spec : specs) {
                    if (spec instanceof ColSpec || spec instanceof ColSpecArray) {
                        return false;
                    }
                }
                for (ValueSpecification spec : specs) {
                    if (legacySpec(spec)) {
                        return true;
                    }
                }
            }
            at = call.parameters().get(0);
        }
        return false;
    }

    /** Whether {@code call} calls a function declared to return a {@code TabularDataSet}: an overload of its name
     *  that takes as many parameters as it is given. */
    private static boolean declaredTds(Typer t, AppliedFunction call) {
        for (com.legend.compiler.element.TypedFunction overload : t.model().findFunction(call.function())) {
            if (overload.parameters().size() == call.parameters().size()
                    && PlatformTypes.isTdsType(overload.returnType())) {
                return true;
            }
        }
        return false;
    }

    /** A legacy TDS spec: a column's name as a string, a list holding one, {@code col}, {@code agg}, {@code func},
     *  {@code asc('a')} or {@code desc('a')}, or a {@code JoinType}. */
    private static boolean legacySpec(ValueSpecification v) {
        return switch (v) {
            case CString s -> true;
            case PureCollection c -> c.values().stream().anyMatch(ConcatenateChecker::legacySpec);
            case EnumValue e -> JoinChecker.legacyJoinType(e);
            case AppliedFunction f -> LEGACY_SPECS.stream().anyMatch(spec -> spec.matches(f))
                    || ResolvedNames.form(f).filter(d -> d == CoreFn.ASC || d == CoreFn.DESC).isPresent()
                            && f.parameters().stream().anyMatch(p -> p instanceof CString);
            default -> false;
        };
    }

    /** Same type, or two numerics (the database widens the union slot). */
    private static boolean compatible(Type a, Type b) {
        if (a.equals(b)) {
            return true;
        }
        return numeric(a) && numeric(b);
    }

    /** A number's type: a numeric primitive, or a decimal of a stated precision -- which unites with the others as a
     *  Decimal does (2026-10-17, the IQ island's differential fuzzer: a union of ABS of a BIGINT, a Decimal, and an
     *  integer branch widened to Decimal(38,18) failed to type). */
    private static boolean numeric(Type t) {
        return t instanceof Type.Primitive p && p.isNumeric() || t instanceof Type.PrecisionDecimal;
    }

}
