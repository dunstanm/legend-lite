// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.ModelBuilder;
import com.legend.compiler.RelationalKinds;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.error.NotImplementedException;
import com.legend.model.DatabaseDefinition;
import com.legend.model.FunctionDefinition;
import com.legend.model.PackageableElement;
import com.legend.model.ParsedModel;
import com.legend.model.SynthHat;
import com.legend.protocol.Multiplicity;
import com.legend.protocol.TypeExpression;
import com.legend.compiler.spec.SetNodes;
import com.legend.model.SetNode;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * THE store VIEWS as lifted functions (E.5) — ONE owner of every view's
 * relation body. A view is a zero-arg relation function
 * ({@code <db>$view$<name>(): Any[*]}, provenance {@link SynthHat#VIEW})
 * whose single body expression is {@link ViewRelation#viewRelationExpr}'s
 * output; every consumer — the mapping normalizer's 17 expansion sites
 * (a class on a view, a join hop onto a view, an association end on a
 * view) and the lift itself (a view whose root or hop is another view) —
 * reads the SAME body from here, keyed by the view definition's identity
 * (two schemas may declare a view of one name with different bodies).
 *
 * <p>Built BEFORE the mapping normalizer runs and handed to it as an input
 * of the same phase (T4.1 invariant 5: the normalizer never writes into the
 * model index). Bodies are memoized on demand with an identity cycle guard
 * (a view expanding through itself is loud); {@link #liftAll} makes the
 * lift eager, like E.2–E.4.
 *
 * <p>A VIEW THAT CANNOT BE LIFTED KEEPS ITS WALL, one of two kinds. THE VIEW'S OWN ERROR is the model's: recorded
 * under a wall sink, and under the strict entry it fails the build. The view's record finds it
 * ({@code compiler.element.ViewRecord}: a name no database declares, in a column, a group-by key, a navigated join
 * or the filter; no root table, or more than one), read here BEFORE anything is translated, so no shape lite cannot
 * write hides it; a view that expands through itself is found by its signature. The record finds the one error of a
 * view that legend-engine raises only when a query runs too (its filter reads a table the view does not join), which
 * is kept as a gap is and fails no build (check what is asked, 2026-12-20). A SHAPE LITE CANNOT WRITE YET (a
 * function with no lowering, a lambda over an array, a column reading a table no join of the view reaches) is a gap of lite's, and fails no build: both upstream compilers compile such a view,
 * neither looking inside a column's expression, so the gap is met where a mapping or a query reads the view, as a
 * mapping's gap is (views follow the edition, the user, 2026-12-19; until then the ruling of 2026-09-22 made every
 * wall of a view fail the build). Such a view keeps its lifted function, as its declared signature and the gap
 * ({@code FunctionDefinition.Synthesized#withGap}): a function or a query that names the view is typed by the
 * signature, and the query that needs its rows is refused with the gap.
 */
final class LiftedViews {

    private final ModelBuilder model;
    private final SynthesizedNames names;
    private final Map<DatabaseDefinition.ViewDefinition, ModelBuilder.ViewLift> owners =
            new IdentityHashMap<>();
    private final List<DatabaseDefinition.ViewDefinition> order = new ArrayList<>();
    private final Map<DatabaseDefinition.ViewDefinition, FunctionDefinition> functions =
            new IdentityHashMap<>();
    private final Map<DatabaseDefinition.ViewDefinition, SetNode> bodies =
            new IdentityHashMap<>();
    /** The platform kind each view's column holds ({@link #kind}). */
    private final Map<DatabaseDefinition.ViewDefinition.ViewColumnMapping, String> kinds =
            new IdentityHashMap<>();
    private final Map<DatabaseDefinition.ViewDefinition, RuntimeException> walls =
            new IdentityHashMap<>();
    private final Set<DatabaseDefinition.ViewDefinition> expanding =
            Collections.newSetFromMap(new IdentityHashMap<>());

    LiftedViews(ParsedModel parsed, ModelBuilder model, SynthesizedNames names) {
        this.model = model;
        this.names = names;
        for (PackageableElement el : parsed.elements()) {
            if (!(el instanceof DatabaseDefinition db)) {
                continue;
            }
            // the index decided every view's spelling (bare / SCHEMA.NAME) once
            for (ModelBuilder.IndexedView iv : model.viewsOf(db.qualifiedName())) {
                owners.put(iv.definition(), iv.lift());
                order.add(iv.definition());
            }
        }
    }

    /** The section a view of {@code db} is written in. */
    SynthesizedNames.Section names(String db) {
        return names.of(db);
    }

    /** The view's relation body — the lifted function's one body expression,
     *  computed once. Throws the view's own wall when it cannot be expanded
     *  (the same exception at every site, the lift's or a mapping's). */
    SetNode body(DatabaseDefinition.ViewDefinition view) {
        RuntimeException wall = walls.get(view);
        if (wall != null) {
            throw wall;
        }
        SetNode made = bodies.get(view);
        if (made != null) {
            return made;
        }
        ModelBuilder.ViewLift owner = owners.get(view);
        if (owner == null) {
            throw new ModelException(LegendCompileException.Phase.NORMALIZE,
                    "view '" + view.name() + "' is not declared by any database of this model");
        }
        if (!expanding.add(view)) {
            throw new ModelException(LegendCompileException.Phase.NORMALIZE,
                    "view '" + owner.spelling() + "' expands through itself (cyclic"
                    + " view-on-view chain); store=" + owner.ownerDb());
        }
        try {
            // THE RECORD FIRST: the view's own errors, found on the view as written, before anything is translated
            com.legend.compiler.element.ViewRecord.Checked record =
                    com.legend.compiler.element.ViewRecord.check(model, owner, view);
            // THE signature, from store facts (ViewSignatures): the body is emitted to conform to it, and the
            // compiler checks that it does
            com.legend.compiler.element.ViewSignatures.Signature signed =
                    com.legend.compiler.element.ViewSignatures.of(model, owner.ownerDb(), view);
            com.legend.compiler.element.type.Type.RelationType signature = signed.type();
            for (int i = 0; i < signed.stored().size(); i++) {
                com.legend.model.RelationalDataType stored = signed.stored().get(i);
                if (stored != null) {
                    kinds.put(view.columnMappings().get(i), RelationalKinds.pureKindOf(stored));
                }
            }
            ModelException atRun = record.raisedAtRun();
            if (atRun != null) {
                // the model's error that legend-engine raises only when a query runs (the view's filter reads a table
                // the view does not join), found by the record, so no shape lite cannot write hides it: the view is
                // not lifted, and keeps its function, its signature and the error, as a gap is kept. It fails no
                // build; lite's edition refuses it at compile (SpecCompiler.checkEveryBody), and every edition at the
                // first query that needs the view's rows
                walls.put(view, atRun);
                functions.put(view, function(owner, view, signature, com.legend.model.FunctionBody.of(List.of()), atRun));
                throw atRun;
            }
            try {
                SetNode body = ViewRelation.viewRelationExpr(
                        view, owner.spelling(), owner.ownerDb(), model, null, this, signature, record);
                bodies.put(view, body);
                functions.put(view, function(owner, view, signature, new com.legend.model.NodeBody(body), null));
                return body;
            } catch (NotImplementedException gap) {
                // a shape lite cannot write yet: the view keeps its function, its signature alone, which carries the
                // gap to whatever needs the view's rows
                walls.put(view, gap);
                functions.put(view, function(owner, view, signature, com.legend.model.FunctionBody.of(List.of()),
                        new NotImplementedException("the view '" + view.name() + "' of " + owner.ownerDb()
                                + " is not supported: " + gap.getMessage(), gap)));
                throw gap;
            } catch (ModelException e) {
                if (!CompileKind.raisedAtRun(e)) {
                    throw e;
                }
                // the wall of a view this one reads (its root, or a join's target), when that wall is the model's
                // error raised at run (that view's filter reads a table it does not join): this view's too, kept as a
                // gap is, so it fails no build; lite's edition refuses it at compile (SpecCompiler.checkEveryBody)
                // and every edition at the first query that needs the view's rows
                ModelException own = e.element() != null ? e : ModelException.attributed(e, owner.ownerDb());
                walls.put(view, own);
                functions.put(view, function(owner, view, signature, com.legend.model.FunctionBody.of(List.of()), own));
                throw own;
            }
        } catch (NotImplementedException gap) {
            // the wall, for a gap met before the view had a signature too (then no function carries it)
            walls.putIfAbsent(view, gap);
            throw gap;
        } catch (ModelException e) {
            // attributed to the view's database, as a database's other errors are (ModelIntegrity)
            ModelException own = e.element() != null ? e : ModelException.attributed(e, owner.ownerDb());
            walls.putIfAbsent(view, own);
            throw own;
        } finally {
            expanding.remove(view);
        }
    }

    /** The platform kind the column holds, as its view was lifted: a table's column's, through views of views, else
     *  its expression's by the engine's inferred relational type; null where that has none. */
    @com.legend.base.Nullable String kind(DatabaseDefinition.ViewDefinition.ViewColumnMapping column) {
        return kinds.get(column);
    }

    private static FunctionDefinition function(ModelBuilder.ViewLift owner, DatabaseDefinition.ViewDefinition view,
            com.legend.compiler.element.type.Type.RelationType signature, com.legend.model.FunctionBody body,
            @com.legend.base.Nullable RuntimeException wall) {
        FunctionDefinition.Synthesized from =
                new FunctionDefinition.Synthesized(SynthHat.VIEW, owner.ownerDb(), view.name()).ofRelationalLanguage();
        return new FunctionDefinition(owner.fqn(), List.of(), List.of(), List.of(), spell(signature),
                Multiplicity.Concrete.PURE_ONE, body, List.of(), List.of())
                .withSynthesizedFrom(wall == null ? from : from.withWall(wall));
    }

    /** A relation type spelled as the declaration a user would write:
     *  {@code Relation<(name: Type[m], ...)>} — a primitive by its name, a
     *  precise decimal as {@code Decimal} (a declaration carries no
     *  precision; the body's precise type conforms), a class by its FQN. */
    private static TypeExpression spell(com.legend.compiler.element.type.Type.RelationType rt) {
        List<TypeExpression.Column> cols = new ArrayList<>(rt.columns().size());
        for (com.legend.compiler.element.type.Type.Column c : rt.columns()) {
            String name = switch (c.type()) {
                case com.legend.compiler.element.type.Type.Primitive p -> p.qualifiedName();
                case com.legend.compiler.element.type.Type.PrecisionDecimal d ->
                        com.legend.builtin.Pure.DECIMAL.qualifiedName();
                default -> c.type().typeName();
            };
            cols.add(new TypeExpression.Column(c.name(), new TypeExpression.NameRef(name),
                    c.multiplicity().equals(
                            com.legend.compiler.element.type.Multiplicity.Bounded.ONE)
                            ? Multiplicity.Concrete.PURE_ONE : Multiplicity.Concrete.ZERO_ONE));
        }
        // Relation<(...)>: the RELATION generic around the schema, exactly as a
        // user's return type spells it (a bare schema is no relation to the
        // relation natives — select found no overload over it)
        return new TypeExpression.Generic(
                com.legend.compiler.element.type.PlatformTypes.RELATION,
                List.of(new TypeExpression.RelationType(cols)), List.of(), null);
    }

    /** E.5, eager like E.2–E.4: every view's record read, and every view that passes it lifted. The view's own
     *  error is recorded under the lifted FQN when a sink exists and thrown under the strict entry; a gap of lite's
     *  stays the view's wall and is neither ({@link #body} throws it again where the view is read). */
    void liftAll(java.util.@com.legend.base.Nullable Map<String, String> wallSink) {
        for (DatabaseDefinition.ViewDefinition v : order) {
            try {
                body(v);
            } catch (NotImplementedException gap) {
                // kept by body(): the view's wall, which a mapping that reads the view meets in its expansion, and
                // its function's gap, which a query that names the view meets
            } catch (ModelException e) {
                if (CompileKind.raisedAtRun(e)) {
                    // kept by body() as a gap is: the model's error raised at run fails no build
                    continue;
                }
                if (wallSink == null) {
                    throw e;
                }
                ModelBuilder.ViewLift owner = java.util.Objects.requireNonNull(
                        owners.get(v), "registered view");
                wallSink.putIfAbsent(owner.fqn(), String.valueOf(e.getMessage()));
            }
        }
    }

    /** The lifted functions, in declaration order: a view lite could not lift yet among them, as its signature and
     *  its gap; a view with an error of its own absent. */
    List<FunctionDefinition> functions() {
        List<FunctionDefinition> out = new ArrayList<>(functions.size());
        for (DatabaseDefinition.ViewDefinition v : order) {
            FunctionDefinition fn = functions.get(v);
            if (fn != null) {
                out.add(fn);
            }
        }
        return out;
    }
}
