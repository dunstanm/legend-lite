// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.normalizer;

import com.legend.compiler.NameResolver;
import com.legend.compiler.NameUniverse;
import com.legend.model.FunctionDefinition;
import com.legend.model.ImportScope;
import com.legend.model.PackageableElement;
import com.legend.model.ParsedModel;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * E.6 -- SYNTHESIZED PROGRAMS ARE RESOLVED LIKE TEXT (untangle 4b.1): a body this phase WRITES -- a mapping's realizing
 * function, a view's relation -- names platform functions as a query does, and goes through the resolver, the one
 * place a call's candidates are decided, before it joins the model. A body the phase only LIFTS (a derived property, a
 * constraint, a default, a condition, a service query) is the user's parsed text, which phase D resolved with the
 * model: it passes as it is (the normalizer on demand, step 1, 2026-12-16: resolving it again changed none of the 1,211
 * derived properties and 348 constraints of the benchmark model, docs/records/normalizer-on-demand-2026-12-16/).
 *
 * <p>One per normalization: a mapping expanded when first needed (MappingExpansion) resolves through the same scope and
 * universe as the views phase E resolves at once. The universe is the platform's names and the model's elements', built
 * once, on the first body (THE UNIVERSE ONCE per normalization: rebuilt per statement it was 13-15% of the DuckDB corpus
 * lane, 2026-09-26). The names of the functions an expansion writes are not in it, and need not be: every name of
 * theirs holds the reserved {@code $}, so no bare name resolves to one, and a qualified name passes the resolver as it
 * is (NameResolver.resolveNameMulti).
 */
final class SynthesizedNames {

    /** The parts of the parsed model it reads: each element's import scope, and the elements, whose names make the
     *  universe. Not the parsed model itself, whose source text a held model would keep alive for as long as a
     *  mapping's expansion waits (the audit of PR #323, its nit). */
    private final Map<String, ImportScope> elementImports;
    private final List<PackageableElement> elements;
    private @com.legend.base.Nullable NameUniverse universe;

    SynthesizedNames(ParsedModel parsed) {
        this.elementImports = parsed.elementImports();
        this.elements = parsed.elements();
    }

    /** {@code functions} with every body resolved under its owner's imports, as the owner's own text was. */
    List<FunctionDefinition> resolve(List<FunctionDefinition> functions) {
        if (functions.isEmpty()) {
            return functions;
        }
        List<FunctionDefinition> out = new ArrayList<>(functions.size());
        for (FunctionDefinition fd : functions) {
            out.add(resolve(fd));
        }
        return out;
    }

    /** {@code fd}'s body resolved under its owner's imports (the body was written in its owner's section). */
    FunctionDefinition resolve(FunctionDefinition fd) {
        FunctionDefinition.Synthesized from = java.util.Objects.requireNonNull(fd.synthesizedFrom(),
                "E.6 resolves what phase E synthesized");
        ImportScope scope = elementImports.getOrDefault(from.ownerFqn(), NONE);
        NameUniverse names = universe();
        List<ValueSpecification> body = new ArrayList<>(fd.body().size());
        boolean changed = false;
        for (ValueSpecification stmt : fd.body()) {
            ValueSpecification resolved = NameResolver.resolveQueryIn(stmt, scope, names);
            changed |= resolved != stmt;
            body.add(resolved);
        }
        return changed ? new FunctionDefinition(fd.qualifiedName(), fd.typeParameters(),
                fd.multiplicityParameters(), fd.parameters(), fd.returnType(),
                fd.returnMultiplicity(), body, fd.stereotypes(), fd.taggedValues(),
                fd.synthesizedFrom()) : fd;
    }

    private NameUniverse universe() {
        NameUniverse u = universe;
        if (u == null) {
            Set<String> names = new HashSet<>();
            // which of them are functions (NameUniverse.isFunction)
            Set<String> functions = new HashSet<>();
            for (PackageableElement e : elements) {
                names.add(e.qualifiedName());
                if (e instanceof com.legend.model.Function) {
                    functions.add(e.qualifiedName());
                }
            }
            u = NameUniverse.union(NameResolver.platformUniverse(),
                    NameUniverse.indexed(Collections.unmodifiableSet(names), Collections.unmodifiableSet(functions)));
            universe = u;
        }
        return u;
    }

    private static final ImportScope NONE = new ImportScope.Builder().build();
}
