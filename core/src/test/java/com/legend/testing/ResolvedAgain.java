// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.testing;

import com.legend.normalizer.PureWriter;
import com.legend.compiler.NameResolver;
import com.legend.compiler.NameUniverse;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.model.FunctionDefinition;
import com.legend.model.ImportScope;
import com.legend.model.ParsedModel;
import com.legend.model.SynthHat;
import com.legend.protocol.spec.ValueSpecification;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The resolver run AGAIN over what phase E wrote (a mapping's realizing functions, a view's relation), each function
 * under its owner's imports: the test of "born resolved". Nothing resolves a body after phase E, so a name the
 * resolver would still change (a bare type, a call without its names) is one the model would carry unresolved. A body
 * phase E only lifted (a derived property, a constraint, a service's query) is the user's text, which phase D
 * resolved under the scope it was written in, and is not asked. One text it would change is right as written: a
 * view's, inside the mapping that reads it, which is resolved in its database's section and not the mapping's.
 */
public final class ResolvedAgain {

    private ResolvedAgain() {
    }

    private static final Set<SynthHat> WRITTEN = EnumSet.of(SynthHat.CLASS, SynthHat.ASSOC, SynthHat.VIEW);

    /** {@code written}: the functions phase E wrote; {@code changed}: those of them the resolver changes. */
    public record Found(int written, List<String> changed) {
    }

    public static Found over(ParsedModel parsed, ModelContext ctx) {
        NameUniverse universe = NameUniverse.of(ctx.resolutionUniverse(), ctx::isFunction);
        ImportScope none = new ImportScope.Builder().build();
        List<String> changed = new ArrayList<>();
        int written = 0;
        for (String fqn : ctx.functionFqns()) {
            for (TypedFunction function : ctx.findFunction(fqn)) {
                if (!(function.definition() instanceof FunctionDefinition fd) || fd.synthesizedFrom() == null
                        || !WRITTEN.contains(fd.synthesizedFrom().hat())) {
                    continue;
                }
                written++;
                ImportScope imports = parsed.elementImports().getOrDefault(fd.synthesizedFrom().ownerFqn(), none);
                for (ValueSpecification statement : PureWriter.body(fd)) {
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
