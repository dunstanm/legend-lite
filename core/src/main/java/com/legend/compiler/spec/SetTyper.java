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
import com.legend.compiler.spec.typed.TypedExtend;
import com.legend.compiler.spec.typed.TypedFilter;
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
            case SetNode.Read read -> {
                TypedSpec column = column(t, read, false, env);
                if (column != null || readsColumnsOf(read)) {
                    yield column;
                }
                if (read.receiver() instanceof SetNode.Row row) {
                    ExprType held = env.lookup(row.name()).orElse(null);
                    if (held == null || TdsSurfaceReads.answers(read.property())) {
                        yield null;
                    }
                    if (held.type() instanceof Type.Primitive) {
                        // a person's function gave the rows, and it gave a value that holds none
                        throw Typer.noMember(read.property(), held.type());
                    }
                    TypedVariable variable = new TypedVariable(row.name(), held);
                    // a row of no declared columns reads any; a column a declared row lacks is refused
                    yield held.type() instanceof Type.RelationType rows
                            ? t.rowColumn(variable, rows, read.property())
                            : t.relationColumnOf(variable, read.property());
                }
                TypedSpec source = direct(t, read.receiver(), env);
                yield source == null ? null : t.columnOf(source, read.property());
            }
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
            // an expression a person wrote: typed as it is written, where it stands
            case SetNode.Pure user -> {
                Env scope = env;
                for (java.util.Map.Entry<String, SetNode.View> view : user.views().entrySet()) {
                    TypedSpec row = direct(t, view.getValue().row(), env);
                    if (row == null) {
                        yield null;
                    }
                    scope = scope.withView(view.getKey(), row.info(), view.getValue());
                }
                yield t.typeBody(user.written(), scope, Expected.infer());
            }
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
            case SetNode.Many many -> t.collectionOf(many.values().size(),
                    at -> direct(t, many.values().get(at), env));
            // the null of a cell, written bare: the typing of its Pure
            case SetNode.Element element -> TdsNullForms.named(element.fullPath()) ? null
                    : t.classReference(element.fullPath());
            case SetNode.TypeOf type -> t.typeRef(type.name());
            // a column that states a function is typed against the call it is given to
            case SetNode.Col col -> col.function1() != null ? null : t.colSpecNamed(col.name());
            case SetNode.Cols cols -> cols.colSpecs().stream().anyMatch(c -> c.function1() != null) ? null
                    : t.colSpecsNamed(cols.colSpecs().stream().map(SetNode.Col::name).toList(), at -> false);
            case SetNode.Made made -> NewChecker.ofMade(t, made, env);
            case SetNode.Handed handed -> {
                TypedSpec value = direct(t, handed.value(), env);
                yield value == null ? null : t.cast(handed.className(), value, handed.setId(), handed.handoff());
            }
        };
    }

    /** A call of a function over values, none a function written in place, typed from its arguments typed. */
    private static @Nullable TypedSpec call(Typer t, SetNode.Call call, Env env) {
        // an argument that is a call of a helper whose value is a function over a legacy TDS's rows is written
        // out in its place before the call is typed
        for (SetNode parameter : call.parameters()) {
            if (parameter instanceof SetNode.Call helper && Overloads.functionValuedHelper(
                    t.functionCandidates(helper.function(), helper.referents()), helper.parameters().size())) {
                return null;
            }
        }
        // a variable's own qualified property of the call's name is what the call runs
        if (!call.parameters().isEmpty() && call.parameters().get(0) instanceof SetNode.Row first) {
            ExprType held = env.lookup(first.name()).orElse(null);
            if (held == null || t.ownedByVariable(call.function(), held, call.parameters().size()) != null) {
                return null;
            }
        }
        Optional<CoreFn> form = ResolvedNames.form(call.function(), call.referents());
        if (form.isPresent()) {
            return form(t, form.get(), call, env);
        }
        if (!t.genericName(call.function(), call.referents())) {
            return null;
        }
        return generic(t, call, env);
    }

    /** A call typed by the generic rule: its overload chosen from its arguments, and applied to them. */
    private static @Nullable TypedSpec generic(Typer t, SetNode.Call call, Env env) {
        List<SetNode> parameters = call.parameters();
        for (SetNode parameter : parameters) {
            if (Overloads.deferredNode(parameter)) {
                Application applied = t.checkDeferredNodes(call.function(), call.referents(), parameters, env);
                return applied == null ? null : t.applied(call.function(), applied, env);
            }
        }
        // a read of the cells of a legacy TDS's rows by position is re-written before it is typed
        if (TdsDesugars.rowCellRead(call.function()) && !parameters.isEmpty()
                && parameters.get(0) instanceof SetNode.Read cells && cells.property().equals("values")) {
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
        // a call on a legacy TDS's row may be a getter, which is a read of the row's column
        if (!args.isEmpty() && Typer.tdsReceiver(args.get(0).info().type())) {
            return null;
        }
        return t.applyGenericTyped(call.function(), call.referents(), args, env);
    }

    /** A call of the form {@code form}, by the form's rule over its parts typed; null for a form or a shape of one
     *  that has no rule here yet. */
    private static @Nullable TypedSpec form(Typer t, CoreFn form, SetNode.Call call, Env env) {
        List<SetNode> parameters = call.parameters();
        // a function of the model that its receiver's class owns stands before the form: the typing of the call's
        // Pure asks the receiver
        if (ReceiverOwnedFunctions.among(t.functionCandidates(call.function(), call.referents()), parameters.size())) {
            return null;
        }
        return switch (form) {
            case TABLE_REFERENCE -> {
                int n = parameters.size();
                if ((n != 2 && n != 3) || !(parameters.get(0) instanceof SetNode.Element database)
                        || !(parameters.get(n - 1) instanceof SetNode.Text table)
                        || n == 3 && !(parameters.get(1) instanceof SetNode.Text)) {
                    yield null;
                }
                TableReferenceChecker.Named named = TableReferenceChecker.named(database.fullPath(),
                        n == 3 ? ((SetNode.Text) parameters.get(1)).value() : null, table.value());
                yield t.tableReference(named);
            }
            case IF -> {
                // if(condition, |then, |else): each branch a function of no parameter
                if (parameters.size() != 3 || !(parameters.get(1) instanceof SetNode.Lambda first)
                        || !first.parameters().isEmpty() || !(parameters.get(2) instanceof SetNode.Lambda second)
                        || !second.parameters().isEmpty()) {
                    yield null;
                }
                TypedSpec condition = direct(t, parameters.get(0), env);
                if (condition == null) {
                    yield null;
                }
                condition = IfChecker.condition(t, condition, t.functionCandidates(call.function(), call.referents()));
                TypedSpec then = branch(t, first, env);
                TypedSpec otherwise = then == null ? null : branch(t, second, env);
                yield then == null || otherwise == null ? null : IfChecker.of(t, condition, then, Optional.of(otherwise));
            }
            // a list's own order rides the generic call; a relation's is sorted by its columns
            case SORT -> parameters.size() == 1 ? generic(t, call, env) : null;
            case TYPE_AS_DECLARED, CAST_AS_DECLARED -> {
                // (value), its type the one its place declares, or (value, the type)
                int n = parameters.size();
                if (n != 1 && n != 2 || n == 2 && !(parameters.get(1) instanceof SetNode.TypeOf)) {
                    yield null;
                }
                TypedSpec value = direct(t, parameters.get(0), env);
                if (value == null) {
                    yield null;
                }
                yield t.asDeclared(call.function(), t.checkGenericTyped(call.function(), call.referents(), n == 1
                        ? List.of(value)
                        : List.of(value, t.typeRef(((SetNode.TypeOf) parameters.get(1)).name()))), null);
            }
            case CAST, TO, TO_MANY -> {
                if (parameters.size() != 2 || !(parameters.get(1) instanceof SetNode.TypeOf to)) {
                    yield null;
                }
                TypedSpec value = direct(t, parameters.get(0), env);
                if (value == null) {
                    yield null;
                }
                yield t.cast(t.checkGenericTyped(call.function(), call.referents(),
                        List.of(value, t.typeRef(to.name()))), call.function(), null);
            }
            case CONCATENATE -> {
                if (parameters.size() != 2 || Overloads.deferredNode(parameters.get(0))
                        || Overloads.deferredNode(parameters.get(1))) {
                    yield null;
                }
                TypedSpec left = direct(t, parameters.get(0), env);
                TypedSpec right = left == null ? null : direct(t, parameters.get(1), env);
                yield left == null || right == null ? null : ConcatenateChecker.of(t, left, right,
                        args -> t.checkGenericTyped(call.function(), call.referents(), args));
            }
            case NEW -> parameters.size() == 2 && parameters.get(0) instanceof SetNode.Element
                    && parameters.get(1) instanceof SetNode.Made made ? NewChecker.ofMade(t, made, env) : null;
            case GET_ALL -> {
                if (parameters.size() != 1 || !(parameters.get(0) instanceof SetNode.Element of)
                        || TdsNullForms.named(of.fullPath())) {
                    yield null;
                }
                yield GetAllChecker.of(t.checkGenericTyped(call.function(), call.referents(),
                        List.of(t.classReference(of.fullPath()))));
            }
            case FILTER -> {
                // a filter of a document's key and value pairs is a read of the document: the typing of its Pure
                if (parameters.size() != 2 || !(parameters.get(1) instanceof SetNode.Lambda)
                        || parameters.get(0) instanceof SetNode.Read pairs && pairs.property().equals("keyValuePairs")) {
                    yield null;
                }
                Application applied = t.checkDeferredNodes(call.function(), call.referents(), parameters, env);
                yield applied == null ? null : new TypedFilter(applied.args().get(0), Args.lambda(applied, 1),
                        applied.out(), TypedFilter.Stamp.NONE);
            }
            case MAP -> {
                // a map over a relation's columns is a fact of the relation's type: the typing of its Pure
                if (parameters.size() != 2 || !(parameters.get(1) instanceof SetNode.Lambda)
                        || parameters.get(0) instanceof SetNode.Read columns && columns.property().equals("columns")) {
                    yield null;
                }
                Application applied = t.checkDeferredNodes(call.function(), call.referents(), parameters, env);
                yield applied == null ? null : MapChecker.of(t, applied);
            }
            case LEGACY_NAVIGATE -> {
                int arity = parameters.size();
                if (arity == 3) {
                    yield routes(t, call, env);
                }
                if (arity != 4 && arity != 5 || !(parameters.get(1) instanceof SetNode.Col slot)
                        || slot.function1() == null || !slot.function1().parameters().isEmpty()
                        || slot.function2() != null
                        || !(parameters.get(3) instanceof SetNode.Lambda condition)
                        || arity == 5 && !(parameters.get(4) instanceof SetNode.Text)) {
                    yield null;
                }
                SetNode.Lambda extent = slot.function1();
                yield NavigateChecker.legacyOf(t,
                        NavigateChecker.legacySignature(t.functionCandidates(call.function(), call.referents()), arity),
                        slot.name(), slot.alias(), arity == 5 ? ((SetNode.Text) parameters.get(4)).value() : null,
                        () -> direct(t, parameters.get(0), env),
                        (against, b) -> t.typeLambdaNode(extent, against, b, env),
                        () -> direct(t, parameters.get(2), env),
                        (against, b) -> t.typeLambdaNode(condition, against, b, env));
            }
            case GROUP_BY -> {
                // (rows, ~[key: r|...], ~[aggregate: r|...: values|...]): any other grouping is re-written first
                if (parameters.size() != 3 || !(parameters.get(1) instanceof SetNode.Cols keys)
                        || !(parameters.get(2) instanceof SetNode.Cols aggregates)
                        || keys.colSpecs().stream().anyMatch(c -> c.function1() == null || c.function2() != null)
                        || aggregates.colSpecs().stream().anyMatch(c -> c.function1() == null || c.function2() == null)) {
                    yield null;
                }
                Application applied = t.checkDeferredNodes(call.function(), call.referents(), parameters, env);
                yield applied == null ? null : GroupByChecker.of(applied);
            }
            case SELECT -> {
                Application applied = application(t, call, parameters, env);
                yield applied == null ? null : SelectChecker.of(applied);
            }
            case DISTINCT -> {
                // one column is the list of it
                List<SetNode> listed = parameters.size() == 2 && parameters.get(1) instanceof SetNode.Col one
                        ? List.of(parameters.get(0), new SetNode.Cols(List.of(one))) : parameters;
                Application applied = application(t, named(call, "distinct"), listed, env);
                yield applied == null ? null : DistinctChecker.of(t, applied);
            }
            case EXTEND -> {
                // (rows, ~[column: r|...]): a window, an aggregate and a legacy column are other shapes of it
                if (parameters.size() != 2 || !columns(parameters.get(1), true)) {
                    yield null;
                }
                SetNode.Call extend = named(call, "extend");
                Application applied = t.checkDeferredNodes(extend.function(), extend.referents(), parameters, env);
                yield applied == null ? null
                        : new TypedExtend(applied.args().get(0), Args.funcCols(applied.args().get(1)), applied.out());
            }
            case PROJECT -> {
                if (parameters.size() != 2 || !columns(parameters.get(1), false)) {
                    yield null;
                }
                // a column that states no function is the read of it
                List<SetNode.Col> mapped = new ArrayList<>();
                for (SetNode.Col col : parameters.get(1) instanceof SetNode.Cols list ? list.colSpecs()
                        : List.of((SetNode.Col) parameters.get(1))) {
                    SetNode.Row x = new SetNode.Row("x");
                    mapped.add(col.function1() != null ? col : new SetNode.Col(col.name(),
                            new SetNode.Lambda(List.of(x), List.of(new SetNode.Read(x, col.name()))), null, null));
                }
                SetNode.Call project = named(call, "project");
                Application applied = t.checkDeferredNodes(project.function(), project.referents(),
                        List.of(parameters.get(0), new SetNode.Cols(mapped)), env);
                yield applied == null ? null : ProjectChecker.of(applied, java.util.Map.of());
            }
            case JOIN -> {
                if (!call.function().equals(com.legend.builtin.Pure.Lite.JOIN_SLOT) || parameters.size() != 3
                        || !(parameters.get(1) instanceof SetNode.Col slot)
                        || slot.function1() == null || !slot.function1().parameters().isEmpty()
                        || slot.function2() != null
                        || !(parameters.get(2) instanceof SetNode.Lambda condition)) {
                    yield null;
                }
                SetNode.Lambda target = slot.function1();
                yield JoinChecker.slotOf(t, slot.name(), slot.alias(),
                        () -> direct(t, parameters.get(0), env),
                        (against, b) -> t.typeLambdaNode(target, against, b, env),
                        (against, b) -> t.typeLambdaNode(condition, against, b, env));
            }
            default -> null;
        };
    }

    /** {@code legacyNavigate(rows, ~slot: |Target.all(), [route(target, rows, {s,t|cond}), ...])}. */
    private static @Nullable TypedSpec routes(Typer t, SetNode.Call call, Env env) {
        List<SetNode> parameters = call.parameters();
        if (!(parameters.get(1) instanceof SetNode.Col slot)
                || slot.function1() == null || !slot.function1().parameters().isEmpty() || slot.function2() != null
                || !(parameters.get(2) instanceof SetNode.Many list) || list.values().isEmpty()) {
            return null;
        }
        for (SetNode value : list.values()) {
            if (!(value instanceof SetNode.Call route) || !com.legend.builtin.Pure.Lite.ROUTE.equals(route.function())
                    || route.parameters().size() != 3
                    || !(route.parameters().get(2) instanceof SetNode.Lambda condition)
                    || condition.parameters().size() != 2) {
                return null;
            }
        }
        SetNode.Lambda extent = slot.function1();
        return NavigateChecker.legacyRoutesOf(t,
                NavigateChecker.legacySignature(t.functionCandidates(call.function(), call.referents()), 3),
                NavigateChecker.routeSignature(t), slot.name(), slot.alias(),
                () -> direct(t, parameters.get(0), env),
                (against, b) -> t.typeLambdaNode(extent, against, b, env),
                list.values().size(), at -> {
                    List<SetNode> route = ((SetNode.Call) list.values().get(at)).parameters();
                    return new Part.Route(() -> direct(t, route.get(0), env), () -> direct(t, route.get(1), env),
                            (against, rb) -> t.typeLambdaNode((SetNode.Lambda) route.get(2), against, rb, env));
                });
    }

    /** {@code call} by the form's own name where it is written by its full name, as the form's rule reads it. */
    private static SetNode.Call named(SetNode.Call call, String form) {
        return ResolvedNames.full(call.function()) ? SetNodes.platform(form, call.parameters()) : call;
    }

    /** Whether {@code node} is one column specification or a list of them, none an aggregate and, where
     *  {@code mapped}, each stating its function. */
    private static boolean columns(SetNode node, boolean mapped) {
        List<SetNode.Col> columns = node instanceof SetNode.Cols list ? list.colSpecs()
                : node instanceof SetNode.Col one ? List.of(one) : null;
        return columns != null && !columns.isEmpty() && columns.stream().allMatch(c -> c.function2() == null
                && (!mapped || c.function1() != null));
    }

    /** The overload of {@code call}'s function applied to {@code parameters}, by the generic check, refused as
     *  the call's Pure is where none takes them; null where a parameter has no rule yet. */
    private static @Nullable Application application(Typer t, SetNode.Call call, List<SetNode> parameters, Env env) {
        for (SetNode parameter : parameters) {
            if (Overloads.deferredNode(parameter)) {
                return t.checkDeferredNodes(call.function(), call.referents(), parameters, env);
            }
        }
        List<TypedSpec> args = new ArrayList<>(parameters.size());
        for (SetNode parameter : parameters) {
            TypedSpec arg = direct(t, parameter, env);
            if (arg == null) {
                return null;
            }
            args.add(arg);
        }
        return t.checkGenericTyped(call.function(), call.referents(), args);
    }

    /** Whether {@code read} is a read of the names, types or documentation of a relation's columns: a fact of
     *  the relation's type, typed as the typing of its Pure folds it. */
    private static boolean readsColumnsOf(SetNode.Read read) {
        return read.receiver() instanceof SetNode.Read columns && columns.property().equals("columns")
                && (read.property().equals("name") || read.property().equals("type")
                        || read.property().equals("documentation"));
    }

    /** The body of a branch, a function of no parameter: its one expression, or failures and then the value they
     *  stand before ({@link IfChecker#failThenValue}). Null for any other body, or a statement with no rule yet. */
    private static @Nullable TypedSpec branch(Typer t, SetNode.Lambda thunk, Env env) {
        List<TypedSpec> body = new ArrayList<>(thunk.body().size());
        for (SetNode statement : thunk.body()) {
            TypedSpec typed = direct(t, statement, env);
            if (typed == null) {
                return null;
            }
            body.add(typed);
        }
        return body.size() == 1 ? body.get(0) : IfChecker.failThenValue(body);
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
