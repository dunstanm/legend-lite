// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.builtin.NativeFn;
import com.legend.builtin.Pure;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.ResolvedNames;
import com.legend.compiler.spec.typed.TypedCBoolean;
import com.legend.compiler.spec.typed.TypedCFloat;
import com.legend.compiler.spec.typed.TypedCInteger;
import com.legend.compiler.spec.typed.TypedCString;
import com.legend.compiler.spec.typed.TypedCollection;
import com.legend.compiler.spec.typed.TypedExtend;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedUserCall;
import com.legend.compiler.spec.typed.TypedVariable;
import com.legend.model.SetNode;
import com.legend.platform.CoreFn;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A set's nodes ({@link SetNode}) typed as the nodes they are, each by one rule from its parts typed: what the general
 * typing of the same expression written as Pure makes. Every node is typed or refused. A line of a mapping may call
 * any function by its name, so a call of a form in a shape the form does not have is the call of that function, its
 * overload chosen as any call's is.
 */
final class SetTyper {

    private SetTyper() {
    }

    /** {@code node} typed in {@code env}. */
    static TypedSpec direct(Typer t, SetNode node, Env env) {
        TypedSpec standing = t.pretypedNode(node);
        if (standing != null) {
            return standing;
        }
        return switch (node) {
            case SetNode.Row row -> new TypedVariable(row.name(), env.lookup(row.name()).orElseThrow(
                    () -> new IllegalStateException("a set's row '" + row.name() + "' is not in scope")));
            case SetNode.Read read -> t.columnOf(direct(t, read.receiver(), env), read.property());
            case SetNode.Trusted trusted -> t.trusted(direct(t, trusted.value(), env));
            case SetNode.Text text -> new TypedCString(text.value(), ExprType.one(Type.Primitive.STRING));
            case SetNode.Whole whole -> new TypedCInteger(whole.value(), ExprType.one(Type.Primitive.INTEGER));
            case SetNode.Real real -> new TypedCFloat(real.value(), null, ExprType.one(Type.Primitive.FLOAT));
            case SetNode.Truth truth -> new TypedCBoolean(truth.value(), ExprType.one(Type.Primitive.BOOLEAN));
            case SetNode.EnumOf value -> t.enumValue(value.fullPath(), value.value());
            case SetNode.Many many -> t.collectionOf(many.values().size(),
                    at -> direct(t, many.values().get(at), env));
            case SetNode.Element element -> t.classReference(element.fullPath());
            case SetNode.TypeOf type -> t.typeRef(type.name());
            case SetNode.Pure user -> written(t, user, env);
            case SetNode.Call call -> {
                // a call of a function of the model keeps the node it was read from, the call's identity
                TypedSpec typed = call(t, call, env);
                yield typed instanceof TypedUserCall made && made.origin() == null ? made.withOrigin(call) : typed;
            }
            case SetNode.Col col when col.function1() == null -> t.colSpecNamed(col.name());
            case SetNode.Cols cols when cols.colSpecs().stream().allMatch(c -> c.function1() == null) ->
                    t.colSpecsNamed(cols.colSpecs().stream().map(SetNode.Col::name).toList(), at -> false);
            case SetNode.Lambda ignored -> throw withoutACall(node);
            case SetNode.Col ignored -> throw withoutACall(node);
            case SetNode.Cols ignored -> throw withoutACall(node);
            case SetNode.Made made -> NewChecker.ofMade(t, made, env);
            case SetNode.Handed handed -> t.cast(handed.className(), direct(t, handed.value(), env), handed.setId(),
                    handed.handoff());
        };
    }

    /** A function, or a column that states one, takes its parameters' types from the call it is given to. */
    private static IllegalStateException withoutACall(SetNode node) {
        return new IllegalStateException("a function of a set stands outside a call: " + node);
    }

    /** An expression a person wrote, typed as it is written, where it stands: a variable of it that stands for a
     *  set's row is that row. */
    private static TypedSpec written(Typer t, SetNode.Pure user, Env env) {
        Env scope = env;
        for (Map.Entry<String, SetNode.View> view : user.views().entrySet()) {
            scope = scope.withView(view.getKey(), direct(t, view.getValue().row(), env).info(), view.getValue());
        }
        return t.typeBody(apart(user), scope, Expected.infer());
    }

    /** {@code user}'s expression, with no name of its own that hides a row from a variable that stands for it. */
    private static ValueSpecification apart(SetNode.Pure user) {
        if (user.views().isEmpty() || SourceSubst.binders(user.written()).isEmpty()) {
            return user.written();
        }
        Map<String, Set<String>> stands = new java.util.LinkedHashMap<>();
        user.views().forEach((variable, view) -> {
            Set<String> rows = new java.util.LinkedHashSet<>();
            names(view, rows);
            stands.put(variable, rows);
        });
        return SourceSubst.apart(user.written(), stands);
    }

    /** The names of the rows {@code view}'s variable reads. */
    private static void names(SetNode.View view, Set<String> out) {
        names(view.row(), out);
        view.reads().values().forEach(read -> names(read, out));
        view.through().values().forEach(end -> names(end, out));
    }

    /** The names {@code node} reads of the scope it stands in. */
    private static void names(SetNode node, Set<String> out) {
        switch (node) {
            case SetNode.Row row -> out.add(row.name());
            case SetNode.Pure user -> {
                Set<String> own = SourceSubst.freeVars(user.written());
                own.removeAll(user.views().keySet());
                out.addAll(own);
                user.views().values().forEach(view -> names(view, out));
            }
            case SetNode.Lambda lambda -> {
                Set<String> inside = new java.util.LinkedHashSet<>();
                lambda.body().forEach(statement -> names(statement, inside));
                lambda.parameters().forEach(row -> inside.remove(row.name()));
                out.addAll(inside);
            }
            default -> node.children().forEach(child -> names(child, out));
        }
    }

    /** A call, by the rule of the form it names where it has the form's shape; any other is a function's
     *  ({@link #generic}). */
    private static TypedSpec call(Typer t, SetNode.Call call, Env env) {
        List<SetNode> parameters = call.parameters();
        int n = parameters.size();
        Optional<CoreFn> form = ResolvedNames.form(call.function(), call.referents());
        if (form.isEmpty()) {
            return generic(t, call, env);
        }
        return switch (form.get()) {
            // a table or a relational view: the model's load refuses an ingest's materialized view here
            case TABLE_REFERENCE -> (n == 2 || n == 3) && parameters.get(0) instanceof SetNode.Element database
                    && parameters.get(n - 1) instanceof SetNode.Text table
                    && (n == 2 || parameters.get(1) instanceof SetNode.Text)
                    ? TableReferenceChecker.check(t, TableReferenceChecker.named(database.fullPath(),
                            n == 3 ? ((SetNode.Text) parameters.get(1)).value() : null, table.value()))
                    : generic(t, call, env);
            // if(condition, |then, |else)
            case IF -> n == 3 && parameters.get(1) instanceof SetNode.Lambda then && then.parameters().isEmpty()
                    && parameters.get(2) instanceof SetNode.Lambda otherwise && otherwise.parameters().isEmpty()
                    ? IfChecker.of(t, IfChecker.condition(t, direct(t, parameters.get(0), env),
                                    t.functionCandidates(call.function(), call.referents())),
                            branch(t, then, env), Optional.of(branch(t, otherwise, env)))
                    : generic(t, call, env);
            // (value), its type the one its place declares, or (value, the type)
            case TYPE_AS_DECLARED, CAST_AS_DECLARED -> n == 1 || n == 2 && parameters.get(1) instanceof SetNode.TypeOf
                    ? t.asDeclared(call.function(), application(t, call, parameters, env), null)
                    : generic(t, call, env);
            case CAST, TO, TO_MANY -> t.cast(application(t, call, parameters, env), call.function(), null);
            case CONCATENATE -> n == 2 && !Overloads.deferredNode(parameters.get(0))
                    && !Overloads.deferredNode(parameters.get(1))
                    ? ConcatenateChecker.of(t, direct(t, parameters.get(0), env), direct(t, parameters.get(1), env),
                            args -> t.checkGenericTyped(call.function(), call.referents(), args))
                    : generic(t, call, env);
            case NEW -> n == 2 && parameters.get(1) instanceof SetNode.Made made ? NewChecker.ofMade(t, made, env)
                    : generic(t, call, env);
            case GET_ALL -> GetAllChecker.of(application(t, call, parameters, env));
            case FILTER -> {
                if (n != 2 || !(parameters.get(1) instanceof SetNode.Lambda)) {
                    yield generic(t, call, env);
                }
                Application applied = application(t, call, parameters, env);
                yield new TypedFilter(applied.args().get(0), Args.lambda(applied, 1), applied.out(),
                        TypedFilter.Stamp.NONE);
            }
            case MAP -> n == 2 && parameters.get(1) instanceof SetNode.Lambda
                    ? MapChecker.of(t, application(t, call, parameters, env)) : generic(t, call, env);
            // a limit of no bound is what it limits
            case LIMIT, TAKE -> n == 2 && parameters.get(1) instanceof SetNode.Many bound && bound.values().isEmpty()
                    ? direct(t, parameters.get(0), env)
                    : SlicingChecker.of(t, form.get(), application(t, call, parameters, env));
            case DROP, SLICE -> SlicingChecker.of(t, form.get(), application(t, call, parameters, env));
            case LEGACY_NAVIGATE -> n < 3 || !(parameters.get(1) instanceof SetNode.Col) ? generic(t, call, env)
                    : n == 3 ? routes(t, call, env) : navigate(t, call, env);
            // (rows, ~[key: r|...], ~[aggregate: r|...: values|...]): any other grouping is re-written first
            case GROUP_BY -> n == 3 && parameters.get(1) instanceof SetNode.Cols keys
                    && parameters.get(2) instanceof SetNode.Cols aggregates
                    && keys.colSpecs().stream().allMatch(c -> c.function1() != null && c.function2() == null)
                    && aggregates.colSpecs().stream().allMatch(c -> c.function1() != null && c.function2() != null)
                    ? GroupByChecker.of(application(t, call, parameters, env)) : generic(t, call, env);
            case SELECT -> SelectChecker.of(application(t, call, parameters, env));
            // one column is the list of it
            case DISTINCT -> DistinctChecker.of(t, application(t, named(call, "distinct"),
                    n == 2 && parameters.get(1) instanceof SetNode.Col one
                            ? List.of(parameters.get(0), new SetNode.Cols(List.of(one))) : parameters, env));
            // (rows, ~[column: r|...]): a window, an aggregate and a legacy column are other shapes of it
            case EXTEND -> {
                if (n != 2 || !columns(parameters.get(1), true)) {
                    yield generic(t, call, env);
                }
                Application applied = application(t, named(call, "extend"), parameters, env);
                yield new TypedExtend(applied.args().get(0), Args.funcCols(applied.args().get(1)), applied.out());
            }
            case PROJECT -> {
                if (n != 2 || !columns(parameters.get(1), false)) {
                    yield generic(t, call, env);
                }
                // a column that states no function is the read of it
                List<SetNode.Col> mapped = new ArrayList<>();
                for (SetNode.Col col : parameters.get(1) instanceof SetNode.Cols list ? list.colSpecs()
                        : List.of((SetNode.Col) parameters.get(1))) {
                    SetNode.Row x = new SetNode.Row("x");
                    mapped.add(col.function1() != null ? col : new SetNode.Col(col.name(),
                            new SetNode.Lambda(List.of(x), List.of(new SetNode.Read(x, col.name()))), null, null));
                }
                yield ProjectChecker.of(application(t, named(call, "project"),
                        List.of(parameters.get(0), new SetNode.Cols(mapped)), env), Map.of());
            }
            case JOIN -> n == 3 && call.function().equals(Pure.Lite.JOIN_SLOT)
                    && parameters.get(1) instanceof SetNode.Col ? joinSlot(t, call, env) : generic(t, call, env);
            case ASC -> SortChecker.sortInfo(application(t, call, parameters, env), true);
            case DESC -> SortChecker.sortInfo(application(t, call, parameters, env), false);
            case SORT_BY -> SortChecker.sortBy(application(t, call, parameters, env), true, null);
            case SORT_BY_REVERSED -> SortChecker.sortBy(application(t, call, parameters, env), false, null);
            case LET -> throw LetChecker.malformed(n);
            case SOURCE_URL -> throw SourceUrlChecker.noUrl();
            case DEACTIVATE, GET_RELATIONAL_CSV_DATA, GENERATE_TEST_DATA, GENERATE_SEED_DATA_STRING,
                    PLAN_TEST_DATA_GENERATION, MAY_EXECUTE_ALLOY_TEST, MAY_EXECUTE_LEGEND_TEST, VALIDATE, TABLE_TO_TDS,
                    SORT, RENAME, EMPTY_FIRST, EMPTY_LAST, WITHOUT, READ, LATEST, FOR_VECTOR_JSON,
                    GROUP_BY_WITH_WINDOW_SUBSET, AGGREGATE, AS_OF_JOIN, MATCH, EVAL, TDS, FLATTEN, PIVOT, COLUMNS,
                    TO_JSON, TDS_TO_JSON_KV, GET_ALL_FOR_EACH_DATE, GET_ALL_VERSIONS,
                    GET_ALL_VERSIONS_IN_RANGE, FROM, WRITE, DELETE, UPDATE, MERGE, FOLD, NAVIGATE, ROUTE, INLINE_VIEW,
                    RECURSE, STAGE, IS_DISTINCT, GRAPH_FETCH, GRAPH_FETCH_CHECKED, SERIALIZE, OVER ->
                    generic(t, call, env);
        };
    }

    /** A call of a function: its overload chosen from its arguments, and applied to them. */
    private static TypedSpec generic(Typer t, SetNode.Call call, Env env) {
        Application a = application(t, call, call.parameters(), env);
        TypedFunction chosen = a.chosen();
        return NativeFn.TyperForm.of(chosen.id()).orElse(null) == NativeFn.TyperForm.UNION ? union(t, a)
                : t.applied(a, env);
    }

    /** The overload of {@code call}'s function that takes {@code parameters}, applied to them; refused where none
     *  does. */
    private static Application application(Typer t, SetNode.Call call, List<SetNode> parameters, Env env) {
        for (SetNode parameter : parameters) {
            if (Overloads.deferredNode(parameter)) {
                return t.checkDeferredNodes(call.function(), call.referents(), parameters, env);
            }
        }
        List<TypedSpec> args = new ArrayList<>(parameters.size());
        for (SetNode parameter : parameters) {
            args.add(direct(t, parameter, env));
        }
        return t.checkGenericTyped(call.function(), call.referents(), args);
    }

    /** {@code union(first, others)}, applied as {@code a}: the distinct values of all, {@code others} one of them or
     *  a list of them. */
    private static TypedSpec union(Typer t, Application a) {
        TypedSpec all = a.args().get(0);
        for (TypedSpec other : a.args().get(1) instanceof TypedCollection list ? list.elements()
                : List.of(a.args().get(1))) {
            all = ConcatenateChecker.of(t, all, other, args -> t.checkGenericTyped(
                    Pure.CONCATENATE__T_MANY__T_MANY.qualifiedName(), List.of(), args));
        }
        return DistinctChecker.of(t, t.checkGenericTyped(Pure.DISTINCT__T_MANY.qualifiedName(), List.of(),
                List.of(all)));
    }

    /** {@code legacyNavigate(rows, ~slot: |Target.all(), <target rows>, {s,t|cond}[, 'setId'])}. */
    private static TypedSpec navigate(Typer t, SetNode.Call call, Env env) {
        List<SetNode> parameters = call.parameters();
        int n = parameters.size();
        SetNode.Col slot = slot(call);
        return NavigateChecker.legacyOf(t,
                NavigateChecker.legacySignature(t.functionCandidates(call.function(), call.referents()), n),
                slot.name(), slot.alias(), n == 5 ? part(call, 4, SetNode.Text.class).value() : null,
                () -> direct(t, parameters.get(0), env), lambda(t, stated(call, slot), env),
                () -> direct(t, parameters.get(2), env), lambda(t, part(call, 3, SetNode.Lambda.class), env));
    }

    /** {@code legacyNavigate(rows, ~slot: |Target.all(), [route(target, rows, {s,t|cond}), ...])}. */
    private static TypedSpec routes(Typer t, SetNode.Call call, Env env) {
        SetNode.Col slot = slot(call);
        List<SetNode> routes = part(call, 2, SetNode.Many.class).values();
        return NavigateChecker.legacyRoutesOf(t,
                NavigateChecker.legacySignature(t.functionCandidates(call.function(), call.referents()), 3),
                NavigateChecker.routeSignature(t), slot.name(), slot.alias(),
                () -> direct(t, call.parameters().get(0), env), lambda(t, stated(call, slot), env),
                routes.size(), at -> {
                    SetNode.Call route = (SetNode.Call) routes.get(at);
                    return new Part.Route(() -> direct(t, route.parameters().get(0), env),
                            () -> direct(t, route.parameters().get(1), env),
                            lambda(t, part(route, 2, SetNode.Lambda.class), env));
                });
    }

    /** {@code join(rows, ~slot: |<target rows>, {s,t|cond})}, the slot's own. */
    private static TypedSpec joinSlot(Typer t, SetNode.Call call, Env env) {
        SetNode.Col slot = slot(call);
        return JoinChecker.slotOf(t, slot.name(), slot.alias(), () -> direct(t, call.parameters().get(0), env),
                lambda(t, stated(call, slot), env), lambda(t, part(call, 2, SetNode.Lambda.class), env));
    }

    private static Part.Function lambda(Typer t, SetNode.Lambda lambda, Env env) {
        return (against, b) -> t.typeLambdaNode(lambda, against, b, env);
    }

    private static SetNode.Col slot(SetNode.Call call) {
        return part(call, 1, SetNode.Col.class);
    }

    /** The function {@code slot}, a column of {@code call}, states. */
    private static SetNode.Lambda stated(SetNode.Call call, SetNode.Col slot) {
        SetNode.Lambda function = slot.function1();
        if (function == null) {
            throw shape(call);
        }
        return function;
    }

    /** Argument {@code at} of {@code call}, a call only the normalizer makes, which gives it a {@code kind}. */
    private static <T extends SetNode> T part(SetNode.Call call, int at, Class<T> kind) {
        if (at >= call.parameters().size() || !kind.isInstance(call.parameters().get(at))) {
            throw shape(call);
        }
        return kind.cast(call.parameters().get(at));
    }

    private static IllegalStateException shape(SetNode.Call call) {
        return new IllegalStateException("a set's '" + call.function() + "' is not the call the normalizer makes");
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

    /** The body of a branch, a function of no parameter: its one expression, or failures and then the value they
     *  stand before ({@link IfChecker#failThenValue}). */
    private static TypedSpec branch(Typer t, SetNode.Lambda thunk, Env env) {
        List<TypedSpec> body = new ArrayList<>(thunk.body().size());
        for (SetNode statement : thunk.body()) {
            body.add(direct(t, statement, env));
        }
        TypedSpec value = body.size() == 1 ? body.get(0) : IfChecker.failThenValue(body);
        if (value == null) {
            throw new IllegalStateException("a branch of a set states neither a value nor failures before one");
        }
        return value;
    }
}
