// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0
package com.legend.compiler.spec;

import com.legend.compiler.NameResolver;
import com.legend.compiler.ResolvedNames;
import com.legend.model.SetNode;
import com.legend.platform.CoreFn;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.KeyExpression;

import java.util.List;
import java.util.Optional;

/**
 * The set nodes ({@link SetNode}) a generated function is built of: each call born with the functions it can mean,
 * as {@link Calls} gives a call written as Pure.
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
}
