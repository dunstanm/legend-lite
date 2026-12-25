// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.Execution;
import com.legend.base.RunControl;
import com.legend.compiler.element.ModelContext;
import com.legend.error.DataError;
import com.legend.error.LegendCompileException;
import com.legend.error.NotImplementedException;
import com.legend.executionplan.DataStores;
import com.legend.planner.DeploymentCommand;
import com.legend.result.Output;

import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * A COMMAND ON A DEPLOYMENT RUN TO ITS END, by Java's runner: the command, then each one that follows it ({@link
 * DeploymentCommand#next}; docs/designs/2026-12-24-materialized-views-and-availability.md, step 3), as the server
 * program's {@code load} and {@code refresh} run it, and as every other runner is held to by the shared cases
 * (engine-client/test/fixtures/deployment-cases.json).
 */
public final class CommandRun {

    private CommandRun() {
    }

    /** A command that follows another, as its runner holds it: its name, those before it that it reads, and its run. */
    public record Follower(String name, List<String> after, Runs command) {
    }

    /** A command run: planned, its plan run, and its answer written. */
    @FunctionalInterface
    public interface Runs {
        void run() throws IOException;
    }

    /** {@code commands} run in turn, and whether each has landed or had nothing to land. One that fails undoes nothing:
     *  {@code failed} is told its name and why, and so it is of each that reads it, which is passed by; the rest
     *  run. */
    public static boolean goOn(List<Follower> commands, BiConsumer<String, String> failed) {
        Set<String> behind = new LinkedHashSet<>();
        for (Follower each : commands) {
            List<String> reads = each.after().stream().filter(behind::contains).toList();
            String why = reads.isEmpty() ? null : "it reads the views of " + String.join(" and ", reads) + ", which "
                    + (reads.size() == 1 ? "is" : "are") + " not";
            if (why == null) {
                try {
                    each.command().run();
                } catch (IOException | UncheckedIOException e) {
                    why = e.toString();
                } catch (LegendCompileException | DataError | NotImplementedException | IllegalArgumentException e) {
                    why = String.valueOf(e.getMessage());
                }
            }
            if (why != null) {
                behind.add(each.name());
                failed.accept(each.name(), why);
            }
        }
        return behind.isEmpty();
    }

    /** {@code command} run on {@code deployment}, its {@code files} by their digests, then what follows it: each answer
     *  printed on {@code out} as it lands, and what fails after the command itself on {@code err}. Whether all of it
     *  landed; a failure of the command's own is thrown, and nothing follows it. */
    static boolean run(ModelContext ctx, String deployment, DeploymentCommand command, DataStores files,
            Map<String, String> environment, PrintStream out, PrintStream err) throws IOException {
        DeploymentCommand.Next next = DeploymentCommand.next(ctx, deployment, command);
        print(ctx, deployment, command, files, environment, out);
        if (next.refused() != null) {
            err.println("ERROR: " + next.refused());
            return false;
        }
        List<Follower> commands = next.commands().stream().map(f -> new Follower(f.name(), f.after(),
                () -> print(ctx, deployment, f.command(), DataStores.none(), environment, out))).toList();
        return goOn(commands, (name, why) -> err.println("ERROR: " + name + " is not refreshed: " + why));
    }

    private static void print(ModelContext ctx, String deployment, DeploymentCommand command, DataStores files,
            Map<String, String> environment, PrintStream out) throws IOException {
        StringWriter answer = new StringWriter();
        Execution.command(ctx, deployment, command, files, environment, new Output.Csv(answer), new RunControl());
        out.print(answer);
        out.flush();
    }
}
