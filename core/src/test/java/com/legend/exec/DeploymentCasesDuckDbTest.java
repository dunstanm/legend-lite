// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.Compiler;
import com.legend.base.RunControl;
import com.legend.caller.Caller;
import com.legend.caller.SignIn;
import com.legend.executionplan.DataStores;
import com.legend.executionplan.ExecutionPlan;
import com.legend.model.ConnectionDefinition.DatabaseType;
import com.legend.planner.DeploymentCommand;
import com.legend.result.Output;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link DeploymentCases} on a DuckDB file. */
class DeploymentCasesDuckDbTest extends DeploymentCases {

    private int databases;

    @AfterEach
    void letGo() {
        Sessions.releaseKeptFiles();
    }

    @Override
    DatabaseType type() {
        return DatabaseType.DuckDB;
    }

    @Override
    String database() {
        return "type: DuckDB; specification: DuckDB { path: '" + dir.resolve("history" + ++databases + ".duckdb").toString()
                .replace('\\', '/') + "'; }; auth: Test;";
    }

    /** The plan that lands what is at {@code url}, a view of it, in a database of its own. */
    private ExecutionPlan landing(String url) {
        return DeploymentCommand.plan(Compiler.compileModel("""
                ###Lakehouse
                Ingest t::I
                [ V( |meta::legend::lite::sourceUrl('%s')->extend(~[ID: r|cast(get($r.data, 'ID'),
                    @meta::pure::metamodel::type::Integer)])->select(~[ID]) ) pk=[ ID ] writeMode=BatchMilestoned; ]
                Deployment t::Deployed { deploys: [ t::I ]; history: t::History keep [ appended: all, milestoned: versions ]; }

                ###Relational
                Database t::DB ( )

                ###Connection
                RelationalDatabaseConnection t::History { store: t::DB; %s }
                """.formatted(url, database())), "t::Deployed", new DeploymentCommand.Refresh("t::I", Set.of(), null,
                        DeploymentCommand.AtItsBarrier.REFUSED));
    }

    private static void run(ExecutionPlan plan, SignIn as) throws IOException {
        ProductRun.run(plan, DataStores.none(), as, new Output.Csv(new StringWriter()), UUID.randomUUID(), new RunControl());
    }

    private static final SignIn SOMEBODY = new SignIn.Asking(Caller.unproven("alice@LITE.TEST", "it was not handed on"));

    /** Whoever asks a server for a command learns nothing of the files of its machine: a view that reads one is refused before
     *  the file is looked for, in the same words whether it is there or not. */
    @Test
    void noFileOfTheServersMachineIsLookedForWhereSomebodyAsks() throws Exception {
        for (Path file : List.of(Files.writeString(dir.resolve("there.json"), "[{\"ID\":1}]"), dir.resolve("not-there.json"))) {
            assertEquals("the source '" + file.toUri() + "' is not a file this run admits (a command run as the person asking"
                    + " reads no file of the server's machine)", assertThrows(RuntimeException.class, () -> run(landing(
                            file.toUri().toString()), SOMEBODY)).getMessage());
        }
    }

    /** A file that a server keeps open for others outlasts a command somebody asks of it; a program that runs one lets go of
     *  every file it kept. */
    @Test
    void whatIsKeptOpenForOthersStaysOpenWhereSomebodyAsks() throws Exception {
        Path others = dir.resolve("others.duckdb");
        Sessions.open(new Sessions.Opening.Url(others.toString()), DuckDbConnector.INSTANCE, null, true, List.of()).close();
        assertEquals(1, ConnectionPool.inUse().open(Sessions.KEPT_FILES, others.toString()));
        ExecutionPlan landing = landing("data:application/json,[{\"ID\":1}]");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> run(landing, SOMEBODY)).getMessage().contains(
                "does not open as them"));
        assertEquals(1, ConnectionPool.inUse().open(Sessions.KEPT_FILES, others.toString()));
        run(landing, new SignIn.Environment(Map.of()));
        assertEquals(0, ConnectionPool.inUse().open(Sessions.KEPT_FILES, others.toString()));
    }
}
