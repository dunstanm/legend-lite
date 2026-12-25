// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.spec.typed.TypedCopyInstance;
import com.legend.compiler.spec.typed.TypedNavigate;
import com.legend.compiler.spec.typed.TypedNewInstance;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedUserCall;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * The comparison behind {@link ExtendedSet}: every function a model's mappings are written as, typed as the
 * type-checker types it ({@link SpecCompiler#compile}: a set that extends another takes its parent's parts) and typed
 * whole from its own code ({@link SpecCompiler#compileWhole}). The two typings are the same tree, node for node, the
 * identities of one standing one to one for the identities of the other; and a set that extends another shares no
 * identity with its parent. A test of a model asks for {@link #of} and reads what differs.
 */
public final class ExtendedSetTypings {

    /** What the comparison of a model found; {@code takingNothing}: the sets that map rows of their parent's type and
     *  take no part of its typing. */
    public record Found(int functions, int extending, int takingFromParent, List<String> takingNothing,
            List<String> differences) {
    }

    private ExtendedSetTypings() {
    }

    /** {@code ctx}'s generated functions compared, every mapping expanded. */
    public static Found of(ModelContext ctx) {
        SpecCompiler asTyped = new SpecCompiler(ctx);
        SpecCompiler whole = new SpecCompiler(ctx);
        List<String> takingNothing = new ArrayList<>();
        List<String> differences = new ArrayList<>();
        int functions = 0;
        int extending = 0;
        int taking = 0;
        for (String fqn : new TreeSet<>(ctx.functionFqns())) {
            if (!fqn.contains("$")) {
                continue;
            }
            for (TypedFunction fn : ctx.findFunction(fqn)) {
                functions++;
                Object a = typed(() -> whole.compileWhole(fn));
                Object b = typed(() -> asTyped.compile(fn));
                String at = difference(a, b, "body", new IdentityHashMap<>(), new IdentityHashMap<>());
                if (at != null) {
                    differences.add(fqn + ": " + at);
                }
                TypedFunction parent = ExtendedSet.parentOf(fn, ctx);
                if (parent == null) {
                    continue;
                }
                extending++;
                if (!(b instanceof CompiledFunction child) || !(typed(() -> asTyped.compile(parent))
                        instanceof CompiledFunction typedParent)) {
                    continue;
                }
                IdentityHashMap<Object, Boolean> parentNodes = new IdentityHashMap<>();
                IdentityHashMap<Object, Boolean> parentIdentities = new IdentityHashMap<>();
                typedParent.body().forEach(s -> collect(s, parentNodes, parentIdentities));
                IdentityHashMap<Object, Boolean> nodes = new IdentityHashMap<>();
                IdentityHashMap<Object, Boolean> identities = new IdentityHashMap<>();
                child.body().forEach(s -> collect(s, nodes, identities));
                if (nodes.keySet().stream().anyMatch(parentNodes::containsKey)) {
                    taking++;
                } else if (ExtendedSet.sameRows(child, typedParent)) {
                    takingNothing.add(fqn);
                }
                if (identities.keySet().stream().anyMatch(parentIdentities::containsKey)) {
                    differences.add(fqn + ": shares an identity with its parent " + parent.qualifiedName());
                }
            }
        }
        return new Found(functions, extending, taking, takingNothing, differences);
    }

    private static Object typed(java.util.function.Supplier<CompiledFunction> typing) {
        try {
            return typing.get();
        } catch (RuntimeException e) {
            return e;
        }
    }

    /** Every node of {@code tree}, and every identity a node of it carries. */
    private static void collect(TypedSpec tree, IdentityHashMap<Object, Boolean> nodes,
            IdentityHashMap<Object, Boolean> identities) {
        if (nodes.put(tree, true) != null) {
            return;
        }
        if (tree instanceof TypedNewInstance made) {
            identities.put(made.evaluation().origin(), true);
        }
        if (tree instanceof TypedCopyInstance copy) {
            identities.put(copy.evaluation().origin(), true);
        }
        if (tree instanceof TypedUserCall call && call.origin() != null) {
            identities.put(call.origin(), true);
        }
        if (tree instanceof TypedNavigate step) {
            collect(step.target(), nodes, identities);
        }
        tree.children().forEach(c -> collect(c, nodes, identities));
    }

    /**
     * Where {@code a} and {@code b} first differ, or null where they are the same: records component by component,
     * lists and maps element by element in order, an error by its message. An identity ({@code origin}) of one stands
     * for one identity of the other throughout.
     */
    static @com.legend.base.Nullable String difference(@com.legend.base.Nullable Object a,
            @com.legend.base.Nullable Object b, String path, IdentityHashMap<Object, Object> aToB,
            IdentityHashMap<Object, Object> bToA) {
        if (a == b) {
            return null;
        }
        if (a == null || b == null || a.getClass() != b.getClass()) {
            return path + ": " + brief(a) + " against " + brief(b);
        }
        if (a instanceof Throwable x && b instanceof Throwable y) {
            return String.valueOf(x.getMessage()).equals(String.valueOf(y.getMessage())) ? null
                    : path + ": " + brief(x.getMessage()) + " against " + brief(y.getMessage());
        }
        if (a.getClass().isRecord()) {
            for (RecordComponent component : a.getClass().getRecordComponents()) {
                Object x;
                Object y;
                try {
                    component.getAccessor().setAccessible(true);
                    x = component.getAccessor().invoke(a);
                    y = component.getAccessor().invoke(b);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                String at = path + "." + component.getName();
                if (component.getName().equals("origin") && x != null && y != null) {
                    Object stood = aToB.putIfAbsent(x, y);
                    Object back = bToA.putIfAbsent(y, x);
                    if (stood != null && stood != y || back != null && back != x) {
                        return at + ": the identities of the two do not stand one to one";
                    }
                    continue;
                }
                String inner = difference(x, y, at, aToB, bToA);
                if (inner != null) {
                    return inner;
                }
            }
            return null;
        }
        if (a instanceof List<?> x && b instanceof List<?> y) {
            if (x.size() != y.size()) {
                return path + ": " + x.size() + " against " + y.size() + " elements";
            }
            for (int i = 0; i < x.size(); i++) {
                String inner = difference(x.get(i), y.get(i), path + "[" + i + "]", aToB, bToA);
                if (inner != null) {
                    return inner;
                }
            }
            return null;
        }
        if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
            if (!new ArrayList<>(x.keySet()).equals(new ArrayList<>(y.keySet()))) {
                return path + ": keys " + x.keySet() + " against " + y.keySet();
            }
            for (Object key : x.keySet()) {
                String inner = difference(x.get(key), y.get(key), path + "{" + key + "}", aToB, bToA);
                if (inner != null) {
                    return inner;
                }
            }
            return null;
        }
        if (a instanceof Optional<?> x && b instanceof Optional<?> y) {
            return difference(x.orElse(null), y.orElse(null), path, aToB, bToA);
        }
        return a.equals(b) ? null : path + ": " + brief(a) + " against " + brief(b);
    }

    private static String brief(@com.legend.base.Nullable Object o) {
        String text = String.valueOf(o);
        return text.length() > 160 ? text.substring(0, 160) + "..." : text;
    }
}
