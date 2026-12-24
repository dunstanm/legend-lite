// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.compiler.spec.Calls;
import com.legend.model.SetNode;
import com.legend.protocol.TypeExpression;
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
import java.util.List;

/**
 * Set nodes ({@link SetNode}) written as Pure, where a generated function is handed over as code: the one place the
 * relational mapping language's translation becomes Pure.
 */
final class PureWriter {

    private PureWriter() {
    }

    /** {@code node} written as Pure. */
    static ValueSpecification pure(SetNode node) {
        return switch (node) {
            case SetNode.Pure written -> written.written();
            case SetNode.Call call -> call.infix()
                    ? Calls.infixRunAmong(call.function(), call.referents(),
                            pure(((SetNode.Many) call.parameters().get(0)).values()))
                    : Calls.among(call.function(), call.referents(), pure(call.parameters()));
            case SetNode.Read read -> new AppliedProperty(pure(read.receiver()), read.property());
            case SetNode.Row row -> variable(row);
            case SetNode.Lambda lambda -> lambda(lambda);
            case SetNode.Text text -> new CString(text.value());
            case SetNode.Whole whole -> new CInteger(whole.value());
            case SetNode.Truth truth -> new CBoolean(truth.value());
            case SetNode.Real real -> new CFloat(real.value());
            case SetNode.EnumOf value -> new EnumValue(value.fullPath(), value.value());
            case SetNode.Many many -> new PureCollection(pure(many.values()));
            case SetNode.Element element -> new PackageableElementPtr(element.fullPath());
            case SetNode.TypeOf type -> new TypeAnnotation.Named(new TypeExpression.NameRef(type.name()));
            case SetNode.Col col -> col(col);
            case SetNode.Cols cols -> {
                List<ColSpec> written = new ArrayList<>(cols.colSpecs().size());
                for (SetNode.Col col : cols.colSpecs()) {
                    written.add(col(col));
                }
                yield new ColSpecArray(written);
            }
            case SetNode.Made made -> {
                List<NewInstance.KeyBinding> bindings = new ArrayList<>(made.properties().size());
                for (SetNode.Bound bound : made.properties()) {
                    bindings.add(new NewInstance.KeyBinding(bound.name(), key(bound)));
                }
                yield new NewInstance(made.className(), List.of(), bindings);
            }
        };
    }

    /** Each of {@code nodes} written as Pure. */
    static List<ValueSpecification> pure(List<? extends SetNode> nodes) {
        List<ValueSpecification> written = new ArrayList<>(nodes.size());
        for (SetNode node : nodes) {
            written.add(pure(node));
        }
        return written;
    }

    /** A binding's value written as Pure, with what the binding says of it. */
    static KeyExpression key(SetNode.Bound bound) {
        return new KeyExpression(pure(bound.value()), false, bound.isLocal());
    }

    /** {@code row} written as Pure. */
    static Variable variable(SetNode.Row row) {
        return new Variable(row.name());
    }

    private static LambdaFunction lambda(SetNode.Lambda lambda) {
        List<Variable> parameters = new ArrayList<>(lambda.parameters().size());
        for (SetNode.Row parameter : lambda.parameters()) {
            parameters.add(variable(parameter));
        }
        return new LambdaFunction(parameters, pure(lambda.body()));
    }

    private static ColSpec col(SetNode.Col col) {
        return new ColSpec(col.name(), col.function1() == null ? null : lambda(col.function1()),
                col.function2() == null ? null : lambda(col.function2()), col.alias());
    }
}
