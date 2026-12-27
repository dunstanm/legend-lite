// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.Compiler;
import com.legend.TypedQuery;
import com.legend.base.Nullable;
import com.legend.compiler.element.ModelContext;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.protocol.Protocol;
import com.legend.validation.DataQualityQuery;

import java.util.List;

/**
 * A data quality rule asked for, as whoever asked plans and runs it: its query, what its breaks are counted by, and
 * where it runs.
 *
 * @param query   a query as any other, Pure text: a row for each of {@code rules} with the count of its breaks, or the
 *                first breaks of each, every row with the count of them all ({@link DataQualityQuery})
 * @param rules   what the query's rows name as broken, in the order they are written
 * @param runtime what the query is planned on: the runtime it names itself, or the deployment its caller did
 */
public record RuleCheck(String query, List<String> rules, String runtime) {

    /** The column that names the one of {@code rules} a row breaks, or is the count of. */
    public static final String RULE = DataQualityQuery.RULE;

    /** The column of how many rows break it. */
    public static final String COUNT = DataQualityQuery.COUNT;

    /**
     * {@code rule} of {@code model}, up to {@code rows} of what breaks each part of it shown, or the counts alone. A rule
     * runs in one place: its own query says it, or, where that reads tables of the Lakehouse, {@code deployment} does.
     * None, and two, are refused.
     */
    public static RuleCheck of(ModelContext model, String rule, long rows, @Nullable String deployment) {
        if (rows < 0) {
            throw new IllegalArgumentException("a check shows a number of rows, 0 for none: not " + rows);
        }
        Protocol.PDataQuality checks = model.findDataQualityRule(rule).orElseThrow(() -> new ModelException(
                LegendCompileException.Phase.MODEL, CompileKind.MISSING, List.of("data quality rule", rule))).rule();
        TypedQuery reads = Compiler.query(model, switch (checks) {
            case Protocol.PDataQualityRelationValidation v -> v.query();
            case Protocol.PDataQualityRelationComparison c -> c.source();
            case Protocol.PDataQualityValidation v -> v.fetched();
        });
        DataQualityQuery.Asked asked = DataQualityQuery.of(checks, rows, reads.specs());
        String own = reads.runtime(null);
        if (own != null && deployment != null) {
            throw new IllegalArgumentException("the data quality rule '" + rule + "' runs on '" + own + "', as its query"
                    + " says, and '" + deployment + "' was named too: name none");
        }
        if (own == null && deployment == null) {
            throw new IllegalArgumentException("the query of the data quality rule '" + rule + "' names no place to run:"
                    + " name the deployment that holds what it reads");
        }
        if (deployment != null && model.findDeployment(deployment).isEmpty()) {
            throw new IllegalArgumentException("the model has no deployment '" + deployment + "'");
        }
        return new RuleCheck(asked.query(), asked.rules(), own != null ? own : java.util.Objects.requireNonNull(deployment));
    }
}
