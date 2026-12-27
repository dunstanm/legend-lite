// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.normalizer;

import com.legend.compiler.spec.Calls;
import com.legend.model.FunctionBody;
import com.legend.model.FunctionDefinition;
import com.legend.model.NodeBody;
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
import java.util.List;

/**
 * Set nodes ({@link SetNode}) written as Pure, for a test that reads a function the normalizer built as the code it
 * stands for. The product holds such a function as its nodes and writes no Pure of it.
 */
public final class PureWriter {

    private PureWriter() {
    }

    /** {@code fn}'s statements: those of a function the normalizer built of nodes, its nodes written as Pure. */
    public static List<ValueSpecification> body(FunctionDefinition fn) {
        return body(fn.body());
    }

    /** {@code fn} with its statements written as Pure: what two functions built alike are equal as. */
    public static FunctionDefinition written(FunctionDefinition fn) {
        return new FunctionDefinition(fn.qualifiedName(), fn.typeParameters(), fn.multiplicityParameters(),
                fn.parameters(), fn.returnType(), fn.returnMultiplicity(), FunctionBody.of(body(fn)), fn.stereotypes(),
                fn.taggedValues(), fn.synthesizedFrom(), fn.preConstraints(), fn.postConstraints(), fn.testSuites());
    }

    /** {@code body} as statements: a body the normalizer built of nodes, its nodes written as Pure. */
    public static List<ValueSpecification> body(FunctionBody body) {
        return switch (body) {
            case FunctionBody.Statements written -> written.statements();
            case SetBody set -> List.of(function(set));
            case NodeBody nodes -> List.of(pure(nodes.expression()));
        };
    }

    /** {@code node} written as Pure. */
    public static ValueSpecification pure(SetNode node) {
        return switch (node) {
            case SetNode.Pure user -> user.views().isEmpty() ? user.written() : viewed(user.written(), user.views());
            case SetNode.Call call -> call.infix()
                    ? Calls.infixRunAmong(call.function(), call.referents(),
                            pure(((SetNode.Many) call.parameters().get(0)).values()))
                    : Calls.among(call.function(), call.referents(), pure(call.parameters()));
            case SetNode.Read read -> new AppliedProperty(pure(read.receiver()), read.property());
            case SetNode.Trusted trusted -> Calls.exact(com.legend.builtin.Pure.Lite.TRUST_ONE,
                    List.of(pure(trusted.value())));
            case SetNode.Unsupported line -> new CString("not supported: " + line.gap().getMessage());
            case SetNode.Row row -> new Variable(row.name());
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
                List<ColSpec> columns = new ArrayList<>(cols.colSpecs().size());
                for (SetNode.Col col : cols.colSpecs()) {
                    columns.add(col(col));
                }
                yield new ColSpecArray(columns);
            }
            case SetNode.Made made -> {
                List<NewInstance.KeyBinding> bindings = new ArrayList<>(made.properties().size());
                for (SetNode.Bound bound : made.properties()) {
                    bindings.add(new NewInstance.KeyBinding(bound.name(),
                            new KeyExpression(pure(bound.value()), false, bound.isLocal())));
                }
                yield new NewInstance(made.className(), List.of(), bindings);
            }
            case SetNode.Handed handed -> new com.legend.protocol.spec.NewInstanceCast(handed.className(), List.of(),
                    pure(handed.value()));
        };
    }

    /** {@code written} with each variable that stands for a set's row written as the row, and each property of it
     *  as what the set reads for it: the code a viewed expression stands for. */
    private static ValueSpecification viewed(ValueSpecification written, java.util.Map<String, SetNode.View> views) {
        if (written instanceof Variable v && views.get(v.name()) != null) {
            return pure(views.get(v.name()).row());
        }
        if (written instanceof AppliedProperty ap) {
            SetNode.View view = SetNode.View.of(ap.receiver(), views::get);
            SetNode read = view == null ? null : view.reads().get(ap.property());
            if (read != null) {
                return pure(read);
            }
        }
        if (written instanceof LambdaFunction lf
                && lf.parameters().stream().anyMatch(parameter -> views.containsKey(parameter.name()))) {
            java.util.Map<String, SetNode.View> inner = new java.util.LinkedHashMap<>(views);
            lf.parameters().forEach(parameter -> inner.remove(parameter.name()));
            return written.mapChildren(child -> viewed(child, inner));
        }
        return written.mapChildren(child -> viewed(child, views));
    }

    /** A set's record written as Pure: {@code rows->map(row | ^Class(lines))}. */
    private static ValueSpecification function(SetBody set) {
        List<NewInstance.KeyBinding> bindings = new ArrayList<>(set.lines().size());
        for (SetBody.Line line : set.lines()) {
            bindings.add(new NewInstance.KeyBinding(line.property(),
                    new KeyExpression(pure(line.value()), false, line.local())));
        }
        return Calls.platform("map", List.of(pure(set.rows()),
                new LambdaFunction(List.of(new Variable(set.row().name())), List.of(Calls.carrier(AppliedFunction.NEW,
                        List.of(new PackageableElementPtr(set.classFqn()),
                                new NewInstance(set.classFqn(), List.of(), bindings)))))));
    }

    private static List<ValueSpecification> pure(List<? extends SetNode> nodes) {
        List<ValueSpecification> written = new ArrayList<>(nodes.size());
        for (SetNode node : nodes) {
            written.add(pure(node));
        }
        return written;
    }

    private static LambdaFunction lambda(SetNode.Lambda lambda) {
        List<Variable> parameters = new ArrayList<>(lambda.parameters().size());
        for (SetNode.Row parameter : lambda.parameters()) {
            parameters.add(new Variable(parameter.name()));
        }
        return new LambdaFunction(parameters, pure(lambda.body()));
    }

    private static ColSpec col(SetNode.Col col) {
        return new ColSpec(col.name(), col.function1() == null ? null : lambda(col.function1()),
                col.function2() == null ? null : lambda(col.function2()), col.alias());
    }
}
