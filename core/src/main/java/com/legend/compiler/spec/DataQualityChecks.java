// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.base.Nullable;
import com.legend.compiler.ResolvedNames;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedClass;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Type;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.DataSpaceDefinition;
import com.legend.platform.CoreFn;
import com.legend.protocol.Protocol;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.Variable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What a compile asks of a data quality rule, legend-engine's rules in its order (DataQualityCompilerExtension and
 * DataQualityValidationUtils at the pin; legend-pure has no such element, so every edition holds them), held by the
 * type-checker's compile check ({@link SpecCompiler#checkEveryBody}) and never by the model: a query that does not ask
 * for a rule never meets what is wrong with it. What legend-engine refuses only when it writes the rule's query, and a
 * constraint and a context it lets pass without a word, are errors raised as a query runs ({@link CompileKind#atRun}),
 * each checked on its own ({@link SpecCompiler#program}): lite's edition refuses them here, the others at the rule's
 * first run.
 */
final class DataQualityChecks {

    /** The parameter an assertion about a whole relation takes the relation as. */
    private static final String RELATION = "rel";

    /** The digest a comparison works out, by the name its rows show it under. */
    private static final String DIGEST = "DIGEST";

    private DataQualityChecks() {
    }

    static void check(Protocol.PDataQuality rule, SpecCompiler specs) {
        switch (rule) {
            case Protocol.PDataQualityValidation v -> onAClass(v, specs);
            case Protocol.PDataQualityRelationValidation v -> onARelation(v, specs);
            case Protocol.PDataQualityRelationComparison c -> comparison(c, specs);
        }
    }

    // ---- a rule on a class

    private static void onAClass(Protocol.PDataQualityValidation rule, SpecCompiler specs) {
        ModelContext model = specs.ctx();
        String named = rule.fetched().className();
        TypedClass subject = model.findClass(named).orElseThrow(() -> refused(CompileKind.MISSING, "class", named));
        place(rule, specs);
        if (rule.filter() != null) {
            filter(rule.qualifiedName(), rule.filter(), new Type.ClassType(subject.qualifiedName()), specs);
        }
        Set<String> declared = constraintsOf(subject, model);
        if (rule.validationTree().subTrees().isEmpty()
                && rule.validationTree().constraints().stream().noneMatch(declared::contains)) {
            throw refused(CompileKind.DATA_QUALITY_TREE_EMPTY);
        }
        specs.program(() -> specs.typeWritten(rule.qualifiedName(), rule.fetched(), Map.of()));
        specs.program(() -> {
            for (String name : rule.validationTree().constraints()) {
                if (!declared.contains(name)) {
                    throw refused(CompileKind.DATA_QUALITY_CONSTRAINT_MISSING, name, subject.qualifiedName());
                }
            }
            rule.validationTree().subTrees().forEach(DataQualityChecks::requireNoConstraint);
        });
    }

    private static void filter(String rule, LambdaFunction filter, Type.ClassType object, SpecCompiler specs) {
        List<Variable> takes = filter.parameters();
        // an object of the class, where its parameter does not say so
        ExprType given = typeOf(rule, filter, takes.size() == 1 && takes.get(0).type() == null
                ? Map.of(takes.get(0).name(), ExprType.one(object)) : Map.of(), specs);
        specs.program(() -> {
            if (given != null && (takes.size() != 1 || given.type() != Type.Primitive.BOOLEAN)) {
                throw refused(CompileKind.DATA_QUALITY_FILTER, String.valueOf(takes.size()), given.type().typeName());
            }
        });
    }

    /** Where the rule runs: its mapping and its runtime, or a context of its data space. */
    private static void place(Protocol.PDataQualityValidation rule, SpecCompiler specs) {
        ModelContext model = specs.ctx();
        String second = rule.contextSecond();
        if (rule.onMappingAndRuntime()) {
            if (!model.hasMapping(rule.contextPath())) {
                throw refused(CompileKind.MISSING, "mapping", rule.contextPath());
            }
            if (model.findRuntime(second).isEmpty()) {
                throw refused(CompileKind.MISSING, "runtime", second);
            }
            return;
        }
        DataSpaceDefinition space = model.findDataSpace(rule.contextPath()).orElseThrow(() ->
                refused(CompileKind.MISSING, "data space", rule.contextPath()));
        specs.program(() -> {
            if (space.executionContexts().stream().noneMatch(c -> c.name().equals(second))) {
                throw refused(CompileKind.DATA_QUALITY_CONTEXT_MISSING, second, rule.contextPath());
            }
        });
    }

    /** The names of the constraints {@code subject} holds: its own, and those of the classes above it. */
    private static Set<String> constraintsOf(TypedClass subject, ModelContext model) {
        Set<String> declared = new HashSet<>();
        ArrayDeque<String> above = new ArrayDeque<>(List.of(subject.qualifiedName()));
        Set<String> seen = new HashSet<>();
        while (!above.isEmpty()) {
            String fqn = above.poll();
            TypedClass c = seen.add(fqn) ? model.findClass(fqn).orElse(null) : null;
            if (c != null) {
                c.constraints().forEach(k -> declared.add(k.name()));
                above.addAll(c.superClassFqns());
            }
        }
        return declared;
    }

    private static void requireNoConstraint(Protocol.PDqTreeNode node) {
        if (!node.constraints().isEmpty()) {
            throw refused(CompileKind.DATA_QUALITY_CONSTRAINT_NESTED, String.valueOf(node.property()));
        }
        node.subTrees().forEach(DataQualityChecks::requireNoConstraint);
    }

    // ---- a rule on a relation

    private static void onARelation(Protocol.PDataQualityRelationValidation rule, SpecCompiler specs) {
        Type.RelationType rows = relationOf(rule.qualifiedName(), rule.query(), specs);
        Set<String> names = new HashSet<>();
        for (Protocol.PDqRelationCheck check : rule.validations()) {
            if (!names.add(check.name())) {
                throw refused(CompileKind.DATA_QUALITY_VALIDATION_TWICE, check.name());
            }
            LambdaFunction assertion = oneStatement(check.assertion());
            if (rows == null) {
                continue;   // lite cannot type the query yet, so nothing its rows are asked: the first run says so
            }
            if ("ROW_LEVEL".equals(check.type())) {
                ofARow(rule, assertion, rows, specs);
            } else {
                ofTheWhole(rule, assertion, rows, specs);
            }
        }
        specs.program(() -> {
            if (rule.validations().isEmpty()) {
                throw refused(CompileKind.DATA_QUALITY_NO_VALIDATION);
            }
        });
        tests(rule.testSuites(), "DataQualityRelationValidation");
    }

    private static void ofARow(Protocol.PDataQualityRelationValidation rule, LambdaFunction assertion,
            Type.RelationType rows, SpecCompiler specs) {
        if (assertion.parameters().size() != 1) {
            throw refused(CompileKind.DATA_QUALITY_ROW_PARAMETER, String.valueOf(assertion.parameters().size()));
        }
        ExprType given = typeOf(rule.qualifiedName(), assertion,
                Map.of(assertion.parameters().get(0).name(), ExprType.one(rows)), specs);
        if (given != null && given.type() != Type.Primitive.BOOLEAN) {
            throw refused(CompileKind.DATA_QUALITY_ROW_BOOLEAN, given.type().typeName());
        }
    }

    private static void ofTheWhole(Protocol.PDataQualityRelationValidation rule, LambdaFunction assertion,
            Type.RelationType rows, SpecCompiler specs) {
        if (assertion.parameters().stream().noneMatch(p -> p.name().equals(RELATION))) {
            throw refused(CompileKind.DATA_QUALITY_RELATION_PARAMETER, RELATION);
        }
        for (Variable p : assertion.parameters()) {
            if (!p.name().equals(RELATION) && !rule.query().parameters().contains(p)) {
                throw refused(CompileKind.DATA_QUALITY_PARAMETER_UNKNOWN, p.name());
            }
        }
        typeOf(rule.qualifiedName(), assertion, Map.of(RELATION, ExprType.one(Type.relation(rows))), specs);
        CoreFn last = assertion.body().get(0) instanceof AppliedFunction call ? ResolvedNames.form(call).orElse(null)
                : null;
        if (last != CoreFn.ASSERT_RELATION_EMPTY && last != CoreFn.ASSERT_RELATION_NOT_EMPTY) {
            throw refused(CompileKind.DATA_QUALITY_ASSERTION_END);
        }
    }

    // ---- a comparison of two relations

    private static void comparison(Protocol.PDataQualityRelationComparison rule, SpecCompiler specs) {
        Type.RelationType source = relationOf(rule.qualifiedName(), rule.source(), specs);
        Type.RelationType target = relationOf(rule.qualifiedName(), rule.target(), specs);
        once("keys", rule.keys());
        once("columnsToCompare", rule.columnsToCompare());
        if (source != null && target != null) {
            onBothSides("keys", rule.keys(), source, target);
            onBothSides("columnsToCompare", rule.columnsToCompare(), source, target);
            ownDigest(rule.strategy().sourceHashColumn()).ifPresent(c -> hasDigest("source", c, source));
            ownDigest(rule.strategy().targetHashColumn()).ifPresent(c -> hasDigest("target", c, target));
            specs.program(() -> typesMeet(rule, source, target, specs.ctx()));
        }
        tests(rule.testSuites(), "DataQualityRelationComparison");
    }

    private static void once(String field, List<String> columns) {
        Set<String> seen = new HashSet<>();
        List<String> twice = columns.stream().filter(c -> !seen.add(c.toLowerCase(Locale.ROOT))).toList();
        if (!twice.isEmpty()) {
            throw refused(CompileKind.DATA_QUALITY_COLUMNS_TWICE, field, String.join(", ", twice));
        }
    }

    private static void onBothSides(String field, List<String> columns, Type.RelationType source,
            Type.RelationType target) {
        for (Map.Entry<String, Type.RelationType> side : List.of(Map.entry("source", source),
                Map.entry("target", target))) {
            List<String> missing = columns.stream().filter(c -> !has(side.getValue(), c)).toList();
            if (!missing.isEmpty()) {
                throw refused(CompileKind.DATA_QUALITY_COLUMNS_MISSING, field, String.join(", ", missing), side.getKey());
            }
        }
    }

    /** The column that holds a side's digest already, where the rule names one. */
    private static Optional<String> ownDigest(@Nullable String column) {
        return Optional.ofNullable(column).filter(c -> !c.strip().isEmpty());
    }

    private static void hasDigest(String side, String column, Type.RelationType relation) {
        if (!has(relation, column)) {
            throw refused(CompileKind.DATA_QUALITY_DIGEST_MISSING, side, column);
        }
    }

    /** Every two columns the comparison holds against each other are of types two values can be equal of: its keys, and
     *  what it compares -- its columns, every one the two sides share where it names none, or a digest of the rule's
     *  own on either side, which is a text where the other side's is worked out. */
    private static void typesMeet(Protocol.PDataQualityRelationComparison rule, Type.RelationType source,
            Type.RelationType target, ModelContext model) {
        rule.keys().forEach(k -> typesMeet(k, typeOf(k, source), k, typeOf(k, target), model));
        Optional<String> ofSource = ownDigest(rule.strategy().sourceHashColumn());
        Optional<String> ofTarget = ownDigest(rule.strategy().targetHashColumn());
        if (ofSource.isPresent() || ofTarget.isPresent()) {
            typesMeet(ofSource.orElse(DIGEST), ofSource.map(c -> typeOf(c, source)).orElse(Type.Primitive.STRING),
                    ofTarget.orElse(DIGEST), ofTarget.map(c -> typeOf(c, target)).orElse(Type.Primitive.STRING), model);
            return;
        }
        List<String> compared = !rule.columnsToCompare().isEmpty() ? rule.columnsToCompare()
                : source.columns().stream().map(Type.Column::name).filter(c -> has(target, c)).toList();
        compared.forEach(c -> typesMeet(c, typeOf(c, source), c, typeOf(c, target), model));
    }

    private static void typesMeet(String ofSource, Type source, String ofTarget, Type target, ModelContext model) {
        if (EqualityClasses.neverEqual(source, target, model).isPresent()) {
            throw refused(CompileKind.DATA_QUALITY_TYPES_APART, ofSource, source.typeName(), ofTarget,
                    target.typeName());
        }
    }

    private static Type typeOf(String column, Type.RelationType relation) {
        return relation.columns().stream().filter(c -> c.name().equals(column)).findFirst().orElseThrow().type();
    }

    private static boolean has(Type.RelationType relation, String column) {
        return relation.columns().stream().anyMatch(c -> c.name().equals(column));
    }

    // ---- their tests, and what the kinds share

    private static void tests(@Nullable List<Protocol.PDqTestSuite> suites, String kind) {
        if (suites == null) {
            return;
        }
        idsOnce(CompileKind.TEST_SUITE_IDS_TWICE, suites.stream().map(Protocol.PDqTestSuite::id).toList());
        for (Protocol.PDqTestSuite suite : suites) {
            if (suite.tests().isEmpty()) {
                throw refused(CompileKind.DATA_QUALITY_TEST_SUITE_EMPTY, kind);
            }
            idsOnce(CompileKind.TEST_IDS_TWICE, suite.tests().stream().map(Protocol.PDqTest::id).toList());
            for (Protocol.PDqTest test : suite.tests()) {
                if (test.assertions().isEmpty()) {
                    throw refused(CompileKind.DATA_QUALITY_TEST_NO_ASSERT, kind);
                }
                if (test.assertions().size() > 1) {
                    throw refused(CompileKind.DATA_QUALITY_TEST_ONE_ASSERT, kind);
                }
            }
        }
    }

    private static void idsOnce(CompileKind twice, List<String> ids) {
        Set<String> seen = new HashSet<>();
        List<String> repeated = ids.stream().filter(id -> !seen.add(id)).distinct().toList();
        if (!repeated.isEmpty()) {
            throw refused(twice, String.join(",", repeated));
        }
    }

    /** The rows of the relation {@code query} gives; null where lite cannot type it yet, which the first run of the
     *  rule says. */
    private static Type.@Nullable RelationType relationOf(String rule, LambdaFunction query, SpecCompiler specs) {
        ExprType given = typeOf(rule, oneStatement(query), Map.of(), specs);
        if (given == null) {
            return null;
        }
        Type.RelationType rows = Type.relationSchema(given.type());
        if (rows == null) {
            throw refused(CompileKind.DATA_QUALITY_NO_RELATION, given.type().typeName());
        }
        return rows;
    }

    /** What {@code lambda} gives, its parameters in {@code given} of those types; null as for {@link #relationOf}. */
    private static @Nullable ExprType typeOf(String rule, LambdaFunction lambda, Map<String, ExprType> given,
            SpecCompiler specs) {
        List<ExprType> answer = new ArrayList<>();
        specs.program(() -> answer.add(specs.typeWritten(rule, lambda, given).getLast().info()));
        return answer.isEmpty() ? null : answer.get(0);
    }

    private static LambdaFunction oneStatement(LambdaFunction code) {
        if (code.body().size() > 1) {
            throw refused(CompileKind.DATA_QUALITY_ONE_STATEMENT);
        }
        return code;
    }

    private static ModelException refused(CompileKind kind, String... operands) {
        return new ModelException(LegendCompileException.Phase.MODEL, kind, List.of(operands));
    }
}
