// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.base.RunControl;
import com.legend.caller.Caller;
import com.legend.caller.SignIn;
import com.legend.compiler.element.ModelContext;
import com.legend.executionplan.DataStores;
import com.legend.json.Json;
import com.legend.planner.DeploymentCommand;
import com.legend.result.Output;
import com.legend.result.Unjoined;

import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.ArrayList;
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
    public static boolean goOn(List<Follower> commands, BiConsumer<String, LiteV1Api.Refusal> failed) {
        Set<String> behind = new LinkedHashSet<>();
        for (Follower each : commands) {
            List<String> reads = each.after().stream().filter(behind::contains).toList();
            LiteV1Api.Refusal why = reads.isEmpty() ? null : because("it reads the views of "
                    + String.join(" and ", reads) + ", not refreshed");
            if (why == null) {
                try {
                    each.command().run();
                } catch (IllegalArgumentException e) {
                    // the planner's refusal of the command, in its words
                    why = because(String.valueOf(e.getMessage()));
                } catch (RuntimeException | StackOverflowError e) {
                    // whatever it is, it is this one's: the rest do not wait on it
                    why = LiteV1Api.refusal(e);
                } catch (IOException e) {
                    why = because(e.toString());
                }
            }
            if (why != null) {
                behind.add(each.name());
                failed.accept(each.name(), why);
            }
        }
        return behind.isEmpty();
    }

    private static LiteV1Api.Refusal because(String why) {
        return new LiteV1Api.Refusal(LiteV1Api.Kind.REQUEST, why, null, null);
    }

    /** {@code command} run on {@code deployment}, its {@code files} by their digests, then what follows it: each answer
     *  printed on {@code out} as it lands, and what goes wrong after the command itself on {@code err}. Whether all of it
     *  landed; a failure of the command's own is thrown, and nothing follows it. */
    static boolean run(ModelContext ctx, String deployment, DeploymentCommand command, DataStores files,
            Map<String, String> environment, PrintStream out, PrintStream err) throws IOException {
        DeploymentCommand.Next next = DeploymentCommand.next(ctx, deployment, command);
        print(ctx, deployment, command, files, environment, out, err);
        if (next.refused() != null) {
            err.println("ERROR: " + next.refused());
            return false;
        }
        List<Follower> commands = next.commands().stream().map(f -> new Follower(f.name(), f.after(),
                () -> print(ctx, deployment, f.command(), DataStores.none(), environment, out, err))).toList();
        return goOn(commands, (name, why) -> err.println("ERROR: " + name + " is not refreshed: "
                + why.message()));
    }

    /** {@code deployment/run}'s answer: the command its request names, run as {@code who}, who asks, with the files they
     *  {@code sent}; then what follows it, the same way: {@code {rows, next}}, the command's own rows, then each {@code
     *  {name, rows}} or, where one failed, {@code {name, failed, raise?}}, its raise's kind as a refusal has it ({@link
     *  LiteV1Api.Refusal}); and {@code {failed}} alone where the run could go on to none. Beside {@code rows} is {@code
     *  unjoined}, each {@code {table, why}}, where the small files of a table that command changed could not be joined after.
     *  What landed stays landed, so an answer whose {@code next} says {@code failed} is an answer all the same; a
     *  failure of the command's own is thrown, and nothing follows it. */
    static String answer(String body, Caller who, SentFiles sent, RunControl control) {
        LiteV1Api.Request in = LiteV1Api.read(body, "a deployment/run request", Set.of(), "model", "deployment", "command");
        String deployment = LiteV1Api.text(in, "deployment");
        DeploymentCommand command = CommandRequest.read(LiteV1Api.object(in, "command"));
        ModelContext ctx = Compiler.compileModel(LiteV1Api.text(in, "model"));
        try (SentFiles.Taken files = sent.take(who, command)) {
            DeploymentCommand.Next next = DeploymentCommand.next(ctx, deployment, command);
            String rows = rows(ctx, deployment, command, files.stores(), who, control);
            List<String> went = new ArrayList<>();
            if (next.refused() != null) {
                went.add("{\"failed\":" + Json.toCompact(next.refused()) + "}");
            } else {
                goOn(next.commands().stream().map(f -> new Follower(f.name(), f.after(), () -> went.add("{\"name\":"
                        + Json.toCompact(f.name()) + "," + rows(ctx, deployment, f.command(), DataStores.none(), who,
                                control) + "}"))).toList(), (name, why) -> went.add("{\"name\":" + Json.toCompact(name)
                                        + ",\"failed\":" + Json.toCompact(why.message()) + (why.raise() == null ? ""
                                                : ",\"raise\":" + Json.toCompact(why.raise())) + "}"));
            }
            return "{" + rows + ",\"next\":[" + String.join(",", went) + "]}";
        } catch (IllegalArgumentException e) {
            // the planner's refusal of the command, in its words
            throw new LiteV1Api.MalformedRequest(String.valueOf(e.getMessage()), e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The members of an answer that say what {@code command} did: its {@code rows}, and the tables it left {@code unjoined}. */
    private static String rows(ModelContext ctx, String deployment, DeploymentCommand command, DataStores files,
            Caller who, RunControl control) throws IOException {
        StringWriter rows = new StringWriter();
        List<Unjoined> unjoined = Execution.command(ctx, deployment, command, files, new SignIn.Asking(who),
                new Output.JsonRows(rows), control);
        return "\"rows\":" + rows + (unjoined.isEmpty() ? "" : ",\"unjoined\":" + Json.toCompact(unjoined.stream().map(u ->
                new java.util.TreeMap<>(Map.of("table", u.table(), "why", u.why()))).toList()));
    }

    private static void print(ModelContext ctx, String deployment, DeploymentCommand command, DataStores files,
            Map<String, String> environment, PrintStream out, PrintStream err) throws IOException {
        StringWriter answer = new StringWriter();
        List<Unjoined> unjoined = Execution.command(ctx, deployment, command, files,
                new SignIn.Environment(environment), new Output.Csv(answer), new RunControl());
        out.print(answer);
        out.flush();
        unjoined.forEach(u -> err.println("WARNING: the small files of the table " + u.table() + " are not compacted: "
                + u.why()));
    }
}
