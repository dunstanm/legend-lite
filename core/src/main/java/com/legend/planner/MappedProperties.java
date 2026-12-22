// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.compiler.element.ModelContext;
import com.legend.compiler.spec.SpecCompiler;
import com.legend.resolver.StampedCode;
import com.legend.resolver.StoreResolver;

import java.util.List;

/** Which of a class's properties a mapping maps, answered as a query over the class is resolved: what a host asks that
 *  opens a class as a grid, a query of every column it shows. */
public final class MappedProperties {

    private MappedProperties() {
    }

    /** The properties of {@code classFqn} that {@code mapping} maps, its queries run on {@code runtime}. */
    public static List<String> of(ModelContext ctx, String mapping, String runtime, String classFqn) {
        return new StoreResolver(ctx, new SpecCompiler(ctx), StampedCode.NONE,
                read -> DataProducts.served(ctx, read, runtime)).mappedProperties(mapping, runtime, classFqn);
    }
}
