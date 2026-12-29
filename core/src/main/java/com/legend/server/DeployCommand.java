// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.Compiler;
import com.legend.Execution;
import com.legend.base.Nullable;
import com.legend.base.RunControl;
import com.legend.caller.SignIn;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The server program's {@code deploy}: the tables a deployment's loads and refreshes land in made in its history target's
 * database, and its access points put there, each as a view, or as a function where it takes parameters ({@link
 * Execution#command}), so that any tool that speaks SQL reads them. It reads its command line and prints what it deployed.
 * A command and no route of the server's, as {@link LoadCommand} is: whoever runs it is the caller.
 */
final class DeployCommand {

    static final int DEPLOYED = 0;
    static final int REFUSED = 1;
    static final int NOT_UNDERSTOOD = 2;

    static final String USAGE = """
            legend-lite deploy --model PATH... --deployment NAME [--duckdb-library FILE] [--help]
              --model PATH         the model: a .pure file, or a folder with every .pure file under it; repeatable
              --deployment NAME    the deployment: its tables, and its data products' access points, on its history
                                   target: DuckDB, Postgres or Snowflake, or its tables alone on BigQuery
              --duckdb-library FILE  as the server's
            First it makes each table that is missing: one for each dataset and each materialized view of the ingests the
            deployment deploys, and beside them the record of their batches, their locks and their business dates. A load
            and a refresh make none, so a deployment is deployed before its first load, and again when its model has a new
            dataset. A table that is there stays as it is, with its rows; where its columns or its key are not the
            model's, the deploy is refused by its name (a dataset whose columns or key must change takes a new name). A
            table is never dropped.
            Then each access point becomes a view, or a function where it takes parameters, in a schema named for its data
            product (trades::Desk.positions is trades__desk.positions). It answers what legend-lite answers for
            #P{trades::Desk.positions}# on that deployment, and legend-lite's own reads do not use it.
              SELECT * FROM trades__desk.positions
              SELECT * FROM trades__desk.trades_at('XLON')          on Snowflake: FROM TABLE(trades__desk.trades_at('XLON'))
            A function's parameter is one value or none of a String, an Integer, a Float, a Boolean, a StrictDate or a
            DateTime. On Snowflake an argument is written in its parameter's own type: 1.5::FLOAT, NULL::VARCHAR,
            '2026-12-24 09:00:00'::TIMESTAMP_NTZ.
            On Postgres and Snowflake a view answers the same whatever its reader's session has set: its time zone, the
            day its weeks begin, how it writes and reads a date, where no value sorts. On DuckDB a view answers as its
            reader's own queries do under settings the reader's own session changed (default_collation, default_order,
            integer_division and the like): legend-lite's answer is the answer under DuckDB's defaults. That reader
            has opened the file with a DuckDB of their own; where a query goes through legend-lite, the session is its own.
            A view holds only what a reader with those settings turned another way has been shown to read as
            legend-lite does: comparisons, arithmetic, texts, the clock, a date's parts, arithmetic and text, a member
            of a document, counts, sums, averages, the least and the most, sorts, limits, inner joins. An access point
            that holds anything else is refused by name: parseDate, format, convertTimeZone, a list or a document made
            in it, a percentile, a left join among them.
            currentUserId() alone is its reader's: the database user who is querying, so a filter on it gives each reader
            their own rows. A view or a function that asks it is made as the protected kind (on Postgres a view with
            security_barrier, on Snowflake SECURE), so that no reader is shown the rows it hides. On Snowflake the
            deploy first asks whether a view is told its reader, and deploys nothing where it is told none.
            Prints, as CSV, a line for each access point: its path, the name it is deployed under, and view or function.
            One whose target is another engine is left out, and says so. A view or a function of an earlier deploy whose
            access point the model no longer has, or no longer has here, stays where it is, and is listed as left over; one
            of a data product the deployment no longer deploys stays too, and is not listed. Last, but on BigQuery, a line
            for each table in the deployment's schemas that none of its ingests has.
            Deploying again replaces each one. A view or a function of the same name that legend-lite did not deploy is
            refused, and left as it was. On DuckDB and Postgres a deploy happens whole or not at all, but for tables in a
            catalog, which are made before the rest; on Snowflake and BigQuery each table, view and function is made by
            itself, and running it again finishes one that broke.
            legend-lite gives nobody a right: a reader needs one on the schema and on the view or the function, and none
            on the tables behind it. Rights already given stay; on Postgres, unless its columns or its parameters changed.
            Exits with 0 where every access point is deployed, 1 where the deploy is refused or fails, 2 where this command
            line is wrong.
            It signs in as legend-lite load does (legend-lite load --help), and the user must be allowed to make schemas,
            tables, views and functions in the database. A schema that is there already is not asked for. A DuckDB file is
            one program's at a time, as it is for a load.""";

    private DeployCommand() {
    }

    /** Whether {@code args} ask for a deploy. */
    static boolean asked(String[] args) {
        return LoadCommand.word(args, "deploy") < args.length;
    }

    /** The command {@code args} name, run: its answer printed on {@code out}, why it deploys nothing on {@code err},
     *  and the code the program ends with answered. */
    static int run(String[] args, Map<String, String> environment, PrintStream out, PrintStream err) {
        int code = NOT_UNDERSTOOD;
        String why;
        try {
            Asked asked = read(args);
            if (asked == null) {
                out.println(USAGE);
                return DEPLOYED;
            }
            code = REFUSED;
            StringWriter answer = new StringWriter();
            Execution.command(Compiler.compileModel(LoadCommand.sources(asked.models())), asked.deployment(),
                    new DeploymentCommand.Deploy(), DataStores.none(), new SignIn.Environment(environment),
                    new Output.Csv(answer), new RunControl());
            out.print(answer);
            out.flush();
            return DEPLOYED;
        } catch (IOException | UncheckedIOException e) {
            why = e.toString();
        } catch (LegendCompileException | DataError | NotImplementedException | IllegalArgumentException e) {
            why = String.valueOf(e.getMessage());
        }
        err.println("ERROR: " + why + (code == NOT_UNDERSTOOD ? " (legend-lite deploy --help)" : ""));
        return code;
    }

    /** {@code args} read, or null where they ask for help. */
    private static @Nullable Asked read(String[] args) {
        List<String> models = new ArrayList<>();
        Map<String, String> once = new LinkedHashMap<>();
        int word = LoadCommand.word(args, "deploy");
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (i == word) {
                continue;
            }
            if (option.equals("--help") || option.equals("-h")) {
                return null;
            }
            if (!List.of("--model", "--deployment", "--duckdb-library").contains(option)) {
                throw new IllegalArgumentException("deploy takes no " + option);
            }
            if (++i == args.length) {
                throw new IllegalArgumentException(option + " names nothing");
            }
            if (option.equals("--model")) {
                models.add(args[i]);
            } else if (once.put(option, args[i]) != null) {
                throw new IllegalArgumentException("deploy takes one " + option);
            }
        }
        String library = once.get("--duckdb-library");
        if (library != null) {
            LegendHttpServer.useLibrary(library);
        }
        if (models.isEmpty()) {
            throw new IllegalArgumentException("deploy needs a --model");
        }
        String deployment = once.get("--deployment");
        if (deployment == null) {
            throw new IllegalArgumentException("deploy needs --deployment");
        }
        return new Asked(models, deployment);
    }

    /** A command line, read. */
    private record Asked(List<String> models, String deployment) {
    }
}
