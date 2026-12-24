// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.testexecutionplan;

import java.util.ArrayList;
import java.util.List;

/**
 * WHICH ARRAYS OF A JSON DOCUMENT HAVE NO ORDER OF THEIR OWN: a fetch's rows arrive in whatever order the database
 * gives, unless the program sorts them. Both judges compare such an array in any order, and every other one in the
 * order it is written in.
 *
 * @param arrays each of them by the properties that lead to it, the root's path empty; the objects of an array share
 *               theirs
 */
public record JsonOrder(List<List<String>> arrays) {

    /** A document whose every array has the order it is written in. */
    public static final JsonOrder WRITTEN = new JsonOrder(List.of());

    private static final List<String> ROOT = List.of();

    public JsonOrder {
        arrays = arrays.stream().map(List::copyOf).toList();
    }

    /** The arrays {@code below} the root, and the root itself where {@code root}. */
    public static JsonOrder of(boolean root, List<List<String>> below) {
        List<List<String>> all = new ArrayList<>(below);
        if (root) {
            all.add(0, ROOT);
        }
        return new JsonOrder(all);
    }

    /** Whether the array at this place is one of them. */
    public boolean free() {
        return arrays.contains(ROOT);
    }

    /** The place of {@code property}'s value. */
    public JsonOrder at(Object property) {
        return written() ? this : new JsonOrder(arrays.stream()
                .filter(path -> !path.isEmpty() && path.getFirst().equals(property))
                .map(path -> path.subList(1, path.size())).toList());
    }

    /** The place each element of the array here is at. */
    public JsonOrder elements() {
        return free() ? new JsonOrder(arrays.stream().filter(path -> !path.isEmpty()).toList()) : this;
    }

    /** Whether no array here or below is free. */
    public boolean written() {
        return arrays.isEmpty();
    }
}
