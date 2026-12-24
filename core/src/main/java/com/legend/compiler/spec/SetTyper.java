// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.base.Nullable;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.ResolvedNames;
import com.legend.compiler.spec.typed.TypedCBoolean;
import com.legend.compiler.spec.typed.TypedCFloat;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedUserCall;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.model.SetNode;
import com.legend.platform.CoreFn;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A set's nodes ({@link SetNode}) typed as the nodes they are: each rule here makes what the general typing of the
 * node's Pure makes, from the node's operands typed, with no name resolved and no overload searched. A node no rule
 * here types yet is typed as the Pure it is written as.
 */
final class SetTyper {

    private SetTyper() {
    }

    /** {@code node} typed in {@code env}; null where no rule types it, or one of the nodes it is made of. */
    static @Nullable TypedSpec direct(Typer t, SetNode node, Env env) {
        TypedSpec standing = t.pretypedNode(node);
        if (standing != null) {
            return standing;
        }
        return switch (node) {
            case SetNode.Read read -> column(t, read, false, env);
            case SetNode.Trusted trusted -> {
                if (trusted.value() instanceof SetNode.Read read) {
                    TypedSpec column = column(t, read, true, env);
                    if (column != null) {
                        yield column;
                    }
                }
                TypedSpec value = direct(t, trusted.value(), env);
                yield value == null ? null : t.trusted(value);
            }
            case SetNode.Text text -> new TypedCString(text.value(), ExprType.one(Type.Primitive.STRING));
            case SetNode.Whole whole -> new TypedCInteger(whole.value(), ExprType.one(Type.Primitive.INTEGER));
            case SetNode.Truth truth -> new TypedCBoolean(truth.value(), ExprType.one(Type.Primitive.BOOLEAN));
            case SetNode.Pure ignored -> null;
            case SetNode.Call call -> {
                // a call of a function of the model keeps the node it was read from, the call's identity
                TypedSpec typed = call(t, call, env);
                yield typed instanceof TypedUserCall made && made.origin() == null ? made.withOrigin(call) : typed;
            }
            case SetNode.Row row -> {
                ExprType held = env.lookup(row.name()).orElse(null);
                yield held == null ? null : new TypedVariable(row.name(), held);
            }
            case SetNode.Lambda ignored -> null;
            case SetNode.Real real -> new TypedCFloat(real.value(), null, ExprType.one(Type.Primitive.FLOAT));
            case SetNode.EnumOf value -> t.enumValue(value.fullPath(), value.value());
            case SetNode.Many ignored -> null;
            case SetNode.Element ignored -> null;
            case SetNode.TypeOf type -> t.typeRef(type.name());
            case SetNode.Col ignored -> null;
            case SetNode.Cols ignored -> null;
            case SetNode.Made ignored -> null;
        };
    }

    /** A call of a function over values, none a function written in place, typed from its arguments typed. */
    private static @Nullable TypedSpec call(Typer t, SetNode.Call call, Env env) {
        if (call.infix()) {
            return null;
        }
        Optional<CoreFn> form = ResolvedNames.form(call.function(), call.referents());
        if (form.isPresent()) {
            return form(t, form.get(), call, env);
        }
        if (!t.genericName(call.function(), call.referents())) {
            return null;
        }
        List<SetNode> parameters = call.parameters();
        // a variable that holds an instance may own a property of the call's name: the typing of the call's Pure
        // asks its class
        if (!parameters.isEmpty() && parameters.get(0) instanceof SetNode.Row first
                && !(env.lookup(first.name()).map(ExprType::type).orElse(null) instanceof Type.RelationType)) {
            return null;
        }
        List<TypedSpec> args = new ArrayList<>(parameters.size());
        for (SetNode parameter : parameters) {
            TypedSpec arg = direct(t, parameter, env);
            if (arg == null) {
                return null;
            }
            args.add(arg);
        }
        return t.applyGenericTyped(call.function(), call.referents(), args, env);
    }

    /** A call of the form {@code form}, by the form's rule over its parts typed; null for a form or a shape of one
     *  that has no rule here yet. */
    private static @Nullable TypedSpec form(Typer t, CoreFn form, SetNode.Call call, Env env) {
        List<SetNode> parameters = call.parameters();
        return switch (form) {
            case TABLE_REFERENCE -> {
                int n = parameters.size();
                if ((n != 2 && n != 3) || !(parameters.get(0) instanceof SetNode.Element database)
                        || !(parameters.get(n - 1) instanceof SetNode.Text table)
                        || n == 3 && !(parameters.get(1) instanceof SetNode.Text)) {
                    yield null;
                }
                yield TableReferenceChecker.table(t, database.fullPath(),
                        n == 3 ? ((SetNode.Text) parameters.get(1)).value() : null, table.value(), false);
            }
            case IF -> {
                // if(condition, |then, |else): each branch a function of no parameter and one expression
                SetNode first = parameters.size() == 3 ? thunk(parameters.get(1)) : null;
                SetNode second = first == null ? null : thunk(parameters.get(2));
                TypedSpec condition = second == null ? null : direct(t, parameters.get(0), env);
                if (first == null || second == null || condition == null) {
                    yield null;
                }
                condition = IfChecker.condition(t, condition, t.functionCandidates(call.function(), call.referents()));
                TypedSpec then = direct(t, first, env);
                TypedSpec otherwise = then == null ? null : direct(t, second, env);
                yield then == null || otherwise == null ? null : IfChecker.of(t, condition, then, Optional.of(otherwise));
            }
            case TYPE_AS_DECLARED, CAST_AS_DECLARED -> {
                if (parameters.size() != 2 || !(parameters.get(1) instanceof SetNode.TypeOf)) {
                    yield null;
                }
                TypedSpec value = direct(t, parameters.get(0), env);
                if (value == null) {
                    yield null;
                }
                Application applied = t.resolveTyped(call.function(), call.referents(),
                        List.of(value, t.typeRef(((SetNode.TypeOf) parameters.get(1)).name())));
                yield applied == null ? null : t.asDeclared(call.function(), applied, null);
            }
            default -> null;
        };
    }

    /** The one expression of {@code node}, a function of no parameter; null for any other node. */
    private static @Nullable SetNode thunk(SetNode node) {
        return node instanceof SetNode.Lambda lambda && lambda.parameters().isEmpty() && lambda.body().size() == 1
                ? lambda.body().get(0) : null;
    }

    /** {@code $row.column}, where {@code row} names one row of a relation that declares the column. */
    private static @Nullable TypedSpec column(Typer t, SetNode.Read read, boolean one, Env env) {
        if (!(read.receiver() instanceof SetNode.Row row)) {
            return null;
        }
        ExprType of = env.lookup(row.name()).orElse(null);
        return of != null && of.type() instanceof Type.RelationType rows
                && Multiplicity.Bounded.ONE.equals(of.multiplicity())
                ? t.declaredColumn(row.name(), rows, read.property(), one) : null;
    }
}
