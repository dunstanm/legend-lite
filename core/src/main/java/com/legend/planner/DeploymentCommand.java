// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.compiler.element.ModelContext;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.ExecutionPlan;
import com.legend.model.ConnectionDefinition;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A COMMAND ON A DEPLOYMENT: what a person asks a deployment to do beside answering queries
 * (docs/designs/2026-12-22-lakehouse-end-to-end.md: "loading is a command"). Each is data, and {@link #plan} is the one
 * place a command becomes a plan, so every command runs through one door ({@code Execution#command}).
 */
public sealed interface DeploymentCommand {

    /** A dataset's file of a delivery. */
    sealed interface DatasetFile {

        /** One the run is handed, named by the SHA-256 of its bytes. */
        record Handed(DataRef ref) implements DatasetFile {
        }

        /** One the deployment's database reads by itself, where it is. {@code digest}: the SHA-256 its caller says it has,
         *  or null where its caller has not read it. */
        record Located(LoadPlanner.PlainLocation at, @Nullable String digest) implements DatasetFile {
            public Located {
                Objects.requireNonNull(at, "at");
                if (digest != null) {
                    DataRef.requireDigest(digest);
                }
            }

            /** The file at {@code address}, refused where the address carries a token. */
            public static Located of(String address, @Nullable String digest) {
                return new Located(new LoadPlanner.PlainLocation(address), digest);
            }
        }
    }

    /** A delivery's {@code files} landed as {@code ingest}'s next batch, as {@link HistoryPlanner#load} reads them. */
    record Load(String ingest, Map<String, DatasetFile> files, Set<String> mayBeEmpty, @Nullable String request)
            implements DeploymentCommand {
    }

    /** The deployment's access points deployed as views and functions ({@link AccessPointPlanner#deploy}). */
    record Deploy() implements DeploymentCommand {
    }

    /** {@code ingest}'s materialized views landed as its next batch, as {@link HistoryPlanner#refresh} computes them. */
    record Refresh(String ingest, Set<String> mayBeEmpty) implements DeploymentCommand {
    }

    /** The plan that does {@code command} on {@code deployment}, refused by name where its history target cannot yet undo a
     *  load that breaks. */
    static ExecutionPlan plan(ModelContext ctx, String deployment, DeploymentCommand command) {
        ConnectionDefinition history = DeploymentPlanner.history(ctx, deployment);
        String notWhole = HistoryPlanner.landingOn(history.databaseType()).notWhole();
        if (notWhole != null) {
            throw new IllegalArgumentException("the deployment " + deployment + "'s history target " + history.qualifiedName()
                    + " is a " + history.databaseType() + " connection, on which lite keeps no history yet: " + notWhole);
        }
        return switch (command) {
            case Load l -> HistoryPlanner.load(ctx, deployment, l.ingest(), l.files(), l.mayBeEmpty(), l.request());
            case Deploy d -> AccessPointPlanner.deploy(ctx, deployment);
            case Refresh r -> HistoryPlanner.refresh(ctx, deployment, r.ingest(), r.mayBeEmpty());
        };
    }
}
