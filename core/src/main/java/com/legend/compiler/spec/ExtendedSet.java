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
import com.legend.model.SetBody;
import com.legend.model.SetNode;
import com.legend.model.SynthHat;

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
 * follows from its code and the type of the row it reads. {@link #shared} finds them by comparing the two sets'
 * records ({@link SetBody}), and the type-checker types the child's function with each standing as the parent's function
 * typed it ({@code Typer.withParts}). Everything else of the child's function is typed as any function's is: its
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
     * What a child takes of its parent's typed function, with identities of its own.
     *
     * @param child the child's record
     * @param nodes the child's nodes that the parent's record holds too, each to the parent's typing of it: the
     *              parent's rows, where the child reads them or reads rows it makes of them; and the value of a
     *              property both write alike, where the two classes declare the property apart
     * @param lines at the place of each of the child's lines, the parent's value where both write the line alike and
     *              it sets the same property: the parent's construction holds the value to it already. Null elsewhere
     */
    record Parts(SetBody child, Map<SetNode, TypedSpec> nodes, TypedSpec[] lines) {

        /** The parent's value that stands at line {@code at} of the child's; null for a line typed here. */
        @com.legend.base.Nullable TypedSpec line(int at) {
            return lines[at];
        }
    }

    /**
     * What {@code c}, the child's record, takes of its parent's typed function ({@code typedParent}). A value is the
     * child's only where the child maps rows of the parent's type, which {@link #sameRows} tells once the child is
     * typed. Null where the parent's function is not held as a set's record, or nothing of it is the child's.
     */
    static @com.legend.base.Nullable Parts shared(SetBody c, TypedFunction parent, CompiledFunction typedParent,
            ModelContext ctx) {
        if (!(parent.body().orElse(null) instanceof SetBody p) || !c.row().equals(p.row())
                || typedParent.body().size() != 1 || !(typedParent.body().get(0) instanceof TypedMap map)
                || map.mapper().body().size() != 1
                || !(map.mapper().body().get(0) instanceof TypedNewInstance made)) {
            return null;
        }
        Own own = new Own();
        Map<SetNode, TypedSpec> nodes = new IdentityHashMap<>();
        // the child's rows are its parent's, or steps of its own over them: each step's source is its first argument
        SetNode rows = c.rows();
        while (rows != null && !rows.equals(p.rows())) {
            rows = rows instanceof SetNode.Call step && !step.parameters().isEmpty()
                    ? step.parameters().get(0) : null;
        }
        TypedSpec taken = rows == null ? null : own.taken(rows, map.source());
        if (taken != null) {
            nodes.put(rows, taken);
        }
        boolean oneClass = c.classFqn().equals(p.classFqn());
        TypedSpec[] lines = new TypedSpec[c.lines().size()];
        boolean any = false;
        int next = 0;
        for (int i = 0; i < lines.length; i++) {
            SetBody.Line line = c.lines().get(i);
            int at = placeOf(p.lines(), line.property(), next);
            if (at < 0) {
                continue;
            }
            next = at + 1;
            SetBody.Line parentLine = p.lines().get(at);
            // a property the parent sets twice is refused there, and a refusal is not taken
            TypedSpec value = line.local() != parentLine.local() || !line.value().equals(parentLine.value()) ? null
                    : made.properties().get(line.property());
            taken = value == null ? null : own.taken(line.value(), value);
            if (taken == null) {
                continue;
            }
            if (oneClass || line.local() || sameProperty(ctx, line.property(), c.classFqn(), p.classFqn())) {
                lines[i] = taken;
                any = true;
            } else {
                nodes.put(line.value(), taken);
            }
        }
        return any || !nodes.isEmpty() ? new Parts(c, nodes, lines) : null;
    }

    /** Where {@code lines} has its line for {@code property}, looked for from {@code from} on and then before it: a
     *  child writes its parent's lines in their order. -1 where there is none. */
    private static int placeOf(List<SetBody.Line> lines, String property, int from) {
        int n = lines.size();
        for (int k = 0; k < n; k++) {
            int at = from + k < n ? from + k : from + k - n;
            if (lines.get(at).property().equals(property)) {
                return at;
            }
        }
        return -1;
    }

    /** Whether {@code name} is one property of both classes. */
    private static boolean sameProperty(ModelContext ctx, String name, String child, String parent) {
        com.legend.compiler.element.Property declared = ctx.findProperty(child, name).orElse(null);
        return declared != null && declared == ctx.findProperty(parent, name).orElse(null);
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

    /** Typed parts of the parent's function as the child's own: each identity in them replaced by one of the
     *  child's, the same identity by the same one. */
    private static final class Own {
        private final Map<Object, Object> identities = new IdentityHashMap<>();

        /** {@code typed}, the parent's typing of {@code written}, as the child's; null where it cannot be. */
        @com.legend.base.Nullable TypedSpec taken(SetNode written, TypedSpec typed) {
            return typed instanceof TypedRefusal ? null : readsAColumn(written) ? typed
                    : refused(typed) ? null : of(typed);
        }

        /** Whether {@code written} is a column of the set's row: what it types as holds no identity and no refusal. */
        private static boolean readsAColumn(SetNode written) {
            return written instanceof SetNode.Read read && read.receiver() instanceof SetNode.Row
                    || written instanceof SetNode.Trusted one && readsAColumn(one.value());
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
