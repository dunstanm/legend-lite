// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.testing;

import com.legend.compiler.NameResolver;
import com.legend.compiler.NameUniverse;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.model.FunctionDefinition;
import com.legend.model.ImportScope;
import com.legend.model.ParsedModel;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.List;

/**
 * The resolver run AGAIN over what phase E wrote or lifted, each function under its owner's imports: the test of
 * "born resolved". Nothing resolves a body after phase E, so a name the resolver would still change (a bare type, a
 * call without its names) is one the model would carry unresolved.
 */
public final class ResolvedAgain {

    private ResolvedAgain() {
    }

    /** {@code written}: the functions phase E wrote or lifted; {@code changed}: those of them the resolver changes. */
    public record Found(int written, List<String> changed) {
    }

    public static Found over(ParsedModel parsed, ModelContext ctx) {
        NameUniverse universe = NameUniverse.of(ctx.resolutionUniverse(), ctx::isFunction);
        ImportScope none = new ImportScope.Builder().build();
        List<String> changed = new ArrayList<>();
        int written = 0;
        for (String fqn : ctx.functionFqns()) {
            for (TypedFunction function : ctx.findFunction(fqn)) {
                if (!(function.definition() instanceof FunctionDefinition fd) || fd.synthesizedFrom() == null) {
                    continue;
                }
                written++;
                ImportScope imports = parsed.elementImports().getOrDefault(fd.synthesizedFrom().ownerFqn(), none);
                for (ValueSpecification statement : fd.body()) {
                    if (NameResolver.resolveQueryIn(statement, imports, universe) != statement) {
                        changed.add(fqn);
                        break;
                    }
                }
            }
        }
        return new Found(written, changed);
    }
}
