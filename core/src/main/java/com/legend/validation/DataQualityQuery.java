// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.validation;

import com.legend.base.Nullable;
import com.legend.compiler.ResolvedNames;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.SpecCompiler;
import com.legend.error.LakehouseFeature;
import com.legend.error.NotImplementedException;
import com.legend.platform.CoreFn;
import com.legend.protocol.Protocol;
import com.legend.protocol.PureComposer;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.ColSpec;
import com.legend.protocol.spec.ColSpecArray;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A data quality rule as the query that answers it: Pure text, as a person would write it, for whoever asked to plan and
 * run as any query. What a rule means is what legend-engine's generator makes of it (dataquality.pure at the pin):
 * {@link #RULE}, the rule's name, and {@link #ID}, a digest of what the row shows and that name, beside each row that
 * breaks it. The rows are counted before they are cut, and digested after.
 */
public final class DataQualityQuery {

    /** The rule a row breaks. */
    public static final String RULE = "DQ_RULE_NAME";

    /** The same for the same row and rule, whenever they are asked; another for any other. */
    public static final String ID = "DQ_LOGICAL_DEFECT_ID";

    /** How many rows break the rule, those not shown among them. */
    public static final String COUNT = "DEFECT_COUNT";

    private static final String SIZE = ": x|1 : y|$y->size()";

    private DataQualityQuery() {
    }

    /** A rule's query, and what its rows name as broken, in the order they are written. */
    public record Asked(String query, List<String> rules) {
    }

    /** What finds one rule's breaks: the rule's name, and the rows with their columns. */
    private record Breaks(String rule, String rows, List<Type.Column> columns) {
    }

    /**
     * {@code rule}'s query: a row for each of its validations with the count of its breaks, or, where {@code rows} is
     * more than none, up to that many of each validation's breaks, each with the count of them all; then a validation
     * that nothing breaks has no row. Refused as a compile refuses it, and for what a compile lets pass.
     */
    public static Asked of(Protocol.PDataQuality rule, long rows, SpecCompiler specs) {
        specs.checkToRun(rule);
        return switch (rule) {
            case Protocol.PDataQualityRelationValidation v -> new Asked(onARelation(v, rows, specs), v.validations().stream()
                    .map(Protocol.PDqRelationCheck::name).toList());
            case Protocol.PDataQualityValidation v -> throw new NotImplementedException(LakehouseFeature.DATA_QUALITY,
                    "the data quality rule '" + v.qualifiedName() + "' is on a class, and lite runs only a rule on a"
                    + " relation yet");
            case Protocol.PDataQualityRelationComparison c -> throw new NotImplementedException(
                    LakehouseFeature.DATA_QUALITY, "the data quality rule '" + c.qualifiedName() + "' compares two"
                    + " relations, and lite runs only a rule on a relation yet");
        };
    }

    private static String onARelation(Protocol.PDataQualityRelationValidation rule, long rows, SpecCompiler specs) {
        if (!rule.query().parameters().isEmpty()) {
            throw new NotImplementedException(LakehouseFeature.DATA_QUALITY, "the query of the data quality rule '"
                    + rule.qualifiedName() + "' takes parameters, and lite runs none of those yet");
        }
        ExprType checked = specs.typeQueryBody(rule.query()).getLast().info();
        List<Breaks> each = rule.validations().stream().map(v -> breaks(v, checked, specs)).toList();
        Map<String, Type.Column> shown = new TreeMap<>();
        if (rows > 0) {
            each.forEach(b -> b.columns().forEach(c -> show(c, shown, rule.qualifiedName())));
        }
        String found = each.stream().map(b -> rows == 0 ? counted(b) : shown(b, rows, each.size() == 1 ? null : shown))
                .reduce((before, next) -> before + "->concatenate(" + next + ")").orElseThrow();
        // the name an assertion about the whole gives what it checks
        return "{|let " + Protocol.PDqRelationCheck.RELATION + " = " + code(rule.query().body().get(0)) + "; " + found + ";}";
    }

    /** {@code c} beside what {@code rule}'s rows show already. */
    private static void show(Type.Column c, Map<String, Type.Column> shown, String rule) {
        if (Set.of(RULE, ID, COUNT).contains(c.name())) {
            throw new NotImplementedException(LakehouseFeature.DATA_QUALITY, "the data quality rule '" + rule
                    + "' shows a column '" + c.name() + "', and its answer has one of that name of its own: rename the"
                    + " column in the rule");
        }
        Type before = shown.computeIfAbsent(c.name(), name -> c).type();
        if (!before.equals(c.type()) && !(isNumber(before) && isNumber(c.type()))) {
            throw new NotImplementedException(LakehouseFeature.DATA_QUALITY, "two validations of the data quality rule '"
                    + rule + "' show a column '" + c.name() + "', one of " + before.typeName() + " and one of "
                    + c.type().typeName() + ", and one answer holds the rows of both: rename the column in the rule");
        }
    }

    private static boolean isNumber(Type type) {
        return type instanceof Type.PrecisionDecimal || type instanceof Type.Primitive p && p.isNumeric();
    }

    private static Breaks breaks(Protocol.PDqRelationCheck check, ExprType checked, SpecCompiler specs) {
        LambdaFunction assertion = check.assertion();
        ValueSpecification asserted = assertion.body().get(0);
        if ("ROW_LEVEL".equals(check.type())) {
            String row = assertion.parameters().get(0).name();
            // broken where it is false, and where it cannot be told for a value that is missing
            return new Breaks(check.name(), "$" + Protocol.PDqRelationCheck.RELATION + "->filter(" + row + "|if("
                    + condition(asserted, Map.of(row, ExprType.one(rowOf(checked))), specs) + ", |false, |true))",
                    columnsOf(checked));
        }
        AppliedFunction end = (AppliedFunction) asserted;
        ValueSpecification found = end.parameters().get(0);
        if (ResolvedNames.form(end).orElseThrow() == CoreFn.ASSERT_RELATION_NOT_EMPTY) {
            // one row where there is none
            return new Breaks(check.name(), code(found) + "->aggregate(~COUNT" + SIZE + ")->filter(row|$row.COUNT == 0)",
                    List.of(new Type.Column("COUNT", Type.Primitive.INTEGER, Multiplicity.Bounded.ONE)));
        }
        List<Type.Column> held = columnsOf(specs.typeExpression(found, Map.of(Protocol.PDqRelationCheck.RELATION, checked))
                .info());
        ColSpecArray named = (ColSpecArray) end.parameters().get(1);
        return new Breaks(check.name(), code(found) + "->select(" + code(named) + ")", named.colSpecs().stream()
                .map(ColSpec::name).map(n -> held.stream().filter(c -> c.name().equals(n)).findFirst().orElseThrow()).toList());
    }

    private static Type.RelationType rowOf(ExprType relation) {
        return Objects.requireNonNull(Type.relationSchema(relation.type()), "a rule's rows are a relation");
    }

    private static List<Type.Column> columnsOf(ExprType relation) {
        return rowOf(relation).columns();
    }

    private static String counted(Breaks b) {
        return b.rows() + "->aggregate(~" + COUNT + SIZE + ")->extend(~" + RULE + ": row|" + text(b.rule()) + ")->select("
                + columns(Stream.of(RULE, COUNT)) + ")";
    }

    /** The first {@code rows} of what breaks a rule, counted, named and digested; its columns are its own, or, where it
     *  is one of several, all {@code shown}, in their order, those it has not empty. */
    private static String shown(Breaks b, long rows, @Nullable Map<String, Type.Column> shown) {
        String out = RowDigest.with(b.rows() + "->extend(~" + COUNT + SIZE + ")->limit(" + rows + ")->extend(~" + RULE
                + ": row|" + text(b.rule()) + ")", b.columns(), Map.of(RULE, b.rule()), ID);
        List<String> names = new ArrayList<>(b.columns().stream().map(Type.Column::name).toList());
        if (shown == null) {
            return out + "->select(" + columns(Stream.concat(names.stream(), Stream.of(RULE, ID, COUNT))) + ")";
        }
        List<Type.Column> missing = shown.values().stream().filter(c -> !names.contains(c.name())).toList();
        return out + (missing.isEmpty() ? "" : "->extend(~[" + missing.stream().map(c -> name(c.name()) + ": row|" + none(
                c.type())).collect(Collectors.joining(", ")) + "])") + "->select(" + columns(Stream.concat(shown.keySet()
                        .stream(), Stream.of(RULE, ID, COUNT)).sorted()) + ")";
    }

    // ---- the Pure a query is written in

    /** A person's code, as text. */
    private static String code(ValueSpecification written) {
        return PureComposer.valueSpecification(written, PureComposer.Style.STANDARD);
    }

    /** A person's Boolean as a condition: one there may be no value of is no condition by itself, and is asked whether it
     *  is true. */
    private static String condition(ValueSpecification written, Map<String, ExprType> read, SpecCompiler specs) {
        boolean always = Multiplicity.Bounded.ONE.equals(specs.typeExpression(written, read).info().multiplicity());
        return always ? code(written) : "(" + code(written) + ") == true";
    }

    static String text(String value) {
        return PureComposer.convertString(value, true);
    }

    static String name(String column) {
        return PureComposer.convertIdentifier(column);
    }

    private static String columns(Stream<String> names) {
        return names.map(DataQualityQuery::name).collect(Collectors.joining(", ", "~[", "]"));
    }

    /** No value of {@code type}. */
    static String none(Type type) {
        return "[]->cast(@" + switch (type) {
            case Type.Primitive p -> p.qualifiedName();
            case Type.PrecisionDecimal d -> Type.Primitive.PRECISE_PRIMITIVES + "Numeric(" + d.precision() + "," + d.scale()
                    + ")";
            default -> type.typeName();
        } + ")";
    }
}
