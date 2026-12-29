// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.Compiler;
import com.legend.base.Nullable;
import com.legend.error.DataError;
import com.legend.error.LegendCompileException;
import com.legend.error.NotImplementedException;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.DataStores;
import com.legend.json.Json;
import com.legend.planner.DeploymentCommand;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The server program's {@code load}: one delivery's files, landed as an ingest's next batch on a deployment's history
 * target, and what follows it ({@link CommandRun}). It reads its command line and the files it names, and prints what the batch did.
 * Loading is a command and no route of the server's: whoever runs it is the caller, with that account's files and
 * environment.
 */
final class LoadCommand {

    static final int LANDED = 0;
    static final int REFUSED = 1;
    static final int NOT_UNDERSTOOD = 2;

    static final String USAGE = """
            legend-lite load --model PATH... --deployment NAME --ingest NAME --file DATASET=PATH...
                             [--address DATASET=ADDRESS]... [--may-be-empty DATASET]... [--request ID]
                             [--attributes JSON] [--duckdb-library FILE] [--help]
              --model PATH         the model: a .pure file, or a folder with every .pure file under it; repeatable
              --deployment NAME    the deployment whose history target the delivery lands on
              --ingest NAME        the ingest it is a delivery of, one the deployment deploys
              --file DATASET=PATH  a dataset's file, CSV, Parquet or JSON as the ingest's format says; one for each
                                   dataset the deployment lands of the ingest. A CSV file's values are its columns, in
                                   their order, and after them the field that marks a row deleted, where that is none of
                                   them. It is laid out as the ingest's format says (fieldDelimiter, quoteCharacter,
                                   escapeCharacter, headerRowsToSkipCount, parseHeader): what that leaves out is a comma
                                   between values, no quote, and no line at the top that is no row. A file with a first
                                   line of the columns' names and values in double quotes is
                                   CSV(parseHeader=true, quoteCharacter='"'). A Parquet file (DuckDB and Snowflake) has
                                   those columns by their names, in any order, each of its column's kind. A JSON file
                                   (DuckDB, Postgres and Snowflake) is one object a line: a member of a column's name
                                   is its value, a number in quotes or out of them, a date and a time a text as ISO
                                   8601 writes one; a member of any other name is not read
              --address DATASET=ADDRESS  in place of --file, where the file is, which Snowflake then reads by itself: its
                                   path on a stage (@LANDING/2026-12-22/fills.csv), a stage that is made once over a
                                   private bucket and that this user may read, looked for in the schema the ingest's
                                   tables are in unless its name says another (@OPS.LANDING/fills.csv), or a public
                                   address of S3's (s3://bucket/fills.csv). This program never sees the file: the load
                                   needs a --request, a format that has an escapeCharacter or skips lines
                                   (headerRowsToSkipCount) is refused, and what tells the file from another is
                                   Snowflake's own checksum of it
              --may-be-empty DATASET  a dataset whose snapshot may have no rows: it ends every row kept, or, of a
                                   partitioned dataset, none. Any other snapshot of no rows is refused. So is one with
                                   fewer than its ingest keeps of the rows there (lake::landing.keepAtLeast), and this
                                   lets that land too; repeatable
              --request ID         the delivery's id, 1 to 64 characters. An id lands once: given again with the same
                                   files it lands nothing and is answered with the batch it was, and with other files it
                                   is refused. None given, the files are their own id, each with its dataset, so two
                                   deliveries of the very same files need an id each, and a milestoned dataset's file
                                   that landed before is refused where its rows have changed since: it may come late, or
                                   go back to them. So is one that lands nothing though the model now has it read another
                                   way: its key, its deletes or its dates
              --attributes JSON    what the batch says of itself, its business date say: one JSON object of the class the
                                   ingest names (batchAttributesType=...), as '{"businessDate": "2026-12-24"}', kept in
                                   the batch's record (batch_metadata.additional_metadata, batch_attributes). One that does
                                   not fit the class, or comes where the ingest names none, is refused; so is a delivery
                                   that has landed, given again with other attributes. None need be given
              --duckdb-library FILE  as the server's
            The delivery is the ingest's next batch, and lands whole or not at all. Prints, as CSV, a line for each
            dataset: its batch's number, whether the delivery had landed already, its file's rows, and the rows it added,
            changed and ended. Where a dataset's preprocessors clean a delivery (rows the same in every column, the
            highest version of a key, the whitespace at a text's ends), its file's rows are counted before that.
            Then goes on to the ingests of the deployment marked autoTrigger=true whose materialized views read this
            one's datasets, directly or through other views, and refreshes each as legend-lite refresh does, after those
            its views read: prints its lines, and leaves one that is current as it is. One that fails is named, and so is
            each that reads it, which is passed by; the rest are refreshed, and what has landed stays landed. A delivery
            that had landed already goes on all the same, so this command again brings up what was left behind.
            A refresh whose ingest names the same class for its batch attributes is given these.
            One whose barrier does not hold waits: nothing of it lands, its line says in the column waits_for which batch
            of each ingest its barrier was given, and it is no failure.
            Exits with 0 where the delivery has landed and every ingest it goes on to is current or waits, 1 where any of
            them is refused or fails, 2 where this command line is wrong.
            A connection that names its user and its password (auth: UserNamePassword) signs in with the values of the
            environment variables of those names, its baseVaultReference before each. On Snowflake one names its user and
            its key (auth: SnowflakePublic), and signs in with the values of the environment variables its
            privateKeyVaultReference and its passPhraseVaultReference name. On BigQuery one signs in as Google's own tools
            do (auth: GCPApplicationDefaultCredentials): GOOGLE_APPLICATION_CREDENTIALS names a service account's key file.
            The tables are there already: legend-lite deploy makes them, and a load of a dataset with none is refused by
            its name. The user must be allowed to read, add to and change them, and to make temporary tables; on
            BigQuery to run jobs too.
            Snowflake's JDBC driver and BigQuery's are not part of this program: put the jar on the class path after this
            one's (java -cp THIS.jar:snowflake-jdbc.jar com.legend.server.jetty.Main load ...).
            A DuckDB file is one program's at a time: a load is refused while another program has the file open, as a
            legend-lite server has until 10 minutes after its last query on it.""";

    private LoadCommand() {
    }

    /** Whether {@code args} ask for a load: its word is the first that is neither an option nor an option's value. */
    static boolean asked(String[] args) {
        return word(args, "load") < args.length;
    }

    /** Where {@code command} is among {@code args}, or their length where it is not: a command's word is the first
     *  that is neither an option nor an option's value. */
    static int word(String[] args, String command) {
        for (int i = 0; i < args.length; i += args[i].equals(RefreshCommand.IGNORE_BARRIER) ? 1 : 2) {
            if (args[i].equals(command)) {
                return i;
            }
            if (!args[i].startsWith("--") || args[i].equals("--help")) {
                break;
            }
        }
        return args.length;
    }

    /** The command {@code args} name, run: its answer printed on {@code out}, why it lands nothing on {@code err}, and
     *  the code the program ends with answered. */
    static int run(String[] args, Map<String, String> environment, PrintStream out, PrintStream err) {
        int code = NOT_UNDERSTOOD;
        String why;
        try {
            Asked asked = read(args);
            if (asked == null) {
                out.println(USAGE);
                return LANDED;
            }
            code = REFUSED;
            return asked.load(environment, out, err) ? LANDED : REFUSED;
        } catch (IOException | UncheckedIOException e) {
            why = e.toString();
        } catch (LegendCompileException | DataError | NotImplementedException | IllegalArgumentException e) {
            why = String.valueOf(e.getMessage());
        }
        err.println("ERROR: " + why + (code == NOT_UNDERSTOOD ? " (legend-lite load --help)" : ""));
        return code;
    }

    /** {@code args} read, or null where they ask for help. */
    private static @Nullable Asked read(String[] args) {
        List<String> models = new ArrayList<>();
        Map<String, Path> files = new LinkedHashMap<>();
        Map<String, DeploymentCommand.DatasetFile> addresses = new LinkedHashMap<>();
        Set<String> mayBeEmpty = new LinkedHashSet<>();
        Map<String, String> once = new LinkedHashMap<>();
        int word = word(args, "load");
        for (int i = 0; i < args.length; i++) {
            String option = args[i];
            if (i == word) {
                continue;
            }
            if (option.equals("--help") || option.equals("-h")) {
                return null;
            }
            if (!List.of("--model", "--deployment", "--ingest", "--file", "--address", "--may-be-empty", "--request",
                    "--attributes", "--duckdb-library").contains(option)) {
                throw new IllegalArgumentException("load takes no " + option);
            }
            if (++i == args.length) {
                throw new IllegalArgumentException(option + " names nothing");
            }
            String value = args[i];
            if (option.equals("--model")) {
                models.add(value);
            } else if (option.equals("--may-be-empty")) {
                mayBeEmpty.add(value);
            } else if (option.equals("--file") || option.equals("--address")) {
                boolean held = option.equals("--file");
                int name = value.indexOf('=');
                if (name < 1) {
                    throw new IllegalArgumentException(option + " " + value + " is no DATASET=" + (held ? "PATH" : "ADDRESS"));
                }
                String dataset = value.substring(0, name);
                String at = value.substring(name + 1);
                if (files.containsKey(dataset) || addresses.containsKey(dataset)) {
                    throw new IllegalArgumentException(option + " names two files for " + dataset);
                }
                if (held) {
                    files.put(dataset, Path.of(at));
                } else {
                    addresses.put(dataset, DeploymentCommand.DatasetFile.Located.of(at, null, false));
                }
            } else if (once.put(option, value) != null) {
                throw new IllegalArgumentException("load takes one " + option);
            }
        }
        String library = once.get("--duckdb-library");
        if (library != null) {
            LegendHttpServer.useLibrary(library);
        }
        if (models.isEmpty()) {
            throw new IllegalArgumentException("load needs a --model");
        }
        if (files.isEmpty() && addresses.isEmpty()) {
            throw new IllegalArgumentException("load needs a --file");
        }
        return new Asked(models, needed(once, "--deployment"), needed(once, "--ingest"), files, addresses, mayBeEmpty,
                once.get("--request"), attributes(once.get("--attributes")));
    }

    /** {@code given}, a command line's {@code --attributes}, or null where it says none. */
    static Json.@Nullable Obj attributes(@Nullable String given) {
        if (given == null) {
            return null;
        }
        try {
            if (Json.parse(given) instanceof Json.Obj attributes) {
                return attributes;
            }
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("--attributes " + given + " is no JSON: " + e.getMessage(), e);
        }
        throw new IllegalArgumentException("--attributes " + given + " is no JSON object");
    }

    private static String needed(Map<String, String> given, String option) {
        String value = given.get(option);
        if (value == null) {
            throw new IllegalArgumentException("load needs " + option);
        }
        return value;
    }

    /** A command line, read. */
    private record Asked(List<String> models, String deployment, String ingest, Map<String, Path> files,
            Map<String, DeploymentCommand.DatasetFile> addresses, Set<String> mayBeEmpty, @Nullable String request,
            Json.@Nullable Obj attributes) {

        boolean load(Map<String, String> environment, PrintStream out, PrintStream err) throws IOException {
            Map<String, DeploymentCommand.DatasetFile> delivered = new LinkedHashMap<>(addresses);
            Map<String, Path> stored = new LinkedHashMap<>();
            for (Map.Entry<String, Path> file : files.entrySet()) {
                if (!Files.isRegularFile(file.getValue())) {
                    throw new IllegalArgumentException("--file " + file.getKey() + "=" + file.getValue()
                            + ": no such file");
                }
                DataRef ref = DataStores.reference(file.getValue(), DataRef.Csv.DEFAULT);
                delivered.put(file.getKey(), new DeploymentCommand.DatasetFile.Handed(ref));
                stored.put(ref.digest(), file.getValue());
            }
            return CommandRun.run(Compiler.compileModel(sources(models)), deployment,
                    new DeploymentCommand.Load(ingest, delivered, mayBeEmpty, request, attributes),
                    DataStores.files(stored),
                    environment, out, err);
        }
    }

    /** The files of {@code models}, each a .pure file or a folder of them, in the order their paths are named and
     *  sorted under each. */
    static List<Compiler.ModelSource> sources(List<String> models) throws IOException {
        List<Compiler.ModelSource> sources = new ArrayList<>();
        for (String model : models) {
            Path at = Path.of(model);
            if (!Files.exists(at)) {
                throw new IllegalArgumentException("--model " + model + ": no such file or folder");
            }
            List<Path> files;
            try (Stream<Path> under = Files.walk(at, FileVisitOption.FOLLOW_LINKS)) {
                files = under.filter(f -> Files.isRegularFile(f) && (f.equals(at) || f.toString().endsWith(".pure")))
                        .sorted().toList();
            }
            if (files.isEmpty()) {
                throw new IllegalArgumentException("--model " + model + ": no .pure file is under it");
            }
            for (Path file : files) {
                try {
                    sources.add(new Compiler.ModelSource(file.toString(), Files.readString(file)));
                } catch (CharacterCodingException e) {
                    throw new IllegalArgumentException("the model file " + file + " is no UTF-8 text", e);
                }
            }
        }
        return sources;
    }
}
