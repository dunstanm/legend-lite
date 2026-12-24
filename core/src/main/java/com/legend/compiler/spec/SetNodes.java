// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.compiler.spec;

import com.legend.compiler.NameResolver;
import com.legend.compiler.ResolvedNames;
import com.legend.model.SetNode;
import com.legend.platform.CoreFn;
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
import java.util.Optional;

/**
 * The set nodes ({@link SetNode}) a generated function is built of: each call born with the functions it can mean,
 * as {@link Calls} gives a call written as Pure; and a node's Pure, for a reader that asks for the function as code.
 */
public final class SetNodes {

    private SetNodes() {
    }

    /** A platform function by its bare name ({@link Calls#platform}). */
    public static SetNode.Call platform(String name, List<SetNode> args) {
        NameResolver.CallNames named = NameResolver.builtCallNames(name, args.size());
        return new SetNode.Call(named.function(), args, named.referents(), false);
    }

    /** A language form by its parse name ({@link Calls#form}). */
    public static SetNode.Call form(CoreFn form, List<SetNode> args) {
        return platform(form.parseName(), args);
    }

    /** A function by its full name ({@link Calls#exact}). */
    public static SetNode.Call exact(String fqn, List<SetNode> args) {
        return new SetNode.Call(fqn, args);
    }

    /** A parser carrier ({@link Calls#carrier}). */
    public static SetNode.Call carrier(String spelling, List<SetNode> args) {
        return new SetNode.Call(spelling, args);
    }

    /** A type a built call names ({@link Calls#type}). */
    public static SetNode.TypeOf type(String name) {
        return new SetNode.TypeOf(NameResolver.builtTypeName(name));
    }

    /** An operator run ({@link Calls#infixRun}). */
    public static SetNode.Call infixRun(String op, List<SetNode> operands) {
        NameResolver.CallNames named = NameResolver.builtCallNames(op, 1);
        return new SetNode.Call(named.function(), List.of(new SetNode.Many(operands)), named.referents(), true);
    }

    /** A read of {@code store}'s {@code table} ({@link Calls#tableRead}). */
    public static SetNode.Call tableRead(String store, String table) {
        return new SetNode.Call("tableReference", List.of(new SetNode.Element(store), new SetNode.Text(table)));
    }

    /** A call whose names a registry row gives ({@link Calls#among}). */
    public static SetNode.Call among(String name, List<String> referents, List<SetNode> args) {
        return new SetNode.Call(name, args, referents, false);
    }

    /** {@link #among} as an operator run ({@link Calls#infixRunAmong}). */
    public static SetNode.Call infixRunAmong(String op, List<String> referents, List<SetNode> operands) {
        return new SetNode.Call(op, List.of(new SetNode.Many(operands)), referents, true);
    }

    /** An instance of {@code classFqn} built from {@code bounds}. */
    public static SetNode.Call made(String classFqn, List<SetNode.Bound> bounds) {
        return carrier(AppliedFunction.NEW, List.of(new SetNode.Element(classFqn), new SetNode.Made(classFqn, bounds)));
    }

    /** Whether {@code call} builds an instance ({@link #made}). */
    public static boolean isNew(SetNode.Call call) {
        return call.function().equals(AppliedFunction.NEW);
    }

    /** The language form {@code call} names, where it names one ({@link ResolvedNames#form}). */
    public static Optional<CoreFn> form(SetNode.Call call) {
        return ResolvedNames.form(call.function(), call.referents());
    }

    /** Whether {@code call} can mean the function {@code fqn} ({@link ResolvedNames#names}). */
    public static boolean names(SetNode.Call call, String fqn) {
        return ResolvedNames.names(call.function(), call.referents(), fqn);
    }

    /** A binding written as Pure, as a binding of nodes: its value carried as it was written. */
    public static SetNode.Bound bound(String name, KeyExpression key) {
        return new SetNode.Bound(name, new SetNode.Pure(key.value()), key.isLocal());
    }

    /** {@code node} written as Pure. */
    public static ValueSpecification pure(SetNode node) {
        return switch (node) {
            case SetNode.Pure written -> written.written();
            case SetNode.Call call -> Calls.written(call, pure(call.parameters()));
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
    public static List<ValueSpecification> pure(List<? extends SetNode> nodes) {
        List<ValueSpecification> written = new ArrayList<>(nodes.size());
        for (SetNode node : nodes) {
            written.add(pure(node));
        }
        return written;
    }

    /** A binding's value written as Pure, with what the binding says of it. */
    public static KeyExpression key(SetNode.Bound bound) {
        return new KeyExpression(pure(bound.value()), false, bound.isLocal());
    }

    /** {@code row} written as Pure. */
    public static Variable variable(SetNode.Row row) {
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
