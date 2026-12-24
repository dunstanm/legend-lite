// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.builtin.Pure;
import com.legend.compiler.spec.typed.TypedCast;
import com.legend.compiler.spec.typed.TypedFrom;
import com.legend.compiler.spec.typed.TypedIf;
import com.legend.compiler.spec.typed.TypedLambda;
import com.legend.compiler.spec.typed.TypedNativeCall;
import com.legend.compiler.spec.typed.TypedSerializeGraph;
import com.legend.compiler.spec.typed.TypedSpec;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The arrays of a fetched document that have no order of their own: nothing in the program sorts their rows, so they
 * arrive in whatever order the database gives. Read from what the program asked, never from the statement, so that a
 * sort the statement lost does not pass for one nobody asked for.
 */
public final class UnorderedArrays {

    /** The functions that answer the document they are given, as it is written or spaced otherwise. */
    private static final Set<String> SAME_DOCUMENT = Set.of(
            Pure.TO_ONE__T_MANY.qualifiedName(),
            Pure.PARSE_JSON__STRING_1.qualifiedName(),
            Pure.PARSE_JSON_LENIENTLY__STRING_1.qualifiedName(),
            Pure.TO_PRETTY_JSON_STRING.qualifiedName(),
            Pure.TO_COMPACT_JSON_STRING.qualifiedName());

    private UnorderedArrays() {
    }

    /** Those below the root of the document {@code resolved}, a side after the store resolver, answers: each by the
     *  properties that lead to it. */
    public static List<List<String>> of(TypedSpec resolved) {
        Set<List<String>> out = new LinkedHashSet<>();
        document(resolved, List.of(), out);
        return List.copyOf(out);
    }

    private static void document(TypedSpec s, List<String> path, Set<List<String>> out) {
        switch (s) {
            case TypedSerializeGraph g -> {
                if (g.checkedConstraints() == null) {   // a defect names an element by its place
                    properties(g, g.objectReference() == null ? path : below(path, "value"), out);
                }
            }
            case TypedCast c -> document(c.source(), path, out);
            case TypedFrom f -> document(f.source(), path, out);
            case TypedIf i -> {
                for (TypedSpec branch : i.children().subList(1, i.children().size())) {
                    document(branch instanceof TypedLambda l ? l.body().getLast() : branch, path, out);
                }
            }
            case TypedNativeCall c when SAME_DOCUMENT.contains(c.callee().qualifiedName()) ->
                    document(c.args().get(0), path, out);
            default -> {
            }
        }
    }

    private static void properties(TypedSerializeGraph g, List<String> path, Set<List<String>> out) {
        List<TypedSerializeGraph.Child> children = new ArrayList<>(g.nested());
        g.subTypePatches().forEach(p -> children.addAll(p.children()));
        for (TypedSerializeGraph.Child c : children) {
            TypedSerializeGraph node = c.node();
            List<String> here = below(path, c.property());
            // an inline child is read off its parent's own row: one element at most
            if (node.arrayWrap() && !node.inlineChild()
                    && OrderView.of(node.source(), List.of()) == OrderView.INCIDENTAL) {
                out.add(here);
            }
            properties(node, here, out);
        }
    }

    private static List<String> below(List<String> path, String property) {
        List<String> out = new ArrayList<>(path);
        out.add(property);
        return List.copyOf(out);
    }
}
