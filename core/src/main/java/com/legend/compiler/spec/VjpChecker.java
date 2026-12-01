// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.builtin.Pure;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.TypedColSpec;
import com.legend.compiler.spec.typed.TypedColSpecArray;
import com.legend.compiler.spec.typed.TypedFuncCol;
import com.legend.compiler.spec.typed.TypedFuncColSpec;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.error.TypeInferenceException;
import com.legend.model.FunctionId;
import com.legend.model.NativeFunctionDefinition;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.ColSpec;
import com.legend.protocol.spec.ColSpecArray;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Type-checker for {@code meta::legend::lite::vjp(rel, ~val: r | expr, ~wrt[, ~seed])}
 * (lite surface; {@link Pure.Lite#VJP}, Phase G).
 *
 * <p>Validates:
 * <ol>
 *   <li>the receiver is a {@code Relation<T>},</li>
 *   <li>the second argument is a mapped column spec {@code ~val: r | expr} whose name is fresh and
 *       whose body returns a scalar numeric type,</li>
 *   <li>the third argument is a bare column spec or non-empty column spec array naming distinct
 *       numeric columns of {@code T} whose derivative output columns {@code d_<col>} do not collide
 *       with existing columns or {@code val}, and</li>
 *   <li>the optional fourth argument is a bare column spec naming a numeric seed column in {@code T}.</li>
 * </ol>
 */
final class VjpChecker {

    private VjpChecker() {
    }

    static TypedSpec check(Typer t, AppliedFunction af, Env env) {
        List<ValueSpecification> ps = af.parameters();
        if (ps.size() != 3 && ps.size() != 4) {
            throw new TypeInferenceException(
                    "vjp expects (relation, ~val: r | expr, ~wrt[, ~seed]), got " + ps.size() + " argument(s)");
        }
        TypedSpec source = t.synth(ps.get(0), env);
        if (!(Type.schemaView(source.info().type()) instanceof Type.RelationType rowT)) {
            throw new TypeInferenceException(
                    "vjp expects a Relation receiver, got " + source.info().type().typeName());
        }

        if (!(ps.get(1) instanceof ColSpec valSpec)
                || valSpec.function1() == null || valSpec.function2() != null) {
            throw new TypeInferenceException(
                    "vjp expects a scalar mapped column spec (~val: r | expr) as second argument");
        }
        String valName = valSpec.name();
        if (findColumn(rowT, valName) != null) {
            throw new TypeInferenceException(
                    "vjp output column '" + valName + "' already exists in source relation");
        }

        Type.FunctionType lamFormal = new Type.FunctionType(
                List.of(new Type.Param(rowT, Multiplicity.Bounded.ONE)),
                new Type.Param(Type.Primitive.NUMBER, Multiplicity.Bounded.ZERO_ONE));
        TypedSpec typedFn = t.typeLambda(valSpec.function1(), lamFormal, new Bindings(), env);
        if (!(typedFn instanceof TypedLambda lam) || lam.parameters().size() != 1) {
            throw new TypeInferenceException("vjp value lambda must take exactly 1 row parameter");
        }
        Type.Param bodyResult = lam.functionType().result();
        if (!isNumericType(bodyResult.type())) {
            throw new TypeInferenceException(
                    "vjp expression must return a numeric type, got " + bodyResult.type().typeName());
        }
        if (bodyResult.multiplicity() instanceof Multiplicity.Bounded b && b.isMany()) {
            throw new TypeInferenceException(
                    "vjp expression must be single-valued ([1] or [0..1]), got multiplicity "
                            + bodyResult.multiplicity().text());
        }

        List<String> wrtNames;
        TypedSpec wrtNode;
        boolean arrayWrt;
        if (ps.get(2) instanceof ColSpec singleWrt) {
            if (singleWrt.function1() != null || singleWrt.function2() != null) {
                throw new TypeInferenceException(
                        "vjp wrt argument must name column(s) only (~x or ~[x, y]), got mapped spec ~"
                                + singleWrt.name());
            }
            wrtNames = List.of(singleWrt.name());
            wrtNode = new TypedColSpec(singleWrt.name(), ExprType.one(new Type.GenericType(
                    PlatformTypes.COL_SPEC,
                    List.of(new Type.RelationType(List.of(
                            new Type.Column(singleWrt.name(), Type.Primitive.NUMBER, Multiplicity.Bounded.ZERO_ONE)))))));
            arrayWrt = false;
        } else if (ps.get(2) instanceof ColSpecArray arrWrt) {
            if (arrWrt.colSpecs().isEmpty()) {
                throw new TypeInferenceException("vjp requires at least one wrt column, got ~[]");
            }
            List<String> names = new ArrayList<>(arrWrt.colSpecs().size());
            List<Type.Column> schemaCols = new ArrayList<>(arrWrt.colSpecs().size());
            for (ColSpec c : arrWrt.colSpecs()) {
                if (c.function1() != null || c.function2() != null) {
                    throw new TypeInferenceException(
                            "vjp wrt argument must name column(s) only, got mapped spec ~" + c.name());
                }
                names.add(c.name());
                schemaCols.add(new Type.Column(c.name(), Type.Primitive.NUMBER, Multiplicity.Bounded.ZERO_ONE));
            }
            wrtNames = List.copyOf(names);
            wrtNode = new TypedColSpecArray(wrtNames, ExprType.one(new Type.GenericType(
                    PlatformTypes.COL_SPEC_ARRAY, List.of(new Type.RelationType(schemaCols)))));
            arrayWrt = true;
        } else {
            throw new TypeInferenceException(
                    "vjp third argument must be a column spec (~x) or column spec array (~[x, y]), got "
                            + ps.get(2).getClass().getSimpleName());
        }

        Set<String> seenWrt = new HashSet<>();
        for (String col : wrtNames) {
            if (!seenWrt.add(col)) {
                throw new TypeInferenceException("vjp duplicate wrt column '" + col + "'");
            }
            Type.Column found = findColumn(rowT, col);
            if (found == null) {
                throw new TypeInferenceException("vjp wrt column '" + col + "' not found in relation");
            }
            if (!isNumericType(found.type())) {
                throw new TypeInferenceException(
                        "vjp wrt column '" + col + "' must be numeric, got " + found.type().typeName());
            }
            String dName = "d_" + col;
            if (dName.equals(valName) || findColumn(rowT, dName) != null) {
                throw new TypeInferenceException(
                        "vjp gradient column '" + dName + "' collides with existing or output column");
            }
        }

        TypedColSpec seedNode = null;
        Multiplicity seedMult = Multiplicity.Bounded.ONE;
        if (ps.size() == 4) {
            if (!(ps.get(3) instanceof ColSpec seedCs)
                    || seedCs.function1() != null || seedCs.function2() != null) {
                throw new TypeInferenceException("vjp seed argument must be a bare column spec (~seed)");
            }
            Type.Column seedCol = findColumn(rowT, seedCs.name());
            if (seedCol == null) {
                throw new TypeInferenceException("vjp seed column '" + seedCs.name() + "' not found in relation");
            }
            if (!isNumericType(seedCol.type())) {
                throw new TypeInferenceException(
                        "vjp seed column '" + seedCs.name() + "' must be numeric, got " + seedCol.type().typeName());
            }
            seedMult = seedCol.multiplicity();
            seedNode = new TypedColSpec(seedCs.name(), ExprType.one(new Type.GenericType(
                    PlatformTypes.COL_SPEC,
                    List.of(new Type.RelationType(List.of(seedCol))))));
        }

        Multiplicity valMult = isExactlyOne(bodyResult.multiplicity())
                ? Multiplicity.Bounded.ONE : Multiplicity.Bounded.ZERO_ONE;
        Multiplicity derivMult = (valMult == Multiplicity.Bounded.ONE && isExactlyOne(seedMult))
                ? Multiplicity.Bounded.ONE : Multiplicity.Bounded.ZERO_ONE;

        Type.RelationType fcsSchema = new Type.RelationType(
                List.of(new Type.Column(valName, Type.Primitive.FLOAT, valMult)));
        TypedFuncColSpec fcs = new TypedFuncColSpec(
                new TypedFuncCol(valName, lam),
                ExprType.one(new Type.GenericType(
                        PlatformTypes.FUNC_COL_SPEC, List.of(lam.functionType(), fcsSchema))));

        List<Type.Column> outCols = new ArrayList<>(rowT.columns().size() + 1 + wrtNames.size());
        outCols.addAll(rowT.columns());
        outCols.add(new Type.Column(valName, Type.Primitive.FLOAT, valMult));
        for (String col : wrtNames) {
            outCols.add(new Type.Column("d_" + col, Type.Primitive.FLOAT, derivMult));
        }
        ExprType outExprType = ExprType.one(new Type.GenericType(
                PlatformTypes.RELATION,
                List.of(new Type.RelationType(outCols, rowT.dynamicColumns()))));

        NativeFunctionDefinition overload = switch ((ps.size() == 4 ? 2 : 0) + (arrayWrt ? 1 : 0)) {
            case 0 -> Pure.VJP__RELATION_1__FUNC_COL_SPEC_1__COL_SPEC_1;
            case 1 -> Pure.VJP__RELATION_1__FUNC_COL_SPEC_1__COL_SPEC_ARRAY_1;
            case 2 -> Pure.VJP__RELATION_1__FUNC_COL_SPEC_1__COL_SPEC_1__COL_SPEC_1;
            case 3 -> Pure.VJP__RELATION_1__FUNC_COL_SPEC_1__COL_SPEC_ARRAY_1__COL_SPEC_1;
            default -> throw new IllegalStateException();
        };
        FunctionId fid = FunctionId.of(overload);
        TypedFunction callee = t.model().findFunction(Pure.Lite.VJP).stream()
                .filter(f -> f.id().equals(fid))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("platform has no " + fid + " (Pure.java)"));

        List<TypedSpec> checkedArgs = new ArrayList<>(ps.size());
        checkedArgs.add(source);
        checkedArgs.add(fcs);
        checkedArgs.add(wrtNode);
        if (seedNode != null) {
            checkedArgs.add(seedNode);
        }
        return new TypedNativeCall(callee, checkedArgs, outExprType, af.pos());
    }

    private static boolean isNumericType(Type t) {
        return t == Type.Primitive.FLOAT
                || t == Type.Primitive.INTEGER
                || t == Type.Primitive.DECIMAL
                || t == Type.Primitive.NUMBER
                || t instanceof Type.PrecisionDecimal;
    }

    private static boolean isExactlyOne(Multiplicity m) {
        return m instanceof Multiplicity.Bounded b && b.lower() == 1 && b.upper() != null && b.upper() == 1;
    }

    private static @com.legend.base.Nullable Type.Column findColumn(Type.RelationType rowT, String name) {
        for (Type.Column c : rowT.columns()) {
            if (name.equals(c.name())) {
                return c;
            }
        }
        return null;
    }
}
