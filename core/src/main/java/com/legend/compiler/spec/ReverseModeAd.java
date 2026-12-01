// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.builtin.Pure;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedCDecimal;
import com.legend.compiler.spec.typed.TypedCFloat;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedColSpec;
import com.legend.compiler.spec.typed.TypedColSpecArray;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedExtend;
import com.legend.compiler.spec.typed.TypedFuncCol;
import com.legend.compiler.spec.typed.TypedFuncColSpec;
import com.legend.compiler.spec.typed.TypedIf;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedLet;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedPropertyAccess;
import com.legend.compiler.spec.typed.TypedSelect;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedSubst;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.error.NotImplementedException;
import com.legend.model.FunctionId;
import com.legend.model.NativeFunctionDefinition;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Compile-time reverse-mode Automatic Differentiation engine for
 * {@code meta::legend::lite::vjp} and {@code meta::legend::lite::diff} in
 * Phase G&frac12; ({@link UserCallInliner}).
 *
 * <h2>Tape representation &amp; O(|G|) DAG sharing</h2>
 * <ul>
 *   <li><b>Scalar {@code diff({x | expr}, point)}</b>: records a hash-consed
 *       Wengert tape of the computation, runs the reverse-mode adjoint sweep
 *       from seed {@code 1.0}, and emits a closed-form scalar {@link TypedSpec}
 *       evaluated at {@code point} (deduplicated on FROM-less selects by
 *       {@code LetBinding.bindRepeats}).</li>
 *   <li><b>Relational {@code rel->vjp(~val: r | expr, ~wrt[, ~seed])}</b>:
 *       records the hash-consed forward Wengert tape (deduplicating shared AST
 *       subtrees via {@link IdentityHashMap} and identical ops via structural
 *       hash-consing), materializes reused / transcendental / branch-condition /
 *       {@code erf}-argument nodes into compact level-grouped forward
 *       {@link TypedExtend} stages ({@code __adK_vN}), runs the reverse-mode VJP
 *       sweep into staged backward adjoint columns ({@code __adK_bN}), emits the
 *       primal column {@code val} and gradient columns {@code d_<col>}, and
 *       projects away all scratch {@code __adK_*} columns via
 *       {@link TypedSelect}. Branch-guarded nodes are wrapped in lazy
 *       {@code if(guard, ..., 0.0)} on both forward and backward passes so
 *       untaken arms never raise domain errors ({@code log(&lt;=0)},
 *       {@code 1/0}, etc.).</li>
 * </ul>
 */
final class ReverseModeAd {

    private static final ExprType FLOAT_ONE = ExprType.one(Type.Primitive.FLOAT);
    private static final ExprType BOOL_ONE = ExprType.one(Type.Primitive.BOOLEAN);
    private static final BigInteger BI_TWO = BigInteger.valueOf(2);
    private static final BigDecimal BD_TWO = BigDecimal.valueOf(2);

    private enum Op {
        INPUT, CONST, COND,
        ADD, SUB, NEG, MUL, DIV,
        EXP, LOG, LOG10, SQRT, CBRT, POW, ERF,
        SIN, COS, TAN, ASIN, ACOS, ATAN, ATAN2,
        SINH, COSH, TANH,
        ABS, MAX, MIN, IF, ZERO_DERIV
    }

    private record Guard(int condNodeId, boolean takeThen, @com.legend.base.Nullable Guard parent) {
    }

    private record CanonicalKey(
            Op op,
            int inputIndex,
            @com.legend.base.Nullable Guard guard,
            int a0,
            int a1,
            int a2) {
    }

    private static final class TapeNode {
        final int id;
        final Op op;
        final int[] args;
        final @com.legend.base.Nullable TypedSpec expr;
        final List<Integer> condDeps;
        final int inputIdx;
        final boolean requiresGrad;
        final @com.legend.base.Nullable Guard guard;
        int fwdDepth;
        int useCount;
        boolean fwdMaterialized;
        int fwdStage = -1;
        String fwdColName = "";

        TapeNode(int id, Op op, int[] args, @com.legend.base.Nullable TypedSpec expr,
                 List<Integer> condDeps, int inputIdx,
                 boolean requiresGrad, @com.legend.base.Nullable Guard guard, int fwdDepth) {
            this.id = id;
            this.op = op;
            this.args = args;
            this.expr = expr;
            this.condDeps = condDeps;
            this.inputIdx = inputIdx;
            this.requiresGrad = requiresGrad;
            this.guard = guard;
            this.fwdDepth = fwdDepth;
        }
    }

    private ReverseModeAd() {
    }

    // =====================================================================
    // Public entry points called by UserCallInliner (Phase G½)
    // =====================================================================

    /** Expands {@code diff({x | expr}, point)} into a float scalar expression using the reverse-mode engine. */
    static TypedSpec expandDiff(ModelContext ctx, List<TypedSpec> args) {
        if (args.size() != 2 || !(args.get(0) instanceof TypedLambda lam) || lam.parameters().size() != 1) {
            throw new NotImplementedException("diff expects a single-parameter lambda and an evaluation point, got "
                    + (args.isEmpty() ? "no arguments" : args.get(0).getClass().getSimpleName()));
        }
        String param = lam.parameters().get(0);
        AdEngine engine = new AdEngine(ctx, param, List.of(param), Map.of(param, 0), true);
        int outputId = engine.tapeLambda(lam);
        TypedSpec seed = engine.lit(1.0);
        engine.runBackwardScalar(outputId, seed);
        TypedSpec deriv = engine.scalarGradient(0);
        TypedSpec point = promoteToFloat(ctx, args.get(1));
        TypedSpec evaluated = TypedSubst.apply(deriv, Map.of(param, point));
        return promoteToFloat(ctx, evaluated);
    }

    /** Expands {@code rel->vjp(~val: r | expr, ~wrt[, ~seed])} into staged {@link TypedExtend}s + {@link TypedSelect}. */
    static TypedSpec expandVjp(ModelContext ctx, TypedNativeCall call, List<TypedSpec> args) {
        if (args.size() != 3 && args.size() != 4) {
            throw new NotImplementedException("vjp expects 3 or 4 arguments, got " + args.size());
        }
        TypedSpec source = args.get(0);
        if (!(args.get(1) instanceof TypedFuncColSpec fcs)) {
            throw new NotImplementedException("vjp expects TypedFuncColSpec as second argument");
        }
        TypedFuncCol valCol = fcs.col();
        TypedLambda lam = valCol.fn();
        if (lam.parameters().size() != 1) {
            throw new NotImplementedException("vjp lambda must have 1 row parameter");
        }
        String rowParam = lam.parameters().get(0);

        List<String> wrtCols = switch (args.get(2)) {
            case TypedColSpec cs -> List.of(cs.name());
            case TypedColSpecArray csa -> csa.names();
            default -> throw new NotImplementedException(
                    "vjp expects TypedColSpec or TypedColSpecArray as wrt argument");
        };
        @com.legend.base.Nullable String seedCol = null;
        if (args.size() == 4) {
            if (!(args.get(3) instanceof TypedColSpec seedSpec)) {
                throw new NotImplementedException("vjp expects TypedColSpec as seed argument");
            }
            seedCol = seedSpec.name();
        }
        if (!(Type.schemaView(source.info().type()) instanceof Type.RelationType baseSchema)) {
            throw new NotImplementedException("vjp source must be a Relation");
        }

        Map<String, Integer> colToInput = new LinkedHashMap<>();
        for (int i = 0; i < wrtCols.size(); i++) {
            colToInput.put(wrtCols.get(i), i);
        }

        AdEngine engine = new AdEngine(ctx, rowParam, wrtCols, colToInput, false);
        int outputId = engine.tapeLambda(lam);
        return engine.emitStagedVjp(source, baseSchema, valCol.name(), wrtCols, seedCol, outputId, call.info());
    }

    // =====================================================================
    // AD Engine (Tape Builder + Reverse Sweep + Staged Relational Emitter)
    // =====================================================================

    private static final class AdEngine {
        private final ModelContext ctx;
        private final String paramName;
        private final List<String> inputNames;
        private final Map<String, Integer> inputByName;
        private final boolean scalarMode;

        private final List<TapeNode> nodes = new ArrayList<>();
        private final int[] inputNodeIds;
        private final IdentityHashMap<TypedSpec, Map<Guard, Integer>> byIdentity = new IdentityHashMap<>();
        private final Map<CanonicalKey, Integer> byKey = new HashMap<>();
        private final Map<String, Integer> localLets = new HashMap<>();

        // Backward sweep state (populated in runBackward*)
        private final List<List<TypedSpec>> incomingAdjoints = new ArrayList<>();
        private final Map<Integer, TypedSpec> bwdExpr = new HashMap<>();
        private final Map<Integer, String> bwdColName = new HashMap<>();
        private final Map<Integer, Integer> bwdStage = new HashMap<>();

        AdEngine(ModelContext ctx, String paramName, List<String> inputNames,
                 Map<String, Integer> inputByName, boolean scalarMode) {
            this.ctx = ctx;
            this.paramName = paramName;
            this.inputNames = inputNames;
            this.inputByName = inputByName;
            this.scalarMode = scalarMode;
            this.inputNodeIds = new int[inputNames.size()];
            Arrays.fill(this.inputNodeIds, -1);
        }

        int tapeLambda(TypedLambda lam) {
            List<TypedSpec> stmts = lam.body();
            for (int i = 0; i < stmts.size() - 1; i++) {
                if (!(stmts.get(i) instanceof TypedLet let)) {
                    throw new NotImplementedException("AD lambda body contains non-let intermediate statement: "
                            + stmts.get(i).getClass().getSimpleName());
                }
                int rhsId = tape(let.value(), null);
                localLets.put(let.name(), rhsId);
            }
            TypedSpec last = stmts.get(stmts.size() - 1);
            TypedSpec target = last instanceof TypedLet let ? let.value() : last;
            int outId = tape(target, null);
            nodes.get(outId).useCount++;
            return outId;
        }

        private int tape(TypedSpec raw, @com.legend.base.Nullable Guard guard) {
            Map<Guard, Integer> guardMap = byIdentity.get(raw);
            if (guardMap != null && guardMap.containsKey(guard)) {
                return guardMap.get(guard);
            }
            int id = tapeUncached(raw, guard);
            byIdentity.computeIfAbsent(raw, k -> new HashMap<>()).put(guard, id);
            return id;
        }

        private int tapeUncached(TypedSpec raw, @com.legend.base.Nullable Guard guard) {
            // Unwrap local let references first so let-bound DAG sharing stays intact
            if (raw instanceof TypedVariable tv) {
                Integer letId = localLets.get(tv.name());
                if (letId != null) {
                    return letId;
                }
                if (scalarMode) {
                    Integer idx = inputByName.get(tv.name());
                    if (idx != null) {
                        return getOrMakeInput(idx, tv);
                    }
                }
                return makeConst(raw, guard);
            }

            if (!scalarMode && raw instanceof TypedPropertyAccess tpa
                    && tpa.source() instanceof TypedVariable tv
                    && tv.name().equals(paramName)) {
                Integer idx = inputByName.get(tpa.property());
                if (idx != null) {
                    return getOrMakeInput(idx, tpa);
                }
                return makeConst(raw, guard);
            }

            // Transparent numeric coercion / multiplicity wrappers
            if (raw instanceof TypedCast tc) {
                return tape(tc.source(), guard);
            }
            if (raw instanceof TypedNativeCall nc) {
                FunctionId id = nc.callee().id();
                if ((Pure.isToOneCall(nc.callee().qualifiedName())
                        || Pure.AT_MATH_TO_FLOAT.contains(id)
                        || Pure.AT_MATH_TO_DECIMAL.contains(id))
                        && nc.args().size() == 1) {
                    return tape(nc.args().get(0), guard);
                }
            }

            if (!dependsOnDifferentiatedInput(raw)) {
                return makeConst(raw, guard);
            }

            if (raw instanceof TypedIf ti) {
                if (ti.elseBranch().isEmpty()) {
                    throw new NotImplementedException("AD: if() without else branch is not differentiable");
                }
                int condId = tapeCond(ti.condition(), guard);
                Guard thenGuard = new Guard(condId, true, guard);
                Guard elseGuard = new Guard(condId, false, guard);
                int thenId = tape(ti.thenBranch(), thenGuard);
                int elseId = tape(ti.elseBranch().get(), elseGuard);
                return emitOp(Op.IF, guard, condId, thenId, elseId);
            }

            if (raw instanceof TypedNativeCall nc) {
                FunctionId id = nc.callee().id();
                List<TypedSpec> args = nc.args();
                if (Pure.AT_MATH_PLUS.contains(id)) {
                    return tapePlus(args, guard);
                }
                if (Pure.AT_MATH_MINUS.contains(id)) {
                    return tapeMinus(args, guard);
                }
                if (Pure.AT_MATH_TIMES.contains(id)) {
                    return tapeTimes(args, guard);
                }
                if (Pure.AT_MATH_DIVIDE.contains(id) && args.size() == 2) {
                    int u = tape(args.get(0), guard);
                    int v = tape(args.get(1), guard);
                    return emitOp(Op.DIV, guard, u, v);
                }
                if (Pure.AT_MATH_EXP.contains(id)) {
                    return emitOp(Op.EXP, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_LOG.contains(id)) {
                    return emitOp(Op.LOG, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_LOG10.contains(id)) {
                    return emitOp(Op.LOG10, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_SQRT.contains(id)) {
                    return emitOp(Op.SQRT, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_CBRT.contains(id)) {
                    return emitOp(Op.CBRT, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_POW.contains(id)) {
                    return emitOp(Op.POW, guard, tape(args.get(0), guard), tape(args.get(1), guard));
                }
                if (Pure.AT_LEGEND_LITE_ERF.contains(id)) {
                    return emitOp(Op.ERF, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_SIN.contains(id)) {
                    return emitOp(Op.SIN, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_COS.contains(id)) {
                    return emitOp(Op.COS, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_TAN.contains(id)) {
                    return emitOp(Op.TAN, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_ASIN.contains(id)) {
                    return emitOp(Op.ASIN, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_ACOS.contains(id)) {
                    return emitOp(Op.ACOS, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_ATAN.contains(id)) {
                    return emitOp(Op.ATAN, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_ATAN2.contains(id)) {
                    return emitOp(Op.ATAN2, guard, tape(args.get(0), guard), tape(args.get(1), guard));
                }
                if (Pure.AT_MATH_SINH.contains(id)) {
                    return emitOp(Op.SINH, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_COSH.contains(id)) {
                    return emitOp(Op.COSH, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_TANH.contains(id)) {
                    return emitOp(Op.TANH, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_ABS.contains(id)) {
                    return emitOp(Op.ABS, guard, tape(args.get(0), guard));
                }
                if (Pure.AT_MATH_MAX.contains(id)) {
                    return tapeMinMax(Op.MAX, args, guard);
                }
                if (Pure.AT_MATH_MIN.contains(id)) {
                    return tapeMinMax(Op.MIN, args, guard);
                }
                if (Pure.AT_MATH_SIGN.contains(id)
                        || Pure.AT_MATH_FLOOR.contains(id)
                        || Pure.AT_MATH_CEILING.contains(id)
                        || Pure.AT_MATH_ROUND.contains(id)) {
                    return makeZeroDerivCall(nc, guard);
                }
                throw new NotImplementedException(
                        "AD: cannot differentiate native function '" + nc.callee().qualifiedName() + "'");
            }
            throw new NotImplementedException(
                    "AD: unsupported expression construct '" + raw.getClass().getSimpleName() + "'");
        }

        private int tapePlus(List<TypedSpec> args, @com.legend.base.Nullable Guard guard) {
            if (args.size() == 1 && args.get(0) instanceof TypedCollection tc) {
                List<TypedSpec> els = tc.elements();
                if (els.isEmpty()) {
                    return makeConst(lit(0.0), guard);
                }
                int acc = tape(els.get(0), guard);
                for (int i = 1; i < els.size(); i++) {
                    acc = emitOp(Op.ADD, guard, acc, tape(els.get(i), guard));
                }
                return acc;
            }
            return tape(args.get(0), guard);
        }

        private int tapeMinus(List<TypedSpec> args, @com.legend.base.Nullable Guard guard) {
            if (args.size() == 1 && args.get(0) instanceof TypedCollection tc) {
                List<TypedSpec> els = tc.elements();
                if (els.isEmpty()) {
                    return makeConst(lit(0.0), guard);
                }
                if (els.size() == 1) {
                    return emitOp(Op.NEG, guard, tape(els.get(0), guard));
                }
                int acc = tape(els.get(0), guard);
                for (int i = 1; i < els.size(); i++) {
                    acc = emitOp(Op.SUB, guard, acc, tape(els.get(i), guard));
                }
                return acc;
            }
            return emitOp(Op.NEG, guard, tape(args.get(0), guard));
        }

        private int tapeTimes(List<TypedSpec> args, @com.legend.base.Nullable Guard guard) {
            if (args.size() == 1 && args.get(0) instanceof TypedCollection tc) {
                List<TypedSpec> els = tc.elements();
                if (els.isEmpty()) {
                    return makeConst(lit(1.0), guard);
                }
                int acc = tape(els.get(0), guard);
                for (int i = 1; i < els.size(); i++) {
                    acc = emitOp(Op.MUL, guard, acc, tape(els.get(i), guard));
                }
                return acc;
            }
            return tape(args.get(0), guard);
        }

        private int tapeMinMax(Op op, List<TypedSpec> args, @com.legend.base.Nullable Guard guard) {
            if (args.size() == 2) {
                return emitOp(op, guard, tape(args.get(0), guard), tape(args.get(1), guard));
            }
            if (args.size() == 1 && args.get(0) instanceof TypedCollection tc && !tc.elements().isEmpty()) {
                List<TypedSpec> els = tc.elements();
                int acc = tape(els.get(0), guard);
                for (int i = 1; i < els.size(); i++) {
                    acc = emitOp(op, guard, acc, tape(els.get(i), guard));
                }
                return acc;
            }
            throw new NotImplementedException("AD: min/max requires 2 operands or non-empty collection");
        }

        private int getOrMakeInput(int inputIdx, TypedSpec expr) {
            if (inputNodeIds[inputIdx] >= 0) {
                return inputNodeIds[inputIdx];
            }
            int id = nodes.size();
            TypedSpec norm = promoteToFloat(ctx, expr);
            nodes.add(new TapeNode(id, Op.INPUT, new int[0], norm, List.of(), inputIdx, true, null, 0));
            inputNodeIds[inputIdx] = id;
            return id;
        }

        private int makeConst(TypedSpec raw, @com.legend.base.Nullable Guard guard) {
            int id = nodes.size();
            TypedSpec promoted = promoteToFloat(ctx, substituteLets(raw));
            nodes.add(new TapeNode(id, Op.CONST, new int[0], promoted, List.of(), -1, false, guard, 0));
            return id;
        }

        private int makeZeroDerivCall(TypedNativeCall nc, @com.legend.base.Nullable Guard guard) {
            List<Integer> depIds = new ArrayList<>();
            List<TypedSpec> templatizedArgs = new ArrayList<>(nc.args().size());
            for (TypedSpec a : nc.args()) {
                if (isNumericType(a.info().type())) {
                    int aid = tape(a, guard);
                    nodes.get(aid).useCount++;
                    int slot = depIds.size();
                    depIds.add(aid);
                    templatizedArgs.add(new TypedVariable("__ad_arg_" + slot, FLOAT_ONE));
                } else {
                    templatizedArgs.add(substituteLets(a));
                }
            }
            TypedSpec templ = promoteToFloat(ctx, nc.withChildren(templatizedArgs));
            int depth = 0;
            for (int d : depIds) {
                depth = Math.max(depth, nodes.get(d).fwdDepth + 1);
            }
            int id = nodes.size();
            nodes.add(new TapeNode(id, Op.ZERO_DERIV, new int[0], templ, List.copyOf(depIds), -1, false, guard, depth));
            return id;
        }

        private int tapeCond(TypedSpec condExpr, @com.legend.base.Nullable Guard guard) {
            List<Integer> depIds = new ArrayList<>();
            TypedSpec templ = captureConditionDeps(condExpr, guard, depIds);
            int depth = 0;
            for (int d : depIds) {
                depth = Math.max(depth, nodes.get(d).fwdDepth + 1);
            }
            int id = nodes.size();
            nodes.add(new TapeNode(id, Op.COND, new int[0], templ, List.copyOf(depIds), -1, false, guard, depth));
            return id;
        }

        private TypedSpec captureConditionDeps(TypedSpec e, @com.legend.base.Nullable Guard guard, List<Integer> depIds) {
            if (isNumericType(e.info().type()) && dependsOnDifferentiatedInput(e)) {
                int aid = tape(e, guard);
                nodes.get(aid).useCount++;
                int slot = depIds.size();
                depIds.add(aid);
                return new TypedVariable("__ad_arg_" + slot, FLOAT_ONE);
            }
            return e.mapChildren(ch -> captureConditionDeps(ch, guard, depIds));
        }

        private int emitOp(Op op, @com.legend.base.Nullable Guard guard, int... childIds) {
            int a0 = childIds.length > 0 ? childIds[0] : -1;
            int a1 = childIds.length > 1 ? childIds[1] : -1;
            int a2 = childIds.length > 2 ? childIds[2] : -1;
            CanonicalKey key = new CanonicalKey(op, -1, guard, a0, a1, a2);
            Integer hit = byKey.get(key);
            if (hit != null) {
                return hit;
            }
            boolean req = false;
            int maxD = 0;
            for (int cid : childIds) {
                TapeNode cn = nodes.get(cid);
                cn.useCount++;
                req |= cn.requiresGrad;
                maxD = Math.max(maxD, cn.fwdDepth);
            }
            int id = nodes.size();
            nodes.add(new TapeNode(id, op, childIds, null, List.of(), -1, req, guard, maxD + 1));
            byKey.put(key, id);
            return id;
        }

        private TypedSpec substituteLets(TypedSpec e) {
            if (localLets.isEmpty()) {
                return e;
            }
            if (e instanceof TypedVariable tv) {
                Integer id = localLets.get(tv.name());
                if (id != null) {
                    return reconstructInline(id);
                }
                return e;
            }
            return e.mapChildren(this::substituteLets);
        }

        private boolean dependsOnDifferentiatedInput(TypedSpec e) {
            if (e instanceof TypedVariable tv) {
                if (scalarMode && inputByName.containsKey(tv.name())) {
                    return true;
                }
                Integer letId = localLets.get(tv.name());
                return letId != null && (nodes.get(letId).requiresGrad || hasDifferentiatedDeps(letId));
            }
            if (!scalarMode && e instanceof TypedPropertyAccess tpa
                    && tpa.source() instanceof TypedVariable tv
                    && tv.name().equals(paramName)) {
                return inputByName.containsKey(tpa.property());
            }
            for (TypedSpec ch : e.children()) {
                if (dependsOnDifferentiatedInput(ch)) {
                    return true;
                }
            }
            return false;
        }

        private boolean hasDifferentiatedDeps(int nodeId) {
            TapeNode n = nodes.get(nodeId);
            if (n.requiresGrad) {
                return true;
            }
            if (n.condDeps != null) {
                for (int d : n.condDeps) {
                    if (hasDifferentiatedDeps(d)) {
                        return true;
                    }
                }
            }
            for (int c : n.args) {
                if (hasDifferentiatedDeps(c)) {
                    return true;
                }
            }
            return false;
        }

        // -----------------------------------------------------------------
        // Reverse-mode sweep (shared logic for scalar and staged VJP)
        // -----------------------------------------------------------------

        void runBackwardScalar(int outputId, TypedSpec seedExpr) {
            runBackwardInternal(outputId, seedExpr, true);
        }

        /**
         * Plans forward materializations, runs reverse sweep, plans backward
         * materializations, and emits staged {@link TypedExtend}s + {@link TypedSelect}.
         */
        TypedSpec emitStagedVjp(TypedSpec source, Type.RelationType baseSchema, String valName,
                                List<String> wrtCols, @com.legend.base.Nullable String seedCol,
                                int outputId, ExprType finalInfo) {
            // the scratch prefix is the first __adK_ the input's columns do not use: chosen from the query alone, so the
            // same query always compiles to the same SQL (no counter shared between compilations)
            int seq = 1;
            while (prefixInUse(baseSchema, "__ad" + seq + "_")) {
                seq++;
            }
            String prefix = "__ad" + seq + "_";

            // 1. Account for extra uses of forward tape nodes inside local backward derivatives
            countBackwardForwardUses(outputId);

            // 2. Decide which forward nodes materialize as staged columns
            planForwardMaterializations(outputId, prefix);

            // 3. Assign compact forward stages by dependency depth among materialized forward nodes
            int maxFwdStage = assignForwardStages();

            // 4. Emit forward stage TypedExtends, maintaining evolving relation schema
            TypedSpec current = source;
            Type.RelationType curSchema = baseSchema;
            for (int s = 0; s <= maxFwdStage; s++) {
                List<TapeNode> stageNodes = new ArrayList<>();
                for (TapeNode n : nodes) {
                    if (n.fwdMaterialized && n.fwdStage == s) {
                        stageNodes.add(n);
                    }
                }
                if (stageNodes.isEmpty()) {
                    continue;
                }
                List<TypedFuncCol> stageCols = new ArrayList<>(stageNodes.size());
                List<Type.Column> addedCols = new ArrayList<>(stageNodes.size());
                for (TapeNode n : stageNodes) {
                    TypedSpec rawRhs = buildForwardRhs(n, curSchema);
                    TypedSpec rhs = (n.op != Op.COND && n.guard != null)
                            ? guardWith(n.guard, rawRhs, lit(0.0), curSchema)
                            : rawRhs;
                    Type colType = n.op == Op.COND ? Type.Primitive.BOOLEAN : Type.Primitive.FLOAT;
                    ExprType lamInfo = ExprType.one(new Type.FunctionType(
                            List.of(new Type.Param(curSchema, Multiplicity.Bounded.ONE)),
                            new Type.Param(colType, Multiplicity.Bounded.ONE)));
                    TypedLambda lam = new TypedLambda(List.of(paramName), List.of(rhs), lamInfo);
                    stageCols.add(new TypedFuncCol(n.fwdColName, lam));
                    addedCols.add(new Type.Column(n.fwdColName, colType, Multiplicity.Bounded.ONE));
                }
                curSchema = extendSchema(curSchema, addedCols);
                current = new TypedExtend(current, stageCols, relationExprType(curSchema));
            }

            // 5. Run reverse-mode backward pass referencing forward tape columns
            TypedSpec seedExpr = seedCol == null
                    ? lit(1.0)
                    : promoteToFloat(ctx, new TypedPropertyAccess(
                            new TypedVariable(paramName, ExprType.one(curSchema)),
                            seedCol,
                            ExprType.one(columnType(baseSchema, seedCol))));
            runBackwardInternal(outputId, seedExpr, false);

            // 6. Emit backward adjoint stages where fan-out or fan-in warrants sharing
            int maxBwdStage = planBackwardStages(outputId, prefix);
            for (int s = 0; s <= maxBwdStage; s++) {
                List<Integer> stageIds = new ArrayList<>();
                for (int i = nodes.size() - 1; i >= 0; i--) {
                    if (Integer.valueOf(s).equals(bwdStage.get(i))) {
                        stageIds.add(i);
                    }
                }
                if (stageIds.isEmpty()) {
                    continue;
                }
                List<TypedFuncCol> stageCols = new ArrayList<>(stageIds.size());
                List<Type.Column> addedCols = new ArrayList<>(stageIds.size());
                for (int id : stageIds) {
                    TypedSpec rhs = remapRowParam(Objects.requireNonNull(bwdExpr.get(id)), curSchema);
                    ExprType lamInfo = ExprType.one(new Type.FunctionType(
                            List.of(new Type.Param(curSchema, Multiplicity.Bounded.ONE)),
                            new Type.Param(Type.Primitive.FLOAT, Multiplicity.Bounded.ONE)));
                    TypedLambda lam = new TypedLambda(List.of(paramName), List.of(rhs), lamInfo);
                    String colName = Objects.requireNonNull(bwdColName.get(id));
                    stageCols.add(new TypedFuncCol(colName, lam));
                    addedCols.add(new Type.Column(colName, Type.Primitive.FLOAT, Multiplicity.Bounded.ONE));
                }
                curSchema = extendSchema(curSchema, addedCols);
                current = new TypedExtend(current, stageCols, relationExprType(curSchema));
            }

            // 7. Emit final (val, d_<col>...) columns
            Type.RelationType finalRelT = Objects.requireNonNull(
                    (Type.RelationType) Type.schemaView(finalInfo.type()));
            List<TypedFuncCol> outCols = new ArrayList<>(1 + wrtCols.size());
            List<Type.Column> addedOut = new ArrayList<>(1 + wrtCols.size());

            TypedSpec valRhs = fwdRef(outputId, curSchema);
            Guard outGuard = nodes.get(outputId).guard;
            if (outGuard != null) {
                valRhs = guardWith(outGuard, valRhs, lit(0.0), curSchema);
            }
            Multiplicity valMult = columnMultiplicity(finalRelT, valName);
            outCols.add(new TypedFuncCol(valName, makeRowLambda(curSchema, valRhs, valMult)));
            addedOut.add(new Type.Column(valName, Type.Primitive.FLOAT, valMult));

            for (int i = 0; i < wrtCols.size(); i++) {
                String gradName = "d_" + wrtCols.get(i);
                int inId = inputNodeIds[i];
                TypedSpec gradRhs = inId < 0 ? lit(0.0) : bwdRef(inId, curSchema);
                Multiplicity gradMult = columnMultiplicity(finalRelT, gradName);
                outCols.add(new TypedFuncCol(gradName, makeRowLambda(curSchema, gradRhs, gradMult)));
                addedOut.add(new Type.Column(gradName, Type.Primitive.FLOAT, gradMult));
            }
            curSchema = extendSchema(curSchema, addedOut);
            current = new TypedExtend(current, outCols, relationExprType(curSchema));

            // 8. Drop all internal __ad* scratch columns iff any were added
            if (maxFwdStage >= 0 || maxBwdStage >= 0) {
                List<String> finalCols = new ArrayList<>(finalRelT.columns().size());
                for (Type.Column c : finalRelT.columns()) {
                    finalCols.add(c.name());
                }
                return new TypedSelect(current, finalCols, finalInfo);
            }
            return current.withInfo(finalInfo);
        }

        private TypedLambda makeRowLambda(Type.RelationType rowSchema, TypedSpec rhs, Multiplicity resultMult) {
            return new TypedLambda(
                    List.of(paramName),
                    List.of(rhs),
                    ExprType.one(new Type.FunctionType(
                            List.of(new Type.Param(rowSchema, Multiplicity.Bounded.ONE)),
                            new Type.Param(Type.Primitive.FLOAT, resultMult))));
        }

        private void countBackwardForwardUses(int outputId) {
            boolean[] reachable = new boolean[nodes.size()];
            reachable[outputId] = true;
            for (int i = nodes.size() - 1; i >= 0; i--) {
                if (!reachable[i]) {
                    continue;
                }
                TapeNode n = nodes.get(i);
                for (int c : n.args) {
                    reachable[c] = true;
                }
                if (n.condDeps != null) {
                    for (int c : n.condDeps) {
                        reachable[c] = true;
                    }
                }
                if (!n.requiresGrad) {
                    continue;
                }
                // Count forward tape nodes explicitly read during backward differentiation
                switch (n.op) {
                    case MUL -> {
                        if (nodes.get(n.args[0]).requiresGrad) nodes.get(n.args[1]).useCount++;
                        if (nodes.get(n.args[1]).requiresGrad) nodes.get(n.args[0]).useCount++;
                    }
                    case DIV -> {
                        if (nodes.get(n.args[0]).requiresGrad) nodes.get(n.args[1]).useCount++;
                        if (nodes.get(n.args[1]).requiresGrad) {
                            nodes.get(n.id).useCount++;
                            nodes.get(n.args[1]).useCount++;
                        }
                    }
                    case EXP, SQRT -> nodes.get(n.id).useCount++;
                    case CBRT, TANH -> {
                        nodes.get(n.id).useCount += 2;
                    }
                    case LOG, LOG10, ASIN, ACOS, ATAN, SIN, COS, SINH, COSH -> nodes.get(n.args[0]).useCount++;
                    case ERF -> {
                        nodes.get(n.args[0]).useCount += 2;
                    }
                    case TAN -> {
                        nodes.get(n.args[0]).useCount += 2;
                    }
                    case POW -> {
                        if (nodes.get(n.args[0]).requiresGrad) {
                            nodes.get(n.args[0]).useCount++;
                            nodes.get(n.args[1]).useCount++;
                        }
                        if (nodes.get(n.args[1]).requiresGrad) {
                            nodes.get(n.id).useCount++;
                            nodes.get(n.args[0]).useCount++;
                        }
                    }
                    case ATAN2 -> {
                        nodes.get(n.args[0]).useCount += 2;
                        nodes.get(n.args[1]).useCount += 2;
                    }
                    case ABS -> nodes.get(n.args[0]).useCount++;
                    case MAX, MIN -> {
                        nodes.get(n.args[0]).useCount++;
                        nodes.get(n.args[1]).useCount++;
                    }
                    case IF -> {
                        // Condition node is needed again during backward pass
                        nodes.get(n.args[0]).useCount++;
                    }
                    default -> {
                    }
                }
                if (n.guard != null && needsGuardOnPullback(n.op)) {
                    for (Guard g = n.guard; g != null; g = g.parent()) {
                        nodes.get(g.condNodeId()).useCount++;
                    }
                }
            }
        }

        private void planForwardMaterializations(int outputId, String prefix) {
            for (TapeNode n : nodes) {
                if (n.op == Op.INPUT || n.op == Op.CONST) {
                    continue;
                }
                if (n.op == Op.ERF) {
                    // Always isolate non-trivial ERF arguments so H2/Snowflake/Databricks receive SqlExpr.Column
                    TapeNode argNode = nodes.get(n.args[0]);
                    if (argNode.op != Op.INPUT && !isBareColumnOrLiteral(argNode)) {
                        argNode.fwdMaterialized = true;
                        if (argNode.fwdColName.isEmpty()) {
                            argNode.fwdColName = prefix + "v" + argNode.id;
                        }
                    }
                }
                boolean expensive = n.op == Op.ERF || n.op == Op.EXP || n.op == Op.LOG
                        || n.op == Op.LOG10 || n.op == Op.SQRT || n.op == Op.CBRT
                        || n.op == Op.POW || n.op == Op.SIN || n.op == Op.COS
                        || n.op == Op.TAN || n.op == Op.ASIN || n.op == Op.ACOS
                        || n.op == Op.ATAN || n.op == Op.ATAN2 || n.op == Op.SINH
                        || n.op == Op.COSH || n.op == Op.TANH || n.op == Op.COND;
                if (n.useCount >= 2 || (n.id == outputId && expensive) || (n.op == Op.ERF && n.guard != null)) {
                    n.fwdMaterialized = true;
                    n.fwdColName = prefix + "v" + n.id;
                }
            }
        }

        private boolean isBareColumnOrLiteral(TapeNode n) {
            if (n.op == Op.INPUT) {
                return true;
            }
            if (n.op != Op.CONST || n.expr == null) {
                return false;
            }
            return n.expr instanceof TypedCFloat
                    || n.expr instanceof TypedCInteger
                    || n.expr instanceof TypedCDecimal
                    || n.expr instanceof TypedPropertyAccess;
        }

        private int assignForwardStages() {
            int[] matDepth = new int[nodes.size()];
            int maxStage = -1;
            for (TapeNode n : nodes) {
                int best = 0;
                for (int c : n.args) {
                    TapeNode cn = nodes.get(c);
                    best = Math.max(best, cn.fwdMaterialized ? matDepth[c] + 1 : matDepth[c]);
                }
                if (n.condDeps != null) {
                    for (int c : n.condDeps) {
                        TapeNode cn = nodes.get(c);
                        best = Math.max(best, cn.fwdMaterialized ? matDepth[c] + 1 : matDepth[c]);
                    }
                }
                if (n.guard != null) {
                    TapeNode gn = nodes.get(n.guard.condNodeId());
                    best = Math.max(best, gn.fwdMaterialized ? matDepth[gn.id] + 1 : matDepth[gn.id]);
                }
                matDepth[n.id] = best;
                if (n.fwdMaterialized) {
                    n.fwdStage = best;
                    maxStage = Math.max(maxStage, best);
                }
            }
            return maxStage;
        }

        private void runBackwardInternal(int outputId, TypedSpec seedExpr, boolean forScalarDiff) {
            incomingAdjoints.clear();
            for (int i = 0; i < nodes.size(); i++) {
                incomingAdjoints.add(new ArrayList<>());
            }
            bwdExpr.clear();
            bwdColName.clear();
            bwdStage.clear();

            incomingAdjoints.get(outputId).add(seedExpr);

            for (int i = nodes.size() - 1; i >= 0; i--) {
                TapeNode n = nodes.get(i);
                if (!n.requiresGrad || incomingAdjoints.get(i).isEmpty()) {
                    continue;
                }
                TypedSpec bar = sumAdjoints(incomingAdjoints.get(i));
                if (isZero(bar)) {
                    continue;
                }
                bwdExpr.put(i, bar);

                // Use materialized adjoint column reference if this node will be staged downstream
                TypedSpec barRef = bwdUseRef(i, n, bar, forScalarDiff);
                distributePullback(n, barRef, forScalarDiff);
            }
        }

        private TypedSpec bwdUseRef(int nodeId, TapeNode n, TypedSpec bar, boolean forScalarDiff) {
            if (forScalarDiff || !shouldMaterializeBackward(n)) {
                return bar;
            }
            // Delay naming until planBackwardStages OR assign provisional placeholder?
            // Notice: we walk top-down! We can decide immediately right here whether node `n`
            // materializes `__ad_b{id}` because incomingAdjoints[n.id] is ALREADY complete!
            String name = "__ad_b" + nodeId;
            // Prefix assigned in finalize / planBackwardStages; store exact col name right here
            bwdColName.put(nodeId, name);
            return new TypedVariable(name, FLOAT_ONE); // rewritten to TypedPropertyAccess in stage emission
        }

        private int planBackwardStages(int outputId, String prefix) {
            // Rename provisional __ad_b{id} with per-call unique prefix and compute topological backward stages
            if (bwdColName.isEmpty()) {
                return -1;
            }
            Map<String, String> rename = new HashMap<>();
            for (var e : bwdColName.entrySet()) {
                String finalName = prefix + "b" + e.getKey();
                rename.put(e.getValue(), finalName);
                e.setValue(finalName);
            }
            // Replace provisional TypedVariable("__ad_bK") in bwdExpr and recompute stage depth
            int maxStage = -1;
            for (int i = nodes.size() - 1; i >= 0; i--) {
                if (!bwdColName.containsKey(i)) {
                    continue;
                }
                TypedSpec expr = rewriteProvisionalBwdRefs(Objects.requireNonNull(bwdExpr.get(i)), rename);
                bwdExpr.put(i, expr);
                int st = maxReferencedBwdStage(expr);
                bwdStage.put(i, st);
                maxStage = Math.max(maxStage, st);
            }
            // Rewrite final adjoint expressions on input nodes as well
            for (int inId : inputNodeIds) {
                if (inId >= 0 && bwdExpr.containsKey(inId) && !bwdColName.containsKey(inId)) {
                    bwdExpr.put(inId, rewriteProvisionalBwdRefs(bwdExpr.get(inId), rename));
                }
            }
            return maxStage;
        }

        private int maxReferencedBwdStage(TypedSpec e) {
            int best = 0;
            if (e instanceof TypedPropertyAccess tpa) {
                // provisional refs arrive as TypedVariable during bwd sweep
            }
            if (e instanceof TypedVariable tv && bwdStage.containsValue(0)) {
                // handled via colName lookup below
            }
            if (e instanceof TypedVariable tv) {
                for (var entry : bwdColName.entrySet()) {
                    if (entry.getValue().equals(tv.name())) {
                        Integer st = bwdStage.get(entry.getKey());
                        if (st != null) {
                            best = Math.max(best, st + 1);
                        }
                    }
                }
            }
            for (TypedSpec ch : e.children()) {
                best = Math.max(best, maxReferencedBwdStage(ch));
            }
            return best;
        }

        private TypedSpec rewriteProvisionalBwdRefs(TypedSpec e, Map<String, String> rename) {
            if (e instanceof TypedVariable tv && rename.containsKey(tv.name())) {
                return new TypedVariable(rename.get(tv.name()), FLOAT_ONE);
            }
            return e.mapChildren(ch -> rewriteProvisionalBwdRefs(ch, rename));
        }

        private boolean shouldMaterializeBackward(TapeNode n) {
            if (n.op == Op.INPUT) {
                return false;
            }
            TypedSpec bar = bwdExpr.get(n.id);
            if (bar == null || isSimpleAdjoint(bar)) {
                return false;
            }
            if (incomingAdjoints.get(n.id).size() >= 2) {
                return true;
            }
            // Fan-out across two differentiated children (e.g., MUL, DIV, ADD, SUB, ATAN2, IF)
            int diffChildren = 0;
            for (int c : n.args) {
                if (nodes.get(c).requiresGrad) {
                    diffChildren++;
                }
            }
            return diffChildren >= 2;
        }

        private boolean isSimpleAdjoint(TypedSpec e) {
            return e instanceof TypedCFloat || e instanceof TypedVariable || e instanceof TypedPropertyAccess;
        }

        private void distributePullback(TapeNode n, TypedSpec bar, boolean forScalarDiff) {
            switch (n.op) {
                case INPUT, CONST, COND, ZERO_DERIV -> {
                }
                case ADD -> {
                    push(n.args[0], bar, null);
                    push(n.args[1], bar, null);
                }
                case SUB -> {
                    push(n.args[0], bar, null);
                    push(n.args[1], neg(bar), null);
                }
                case NEG -> push(n.args[0], neg(bar), null);
                case MUL -> {
                    if (nodes.get(n.args[0]).requiresGrad) {
                        push(n.args[0], mul(bar, fwdUse(n.args[1], forScalarDiff)), null);
                    }
                    if (nodes.get(n.args[1]).requiresGrad) {
                        push(n.args[1], mul(bar, fwdUse(n.args[0], forScalarDiff)), null);
                    }
                }
                case DIV -> {
                    TypedSpec v = fwdUse(n.args[1], forScalarDiff);
                    if (nodes.get(n.args[0]).requiresGrad) {
                        push(n.args[0], div(bar, v), n.guard);
                    }
                    if (nodes.get(n.args[1]).requiresGrad) {
                        TypedSpec selfVal = fwdUse(n.id, forScalarDiff);
                        push(n.args[1], neg(div(mul(bar, selfVal), v)), n.guard);
                    }
                }
                case EXP -> {
                    TypedSpec expU = fwdUse(n.id, forScalarDiff);
                    push(n.args[0], mul(bar, expU), n.guard);
                }
                case LOG -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    push(n.args[0], div(bar, u), n.guard);
                }
                case LOG10 -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    push(n.args[0], div(bar, mul(u, call1(Pure.LOG__NUMBER_1, lit(10.0)))), n.guard);
                }
                case SQRT -> {
                    TypedSpec sqrtU = fwdUse(n.id, forScalarDiff);
                    push(n.args[0], div(bar, mul(lit(2.0), sqrtU)), n.guard);
                }
                case CBRT -> {
                    TypedSpec cbrtU = fwdUse(n.id, forScalarDiff);
                    push(n.args[0], div(bar, mul(lit(3.0), mul(cbrtU, cbrtU))), n.guard);
                }
                case POW -> distributePow(n, bar, forScalarDiff);
                case ERF -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    TypedSpec coeff = lit(2.0 / Math.sqrt(Math.PI));
                    TypedSpec expNegSq = call1(Pure.EXP__NUMBER_1, neg(mul(u, u)));
                    push(n.args[0], mul(bar, mul(coeff, expNegSq)), n.guard);
                }
                case SIN -> push(n.args[0], mul(bar, call1(Pure.COS__NUMBER_1, fwdUse(n.args[0], forScalarDiff))), n.guard);
                case COS -> push(n.args[0], neg(mul(bar, call1(Pure.SIN__NUMBER_1, fwdUse(n.args[0], forScalarDiff)))), n.guard);
                case TAN -> {
                    TypedSpec cosU = call1(Pure.COS__NUMBER_1, fwdUse(n.args[0], forScalarDiff));
                    push(n.args[0], div(bar, mul(cosU, cosU)), n.guard);
                }
                case ASIN -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    push(n.args[0], div(bar, call1(Pure.SQRT__NUMBER_1, sub(lit(1.0), mul(u, u)))), n.guard);
                }
                case ACOS -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    push(n.args[0], neg(div(bar, call1(Pure.SQRT__NUMBER_1, sub(lit(1.0), mul(u, u))))), n.guard);
                }
                case ATAN -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    push(n.args[0], div(bar, add(lit(1.0), mul(u, u))), n.guard);
                }
                case ATAN2 -> {
                    TypedSpec y = fwdUse(n.args[0], forScalarDiff);
                    TypedSpec x = fwdUse(n.args[1], forScalarDiff);
                    TypedSpec denom = add(mul(x, x), mul(y, y));
                    if (nodes.get(n.args[0]).requiresGrad) {
                        push(n.args[0], div(mul(bar, x), denom), n.guard);
                    }
                    if (nodes.get(n.args[1]).requiresGrad) {
                        push(n.args[1], neg(div(mul(bar, y), denom)), n.guard);
                    }
                }
                case SINH -> push(n.args[0], mul(bar, call1(Pure.COSH__NUMBER_1, fwdUse(n.args[0], forScalarDiff))), n.guard);
                case COSH -> push(n.args[0], mul(bar, call1(Pure.SINH__NUMBER_1, fwdUse(n.args[0], forScalarDiff))), n.guard);
                case TANH -> {
                    TypedSpec tanhU = fwdUse(n.id, forScalarDiff);
                    push(n.args[0], mul(bar, sub(lit(1.0), mul(tanhU, tanhU))), n.guard);
                }
                case ABS -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    TypedSpec cond = callBool2(Pure.GREATER_THAN_EQUAL__NUMBER_1__NUMBER_1, u, lit(0.0));
                    push(n.args[0], new TypedIf(cond, bar, Optional.of(neg(bar)), FLOAT_ONE), n.guard);
                }
                case MAX -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    TypedSpec v = fwdUse(n.args[1], forScalarDiff);
                    TypedSpec cond = callBool2(Pure.GREATER_THAN_EQUAL__NUMBER_1__NUMBER_1, u, v);
                    if (nodes.get(n.args[0]).requiresGrad) {
                        push(n.args[0], new TypedIf(cond, bar, Optional.of(lit(0.0)), FLOAT_ONE), n.guard);
                    }
                    if (nodes.get(n.args[1]).requiresGrad) {
                        push(n.args[1], new TypedIf(cond, lit(0.0), Optional.of(bar), FLOAT_ONE), n.guard);
                    }
                }
                case MIN -> {
                    TypedSpec u = fwdUse(n.args[0], forScalarDiff);
                    TypedSpec v = fwdUse(n.args[1], forScalarDiff);
                    TypedSpec cond = callBool2(Pure.LESS_THAN_EQUAL__NUMBER_1__NUMBER_1, u, v);
                    if (nodes.get(n.args[0]).requiresGrad) {
                        push(n.args[0], new TypedIf(cond, bar, Optional.of(lit(0.0)), FLOAT_ONE), n.guard);
                    }
                    if (nodes.get(n.args[1]).requiresGrad) {
                        push(n.args[1], new TypedIf(cond, lit(0.0), Optional.of(bar), FLOAT_ONE), n.guard);
                    }
                }
                case IF -> {
                    TypedSpec cond = fwdUse(n.args[0], forScalarDiff);
                    if (nodes.get(n.args[1]).requiresGrad) {
                        push(n.args[1], new TypedIf(cond, bar, Optional.of(lit(0.0)), FLOAT_ONE), null);
                    }
                    if (nodes.get(n.args[2]).requiresGrad) {
                        push(n.args[2], new TypedIf(cond, lit(0.0), Optional.of(bar), FLOAT_ONE), null);
                    }
                }
            }
        }

        private void distributePow(TapeNode n, TypedSpec bar, boolean forScalarDiff) {
            boolean uReq = nodes.get(n.args[0]).requiresGrad;
            boolean vReq = nodes.get(n.args[1]).requiresGrad;
            TypedSpec u = fwdUse(n.args[0], forScalarDiff);
            TypedSpec v = fwdUse(n.args[1], forScalarDiff);
            if (uReq) {
                if (!vReq) {
                    if (isZero(v)) {
                        // derivative is 0
                    } else if (isOne(v)) {
                        push(n.args[0], bar, null);
                    } else if (isTwo(v)) {
                        push(n.args[0], mul(bar, mul(lit(2.0), u)), null);
                    } else {
                        TypedSpec vMinusOne = sub(v, lit(1.0));
                        push(n.args[0], mul(bar, mul(v, call2(Pure.POW__NUMBER_1__NUMBER_1, u, vMinusOne))), n.guard);
                    }
                } else {
                    TypedSpec vMinusOne = sub(v, lit(1.0));
                    push(n.args[0], mul(bar, mul(v, call2(Pure.POW__NUMBER_1__NUMBER_1, u, vMinusOne))), n.guard);
                }
            }
            if (vReq) {
                TypedSpec powUV = fwdUse(n.id, forScalarDiff);
                push(n.args[1], mul(bar, mul(powUV, call1(Pure.LOG__NUMBER_1, u))), n.guard);
            }
        }

        private void push(int targetId, TypedSpec term, @com.legend.base.Nullable Guard safetyGuard) {
            if (!nodes.get(targetId).requiresGrad || isZero(term)) {
                return;
            }
            TypedSpec guarded = safetyGuard == null ? term : wrapGuardRaw(safetyGuard, term, lit(0.0));
            incomingAdjoints.get(targetId).add(guarded);
        }

        private TypedSpec wrapGuardRaw(Guard g, TypedSpec thenVal, TypedSpec elseVal) {
            TypedSpec cond = rawGuardExpr(g);
            return new TypedIf(cond, thenVal, Optional.of(elseVal), FLOAT_ONE);
        }

        private TypedSpec rawGuardExpr(Guard g) {
            TypedSpec leaf = scalarMode
                    ? reconstructInline(g.condNodeId())
                    : fwdRefUnmapped(g.condNodeId());
            TypedSpec signed = g.takeThen() ? leaf : call1Bool(Pure.NOT__BOOLEAN_1, leaf);
            if (g.parent() == null) {
                return signed;
            }
            return callBool2(Pure.AND__BOOLEAN_1__BOOLEAN_1, rawGuardExpr(g.parent()), signed);
        }

        private static boolean needsGuardOnPullback(Op op) {
            return switch (op) {
                case DIV, LOG, LOG10, SQRT, CBRT, POW, TAN, ASIN, ACOS -> true;
                default -> false;
            };
        }

        TypedSpec scalarGradient(int inputIdx) {
            int inId = inputNodeIds[inputIdx];
            if (inId < 0) {
                return lit(0.0);
            }
            return bwdExpr.getOrDefault(inId, lit(0.0));
        }

        // -----------------------------------------------------------------
        // Forward & Backward expression reconstruction
        // -----------------------------------------------------------------

        private TypedSpec fwdUse(int id, boolean forScalarDiff) {
            if (forScalarDiff) {
                return reconstructInline(id);
            }
            return fwdRefUnmapped(id);
        }

        private TypedSpec fwdRefUnmapped(int id) {
            TapeNode n = nodes.get(id);
            if (n.fwdMaterialized) {
                // Resolved to TypedPropertyAccess during stage emission
                Type t = n.op == Op.COND ? Type.Primitive.BOOLEAN : Type.Primitive.FLOAT;
                return new TypedVariable(n.fwdColName, ExprType.one(t));
            }
            return reconstructNodeExpr(n, null);
        }

        private TypedSpec fwdRef(int id, Type.RelationType schema) {
            TapeNode n = nodes.get(id);
            if (n.fwdMaterialized) {
                Type t = n.op == Op.COND ? Type.Primitive.BOOLEAN : Type.Primitive.FLOAT;
                return new TypedPropertyAccess(
                        new TypedVariable(paramName, ExprType.one(schema)),
                        n.fwdColName,
                        ExprType.one(t));
            }
            return buildForwardRhs(n, schema);
        }

        private TypedSpec bwdRef(int nodeId, Type.RelationType schema) {
            String col = bwdColName.get(nodeId);
            if (col != null) {
                return new TypedPropertyAccess(
                        new TypedVariable(paramName, ExprType.one(schema)),
                        col,
                        FLOAT_ONE);
            }
            TypedSpec e = bwdExpr.get(nodeId);
            return e == null ? lit(0.0) : remapRowParam(e, schema);
        }

        private TypedSpec buildForwardRhs(TapeNode n, Type.RelationType curSchema) {
            return reconstructNodeExpr(n, curSchema);
        }

        private TypedSpec reconstructInline(int id) {
            return reconstructNodeExpr(nodes.get(id), null);
        }

        private TypedSpec reconstructNodeExpr(TapeNode n, @com.legend.base.Nullable Type.RelationType schema) {
            return switch (n.op) {
                case INPUT, CONST -> {
                    TypedSpec leaf = Objects.requireNonNull(n.expr);
                    yield schema == null ? leaf : remapRowParam(leaf, schema);
                }
                case COND, ZERO_DERIV -> fillTemplate(Objects.requireNonNull(n.expr), n.condDeps, schema);
                case ADD -> add(refArg(n.args[0], schema), refArg(n.args[1], schema));
                case SUB -> sub(refArg(n.args[0], schema), refArg(n.args[1], schema));
                case NEG -> neg(refArg(n.args[0], schema));
                case MUL -> mul(refArg(n.args[0], schema), refArg(n.args[1], schema));
                case DIV -> call2(Pure.DIVIDE__NUMBER_1__NUMBER_1, refArg(n.args[0], schema), refArg(n.args[1], schema));
                case EXP -> call1(Pure.EXP__NUMBER_1, refArg(n.args[0], schema));
                case LOG -> call1(Pure.LOG__NUMBER_1, refArg(n.args[0], schema));
                case LOG10 -> call1(Pure.LOG10__NUMBER_1, refArg(n.args[0], schema));
                case SQRT -> call1(Pure.SQRT__NUMBER_1, refArg(n.args[0], schema));
                case CBRT -> call1(Pure.CBRT__NUMBER_1, refArg(n.args[0], schema));
                case POW -> call2(Pure.POW__NUMBER_1__NUMBER_1, refArg(n.args[0], schema), refArg(n.args[1], schema));
                case ERF -> call1(Pure.ERF__NUMBER_1, refArg(n.args[0], schema));
                case SIN -> call1(Pure.SIN__NUMBER_1, refArg(n.args[0], schema));
                case COS -> call1(Pure.COS__NUMBER_1, refArg(n.args[0], schema));
                case TAN -> call1(Pure.TAN__NUMBER_1, refArg(n.args[0], schema));
                case ASIN -> call1(Pure.ASIN__NUMBER_1, refArg(n.args[0], schema));
                case ACOS -> call1(Pure.ACOS__NUMBER_1, refArg(n.args[0], schema));
                case ATAN -> call1(Pure.ATAN__NUMBER_1, refArg(n.args[0], schema));
                case ATAN2 -> call2(Pure.ATAN2__NUMBER_1__NUMBER_1, refArg(n.args[0], schema), refArg(n.args[1], schema));
                case SINH -> call1(Pure.SINH__NUMBER_1, refArg(n.args[0], schema));
                case COSH -> call1(Pure.COSH__NUMBER_1, refArg(n.args[0], schema));
                case TANH -> call1(Pure.TANH__NUMBER_1, refArg(n.args[0], schema));
                case ABS -> call1(Pure.ABS__FLOAT_1, refArg(n.args[0], schema));
                case MAX -> call2(Pure.MAX__FLOAT_1__FLOAT_1, refArg(n.args[0], schema), refArg(n.args[1], schema));
                case MIN -> call2(Pure.MIN__FLOAT_1__FLOAT_1, refArg(n.args[0], schema), refArg(n.args[1], schema));
                case IF -> new TypedIf(
                        refArg(n.args[0], schema),
                        refArg(n.args[1], schema),
                        Optional.of(refArg(n.args[2], schema)),
                        FLOAT_ONE);
            };
        }

        private TypedSpec refArg(int nodeId, @com.legend.base.Nullable Type.RelationType schema) {
            if (scalarMode) {
                return reconstructInline(nodeId);
            }
            if (schema == null) {
                return fwdRefUnmapped(nodeId);
            }
            return fwdRef(nodeId, schema);
        }

        private TypedSpec fillTemplate(TypedSpec templ, List<Integer> depIds, @com.legend.base.Nullable Type.RelationType schema) {
            if (templ instanceof TypedVariable tv && tv.name().startsWith("__ad_arg_")) {
                int slot = Integer.parseInt(tv.name().substring("__ad_arg_".length()));
                return refArg(depIds.get(slot), schema);
            }
            if (schema != null && templ instanceof TypedVariable tv && tv.name().equals(paramName)) {
                return new TypedVariable(paramName, ExprType.one(schema));
            }
            return templ.mapChildren(ch -> fillTemplate(ch, depIds, schema));
        }

        private TypedSpec guardWith(Guard g, TypedSpec thenVal, TypedSpec elseVal, Type.RelationType schema) {
            TypedSpec cond = remapRowParam(rawGuardExpr(g), schema);
            return new TypedIf(cond, thenVal, Optional.of(elseVal), FLOAT_ONE);
        }

        private TypedSpec remapRowParam(TypedSpec e, Type.RelationType schema) {
            if (e instanceof TypedVariable tv) {
                if (tv.name().equals(paramName)) {
                    return new TypedVariable(paramName, ExprType.one(schema));
                }
                for (TapeNode n : nodes) {
                    if (n.fwdMaterialized && n.fwdColName.equals(tv.name())) {
                        Type t = n.op == Op.COND ? Type.Primitive.BOOLEAN : Type.Primitive.FLOAT;
                        return new TypedPropertyAccess(
                                new TypedVariable(paramName, ExprType.one(schema)),
                                tv.name(),
                                ExprType.one(t));
                    }
                }
                for (String bCol : bwdColName.values()) {
                    if (bCol.equals(tv.name())) {
                        return new TypedPropertyAccess(
                                new TypedVariable(paramName, ExprType.one(schema)),
                                bCol,
                                FLOAT_ONE);
                    }
                }
                return e;
            }
            return e.mapChildren(ch -> remapRowParam(ch, schema));
        }

        // -----------------------------------------------------------------
        // Ring constructors + structural 0 / 1 simplifications
        // -----------------------------------------------------------------

        private TypedSpec sumAdjoints(List<TypedSpec> terms) {
            TypedSpec acc = lit(0.0);
            for (TypedSpec t : terms) {
                acc = add(acc, t);
            }
            return acc;
        }

        private TypedSpec add(TypedSpec a, TypedSpec b) {
            if (isZero(a)) {
                return b;
            }
            if (isZero(b)) {
                return a;
            }
            return new TypedNativeCall(nativeFn(ctx, Pure.PLUS__FLOAT_MANY),
                    List.of(runOf(List.of(a, b))), FLOAT_ONE);
        }

        private TypedSpec sub(TypedSpec a, TypedSpec b) {
            if (isZero(b)) {
                return a;
            }
            if (isZero(a)) {
                return neg(b);
            }
            return new TypedNativeCall(nativeFn(ctx, Pure.MINUS__FLOAT_MANY),
                    List.of(runOf(List.of(a, b))), FLOAT_ONE);
        }

        private TypedSpec neg(TypedSpec a) {
            if (isZero(a)) {
                return lit(0.0);
            }
            if (a instanceof TypedCFloat cf && cf.value() == -0.0) {
                return lit(0.0);
            }
            if (a instanceof TypedNativeCall nc && Pure.AT_MATH_MINUS.contains(nc.callee().id())
                    && nc.args().size() == 1 && !(nc.args().get(0) instanceof TypedCollection)) {
                return nc.args().get(0);
            }
            return new TypedNativeCall(nativeFn(ctx, Pure.MINUS__FLOAT_MANY), List.of(a), FLOAT_ONE);
        }

        private TypedSpec mul(TypedSpec a, TypedSpec b) {
            if (isZero(a) || isZero(b)) {
                return lit(0.0);
            }
            if (isOne(a)) {
                return b;
            }
            if (isOne(b)) {
                return a;
            }
            if (isMinusOne(a)) {
                return neg(b);
            }
            if (isMinusOne(b)) {
                return neg(a);
            }
            return new TypedNativeCall(nativeFn(ctx, Pure.TIMES__FLOAT_MANY),
                    List.of(runOf(List.of(a, b))), FLOAT_ONE);
        }

        private TypedSpec div(TypedSpec a, TypedSpec b) {
            if (isZero(a)) {
                return lit(0.0);
            }
            if (isOne(b)) {
                return a;
            }
            return call2(Pure.DIVIDE__NUMBER_1__NUMBER_1, a, b);
        }

        private TypedSpec call1(NativeFunctionDefinition def, TypedSpec a) {
            return new TypedNativeCall(nativeFn(ctx, def), List.of(a), FLOAT_ONE);
        }

        private TypedSpec call2(NativeFunctionDefinition def, TypedSpec a, TypedSpec b) {
            return new TypedNativeCall(nativeFn(ctx, def), List.of(a, b), FLOAT_ONE);
        }

        private TypedSpec call1Bool(NativeFunctionDefinition def, TypedSpec a) {
            return new TypedNativeCall(nativeFn(ctx, def), List.of(a), BOOL_ONE);
        }

        private TypedSpec callBool2(NativeFunctionDefinition def, TypedSpec a, TypedSpec b) {
            return new TypedNativeCall(nativeFn(ctx, def), List.of(a, b), BOOL_ONE);
        }

        TypedSpec lit(double v) {
            return new TypedCFloat(v == 0.0 ? 0.0 : v, null, FLOAT_ONE);
        }

        private TypedCollection runOf(List<TypedSpec> els) {
            return new TypedCollection(els, new ExprType(Type.Primitive.FLOAT,
                    new Multiplicity.Bounded(els.size(), els.size())));
        }
    }

    // =====================================================================
    // Shared float promotion & numeric predicates
    // =====================================================================

    private static ExprType relationExprType(Type.RelationType rowSchema) {
        return ExprType.one(new Type.GenericType(PlatformTypes.RELATION, List.of(rowSchema)));
    }

    private static boolean prefixInUse(Type.RelationType schema, String prefix) {
        for (Type.Column c : schema.columns()) {
            if (c.name().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static Type.RelationType extendSchema(Type.RelationType base, List<Type.Column> added) {
        List<Type.Column> cols = new ArrayList<>(base.columns().size() + added.size());
        cols.addAll(base.columns());
        cols.addAll(added);
        return new Type.RelationType(cols, base.dynamicColumns());
    }

    private static Type columnType(Type.RelationType rowT, String name) {
        for (Type.Column c : rowT.columns()) {
            if (name.equals(c.name())) {
                return c.type();
            }
        }
        return Type.Primitive.FLOAT;
    }

    private static Multiplicity columnMultiplicity(Type.RelationType rowT, String name) {
        for (Type.Column c : rowT.columns()) {
            if (name.equals(c.name())) {
                return c.multiplicity();
            }
        }
        return Multiplicity.Bounded.ONE;
    }

    private static boolean isZero(TypedSpec e) {
        return (e instanceof TypedCFloat cf && cf.value() == 0.0)
                || (e instanceof TypedCInteger ci && ci.big().signum() == 0)
                || (e instanceof TypedCDecimal cd && cd.value().signum() == 0);
    }

    private static boolean isOne(TypedSpec e) {
        return (e instanceof TypedCFloat cf && cf.value() == 1.0)
                || (e instanceof TypedCInteger ci && BigInteger.ONE.equals(ci.big()))
                || (e instanceof TypedCDecimal cd && cd.value().compareTo(BigDecimal.ONE) == 0);
    }

    private static boolean isMinusOne(TypedSpec e) {
        return (e instanceof TypedCFloat cf && cf.value() == -1.0)
                || (e instanceof TypedCInteger ci && BigInteger.ONE.negate().equals(ci.big()))
                || (e instanceof TypedCDecimal cd && cd.value().compareTo(BigDecimal.ONE.negate()) == 0);
    }

    private static boolean isTwo(TypedSpec e) {
        return (e instanceof TypedCFloat cf && cf.value() == 2.0)
                || (e instanceof TypedCInteger ci && BI_TWO.equals(ci.big()))
                || (e instanceof TypedCDecimal cd && cd.value().compareTo(BD_TWO) == 0);
    }

    private static TypedSpec promoteToFloat(ModelContext ctx, TypedSpec e) {
        if (e instanceof TypedCFloat) {
            return e;
        }
        if (e instanceof TypedCInteger ci) {
            return new TypedCFloat(ci.big().doubleValue(), null, FLOAT_ONE);
        }
        if (e instanceof TypedCDecimal cd) {
            return new TypedCFloat(cd.value().doubleValue(), null, FLOAT_ONE);
        }
        if (e instanceof TypedCast c) {
            if (c.info().type() == Type.Primitive.FLOAT) {
                return promoteToFloat(ctx, c.source());
            }
            return new TypedNativeCall(nativeFn(ctx, Pure.TO_FLOAT__NUMBER_1),
                    List.of(promoteToFloat(ctx, c.source())), FLOAT_ONE);
        }
        if (e instanceof TypedIf ti) {
            TypedSpec cond = promoteChildrenInBool(ctx, ti.condition());
            TypedSpec thenB = promoteToFloat(ctx, ti.thenBranch());
            Optional<TypedSpec> elseB = ti.elseBranch().map(b -> promoteToFloat(ctx, b));
            return new TypedIf(cond, thenB, elseB, FLOAT_ONE);
        }
        if (e instanceof TypedNativeCall nc) {
            FunctionId id = nc.callee().id();
            if (Pure.AT_MATH_PLUS.contains(id)) {
                return promoteRunCall(ctx, nc, Pure.PLUS__FLOAT_MANY);
            }
            if (Pure.AT_MATH_MINUS.contains(id)) {
                return promoteRunCall(ctx, nc, Pure.MINUS__FLOAT_MANY);
            }
            if (Pure.AT_MATH_TIMES.contains(id)) {
                return promoteRunCall(ctx, nc, Pure.TIMES__FLOAT_MANY);
            }
            if (Pure.AT_MATH_ABS.contains(id) && nc.args().size() == 1) {
                return new TypedNativeCall(nativeFn(ctx, Pure.ABS__FLOAT_1),
                        List.of(promoteToFloat(ctx, nc.args().get(0))), FLOAT_ONE);
            }
            if (Pure.AT_MATH_MAX.contains(id) && nc.args().size() == 2) {
                return new TypedNativeCall(nativeFn(ctx, Pure.MAX__FLOAT_1__FLOAT_1),
                        List.of(promoteToFloat(ctx, nc.args().get(0)), promoteToFloat(ctx, nc.args().get(1))),
                        FLOAT_ONE);
            }
            if (Pure.AT_MATH_MIN.contains(id) && nc.args().size() == 2) {
                return new TypedNativeCall(nativeFn(ctx, Pure.MIN__FLOAT_1__FLOAT_1),
                        List.of(promoteToFloat(ctx, nc.args().get(0)), promoteToFloat(ctx, nc.args().get(1))),
                        FLOAT_ONE);
            }
            if (Pure.AT_MATH_TO_FLOAT.contains(id) && nc.args().size() == 1) {
                return promoteToFloat(ctx, nc.args().get(0));
            }
            if (Pure.isToOneCall(nc.callee().qualifiedName())) {
                if (nc.info().type() != Type.Primitive.FLOAT && isNumericType(nc.info().type())) {
                    return new TypedNativeCall(nativeFn(ctx, Pure.TO_FLOAT__NUMBER_1), List.of(nc), FLOAT_ONE);
                }
                return nc;
            }
            List<TypedSpec> promotedArgs = new ArrayList<>(nc.args().size());
            for (TypedSpec arg : nc.args()) {
                promotedArgs.add(isNumericType(arg.info().type())
                        ? promoteToFloat(ctx, arg)
                        : promoteChildrenInBool(ctx, arg));
            }
            TypedSpec rebuilt = nc.withChildren(promotedArgs);
            if (rebuilt.info().type() != Type.Primitive.FLOAT && isNumericType(rebuilt.info().type())) {
                return new TypedNativeCall(nativeFn(ctx, Pure.TO_FLOAT__NUMBER_1), List.of(rebuilt), FLOAT_ONE);
            }
            return rebuilt;
        }
        if (e.info().type() != Type.Primitive.FLOAT && isNumericType(e.info().type())) {
            return new TypedNativeCall(nativeFn(ctx, Pure.TO_FLOAT__NUMBER_1), List.of(e), FLOAT_ONE);
        }
        return e;
    }

    private static TypedSpec promoteRunCall(ModelContext ctx, TypedNativeCall nc, NativeFunctionDefinition floatDef) {
        if (nc.args().size() == 1 && nc.args().get(0) instanceof TypedCollection tc) {
            List<TypedSpec> els = new ArrayList<>(tc.elements().size());
            for (TypedSpec el : tc.elements()) {
                els.add(promoteToFloat(ctx, el));
            }
            TypedCollection run = new TypedCollection(els, new ExprType(Type.Primitive.FLOAT,
                    new Multiplicity.Bounded(els.size(), els.size())));
            return new TypedNativeCall(nativeFn(ctx, floatDef), List.of(run), FLOAT_ONE);
        }
        List<TypedSpec> args = new ArrayList<>(nc.args().size());
        for (TypedSpec arg : nc.args()) {
            args.add(promoteToFloat(ctx, arg));
        }
        return new TypedNativeCall(nativeFn(ctx, floatDef), args, FLOAT_ONE);
    }

    private static TypedSpec promoteChildrenInBool(ModelContext ctx, TypedSpec e) {
        if (isNumericType(e.info().type())) {
            return promoteToFloat(ctx, e);
        }
        return e.mapChildren(c -> promoteChildrenInBool(ctx, c));
    }

    private static boolean isNumericType(Type t) {
        return t == Type.Primitive.FLOAT
                || t == Type.Primitive.INTEGER
                || t == Type.Primitive.DECIMAL
                || t == Type.Primitive.NUMBER
                || t instanceof Type.PrecisionDecimal;
    }

    private static TypedFunction nativeFn(ModelContext ctx, NativeFunctionDefinition def) {
        FunctionId id = FunctionId.of(def);
        return ctx.findFunction(def.qualifiedName()).stream()
                .filter(f -> f.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("missing native function in catalog: " + id));
    }
}
