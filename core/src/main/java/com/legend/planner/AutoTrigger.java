// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.compiler.element.ModelContext;
import com.legend.json.Json;
import com.legend.model.IngestDefinition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * WHAT A LOAD OR A REFRESH GOES ON TO (docs/designs/2026-12-24-materialized-views-and-availability.md, step 3): the
 * ingests marked {@code autoTrigger=true} whose views read a dataset of the command's ingest, directly or through other
 * views, each refreshed once. One is refreshed after every other whose datasets or views it reads: a refresh is a
 * batch of its whole ingest, and puts whatever reads any of it behind. What a view reads is read from its function as
 * typed, as its refresh reads it; where no ingest is marked, none is typed. Read from the model alone: whether one is
 * behind is its own refresh's to find, in the database.
 */
final class AutoTrigger {

    private AutoTrigger() {
    }

    /** What follows a command that landed {@code ingest} on {@code deployment}: a load of its files, or, where {@code
     *  refreshed}, a refresh of its views, which is not repeated unless one that follows puts it behind. Each whose
     *  ingest names the class {@code ingest} does for its batch attributes carries the command's {@code attributes}. */
    static DeploymentCommand.Next next(ModelContext ctx, String deployment, String ingest, boolean refreshed,
            Json.@Nullable Obj attributes) {
        Set<DataProducts.Dataset> views = DeploymentPlanner.landed(ctx, deployment).views();
        Set<String> marked = new LinkedHashSet<>();
        for (DataProducts.Dataset view : views) {
            if (ctx.findIngest(view.ingest()).orElseThrow().autoTriggers()) {
                marked.add(view.ingest());
            }
        }
        if (marked.isEmpty()) {
            return new DeploymentCommand.Next(List.of(), null);
        }
        Map<String, Set<String>> reads = new LinkedHashMap<>();
        Map<String, Set<String>> readsViews = new LinkedHashMap<>();
        // these, and what the text of a view names whose typing is refused: its refresh is gone on to, which says why
        // and lands nothing, so it has no part in the order
        Map<String, Set<String>> mayRead = new LinkedHashMap<>();
        for (DataProducts.Dataset view : views) {
            IngestDefinition own = ctx.findIngest(view.ingest()).orElseThrow();
            var function = new IngestDefinition.View(own, own.dataset(view.name()).orElseThrow());
            try {
                for (DataProducts.Dataset read : DataProducts.typed(ctx, function)) {
                    add(reads, view, read);
                    add(mayRead, view, read);
                    if (views.contains(read)) {
                        add(readsViews, view, read);
                    }
                }
            } catch (RuntimeException | StackOverflowError refused) {
                DataProducts.named(ctx, function).forEach(read -> add(mayRead, view, read));
            }
        }
        marked.retainAll(reached(mayRead, ingest));
        if (refreshed && before(ingest, reads, marked).isEmpty()) {
            marked.remove(ingest);
        }
        List<DeploymentCommand.Follower> commands = new ArrayList<>();
        Set<String> left = new LinkedHashSet<>(marked);
        while (!left.isEmpty()) {
            List<String> ready = left.stream().filter(i -> before(i, reads, left).isEmpty()).toList();
            if (ready.isEmpty()) {
                return new DeploymentCommand.Next(List.of(), loop(reads, left));
            }
            for (String i : ready) {
                commands.add(new DeploymentCommand.Follower(i, new DeploymentCommand.Refresh(i, Set.of(),
                        Objects.equals(attributesType(ctx, i), attributesType(ctx, ingest)) ? attributes : null),
                        before(i, readsViews, marked)));
            }
            ready.forEach(left::remove);
        }
        return new DeploymentCommand.Next(commands, null);
    }

    private static @Nullable String attributesType(ModelContext ctx, String ingest) {
        return ctx.findIngest(ingest).orElseThrow().ingest().batchAttributesType();
    }

    private static void add(Map<String, Set<String>> reads, DataProducts.Dataset view, DataProducts.Dataset read) {
        reads.computeIfAbsent(view.ingest(), i -> new LinkedHashSet<>()).add(read.ingest());
    }

    /** The ingests whose views read {@code ingest}, or one of these. */
    private static Set<String> reached(Map<String, Set<String>> reads, String ingest) {
        Set<String> reached = new LinkedHashSet<>();
        while (true) {
            int before = reached.size();
            reads.forEach((i, read) -> {
                if (read.contains(ingest) || read.stream().anyMatch(reached::contains)) {
                    reached.add(i);
                }
            });
            if (reached.size() == before) {
                return reached;
            }
        }
    }

    /** Those of {@code among} that the views of {@code ingest} read, by {@code reads}, itself aside: its views land
     *  together. */
    private static List<String> before(String ingest, Map<String, Set<String>> reads, Set<String> among) {
        Set<String> read = reads.getOrDefault(ingest, Set.of());
        return among.stream().filter(i -> !i.equals(ingest) && read.contains(i)).toList();
    }

    /** Why the ingests {@code left}, each of which reads another of them, have no order: the first of them found to read
     *  each other, in a loop. */
    private static String loop(Map<String, Set<String>> reads, Set<String> left) {
        List<String> path = new ArrayList<>();
        String at = left.iterator().next();
        while (!path.contains(at)) {
            path.add(at);
            at = before(at, reads, left).getFirst();
        }
        List<String> loop = path.subList(path.indexOf(at), path.size());
        return "the ingests " + String.join(" and ", left.stream().filter(loop::contains).toList()) + " are marked"
                + " autoTrigger=true and read each other, so each one's refresh puts another behind: nothing that follows"
                + " is refreshed. Take the mark off one of them, and refresh that one by hand";
    }
}
