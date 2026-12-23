// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.type.Type;
import com.legend.compiler.spec.typed.Evaluation;
import com.legend.compiler.spec.typed.TypedCopyInstance;
import com.legend.compiler.spec.typed.TypedFilter;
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
 * filter, its own lines, and its construction against its own class.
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
     * ({@code typedParent}) with identities of the child's own: the rows the child reads, where they are the parent's
     * rows or the rows its filter reads, and the value of each property both write alike. Empty where the two
     * functions are not each a map of rows to one construction, where they read other rows, or where the parent's
     * typing is not that shape.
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
        ValueSpecification rows;
        TypedSpec typedRows;
        if (c.filtered != null && p.filtered != null && c.filtered.equals(p.filtered)) {
            if (java.util.Objects.requireNonNull(c.condition).equals(p.condition)) {
                rows = c.rows;
                typedRows = map.source();
            } else if (map.source() instanceof TypedFilter filter) {
                rows = c.filtered;
                typedRows = filter.source();
            } else {
                return Map.of();
            }
        } else if (c.filtered != null && c.filtered.equals(p.rows)) {
            rows = c.filtered;
            typedRows = map.source();
        } else if (c.filtered == null && p.filtered == null && c.rows.equals(p.rows)) {
            rows = c.rows;
            typedRows = map.source();
        } else {
            return Map.of();
        }
        Own own = new Own();
        TypedSpec ownRows = own.of(typedRows);
        if (own.none) {
            return Map.of();
        }
        Map<ValueSpecification, TypedSpec> shared = new IdentityHashMap<>();
        shared.put(rows, ownRows);
        Map<String, NewInstance.KeyBinding> parentLines = new HashMap<>();
        for (NewInstance.KeyBinding line : p.made.properties()) {
            parentLines.put(line.key(), line);
        }
        for (NewInstance.KeyBinding line : c.made.properties()) {
            NewInstance.KeyBinding parentLine = parentLines.get(line.key());
            if (parentLine == null || !line.expression().equals(parentLine.expression())) {
                continue;
            }
            TypedSpec value = made.properties().get(line.key());
            if (value == null) {
                continue;
            }
            TypedSpec ownValue = own.of(value);
            if (own.none) {
                own.none = false;
                continue;
            }
            shared.put(line.expression().value(), ownValue);
        }
        return shared;
    }

    /** {@code typed}, the child's function typed with its parent's parts, maps rows of the type its parent's function
     *  maps: what makes a property's value in the parent's function the value in the child's. It holds by how
     *  {@link #shared} picks the rows; a child it did not hold for would carry values typed for other rows. */
    static void requireSameRows(CompiledFunction typed, CompiledFunction typedParent) {
        List<Type.Param> rows = typed.body().size() == 1 && typed.body().get(0) instanceof TypedMap map
                ? rowsOf(map) : null;
        List<Type.Param> parentRows = typedParent.body().get(0) instanceof TypedMap map ? rowsOf(map) : null;
        if (rows == null || !rows.equals(parentRows)) {
            throw new IllegalStateException("the set function '" + typed.signature().qualifiedName()
                    + "', typed with the parts of '" + typedParent.signature().qualifiedName()
                    + "', maps rows of another type than it: " + rows + " against " + parentRows);
        }
    }

    /** The types of the rows {@code map}'s function takes; null where its function's type is not read here. */
    private static @com.legend.base.Nullable List<Type.Param> rowsOf(TypedMap map) {
        return map.mapper().info().type() instanceof Type.GenericType function && function.arguments().size() == 1
                && function.arguments().get(0) instanceof Type.FunctionType signature ? signature.params() : null;
    }

    /** A set's function as it is written: {@code rows->map(row | ^Class(...))}, the rows a filter's
     *  ({@code filtered->filter(condition)}) or not. */
    private record Written(ValueSpecification rows, @com.legend.base.Nullable ValueSpecification filtered,
            @com.legend.base.Nullable ValueSpecification condition, LambdaFunction mapper, NewInstance made) {
    }

    /** {@code fn}'s body read as a set's function is written; null where it is written another way. */
    private static @com.legend.base.Nullable Written written(TypedFunction fn) {
        List<ValueSpecification> body = fn.body().orElse(null);
        if (body == null || body.size() != 1 || !(body.get(0) instanceof AppliedFunction map)
                || !map.function().equals("map") || map.parameters().size() != 2
                || !(map.parameters().get(1) instanceof LambdaFunction mapper) || mapper.body().size() != 1
                || !(mapper.body().get(0) instanceof AppliedFunction construction)
                || !construction.function().equals("new") || construction.parameters().size() != 2
                || !(construction.parameters().get(1) instanceof NewInstance made)) {
            return null;
        }
        ValueSpecification rows = map.parameters().get(0);
        if (rows instanceof AppliedFunction filter && filter.function().equals("filter")
                && filter.parameters().size() == 2) {
            return new Written(rows, filter.parameters().get(0), filter.parameters().get(1), mapper, made);
        }
        return new Written(rows, null, null, mapper, made);
    }

    /** A typed part of the parent's function as the child's own: each identity in it replaced by one of the child's,
     *  the same identity by the same one. {@link #none} is set where the part cannot be another function's. */
    private static final class Own {
        private final Map<Object, Object> identities = new IdentityHashMap<>();
        /** The part holds what is the parent function's alone: a property the typer refused there, whose error
         *  names the parent's class and frame. */
        boolean none;

        TypedSpec of(TypedSpec typed) {
            if (none) {
                return typed;
            }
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
            if (walked instanceof TypedRefusal) {
                none = true;
            }
            return walked;
        }

        private Evaluation own(Evaluation e) {
            return new Evaluation(identity(e.origin()), e.path(), e.complete(), e.iterations(), e.tracked());
        }

        private Object identity(Object parents) {
            return identities.computeIfAbsent(parents, k -> new Object());
        }
    }
}
