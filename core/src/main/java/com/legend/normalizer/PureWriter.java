// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.base.Nullable;
import com.legend.compiler.spec.Calls;
import com.legend.model.SetBody;
import com.legend.model.SetNode;
import com.legend.protocol.TypeExpression;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.AppliedProperty;
import com.legend.protocol.spec.CBoolean;
import com.legend.protocol.spec.CFloat;
import com.legend.protocol.spec.CInteger;
import com.legend.protocol.spec.CString;
import com.legend.protocol.spec.ColSpec;
import com.legend.protocol.spec.ColSpecArray;
import com.legend.protocol.spec.EnumValue;
import com.legend.protocol.spec.KeyExpression;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.NewInstance;
import com.legend.protocol.spec.PackageableElementPtr;
import com.legend.protocol.spec.PureCollection;
import com.legend.protocol.spec.TypeAnnotation;
import com.legend.protocol.spec.ValueSpecification;
import com.legend.protocol.spec.Variable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Set nodes ({@link SetNode}) written as Pure, where a generated function is handed over as code: the one place the
 * relational mapping language's translation becomes Pure.
 */
final class PureWriter {

    private PureWriter() {
    }

    /** {@code node} written as Pure. */
    static ValueSpecification pure(SetNode node) {
        return pure(node, null);
    }

    /** Each of {@code nodes} written as Pure. */
    static List<ValueSpecification> pure(List<? extends SetNode> nodes) {
        return pure(nodes, null);
    }

    /** A function's body held as {@code node}, and read as {@code node} written as Pure. */
    static com.legend.model.NodeBody body(SetNode node) {
        return new com.legend.model.NodeBody(node, () -> {
            Map<ValueSpecification, SetNode> origins = new IdentityHashMap<>();
            return new com.legend.model.NodeBody.Written(pure(node, origins), origins);
        });
    }

    /** A binding's value written as Pure, with what the binding says of it. */
    static KeyExpression key(SetNode.Bound bound) {
        return new KeyExpression(pure(bound.value()), false, bound.isLocal());
    }

    /** {@code row} written as Pure. */
    static Variable variable(SetNode.Row row) {
        return new Variable(row.name());
    }

    /** A set's record written as Pure: {@code rows->map(row | ^Class(lines))} and its parts, each Pure node of the
     *  rows and the values traced to the node it was written from. */
    static SetBody.Written written(String classFqn, SetNode rows, SetNode.Row row, List<SetBody.Line> lines) {
        Map<ValueSpecification, SetNode> origins = new IdentityHashMap<>();
        ValueSpecification writtenRows = pure(rows, origins);
        Variable writtenRow = variable(row);
        List<KeyExpression> values = new ArrayList<>(lines.size());
        List<NewInstance.KeyBinding> bindings = new ArrayList<>(lines.size());
        for (SetBody.Line line : lines) {
            KeyExpression value = new KeyExpression(pure(line.value(), origins), false, line.local());
            values.add(value);
            bindings.add(new NewInstance.KeyBinding(line.property(), value));
        }
        ValueSpecification function = Calls.platform("map", List.of(writtenRows,
                new LambdaFunction(List.of(writtenRow), List.of(Calls.carrier(AppliedFunction.NEW,
                        List.of(new PackageableElementPtr(classFqn),
                                new NewInstance(classFqn, List.of(), bindings)))))));
        return new SetBody.Written(writtenRows, writtenRow, List.copyOf(values), function, origins);
    }

    private static ValueSpecification pure(SetNode node, @Nullable Map<ValueSpecification, SetNode> origins) {
        ValueSpecification written = switch (node) {
            case SetNode.Pure user -> user.written();
            case SetNode.Call call -> call.infix()
                    ? Calls.infixRunAmong(call.function(), call.referents(),
                            pure(((SetNode.Many) call.parameters().get(0)).values(), origins))
                    : Calls.among(call.function(), call.referents(), pure(call.parameters(), origins));
            case SetNode.Read read -> new AppliedProperty(pure(read.receiver(), origins), read.property());
            case SetNode.Trusted trusted -> Calls.exact(com.legend.builtin.Pure.Lite.TRUST_ONE,
                    List.of(pure(trusted.value(), origins)));
            case SetNode.Row row -> variable(row);
            case SetNode.Lambda lambda -> lambda(lambda, origins);
            case SetNode.Text text -> new CString(text.value());
            case SetNode.Whole whole -> new CInteger(whole.value());
            case SetNode.Truth truth -> new CBoolean(truth.value());
            case SetNode.Real real -> new CFloat(real.value());
            case SetNode.EnumOf value -> new EnumValue(value.fullPath(), value.value());
            case SetNode.Many many -> new PureCollection(pure(many.values(), origins));
            case SetNode.Element element -> new PackageableElementPtr(element.fullPath());
            case SetNode.TypeOf type -> new TypeAnnotation.Named(new TypeExpression.NameRef(type.name()));
            case SetNode.Col col -> col(col, origins);
            case SetNode.Cols cols -> {
                List<ColSpec> columns = new ArrayList<>(cols.colSpecs().size());
                for (SetNode.Col col : cols.colSpecs()) {
                    columns.add(col(col, origins));
                }
                yield new ColSpecArray(columns);
            }
            case SetNode.Made made -> {
                List<NewInstance.KeyBinding> bindings = new ArrayList<>(made.properties().size());
                for (SetNode.Bound bound : made.properties()) {
                    bindings.add(new NewInstance.KeyBinding(bound.name(),
                            new KeyExpression(pure(bound.value(), origins), false, bound.isLocal())));
                }
                yield new NewInstance(made.className(), List.of(), bindings);
            }
        };
        if (origins != null && !(node instanceof SetNode.Pure)) {
            origins.put(written, node);
        }
        return written;
    }

    private static List<ValueSpecification> pure(List<? extends SetNode> nodes,
            @Nullable Map<ValueSpecification, SetNode> origins) {
        List<ValueSpecification> written = new ArrayList<>(nodes.size());
        for (SetNode node : nodes) {
            written.add(pure(node, origins));
        }
        return written;
    }

    private static LambdaFunction lambda(SetNode.Lambda lambda, @Nullable Map<ValueSpecification, SetNode> origins) {
        List<Variable> parameters = new ArrayList<>(lambda.parameters().size());
        for (SetNode.Row parameter : lambda.parameters()) {
            parameters.add(variable(parameter));
        }
        return new LambdaFunction(parameters, pure(lambda.body(), origins));
    }

    private static ColSpec col(SetNode.Col col, @Nullable Map<ValueSpecification, SetNode> origins) {
        return new ColSpec(col.name(), col.function1() == null ? null : lambda(col.function1(), origins),
                col.function2() == null ? null : lambda(col.function2(), origins), col.alias());
    }
}
