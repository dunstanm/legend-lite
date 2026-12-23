// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.Evaluation;
import com.legend.compiler.spec.typed.TypedCopyInstance;
import com.legend.compiler.spec.typed.TypedMap;
import com.legend.compiler.spec.typed.TypedNavigate;
import com.legend.compiler.spec.typed.TypedNewInstance;
import com.legend.compiler.spec.typed.TypedRefusal;
import com.legend.compiler.spec.typed.TypedSpec;
import com.legend.compiler.spec.typed.TypedUserCall;
import com.legend.model.FunctionDefinition;
import com.legend.model.MappingDefinition;
import com.legend.model.SynthHat;
import com.legend.protocol.spec.AppliedFunction;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.NewInstance;
import com.legend.protocol.spec.ValueSpecification;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * A relational set that extends another set of its mapping ({@code Child[c] extends [p]}): the parts of its function
 * that are its parent's, typed once, where the parent's function is typed.
 *
 * <p>A set that extends another takes its parent's lines, and its parent's table and joins, and adds a filter or
 * lines of its own. Its function is written whole, so most of it is its parent's function again: the same rows read,
 * the same value for each inherited property. Those parts type the same in both functions, since a part's typing
 * follows from its code and the type of the row it reads. {@link #shared} finds them by comparing the two functions
 * as they are written, and the type-checker types the child's function with each standing as the parent's function
 * typed it ({@code Typer.withPretyped}). Everything else of the child's function is typed as any function's is: its
 * filter, its own lines, and its construction against its own class. A child that maps rows of another type than
 * its parent's (a grouping of its own) takes nothing: it is typed whole.
 *
 * <p>A construction and a call to another set's function carry an identity
 * (docs/OBJECT_IDENTITY_2026_10_20.md), and two functions share none: each identity in a part the child takes is
 * replaced by one of the child's own.
 */
final class ExtendedSet {
    private ExtendedSet() {}

    /** The function of the set that {@code fn}'s set extends, where both are relational sets of one mapping (so of
     *  one edition: a function's is its mapping's package's); null for any other function. */
    static @com.legend.base.Nullable TypedFunction parentOf(TypedFunction fn, ModelContext ctx) {
        FunctionDefinition.Synthesized from = relationalSet(fn);
        MappingDefinition mapping = from == null ? null : ctx.findMapping(from.ownerFqn()).orElse(null);
        if (mapping == null) {
            return null;
        }
        MappingDefinition.ClassBinding set = mapping.bindings().realizedBy(fn.qualifiedName());
        if (!(set instanceof MappingDefinition.ClassBinding.Relational) || set.extendsSetId() == null) {
            return null;
        }
        MappingDefinition.ClassBinding parent = mapping.bindings().withSetId(set.extendsSetId());
        if (!(parent instanceof MappingDefinition.ClassBinding.Relational)) {
            return null;
        }
        java.util.Collection<TypedFunction> functions = ctx.findFunction(parent.functionFqn());
        if (functions.size() != 1) {
            return null;
        }
        TypedFunction parentFn = functions.iterator().next();
        return relationalSet(parentFn) == null ? null : parentFn;
    }

    /** What {@code fn} was written from, where it is a relational set's function: the mapping language's translation,
     *  whose comparisons name no body they were written in. Null for any other function. */
    private static FunctionDefinition.@com.legend.base.Nullable Synthesized relationalSet(TypedFunction fn) {
        return fn.definition() instanceof FunctionDefinition definition && definition.synthesizedFrom() != null
                && definition.synthesizedFrom().hat() == SynthHat.CLASS
                && definition.synthesizedFrom().relationalLanguage() ? definition.synthesizedFrom() : null;
    }

    /**
     * The nodes of {@code child}'s body that {@code parent}'s body holds too, each to the parent's typing of it
     * ({@code typedParent}) with identities of the child's own: the parent's rows, where the child reads them, or
     * reads rows it makes of them; and the value of each property both write alike. A value is the child's only where
     * the child maps rows of the parent's type, which {@link #sameRows} tells once the child is typed. Empty where
     * either function is not rows mapped to one construction.
     */
    static Map<ValueSpecification, TypedSpec> shared(TypedFunction child, TypedFunction parent,
            CompiledFunction typedParent) {
        Written c = written(child);
        Written p = written(parent);
        if (c == null || p == null || !c.mapper.parameters().equals(p.mapper.parameters())
                || typedParent.body().size() != 1 || !(typedParent.body().get(0) instanceof TypedMap map)
                || map.mapper().body().size() != 1
                || !(map.mapper().body().get(0) instanceof TypedNewInstance made)) {
            return Map.of();
        }
        Own own = new Own();
        Map<ValueSpecification, TypedSpec> shared = new IdentityHashMap<>();
        // the child's rows are its parent's, or steps of its own over them: each step's source is its first argument
        ValueSpecification rows = c.rows;
        while (rows != null && !rows.equals(p.rows)) {
            rows = rows instanceof AppliedFunction step && !step.parameters().isEmpty()
                    ? step.parameters().get(0) : null;
        }
        if (rows != null) {
            own.to(shared, rows, map.source());
        }
        Map<String, NewInstance.KeyBinding> parentLines = new HashMap<>();
        for (NewInstance.KeyBinding line : p.made.properties()) {
            parentLines.put(line.key(), line);
        }
        for (NewInstance.KeyBinding line : c.made.properties()) {
            NewInstance.KeyBinding parentLine = parentLines.get(line.key());
            TypedSpec value = made.properties().get(line.key());
            if (parentLine != null && value != null && line.expression().equals(parentLine.expression())) {
                own.to(shared, line.expression().value(), value);
            }
        }
        return shared;
    }

    /** Whether {@code typed}, the child's function typed with its parent's parts, maps rows of the type its parent's
     *  function maps: what makes a property's value in the parent's function the value in the child's. */
    static boolean sameRows(CompiledFunction typed, CompiledFunction typedParent) {
        if (typed.body().size() != 1 || !(typed.body().get(0) instanceof TypedMap map)
                || !(typedParent.body().get(0) instanceof TypedMap parentMap)) {
            return false;
        }
        List<Type.Param> rows = rowsOf(map);
        return rows != null && rows.equals(rowsOf(parentMap))
                && map.mapper().parameters().equals(parentMap.mapper().parameters());
    }

    /** The types of the rows {@code map}'s function takes; null where its function's type is not read here. */
    private static @com.legend.base.Nullable List<Type.Param> rowsOf(TypedMap map) {
        return map.mapper().info().type() instanceof Type.GenericType function && function.arguments().size() == 1
                && function.arguments().get(0) instanceof Type.FunctionType signature ? signature.params() : null;
    }

    /** A set's function as it is written: rows mapped to one construction ({@code rows->map(row | ^Class(...))}). */
    private record Written(ValueSpecification rows, LambdaFunction mapper, NewInstance made) {
    }

    /** {@code fn}'s body read as a set's function is written; null where it is written another way. Read by its
     *  shape, never by a function's name: what a part types as follows from its code alone, and {@link #sameRows}
     *  tells whether the whole is a map of the parent's rows. */
    private static @com.legend.base.Nullable Written written(TypedFunction fn) {
        List<ValueSpecification> body = fn.body().orElse(null);
        if (body == null || body.size() != 1 || !(body.get(0) instanceof AppliedFunction mapped)
                || mapped.parameters().size() != 2
                || !(mapped.parameters().get(1) instanceof LambdaFunction mapper) || mapper.body().size() != 1
                || !(mapper.body().get(0) instanceof AppliedFunction construction)
                || construction.parameters().size() != 2
                || !(construction.parameters().get(1) instanceof NewInstance made)) {
            return null;
        }
        return new Written(mapped.parameters().get(0), mapper, made);
    }

    /** Typed parts of the parent's function as the child's own: each identity in them replaced by one of the
     *  child's, the same identity by the same one. */
    private static final class Own {
        private final Map<Object, Object> identities = new IdentityHashMap<>();

        /** {@code shared} with {@code written} standing as {@code typed}, where the part can be the child's. */
        void to(Map<ValueSpecification, TypedSpec> shared, ValueSpecification written, TypedSpec typed) {
            if (!refused(typed)) {
                shared.put(written, of(typed));
            }
        }

        private TypedSpec of(TypedSpec typed) {
            TypedSpec walked = typed.mapChildren(this::of);
            if (walked instanceof TypedUserCall call) {
                return call.origin() == null ? call : call.withOrigin(identity(call.origin()));
            }
            if (walked instanceof TypedNewInstance construction) {
                return construction.withEvaluation(own(construction.evaluation()));
            }
            if (walked instanceof TypedCopyInstance copy) {
                return copy.withEvaluation(own(copy.evaluation()));
            }
            if (walked instanceof TypedNavigate step && step.form() == TypedNavigate.Form.INLINE) {
                // an inline step's target is no child of it
                TypedSpec target = of(step.target());
                return target == step.target() ? step : new TypedNavigate(step.source(), step.alias(), target,
                        step.predicate(), step.pairedPredicate(), step.frameName(), step.form(), step.info(),
                        step.routes());
            }
            return walked;
        }

        /** Whether {@code typed} holds what is the parent function's alone: a property the typer refused there,
         *  whose error names the parent's class and frame. */
        private static boolean refused(TypedSpec typed) {
            return typed.anyNode(node -> node instanceof TypedRefusal
                    || node instanceof TypedNavigate step && step.form() == TypedNavigate.Form.INLINE
                            && refused(step.target()));
        }

        private Evaluation own(Evaluation e) {
            return new Evaluation(identity(e.origin()), e.path(), e.complete(), e.iterations(), e.tracked());
        }

        private Object identity(Object parents) {
            return identities.computeIfAbsent(parents, k -> new Object());
        }
    }
}
